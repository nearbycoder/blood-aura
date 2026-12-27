package com.bloodaura.workspace.productivity

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

// ────────────────────────────────────────────────────────────────────────────
// Vector model
// ────────────────────────────────────────────────────────────────────────────

/** A point in the whiteboard's unbounded 3D vector space (metres by convention). */
@Serializable
data class WhiteboardPoint(
    val x: Float,
    val y: Float,
    val z: Float = 0f,
) {
    fun isFinite(): Boolean = x.isFinite() && y.isFinite() && z.isFinite()

    fun distanceTo(other: WhiteboardPoint): Float {
        val dx = x - other.x
        val dy = y - other.y
        val dz = z - other.z
        return sqrt(dx * dx + dy * dy + dz * dz)
    }
}

/**
 * Axis-aligned bounding box in whiteboard space. Used for lasso selection,
 * eraser passes and hit-testing. Construction requires ordered coordinates.
 */
@Serializable
data class WhiteboardBounds(
    val minX: Float,
    val minY: Float,
    val minZ: Float,
    val maxX: Float,
    val maxY: Float,
    val maxZ: Float,
) {
    init {
        require(minX <= maxX && minY <= maxY && minZ <= maxZ) {
            "WhiteboardBounds minimum coordinates must not exceed maximum coordinates"
        }
    }

    val width: Float get() = maxX - minX
    val height: Float get() = maxY - minY
    val depth: Float get() = maxZ - minZ
    val centerX: Float get() = (minX + maxX) * 0.5f
    val centerY: Float get() = (minY + maxY) * 0.5f
    val centerZ: Float get() = (minZ + maxZ) * 0.5f

    /** True when [point] lies inside the box, optionally padded on every axis. */
    fun contains(point: WhiteboardPoint, padding: Float = 0f): Boolean {
        val pad = if (padding.isFinite() && padding > 0f) padding else 0f
        return point.isFinite() &&
            point.x >= minX - pad && point.x <= maxX + pad &&
            point.y >= minY - pad && point.y <= maxY + pad &&
            point.z >= minZ - pad && point.z <= maxZ + pad
    }

    /** True when [other] is fully enclosed by this box (optionally padded). */
    fun containsBounds(other: WhiteboardBounds, padding: Float = 0f): Boolean {
        val pad = if (padding.isFinite() && padding > 0f) padding else 0f
        return other.minX >= minX - pad && other.maxX <= maxX + pad &&
            other.minY >= minY - pad && other.maxY <= maxY + pad &&
            other.minZ >= minZ - pad && other.maxZ <= maxZ + pad
    }

    /** True when the two boxes overlap or touch (optionally expanding this box). */
    fun intersects(other: WhiteboardBounds, padding: Float = 0f): Boolean {
        val pad = if (padding.isFinite() && padding > 0f) padding else 0f
        return minX - pad <= other.maxX && maxX + pad >= other.minX &&
            minY - pad <= other.maxY && maxY + pad >= other.minY &&
            minZ - pad <= other.maxZ && maxZ + pad >= other.minZ
    }

    /** Returns a copy expanded by [padding] on every side. */
    fun expanded(padding: Float): WhiteboardBounds {
        val pad = if (padding.isFinite() && padding > 0f) padding else 0f
        return WhiteboardBounds(
            minX = minX - pad,
            minY = minY - pad,
            minZ = minZ - pad,
            maxX = maxX + pad,
            maxY = maxY + pad,
            maxZ = maxZ + pad,
        )
    }

    /** Smallest box enclosing both this box and [other]. */
    fun union(other: WhiteboardBounds): WhiteboardBounds = WhiteboardBounds(
        minX = min(minX, other.minX),
        minY = min(minY, other.minY),
        minZ = min(minZ, other.minZ),
        maxX = max(maxX, other.maxX),
        maxY = max(maxY, other.maxY),
        maxZ = max(maxZ, other.maxZ),
    )

    companion object {
        /** Bounding box of all finite [points], or null when none are finite. */
        fun fromPoints(points: List<WhiteboardPoint>): WhiteboardBounds? {
            var minX = Float.POSITIVE_INFINITY
            var minY = Float.POSITIVE_INFINITY
            var minZ = Float.POSITIVE_INFINITY
            var maxX = Float.NEGATIVE_INFINITY
            var maxY = Float.NEGATIVE_INFINITY
            var maxZ = Float.NEGATIVE_INFINITY
            var found = false
            for (point in points) {
                if (!point.isFinite()) continue
                found = true
                if (point.x < minX) minX = point.x
                if (point.y < minY) minY = point.y
                if (point.z < minZ) minZ = point.z
                if (point.x > maxX) maxX = point.x
                if (point.y > maxY) maxY = point.y
                if (point.z > maxZ) maxZ = point.z
            }
            if (!found) return null
            return WhiteboardBounds(minX, minY, minZ, maxX, maxY, maxZ)
        }
    }
}

/** Primitive vector shapes supported on the whiteboard. */
@Serializable
enum class WhiteboardShapeKind {
    /** Freehand pressure/air stroke stored as a polyline. */
    STROKE,

    /** Directed polyline whose final segment ends in an arrow head. */
    ARROW,

    /** Closed four-corner rectangle. */
    RECTANGLE,

    /** Closed sticky note frame that may carry text. */
    STICKY_FRAME,
}

/**
 * A named, ordered whiteboard layer. Higher [zOrder] renders on top and is
 * hit-tested first. Invisible layers are skipped by rendering and hit-testing;
 * locked layers reject all content mutations until unlocked.
 */
@Serializable
data class WhiteboardLayer(
    val id: String,
    val name: String,
    val zOrder: Int = 0,
    val visible: Boolean = true,
    val locked: Boolean = false,
)

/**
 * One vector element on a [WhiteboardLayer].
 *
 * [points] holds the geometry:
 *  - [WhiteboardShapeKind.STROKE]: two or more polyline points.
 *  - [WhiteboardShapeKind.ARROW]: polyline starting at the tail and ending at the tip.
 *  - [WhiteboardShapeKind.RECTANGLE] / [WhiteboardShapeKind.STICKY_FRAME]: four corners in order.
 */
@Serializable
data class WhiteboardElement(
    val id: String,
    val layerId: String,
    val kind: WhiteboardShapeKind,
    val points: List<WhiteboardPoint>,
    val colorHex: String = "#FF2E58",
    val strokeWidth: Float = 1f,
    val fillHex: String? = null,
    val text: String = "",
    val createdAtMs: Long = 0L,
    val updatedAtMs: Long = 0L,
) {
    val isClosed: Boolean
        get() = kind == WhiteboardShapeKind.RECTANGLE || kind == WhiteboardShapeKind.STICKY_FRAME

    /** Tight 3D bounding box of [points], or null when empty / non-finite. */
    val bounds: WhiteboardBounds?
        get() = WhiteboardBounds.fromPoints(points)
}

// ────────────────────────────────────────────────────────────────────────────
// Delta sync & simplification models
// ────────────────────────────────────────────────────────────────────────────

/** One deterministic, serializable board mutation used for LAN peer sync. */
@Serializable
sealed interface WhiteboardOp {
    @Serializable
    @SerialName("layer_add")
    data class AddLayer(val layer: WhiteboardLayer) : WhiteboardOp

    @Serializable
    @SerialName("layer_update")
    data class UpdateLayer(val layer: WhiteboardLayer) : WhiteboardOp

    @Serializable
    @SerialName("layer_remove")
    data class RemoveLayer(val layerId: String) : WhiteboardOp

    @Serializable
    @SerialName("element_add")
    data class AddElement(val element: WhiteboardElement) : WhiteboardOp

    @Serializable
    @SerialName("element_update")
    data class UpdateElement(val element: WhiteboardElement) : WhiteboardOp

    @Serializable
    @SerialName("element_remove")
    data class RemoveElement(
        val elementId: String,
        val layerId: String? = null,
    ) : WhiteboardOp

    @Serializable
    @SerialName("board_replace")
    data class ReplaceBoard(
        val layers: List<WhiteboardLayer>,
        val elements: List<WhiteboardElement>,
    ) : WhiteboardOp
}

/**
 * Ordered batch of [WhiteboardOp]s authored by [origin] at a monotonic
 * per-origin [sequence]. Peers deduplicate on `(origin, sequence)`.
 */
@Serializable
data class WhiteboardDelta(
    val origin: String,
    val sequence: Long,
    val createdAtMs: Long = 0L,
    val ops: List<WhiteboardOp> = emptyList(),
)

/** Metrics returned by [SpatialWhiteboardVectorSync.simplifyStrokeDetailed]. */
data class StrokeSimplification(
    val points: List<WhiteboardPoint>,
    val originalPointCount: Int,
    val simplifiedPointCount: Int,
) {
    val removedPointCount: Int get() = (originalPointCount - simplifiedPointCount).coerceAtLeast(0)

    val reductionRatio: Float
        get() = if (originalPointCount <= 0) 0f else removedPointCount.toFloat() / originalPointCount

    val reductionPercent: Float get() = reductionRatio * 100f

    val retainedPercent: Float
        get() = if (originalPointCount <= 0) 0f else simplifiedPointCount * 100f / originalPointCount
}

