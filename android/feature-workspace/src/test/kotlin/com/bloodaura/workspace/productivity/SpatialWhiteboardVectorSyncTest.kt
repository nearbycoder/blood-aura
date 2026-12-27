package com.bloodaura.workspace.productivity

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.cos
import kotlin.math.sin

class SpatialWhiteboardVectorSyncTest {

    private fun engine(
        peerId: String = "peer-a",
        initialLayers: List<WhiteboardLayer> = emptyList(),
        initialElements: List<WhiteboardElement> = emptyList(),
    ): SpatialWhiteboardVectorSync = SpatialWhiteboardVectorSync(
        peerId = peerId,
        clock = { 1_000L },
        initialLayers = initialLayers,
        initialElements = initialElements,
    )

    private fun pt(x: Float, y: Float, z: Float = 0f): WhiteboardPoint = WhiteboardPoint(x, y, z)

    private fun parseXml(xml: String): Document {
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = true
        return factory.newDocumentBuilder().parse(ByteArrayInputStream(xml.toByteArray(Charsets.UTF_8)))
    }

    /**
     * Deterministic synthetic hand-tracked pinch stroke: a looping gesture with
     * per-sample tracking jitter, mirroring 120 Hz XR hand samples.
     */
    private fun handTrackedStroke(
        seed: Long = 7L,
        count: Int = 120,
        jitter: Float = 0.01f,
        loops: Float = 1.5f,
    ): List<WhiteboardPoint> {
        var state = seed and 0xFFFFFFFFL
        fun nextUnit(): Float {
            state = (state * 1_664_525L + 1_013_904_223L) and 0xFFFFFFFFL
            return state.toFloat() / 4_294_967_296f
        }
        return List(count) { index ->
            val t = index.toFloat() / (count - 1).toFloat()
            val angle = t * (Math.PI.toFloat() * 2f * loops)
            val x = 0.5f * t + 0.25f * sin(angle) + (nextUnit() - 0.5f) * jitter
            val y = 0.25f * cos(angle) + (nextUnit() - 0.5f) * jitter
            val z = (nextUnit() - 0.5f) * jitter
            WhiteboardPoint(x, y, z)
        }
    }

    private fun reductionPercent(original: Int, simplified: Int): Double =
        (original - simplified) * 100.0 / original.toDouble()

    // ── Ramer-Douglas-Peucker simplification ──────────────────────────────

    @Test
    fun simplifyStroke_keepsEndpointsAndRemovesCollinearPoints() {
        val points = (0..20).map { pt(it.toFloat(), it * 2f) }
        val simplified = simplifyStroke(points, 0.01f)
        assertEquals(listOf(points.first(), points.last()), simplified)
    }

    @Test
    fun simplifyStroke_preservesSharpCorners() {
        val horizontal = (0..10).map { pt(it.toFloat(), 0f) }
        val vertical = (1..10).map { pt(10f, it.toFloat()) }
        val corner = pt(10f, 0f)
        val points = horizontal + vertical
        val simplified = simplifyStroke(points, 0.01f)
        assertEquals(points.first(), simplified.first())
        assertEquals(points.last(), simplified.last())
        assertTrue("Corner should be retained", simplified.contains(corner))
        assertEquals(3, simplified.size)
    }

    @Test
    fun simplifyStroke_shortAndEmptyInputs() {
        assertTrue(simplifyStroke(emptyList(), 0.1f).isEmpty())
        val single = listOf(pt(1f, 2f))
        assertEquals(single, simplifyStroke(single, 0.1f))
        val pair = listOf(pt(0f, 0f), pt(5f, 5f))
        assertEquals(pair, simplifyStroke(pair, 0.1f))
    }

    @Test
    fun simplifyStroke_filtersNonFinitePoints() {
        val points = listOf(
            pt(0f, 0f),
            pt(Float.NaN, 1f),
            pt(1f, 1f),
            pt(2f, 0f),
            pt(3f, Float.POSITIVE_INFINITY),
        )
        assertEquals(
            listOf(pt(0f, 0f), pt(1f, 1f), pt(2f, 0f)),
            simplifyStroke(points, 0f),
        )
        assertEquals(
            listOf(pt(0f, 0f), pt(1f, 1f), pt(2f, 0f)),
            simplifyStroke(points, -1f),
        )
        assertEquals(
            listOf(pt(0f, 0f), pt(1f, 1f), pt(2f, 0f)),
            simplifyStroke(points, Float.NaN),
        )
    }

    @Test
    fun simplifyStroke_handTrackedPinchStroke_compressesWithinTargetRange() {
        val original = handTrackedStroke(seed = 7L, count = 120, jitter = 0.01f)
        val epsilon = SpatialWhiteboardVectorSync.DEFAULT_SIMPLIFY_EPSILON
        val simplified = simplifyStroke(original, epsilon)
        val reduction = reductionPercent(original.size, simplified.size)

        assertTrue("Expected 60-85% compression, got $reduction%", reduction in 60.0..85.0)
        assertEquals(original.first(), simplified.first())
        assertEquals(original.last(), simplified.last())
        assertTrue(simplified.size < original.size)
        assertTrue(
            "Max deviation must stay within epsilon",
            SpatialWhiteboardVectorSync.maxDeviation(original, simplified) <= epsilon + 1e-6f,
        )
    }

    @Test
    fun simplifyStroke_largerEpsilonNeverIncreasesPointCountAndKeepsFidelity() {
        val original = handTrackedStroke(seed = 11L, count = 180, jitter = 0.012f)
        val coarse = simplifyStroke(original, 0.02f)
        val finer = simplifyStroke(original, 0.008f)
        assertTrue(finer.size >= coarse.size)
        assertTrue(
            SpatialWhiteboardVectorSync.maxDeviation(original, coarse) <= 0.02f + 1e-6f,
        )
        assertTrue(
            SpatialWhiteboardVectorSync.maxDeviation(original, finer) <= 0.008f + 1e-6f,
        )
    }

    @Test
    fun simplifyStroke_threeDimensionalDistanceIsUsed() {
        // A point lifted only in Z must be measured in 3D, not projected onto XY.
        val points = listOf(pt(0f, 0f, 0f), pt(5f, 0f, 0.5f), pt(10f, 0f, 0f))
        assertEquals(points, simplifyStroke(points, 0.4f))
        val flattened = simplifyStroke(points, 0.6f)
        assertEquals(listOf(points.first(), points.last()), flattened)
    }

    @Test
    fun simplifyStrokeDetailed_reportsCompressionMetrics() {
        val points = (0..100).map { pt(it.toFloat(), 0f) }
        val result = SpatialWhiteboardVectorSync.simplifyStrokeDetailed(points, 0.01f)
        assertEquals(101, result.originalPointCount)
        assertEquals(2, result.simplifiedPointCount)
        assertEquals(99, result.removedPointCount)
        assertEquals(99f / 101f, result.reductionRatio, 1e-6f)
        assertEquals(99f * 100f / 101f, result.reductionPercent, 1e-4f)
        assertEquals(2f * 100f / 101f, result.retainedPercent, 1e-4f)
        assertEquals(listOf(points.first(), points.last()), result.points)
    }

    @Test
    fun simplifyStroke_isIterativeForVeryLongStrokes() {
        val points = (0..4000).map { index ->
            pt(index.toFloat(), if (index % 2 == 0) 0f else 5f)
        }
        val simplified = simplifyStroke(points, 10f)
        assertEquals(listOf(points.first(), points.last()), simplified)
    }

    @Test
    fun topLevelSimplifyStroke_matchesCompanion() {
        val points = listOf(pt(0f, 0f), pt(1f, 0.05f), pt(2f, 0f), pt(3f, 0.05f), pt(4f, 0f))
        assertEquals(
            SpatialWhiteboardVectorSync.simplifyStroke(points, 0.2f),
            simplifyStroke(points, 0.2f),
        )
    }

    // ── Bounds & geometry helpers ─────────────────────────────────────────

