package com.bloodaura.workspace.productivity

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

class SpatialMindMapGraphEngineTest {

    // ── Helpers ─────────────────────────────────────────────────────────────

    private fun radius(node: SpatialMindMapNode): Float =
        sqrt(node.x * node.x + node.y * node.y + node.z * node.z)

    private fun distance(a: SpatialMindMapNode, b: SpatialMindMapNode): Float {
        val dx = a.x - b.x
        val dy = a.y - b.y
        val dz = a.z - b.z
        return sqrt(dx * dx + dy * dy + dz * dz)
    }

    private fun assertClose(expected: Float, actual: Float, tolerance: Float = 1e-4f, message: String = "") {
        assertTrue(
            "$message expected <$expected> but was <$actual> (tolerance $tolerance)",
            abs(expected - actual) <= tolerance,
        )
    }

    private fun assertWithinShell(engine: SpatialMindMapGraphEngine, message: String = "") {
        for (node in engine.nodes) {
            val r = radius(node)
            assertTrue(
                "$message node ${node.id} radius $r outside comfort shell",
                r >= SpatialMindMapGraphEngine.MIN_RADIUS_METERS - 1e-4f &&
                    r <= SpatialMindMapGraphEngine.MAX_RADIUS_METERS + 1e-4f,
            )
        }
    }

    /**
     * root -> research -> usability
     *   \--> design -> prototype
     *            cross: prototype -.-> usability
     *
     * Insertion order: root, research, design, prototype, usability.
     */
    private fun roadmapTree(): SpatialMindMapGraphEngine {
        val engine = SpatialMindMapGraphEngine()
        engine.addNode("root", "Product Roadmap")
        engine.addNode("research", "Market Research")
        engine.addNode("design", "Design System")
        engine.addNode("prototype", "Prototype")
        engine.addNode("usability", "Usability Study")
        engine.addEdge("root", "research")
        engine.addEdge("root", "design")
        engine.addEdge("research", "usability")
        engine.addEdge("design", "prototype")
        engine.addEdge("prototype", "usability", MindMapEdgeKind.CROSS_LINK, "validates")
        return engine
    }

    private fun pairEngine(
        kind: MindMapEdgeKind?,
        ax: Float,
        bx: Float,
    ): SpatialMindMapGraphEngine {
        val engine = SpatialMindMapGraphEngine()
        engine.addNode("a", "Alpha", ax, 0f, 0f)
        engine.addNode("b", "Beta", bx, 0f, 0f)
        if (kind != null) engine.addEdge("a", "b", kind)
        return engine
    }

    // ── Construction & node editing ─────────────────────────────────────────

    @Test
    fun emptyEngine_exposesEmptySnapshot() {
        val engine = SpatialMindMapGraphEngine()
        assertEquals(0, engine.nodeCount)
        assertEquals(0, engine.edgeCount)
        assertTrue(engine.nodes.isEmpty())
        assertTrue(engine.edges.isEmpty())
        assertEquals(MindMapGraphSnapshot(), engine.snapshot())
        assertNull(engine.node("missing"))
        assertFalse(engine.containsNode("missing"))
    }

    @Test
    fun addNode_storesAllFieldsAndDefaults() {
        val engine = SpatialMindMapGraphEngine()
        val defaulted = engine.addNode("a", "Alpha")
        assertEquals("a", defaulted.id)
        assertEquals("Alpha", defaulted.label)
        assertEquals(0f, defaulted.x)
        assertEquals(0f, defaulted.y)
        assertEquals(0f, defaulted.z)
        assertEquals("#7C4DFF", defaulted.colorHex)
        assertFalse(defaulted.collapsed)
        assertFalse(defaulted.pinned)

        val full = engine.addNode(
            id = "b",
            label = "Beta",
            x = 1.5f,
            y = -2.25f,
            z = -3.5f,
            colorHex = "#FF3366",
            collapsed = true,
            pinned = true,
        )
        assertEquals(SpatialMindMapNode("b", "Beta", 1.5f, -2.25f, -3.5f, "#FF3366", true, true), full)
        assertEquals(full, engine.node("b"))
        assertTrue(engine.containsNode("b"))
        assertEquals(2, engine.nodeCount)
        // Insertion order preserved.
        assertEquals(listOf("a", "b"), engine.nodes.map { it.id })
    }

    @Test
    fun addNode_prebuiltInstance_isAccepted() {
        val engine = SpatialMindMapGraphEngine()
        val node = SpatialMindMapNode("x", "X", 0.5f, 0.6f, -1.2f, "#00AAFF", collapsed = false, pinned = true)
        assertEquals(node, engine.addNode(node))
        assertEquals(node, engine.node("x"))
    }

    @Test
    fun addNode_duplicateId_throws() {
        val engine = SpatialMindMapGraphEngine()
        engine.addNode("a", "Alpha")
        assertThrows(IllegalArgumentException::class.java) {
            engine.addNode("a", "Duplicate")
        }
        assertThrows(IllegalArgumentException::class.java) {
            engine.addNode(SpatialMindMapNode("a", "Duplicate"))
        }
        assertEquals(1, engine.nodeCount)
        assertEquals("Alpha", engine.node("a")!!.label)
    }

    @Test
    fun addNode_validatesIdCoordinatesAndColor() {
        val engine = SpatialMindMapGraphEngine()
        assertThrows(IllegalArgumentException::class.java) { engine.addNode("", "blank id") }
        assertThrows(IllegalArgumentException::class.java) { engine.addNode("   ", "blank id") }
        assertThrows(IllegalArgumentException::class.java) { engine.addNode("a", "A", x = Float.NaN) }
        assertThrows(IllegalArgumentException::class.java) { engine.addNode("a", "A", y = Float.POSITIVE_INFINITY) }
        assertThrows(IllegalArgumentException::class.java) { engine.addNode("a", "A", z = Float.NEGATIVE_INFINITY) }
        assertThrows(IllegalArgumentException::class.java) { engine.addNode("a", "A", colorHex = "  ") }
        assertEquals(0, engine.nodeCount)
    }

    @Test
    fun constructor_seedsValidatedGraphAndDeduplicatesEdges() {
        val engine = SpatialMindMapGraphEngine(
            initialNodes = listOf(
                SpatialMindMapNode("a", "Alpha", z = -1.5f),
                SpatialMindMapNode("b", "Beta", z = -2.5f),
            ),
            initialEdges = listOf(
                MindMapEdge("a", "b", MindMapEdgeKind.PARENT_CHILD, "owns"),
                MindMapEdge("a", "b", MindMapEdgeKind.PARENT_CHILD, "ignored duplicate label"),
                MindMapEdge("b", "a", MindMapEdgeKind.CROSS_LINK),
            ),
        )
        assertEquals(listOf("a", "b"), engine.nodes.map { it.id })
        assertEquals(2, engine.edgeCount)
        assertEquals("owns", engine.edges.first().label)
        assertEquals(MindMapEdgeKind.CROSS_LINK, engine.edges.last().kind)
    }