/** Immutable observable snapshot of the whiteboard. */
data class WhiteboardState(
    val layers: List<WhiteboardLayer> = emptyList(),
    val elements: List<WhiteboardElement> = emptyList(),
    val revision: Long = 0L,
    val lastAction: String = "",
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val undoDepth: Int = 0,
    val redoDepth: Int = 0,
    val deltaLogSize: Int = 0,
    val sequence: Long = 0L,
) {
    fun layerById(layerId: String?): WhiteboardLayer? =
        if (layerId == null) null else layers.firstOrNull { it.id == layerId }

    fun elementById(elementId: String?): WhiteboardElement? =
        if (elementId == null) null else elements.firstOrNull { it.id == elementId }

    val visibleLayers: List<WhiteboardLayer>
        get() = layers.filter { it.visible }.sortedBy { it.zOrder }

    fun elementsInLayer(layerId: String): List<WhiteboardElement> =
        elements.filter { it.layerId == layerId }

    val visibleElements: List<WhiteboardElement>
        get() {
            val visibleLayerIds = layers.filter { it.visible }.map { it.id }.toSet()
            return elements.filter { it.layerId in visibleLayerIds }
        }
}

/**
 * Top-level alias for [SpatialWhiteboardVectorSync.simplifyStroke].
 *
 * Pure Ramer-Douglas-Peucker simplification of a 3D polyline. Endpoints are
 * always kept and every removed point is guaranteed to lie within [epsilon] of
 * the simplified polyline.
 */
fun simplifyStroke(points: List<WhiteboardPoint>, epsilon: Float): List<WhiteboardPoint> =
    SpatialWhiteboardVectorSync.simplifyStroke(points, epsilon)

/**
 * Infinite 3D spatial vector whiteboard with named layers, freehand strokes,
 * arrows, rectangles and sticky frames.
 *
 * Capabilities:
 *  - Pure RDP stroke compression (`simplifyStroke`) plus bounding-box
 *    hit-testing for lasso selection and eraser passes.
 *  - Named layers with `zOrder`, visibility and lock enforcement.
 *  - Bounded 50-step undo/redo history.
 *  - Deterministic, serializable delta log (`WhiteboardDelta`) for LAN sync;
 *    apply remote batches idempotently with [applyRemoteDelta] /
 *    [importDeltaLogJson].
 *  - Locale-independent, XML-escaped SVG export via [exportSvg].
 *
 * Mutating methods are thread-safe. [peerId] prefixes generated ids and makes
 * the delta sequence deterministic; [clock] can be injected for reproducible
 * logs in tests.
 */