    @Test
    fun bounds_fromPoints_containsIntersectsAndUnion() {
        val bounds = WhiteboardBounds.fromPoints(
            listOf(pt(0f, 0f, 0f), pt(10f, 20f, 5f), pt(Float.NaN, 0f)),
        )!!
        assertEquals(0f, bounds.minX, 0f)
        assertEquals(10f, bounds.maxX, 0f)
        assertEquals(10f, bounds.width, 0f)
        assertEquals(20f, bounds.height, 0f)
        assertEquals(5f, bounds.depth, 0f)
        assertEquals(5f, bounds.centerX, 0f)
        assertEquals(10f, bounds.centerY, 0f)
        assertEquals(2.5f, bounds.centerZ, 0f)

        assertTrue(bounds.contains(pt(5f, 10f, 2f)))
        assertFalse(bounds.contains(pt(-0.5f, 10f, 2f)))
        assertTrue(bounds.contains(pt(-0.5f, 10f, 2f), padding = 1f))
        assertFalse(bounds.contains(pt(Float.NaN, 10f, 2f)))

        val overlapping = WhiteboardBounds(8f, 15f, 0f, 20f, 30f, 10f)
        assertTrue(bounds.intersects(overlapping))
        assertFalse(bounds.intersects(WhiteboardBounds(11f, 0f, 0f, 12f, 1f, 0f)))
        assertTrue(bounds.intersects(WhiteboardBounds(11f, 0f, 0f, 12f, 1f, 0f), padding = 1f))

        assertTrue(bounds.containsBounds(WhiteboardBounds(1f, 1f, 0f, 2f, 2f, 0f)))
        assertFalse(bounds.containsBounds(overlapping))

        val expanded = bounds.expanded(2f)
        assertEquals(-2f, expanded.minX, 0f)
        assertEquals(12f, expanded.maxX, 0f)
        assertEquals(7f, expanded.maxZ, 0f)

        val union = bounds.union(overlapping)
        assertEquals(0f, union.minX, 0f)
        assertEquals(20f, union.maxX, 0f)
        assertEquals(30f, union.maxY, 0f)
        assertEquals(10f, union.maxZ, 0f)
    }

    @Test
    fun bounds_fromPoints_returnsNullWhenNoFinitePoints() {
        assertNull(WhiteboardBounds.fromPoints(emptyList()))
        assertNull(WhiteboardBounds.fromPoints(listOf(pt(Float.NaN, 0f), pt(0f, Float.POSITIVE_INFINITY))))
    }

    @Test
    fun bounds_rejectsInvertedBox() {
        assertThrows(IllegalArgumentException::class.java) {
            WhiteboardBounds(10f, 0f, 0f, 0f, 10f, 0f)
        }
    }

    @Test
    fun point_distanceAndFiniteChecks() {
        assertTrue(pt(0f, 0f, 0f).distanceTo(pt(3f, 4f, 0f)) == 5f)
        assertTrue(pt(0f, 0f, 0f).distanceTo(pt(2f, 3f, 6f)) == 7f)
        assertFalse(pt(Float.NaN, 0f).isFinite())
        assertFalse(pt(0f, Float.NEGATIVE_INFINITY).isFinite())
        assertTrue(pt(0f, 0f, 0f).isFinite())
    }

    // ── Layers & initial state ────────────────────────────────────────────

    @Test
    fun newEngine_hasDefaultLayerAndEmptyState() {
        val board = engine()
        val state = board.state.value
        assertEquals(1, state.layers.size)
        val layer = state.layers.single()
        assertEquals("peer-a-layer-default", layer.id)
        assertEquals(SpatialWhiteboardVectorSync.DEFAULT_LAYER_NAME, layer.name)
        assertEquals(0, layer.zOrder)
        assertTrue(layer.visible)
        assertFalse(layer.locked)
        assertTrue(state.elements.isEmpty())
        assertTrue(state.visibleElements.isEmpty())
        assertEquals(0L, state.revision)
        assertEquals("init", state.lastAction)
        assertFalse(state.canUndo)
        assertFalse(state.canRedo)
        assertTrue(board.deltaLog.isEmpty())
        assertEquals("peer-a", board.peerId)
    }

    @Test
    fun peerId_blankFallsBackToLocal() {
        val board = SpatialWhiteboardVectorSync(peerId = "   ")
        assertEquals("local", board.peerId)
        assertEquals("local-layer-default", board.state.value.layers.single().id)
    }

    @Test
    fun addLayer_validatesNamesAndIdsAndAssignsZOrder() {
        val board = engine()
        val notes = board.addLayer("Notes")!!
        assertEquals("peer-a-layer-1", notes.id)
        assertEquals("Notes", notes.name)
        assertEquals(1, notes.zOrder)
        assertTrue(notes.visible)
        assertFalse(notes.locked)

        val sketch = board.addLayer("Sketch", zOrder = 5, visible = false, locked = true)!!
        assertEquals("peer-a-layer-2", sketch.id)
        assertEquals(5, sketch.zOrder)
        assertFalse(sketch.visible)
        assertTrue(sketch.locked)

        assertNull(board.addLayer("   "))
        assertNull(board.addLayer("notes"))
        assertNull(board.addLayer("Other", layerId = "peer-a-layer-1"))
        assertNull(board.addLayer("Other", layerId = "   "))

        val custom = board.addLayer("Custom", layerId = "custom-id", zOrder = 9)!!
        assertEquals("custom-id", custom.id)
        assertEquals(4, board.state.value.layers.size)
    }

    @Test
    fun updateLayer_renamesReordersTogglesVisibilityAndLock() {
        val board = engine()
        val id = board.state.value.layers.single().id
        assertTrue(
            board.updateLayer(id, name = "Ink", zOrder = 3, visible = false, locked = true),
        )
        val updated = board.state.value.layers.single()
        assertEquals("Ink", updated.name)
        assertEquals(3, updated.zOrder)
        assertFalse(updated.visible)
        assertTrue(updated.locked)

        // Metadata edits remain possible while locked so the layer can be unlocked.
        assertTrue(board.setLayerLocked(id, false))
        assertTrue(board.renameLayer(id, "Base"))
        assertTrue(board.setLayerVisible(id, true))
        assertTrue(board.setLayerZOrder(id, -2))
        val restored = board.state.value.layers.single()
        assertEquals("Base", restored.name)
        assertFalse(restored.locked)
        assertTrue(restored.visible)
        assertEquals(-2, restored.zOrder)

        board.addLayer("Other")
        assertFalse(board.updateLayer(id, name=" "))
        assertFalse(board.updateLayer(id, name = "other"))
        assertFalse(board.updateLayer("missing", name = "Nope"))
    }

    @Test
    fun layersInRenderOrder_sortsByZOrderAndFiltersHidden() {
        val board = engine()
        board.addLayer("Top", zOrder = 5)
        board.addLayer("Hidden", zOrder = 10, visible = false)
        board.addLayer("Bottom", zOrder = -2)
        assertEquals(
            listOf("Bottom", "Default", "Top", "Hidden"),
            board.layersInRenderOrder().map { it.name },
        )
        assertEquals(
            listOf("Bottom", "Default", "Top"),
            board.layersInRenderOrder(visibleOnly = true).map { it.name },
        )
    }

    @Test
    fun initialLayersAndElements_areSanitized() {
        val layer = WhiteboardLayer("l1", " Ink ", zOrder = 2)
        val duplicateLayer = WhiteboardLayer("l1", "Duplicate")
        val blankLayer = WhiteboardLayer("   ", "Blank")
        val good = WhiteboardElement(
            id = "e1",
            layerId = "l1",
            kind = WhiteboardShapeKind.STROKE,
            points = listOf(pt(0f, 0f), pt(1f, 0f)),
            colorHex = "   ",
            strokeWidth = 0f,
        )
        val missingLayer = WhiteboardElement(
            id = "e2",
            layerId = "nope",
            kind = WhiteboardShapeKind.STROKE,
            points = listOf(pt(0f, 0f), pt(1f, 0f)),
        )
        val badGeometry = WhiteboardElement(
            id = "e3",
            layerId = "l1",
            kind = WhiteboardShapeKind.STROKE,
            points = listOf(pt(0f, 0f)),
        )
        val duplicateElement = WhiteboardElement(
            id = "e1",
            layerId = "l1",
            kind = WhiteboardShapeKind.ARROW,
            points = listOf(pt(0f, 0f), pt(2f, 2f)),
        )
        val board = engine(
            initialLayers = listOf(layer, duplicateLayer, blankLayer),
            initialElements = listOf(good, missingLayer, badGeometry, duplicateElement),
        )
        val state = board.state.value
        assertEquals(listOf("l1"), state.layers.map { it.id })
        assertEquals("Ink", state.layers.single().name)
        assertEquals(2, state.layers.single().zOrder)
        assertEquals(listOf("e1"), state.elements.map { it.id })
        val kept = state.elements.single()
        assertEquals(WhiteboardShapeKind.STROKE, kept.kind)
        assertEquals("#FF2E58", kept.colorHex)
        assertEquals(1f, kept.strokeWidth, 0f)
        assertEquals(2, kept.points.size)
    }