    @Test
    fun constructor_rejectsInvalidNodesAndEdges() {
        assertThrows(IllegalArgumentException::class.java) {
            SpatialMindMapGraphEngine(
                initialNodes = listOf(
                    SpatialMindMapNode("a", "Alpha"),
                    SpatialMindMapNode("a", "Again"),
                ),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            SpatialMindMapGraphEngine(
                initialNodes = listOf(SpatialMindMapNode("a", "Alpha")),
                initialEdges = listOf(MindMapEdge("a", "missing")),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            SpatialMindMapGraphEngine(
                initialNodes = listOf(SpatialMindMapNode("a", "Alpha")),
                initialEdges = listOf(MindMapEdge("a", "a")),
            )
        }
    }

    // ── Edge editing ────────────────────────────────────────────────────────

    @Test
    fun addEdge_validatesEndpointsAndRejectsSelfLoops() {
        val engine = roadmapTree()
        assertThrows(IllegalArgumentException::class.java) { engine.addEdge("missing", "root") }
        assertThrows(IllegalArgumentException::class.java) { engine.addEdge("root", "missing") }
        assertThrows(IllegalArgumentException::class.java) { engine.addEdge("root", "root") }
        assertThrows(IllegalArgumentException::class.java) {
            engine.addEdge("root", "root", MindMapEdgeKind.CROSS_LINK)
        }
        assertEquals(5, engine.edgeCount)
    }

    @Test
    fun addEdge_deduplicatesByFromToAndKind_keepingOriginalLabel() {
        val engine = SpatialMindMapGraphEngine()
        engine.addNode("a", "Alpha", z = -1.5f)
        engine.addNode("b", "Beta", z = -2.5f)

        val first = engine.addEdge("a", "b", label = "owns")
        val duplicate = engine.addEdge("a", "b", label = "replacement")
        assertEquals(first, duplicate)
        assertEquals("owns", duplicate.label)
        assertEquals(1, engine.edgeCount)

        val cross = engine.addEdge("a", "b", MindMapEdgeKind.CROSS_LINK, "relates")
        assertEquals(MindMapEdgeKind.CROSS_LINK, cross.kind)
        assertEquals("relates", cross.label)
        assertEquals(2, engine.edgeCount)
        assertEquals(listOf(first, cross), engine.edges)
    }

    @Test
    fun addEdge_parentChildIsDefaultKind() {
        val engine = SpatialMindMapGraphEngine()
        engine.addNode("a", "Alpha")
        engine.addNode("b", "Beta")
        val edge = engine.addEdge("a", "b")
        assertEquals(MindMapEdgeKind.PARENT_CHILD, edge.kind)
        assertNull(edge.label)
        assertEquals("parent-child", edge.kind.label)
        assertEquals("cross-link", MindMapEdgeKind.CROSS_LINK.label)
    }

    @Test
    fun removeEdge_canRemoveByKindOrAllKindsBetweenPair() {
        val engine = SpatialMindMapGraphEngine()
        engine.addNode("a", "Alpha")
        engine.addNode("b", "Beta")
        engine.addNode("c", "Gamma")
        engine.addEdge("a", "b", MindMapEdgeKind.PARENT_CHILD)
        engine.addEdge("a", "b", MindMapEdgeKind.CROSS_LINK)
        engine.addEdge("a", "c", MindMapEdgeKind.PARENT_CHILD)
        engine.addEdge("b", "c", MindMapEdgeKind.PARENT_CHILD)

        assertEquals(1, engine.removeEdge("a", "b", MindMapEdgeKind.CROSS_LINK))
        assertEquals(3, engine.edgeCount)
        assertEquals(1, engine.removeEdge("a", "b"))
        assertEquals(2, engine.edgeCount)
        assertEquals(0, engine.removeEdge("a", "b"))
        assertEquals(0, engine.removeEdge("a", "c", MindMapEdgeKind.CROSS_LINK))
        assertEquals(2, engine.edgeCount)
    }

    @Test
    fun removeNode_removesIncidentEdgesAndReturnsRemovedNode() {
        val engine = roadmapTree()
        val removed = engine.removeNode("design")
        assertEquals("Design System", removed!!.label)
        assertEquals(4, engine.nodeCount)
        assertEquals(3, engine.edgeCount)
        assertTrue(engine.edges.none { it.fromId == "design" || it.toId == "design" })
        // root -> research, research -> usability, prototype -.-> usability remain.
        assertEquals(
            listOf(
                MindMapEdge("root", "research"),
                MindMapEdge("research", "usability"),
                MindMapEdge("prototype", "usability", MindMapEdgeKind.CROSS_LINK, "validates"),
            ),
            engine.edges,
        )
        assertNull(engine.removeNode("design"))
        assertNull(engine.removeNode("never-existed"))
    }

    @Test
    fun removeNode_parentRemovalOrphansChildren() {
        val engine = roadmapTree()
        engine.removeNode("root")
        // research, design become roots; all their own edges survive.
        assertEquals(listOf("research", "design", "prototype", "usability"), engine.nodes.map { it.id })
        assertEquals(3, engine.edgeCount)
    }

    @Test
    fun mutationHelpers_updateFieldsAndReturnUpdatedNode() {
        val engine = SpatialMindMapGraphEngine()
        engine.addNode("a", "Alpha")

        val renamed = engine.setLabel("a", "Alpha Prime")
        assertEquals("Alpha Prime", renamed.label)
        assertEquals(renamed, engine.node("a"))

        val recolored = engine.setColor("a", "#123456")
        assertEquals("#123456", recolored.colorHex)

        val pinned = engine.setPinned("a", true)
        assertTrue(pinned.pinned)
        assertFalse(engine.setPinned("a", false).pinned)

        val collapsed = engine.setCollapsed("a", true)
        assertTrue(collapsed.collapsed)

        val moved = engine.setPosition("a", 1.25f, -9f, 3.5f)
        assertEquals(1.25f, moved.x)
        assertEquals(-9f, moved.y)
        assertEquals(3.5f, moved.z)
        // All other fields survive each individual update.
        assertEquals("Alpha Prime", engine.node("a")!!.label)
        assertEquals("#123456", engine.node("a")!!.colorHex)
    }

    @Test
    fun mutationHelpers_rejectInvalidArguments() {
        val engine = SpatialMindMapGraphEngine()
        engine.addNode("a", "Alpha")
        assertThrows(IllegalArgumentException::class.java) { engine.setLabel("missing", "X") }
        assertThrows(IllegalArgumentException::class.java) { engine.setColor("missing", "#000000") }
        assertThrows(IllegalArgumentException::class.java) { engine.setPinned("missing", true) }
        assertThrows(IllegalArgumentException::class.java) { engine.setCollapsed("missing", true) }
        assertThrows(IllegalArgumentException::class.java) { engine.toggleCollapse("missing") }
        assertThrows(IllegalArgumentException::class.java) { engine.setPosition("missing", 0f, 0f, 0f) }
        assertThrows(IllegalArgumentException::class.java) { engine.setPosition("a", Float.NaN, 0f, 0f) }
        assertThrows(IllegalArgumentException::class.java) { engine.setColor("a", "") }
        assertThrows(IllegalArgumentException::class.java) { engine.collapse("missing") }
        assertThrows(IllegalArgumentException::class.java) { engine.expand("missing") }
    }

    // ── Collapse & visibility ───────────────────────────────────────────────

    @Test
    fun visibility_withNoCollapsedNodes_showsAllNodesAndEdges() {
        val engine = roadmapTree()
        val visibility = engine.visibility()
        assertEquals(listOf("root", "research", "design", "prototype", "usability"), visibility.visibleNodeIds)
        assertTrue(visibility.hiddenNodeIds.isEmpty())
        assertEquals(engine.edges, visibility.visibleEdges)
        assertEquals(visibility.visibleNodeIds, engine.visibleNodeIds)
        assertTrue(engine.hiddenNodeIds.isEmpty())
        for (node in engine.nodes) assertTrue(engine.isVisible(node.id))
        assertFalse(engine.isVisible("missing"))
    }

    @Test
    fun collapse_hidesDescendantsButKeepsCollapsedNodeVisible() {
        val engine = roadmapTree()
        val collapsed = engine.collapse("design")
        assertTrue(collapsed.collapsed)
        assertTrue(engine.node("design")!!.collapsed)

        val visibility = engine.visibility()
        // usability is still reachable through research, so it stays visible.
        assertEquals(listOf("root", "research", "design", "usability"), visibility.visibleNodeIds)
        assertEquals(listOf("prototype"), visibility.hiddenNodeIds)
        assertTrue(engine.isVisible("design"))
        assertFalse(engine.isVisible("prototype"))
        assertTrue(engine.isVisible("usability"))

        assertEquals(
            listOf(
                MindMapEdge("root", "research"),
                MindMapEdge("root", "design"),
                MindMapEdge("research", "usability"),
            ),
            visibility.visibleEdges,
        )
        // The cross-link from hidden prototype to visible usability is dropped.
        assertTrue(visibility.visibleEdges.none { it.kind == MindMapEdgeKind.CROSS_LINK })
    }

    @Test
    fun collapse_rootHidesWholeSubtreeButNotRootItself() {
        val engine = roadmapTree()
        engine.collapse("root")
        val visibility = engine.visibility()
        assertEquals(listOf("root"), visibility.visibleNodeIds)
        assertEquals(listOf("research", "design", "prototype", "usability"), visibility.hiddenNodeIds)
        assertTrue(visibility.visibleEdges.isEmpty())
        assertTrue(engine.isVisible("root"))
        assertFalse(engine.isVisible("research"))
    }

    @Test
    fun collapse_leafNodeHidesNothing() {
        val engine = roadmapTree()
        engine.collapse("usability")
        val visibility = engine.visibility()
        assertEquals(5, visibility.visibleNodeIds.size)
        assertTrue(visibility.hiddenNodeIds.isEmpty())
        assertEquals(engine.edges, visibility.visibleEdges)
    }

    @Test
    fun collapse_isTransitiveAcrossDeepChains() {
        val engine = SpatialMindMapGraphEngine()
        for (i in 0..5) engine.addNode("n$i", "Node $i")
        for (i in 0..4) engine.addEdge("n$i", "n${i + 1}")
        engine.collapse("n1")
        assertEquals(listOf("n0", "n1"), engine.visibleNodeIds)
        assertEquals(listOf("n2", "n3", "n4", "n5"), engine.hiddenNodeIds)
        assertTrue(engine.visibility().visibleEdges == listOf(MindMapEdge("n0", "n1")))
    }

    @Test
    fun nestedCollapse_expandingOuterKeepsInnerCollapsed() {
        val engine = roadmapTree()
        engine.collapse("design") // hides prototype
        engine.collapse("research") // hides usability

        assertEquals(listOf("root", "research", "design"), engine.visibleNodeIds)
        assertEquals(listOf("prototype", "usability"), engine.hiddenNodeIds)

        engine.expand("research")
        // usability is visible again; design is still collapsed so prototype stays hidden.
        assertEquals(listOf("root", "research", "design", "usability"), engine.visibleNodeIds)
        assertEquals(listOf("prototype"), engine.hiddenNodeIds)

        engine.expand("design")
        assertTrue(engine.hiddenNodeIds.isEmpty())
        assertEquals(5, engine.visibleNodeIds.size)
    }

    @Test
    fun nestedCollapse_hiddenCollapsedNodeStaysHiddenUntilAncestorExpands() {
        val engine = SpatialMindMapGraphEngine()
        for (i in 0..3) engine.addNode("n$i", "Node $i")
        for (i in 0..2) engine.addEdge("n$i", "n${i + 1}")
        engine.collapse("n1") // hides n2 (even though n2 is also collapsed) and n3
        engine.collapse("n2")
        assertEquals(listOf("n0", "n1"), engine.visibleNodeIds)
        assertEquals(listOf("n2", "n3"), engine.hiddenNodeIds)

        engine.expand("n1")
        // n2 is now visible and still collapsed, so n3 remains hidden.
        assertEquals(listOf("n0", "n1", "n2"), engine.visibleNodeIds)
        assertEquals(listOf("n3"), engine.hiddenNodeIds)
    }

    @Test
    fun toggleCollapse_flipsFlagAndVisibility() {
        val engine = roadmapTree()
        val first = engine.toggleCollapse("prototype")
        assertTrue(first.collapsed)
        assertEquals(engine.edges.size, engine.edgeCount) // toggling never edits edges
        assertTrue(engine.isVisible("prototype"))

        val second = engine.toggleCollapse("prototype")
        assertFalse(second.collapsed)
        assertTrue(engine.hiddenNodeIds.isEmpty())
    }

    @Test
    fun expandAll_clearsFlagsAndReturnsChangedCount() {
        val engine = roadmapTree()
        engine.collapse("design")
        engine.collapse("research")
        engine.collapse("prototype")
        assertEquals(3, engine.expandAll())
        assertTrue(engine.nodes.none { it.collapsed })
        assertTrue(engine.hiddenNodeIds.isEmpty())
        assertEquals(0, engine.expandAll())
    }

    @Test
    fun collapse_crossLinksNeverHideNodes() {
        val engine = SpatialMindMapGraphEngine()
        engine.addNode("a", "Alpha")
        engine.addNode("b", "Beta")
        engine.addNode("x", "External")
        engine.addEdge("a", "b")
        engine.addEdge("a", "x", MindMapEdgeKind.CROSS_LINK)
        engine.collapse("a")

        assertEquals(listOf("a", "x"), engine.visibleNodeIds)
        assertEquals(listOf("b"), engine.hiddenNodeIds)
        assertEquals(
            listOf(MindMapEdge("a", "x", MindMapEdgeKind.CROSS_LINK)),
            engine.visibility().visibleEdges,
        )
    }

    @Test
    fun collapse_sharedChildIsHiddenWhenAnyCollapsedParentReachesIt() {
        val engine = SpatialMindMapGraphEngine()
        engine.addNode("a", "Alpha")
        engine.addNode("b", "Beta")
        engine.addNode("c", "Shared Child")
        engine.addEdge("a", "c")
        engine.addEdge("b", "c")
        engine.collapse("a")

        assertEquals(listOf("a", "b"), engine.visibleNodeIds)
        assertEquals(listOf("c"), engine.hiddenNodeIds)
        assertTrue(engine.visibility().visibleEdges.isEmpty())
    }

    @Test
    fun collapse_cycleIsSafeAndKeepsCollapsedOriginVisible() {
        val engine = SpatialMindMapGraphEngine()
        engine.addNode("a", "Alpha")
        engine.addNode("b", "Beta")
        engine.addNode("c", "Gamma")
        engine.addNode("d", "Delta")
        engine.addEdge("a", "b")
        engine.addEdge("b", "c")
        engine.addEdge("c", "a") // parent-child cycle
        engine.addEdge("c", "d")

        // Without collapse, a cyclic graph is fully visible and terminates.
        assertEquals(listOf("a", "b", "c", "d"), engine.visibleNodeIds)

        engine.collapse("a")
        val visibility = engine.visibility()
        // a must remain visible even though the cycle leads back to it.
        assertEquals(listOf("a"), visibility.visibleNodeIds)
        assertEquals(listOf("b", "c", "d"), visibility.hiddenNodeIds)
        assertTrue(visibility.visibleEdges.isEmpty())
    }

    @Test
    fun collapse_selfReachingCycleFromEveryNodeTerminates() {
        val engine = SpatialMindMapGraphEngine()
        engine.addNode("a", "Alpha")
        engine.addNode("b", "Beta")
        engine.addEdge("a", "b")
        engine.addEdge("b", "a")
        engine.collapse("a")
        engine.collapse("b")
        // a is processed first and hides b; b's own traversal is skipped.
        assertEquals(listOf("a"), engine.visibleNodeIds)
        assertEquals(listOf("b"), engine.hiddenNodeIds)
    }

    @Test
    fun visibility_preservesInsertionOrder() {
        val engine = SpatialMindMapGraphEngine()
        engine.addNode("z", "Zeta")
        engine.addNode("a", "Alpha")
        engine.addNode("m", "Mu")
        engine.addNode("b", "Beta")
        engine.addEdge("z", "m")
        engine.addEdge("a", "b")
        engine.collapse("z")
        engine.collapse("a")
        assertEquals(listOf("z", "a"), engine.visibleNodeIds)
        assertEquals(listOf("m", "b"), engine.hiddenNodeIds)
    }

    // ── Traversal ───────────────────────────────────────────────────────────

    @Test
    fun traverseFrom_walksParentChildEdgesBreadthFirstInEdgeOrder() {
        val engine = roadmapTree()
        // root children in edge insertion order: research, design.
        // research -> usability, design -> prototype.
        assertEquals(
            listOf("root", "research", "design", "usability", "prototype"),
            engine.traverseFrom("root"),
        )
    }

    @Test
    fun traverseFrom_crossLinksExcludedByDefaultIncludedOnRequest() {
        val engine = roadmapTree()
        // prototype -.-> usability is a cross link; usability already reachable via research.
        assertEquals(
            listOf("root", "research", "design", "usability", "prototype"),
            engine.traverseFrom("root", includeCrossLinks = false),
        )

        // Now a cross link is the only route to a node.
        val second = SpatialMindMapGraphEngine()
        second.addNode("a", "Alpha")
        second.addNode("b", "Beta")
        second.addNode("c", "Gamma")
        second.addNode("d", "Delta")
        second.addEdge("a", "b")
        second.addEdge("b", "c", MindMapEdgeKind.CROSS_LINK)
        second.addEdge("c", "d")
        assertEquals(listOf("a", "b"), second.traverseFrom("a"))
        assertEquals(listOf("a", "b", "c", "d"), second.traverseFrom("a", includeCrossLinks = true))
    }

    @Test
    fun traverseFrom_diamondGraphVisitsEachNodeOnce() {
        val engine = SpatialMindMapGraphEngine()
        for (id in listOf("a", "b", "c", "d", "e")) engine.addNode(id, id.uppercase())
        engine.addEdge("a", "b")
        engine.addEdge("a", "c")
        engine.addEdge("b", "d")
        engine.addEdge("c", "d")
        engine.addEdge("d", "e")
        assertEquals(listOf("a", "b", "c", "d", "e"), engine.traverseFrom("a"))
    }

    @Test
    fun traverseFrom_cycleIsSafe() {
        val engine = SpatialMindMapGraphEngine()
        engine.addNode("a", "Alpha")
        engine.addNode("b", "Beta")
        engine.addNode("c", "Gamma")
        engine.addEdge("a", "b")
        engine.addEdge("b", "c")
        engine.addEdge("c", "a")
        engine.addEdge("c", "b", MindMapEdgeKind.CROSS_LINK)

        assertEquals(listOf("a", "b", "c"), engine.traverseFrom("a"))
        assertEquals(listOf("a", "b", "c"), engine.traverseFrom("a", includeCrossLinks = true))
        assertEquals(listOf("b", "c", "a"), engine.traverseFrom("b"))
        assertEquals(listOf("c", "a", "b"), engine.traverseFrom("c", includeCrossLinks = true))
    }

    @Test
    fun traverseFrom_respectsMaxDepth() {
        val engine = roadmapTree()
        assertEquals(listOf("root"), engine.traverseFrom("root", maxDepth = 0))
        assertEquals(listOf("root", "research", "design"), engine.traverseFrom("root", maxDepth = 1))
        assertEquals(
            listOf("root", "research", "design", "usability", "prototype"),
            engine.traverseFrom("root", maxDepth = 2),
        )
        // Depth limit also applies when following cross links.
        assertEquals(
            listOf("root", "research", "design"),
            engine.traverseFrom("root", includeCrossLinks = true, maxDepth = 1),
        )
    }

    @Test
    fun traverseFrom_onlyFollowsOutgoingEdges() {
        val engine = roadmapTree()
        assertEquals(listOf("research", "usability"), engine.traverseFrom("research"))
        assertEquals(
            listOf("design", "prototype", "usability"),
            engine.traverseFrom("design", includeCrossLinks = true),
        )
        assertEquals(listOf("usability"), engine.traverseFrom("usability"))
    }

    @Test
    fun traverseFrom_ignoresCollapseState() {
        val engine = roadmapTree()
        engine.collapse("root")
        assertEquals(listOf("root"), engine.visibleNodeIds)
        assertEquals(
            listOf("root", "research", "design", "usability", "prototype"),
            engine.traverseFrom("root"),
        )
    }

    @Test
    fun traverseFrom_unknownStartReturnsEmptyAndNegativeDepthThrows() {
        val engine = roadmapTree()
        assertTrue(engine.traverseFrom("missing").isEmpty())
        assertTrue(engine.traverseFrom("missing", includeCrossLinks = true).isEmpty())
        assertThrows(IllegalArgumentException::class.java) {
            engine.traverseFrom("root", maxDepth = -1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            engine.traverseFrom("missing", maxDepth = -5)
        }
    }

    // ── Search ──────────────────────────────────────────────────────────────

    @Test
    fun search_blankQueryOrZeroLimitReturnsEmpty() {
        val engine = roadmapTree()
        assertTrue(engine.search("").isEmpty())
        assertTrue(engine.search("   ").isEmpty())
        assertTrue(engine.search("roadmap", limit = 0).isEmpty())
        assertThrows(IllegalArgumentException::class.java) { engine.search("roadmap", limit = -1) }
    }

    @Test
    fun search_matchesLabelsCaseInsensitivelyWithStableOffsets() {
        val engine = roadmapTree()
        val hits = engine.search("ROADMAP")
        // root label "Product Roadmap" (index 8) and root id itself no; research/design no.
        assertEquals(1, hits.size)
        val hit = hits.single()
        assertEquals("root", hit.nodeId)
        assertEquals("Product Roadmap", hit.label)
        assertEquals(MindMapMatchField.LABEL, hit.matchedField)
        assertEquals(8, hit.matchStart)
        assertEquals(7, hit.matchLength)
        assertTrue(hit.score > 0)

        val upper = engine.search("pRoToTyPe")
        assertEquals("prototype", upper.single().nodeId)
        assertEquals(0, upper.single().matchStart)
        assertEquals(9, upper.single().matchLength)
    }

    @Test
    fun search_matchesIdsWhenLabelsDoNotMatch() {
        val engine = SpatialMindMapGraphEngine()
        engine.addNode("arch-42", "Backend Services")
        engine.addNode("ux", "Visual Layout")

        val prefix = engine.search("ARCH").single()
        assertEquals("arch-42", prefix.nodeId)
        assertEquals(MindMapMatchField.ID, prefix.matchedField)
        assertEquals(0, prefix.matchStart)
        assertEquals(4, prefix.matchLength)
        assertEquals(45, prefix.score)

        val mid = engine.search("42").single()
        assertEquals("arch-42", mid.nodeId)
        assertEquals(MindMapMatchField.ID, mid.matchedField)
        assertEquals(5, mid.matchStart)
        assertEquals(2, mid.matchLength)
        assertEquals(30, mid.score)
    }

    @Test
    fun search_ranksExactThenPrefixThenWordBoundaryThenSubstringThenId() {
        val engine = SpatialMindMapGraphEngine()
        // Insert in deliberately scrambled order to prove ranking dominates order.
        engine.addNode("my-map", "Chart", z = -1.5f) // id contains map at index 3 -> 30
        engine.addNode("sub", "Bitmap", z = -2f) // label substring -> 60
        engine.addNode("word", "Mind map", z = -2.5f) // label word boundary -> 70
        engine.addNode("map-id", "Blueprints", z = -3f) // id prefix -> 45
        engine.addNode("prefix", "Mapping", z = -3.2f) // label prefix -> 80
        engine.addNode("exact", "Map", z = -3.4f) // label exact -> 100

        val hits = engine.search("map")
        assertEquals(
            listOf("exact", "prefix", "word", "sub", "map-id", "my-map"),
            hits.map { it.nodeId },
        )
        assertEquals(listOf(100, 80, 70, 60, 45, 30), hits.map { it.score })
        assertEquals(
            listOf(
                MindMapMatchField.LABEL,
                MindMapMatchField.LABEL,
                MindMapMatchField.LABEL,
                MindMapMatchField.LABEL,
                MindMapMatchField.ID,
                MindMapMatchField.ID,
            ),
            hits.map { it.matchedField },
        )
        assertEquals(5, hits[2].matchStart) // "Mind map" -> index 5
    }

    @Test
    fun search_equalScoresKeepNodeInsertionOrder() {
        val engine = SpatialMindMapGraphEngine()
        engine.addNode("z", "Roadmap Z")
        engine.addNode("a", "Roadmap A")
        engine.addNode("m", "Roadmap M")
        val hits = engine.search("roadmap")
        assertEquals(listOf("z", "a", "m"), hits.map { it.nodeId })
        assertEquals(listOf(80, 80, 80), hits.map { it.score })
    }

    @Test
    fun search_eachNodeYieldsAtMostOneHitUsingBestField() {
        val engine = SpatialMindMapGraphEngine()
        engine.addNode("design", "Design System")
        val hit = engine.search("design").single()
        assertEquals("design", hit.nodeId)
        assertEquals(MindMapMatchField.LABEL, hit.matchedField)
        assertEquals(80, hit.score)
        assertEquals(0, hit.matchStart)
    }

    @Test
    fun search_returnsEmptyWhenNothingMatches() {
        assertTrue(roadmapTree().search("zzzz").isEmpty())
    }

    @Test
    fun search_respectsLimitAndTrimsQueryWhitespace() {
        val engine = roadmapTree()
        val all = engine.search("e")
        assertTrue(all.size >= 3)
        assertEquals(all.take(2), engine.search("e", limit = 2))
        assertEquals(listOf("root"), engine.search("  roadmap  ").map { it.nodeId })
        assertEquals(8, engine.search("  roadmap  ").single().matchStart)
        assertEquals(7, engine.search("  roadmap  ").single().matchLength)
        assertTrue(engine.search("a", includeHidden = false, limit = 10).size <= 5)
    }

    @Test
    fun search_canIncludeOrExcludeHiddenBranches() {
        val engine = roadmapTree()
        engine.collapse("root")
        // Only root is visible now; descendants are hidden.
        assertEquals(listOf("root"), engine.search("roadmap", includeHidden = false).map { it.nodeId })
        // Default searches hidden nodes too so the UI can reveal a path to the match.
        val defaultHits = engine.search("usability")
        assertEquals(listOf("usability"), defaultHits.map { it.nodeId })
        val hiddenHits = engine.search("prototype", includeHidden = true)
        assertEquals(listOf("prototype"), hiddenHits.map { it.nodeId })
        assertTrue(engine.search("prototype", includeHidden = false).isEmpty())
        assertEquals(listOf("root"), engine.search("roadmap", includeHidden = true).map { it.nodeId })
    }

    // ── Mermaid export ──────────────────────────────────────────────────────

    @Test
    fun exportMermaid_emptyGraphReturnsJustFlowchartHeader() {
        assertEquals("flowchart LR", SpatialMindMapGraphEngine().exportMermaid())
    }

    @Test
    fun exportMermaid_cleanTreeWithCrossLinkMatchesExactFormat() {
        val engine = SpatialMindMapGraphEngine()
        engine.addNode("root", "Product Idea")
        engine.addNode("research", "Market Research")
        engine.addNode("design", "Visual Design")
        engine.addNode("proto", "Prototype")
        engine.addEdge("root", "research")
        engine.addEdge("root", "design")
        engine.addEdge("design", "proto")
        engine.addEdge("research", "design", MindMapEdgeKind.CROSS_LINK, "informs")

        val expected = listOf(
            "flowchart LR",
            "    n_root[\"Product Idea\"]",
            "    n_research[\"Market Research\"]",
            "    n_design[\"Visual Design\"]",
            "    n_proto[\"Prototype\"]",
            "    n_root --> n_research",
            "    n_root --> n_design",
            "    n_design --> n_proto",
            "    n_research -.->|\"informs\"| n_design",
        ).joinToString("\n")
        assertEquals(expected, engine.exportMermaid())
    }

    @Test
    fun exportMermaid_crossLinkWithoutLabelUsesBareDottedArrow() {
        val engine = SpatialMindMapGraphEngine()
        engine.addNode("a", "Alpha")
        engine.addNode("b", "Beta")
        engine.addEdge("a", "b", MindMapEdgeKind.CROSS_LINK)
        val expected = listOf(
            "flowchart LR",
            "    n_a[\"Alpha\"]",
            "    n_b[\"Beta\"]",
            "    n_a -.-> n_b",
        ).joinToString("\n")
        assertEquals(expected, engine.exportMermaid())
    }

    @Test
    fun exportMermaid_escapesLabelsAndNormalizesWhitespace() {
        val engine = SpatialMindMapGraphEngine()
        engine.addNode("q", "  \"Quoted\"\nLine  #1 <tag> & more  ")
        engine.addNode("r", "Target")
        engine.addEdge("q", "r", label = "  say \"hi\"\nnow  ")

        val expected = listOf(
            "flowchart LR",
            "    n_q[\"#quot;Quoted#quot; Line #35;1 #lt;tag#gt; #amp; more\"]",
            "    n_r[\"Target\"]",
            "    n_q -->|\"say #quot;hi#quot; now\"| n_r",
        ).joinToString("\n")
        assertEquals(expected, engine.exportMermaid())
    }

    @Test
    fun exportMermaid_sanitizesIdsAndResolvesCollisionsDeterministically() {
        val engine = SpatialMindMapGraphEngine()
        engine.addNode("a-b", "A dash")
        engine.addNode("a b", "A space")
        engine.addNode("a_b", "A under")
        engine.addNode("x.y", "X")
        engine.addEdge("a b", "x.y")
        engine.addEdge("a-b", "a_b")

        val expected = listOf(
            "flowchart LR",
            "    n_a_b[\"A dash\"]",
            "    n_a_b_2[\"A space\"]",
            "    n_a_b_3[\"A under\"]",
            "    n_x_y[\"X\"]",
            "    n_a_b_2 --> n_x_y",
            "    n_a_b --> n_a_b_3",
        ).joinToString("\n")
        assertEquals(expected, engine.exportMermaid())
        // Export is pure and repeatable.
        assertEquals(expected, engine.exportMermaid())
    }

    @Test
    fun exportMermaid_blankLabelFallsBackToNodeId() {
        val engine = SpatialMindMapGraphEngine()
        engine.addNode("todo-1", "   ")
        engine.addNode("todo-2", "\n\t")
        assertEquals(
            listOf(
                "flowchart LR",
                "    n_todo_1[\"todo-1\"]",
                "    n_todo_2[\"todo-2\"]",
            ).joinToString("\n"),
            engine.exportMermaid(),
        )
    }

    @Test
    fun exportMermaid_respectsCollapseByDefaultAndCanIncludeHidden() {
        val engine = roadmapTree()
        engine.collapse("design") // prototype hidden; usability remains visible via research

        val visible = listOf(
            "flowchart LR",
            "    n_root[\"Product Roadmap\"]",
            "    n_research[\"Market Research\"]",
            "    n_design[\"Design System\"]",
            "    n_usability[\"Usability Study\"]",
            "    n_root --> n_research",
            "    n_root --> n_design",
            "    n_research --> n_usability",
        ).joinToString("\n")
        assertEquals(visible, engine.exportMermaid())

        val full = listOf(
            "flowchart LR",
            "    n_root[\"Product Roadmap\"]",
            "    n_research[\"Market Research\"]",
            "    n_design[\"Design System\"]",
            "    n_prototype[\"Prototype\"]",
            "    n_usability[\"Usability Study\"]",
            "    n_root --> n_research",
            "    n_root --> n_design",
            "    n_research --> n_usability",
            "    n_design --> n_prototype",
            "    n_prototype -.->|\"validates\"| n_usability",
        ).joinToString("\n")
        assertEquals(full, engine.exportMermaid(includeHidden = true))
    }

    @Test
    fun exportMermaid_canOmitCrossLinks() {
        val engine = SpatialMindMapGraphEngine()
        engine.addNode("a", "Alpha")
        engine.addNode("b", "Beta")
        engine.addEdge("a", "b")
        engine.addEdge("b", "a", MindMapEdgeKind.CROSS_LINK, "loops back")

        val withoutCross = listOf(
            "flowchart LR",
            "    n_a[\"Alpha\"]",
            "    n_b[\"Beta\"]",
            "    n_a --> n_b",
        ).joinToString("\n")
        assertEquals(withoutCross, engine.exportMermaid(includeCrossLinks = false))

        val withCross = withoutCross + "\n    n_b -.->|\"loops back\"| n_a"
        assertEquals(withCross, engine.exportMermaid(includeCrossLinks = true))
    }

    @Test
    fun exportMermaid_hiddenNodesOmitEdgesEvenWhenCrossLinksIncluded() {
        val engine = roadmapTree()
        engine.collapse("root")
        assertEquals(
            listOf(
                "flowchart LR",
                "    n_root[\"Product Roadmap\"]",
            ).joinToString("\n"),
            engine.exportMermaid(),
        )
        assertEquals(
            listOf(
                "flowchart LR",
                "    n_root[\"Product Roadmap\"]",
            ).joinToString("\n"),
            engine.exportMermaid(includeCrossLinks = true),
        )
    }

    @Test
    fun exportMermaid_declaresIsolatedNodesAndPreservesUnicodeLabels() {
        val engine = SpatialMindMapGraphEngine()
        engine.addNode("solo", "日本語 → アイデア")
        engine.addNode("other", "Alone")
        val expected = listOf(
            "flowchart LR",
            "    n_solo[\"日本語 → アイデア\"]",
            "    n_other[\"Alone\"]",
        ).joinToString("\n")
        assertEquals(expected, engine.exportMermaid())
    }

    @Test
    fun exportMermaid_idsThatSanitizeToNothingStillGetUsableIdentifier() {
        val engine = SpatialMindMapGraphEngine()
        engine.addNode("-", "Dash")
        // Blank ids are rejected; punctuation-only ids fall back to underscores.
        assertThrows(IllegalArgumentException::class.java) { engine.addNode(" ", "Blank") }
        assertThrows(IllegalArgumentException::class.java) { engine.addNode("", "Empty") }
        assertEquals(1, engine.nodeCount)

        engine.addNode("!!!", "Bangs")
        val lines = engine.exportMermaid().lines()
        assertEquals("flowchart LR", lines[0])
        assertTrue(lines[1].startsWith("    n__[\""))
        assertTrue(lines[2].startsWith("    n____[\""))
    }

    // ── Radial-arc instant layout ───────────────────────────────────────────

    @Test
    fun radialArc_emptyGraph_returnsZeroResult() {
        val result = SpatialMindMapGraphEngine().applyRadialArcLayout()
        assertEquals(MindMapLayoutResult(0, 0, 0f, 0f, 0f), result)
    }

    @Test
    fun radialArc_singleNode_isPlacedFrontCentreAtRootRadius() {
        val engine = SpatialMindMapGraphEngine()
        engine.addNode("solo", "Solo")
        val result = engine.applyRadialArcLayout()
        val node = engine.node("solo")!!
        assertClose(0f, node.x)
        assertClose(0f, node.y)
        assertClose(-SpatialMindMapGraphEngine.RADIAL_ROOT_RADIUS_METERS, node.z)
        assertEquals(0, result.iterations)
        assertEquals(1, result.movedNodeCount)
        assertClose(1.6f, result.maxDisplacementMeters)
        assertClose(1.6f, result.minRadiusMeters)
        assertClose(1.6f, result.maxRadiusMeters)
    }

    @Test
    fun radialArc_rootSitsFrontCentreAndChildrenSpreadOnArc() {
        val engine = SpatialMindMapGraphEngine()
        engine.addNode("r", "Root")
        engine.addNode("a", "Left Child")
        engine.addNode("b", "Right Child")
        engine.addEdge("r", "a")
        engine.addEdge("r", "b")

        val result = engine.applyRadialArcLayout()
        val r = engine.node("r")!!
        val a = engine.node("a")!!
        val b = engine.node("b")!!

        // Root: dead ahead at (0, 0, -1.6).
        assertClose(0f, r.x)
        assertClose(0f, r.y)
        assertClose(-1.6f, r.z)
        assertClose(1.6f, radius(r))

        // Children: second shell (1.6 + 0.55), left/right of centre, first child lower.
        assertClose(2.15f, radius(a))
        assertClose(2.15f, radius(b))
        assertTrue("left child should be left of root", a.x < -0.2f)
        assertTrue("right child should be right of root", b.x > 0.2f)
        assertClose(-a.x, b.x)
        assertClose(a.y, -b.y)
        assertTrue(a.y < 0f && b.y > 0f)
        assertTrue(a.z < 0f && b.z < 0f)
        assertTrue(distance(a, b) > 0.5f)

        assertEquals(0, result.iterations)
        assertEquals(3, result.movedNodeCount)
        assertClose(1.6f, result.minRadiusMeters)
        assertClose(2.15f, result.maxRadiusMeters)
    }

    @Test
    fun radialArc_chainIncrementsLevelRadiusAndClampsAtOuterShell() {
        val engine = SpatialMindMapGraphEngine()
        for (i in 0..8) engine.addNode("n$i", "Level $i")
        for (i in 0 until 8) engine.addEdge("n$i", "n${i + 1}")

        val result = engine.applyRadialArcLayout()
        val expectedRadii = listOf(1.6f, 2.15f, 2.7f, 3.25f, 3.5f, 3.5f, 3.5f, 3.5f, 3.5f)
        for (i in expectedRadii.indices) {
            val node = engine.node("n$i")!!
            // Single-child chain stays on the forward axis.
            assertClose(0f, node.x)
            assertClose(0f, node.y)
            assertClose(-expectedRadii[i], node.z)
            assertClose(expectedRadii[i], radius(node))
        }
        assertEquals(9, result.movedNodeCount)
        assertClose(1.6f, result.minRadiusMeters)
        assertClose(3.5f, result.maxRadiusMeters)
    }

    @Test
    fun radialArc_allNodesStayInsideComfortShellAndFacingViewer() {
        val engine = SpatialMindMapGraphEngine()
        engine.addNode("root", "Root")
        // Wide and deep tree: 1 + 4 + 12 + 24 + 24 = 65 nodes, depth 4.
        var created = 0
        for (i in 0 until 4) {
            val a = "a$i"
            engine.addNode(a, "A$i")
            engine.addEdge("root", a)
            created++
            for (j in 0 until 3) {
                val b = "$a-$j"
                engine.addNode(b, "B$i$j")
                engine.addEdge(a, b)
                created++
                for (k in 0 until 2) {
                    val c = "$b-$k"
                    engine.addNode(c, "C$i$j$k")
                    engine.addEdge(b, c)
                    created++
                    for (m in 0 until 1) {
                        val d = "$c-$m"
                        engine.addNode(d, "D$i$j$k$m")
                        engine.addEdge(c, d)
                        created++
                    }
                }
            }
        }
        assertEquals(65, engine.nodeCount)

        val result = engine.applyRadialArcLayout()
        assertEquals(65, result.movedNodeCount)
        assertTrue(result.minRadiusMeters >= 1.2f - 1e-4f)
        assertTrue(result.maxRadiusMeters <= 3.5f + 1e-4f)
        assertWithinShell(engine)
        for (node in engine.nodes) {
            assertTrue("node ${node.id} should stay in front of viewer", node.z < 0f)
            assertTrue(
                "node ${node.id} should be inside the 70° forward FOV",
                engine.isInsideFieldOfView(node),
            )
        }
    }

    @Test
    fun radialArc_isDeterministicAndIdempotent() {
        fun build(): SpatialMindMapGraphEngine {
            val engine = SpatialMindMapGraphEngine()
            engine.addNode("root", "Root")
            engine.addNode("a", "A")
            engine.addNode("b", "B")
            engine.addNode("c", "C")
            engine.addNode("d", "D")
            engine.addEdge("root", "a")
            engine.addEdge("root", "b")
            engine.addEdge("a", "c")
            engine.addEdge("a", "d")
            engine.addEdge("b", "d")
            return engine
        }
        val first = build()
        val second = build()
        val resultFirst = first.applyRadialArcLayout()
        val resultSecond = second.applyRadialArcLayout()
        assertEquals(first.nodes, second.nodes)
        assertEquals(resultFirst, resultSecond)

        // Re-running on an already laid-out graph moves nothing.
        val again = first.applyRadialArcLayout()
        assertEquals(0, again.movedNodeCount)
        assertEquals(0f, again.maxDisplacementMeters)
        assertEquals(second.nodes, first.nodes)
    }

    @Test
    fun radialArc_respectsPinnedNodes() {
        val engine = SpatialMindMapGraphEngine()
        engine.addNode("root", "Root")
        engine.addNode("pinned", "Pinned", 5f, 5f, 5f, pinned = true)
        engine.addNode("free", "Free")
        engine.addEdge("root", "pinned")
        engine.addEdge("root", "free")

        val result = engine.applyRadialArcLayout()
        val pinned = engine.node("pinned")!!
        assertEquals(5f, pinned.x)
        assertEquals(5f, pinned.y)
        assertEquals(5f, pinned.z)
        assertEquals(2, result.movedNodeCount) // root + free
        assertTrue(engine.node("free")!!.z < 0f)
        assertClose(sqrt(75f), radius(pinned), tolerance = 1e-3f)
        assertClose(sqrt(75f), result.maxRadiusMeters, tolerance = 1e-3f)

        // preservePinned = false overrides pinning and lays every node on the arcs.
        val override = engine.applyRadialArcLayout(preservePinned = false)
        // Only the previously pinned node needs to move; the others already match.
        assertEquals(1, override.movedNodeCount)
        assertClose(2.15f, radius(engine.node("pinned")!!))
        assertWithinShell(engine)
    }

    @Test
    fun radialArc_explicitRootMustExist() {
        val engine = SpatialMindMapGraphEngine()
        engine.addNode("a", "Alpha")
        assertThrows(IllegalArgumentException::class.java) {
            engine.applyRadialArcLayout(rootId = "missing")
        }
        // Empty graph ignores the root argument because there is nothing to place.
        assertEquals(0, SpatialMindMapGraphEngine().applyRadialArcLayout(rootId = "missing").movedNodeCount)
    }

    @Test
    fun radialArc_cycleGraphTerminatesAndPlacesEveryNode() {
        val engine = SpatialMindMapGraphEngine()
        engine.addNode("a", "Alpha")
        engine.addNode("b", "Beta")
        engine.addNode("c", "Gamma")
        engine.addEdge("a", "b")
        engine.addEdge("b", "c")
        engine.addEdge("c", "a")
        engine.addEdge("c", "b", MindMapEdgeKind.CROSS_LINK)

        val result = engine.applyRadialArcLayout()
        assertEquals(3, result.movedNodeCount)
        assertWithinShell(engine)
        // No node lacks an incoming parent, so the first inserted node becomes root.
        assertClose(1.6f, radius(engine.node("a")!!))
        assertClose(2.15f, radius(engine.node("b")!!))
        assertClose(2.7f, radius(engine.node("c")!!))
        assertTrue(engine.node("c")!!.z < 0f)
        assertTrue(distance(engine.node("a")!!, engine.node("b")!!) > 0.3f)
        assertTrue(distance(engine.node("b")!!, engine.node("c")!!) > 0.3f)
    }

    @Test
    fun radialArc_diamondGraphUsesShortestPathTree() {
        val engine = SpatialMindMapGraphEngine()
        engine.addNode("a", "Alpha")
        engine.addNode("b", "Beta")
        engine.addNode("c", "Gamma")
        engine.addNode("d", "Delta")
        engine.addEdge("a", "b")
        engine.addEdge("a", "c")
        engine.addEdge("b", "d")
        engine.addEdge("c", "d")

        engine.applyRadialArcLayout()
        // d is discovered through b (depth 2) not c (depth 2) and placed exactly once.
        assertClose(1.6f, radius(engine.node("a")!!))
        assertClose(2.15f, radius(engine.node("b")!!))
        assertClose(2.15f, radius(engine.node("c")!!))
        assertClose(2.7f, radius(engine.node("d")!!))
        assertWithinShell(engine)
    }

    @Test
    fun radialArc_disconnectedComponentsShareFanEvenlyAndStayInShell() {
        val engine = SpatialMindMapGraphEngine()
        engine.addNode("root1", "First Root")
        engine.addNode("child1", "First Child")
        engine.addNode("root2", "Second Root")
        engine.addNode("child2", "Second Child")
        engine.addEdge("root1", "child1")
        engine.addEdge("root2", "child2")

        val result = engine.applyRadialArcLayout()
        val root1 = engine.node("root1")!!
        val root2 = engine.node("root2")!!
        val child1 = engine.node("child1")!!
        val child2 = engine.node("child2")!!

        // First component takes the left half of the fan, second the right half.
        assertTrue(root1.x < 0f)
        assertTrue(root2.x > 0f)
        assertClose(-root1.x, root2.x)
        assertClose(1.6f, radius(root1))
        assertClose(1.6f, radius(root2))
        assertClose(2.15f, radius(child1))
        assertClose(2.15f, radius(child2))
        assertEquals(4, result.movedNodeCount)
        assertWithinShell(engine)
        for (node in engine.nodes) assertTrue(engine.isInsideFieldOfView(node))
    }

    @Test
    fun radialArc_explicitRootChangesComponentFanAssignment() {
        val engine = SpatialMindMapGraphEngine()
        engine.addNode("a", "Alpha")
        engine.addNode("b", "Beta")
        engine.addNode("c", "Gamma")
        engine.addEdge("a", "b")
        engine.addEdge("b", "c")

        engine.applyRadialArcLayout(rootId = "b")
        // Component rooted at b takes the left slice; leftover node a is its own right-slice root.
        assertTrue(engine.node("b")!!.x < 0f)
        assertTrue(engine.node("c")!!.x < 0f)
        assertTrue(engine.node("a")!!.x > 0f)
        assertClose(1.6f, radius(engine.node("b")!!))
        assertClose(2.15f, radius(engine.node("c")!!))
        assertClose(1.6f, radius(engine.node("a")!!))
        assertWithinShell(engine)
    }

    @Test
    fun radialArc_allPinnedLeavesCoordinatesUntouched() {
        val engine = SpatialMindMapGraphEngine()
        engine.addNode("a", "Alpha", 9f, 9f, 9f, pinned = true)
        engine.addNode("b", "Beta", -9f, 0f, 0f, pinned = true)
        val result = engine.applyRadialArcLayout()
        assertEquals(0, result.movedNodeCount)
        assertEquals(0f, result.maxDisplacementMeters)
        assertEquals(9f, engine.node("a")!!.x)
        assertEquals(-9f, engine.node("b")!!.x)
        assertClose(9f * sqrt(3f), result.maxRadiusMeters, tolerance = 1e-3f)
        assertClose(9f, result.minRadiusMeters, tolerance = 1e-3f)
    }

    @Test
    fun radialArc_reportsDisplacementForMovedNodes() {
        val engine = SpatialMindMapGraphEngine()
        engine.addNode("a", "Alpha", 0f, 0f, -1.6f)
        engine.addNode("b", "Beta", 0f, 0f, -2.15f)
        engine.addEdge("a", "b")
        // Layout is already at the canonical single-child chain positions.
        val result = engine.applyRadialArcLayout()
        assertEquals(0, result.movedNodeCount)
        assertTrue(result.maxDisplacementMeters < 1e-6f)
    }

    // ── Field-of-view helper ────────────────────────────────────────────────

    @Test
    fun isInsideFieldOfView_checksForwardConeOnly() {
        val engine = SpatialMindMapGraphEngine()
        assertTrue(engine.isInsideFieldOfView(SpatialMindMapNode("front", "Front", 0f, 0f, -2f)))
        assertTrue(engine.isInsideFieldOfView(SpatialMindMapNode("up", "Up", 0f, 1f, -2f)))
        assertFalse(engine.isInsideFieldOfView(SpatialMindMapNode("behind", "Behind", 0f, 0f, 2f)))
        assertFalse(engine.isInsideFieldOfView(SpatialMindMapNode("origin", "Origin", 0f, 0f, 0f)))
        assertFalse(engine.isInsideFieldOfView(SpatialMindMapNode("side", "Side", 2f, 0f, 0f)))

        val angleEdge = Math.toRadians(34.0)
        val outside = Math.toRadians(36.0)
        val r = 3.0
        assertTrue(
            engine.isInsideFieldOfView(
                SpatialMindMapNode("inside", "Inside", (r * sin(angleEdge)).toFloat(), 0f, (-r * cos(angleEdge)).toFloat()),
            ),
        )
        assertFalse(
            engine.isInsideFieldOfView(
                SpatialMindMapNode("outside", "Outside", (r * sin(outside)).toFloat(), 0f, (-r * cos(outside)).toFloat()),
            ),
        )
        assertThrows(IllegalArgumentException::class.java) {
            engine.isInsideFieldOfView(SpatialMindMapNode("x", "X"), fieldOfViewDegrees = 0f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            engine.isInsideFieldOfView(SpatialMindMapNode("x", "X"), fieldOfViewDegrees = 180f)
        }
    }

    // ── Force-directed solver ───────────────────────────────────────────────

    @Test
    fun stepLayout_emptyGraph_returnsZeroResult() {
        val result = SpatialMindMapGraphEngine().stepLayout(10)
        assertEquals(MindMapLayoutResult(0, 0, 0f, 0f, 0f), result)
    }

    @Test
    fun stepLayout_zeroIterationsLeavesCoordinatesUntouched() {
        val engine = SpatialMindMapGraphEngine()
        engine.addNode("far", "Far", 50f, 0f, 0f)
        engine.addNode("near", "Near", 0.1f, 0f, 0f)
        val result = engine.stepLayout(0)
        assertEquals(0, result.iterations)
        assertEquals(0, result.movedNodeCount)
        assertEquals(0f, result.maxDisplacementMeters)
        assertEquals(50f, engine.node("far")!!.x)
        assertEquals(0.1f, engine.node("near")!!.x)
        // Reported radii reflect the current (not yet clamped) positions.
        assertClose(0.1f, result.minRadiusMeters)
        assertClose(50f, result.maxRadiusMeters)
    }

    @Test
    fun stepLayout_negativeIterationsThrows() {
        val engine = SpatialMindMapGraphEngine()
        engine.addNode("a", "Alpha")
        assertThrows(IllegalArgumentException::class.java) { engine.stepLayout(-1) }
    }

    @Test
    fun stepLayout_singleNodeAtOriginIsPlacedDirectlyInFrontOnShell() {
        val engine = SpatialMindMapGraphEngine()
        engine.addNode("solo", "Solo")
        val result = engine.stepLayout(1)
        val node = engine.node("solo")!!
        assertEquals(1, result.iterations)
        assertEquals(1, result.movedNodeCount)
        assertClose(0f, node.x)
        assertClose(0f, node.y)
        assertClose(-SpatialMindMapGraphEngine.MIN_RADIUS_METERS, node.z)
        assertClose(1.2f, radius(node))
        assertClose(1.2f, result.maxDisplacementMeters)
        assertClose(1.2f, result.minRadiusMeters)
        assertClose(1.2f, result.maxRadiusMeters)

        // Already on the shell with no other nodes: no forces, no further movement.
        val second = engine.stepLayout(5)
        assertEquals(5, second.iterations)
        assertEquals(0, second.movedNodeCount)
        assertEquals(0f, second.maxDisplacementMeters)
        assertClose(1.2f, radius(engine.node("solo")!!))
    }

    @Test
    fun stepLayout_clampsEveryUnpinnedNodeIntoComfortShell() {
        val engine = SpatialMindMapGraphEngine()
        engine.addNode("farRight", "Far Right", 100f, 0f, 0f)
        engine.addNode("farUp", "Far Up", 0f, 50f, 0f)
        engine.addNode("farBehind", "Far Behind", 0f, 0f, 80f)
        engine.addNode("tooClose", "Too Close", 0.05f, 0f, 0f)
        engine.addNode("inside", "Inside", -2.0f, 1.0f, -1.0f) // radius ≈ 2.449

        val result = engine.stepLayout(1)
        assertWithinShell(engine)
        assertTrue(result.minRadiusMeters >= 1.2f - 1e-4f)
        assertTrue(result.maxRadiusMeters <= 3.5f + 1e-4f)
        assertEquals(5, result.movedNodeCount)

        // Direction from the viewer is largely preserved by clamping.
        assertClose(3.5f, engine.node("farRight")!!.x, tolerance = 1e-3f)
        assertClose(3.5f, engine.node("farUp")!!.y, tolerance = 1e-3f)
        assertClose(3.5f, engine.node("farBehind")!!.z, tolerance = 1e-3f)
        // tooClose was repelled outward and clamped onto the 1.2m inner shell.
        assertClose(1.2f, radius(engine.node("tooClose")!!), tolerance = 1e-4f)
        assertTrue(engine.node("tooClose")!!.x > 0f)
        // The interior node stays inside the shell (it drifts slightly under repulsion).
        assertClose(-2f, engine.node("inside")!!.x, tolerance = 0.5f)
    }

    @Test
    fun stepLayout_pinnedNodesNeverMoveEvenOutsideShell() {
        val engine = SpatialMindMapGraphEngine()
        engine.addNode("pinnedFar", "Pinned Far", 10f, 0f, 0f, pinned = true)
        engine.addNode("pinnedOrigin", "Pinned Origin", 0f, 0f, 0f, pinned = true)
        engine.addNode("free", "Free", 0f, 0f, -1.8f)
        engine.addEdge("pinnedOrigin", "free")

        val result = engine.stepLayout(30)
        val pinnedFar = engine.node("pinnedFar")!!
        val pinnedOrigin = engine.node("pinnedOrigin")!!
        assertEquals(10f, pinnedFar.x)
        assertEquals(0f, pinnedFar.y)
        assertEquals(0f, pinnedFar.z)
        assertEquals(0f, pinnedOrigin.x)
        assertEquals(0f, pinnedOrigin.y)
        assertEquals(0f, pinnedOrigin.z)

        val free = engine.node("free")!!
        assertTrue(radius(free) in 1.2f..3.5f)
        // Pinned nodes still exert forces on free ones, so free must move.
        assertTrue(result.movedNodeCount == 1)
        assertTrue(result.maxDisplacementMeters > 0f)
        // Radius statistics include pinned nodes, so 0 and 10 are reported.
        assertClose(0f, result.minRadiusMeters)
        assertClose(10f, result.maxRadiusMeters)
    }

    @Test
    fun stepLayout_repulsionPushesUnconnectedPairApart() {
        val engine = SpatialMindMapGraphEngine()
        engine.addNode("a", "Alpha", -1.25f, 0f, 0f)
        engine.addNode("b", "Beta", 1.25f, 0f, 0f)
        val before = distance(engine.node("a")!!, engine.node("b")!!)
        assertClose(2.5f, before)

        val result = engine.stepLayout(10)
        val a = engine.node("a")!!
        val b = engine.node("b")!!
        assertTrue("repulsion must increase separation", distance(a, b) > before + 0.1f)
        assertTrue(a.x < -1.25f)
        assertTrue(b.x > 1.25f)
        assertEquals(2, result.movedNodeCount)
        assertWithinShell(engine)
    }

    @Test
    fun stepLayout_parentChildSpringPullsTowardRestLength() {
        val engine = pairEngine(MindMapEdgeKind.PARENT_CHILD, -1.5f, 1.5f)
        val before = distance(engine.node("a")!!, engine.node("b")!!)
        assertClose(3f, before)

        engine.stepLayout(200)
        val a = engine.node("a")!!
        val b = engine.node("b")!!
        val after = distance(a, b)
        // The spring pulls the pair inward until both nodes hit the 1.2m inner
        // shell, so the mirrored equilibrium separation is 2.4m.
        assertClose(2.4f, after, tolerance = 0.05f)
        assertClose(SpatialMindMapGraphEngine.MIN_RADIUS_METERS, radius(a), tolerance = 1e-3f)
        assertClose(SpatialMindMapGraphEngine.MIN_RADIUS_METERS, radius(b), tolerance = 1e-3f)
        // Symmetric start keeps the pair balanced around the origin.
        assertClose(0f, a.x + b.x, tolerance = 1e-3f)
        assertClose(-a.x, b.x, tolerance = 1e-3f)
        assertWithinShell(engine)
    }

    @Test
    fun stepLayout_crossLinkSpringIsWeakerThanParentSpring() {
        val parentEngine = pairEngine(MindMapEdgeKind.PARENT_CHILD, -1.5f, 1.5f)
        val crossEngine = pairEngine(MindMapEdgeKind.CROSS_LINK, -1.5f, 1.5f)
        val freeEngine = pairEngine(null, -1.5f, 1.5f)

        parentEngine.stepLayout(200)
        crossEngine.stepLayout(200)
        freeEngine.stepLayout(200)

        val parentDistance = distance(parentEngine.node("a")!!, parentEngine.node("b")!!)
        val crossDistance = distance(crossEngine.node("a")!!, crossEngine.node("b")!!)
        val freeDistance = distance(freeEngine.node("a")!!, freeEngine.node("b")!!)

        assertTrue("parent pair $parentDistance should be closer than cross pair $crossDistance", parentDistance < crossDistance)
        assertTrue("cross pair $crossDistance should be closer than unconnected pair $freeDistance", crossDistance < freeDistance)
        assertTrue("cross pair should still be pulled below its 3m start", crossDistance < 2.9f)
        assertTrue("unconnected pair should be pushed outwards", freeDistance > 3.0f)
        // Cross-link rest length is longer than parent-child rest length.
        assertTrue(crossDistance > 2.2f)
        assertWithinShell(parentEngine)
        assertWithinShell(crossEngine)
    }

    @Test
    fun stepLayout_coincidentNodesSeparateIntoDistinctFinitePositions() {
        val engine = SpatialMindMapGraphEngine()
        engine.addNode("n0", "N0")
        engine.addNode("n1", "N1")
        engine.addNode("n2", "N2")
        engine.addNode("n3", "N3")
        engine.addNode("n4", "N4")

        val result = engine.stepLayout(40)
        assertEquals(5, result.movedNodeCount)
        assertWithinShell(engine)
        val nodes = engine.nodes
        for (node in nodes) {
            assertTrue(node.x.isFinite() && node.y.isFinite() && node.z.isFinite())
        }
        for (i in nodes.indices) {
            for (j in i + 1 until nodes.size) {
                assertTrue(
                    "coincident nodes ${nodes[i].id} and ${nodes[j].id} stayed on top of each other",
                    distance(nodes[i], nodes[j]) > 0.5f,
                )
            }
        }
    }

    @Test
    fun stepLayout_coincidentNodesAreDeterministic() {
        fun build(): SpatialMindMapGraphEngine {
            val engine = SpatialMindMapGraphEngine()
            for (i in 0 until 4) engine.addNode("n$i", "N$i")
            engine.addEdge("n0", "n1")
            engine.addEdge("n2", "n3", MindMapEdgeKind.CROSS_LINK)
            return engine
        }
        val first = build()
        val second = build()
        first.stepLayout(25)
        second.stepLayout(25)
        assertEquals(first.nodes, second.nodes)
    }

    @Test
    fun stepLayout_isDeterministicAcrossRunsAndIterationChunking() {
        fun build(): SpatialMindMapGraphEngine {
            val engine = SpatialMindMapGraphEngine()
            engine.addNode("root", "Root", 0f, 0f, -1.5f)
            engine.addNode("a", "A", 0.2f, 0f, -1.6f)
            engine.addNode("b", "B", 0.2f, 0f, -1.6f) // coincident with a
            engine.addNode("c", "C", 0f, 3f, -1f)
            engine.addNode("d", "D", -2f, 0f, -2f)
            engine.addNode("pinned", "Pinned", 4f, 1f, -1f, pinned = true)
            engine.addNode("e", "E", 0f, 0f, 0f)
            engine.addEdge("root", "a")
            engine.addEdge("root", "b")
            engine.addEdge("a", "c")
            engine.addEdge("c", "d")
            engine.addEdge("d", "root") // parent cycle
            engine.addEdge("b", "d", MindMapEdgeKind.CROSS_LINK, "lateral")
            engine.addEdge("e", "a", MindMapEdgeKind.CROSS_LINK)
            engine.addEdge("pinned", "root")
            return engine
        }

        val runOnce = build()
        val resultOnce = runOnce.stepLayout(30)

        val runTwice = build()
        runTwice.stepLayout(30)
        assertEquals(runOnce.nodes, runTwice.nodes)
        assertEquals(runOnce.edgeCount, runTwice.edgeCount)
        assertEquals(30, resultOnce.iterations)

        val chunked = build()
        for (i in 0 until 30) chunked.stepLayout(1)
        assertEquals(runOnce.nodes, chunked.nodes)
        // Chunking must not change final geometry nor which nodes moved.
        assertTrue(resultOnce.movedNodeCount <= 6) // every unpinned node moved
        assertTrue(resultOnce.movedNodeCount >= 1)
        assertWithinShellGraph(runOnce)

        // Every coordinate remains finite and pinned node is untouched.
        for (node in runOnce.nodes) {
            assertTrue(node.x.isFinite() && node.y.isFinite() && node.z.isFinite())
        }
        assertEquals(4f, runOnce.node("pinned")!!.x)
        assertEquals(1f, runOnce.node("pinned")!!.y)
        assertEquals(-1f, runOnce.node("pinned")!!.z)
    }

    private fun assertWithinShellGraph(engine: SpatialMindMapGraphEngine) {
        for (node in engine.nodes) {
            if (node.pinned) continue
            val r = radius(node)
            assertTrue("unpinned node ${node.id} radius $r outside shell", r in 1.2f - 1e-4f..3.5f + 1e-4f)
        }
    }

    @Test
    fun stepLayout_collapsedNodesStillParticipateInLayout() {
        val engine = SpatialMindMapGraphEngine()
        engine.addNode("a", "Alpha", 0f, 0f, -1.5f)
        engine.addNode("b", "Beta", 0.1f, 0f, -1.55f)
        engine.addNode("c", "Gamma", 0f, 0f, -1.2f)
        engine.addEdge("a", "b")
        engine.addEdge("b", "c")
        engine.collapse("b")
        assertEquals(listOf("c"), engine.hiddenNodeIds)

        val result = engine.stepLayout(20)
        assertEquals(3, result.movedNodeCount)
        assertTrue(radius(engine.node("c")!!) >= 1.2f)
        // Collapse flag and visibility are untouched by layout.
        assertTrue(engine.node("b")!!.collapsed)
        assertEquals(listOf("c"), engine.hiddenNodeIds)
        assertWithinShell(engine)
    }

    @Test
    fun stepLayout_convergesForSimplePair() {
        val engine = pairEngine(MindMapEdgeKind.PARENT_CHILD, -1.5f, 1.5f)
        engine.stepLayout(300)
        val distanceAfterWarmup = distance(engine.node("a")!!, engine.node("b")!!)
        val late = engine.stepLayout(20)
        val distanceAtEnd = distance(engine.node("a")!!, engine.node("b")!!)
        assertClose(distanceAfterWarmup, distanceAtEnd, tolerance = 1e-3f)
        assertTrue("pair should be settled, residual displacement was ${late.maxDisplacementMeters}", late.maxDisplacementMeters < 0.01f)
    }

    @Test
    fun stepLayout_handlesStressGraphWithDenseCyclesAndFarPinnedNode() {
        val engine = SpatialMindMapGraphEngine()
        // Coincident cluster, dense cycles, cross links and a far pinned anchor.
        for (i in 0 until 10) engine.addNode("n$i", "Node $i", 0f, 0f, 0f)
        engine.addNode("anchor", "Anchor", 1000f, -1000f, 1000f, pinned = true)
        engine.addNode("close", "Close", 0.001f, 0.001f, 0.001f)
        for (i in 0 until 10) {
            engine.addEdge("n$i", "n${(i + 1) % 10}")
            engine.addEdge("n$i", "anchor", MindMapEdgeKind.CROSS_LINK)
            engine.addEdge("n$i", "n${(i + 3) % 10}", MindMapEdgeKind.CROSS_LINK)
        }
        engine.addEdge("anchor", "close")
        engine.addEdge("close", "n0")

        val result = engine.stepLayout(150)
        assertEquals(150, result.iterations)
        for (node in engine.nodes) {
            assertTrue("${node.id} has non-finite coordinates", node.x.isFinite() && node.y.isFinite() && node.z.isFinite())
            if (node.pinned) {
                assertEquals(1000f, node.x)
                assertEquals(-1000f, node.y)
                assertEquals(1000f, node.z)
            } else {
                val r = radius(node)
                assertTrue("${node.id} radius $r outside shell", r in 1.2f - 1e-4f..3.5f + 1e-4f)
            }
        }
        assertEquals(11, result.movedNodeCount)
    }

    @Test
    fun stepLayout_reportsResultConsistentWithFinalCoordinates() {
        val engine = SpatialMindMapGraphEngine()
        engine.addNode("a", "Alpha", 2.5f, 0f, 0f)
        engine.addNode("b", "Beta", -1f, 0f, 0f)

        val result = engine.stepLayout(10)
        var minR = Float.POSITIVE_INFINITY
        var maxR = 0f
        for (node in engine.nodes) {
            val r = radius(node)
            minR = minOf(minR, r)
            maxR = maxOf(maxR, r)
        }
        assertEquals(10, result.iterations)
        assertEquals(2, result.movedNodeCount)
        assertTrue(result.maxDisplacementMeters > 0f)
        assertClose(minR, result.minRadiusMeters, tolerance = 1e-4f)
        assertClose(maxR, result.maxRadiusMeters, tolerance = 1e-4f)
    }

    @Test
    fun stepLayout_resultIsStableWhenNothingCanMove() {
        val engine = SpatialMindMapGraphEngine()
        engine.addNode("a", "Alpha", 10f, 0f, 0f, pinned = true)
        engine.addNode("b", "Beta", -10f, 0f, 0f, pinned = true)
        val result = engine.stepLayout(50)
        assertEquals(50, result.iterations)
        assertEquals(0, result.movedNodeCount)
        assertEquals(0f, result.maxDisplacementMeters)
        assertEquals(10f, engine.node("a")!!.x)
        assertEquals(-10f, engine.node("b")!!.x)
        assertClose(10f, result.minRadiusMeters)
        assertClose(10f, result.maxRadiusMeters)
    }

    // ── Combined workflows ──────────────────────────────────────────────────

    @Test
    fun radialArcThenForceStep_keepsShellInvariantAndVisibility() {
        val engine = roadmapTree()
        engine.collapse("design")
        val radial = engine.applyRadialArcLayout()
        assertEquals(0, radial.iterations)
        assertWithinShell(engine)
        assertEquals(listOf("prototype"), engine.hiddenNodeIds)

        val stepped = engine.stepLayout(10)
        assertEquals(10, stepped.iterations)
        assertWithinShell(engine)
        // Layout passes never alter topology or collapse visibility.
        assertEquals(listOf("prototype"), engine.hiddenNodeIds)
        assertEquals(5, engine.nodeCount)
        assertEquals(5, engine.edgeCount)
        assertTrue(engine.node("design")!!.collapsed)
    }

    @Test
    fun graphTopologyEditsAfterLayoutInvalidateEdgesCleanly() {
        val engine = roadmapTree()
        engine.collapse("design")
        engine.applyRadialArcLayout()
        val removed = engine.removeNode("prototype")!!
        assertEquals("Prototype", removed.label)
        assertTrue(engine.hiddenNodeIds.isEmpty()) // nothing left to hide
        assertWithinShell(engine)

        engine.removeNode("root")
        // Removing a parent edge from under a collapsed node changes visibility safely.
        engine.collapse("research")
        val remaining = engine.visibleNodeIds
        assertTrue(remaining.contains("research"))
        assertFalse(remaining.contains("usability"))
        assertTrue(engine.visibility().visibleNodeIds.all { id -> engine.containsNode(id) })
    }

    @Test
    fun searchHitMetadataIsSafeAfterRename() {
        val engine = roadmapTree()
        engine.setLabel("prototype", "Clickable Prototype")
        val hit = engine.search("clickable").single()
        assertEquals("prototype", hit.nodeId)
        assertEquals("Clickable Prototype", hit.label)
        assertEquals(0, hit.matchStart)
        assertEquals(9, hit.matchLength)
    }

    @Test
    fun snapshotIsImmutableCopy() {
        val engine = roadmapTree()
        val snapshot = engine.snapshot()
        engine.addNode("extra", "Extra")
        engine.removeEdge("root", "design")
        assertEquals(5, snapshot.nodes.size)
        assertEquals(5, snapshot.edges.size)
        assertEquals(6, engine.nodeCount)
        assertEquals(4, engine.edgeCount)
    }

    @Test
    fun nodesAndEdgesPropertiesReturnDefensiveCopies() {
        val engine = roadmapTree()
        val nodes = engine.nodes
        val edges = engine.edges
        assertNotNull(nodes)
        engine.addNode("extra", "Extra")
        engine.collapse("root")
        assertEquals(5, nodes.size)
        assertEquals(5, edges.size)
        assertTrue(engine.node("extra")!!.collapsed.not())
    }

    @Test
    fun unusedNodeIsNotAffectedByUnknownEdgeKinds() {
        // Ensures cross-link-only graphs still lay out and export cleanly.
        val engine = SpatialMindMapGraphEngine()
        engine.addNode("a", "Alpha")
        engine.addNode("b", "Beta")
        engine.addEdge("a", "b", MindMapEdgeKind.CROSS_LINK, "see also")
        engine.addEdge("b", "a", MindMapEdgeKind.CROSS_LINK, "back")

        val layout = engine.applyRadialArcLayout()
        // No parent-child hierarchy, so component root a and leftover b split the fan.
        assertEquals(2, layout.movedNodeCount)
        assertEquals(listOf("a", "b"), engine.traverseFrom("a", includeCrossLinks = true))
        assertEquals(listOf("a"), engine.traverseFrom("a"))
        val mermaid = engine.exportMermaid()
        assertTrue(mermaid.contains("    n_a -.->|\"see also\"| n_b"))
        assertTrue(mermaid.contains("    n_b -.->|\"back\"| n_a"))
        assertNotEquals(0, mermaid.lines().size)
    }
}