class SpatialWhiteboardVectorSync(
    peerId: String = "local",
    private val clock: () -> Long = { System.currentTimeMillis() },
    initialLayers: List<WhiteboardLayer> = emptyList(),
    initialElements: List<WhiteboardElement> = emptyList(),
) {
    val peerId: String = peerId.trim().ifEmpty { "local" }

    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
        classDiscriminator = "op"
    }

    private data class BoardSnapshot(
        val layers: List<WhiteboardLayer>,
        val elements: List<WhiteboardElement>,
    )

    private val undoStack = ArrayDeque<BoardSnapshot>()
    private val redoStack = ArrayDeque<BoardSnapshot>()
    private val deltas = mutableListOf<WhiteboardDelta>()
    private val lastRemoteSequences = mutableMapOf<String, Long>()

    // Tracks what a remote peer could already know, so deltas are self-contained.
    private val publishedLayerIds = mutableSetOf<String>()
    private val publishedElementLayers = mutableMapOf<String, String>()

    private var layers: MutableList<WhiteboardLayer> = mutableListOf()
    private var elements: MutableList<WhiteboardElement> = mutableListOf()
    private var revision: Long = 0L
    private var sequence: Long = 0L
    private var layerCounter: Long = 0L
    private var elementCounter: Long = 0L

    private val _state: MutableStateFlow<WhiteboardState>
    val state: StateFlow<WhiteboardState> get() = _state

    init {
        val (sanitizedLayers, sanitizedElements) = sanitizeBoard(initialLayers, initialElements)
        layers = sanitizedLayers.toMutableList()
        elements = sanitizedElements.toMutableList()
        _state = MutableStateFlow(
            WhiteboardState(
                layers = layers.toList(),
                elements = elements.toList(),
                revision = revision,
                lastAction = "init",
                canUndo = false,
                canRedo = false,
                undoDepth = 0,
                redoDepth = 0,
                deltaLogSize = 0,
                sequence = 0L,
            ),
        )
    }

    // ── Layers ─────────────────────────────────────────────────────────────

    /**
     * Adds a named layer. Blank names, duplicate names (case-insensitive),
     * blank ids and duplicate explicit ids are rejected (null).
     *
     * When [zOrder] is omitted the layer is placed on top of the current stack.
     */
    @Synchronized
    fun addLayer(
        name: String,
        zOrder: Int? = null,
        visible: Boolean = true,
        locked: Boolean = false,
        layerId: String? = null,
    ): WhiteboardLayer? {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) return null
        if (layers.any { it.name.equals(cleanName, ignoreCase = true) }) return null
        val id = if (layerId != null) {
            val explicit = layerId.trim()
            if (explicit.isEmpty() || layers.any { it.id == explicit }) return null
            explicit
        } else {
            nextLayerId()
        }
        val maxOrder = layers.maxOfOrNull { it.zOrder }
        val resolvedOrder = zOrder ?: when {
            maxOrder == null || maxOrder == Int.MAX_VALUE -> 0
            else -> maxOrder + 1
        }
        val layer = WhiteboardLayer(
            id = id,
            name = cleanName,
            zOrder = resolvedOrder,
            visible = visible,
            locked = locked,
        )
        val newLayers = layers + layer
        commitLocal(
            action = "addLayer:$id",
            rawOps = listOf(WhiteboardOp.AddLayer(layer)),
            newLayers = newLayers,
            newElements = elements.toList(),
            createdAtMs = clock(),
        )
        return layer
    }

    /**
     * Updates any subset of a layer's name, `zOrder`, visibility or lock flag.
     * Metadata edits are allowed while locked so the layer can be unlocked.
     * Returns false for an unknown layer, a blank name or a duplicate name.
     */
    @Synchronized
    fun updateLayer(
        layerId: String,
        name: String? = null,
        zOrder: Int? = null,
        visible: Boolean? = null,
        locked: Boolean? = null,
    ): Boolean {
        val index = layers.indexOfFirst { it.id == layerId }
        if (index < 0) return false
        val existing = layers[index]
        val resolvedName = if (name != null) {
            val clean = name.trim()
            if (clean.isEmpty()) return false
            if (layers.any { it.id != layerId && it.name.equals(clean, ignoreCase = true) }) return false
            clean
        } else {
            existing.name
        }
        val updated = existing.copy(
            name = resolvedName,
            zOrder = zOrder ?: existing.zOrder,
            visible = visible ?: existing.visible,
            locked = locked ?: existing.locked,
        )
        if (updated == existing) return true
        val newLayers = layers.toMutableList().also { it[index] = updated }
        commitLocal(
            action = "updateLayer:$layerId",
            rawOps = listOf(WhiteboardOp.UpdateLayer(updated)),
            newLayers = newLayers,
            newElements = elements.toList(),
            createdAtMs = clock(),
        )
        return true
    }

    @Synchronized
    fun renameLayer(layerId: String, name: String): Boolean = updateLayer(layerId, name = name)

    @Synchronized
    fun setLayerVisible(layerId: String, visible: Boolean): Boolean = updateLayer(layerId, visible = visible)

    @Synchronized
    fun setLayerLocked(layerId: String, locked: Boolean): Boolean = updateLayer(layerId, locked = locked)

    @Synchronized
    fun setLayerZOrder(layerId: String, zOrder: Int): Boolean = updateLayer(layerId, zOrder = zOrder)

    /**
     * Removes a layer and every element on it as one undoable step. Rejects the
     * final remaining layer, unknown layers and locked layers.
     */
    @Synchronized
    fun removeLayer(layerId: String): Boolean {
        val existing = layers.firstOrNull { it.id == layerId } ?: return false
        if (existing.locked) return false
        if (layers.size <= 1) return false
        val newLayers = layers.filter { it.id != layerId }
        val newElements = elements.filter { it.layerId != layerId }
        commitLocal(
            action = "removeLayer:$layerId",
            rawOps = listOf(WhiteboardOp.RemoveLayer(layerId)),
            newLayers = newLayers,
            newElements = newElements,
            createdAtMs = clock(),
        )
        return true
    }

    /** Layers sorted bottom-to-top (ascending `zOrder`), optionally visible only. */
    @Synchronized
    fun layersInRenderOrder(visibleOnly: Boolean = false): List<WhiteboardLayer> =
        layers.indices
            .filter { !visibleOnly || layers[it].visible }
            .sortedWith(compareBy<Int> { layers[it].zOrder }.thenBy { it })
            .map { layers[it] }

    // ── Vector creation ────────────────────────────────────────────────────

    /**
     * Adds a freehand pinch/air stroke. When [simplify] is true (default) the
     * polyline is compressed with RDP at [epsilon] before being stored, which
     * typically removes 60-85% of hand-tracked points while staying within
     * [epsilon] of every original point.
     *
     * Returns null when the layer is missing/locked, fewer than two finite
     * points remain, the stroke has zero length, or [strokeWidth] is invalid.
     */
    @Synchronized
    fun addStroke(
        points: List<WhiteboardPoint>,
        layerId: String? = null,
        colorHex: String = DEFAULT_INK_COLOR,
        strokeWidth: Float = DEFAULT_STROKE_WIDTH,
        epsilon: Float = DEFAULT_SIMPLIFY_EPSILON,
        simplify: Boolean = true,
    ): WhiteboardElement? {
        val layer = resolveLayerForWrite(layerId) ?: return null
        val finite = points.filter { it.isFinite() }
        if (finite.size < 2) return null
        val geometry = if (simplify) simplifyStroke(finite, epsilon) else finite.toList()
        if (geometry.size < 2) return null
        if (geometry.all { it == geometry.first() }) return null
        val width = sanitizeStrokeWidth(strokeWidth) ?: return null
        val now = clock()
        val element = WhiteboardElement(
            id = nextElementId(),
            layerId = layer.id,
            kind = WhiteboardShapeKind.STROKE,
            points = geometry.toList(),
            colorHex = sanitizeColor(colorHex),
            strokeWidth = width,
            createdAtMs = now,
            updatedAtMs = now,
        )
        commitLocal(
            action = "addStroke:${element.id}",
            rawOps = listOf(WhiteboardOp.AddElement(element)),
            newLayers = layers.toList(),
            newElements = elements + element,
            createdAtMs = now,
        )
        return element
    }

    /** Adds a straight two-point arrow from [from] (tail) to [to] (tip). */
    @Synchronized
    fun addArrow(
        from: WhiteboardPoint,
        to: WhiteboardPoint,
        layerId: String? = null,
        colorHex: String = DEFAULT_INK_COLOR,
        strokeWidth: Float = DEFAULT_STROKE_WIDTH,
    ): WhiteboardElement? {
        val layer = resolveLayerForWrite(layerId) ?: return null
        if (!from.isFinite() || !to.isFinite()) return null
        if (from.x == to.x && from.y == to.y && from.z == to.z) return null
        val width = sanitizeStrokeWidth(strokeWidth) ?: return null
        val now = clock()
        val element = WhiteboardElement(
            id = nextElementId(),
            layerId = layer.id,
            kind = WhiteboardShapeKind.ARROW,
            points = listOf(from, to),
            colorHex = sanitizeColor(colorHex),
            strokeWidth = width,
            createdAtMs = now,
            updatedAtMs = now,
        )
        commitLocal(
            action = "addArrow:${element.id}",
            rawOps = listOf(WhiteboardOp.AddElement(element)),
            newLayers = layers.toList(),
            newElements = elements + element,
            createdAtMs = now,
        )
        return element
    }

    /**
     * Adds an axis-aligned rectangle defined by two opposite corners. The four
     * stored corners are:
     * `(a.x,a.y,a.z)`, `(b.x,a.y,a.z)`, `(b.x,b.y,b.z)`, `(a.x,b.y,b.z)`.
     */
    @Synchronized
    fun addRectangle(
        cornerA: WhiteboardPoint,
        cornerB: WhiteboardPoint,
        layerId: String? = null,
        colorHex: String = DEFAULT_INK_COLOR,
        strokeWidth: Float = DEFAULT_STROKE_WIDTH,
        fillHex: String? = null,
    ): WhiteboardElement? {
        val layer = resolveLayerForWrite(layerId) ?: return null
        if (!cornerA.isFinite() || !cornerB.isFinite()) return null
        if (cornerA.x == cornerB.x || cornerA.y == cornerB.y) return null
        val width = sanitizeStrokeWidth(strokeWidth) ?: return null
        val corners = listOf(
            WhiteboardPoint(cornerA.x, cornerA.y, cornerA.z),
            WhiteboardPoint(cornerB.x, cornerA.y, cornerA.z),
            WhiteboardPoint(cornerB.x, cornerB.y, cornerB.z),
            WhiteboardPoint(cornerA.x, cornerB.y, cornerB.z),
        )
        if (corners.any { !it.isFinite() }) return null
        val now = clock()
        val element = WhiteboardElement(
            id = nextElementId(),
            layerId = layer.id,
            kind = WhiteboardShapeKind.RECTANGLE,
            points = corners,
            colorHex = sanitizeColor(colorHex),
            strokeWidth = width,
            fillHex = sanitizeOptionalColor(fillHex),
            createdAtMs = now,
            updatedAtMs = now,
        )
        commitLocal(
            action = "addRectangle:${element.id}",
            rawOps = listOf(WhiteboardOp.AddElement(element)),
            newLayers = layers.toList(),
            newElements = elements + element,
            createdAtMs = now,
        )
        return element
    }

    /** Adds a text-bearing sticky frame centered at [center] in the XY plane at `center.z`. */
    @Synchronized
    fun addStickyFrame(
        center: WhiteboardPoint,
        width: Float,
        height: Float,
        text: String = "",
        layerId: String? = null,
        colorHex: String = DEFAULT_INK_COLOR,
        fillHex: String? = DEFAULT_STICKY_FILL,
        strokeWidth: Float = DEFAULT_STROKE_WIDTH,
    ): WhiteboardElement? {
        val layer = resolveLayerForWrite(layerId) ?: return null
        if (!center.isFinite()) return null
        if (!width.isFinite() || !height.isFinite() || width <= 0f || height <= 0f) return null
        val stroke = sanitizeStrokeWidth(strokeWidth) ?: return null
        val halfWidth = width * 0.5f
        val halfHeight = height * 0.5f
        val corners = listOf(
            WhiteboardPoint(center.x - halfWidth, center.y - halfHeight, center.z),
            WhiteboardPoint(center.x + halfWidth, center.y - halfHeight, center.z),
            WhiteboardPoint(center.x + halfWidth, center.y + halfHeight, center.z),
            WhiteboardPoint(center.x - halfWidth, center.y + halfHeight, center.z),
        )
        if (corners.any { !it.isFinite() }) return null
        val now = clock()
        val element = WhiteboardElement(
            id = nextElementId(),
            layerId = layer.id,
            kind = WhiteboardShapeKind.STICKY_FRAME,
            points = corners,
            colorHex = sanitizeColor(colorHex),
            strokeWidth = stroke,
            fillHex = sanitizeOptionalColor(fillHex) ?: DEFAULT_STICKY_FILL,
            text = text.trim().take(MAX_TEXT_LENGTH),
            createdAtMs = now,
            updatedAtMs = now,
        )
        commitLocal(
            action = "addStickyFrame:${element.id}",
            rawOps = listOf(WhiteboardOp.AddElement(element)),
            newLayers = layers.toList(),
            newElements = elements + element,
            createdAtMs = now,
        )
        return element
    }

    // ── Element mutation ───────────────────────────────────────────────────

    /**
     * Replaces an existing element with [element] (matched by id). Rejects
     * unknown ids, blank/invalid geometry and either locked source or target
     * layers. `createdAtMs` is preserved from the existing element.
     */
    @Synchronized
    fun updateElement(element: WhiteboardElement): Boolean {
        val index = elements.indexOfFirst { it.id == element.id }
        if (index < 0) return false
        val existing = elements[index]
        val sourceLayer = layers.firstOrNull { it.id == existing.layerId } ?: return false
        val targetLayer = layers.firstOrNull { it.id == element.layerId } ?: return false
        if (sourceLayer.locked || targetLayer.locked) return false
        if (!isValidElementGeometry(element)) return false
        val width = sanitizeStrokeWidth(element.strokeWidth) ?: return false
        val now = clock()
        val normalized = element.copy(
            points = element.points.toList(),
            colorHex = sanitizeColor(element.colorHex),
            strokeWidth = width,
            fillHex = sanitizeOptionalColor(element.fillHex),
            text = element.text.trim().take(MAX_TEXT_LENGTH),
            createdAtMs = if (existing.createdAtMs != 0L) existing.createdAtMs else element.createdAtMs,
            updatedAtMs = now,
        )
        if (normalized.copy(updatedAtMs = existing.updatedAtMs) == existing) return true
        val newElements = elements.toMutableList().also { it[index] = normalized }
        commitLocal(
            action = "updateElement:${normalized.id}",
            rawOps = listOf(WhiteboardOp.UpdateElement(normalized)),
            newLayers = layers.toList(),
            newElements = newElements,
            createdAtMs = now,
        )
        return true
    }

    /** Translates every point of an element by the supplied 3D offset. */
    @Synchronized
    fun moveElement(
        elementId: String,
        deltaX: Float,
        deltaY: Float,
        deltaZ: Float = 0f,
    ): Boolean {
        if (!deltaX.isFinite() || !deltaY.isFinite() || !deltaZ.isFinite()) return false
        val index = elements.indexOfFirst { it.id == elementId }
        if (index < 0) return false
        val existing = elements[index]
        val layer = layers.firstOrNull { it.id == existing.layerId } ?: return false
        if (layer.locked) return false
        if (deltaX == 0f && deltaY == 0f && deltaZ == 0f) return true
        val movedPoints = existing.points.map {
            it.copy(x = it.x + deltaX, y = it.y + deltaY, z = it.z + deltaZ)
        }
        if (movedPoints.isEmpty() || movedPoints.any { !it.isFinite() }) return false
        val now = clock()
        val updated = existing.copy(points = movedPoints, updatedAtMs = now)
        val newElements = elements.toMutableList().also { it[index] = updated }
        commitLocal(
            action = "moveElement:$elementId",
            rawOps = listOf(WhiteboardOp.UpdateElement(updated)),
            newLayers = layers.toList(),
            newElements = newElements,
            createdAtMs = now,
        )
        return true
    }

    /** Deletes one element unless its layer is locked. */
    @Synchronized
    fun deleteElement(elementId: String): Boolean {
        val existing = elements.firstOrNull { it.id == elementId } ?: return false
        val layer = layers.firstOrNull { it.id == existing.layerId } ?: return false
        if (layer.locked) return false
        val newElements = elements.filterNot { it.id == elementId }
        commitLocal(
            action = "deleteElement:$elementId",
            rawOps = listOf(WhiteboardOp.RemoveElement(elementId, existing.layerId)),
            newLayers = layers.toList(),
            newElements = newElements,
            createdAtMs = clock(),
        )
        return true
    }

    /**
     * Deletes all requested elements that exist on unlocked layers in a single
     * undoable/delta step. Returns the deleted elements in board order.
     */
    @Synchronized
    fun deleteElements(elementIds: Collection<String>): List<WhiteboardElement> {
        if (elementIds.isEmpty()) return emptyList()
        val requested = elementIds.toSet()
        val layerLocked = layers.associate { it.id to it.locked }
        val removable = elements.filter { it.id in requested && layerLocked[it.layerId] == false }
        if (removable.isEmpty()) return emptyList()
        val removableIds = removable.map { it.id }.toSet()
        val ops = removable.map { WhiteboardOp.RemoveElement(it.id, it.layerId) }
        val newElements = elements.filterNot { it.id in removableIds }
        commitLocal(
            action = "deleteElements:${removable.size}",
            rawOps = ops,
            newLayers = layers.toList(),
            newElements = newElements,
            createdAtMs = clock(),
        )
        return removable
    }

    // ── Queries, bounds & hit-testing ──────────────────────────────────────

    /** Returns the topmost visible element whose bounding box contains [point]. */
    @Synchronized
    fun hitTest(
        point: WhiteboardPoint,
        padding: Float = DEFAULT_HIT_PADDING,
        includeLocked: Boolean = false,
        visibleOnly: Boolean = true,
    ): WhiteboardElement? {
        if (!point.isFinite()) return null
        val pad = normalizePadding(padding)
        for (layerIndex in orderedLayerIndices(visibleOnly).asReversed()) {
            val layer = layers[layerIndex]
            if (!includeLocked && layer.locked) continue
            for (elementIndex in elements.indices.reversed()) {
                val element = elements[elementIndex]
                if (element.layerId != layer.id) continue
                val bounds = WhiteboardBounds.fromPoints(element.points) ?: continue
                if (bounds.contains(point, pad)) return element
            }
        }
        return null
    }

    /** Returns every hit in priority order (topmost layer/element first). */
    @Synchronized
    fun hitTestAll(
        point: WhiteboardPoint,
        padding: Float = DEFAULT_HIT_PADDING,
        includeLocked: Boolean = false,
        visibleOnly: Boolean = true,
    ): List<WhiteboardElement> {
        if (!point.isFinite()) return emptyList()
        val pad = normalizePadding(padding)
        val hits = ArrayList<WhiteboardElement>()
        for (layerIndex in orderedLayerIndices(visibleOnly).asReversed()) {
            val layer = layers[layerIndex]
            if (!includeLocked && layer.locked) continue
            for (elementIndex in elements.indices.reversed()) {
                val element = elements[elementIndex]
                if (element.layerId != layer.id) continue
                val bounds = WhiteboardBounds.fromPoints(element.points) ?: continue
                if (bounds.contains(point, pad)) hits.add(element)
            }
        }
        return hits
    }

    /**
     * Selects elements whose bounding boxes intersect [region] (or are fully
     * contained when [requireContainment] is true). Returned bottom-to-top in
     * render order; hidden layers and (by default) locked layers are skipped.
     */
    @Synchronized
    fun elementsInBounds(
        region: WhiteboardBounds,
        requireContainment: Boolean = false,
        includeLocked: Boolean = false,
        visibleOnly: Boolean = true,
    ): List<WhiteboardElement> {
        val result = ArrayList<WhiteboardElement>()
        for (layerIndex in orderedLayerIndices(visibleOnly)) {
            val layer = layers[layerIndex]
            if (!includeLocked && layer.locked) continue
            for (element in elements) {
                if (element.layerId != layer.id) continue
                val bounds = WhiteboardBounds.fromPoints(element.points) ?: continue
                val matches = if (requireContainment) {
                    region.containsBounds(bounds)
                } else {
                    region.intersects(bounds)
                }
                if (matches) result.add(element)
            }
        }
        return result
    }

    /**
     * Bounding-box lasso selection. The lasso's AABB is computed from the
     * finite [polygon] points and matched against element AABBs; use
     * [requireContainment] to select only elements fully inside the lasso box.
     */
    @Synchronized
    fun lassoSelect(
        polygon: List<WhiteboardPoint>,
        requireContainment: Boolean = false,
        includeLocked: Boolean = false,
        visibleOnly: Boolean = true,
        padding: Float = 0f,
    ): List<WhiteboardElement> {
        val lassoBounds = WhiteboardBounds.fromPoints(polygon) ?: return emptyList()
        val pad = normalizePadding(padding)
        val region = if (pad > 0f) lassoBounds.expanded(pad) else lassoBounds
        return elementsInBounds(
            region = region,
            requireContainment = requireContainment,
            includeLocked = includeLocked,
            visibleOnly = visibleOnly,
        )
    }

    /**
     * Erases every element whose bounding box intersects [region] on unlocked
     * layers as one undoable/delta step. Elements on hidden layers are skipped
     * unless [visibleOnly] is false. Returns the removed elements.
     */
    @Synchronized
    fun eraseInBounds(
        region: WhiteboardBounds,
        includeLocked: Boolean = false,
        visibleOnly: Boolean = true,
    ): List<WhiteboardElement> {
        val targets = elementsInBounds(
            region = region,
            requireContainment = false,
            includeLocked = includeLocked,
            visibleOnly = visibleOnly,
        )
        if (targets.isEmpty()) return emptyList()
        val targetIds = targets.map { it.id }.toSet()
        val newElements = elements.filterNot { it.id in targetIds }
        val ops = targets.map { WhiteboardOp.RemoveElement(it.id, it.layerId) }
        commitLocal(
            action = "eraseInBounds:${targets.size}",
            rawOps = ops,
            newLayers = layers.toList(),
            newElements = newElements,
            createdAtMs = clock(),
        )
        return targets
    }

    /** Convenience eraser pass using a lasso polygon's bounding box. */
    @Synchronized
    fun eraseInLasso(
        polygon: List<WhiteboardPoint>,
        includeLocked: Boolean = false,
        visibleOnly: Boolean = true,
    ): List<WhiteboardElement> {
        val bounds = WhiteboardBounds.fromPoints(polygon) ?: return emptyList()
        return eraseInBounds(bounds, includeLocked = includeLocked, visibleOnly = visibleOnly)
    }

    /** Erases the topmost hit element at [point], if any; returns it. */
    @Synchronized
    fun eraseAt(point: WhiteboardPoint, padding: Float = DEFAULT_HIT_PADDING): WhiteboardElement? {
        val target = hitTest(point, padding = padding, includeLocked = false, visibleOnly = true)
            ?: return null
        return if (deleteElement(target.id)) target else null
    }

    /** Tight bounding box of a stored element, or null when unknown/empty. */
    @Synchronized
    fun elementBounds(elementId: String): WhiteboardBounds? {
        val element = elements.firstOrNull { it.id == elementId } ?: return null
        return WhiteboardBounds.fromPoints(element.points)
    }

    /** All elements in bottom-to-top render order (visible layers only by default). */
    @Synchronized
    fun elementsInRenderOrder(
        visibleOnly: Boolean = true,
        includeLocked: Boolean = true,
    ): List<WhiteboardElement> {
        val result = ArrayList<WhiteboardElement>()
        for (layerIndex in orderedLayerIndices(visibleOnly)) {
            val layer = layers[layerIndex]
            if (!includeLocked && layer.locked) continue
            for (element in elements) {
                if (element.layerId == layer.id) result.add(element)
            }
        }
        return result
    }

    // ── Undo / redo (bounded to 50 steps) ──────────────────────────────────

    @Synchronized
    fun undo(): Boolean {
        val snapshot = undoStack.removeLastOrNull() ?: return false
        redoStack.addLast(BoardSnapshot(layers.toList(), elements.toList()))
        while (redoStack.size > MAX_HISTORY) redoStack.removeFirst()
        restoreSnapshot(snapshot, "undo")
        return true
    }

    @Synchronized
    fun redo(): Boolean {
        val snapshot = redoStack.removeLastOrNull() ?: return false
        undoStack.addLast(BoardSnapshot(layers.toList(), elements.toList()))
        while (undoStack.size > MAX_HISTORY) undoStack.removeFirst()
        restoreSnapshot(snapshot, "redo")
        return true
    }

    // ── Deterministic delta log & LAN peer sync ────────────────────────────

    /** Snapshot of the retained per-origin delta batches in apply order. */
    val deltaLog: List<WhiteboardDelta>
        get() = synchronized(this) { deltas.toList() }

    /** Monotonic sequence number of the next local delta batch. */
    @get:Synchronized
    val currentSequence: Long
        get() = sequence

    /** Deltas from [origin] strictly newer than [afterSequence], in apply order. */
    @Synchronized
    fun deltasSince(origin: String, afterSequence: Long): List<WhiteboardDelta> {
        val cleanOrigin = origin.trim()
        return deltas.filter { it.origin == cleanOrigin && it.sequence > afterSequence }
    }

    /** Retained deltas starting at log position [index] (for relay cursors). */
    @Synchronized
    fun deltaLogFrom(index: Int): List<WhiteboardDelta> {
        val start = index.coerceIn(0, deltas.size)
        return deltas.subList(start, deltas.size).toList()
    }

    /** Serializes one delta as a deterministic JSON object. */
    fun exportDeltaJson(delta: WhiteboardDelta): String = json.encodeToString(delta)

    /** Serializes the complete retained delta log as a JSON array. */
    @Synchronized
    fun exportDeltaLogJson(): String = json.encodeToString(deltas.toList())

    /**
     * Serializes deltas filtered by [origin] (when non-null) and strictly newer
     * than [afterSequence]. With defaults this equals [exportDeltaLogJson].
     */
    @Synchronized
    fun exportDeltasJson(origin: String? = null, afterSequence: Long = 0L): String {
        val selected = deltas.filter { delta ->
            (origin == null || delta.origin == origin) && delta.sequence > afterSequence
        }
        return json.encodeToString(selected)
    }

    /**
     * Decodes and applies a JSON array of remote deltas in order. Returns the
     * number accepted; malformed JSON yields 0 and leaves state untouched.
     */
    @Synchronized
    fun importDeltaLogJson(raw: String): Int {
        if (raw.isBlank()) return 0
        val decoded = runCatching { json.decodeFromString<List<WhiteboardDelta>>(raw) }.getOrNull()
            ?: return 0
        var applied = 0
        for (delta in decoded) {
            if (applyRemoteDelta(delta)) applied++
        }
        return applied
    }

    /**
     * Applies a remote delta batch idempotently. Rejects own-origin batches,
     * non-positive sequences, empty op lists, duplicates and stale batches
     * (`sequence <=` last seen for that origin). Accepted batches are appended
     * to the delta log for relay, push one undo snapshot when they mutate the
     * board, and return true even if every op was a no-op against local state.
     */
    @Synchronized
    fun applyRemoteDelta(delta: WhiteboardDelta): Boolean {
        val origin = delta.origin.trim()
        if (origin.isEmpty() || origin == peerId) return false
        if (delta.sequence <= 0L) return false
        if (delta.ops.isEmpty()) return false
        val lastSeen = lastRemoteSequences[origin] ?: 0L
        if (delta.sequence <= lastSeen) return false

        val workingLayers = layers.toMutableList()
        val workingElements = elements.toMutableList()
        var appliedAny = false

        for (op in delta.ops) {
            when (op) {
                is WhiteboardOp.AddLayer -> {
                    val layerId = op.layer.id.trim()
                    if (layerId.isEmpty()) continue
                    val normalized = op.layer.copy(
                        id = layerId,
                        name = op.layer.name.trim().ifEmpty { layerId },
                    )
                    val existingIndex = workingLayers.indexOfFirst { it.id == layerId }
                    if (existingIndex >= 0) {
                        workingLayers[existingIndex] = normalized
                    } else {
                        workingLayers.add(normalized)
                    }
                    appliedAny = true
                }

                is WhiteboardOp.UpdateLayer -> {
                    val existingIndex = workingLayers.indexOfFirst { it.id == op.layer.id }
                    if (existingIndex < 0) continue
                    val existing = workingLayers[existingIndex]
                    workingLayers[existingIndex] = op.layer.copy(
                        id = existing.id,
                        name = op.layer.name.trim().ifEmpty { existing.name },
                    )
                    appliedAny = true
                }

                is WhiteboardOp.RemoveLayer -> {
                    if (workingLayers.size <= 1) continue
                    if (workingLayers.none { it.id == op.layerId }) continue
                    workingLayers.removeAll { it.id == op.layerId }
                    workingElements.removeAll { it.layerId == op.layerId }
                    appliedAny = true
                }

                is WhiteboardOp.AddElement -> {
                    val incoming = op.element
                    val elementId = incoming.id.trim()
                    if (elementId.isEmpty()) continue
                    if (workingLayers.none { it.id == incoming.layerId }) continue
                    if (!isValidElementGeometry(incoming)) continue
                    val normalized = normalizeRemoteElement(incoming, elementId)
                    val existingIndex = workingElements.indexOfFirst { it.id == elementId }
                    if (existingIndex >= 0) {
                        workingElements[existingIndex] = normalized
                    } else {
                        workingElements.add(normalized)
                    }
                    appliedAny = true
                }

                is WhiteboardOp.UpdateElement -> {
                    val incoming = op.element
                    val existingIndex = workingElements.indexOfFirst { it.id == incoming.id }
                    if (existingIndex < 0) continue
                    if (workingLayers.none { it.id == incoming.layerId }) continue
                    if (!isValidElementGeometry(incoming)) continue
                    workingElements[existingIndex] = normalizeRemoteElement(incoming, incoming.id)
                    appliedAny = true
                }

                is WhiteboardOp.RemoveElement -> {
                    if (workingElements.removeAll { it.id == op.elementId }) {
                        appliedAny = true
                    }
                }

                is WhiteboardOp.ReplaceBoard -> {
                    val (cleanLayers, cleanElements) = sanitizeBoard(op.layers, op.elements)
                    workingLayers.clear()
                    workingLayers.addAll(cleanLayers)
                    workingElements.clear()
                    workingElements.addAll(cleanElements)
                    appliedAny = true
                }
            }
        }

        lastRemoteSequences[origin] = delta.sequence
        appendDelta(origin, delta.sequence, delta.createdAtMs, delta.ops)
        if (appliedAny) {
            pushHistory()
            layers = workingLayers
            elements = workingElements
            updatePublishedFromOps(delta.ops)
            revision++
        }
        publish("applyRemote:$origin#${delta.sequence}")
        return true
    }

    // ── SVG export ─────────────────────────────────────────────────────────

    /**
     * Renders every visible layer (ascending `zOrder`, bottom-to-top) to a
     * standalone, XML-escaped SVG document. Coordinates are projected onto the
     * XY plane; all text, ids, layer names and style strings are escaped so
     * arbitrary user content cannot break well-formedness. Numeric formatting
     * is locale-independent.
     */
    @Synchronized
    fun exportSvg(title: String = DEFAULT_SVG_TITLE): String {
        val renderLayers = layers.indices
            .filter { layers[it].visible }
            .sortedWith(compareBy<Int> { layers[it].zOrder }.thenBy { it })
            .map { index -> layers[index] to elements.filter { it.layerId == layers[index].id } }

        val allVisiblePoints = renderLayers.flatMap { (_, layerElements) ->
            layerElements.flatMap { it.points }
        }
        val bounds = WhiteboardBounds.fromPoints(allVisiblePoints)
        val builder = StringBuilder(1024)
        builder.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        if (bounds == null) {
            builder.append("<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"800\" height=\"600\" ")
                .append("viewBox=\"0 0 800 600\" data-board=\"blood-aura-whiteboard\">\n")
            builder.append("  <title>").append(escapeXml(title)).append("</title>\n")
            builder.append("</svg>\n")
            return builder.toString()
        }

        val margin = max(0.5f, max(bounds.width, bounds.height) * 0.04f)
        val viewMinX = bounds.minX - margin
        val viewMinY = bounds.minY - margin
        val viewWidth = max(bounds.width + margin * 2f, 1f)
        val viewHeight = max(bounds.height + margin * 2f, 1f)

        builder.append("<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"")
            .append(formatSvgNumber(viewWidth))
            .append("\" height=\"")
            .append(formatSvgNumber(viewHeight))
            .append("\" viewBox=\"")
            .append(formatSvgNumber(viewMinX)).append(' ')
            .append(formatSvgNumber(viewMinY)).append(' ')
            .append(formatSvgNumber(viewWidth)).append(' ')
            .append(formatSvgNumber(viewHeight))
            .append("\" data-board=\"blood-aura-whiteboard\">\n")
        builder.append("  <title>").append(escapeXml(title)).append("</title>\n")

        for ((layer, layerElements) in renderLayers) {
            builder.append("  <g id=\"layer-").append(escapeXml(layer.id))
                .append("\" data-layer-name=\"").append(escapeXml(layer.name))
                .append("\" data-z-order=\"").append(layer.zOrder).append("\">\n")
            for (element in layerElements) {
                appendSvgElement(builder, element)
            }
            builder.append("  </g>\n")
        }
        builder.append("</svg>\n")
        return builder.toString()
    }

    // ── Internals ──────────────────────────────────────────────────────────

    private fun publish(lastAction: String) {
        _state.value = WhiteboardState(
            layers = layers.toList(),
            elements = elements.toList(),
            revision = revision,
            lastAction = lastAction,
            canUndo = undoStack.isNotEmpty(),
            canRedo = redoStack.isNotEmpty(),
            undoDepth = undoStack.size,
            redoDepth = redoStack.size,
            deltaLogSize = deltas.size,
            sequence = sequence,
        )
    }

    private fun pushHistory() {
        undoStack.addLast(BoardSnapshot(layers.toList(), elements.toList()))
        while (undoStack.size > MAX_HISTORY) undoStack.removeFirst()
        redoStack.clear()
    }

    private fun commitLocal(
        action: String,
        rawOps: List<WhiteboardOp>,
        newLayers: List<WhiteboardLayer>,
        newElements: List<WhiteboardElement>,
        createdAtMs: Long,
    ) {
        pushHistory()
        val ops = expandOpsForSync(rawOps, newLayers, newElements)
        layers = newLayers.toMutableList()
        elements = newElements.toMutableList()
        revision++
        if (ops.isNotEmpty()) {
            sequence++
            appendDelta(peerId, sequence, createdAtMs, ops)
        }
        publish(action)
    }

    private fun restoreSnapshot(snapshot: BoardSnapshot, action: String) {
        layers = snapshot.layers.toMutableList()
        elements = snapshot.elements.toMutableList()
        revision++
        val op = WhiteboardOp.ReplaceBoard(snapshot.layers, snapshot.elements)
        publishedLayerIds.clear()
        publishedLayerIds.addAll(snapshot.layers.map { it.id })
        publishedElementLayers.clear()
        snapshot.elements.forEach { publishedElementLayers[it.id] = it.layerId }
        sequence++
        appendDelta(peerId, sequence, clock(), listOf(op))
        publish(action)
    }

    private fun appendDelta(origin: String, seq: Long, createdAtMs: Long, ops: List<WhiteboardOp>) {
        deltas.add(
            WhiteboardDelta(
                origin = origin,
                sequence = seq,
                createdAtMs = createdAtMs,
                ops = ops.toList(),
            ),
        )
        while (deltas.size > MAX_DELTA_LOG) {
            deltas.removeAt(0)
        }
    }

    /**
     * Turns local intent ops into a self-contained remote batch: any layer not
     * yet known to peers is announced with an AddLayer before it is referenced,
     * and updates/removals of never-published objects are downgraded or dropped.
     */
    private fun expandOpsForSync(
        rawOps: List<WhiteboardOp>,
        newLayers: List<WhiteboardLayer>,
        newElements: List<WhiteboardElement>,
    ): List<WhiteboardOp> {
        val out = ArrayList<WhiteboardOp>(rawOps.size + 2)
        val newLayersById = newLayers.associateBy { it.id }

        fun ensureLayerPublished(layerId: String) {
            if (layerId in publishedLayerIds) return
            val layer = newLayersById[layerId] ?: layers.firstOrNull { it.id == layerId } ?: return
            out.add(WhiteboardOp.AddLayer(layer))
            publishedLayerIds.add(layerId)
        }

        fun publishWholeBoard(boardLayers: List<WhiteboardLayer>, boardElements: List<WhiteboardElement>) {
            out.add(WhiteboardOp.ReplaceBoard(boardLayers.toList(), boardElements.toList()))
            publishedLayerIds.clear()
            publishedLayerIds.addAll(boardLayers.map { it.id })
            publishedElementLayers.clear()
            boardElements.forEach { publishedElementLayers[it.id] = it.layerId }
        }

        for (raw in rawOps) {
            when (raw) {
                is WhiteboardOp.AddLayer -> {
                    if (publishedLayerIds.add(raw.layer.id)) {
                        out.add(raw)
                    } else {
                        out.add(WhiteboardOp.UpdateLayer(raw.layer))
                    }
                }

                is WhiteboardOp.UpdateLayer -> {
                    if (publishedLayerIds.add(raw.layer.id)) {
                        out.add(WhiteboardOp.AddLayer(raw.layer))
                    } else {
                        out.add(raw)
                    }
                }

                is WhiteboardOp.RemoveLayer -> {
                    val wasPublished = publishedLayerIds.remove(raw.layerId)
                    removePublishedElementsOnLayer(raw.layerId)
                    if (wasPublished) out.add(raw)
                }

                is WhiteboardOp.AddElement -> {
                    val element = raw.element
                    ensureLayerPublished(element.layerId)
                    out.add(raw)
                    publishedElementLayers[element.id] = element.layerId
                }

                is WhiteboardOp.UpdateElement -> {
                    val element = raw.element
                    ensureLayerPublished(element.layerId)
                    if (element.id in publishedElementLayers) {
                        out.add(raw)
                    } else {
                        out.add(WhiteboardOp.AddElement(element))
                    }
                    publishedElementLayers[element.id] = element.layerId
                }

                is WhiteboardOp.RemoveElement -> {
                    val publishedLayer = publishedElementLayers.remove(raw.elementId)
                    if (publishedLayer != null) {
                        out.add(WhiteboardOp.RemoveElement(raw.elementId, publishedLayer))
                    }
                }

                is WhiteboardOp.ReplaceBoard -> {
                    publishWholeBoard(raw.layers, raw.elements)
                }
            }
        }
        return out
    }

    private fun updatePublishedFromOps(ops: List<WhiteboardOp>) {
        for (op in ops) {
            when (op) {
                is WhiteboardOp.AddLayer -> publishedLayerIds.add(op.layer.id)

                is WhiteboardOp.UpdateLayer -> publishedLayerIds.add(op.layer.id)

                is WhiteboardOp.RemoveLayer -> {
                    publishedLayerIds.remove(op.layerId)
                    removePublishedElementsOnLayer(op.layerId)
                }

                is WhiteboardOp.AddElement -> {
                    publishedLayerIds.add(op.element.layerId)
                    publishedElementLayers[op.element.id] = op.element.layerId
                }

                is WhiteboardOp.UpdateElement -> {
                    publishedLayerIds.add(op.element.layerId)
                    publishedElementLayers[op.element.id] = op.element.layerId
                }

                is WhiteboardOp.RemoveElement -> publishedElementLayers.remove(op.elementId)

                is WhiteboardOp.ReplaceBoard -> {
                    publishedLayerIds.clear()
                    op.layers.forEach { publishedLayerIds.add(it.id) }
                    publishedElementLayers.clear()
                    op.elements.forEach { publishedElementLayers[it.id] = it.layerId }
                }
            }
        }
    }

    private fun removePublishedElementsOnLayer(layerId: String) {
        val iterator = publishedElementLayers.entries.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().value == layerId) iterator.remove()
        }
    }

    private fun orderedLayerIndices(visibleOnly: Boolean): List<Int> =
        layers.indices
            .filter { !visibleOnly || layers[it].visible }
            .sortedWith(compareBy<Int> { layers[it].zOrder }.thenBy { it })

    private fun resolveLayerForWrite(layerId: String?): WhiteboardLayer? {
        if (layerId != null) {
            val layer = layers.firstOrNull { it.id == layerId } ?: return null
            return if (layer.locked) null else layer
        }
        val top = layers.indices
            .sortedWith(compareBy<Int> { layers[it].zOrder }.thenBy { it })
            .lastOrNull() ?: return null
        val layer = layers[top]
        return if (layer.locked) null else layer
    }

    private fun sanitizeBoard(
        rawLayers: List<WhiteboardLayer>,
        rawElements: List<WhiteboardElement>,
    ): Pair<List<WhiteboardLayer>, List<WhiteboardElement>> {
        val seenLayerIds = LinkedHashSet<String>()
        val cleanLayers = ArrayList<WhiteboardLayer>()
        for (layer in rawLayers) {
            val id = layer.id.trim()
            if (id.isEmpty() || !seenLayerIds.add(id)) continue
            cleanLayers.add(layer.copy(id = id, name = layer.name.trim().ifEmpty { id }))
        }
        if (cleanLayers.isEmpty()) {
            cleanLayers.add(
                WhiteboardLayer(
                    id = "$peerId-layer-default",
                    name = DEFAULT_LAYER_NAME,
                    zOrder = 0,
                ),
            )
        }
        val validLayerIds = cleanLayers.map { it.id }.toSet()
        val seenElementIds = LinkedHashSet<String>()
        val cleanElements = ArrayList<WhiteboardElement>()
        for (element in rawElements) {
            val id = element.id.trim()
            if (id.isEmpty() || !seenElementIds.add(id)) continue
            if (element.layerId !in validLayerIds) continue
            if (!isValidElementGeometry(element)) continue
            cleanElements.add(
                element.copy(
                    id = id,
                    points = element.points.toList(),
                    colorHex = sanitizeColor(element.colorHex),
                    strokeWidth = if (element.strokeWidth.isFinite() && element.strokeWidth > 0f) {
                        element.strokeWidth
                    } else {
                        DEFAULT_STROKE_WIDTH
                    },
                    fillHex = sanitizeOptionalColor(element.fillHex),
                    text = element.text.take(MAX_TEXT_LENGTH),
                ),
            )
        }
        return cleanLayers.toList() to cleanElements.toList()
    }

    private fun normalizeRemoteElement(incoming: WhiteboardElement, elementId: String): WhiteboardElement =
        incoming.copy(
            id = elementId,
            points = incoming.points.toList(),
            colorHex = sanitizeColor(incoming.colorHex),
            strokeWidth = if (incoming.strokeWidth.isFinite() && incoming.strokeWidth > 0f) {
                incoming.strokeWidth
            } else {
                DEFAULT_STROKE_WIDTH
            },
            fillHex = sanitizeOptionalColor(incoming.fillHex),
            text = incoming.text.take(MAX_TEXT_LENGTH),
        )

    private fun isValidElementGeometry(element: WhiteboardElement): Boolean {
        val points = element.points
        if (points.isEmpty() || points.any { !it.isFinite() }) return false
        return when (element.kind) {
            WhiteboardShapeKind.STROKE -> points.size >= 2
            WhiteboardShapeKind.ARROW -> points.size >= 2 &&
                (points.first().x != points.last().x ||
                    points.first().y != points.last().y ||
                    points.first().z != points.last().z)
            WhiteboardShapeKind.RECTANGLE,
            WhiteboardShapeKind.STICKY_FRAME -> points.size >= 4
        }
    }

    private fun sanitizeStrokeWidth(value: Float): Float? =
        if (value.isFinite() && value > 0f) value else null

    private fun sanitizeColor(raw: String): String =
        raw.trim().take(MAX_COLOR_LENGTH).ifEmpty { DEFAULT_INK_COLOR }

    private fun sanitizeOptionalColor(raw: String?): String? =
        raw?.trim()?.take(MAX_COLOR_LENGTH)?.takeIf { it.isNotEmpty() }

    private fun normalizePadding(padding: Float): Float =
        if (padding.isFinite() && padding > 0f) padding else 0f

    private fun nextLayerId(): String {
        var candidate: String
        do {
            layerCounter++
            candidate = "$peerId-layer-$layerCounter"
        } while (layers.any { it.id == candidate })
        return candidate
    }

    private fun nextElementId(): String {
        var candidate: String
        do {
            elementCounter++
            candidate = "$peerId-el-$elementCounter"
        } while (elements.any { it.id == candidate })
        return candidate
    }

    private fun appendSvgElement(builder: StringBuilder, element: WhiteboardElement) {
        if (element.points.isEmpty()) return
        val indent = "    "
        when (element.kind) {
            WhiteboardShapeKind.STROKE -> {
                builder.append(indent)
                    .append("<polyline data-id=\"").append(escapeXml(element.id))
                    .append("\" data-kind=\"stroke\" points=\"").append(svgPoints(element.points))
                    .append("\" fill=\"none\" stroke=\"").append(escapeXml(element.colorHex))
                    .append("\" stroke-width=\"").append(formatSvgNumber(element.strokeWidth))
                    .append("\" stroke-linecap=\"round\" stroke-linejoin=\"round\"/>\n")
            }

            WhiteboardShapeKind.ARROW -> {
                builder.append(indent)
                    .append("<g data-id=\"").append(escapeXml(element.id))
                    .append("\" data-kind=\"arrow\">\n")
                builder.append(indent).append("  ")
                    .append("<polyline points=\"").append(svgPoints(element.points))
                    .append("\" fill=\"none\" stroke=\"").append(escapeXml(element.colorHex))
                    .append("\" stroke-width=\"").append(formatSvgNumber(element.strokeWidth))
                    .append("\" stroke-linecap=\"round\" stroke-linejoin=\"round\"/>\n")
                val head = arrowHeadPoints(element)
                if (head != null) {
                    builder.append(indent).append("  ")
                        .append("<polygon points=\"").append(svgPoints(head))
                        .append("\" fill=\"").append(escapeXml(element.colorHex))
                        .append("\" stroke=\"none\"/>\n")
                }
                builder.append(indent).append("</g>\n")
            }

            WhiteboardShapeKind.RECTANGLE -> {
                val fill = element.fillHex ?: "none"
                builder.append(indent)
                    .append("<polygon data-id=\"").append(escapeXml(element.id))
                    .append("\" data-kind=\"rectangle\" points=\"").append(svgPoints(element.points))
                    .append("\" fill=\"").append(escapeXml(fill))
                    .append("\" stroke=\"").append(escapeXml(element.colorHex))
                    .append("\" stroke-width=\"").append(formatSvgNumber(element.strokeWidth))
                    .append("\" stroke-linejoin=\"round\"/>\n")
            }

            WhiteboardShapeKind.STICKY_FRAME -> {
                val bounds = WhiteboardBounds.fromPoints(element.points)
                val fill = element.fillHex ?: DEFAULT_STICKY_FILL
                builder.append(indent)
                    .append("<g data-id=\"").append(escapeXml(element.id))
                    .append("\" data-kind=\"sticky-frame\">\n")
                builder.append(indent).append("  ")
                    .append("<polygon points=\"").append(svgPoints(element.points))
                    .append("\" fill=\"").append(escapeXml(fill))
                    .append("\" stroke=\"").append(escapeXml(element.colorHex))
                    .append("\" stroke-width=\"").append(formatSvgNumber(element.strokeWidth))
                    .append("\" stroke-linejoin=\"round\"/>\n")
                if (element.text.isNotEmpty() && bounds != null) {
                    appendSvgText(builder, element.text, bounds, element.colorHex, indent + "  ")
                }
                builder.append(indent).append("</g>\n")
            }
        }
    }

    private fun appendSvgText(
        builder: StringBuilder,
        text: String,
        bounds: WhiteboardBounds,
        colorHex: String,
        indent: String,
    ) {
        val lines = text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val lineCount = lines.size.coerceAtLeast(1)
        val fontSize = min(
            bounds.height / (lineCount + 1f),
            max(bounds.width * 0.12f, 1f),
        ).coerceAtLeast(1f)
        val lineHeight = fontSize * 1.25f
        val startY = bounds.centerY - lineHeight * lineCount / 2f + fontSize
        builder.append(indent)
            .append("<text x=\"").append(formatSvgNumber(bounds.centerX))
            .append("\" y=\"").append(formatSvgNumber(startY))
            .append("\" fill=\"").append(escapeXml(colorHex))
            .append("\" font-family=\"sans-serif\" font-size=\"").append(formatSvgNumber(fontSize))
            .append("\" text-anchor=\"middle\">\n")
        lines.forEachIndexed { index, line ->
            val y = startY + lineHeight * index
            builder.append(indent).append("  <tspan x=\"").append(formatSvgNumber(bounds.centerX))
                .append("\" y=\"").append(formatSvgNumber(y)).append("\">")
                .append(escapeXml(line)).append("</tspan>\n")
        }
        builder.append(indent).append("</text>\n")
    }

    private fun svgPoints(points: List<WhiteboardPoint>): String =
        points.joinToString(" ") { point ->
            "${formatSvgNumber(point.x)},${formatSvgNumber(point.y)}"
        }

    private fun arrowHeadPoints(element: WhiteboardElement): List<WhiteboardPoint>? {
        val points = element.points
        if (points.size < 2) return null
        val tip = points.last()
        var baseIndex = points.size - 2
        var previous = points[baseIndex]
        while (baseIndex > 0 && previous.x == tip.x && previous.y == tip.y) {
            baseIndex--
            previous = points[baseIndex]
        }
        val dx = tip.x - previous.x
        val dy = tip.y - previous.y
        val length2d = sqrt(dx.toDouble() * dx.toDouble() + dy.toDouble() * dy.toDouble())
        if (length2d <= 1e-6) return null
        val ux = dx / length2d
        val uy = dy / length2d
        val segmentLength = length2d.toFloat()
        val headLength = min(
            segmentLength * 0.35f,
            max(segmentLength * 0.12f, element.strokeWidth * 4f),
        )
        val halfWidth = headLength * 0.5f
        val baseX = tip.x - ux * headLength
        val baseY = tip.y - uy * headLength
        val perpX = -uy
        val perpY = ux
        return listOf(
            WhiteboardPoint(tip.x, tip.y, tip.z),
            WhiteboardPoint(
                (baseX + perpX * halfWidth).toFloat(),
                (baseY + perpY * halfWidth).toFloat(),
                tip.z,
            ),
            WhiteboardPoint(
                (baseX - perpX * halfWidth).toFloat(),
                (baseY - perpY * halfWidth).toFloat(),
                tip.z,
            ),
        )
    }

    companion object {
        /** Maximum retained undo and redo steps. */
        const val MAX_HISTORY = 50

        /** Maximum delta batches retained in memory for relay. */
        const val MAX_DELTA_LOG = 10_000

        const val DEFAULT_LAYER_NAME = "Default"
        const val DEFAULT_INK_COLOR = "#FF2E58"
        const val DEFAULT_STICKY_FILL = "#1B2233"
        const val DEFAULT_STROKE_WIDTH = 1.0f
        const val DEFAULT_SIMPLIFY_EPSILON = 0.01f
        const val DEFAULT_HIT_PADDING = 0.01f
        const val MAX_TEXT_LENGTH = 4096
        const val DEFAULT_SVG_TITLE = "Blood Aura Spatial Whiteboard"

        private const val MAX_COLOR_LENGTH = 64
        private const val DISTANCE_EPSILON_SQ = 1e-18

        /**
         * Pure Ramer-Douglas-Peucker simplification for 3D polylines.
         *
         * Non-finite points are discarded. For non-positive or non-finite
         * [epsilon] the finite input is returned unchanged. Endpoints are
         * always retained, the implementation is iterative (safe for very long
         * hand-tracked strokes) and every discarded point is within [epsilon]
         * of the returned polyline.
         */
        fun simplifyStroke(points: List<WhiteboardPoint>, epsilon: Float): List<WhiteboardPoint> {
            val finite = points.filter { it.isFinite() }
            if (finite.size <= 2) return finite.toList()
            val tolerance = if (epsilon.isFinite() && epsilon > 0f) epsilon.toDouble() else 0.0
            if (tolerance <= 0.0) return finite.toList()

            val keep = BooleanArray(finite.size)
            keep[0] = true
            keep[finite.size - 1] = true
            val stack = ArrayDeque<IntArray>()
            stack.addLast(intArrayOf(0, finite.size - 1))
            while (stack.isNotEmpty()) {
                val range = stack.removeLast()
                val start = range[0]
                val end = range[1]
                if (end - start <= 1) continue
                var farthestIndex = -1
                var farthestDistance = 0.0
                for (index in start + 1 until end) {
                    val distance = perpendicularDistance(finite[index], finite[start], finite[end])
                    if (distance > farthestDistance) {
                        farthestDistance = distance
                        farthestIndex = index
                    }
                }
                if (farthestIndex > start && farthestDistance > tolerance) {
                    keep[farthestIndex] = true
                    stack.addLast(intArrayOf(start, farthestIndex))
                    stack.addLast(intArrayOf(farthestIndex, end))
                }
            }
            val simplified = ArrayList<WhiteboardPoint>(finite.size)
            for (index in finite.indices) {
                if (keep[index]) simplified.add(finite[index])
            }
            return simplified
        }

        /** Runs [simplifyStroke] and reports original/simplified point counts. */
        fun simplifyStrokeDetailed(points: List<WhiteboardPoint>, epsilon: Float): StrokeSimplification {
            val finiteCount = points.count { it.isFinite() }
            val simplified = simplifyStroke(points, epsilon)
            return StrokeSimplification(
                points = simplified,
                originalPointCount = finiteCount,
                simplifiedPointCount = simplified.size,
            )
        }

        /**
         * Maximum distance from any finite point in [points] to the nearest
         * segment of [simplified]. Useful for asserting RDP fidelity.
         */
        fun maxDeviation(points: List<WhiteboardPoint>, simplified: List<WhiteboardPoint>): Float {
            val source = points.filter { it.isFinite() }
            val target = simplified.filter { it.isFinite() }
            if (source.isEmpty()) return 0f
            if (target.isEmpty()) return Float.POSITIVE_INFINITY
            var worst = 0.0
            for (point in source) {
                var nearest = Double.POSITIVE_INFINITY
                if (target.size == 1) {
                    nearest = distance3D(point, target[0])
                } else {
                    for (index in 0 until target.size - 1) {
                        val distance = perpendicularDistance(point, target[index], target[index + 1])
                        if (distance < nearest) nearest = distance
                    }
                }
                if (nearest > worst) worst = nearest
            }
            return worst.toFloat()
        }

        /** Tight bounding box of an element's points, or null when none are finite. */
        fun boundsOf(element: WhiteboardElement): WhiteboardBounds? =
            WhiteboardBounds.fromPoints(element.points)

        /** Escapes text for XML text nodes and attribute values, replacing illegal chars. */
        fun escapeXml(value: String): String {
            val out = StringBuilder(value.length + 16)
            var index = 0
            while (index < value.length) {
                val codePoint = value.codePointAt(index)
                when (codePoint) {
                    '&'.code -> out.append("&amp;")
                    '<'.code -> out.append("&lt;")
                    '>'.code -> out.append("&gt;")
                    '"'.code -> out.append("&quot;")
                    '\''.code -> out.append("&apos;")
                    else -> {
                        val valid = codePoint == 0x9 || codePoint == 0xA || codePoint == 0xD ||
                            codePoint in 0x20..0xD7FF ||
                            codePoint in 0xE000..0xFFFD ||
                            codePoint in 0x10000..0x10FFFF
                        if (valid) out.appendCodePoint(codePoint) else out.append('\uFFFD')
                    }
                }
                index += Character.charCount(codePoint)
            }
            return out.toString()
        }

        /** Locale-independent SVG number formatting (up to 3 decimals, no trailing zeros). */
        fun formatSvgNumber(value: Float): String {
            if (!value.isFinite()) return "0"
            val rounded = Math.round(value * 1000.0) / 1000.0
            if (rounded == 0.0) return "0"
            val text = String.format(Locale.US, "%.3f", rounded)
            return text.trimEnd('0').trimEnd('.').ifEmpty { "0" }
        }

        private fun perpendicularDistance(
            point: WhiteboardPoint,
            start: WhiteboardPoint,
            end: WhiteboardPoint,
        ): Double {
            val px = point.x.toDouble()
            val py = point.y.toDouble()
            val pz = point.z.toDouble()
            val ax = start.x.toDouble()
            val ay = start.y.toDouble()
            val az = start.z.toDouble()
            val vx = end.x.toDouble() - ax
            val vy = end.y.toDouble() - ay
            val vz = end.z.toDouble() - az
            val wx = px - ax
            val wy = py - ay
            val wz = pz - az
            val lengthSquared = vx * vx + vy * vy + vz * vz
            if (lengthSquared <= DISTANCE_EPSILON_SQ) {
                return sqrt(wx * wx + wy * wy + wz * wz)
            }
            var t = (wx * vx + wy * vy + wz * vz) / lengthSquared
            if (t < 0.0) t = 0.0 else if (t > 1.0) t = 1.0
            val dx = wx - t * vx
            val dy = wy - t * vy
            val dz = wz - t * vz
            return sqrt(dx * dx + dy * dy + dz * dz)
        }

        private fun distance3D(a: WhiteboardPoint, b: WhiteboardPoint): Double {
            val dx = a.x.toDouble() - b.x.toDouble()
            val dy = a.y.toDouble() - b.y.toDouble()
            val dz = a.z.toDouble() - b.z.toDouble()
            return sqrt(dx * dx + dy * dy + dz * dz)
        }
    }
}