    @Test
    fun removeLayer_removesItsElementsAndRejectsLastOrLocked() {
        val board = engine()
        val defaultLayerId = board.state.value.layers.single().id
        val second = board.addLayer("Second")!!
        val stroke = board.addStroke(listOf(pt(0f, 0f), pt(1f, 0f)))!!
        assertEquals(second.id, stroke.layerId)

        assertTrue(board.removeLayer(second.id))
        assertTrue(board.state.value.elements.isEmpty())
        assertEquals(1, board.state.value.layers.size)
        assertFalse(board.removeLayer(defaultLayerId))

        val third = board.addLayer("Third", locked = true)!!
        assertFalse(board.removeLayer(third.id))
        assertTrue(board.setLayerLocked(third.id, false))
        assertTrue(board.removeLayer(third.id))
        assertFalse(board.removeLayer("missing"))
    }

    // ── Shape creation ────────────────────────────────────────────────────

    @Test
    fun addStroke_simplifiesByDefaultAndCanBeDisabled() {
        val board = engine()
        val raw = handTrackedStroke(seed = 7L, count = 120, jitter = 0.01f)
        val simplified = board.addStroke(raw)!!
        assertEquals(WhiteboardShapeKind.STROKE, simplified.kind)
        assertEquals("#FF2E58", simplified.colorHex)
        assertEquals(1f, simplified.strokeWidth, 0f)
        assertTrue(simplified.points.size < raw.size)
        val reduction = reductionPercent(raw.size, simplified.points.size)
        assertTrue("Expected 60-85% compression, got $reduction%", reduction in 60.0..85.0)

        val unsimplified = board.addStroke(raw, simplify = false)!!
        assertEquals(raw, unsimplified.points)
        assertEquals(120, unsimplified.points.size)
    }

    @Test
    fun addStroke_rejectsInvalidInputs() {
        val board = engine()
        assertNull(board.addStroke(emptyList()))
        assertNull(board.addStroke(listOf(pt(1f, 1f))))
        assertNull(board.addStroke(listOf(pt(1f, 1f), pt(1f, 1f))))
        assertNull(board.addStroke(listOf(pt(Float.NaN, 0f), pt(0f, 1f))))
        assertNull(board.addStroke(listOf(pt(0f, 0f), pt(1f, 1f)), strokeWidth = 0f))
        assertNull(board.addStroke(listOf(pt(0f, 0f), pt(1f, 1f)), strokeWidth = Float.NaN))
        assertNull(board.addStroke(listOf(pt(0f, 0f), pt(1f, 1f)), layerId = "missing"))
        assertTrue(board.state.value.elements.isEmpty())
        assertTrue(board.deltaLog.isEmpty())
        assertEquals(0, board.state.value.undoDepth)
    }

    @Test
    fun addStroke_targetsExplicitLayerOrTopmostLayer() {
        val board = engine()
        val bottom = board.state.value.layers.single().id
        val top = board.addLayer("Top", zOrder = 2)!!
        val first = board.addStroke(listOf(pt(0f, 0f), pt(1f, 0f)))!!
        assertEquals(top.id, first.layerId)
        val second = board.addStroke(listOf(pt(0f, 1f), pt(1f, 1f)), layerId = bottom)!!
        assertEquals(bottom, second.layerId)
    }

    @Test
    fun addArrow_createsDirectedTwoPointElement() {
        val board = engine()
        val from = pt(0f, 0f)
        val to = pt(3f, 4f)
        val arrow = board.addArrow(from, to, colorHex = "#00AAFF", strokeWidth = 2f)!!
        assertEquals(WhiteboardShapeKind.ARROW, arrow.kind)
        assertEquals(listOf(from, to), arrow.points)
        assertEquals("#00AAFF", arrow.colorHex)
        assertEquals(2f, arrow.strokeWidth, 0f)
        assertFalse(arrow.isClosed)
        assertTrue(board.state.value.elements.single().isClosed.not())

        assertNull(board.addArrow(pt(1f, 1f), pt(1f, 1f)))
        assertNull(board.addArrow(pt(Float.NaN, 0f), pt(1f, 1f)))
        assertNull(board.addArrow(pt(0f, 0f), pt(1f, 1f), strokeWidth = -1f))
        assertEquals(1, board.state.value.elements.size)
    }

    @Test
    fun addRectangle_storesFourCornersFromDiagonal() {
        val board = engine()
        val rect = board.addRectangle(
            cornerA = pt(1f, 2f, 0.5f),
            cornerB = pt(5f, 8f, 1.5f),
            fillHex = "#123456",
            colorHex = "#ABCDEF",
            strokeWidth = 1.5f,
        )!!
        assertEquals(WhiteboardShapeKind.RECTANGLE, rect.kind)
        assertEquals(
            listOf(pt(1f, 2f, 0.5f), pt(5f, 2f, 0.5f), pt(5f, 8f, 1.5f), pt(1f, 8f, 1.5f)),
            rect.points,
        )
        assertEquals("#123456", rect.fillHex)
        assertEquals("#ABCDEF", rect.colorHex)
        assertEquals(1.5f, rect.strokeWidth, 0f)
        assertTrue(rect.isClosed)
        assertEquals(4f, rect.bounds!!.width, 0f)
        assertEquals(6f, rect.bounds!!.height, 0f)

        assertNull(board.addRectangle(pt(0f, 0f), pt(0f, 5f)))
        assertNull(board.addRectangle(pt(0f, 0f), pt(5f, 0f)))
        assertNull(board.addRectangle(pt(Float.NaN, 0f), pt(5f, 5f)))
    }

    @Test
    fun addStickyFrame_centersCornersAndText() {
        val board = engine()
        val sticky = board.addStickyFrame(
            center = pt(10f, 20f, 1f),
            width = 4f,
            height = 2f,
            text = "  Hello  ",
            fillHex = "#ABCDEF",
        )!!
        assertEquals(WhiteboardShapeKind.STICKY_FRAME, sticky.kind)
        assertEquals("Hello", sticky.text)
        assertEquals(
            listOf(pt(8f, 19f, 1f), pt(12f, 19f, 1f), pt(12f, 21f, 1f), pt(8f, 21f, 1f)),
            sticky.points,
        )
        assertEquals("#ABCDEF", sticky.fillHex)
        assertEquals("#FF2E58", sticky.colorHex)
        assertTrue(sticky.isClosed)

        assertNull(board.addStickyFrame(pt(0f, 0f), 0f, 2f))
        assertNull(board.addStickyFrame(pt(0f, 0f), 2f, -1f))
        assertNull(board.addStickyFrame(pt(Float.NaN, 0f), 2f, 2f))
    }

    // ── Element mutation & locking ────────────────────────────────────────

    @Test
    fun updateElement_andMoveElement_mutateGeometryPreservingCreatedAt() {
        var now = 100L
        val board = SpatialWhiteboardVectorSync(peerId = "peer-a", clock = { now })
        val stroke = board.addStroke(listOf(pt(0f, 0f), pt(10f, 0f)))!!
        assertEquals(100L, stroke.createdAtMs)
        assertEquals(100L, stroke.updatedAtMs)

        now = 200L
        val updated = stroke.copy(
            colorHex = "#00FF00",
            strokeWidth = 2.5f,
            points = listOf(pt(0f, 0f), pt(10f, 0f), pt(10f, 10f)),
        )
        assertTrue(board.updateElement(updated))
        val stored = board.state.value.elementById(stroke.id)!!
        assertEquals("#00FF00", stored.colorHex)
        assertEquals(2.5f, stored.strokeWidth, 0f)
        assertEquals(3, stored.points.size)
        assertEquals(100L, stored.createdAtMs)
        assertEquals(200L, stored.updatedAtMs)

        now = 300L
        assertTrue(board.moveElement(stroke.id, 5f, -2f, 1f))
        val moved = board.state.value.elementById(stroke.id)!!
        assertEquals(pt(5f, -2f, 1f), moved.points[0])
        assertEquals(pt(15f, -2f, 1f), moved.points[1])
        assertEquals(pt(15f, 8f, 1f), moved.points[2])
        assertEquals(100L, moved.createdAtMs)
        assertEquals(300L, moved.updatedAtMs)

        assertFalse(board.moveElement(stroke.id, Float.NaN, 0f))
        assertFalse(board.updateElement(stroke.copy(id = "missing")))
        assertTrue(board.moveElement(stroke.id, 0f, 0f, 0f))
    }

    @Test
    fun updateElement_rejectsInvalidGeometry() {
        val board = engine()
        val stroke = board.addStroke(listOf(pt(0f, 0f), pt(2f, 0f)))!!
        assertFalse(board.updateElement(stroke.copy(points = emptyList())))
        assertFalse(board.updateElement(stroke.copy(points = listOf(pt(0f, 0f)))))
        assertFalse(board.updateElement(stroke.copy(strokeWidth = 0f)))
        assertFalse(board.updateElement(stroke.copy(layerId = "missing")))
        val arrow = board.addArrow(pt(0f, 0f), pt(1f, 1f))!!
        assertFalse(board.updateElement(arrow.copy(points = listOf(pt(1f, 1f), pt(1f, 1f)))))
        assertEquals(2, board.state.value.elements.size)
    }

    @Test
    fun lockedLayer_blocksContentEditsButNotUnlock() {
        val board = engine()
        val layerId = board.state.value.layers.single().id
        val stroke = board.addStroke(listOf(pt(0f, 0f), pt(2f, 0f)))!!
        assertEquals(1, board.state.value.elements.size)

        assertTrue(board.setLayerLocked(layerId, true))
        assertFalse(board.updateElement(stroke.copy(colorHex = "#FFFFFF")))
        assertFalse(board.moveElement(stroke.id, 1f, 0f))
        assertFalse(board.deleteElement(stroke.id))
        assertTrue(board.deleteElements(listOf(stroke.id)).isEmpty())
        assertNull(board.addStroke(listOf(pt(0f, 5f), pt(5f, 5f))))
        assertNull(board.addArrow(pt(0f, 5f), pt(5f, 5f)))
        assertNull(board.addRectangle(pt(0f, 5f), pt(5f, 8f)))
        assertNull(board.addStickyFrame(pt(0f, 5f), 2f, 2f))
        assertEquals(1, board.state.value.elements.size)

        // Undo still works with locked layers (history restoration bypasses lock).
        assertTrue(board.setLayerLocked(layerId, false))
        assertTrue(board.updateElement(stroke.copy(colorHex = "#FFFFFF")))
        assertEquals("#FFFFFF", board.state.value.elementById(stroke.id)!!.colorHex)
    }

    @Test
    fun updateElement_rejectsLockedTargetLayer() {
        val board = engine()
        val baseId = board.state.value.layers.single().id
        val stroke = board.addStroke(listOf(pt(0f, 0f), pt(2f, 0f)), layerId = baseId)!!
        val top = board.addLayer("Top", zOrder = 5, locked = true)!!
        assertFalse(board.updateElement(stroke.copy(layerId = top.id)))
        assertEquals(baseId, board.state.value.elementById(stroke.id)!!.layerId)
        assertTrue(board.updateElement(stroke.copy(colorHex = "#111111")))
    }

    @Test
    fun deleteElement_andDeleteElements_skipLockedLayers() {
        val board = engine()
        val defaultId = board.state.value.layers.single().id
        val top = board.addLayer("Top", zOrder = 1)!!
        val onTop = board.addStroke(listOf(pt(0f, 0f), pt(1f, 0f)))!!
        val onDefault = board.addStroke(listOf(pt(0f, 1f), pt(1f, 1f)), layerId = defaultId)!!
        assertEquals(top.id, onTop.layerId)

        assertTrue(board.setLayerLocked(top.id, true))
        assertFalse(board.deleteElement(onTop.id))
        val removed = board.deleteElements(listOf(onTop.id, onDefault.id))
        assertEquals(listOf(onDefault.id), removed.map { it.id })
        assertEquals(listOf(onTop.id), board.state.value.elements.map { it.id })
        assertFalse(board.deleteElement(onTop.id))
        assertTrue(board.setLayerLocked(top.id, false))
        assertTrue(board.deleteElement(onTop.id))
        assertTrue(board.state.value.elements.isEmpty())
        assertFalse(board.deleteElement("missing"))
    }

    // ── Bounding-box hit-testing, lasso select & erase ────────────────────

    @Test
    fun hitTest_usesBoundingBoxesAndTopmostOrder() {
        val board = engine()
        val baseId = board.state.value.layers.single().id
        val lowRect = board.addRectangle(pt(0f, 0f), pt(10f, 10f), layerId = baseId)!!
        val upper = board.addLayer("Upper", zOrder = 5)!!
        val highRect = board.addRectangle(pt(2f, 2f), pt(8f, 8f), layerId = upper.id)!!

        assertEquals(highRect.id, board.hitTest(pt(5f, 5f))!!.id)
        assertEquals(lowRect.id, board.hitTest(pt(1f, 1f))!!.id)
        assertNull(board.hitTest(pt(20f, 20f)))

        // Higher zOrder on the base layer flips topmost priority.
        assertTrue(board.setLayerZOrder(upper.id, -1))
        assertEquals(lowRect.id, board.hitTest(pt(5f, 5f))!!.id)
        assertEquals(
            listOf(lowRect.id, highRect.id),
            board.hitTestAll(pt(5f, 5f)).map { it.id },
        )
    }

    @Test
    fun hitTest_respectsVisibilityLockAndPadding() {
        val board = engine()
        val baseId = board.state.value.layers.single().id
        val stroke = board.addStroke(listOf(pt(0f, 0f), pt(10f, 0f)), layerId = baseId)!!
        assertEquals(stroke.id, board.hitTest(pt(5f, 0f))!!.id)
        assertNull(board.hitTest(pt(5f, 0.02f)))
        assertNotNull(board.hitTest(pt(5f, 0.02f), padding = 0.05f))
        assertNull(board.hitTest(pt(Float.NaN, 0f)))

        assertTrue(board.setLayerVisible(baseId, false))
        assertNull(board.hitTest(pt(5f, 0f)))
        assertEquals(stroke.id, board.hitTest(pt(5f, 0f), visibleOnly = false)!!.id)
        assertTrue(board.hitTestAll(pt(5f, 0f)).isEmpty())

        assertTrue(board.setLayerVisible(baseId, true))
        assertTrue(board.setLayerLocked(baseId, true))
        assertNull(board.hitTest(pt(5f, 0f)))
        assertEquals(stroke.id, board.hitTest(pt(5f, 0f), includeLocked = true)!!.id)
        assertEquals(
            listOf(stroke.id),
            board.hitTestAll(pt(5f, 0f), includeLocked = true).map { it.id },
        )
    }

    @Test
    fun lassoSelect_usesBoundingBoxAndContainmentModes() {
        val board = engine()
        val rectA = board.addRectangle(pt(0f, 0f), pt(4f, 4f))!!
        val rectB = board.addRectangle(pt(10f, 10f), pt(14f, 14f))!!
        val rectC = board.addRectangle(pt(2f, 2f), pt(12f, 12f))!!
        val lasso = listOf(pt(0f, 0f), pt(6f, 0f), pt(6f, 6f), pt(0f, 6f))

        assertEquals(
            listOf(rectA.id, rectC.id),
            board.lassoSelect(lasso).map { it.id },
        )
        assertEquals(
            listOf(rectA.id),
            board.lassoSelect(lasso, requireContainment = true).map { it.id },
        )
        assertFalse(board.lassoSelect(lasso).any { it.id == rectB.id })
        assertTrue(board.lassoSelect(emptyList()).isEmpty())
    }

    @Test
    fun lassoSelect_skipsHiddenAndLockedLayers() {
        val board = engine()
        val baseId = board.state.value.layers.single().id
        val visible = board.addRectangle(pt(0f, 0f), pt(2f, 2f), layerId = baseId)!!
        val hiddenLayer = board.addLayer("Hidden", zOrder = 1, visible = false)!!
        val hidden = board.addRectangle(pt(0f, 0f), pt(2f, 2f), layerId = hiddenLayer.id)!!
        val lockedLayer = board.addLayer("Locked", zOrder = 2)!!
        val locked = board.addRectangle(pt(0f, 0f), pt(2f, 2f), layerId = lockedLayer.id)!!
        assertTrue(board.setLayerLocked(lockedLayer.id, true))

        val lasso = listOf(pt(-1f, -1f), pt(3f, -1f), pt(3f, 3f), pt(-1f, 3f))
        assertEquals(listOf(visible.id), board.lassoSelect(lasso).map { it.id })
        assertEquals(
            listOf(visible.id, locked.id),
            board.lassoSelect(lasso, includeLocked = true).map { it.id },
        )
        assertEquals(
            setOf(visible.id, hidden.id, locked.id),
            board.lassoSelect(lasso, includeLocked = true, visibleOnly = false).map { it.id }.toSet(),
        )
    }

    @Test
    fun eraseInBounds_removesMatchingUnlockedVisibleElementsInOneUndoStep() {
        val board = engine()
        val baseId = board.state.value.layers.single().id
        val a = board.addRectangle(pt(0f, 0f), pt(2f, 2f), layerId = baseId)!!
        val b = board.addRectangle(pt(10f, 10f), pt(12f, 12f), layerId = baseId)!!
        val lockedLayer = board.addLayer("Locked", zOrder = 3)!!
        val c = board.addRectangle(pt(0f, 0f), pt(2f, 2f), layerId = lockedLayer.id)!!
        assertTrue(board.setLayerLocked(lockedLayer.id, true))

        val region = WhiteboardBounds(-1f, -1f, 0f, 3f, 3f, 0f)
        val undoBefore = board.state.value.undoDepth
        val erased = board.eraseInBounds(region)
        assertEquals(listOf(a.id), erased.map { it.id })
        assertEquals(listOf(b.id, c.id), board.state.value.elements.map { it.id })
        assertEquals(undoBefore + 1, board.state.value.undoDepth)

        assertTrue(board.undo())
        assertEquals(listOf(a.id, b.id, c.id), board.state.value.elements.map { it.id })

        val erasedWithLocked = board.eraseInBounds(region, includeLocked = true)
        assertEquals(listOf(a.id, c.id), erasedWithLocked.map { it.id })
        assertEquals(listOf(b.id), board.state.value.elements.map { it.id })

        assertTrue(board.undo())
        assertTrue(board.setLayerLocked(lockedLayer.id, false))
        assertTrue(board.undo()) // undo lock
        // Hide the base layer: default eraser ignores it, explicit visibleOnly=false does not.
        assertTrue(board.setLayerVisible(baseId, false))
        val hiddenRegion = WhiteboardBounds(9f, 9f, 0f, 13f, 13f, 0f)
        assertTrue(board.eraseInBounds(hiddenRegion).isEmpty())
        assertEquals(3, board.state.value.elements.size)
        assertEquals(
            listOf(b.id),
            board.eraseInBounds(hiddenRegion, visibleOnly = false).map { it.id },
        )
    }

    @Test
    fun eraseAt_andEraseInLasso_eraseTopmostAndPolygonBounds() {
        val board = engine()
        val baseId = board.state.value.layers.single().id
        val first = board.addStroke(listOf(pt(0f, 0f), pt(5f, 0f)), layerId = baseId)!!
        val second = board.addStroke(listOf(pt(0f, 0f), pt(5f, 5f)), layerId = baseId)!!

        val erased = board.eraseAt(pt(1f, 2f))!!
        assertEquals(second.id, erased.id)
        assertEquals(listOf(first.id), board.state.value.elements.map { it.id })
        assertNull(board.eraseAt(pt(50f, 50f)))

        val lasso = listOf(pt(4f, 0f), pt(6f, 0f), pt(6f, 1f), pt(4f, 1f))
        assertEquals(listOf(first.id), board.eraseInLasso(lasso).map { it.id })
        assertTrue(board.state.value.elements.isEmpty())
        assertTrue(board.eraseInLasso(emptyList()).isEmpty())
    }

    @Test
    fun elementBounds_andRenderOrderQueries() {
        val board = engine()
        val baseId = board.state.value.layers.single().id
        val stroke = board.addStroke(listOf(pt(1f, 2f, 3f), pt(5f, 8f, 9f)), layerId = baseId)!!
        val bounds = board.elementBounds(stroke.id)!!
        assertEquals(WhiteboardBounds(1f, 2f, 3f, 5f, 8f, 9f), bounds)
        assertNull(board.elementBounds("missing"))
        assertEquals(listOf(stroke.id), board.elementsInRenderOrder().map { it.id })
        assertTrue(board.elementsInRenderOrder(includeLocked = false).size == 1)
        assertTrue(board.setLayerLocked(baseId, true))
        assertTrue(board.elementsInRenderOrder(includeLocked = false).isEmpty())
        assertEquals(listOf(stroke.id), board.elementsInRenderOrder(includeLocked = true).map { it.id })
    }

    // ── Undo / redo ───────────────────────────────────────────────────────

    @Test
    fun stateFlow_publishesSnapshotsAndRevision() {
        val board = engine()
        val stroke = board.addStroke(listOf(pt(0f, 0f), pt(4f, 0f)))!!
        var state = board.state.value
        assertEquals(1L, state.revision)
        assertTrue(state.canUndo)
        assertFalse(state.canRedo)
        assertEquals(1, state.undoDepth)
        assertEquals(0, state.redoDepth)
        assertEquals(1, state.deltaLogSize)
        assertEquals(1L, state.sequence)
        assertEquals("addStroke:${stroke.id}", state.lastAction)

        assertTrue(board.undo())
        state = board.state.value
        assertEquals(2L, state.revision)
        assertFalse(state.canUndo)
        assertTrue(state.canRedo)
        assertEquals(0, state.undoDepth)
        assertEquals(1, state.redoDepth)
        assertEquals(2, state.deltaLogSize)
        assertEquals("undo", state.lastAction)

        assertTrue(board.redo())
        state = board.state.value
        assertEquals(3L, state.revision)
        assertTrue(state.canUndo)
        assertFalse(state.canRedo)
        assertEquals("redo", state.lastAction)
    }

    @Test
    fun undoRedo_restoresAcrossStrokeLayerAndStyleChanges() {
        val board = engine()
        val baseId = board.state.value.layers.single().id
        val stroke = board.addStroke(listOf(pt(0f, 0f), pt(10f, 0f), pt(10f, 10f)))!!
        val layer = board.addLayer("Notes")!!
        assertTrue(board.updateElement(stroke.copy(colorHex = "#00FF00")))
        assertEquals("#00FF00", board.state.value.elementById(stroke.id)!!.colorHex)

        assertTrue(board.undo())
        assertEquals("#FF2E58", board.state.value.elementById(stroke.id)!!.colorHex)
        assertEquals(baseId, board.state.value.elementById(stroke.id)!!.layerId)

        assertTrue(board.undo())
        assertNull(board.state.value.layerById(layer.id))

        assertTrue(board.undo())
        assertTrue(board.state.value.elements.isEmpty())
        assertFalse(board.undo())

        assertTrue(board.redo())
        assertTrue(board.redo())
        assertTrue(board.redo())
        assertEquals("#00FF00", board.state.value.elementById(stroke.id)!!.colorHex)
        assertNotNull(board.state.value.layerById(layer.id))
        assertFalse(board.redo())
    }

    @Test
    fun undoRedo_emptyHistoryReturnsFalse() {
        val board = engine()
        assertFalse(board.undo())
        assertFalse(board.redo())
        assertFalse(board.state.value.canUndo)
        assertFalse(board.state.value.canRedo)
        assertEquals(0L, board.state.value.revision)
    }

    @Test
    fun undoRedo_newMutationClearsRedo() {
        val board = engine()
        val first = board.addStroke(listOf(pt(0f, 0f), pt(1f, 0f)))!!
        val second = board.addStroke(listOf(pt(0f, 1f), pt(1f, 1f)))!!
        assertTrue(board.undo())
        assertTrue(board.state.value.canRedo)
        val third = board.addStroke(listOf(pt(0f, 2f), pt(1f, 2f)))!!
        assertFalse(board.state.value.canRedo)
        assertFalse(board.redo())
        assertEquals(
            listOf(first.id, third.id),
            board.state.value.elements.map { it.id },
        )
        assertFalse(second.id == third.id)
    }

    @Test
    fun undoHistory_isBoundedTo50Steps() {
        val board = engine()
        val created = (1..55).map { index ->
            board.addStroke(listOf(pt(0f, index.toFloat()), pt(1f, index.toFloat())))!!
        }
        assertEquals(50, SpatialWhiteboardVectorSync.MAX_HISTORY)
        assertEquals(50, board.state.value.undoDepth)

        var undoCount = 0
        while (board.undo()) undoCount++
        assertEquals(50, undoCount)
        assertEquals(5, board.state.value.elements.size)
        assertEquals(created.take(5).map { it.id }, board.state.value.elements.map { it.id })
        assertEquals(0, board.state.value.undoDepth)
        assertFalse(board.state.value.canUndo)
        assertEquals(50, board.state.value.redoDepth)
        assertFalse(board.undo())

        var redoCount = 0
        while (board.redo()) redoCount++
        assertEquals(50, redoCount)
        assertEquals(55, board.state.value.elements.size)
        assertEquals(created.map { it.id }, board.state.value.elements.map { it.id })
        assertEquals(50, board.state.value.undoDepth)
        assertFalse(board.redo())
    }

    @Test
    fun undoHistory_boundsLayerRemovalWithManyElements() {
        val board = engine()
        val layer = board.addLayer("Scratch")!!
        repeat(10) { index ->
            assertNotNull(
                board.addRectangle(
                    pt(0f, index.toFloat()),
                    pt(2f, index + 1f),
                    layerId = layer.id,
                ),
            )
        }
        assertTrue(board.removeLayer(layer.id))
        assertEquals(12, board.state.value.undoDepth) // addLayer + 10 rectangles + removeLayer
        assertTrue(board.undo())
        assertEquals(10, board.state.value.elements.size)
        assertNotNull(board.state.value.layerById(layer.id))
    }

    // ── Deterministic delta log & LAN peer sync ───────────────────────────

    @Test
    fun deltaLog_publishesNewLayersBeforeFirstElementReference() {
        val board = engine()
        val stroke = board.addStroke(listOf(pt(0f, 0f), pt(2f, 0f)))!!
        val log = board.deltaLog
        assertEquals(1, log.size)
        val delta = log.single()
        assertEquals("peer-a", delta.origin)
        assertEquals(1L, delta.sequence)
        assertEquals(1_000L, delta.createdAtMs)
        assertEquals(2, delta.ops.size)
        val layerOp = delta.ops[0] as WhiteboardOp.AddLayer
        assertEquals(board.state.value.layers.single().id, layerOp.layer.id)
        val elementOp = delta.ops[1] as WhiteboardOp.AddElement
        assertEquals(stroke, elementOp.element)
        assertEquals(1L, board.currentSequence)
    }

    @Test
    fun deltaLog_doesNotRepeatPublishedLayersAndHandlesInitialLayerRename() {
        val board = engine()
        val ink = board.addLayer("Ink")!!
        assertEquals(1, board.deltaLog.size)
        val firstOp = board.deltaLog[0].ops.single()
        assertTrue(firstOp is WhiteboardOp.AddLayer)
        assertEquals(ink, (firstOp as WhiteboardOp.AddLayer).layer)

        val stroke = board.addStroke(listOf(pt(0f, 0f), pt(1f, 0f)), layerId = ink.id)!!
        assertEquals(listOf(WhiteboardOp.AddElement(stroke)), board.deltaLog[1].ops)

        assertTrue(board.updateLayer(ink.id, name = "Renamed"))
        val updateOp = board.deltaLog[2].ops.single()
        assertTrue(updateOp is WhiteboardOp.UpdateLayer)
        assertEquals("Renamed", (updateOp as WhiteboardOp.UpdateLayer).layer.name)

        // Renaming the never-published default layer emits an AddLayer, not UpdateLayer.
        val other = engine()
        val defaultId = other.state.value.layers.single().id
        assertTrue(other.renameLayer(defaultId, "Base"))
        val defaultOp = other.deltaLog.single().ops.single()
        assertTrue(defaultOp is WhiteboardOp.AddLayer)
        assertEquals("Base", (defaultOp as WhiteboardOp.AddLayer).layer.name)
    }

    @Test
    fun deltaLog_recordsUpdateRemoveAndReplaceOps() {
        val board = engine()
        val stroke = board.addStroke(listOf(pt(0f, 0f), pt(2f, 0f)))!!
        assertTrue(board.moveElement(stroke.id, 1f, 1f))
        assertTrue(board.deleteElement(stroke.id))
        val log = board.deltaLog
        assertEquals(3, log.size)
        assertEquals(listOf(1L, 2L, 3L), log.map { it.sequence })
        assertTrue(log[1].ops.single() is WhiteboardOp.UpdateElement)
        val removed = log[2].ops.single() as WhiteboardOp.RemoveElement
        assertEquals(stroke.id, removed.elementId)
        assertEquals(board.state.value.layers.single().id, removed.layerId)

        assertTrue(board.undo())
        val replace = board.deltaLog.last().ops.single() as WhiteboardOp.ReplaceBoard
        assertEquals(listOf(stroke.id), replace.elements.map { it.id })
        assertEquals(4L, board.deltaLog.last().sequence)
        assertTrue(board.redo())
        assertTrue(board.deltaLog.last().ops.single() is WhiteboardOp.ReplaceBoard)
        assertTrue(board.deltaLog.last().sequence == 5L)
    }

    @Test
    fun deltaLog_isDeterministicForIdenticalOperationSequences() {
        fun run(): String {
            var now = 5_000L
            val board = SpatialWhiteboardVectorSync(peerId = "peer-a", clock = { now++ })
            val ink = board.addLayer("Ink", zOrder = 2)!!
            board.addStroke(
                listOf(pt(0f, 0f), pt(4f, 0f), pt(4f, 4f)),
                layerId = ink.id,
            )
            board.addArrow(pt(0f, 0f), pt(2f, 2f))
            board.addRectangle(pt(1f, 1f), pt(3f, 3f), layerId = ink.id)
            board.addStickyFrame(pt(5f, 5f), 2f, 1f, text = "Note", layerId = ink.id)
            board.updateLayer(ink.id, locked = true)
            return board.exportDeltaLogJson()
        }
        val first = run()
        val second = run()
        assertEquals(first, second)
        assertTrue(first.contains("\"peer-a\""))
        assertTrue(first.contains("\"sequence\":1"))
    }

    @Test
    fun remotePeer_importsDeltaLogAndMatchesState() {
        val a = engine("peer-a")
        val b = engine("peer-b")
        val defaultLayerId = a.state.value.layers.single().id
        val ink = a.addLayer("Ink")!!
        val stroke = a.addStroke(
            handTrackedStroke(count = 40, jitter = 0.01f),
            layerId = ink.id,
        )!!
        val arrow = a.addArrow(pt(0f, 0f), pt(2f, 2f), layerId = defaultLayerId)!!
        val rect = a.addRectangle(pt(1f, 1f), pt(4f, 3f), fillHex = "#112233")!!
        val sticky = a.addStickyFrame(pt(6f, 6f), 3f, 2f, text = "Idea", layerId = ink.id)!!
        assertTrue(a.moveElement(stroke.id, 0.5f, -0.5f))
        assertTrue(a.updateLayer(ink.id, name = "Markers", zOrder = 7))
        assertTrue(a.deleteElement(arrow.id))
        assertEquals(8, a.deltaLog.size)

        val json = a.exportDeltaLogJson()
        assertEquals(8, b.importDeltaLogJson(json))
        assertEquals(a.state.value.elements, b.state.value.elements)
        assertEquals(
            a.state.value.layers.associateBy { it.id },
            b.state.value.layers.filter { it.id != "peer-b-layer-default" }.associateBy { it.id },
        )
        assertEquals(json, b.exportDeltaLogJson())
        assertEquals(0, b.importDeltaLogJson(json))
        assertNotNull(rect)
        assertNotNull(sticky)

        // Receiver-side undo restores the state before the last delta batch.
        val beforeUndo = b.state.value.elements.map { it.id }
        assertTrue(b.undo())
        assertTrue(b.state.value.elements.size != beforeUndo.size || b.state.value.layers.size > 1)
    }

    @Test
    fun remoteApply_rejectsDuplicatesStaleOwnAndEmptyDeltas() {
        val a = engine("peer-a")
        val b = engine("peer-b")
        a.addStroke(listOf(pt(0f, 0f), pt(1f, 0f)))
        val first = a.deltaLog[0]

        assertFalse(b.applyRemoteDelta(first.copy(origin = "   ")))
        assertFalse(b.applyRemoteDelta(first.copy(sequence = 0L)))
        assertFalse(b.applyRemoteDelta(first.copy(ops = emptyList())))
        assertFalse(b.applyRemoteDelta(first.copy(origin = "peer-b")))
        assertTrue(b.deltaLog.isEmpty())

        assertTrue(b.applyRemoteDelta(first))
        assertEquals(1, b.state.value.elements.size)
        assertFalse(b.applyRemoteDelta(first))

        a.addArrow(pt(0f, 1f), pt(1f, 1f))
        val second = a.deltaLog[1]
        assertEquals(2L, second.sequence)
        assertTrue(b.applyRemoteDelta(second))
        assertEquals(2, b.state.value.elements.size)
        assertFalse(b.applyRemoteDelta(second))
        assertFalse(b.applyRemoteDelta(first)) // stale sequence for peer-a
        assertEquals(2, b.deltaLog.size)
    }

    @Test
    fun remoteSync_handlesLayerAndElementUpdatesAndRemovals() {
        val a = engine("peer-a")
        val b = engine("peer-b")
        val ink = a.addLayer("Ink")!!
        val stroke = a.addStroke(listOf(pt(0f, 0f), pt(2f, 0f)), layerId = ink.id)!!
        assertEquals(2, b.importDeltaLogJson(a.exportDeltaLogJson()))
        assertEquals(0, b.importDeltaLogJson(a.exportDeltaLogJson()))

        assertTrue(a.updateLayer(ink.id, name = "Markers", zOrder = 9))
        assertTrue(a.moveElement(stroke.id, 2f, 3f))
        assertEquals(2, b.importDeltaLogJson(a.exportDeltaLogJson()))
        assertEquals("Markers", b.state.value.layerById(ink.id)!!.name)
        assertEquals(9, b.state.value.layerById(ink.id)!!.zOrder)
        val moved = b.state.value.elementById(stroke.id)!!
        assertEquals(pt(2f, 3f), moved.points[0])
        assertEquals(pt(4f, 3f), moved.points[1])

        assertTrue(a.deleteElement(stroke.id))
        assertEquals(1, b.importDeltaLogJson(a.exportDeltaLogJson()))
        assertTrue(b.state.value.elements.isEmpty())

        assertTrue(a.removeLayer(ink.id))
        assertEquals(1, b.importDeltaLogJson(a.exportDeltaLogJson()))
        assertNull(b.state.value.layerById(ink.id))

        // Undo on the receiver brings the layer back from the pre-remove snapshot.
        assertTrue(b.undo())
        assertNotNull(b.state.value.layerById(ink.id))
        assertTrue(b.state.value.elements.isEmpty())
    }

    @Test
    fun remoteSync_undoOnSenderPropagatesReplaceBoard() {
        val a = engine("peer-a")
        val b = engine("peer-b")
        val s1 = a.addStroke(listOf(pt(0f, 0f), pt(1f, 0f)))!!
        a.addStroke(listOf(pt(0f, 1f), pt(1f, 1f)))!!
        assertEquals(2, b.importDeltaLogJson(a.exportDeltaLogJson()))

        assertTrue(a.undo())
        assertEquals(3, a.deltaLog.size)
        assertEquals(1, b.importDeltaLogJson(a.exportDeltaLogJson()))
        assertEquals(a.state.value.elements, b.state.value.elements)
        assertEquals(s1.id, b.state.value.elements.single().id)
    }

    @Test
    fun remoteSync_deltasSinceAndPartialExport() {
        val a = engine("peer-a")
        val b = engine("peer-b")
        a.addStroke(listOf(pt(0f, 0f), pt(1f, 0f)))
        a.addStroke(listOf(pt(0f, 1f), pt(1f, 1f)))
        a.addStroke(listOf(pt(0f, 2f), pt(1f, 2f)))
        assertEquals(listOf(2L, 3L), a.deltasSince("peer-a", 1L).map { it.sequence })
        assertTrue(a.deltasSince("peer-a", 10L).isEmpty())
        assertTrue(a.deltasSince("other", 0L).isEmpty())
        assertEquals(listOf(2L, 3L), a.deltaLogFrom(1).map { it.sequence })
        assertEquals(1, a.deltaLogFrom(2).size)
        assertTrue(a.deltaLogFrom(99).isEmpty())

        assertEquals(3, b.importDeltaLogJson(a.exportDeltasJson(afterSequence = 0L)))
        a.addRectangle(pt(0f, 3f), pt(2f, 5f))
        assertEquals(
            1,
            b.importDeltaLogJson(a.exportDeltasJson(origin = "peer-a", afterSequence = 3L)),
        )
        assertEquals(4, b.state.value.elements.size)
        assertEquals(a.state.value.elements, b.state.value.elements)
    }

    @Test
    fun deltaJson_roundTripSingleDeltaIsStable() {
        val board = engine()
        board.addStroke(listOf(pt(0f, 0f), pt(2f, 0f)))
        val encoded = board.exportDeltaJson(board.deltaLog.first())

        val receiver = engine("peer-b")
        assertEquals(1, receiver.importDeltaLogJson("[$encoded]"))
        assertEquals(encoded, receiver.exportDeltaJson(receiver.deltaLog.single()))
        assertEquals(board.state.value.elements, receiver.state.value.elements)
    }

    @Test
    fun malformedImport_returnsZeroAndLeavesBoardUntouched() {
        val board = engine()
        val stroke = board.addStroke(listOf(pt(0f, 0f), pt(2f, 0f)))!!
        val elementsBefore = board.state.value.elements
        assertEquals(0, board.importDeltaLogJson(""))
        assertEquals(0, board.importDeltaLogJson("   "))
        assertEquals(0, board.importDeltaLogJson("{"))
        assertEquals(0, board.importDeltaLogJson("[]"))
        assertEquals(
            0,
            board.importDeltaLogJson(
                """[{"origin":"x","sequence":1,"ops":[{"op":"bogus"}]}]""",
            ),
        )
        assertEquals(elementsBefore, board.state.value.elements)
        assertEquals(1, board.deltaLog.size)
        assertEquals(1, board.currentSequence)
        assertNotNull(board.state.value.elementById(stroke.id))
    }

    // ── SVG export ────────────────────────────────────────────────────────

    @Test
    fun exportSvg_emptyBoard_isWellFormedWithFallbackViewBox() {
        val board = engine()
        val svg = board.exportSvg()
        assertTrue(svg.startsWith("<?xml version=\"1.0\" encoding=\"UTF-8\"?>"))
        val document = parseXml(svg)
        val root = document.documentElement
        assertEquals("svg", root.tagName)
        assertEquals("http://www.w3.org/2000/svg", root.namespaceURI)
        assertEquals("800", root.getAttribute("width"))
        assertEquals("600", root.getAttribute("height"))
        assertEquals("0 0 800 600", root.getAttribute("viewBox"))
        assertEquals("blood-aura-whiteboard", root.getAttribute("data-board"))
        assertEquals(
            SpatialWhiteboardVectorSync.DEFAULT_SVG_TITLE,
            document.getElementsByTagName("title").item(0).textContent,
        )
    }

    @Test
    fun exportSvg_rendersAllSupportedShapeKinds() {
        val board = engine()
        val baseId = board.state.value.layers.single().id
        board.addStroke(
            listOf(pt(0f, 0f), pt(5f, 2f), pt(10f, 0f)),
            layerId = baseId,
            simplify = false,
        )
        board.addArrow(pt(0f, 5f), pt(10f, 5f), layerId = baseId)
        board.addRectangle(pt(0f, 8f), pt(4f, 12f), layerId = baseId, fillHex = "#112233")
        board.addStickyFrame(pt(12f, 10f), 4f, 3f, text = "Sticky note", layerId = baseId)

        val svg = board.exportSvg("Design Review")
        val document = parseXml(svg)
        assertEquals("Design Review", document.getElementsByTagName("title").item(0).textContent)
        assertEquals(2, document.getElementsByTagName("polyline").length) // stroke + arrow shaft
        assertEquals(3, document.getElementsByTagName("polygon").length) // rect + sticky + arrowhead
        assertEquals(3, document.getElementsByTagName("g").length) // layer + arrow + sticky
        assertEquals(1, document.getElementsByTagName("text").length)
        val tspans = document.getElementsByTagName("tspan")
        assertEquals(1, tspans.length)
        assertEquals("Sticky note", tspans.item(0).textContent)
        assertTrue(svg.contains("data-kind=\"stroke\""))
        assertTrue(svg.contains("data-kind=\"arrow\""))
        assertTrue(svg.contains("data-kind=\"rectangle\""))
        assertTrue(svg.contains("data-kind=\"sticky-frame\""))
        assertTrue(svg.contains("fill=\"#112233\""))
        assertTrue(svg.contains("stroke-linecap=\"round\""))
    }

    @Test
    fun exportSvg_skipsHiddenLayersAndOrdersVisibleLayersByZOrder() {
        val board = engine()
        val baseId = board.state.value.layers.single().id
        val low = board.addRectangle(pt(0f, 0f), pt(1f, 1f), layerId = baseId)!!
        val hiddenLayer = board.addLayer("Hidden", zOrder = 100, visible = false)!!
        val hidden = board.addRectangle(pt(0f, 0f), pt(1f, 1f), layerId = hiddenLayer.id)!!
        val frontLayer = board.addLayer("Front", zOrder = 50)!!
        val front = board.addRectangle(pt(0f, 0f), pt(1f, 1f), layerId = frontLayer.id)!!

        val svg = board.exportSvg()
        assertTrue(svg.contains(low.id))
        assertTrue(svg.contains(front.id))
        assertFalse(svg.contains(hidden.id))
        assertFalse(svg.contains("layer-${hiddenLayer.id}"))
        assertFalse(svg.contains("data-z-order=\"100\""))

        val lowIndex = svg.indexOf("data-id=\"${low.id}\"")
        val frontIndex = svg.indexOf("data-id=\"${front.id}\"")
        assertTrue(lowIndex >= 0)
        assertTrue(frontIndex > lowIndex)
        parseXml(svg) // still well-formed
    }

    @Test
    fun exportSvg_escapesXmlMetacharactersInAttributesAndText() {
        val board = engine()
        val layerName = "Research <2026> & \"quotes\" 'ok' \$VAR"
        val layer = board.addLayer(layerName)!!
        val text = "1 < 2 && 3 > 2 \"quoted\" 'single'\nsecond & line"
        board.addStickyFrame(
            center = pt(0f, 0f),
            width = 4f,
            height = 3f,
            text = text,
            layerId = layer.id,
        )

        val svg = board.exportSvg("Board <&> \"title\"")
        assertFalse(svg.contains("<2026>"))
        assertFalse(svg.contains("&&"))
        assertTrue(svg.contains("&lt;2026&gt;"))
        assertTrue(svg.contains("&amp;"))
        assertTrue(svg.contains("&quot;"))
        assertTrue(svg.contains("&apos;"))

        // Throws if the document is not well-formed XML.
        val document = parseXml(svg)
        assertEquals("Board <&> \"title\"", document.getElementsByTagName("title").item(0).textContent)
        val tspans = document.getElementsByTagName("tspan")
        assertEquals(2, tspans.length)
        assertEquals("1 < 2 && 3 > 2 \"quoted\" 'single'", tspans.item(0).textContent)
        assertEquals("second & line", tspans.item(1).textContent)

        val groups = document.getElementsByTagName("g")
        var foundLayerName = false
        for (index in 0 until groups.length) {
            val group = groups.item(index) as Element
            if (group.getAttribute("data-layer-name") == layerName) {
                foundLayerName = true
            }
        }
        assertTrue("Escaped layer name must round-trip through XML", foundLayerName)
    }

    @Test
    fun exportSvg_escapesStyleStringsToPreventAttributeInjection() {
        val board = engine()
        board.addArrow(
            from = pt(0f, 0f),
            to = pt(10f, 0f),
            colorHex = "red\" onload=\"alert(1)",
        )
        board.addRectangle(
            cornerA = pt(0f, 2f),
            cornerB = pt(4f, 6f),
            fillHex = "\"><script>alert(1)</script>",
        )
        val svg = board.exportSvg()
        assertFalse(svg.contains("onload=\"alert(1)\""))
        assertFalse(svg.contains("<script>"))
        assertTrue(svg.contains("&quot;"))
        val document = parseXml(svg)
        assertEquals(2, document.getElementsByTagName("polygon").length) // arrowhead + rectangle
    }

    @Test
    fun escapeXml_andExportSvg_replaceIllegalXmlControlCharacters() {
        val escaped = SpatialWhiteboardVectorSync.escapeXml("ok\u0000\u0007<&\uD83D\uDE00")
        assertFalse(escaped.contains("\u0000"))
        assertFalse(escaped.contains("\u0007"))
        assertTrue(escaped.contains("\uFFFD"))
        assertTrue(escaped.contains("&lt;&amp;"))
        assertTrue(escaped.contains("\uD83D\uDE00"))

        val board = engine()
        board.addStickyFrame(
            center = pt(0f, 0f),
            width = 4f,
            height = 2f,
            text = "line\u0000one\nline\u0007two",
        )
        val svg = board.exportSvg()
        val document = parseXml(svg)
        val tspans = document.getElementsByTagName("tspan")
        assertEquals(2, tspans.length)
        assertTrue(tspans.item(0).textContent.contains("\uFFFD"))
        assertTrue(tspans.item(1).textContent.contains("\uFFFD"))
    }

    @Test
    fun exportSvg_usesLocaleIndependentNumbersAndStableViewBox() {
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            val board = engine()
            board.addStickyFrame(
                center = pt(1.5f, 2.25f),
                width = 2.5f,
                height = 1.25f,
                text = "x",
            )
            val svg = board.exportSvg()
            assertTrue(svg.contains("viewBox=\"-0.25 1.125 3.5 2.25\""))
            assertTrue(svg.contains("0.25,1.625"))
            assertFalse(svg.contains("0,25"))
            assertFalse(svg.contains("1,625"))
            val document = parseXml(svg)
            assertEquals("svg", document.documentElement.tagName)
        } finally {
            Locale.setDefault(previous)
        }
    }

    // ── Concurrency smoke test ────────────────────────────────────────────

    @Test
    fun concurrentStrokes_areThreadSafeAndHistoryStaysBounded() {
        val board = engine()
        val threads = (0 until 4).map { worker ->
            Thread {
                for (index in 0 until 15) {
                    board.addStroke(
                        listOf(
                            pt(worker.toFloat(), index.toFloat()),
                            pt(worker.toFloat() + 1f, index.toFloat()),
                        ),
                    )
                }
            }
        }
        threads.forEach { it.start() }
        threads.forEach { it.join() }

        val state = board.state.value
        assertEquals(60, state.elements.size)
        assertEquals(60, state.elements.map { it.id }.toSet().size)
        assertEquals(60, board.deltaLog.size)
        assertEquals(SpatialWhiteboardVectorSync.MAX_HISTORY, state.undoDepth)
        assertEquals(60L, board.currentSequence)

        var undone = 0
        while (board.undo()) undone++
        assertEquals(50, undone)
        assertEquals(10, board.state.value.elements.size)
    }
}
