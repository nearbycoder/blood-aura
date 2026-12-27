package com.bloodaura.workspace.productivity

import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Kind of a directed edge in a [SpatialMindMapGraphEngine].
 *
 * [PARENT_CHILD] edges form the mind-map hierarchy (they drive subtree
 * collapse, radial-arc placement and the stronger Hooke springs).
 * [CROSS_LINK] edges are lateral associations between arbitrary topics: they
 * never hide nodes during collapse, use a weaker / longer spring and render as
 * dotted arrows in Mermaid.
 */
enum class MindMapEdgeKind(val label: String) {
    PARENT_CHILD("parent-child"),
    CROSS_LINK("cross-link"),
}

/**
 * One topic bubble placed in 3D space around the viewer.
 *
 * Coordinates are metres in a right-handed XR frame: origin at the viewer's
 * head, +X right, +Y up and forward is -Z. [colorHex] is kept verbatim for the
 * spatial renderer (the engine itself never rewrites it). [collapsed] hides
 * every descendant reachable through [MindMapEdgeKind.PARENT_CHILD] edges while
 * keeping this node visible. [pinned] nodes are never moved by the layout
 * solvers.
 */
data class SpatialMindMapNode(
    val id: String,
    val label: String,
    val x: Float = 0f,
    val y: Float = 0f,
    val z: Float = 0f,
    val colorHex: String = SpatialMindMapGraphEngine.DEFAULT_NODE_COLOR,
    val collapsed: Boolean = false,
    val pinned: Boolean = false,
)

/**
 * Typed directed edge between two nodes (`fromId -> toId`).
 *
 * A [MindMapEdgeKind.PARENT_CHILD] edge is read as "parent [fromId] owns child
 * [toId]". A [MindMapEdgeKind.CROSS_LINK] edge is a lateral reference.
 * [label] is an optional annotation used for search-hit rendering and Mermaid
 * edge labels.
 */
data class MindMapEdge(
    val fromId: String,
    val toId: String,
    val kind: MindMapEdgeKind = MindMapEdgeKind.PARENT_CHILD,
    val label: String? = null,
)

/** Immutable snapshot of the full graph (all nodes and edges, ignoring collapse). */
data class MindMapGraphSnapshot(
    val nodes: List<SpatialMindMapNode> = emptyList(),
    val edges: List<MindMapEdge> = emptyList(),
)

/**
 * Result of [SpatialMindMapGraphEngine.visibility].
 *
 * [visibleNodeIds] and [hiddenNodeIds] preserve node insertion order, so the
 * result is stable across calls and suitable for direct list rendering.
 * [visibleEdges] keeps edges whose two endpoints are both visible.
 */
data class MindMapVisibility(
    val visibleNodeIds: List<String> = emptyList(),
    val hiddenNodeIds: List<String> = emptyList(),
    val visibleEdges: List<MindMapEdge> = emptyList(),
)

/** Which node field produced a [MindMapSearchHit]. */
enum class MindMapMatchField { LABEL, ID }

/** One ranked search result returned by [SpatialMindMapGraphEngine.search]. */
data class MindMapSearchHit(
    val nodeId: String,
    val label: String,
    val matchedField: MindMapMatchField,
    val matchStart: Int,
    val matchLength: Int,
    val score: Int,
)

/**
 * Outcome of a layout pass ([SpatialMindMapGraphEngine.stepLayout] or
 * [SpatialMindMapGraphEngine.applyRadialArcLayout]).
 *
 * [iterations] is the number of force-solver iterations that ran (0 for the
 * instant radial preset). [movedNodeCount] counts non-pinned nodes that ended
 * up at a different position. [maxDisplacementMeters] is the largest net
 * displacement of any single node during the pass (straight-line distance from
 * its starting position to its final position, not per iteration). [minRadiusMeters] /
 * [maxRadiusMeters] are measured from the viewer origin over all nodes after
 * the pass (pinned nodes included, which is why they can sit outside the
 * comfort shell).
 */
data class MindMapLayoutResult(
    val iterations: Int,
    val movedNodeCount: Int,
    val maxDisplacementMeters: Float,
    val minRadiusMeters: Float,
    val maxRadiusMeters: Float,
)

/**
 * Deterministic 3D spatial mind-map graph engine for the Blood Aura workspace.
 *
 * The engine owns an insertion-ordered set of [SpatialMindMapNode]s and typed
 * directed [MindMapEdge]s and provides:
 *
 *  - **Topology editing** — add / remove nodes and edges with validation and
 *    de-duplication.
 *  - **Subtree collapse / expand** — [collapse], [expand], [toggleCollapse],
 *    [expandAll] and [visibility]. Collapse is computed over
 *    [MindMapEdgeKind.PARENT_CHILD] edges only and is cycle-safe: a collapsed
 *    node stays visible while every node reachable from it becomes hidden.
 *    Cross-links never hide nodes.
 *  - **Cycle-safe traversal** — [traverseFrom] performs a breadth-first walk
 *    following directed edges, visiting every reachable node at most once.
 *  - **Search** — [search] performs a case-insensitive label / id search with
 *    deterministic ranking and optional collapse filtering.
 *  - **Force-directed layout** — [stepLayout] runs a deterministic 3D solver
 *    with Coulomb repulsion between every pair of nodes and Hooke spring
 *    attraction along every edge, then clamps unpinned nodes to the comfort
 *    shell `1.2m..3.5m` around the viewer. That shell keeps every topic
 *    legible inside a 70° field of view and comfortably inside arm's reach.
 *  - **Radial-arc preset** — [applyRadialArcLayout] instantly arranges the
 *    hierarchy on concentric spherical arcs facing the viewer, inside the
 *    same comfort shell and inside the 70° forward cone.
 *  - **Mermaid export** — [exportMermaid] emits a clean `flowchart LR`
 *    document with sanitised identifiers, escaped quoted labels, solid arrows
 *    for parent -> child edges and dotted arrows for cross-links.
 *
 * All public operations are thread-safe (guarded by an internal lock) and
 * deterministic: the same graph and call sequence always produces bit-identical
 * coordinates, visibility and Mermaid output. The engine has no Android or
 * coroutine dependencies, so it can be unit-tested on the JVM and reused from
 * previews.
 */
class SpatialMindMapGraphEngine(
    initialNodes: List<SpatialMindMapNode> = emptyList(),
    initialEdges: List<MindMapEdge> = emptyList(),
) {
    private val lock = Any()
    private val nodeOrder = LinkedHashMap<String, SpatialMindMapNode>()
    private val edgeList = ArrayList<MindMapEdge>()

    init {
        for (node in initialNodes) {
            validateNode(node)
            require(!nodeOrder.containsKey(node.id)) { "Duplicate node id: ${node.id}" }
            nodeOrder[node.id] = node
        }
        for (edge in initialEdges) {
            validateEdge(edge)
            if (edgeList.none { it.sameKey(edge) }) {
                edgeList.add(edge)
            }
        }
    }

    // ── Read access ─────────────────────────────────────────────────────────

    /** Nodes in insertion order. */
    val nodes: List<SpatialMindMapNode>
        get() = synchronized(lock) { nodeOrder.values.toList() }

    /** Edges in insertion order. */
    val edges: List<MindMapEdge>
        get() = synchronized(lock) { edgeList.toList() }

    val nodeCount: Int
        get() = synchronized(lock) { nodeOrder.size }

    val edgeCount: Int
        get() = synchronized(lock) { edgeList.size }

    /** Immutable copy of the complete graph, including nodes hidden by collapse. */
    fun snapshot(): MindMapGraphSnapshot {
        return synchronized(lock) {
            MindMapGraphSnapshot(nodeOrder.values.toList(), edgeList.toList())
        }
    }

    /** Returns the node with [id], or `null` when it does not exist. */
    fun node(id: String): SpatialMindMapNode? {
        return synchronized(lock) { nodeOrder[id] }
    }

    fun containsNode(id: String): Boolean {
        return synchronized(lock) { nodeOrder.containsKey(id) }
    }

    // ── Topology editing ────────────────────────────────────────────────────

    /**
     * Adds a node. Throws [IllegalArgumentException] when [id] is blank, the
     * id already exists, a coordinate is non-finite, or [colorHex] is blank.
     */
    fun addNode(
        id: String,
        label: String,
        x: Float = 0f,
        y: Float = 0f,
        z: Float = 0f,
        colorHex: String = DEFAULT_NODE_COLOR,
        collapsed: Boolean = false,
        pinned: Boolean = false,
    ): SpatialMindMapNode {
        val node = SpatialMindMapNode(
            id = id,
            label = label,
            x = x,
            y = y,
            z = z,
            colorHex = colorHex,
            collapsed = collapsed,
            pinned = pinned,
        )
        return addNode(node)
    }

    /**
     * Adds a pre-built node. Throws [IllegalArgumentException] when the node is
     * invalid or its id already exists.
     */
    fun addNode(node: SpatialMindMapNode): SpatialMindMapNode {
        return synchronized(lock) {
            validateNode(node)
            require(!nodeOrder.containsKey(node.id)) { "Node id already exists: ${node.id}" }
            nodeOrder[node.id] = node
            node
        }
    }

    /**
     * Removes the node with [id] and every edge touching it. Returns the
     * removed node, or `null` when it did not exist. Children of a removed
     * parent become roots. Any collapse flags on other nodes are preserved.
     */
    fun removeNode(id: String): SpatialMindMapNode? {
        return synchronized(lock) {
            val removed = nodeOrder.remove(id) ?: return@synchronized null
            edgeList.removeAll { it.fromId == id || it.toId == id }
            removed
        }
    }

    /**
     * Adds a directed edge. [MindMapEdgeKind.PARENT_CHILD] is the default.
     * Throws [IllegalArgumentException] when either endpoint does not exist
     * or when the edge is a self-loop. Adding an edge with the same
     * `(fromId, toId, kind)` triple returns the already stored edge without
     * duplicating it (its original label wins).
     */
    fun addEdge(
        fromId: String,
        toId: String,
        kind: MindMapEdgeKind = MindMapEdgeKind.PARENT_CHILD,
        label: String? = null,
    ): MindMapEdge {
        return synchronized(lock) {
            val edge = MindMapEdge(fromId = fromId, toId = toId, kind = kind, label = label)
            validateEdge(edge)
            val existing = edgeList.firstOrNull { it.sameKey(edge) }
            if (existing != null) {
                existing
            } else {
                edgeList.add(edge)
                edge
            }
        }
    }

    /**
     * Removes edges from [fromId] to [toId]. When [kind] is `null` (default)
     * parent-child and cross-link edges between the pair are both removed.
     * Returns how many edges were removed.
     */
    fun removeEdge(fromId: String, toId: String, kind: MindMapEdgeKind? = null): Int {
        return synchronized(lock) {
            val before = edgeList.size
            edgeList.removeAll {
                it.fromId == fromId && it.toId == toId && (kind == null || it.kind == kind)
            }
            before - edgeList.size
        }
    }

    // ── Node mutation helpers ───────────────────────────────────────────────

    /** Renames a node. Throws [IllegalArgumentException] for an unknown id. */
    fun setLabel(id: String, label: String): SpatialMindMapNode =
        updateNode(id) { it.copy(label = label) }

    /** Changes a node's colour (stored verbatim). Throws for an unknown id. */
    fun setColor(id: String, colorHex: String): SpatialMindMapNode =
        updateNode(id) { it.copy(colorHex = colorHex) }

    /** Pins or unpins a node. Throws for an unknown id. */
    fun setPinned(id: String, pinned: Boolean): SpatialMindMapNode =
        updateNode(id) { it.copy(pinned = pinned) }

    /**
     * Sets the collapse flag. Collapsing a node does not require it to have
     * children yet; the flag takes effect as soon as children are attached.
     * Throws [IllegalArgumentException] for an unknown id.
     */
    fun setCollapsed(id: String, collapsed: Boolean): SpatialMindMapNode =
        updateNode(id) { it.copy(collapsed = collapsed) }

    /** Collapses the subtree rooted at [id]; the node itself stays visible. */
    fun collapse(id: String): SpatialMindMapNode = setCollapsed(id, true)

    /** Expands the subtree rooted at [id]. */
    fun expand(id: String): SpatialMindMapNode = setCollapsed(id, false)

    /** Flips the collapse flag of [id]. */
    fun toggleCollapse(id: String): SpatialMindMapNode =
        updateNode(id) { it.copy(collapsed = !it.collapsed) }

    /** Clears every collapse flag. Returns how many nodes changed. */
    fun expandAll(): Int {
        return synchronized(lock) {
            var changed = 0
            for (id in nodeOrder.keys.toList()) {
                val node = nodeOrder[id] ?: continue
                if (node.collapsed) {
                    nodeOrder[id] = node.copy(collapsed = false)
                    changed++
                }
            }
            changed
        }
    }

    /**
     * Moves a node to an explicit position. Coordinates must be finite.
     * Manual moves are allowed on pinned nodes (pinning only affects layout
     * passes).
     */
    fun setPosition(id: String, x: Float, y: Float, z: Float): SpatialMindMapNode =
        updateNode(id) { it.copy(x = x, y = y, z = z) }

    private fun updateNode(
        id: String,
        transform: (SpatialMindMapNode) -> SpatialMindMapNode,
    ): SpatialMindMapNode {
        return synchronized(lock) {
            val current = nodeOrder[id]
                ?: throw IllegalArgumentException("Unknown node: $id")
            val updated = transform(current)
            require(updated.id == id) { "Node id cannot be changed" }
            validateNode(updated)
            nodeOrder[id] = updated
            updated
        }
    }

    // ── Collapse / visibility ───────────────────────────────────────────────

    /**
     * Computes visibility under subtree collapse.
     *
     * Starting from every collapsed node, all nodes reachable through
     * [MindMapEdgeKind.PARENT_CHILD] edges are marked hidden. The collapsed
     * node itself stays visible. A node shared by multiple parents is hidden
     * when it is a descendant of any collapsed node. Traversals use a visited
     * set, so cyclic parent-child edges terminate; a collapsed node that is
     * itself hidden behind another collapsed node is skipped (its descendants
     * were already hidden by the ancestor's walk).
     */
    fun visibility(): MindMapVisibility {
        return synchronized(lock) {
            computeVisibility(nodeOrder.values.toList(), edgeList.toList())
        }
    }

    /** Ids of currently visible nodes, in insertion order. */
    val visibleNodeIds: List<String>
        get() = visibility().visibleNodeIds

    /** Ids of nodes hidden behind a collapsed ancestor, in insertion order. */
    val hiddenNodeIds: List<String>
        get() = visibility().hiddenNodeIds

    /** Convenience check for whether [id] is currently visible. */
    fun isVisible(id: String): Boolean {
        return synchronized(lock) {
            val hidden = computeVisibility(nodeOrder.values.toList(), edgeList.toList()).hiddenNodeIds
            nodeOrder.containsKey(id) && id !in hidden
        }
    }

    // ── Cycle-safe traversal ────────────────────────────────────────────────

    /**
     * Breadth-first walk of outgoing directed edges starting at [startId],
     * returning node ids in visit order. Each node is visited at most once, so
     * cycles are safe. The start node is always included when it exists.
     *
     * @param includeCrossLinks when `true`, [MindMapEdgeKind.CROSS_LINK] edges
     *   are followed as well as parent-child edges.
     * @param maxDepth maximum number of edges to follow from [startId];
     *   `0` returns only `[startId]`. Must be `>= 0`.
     *
     * Collapse state is ignored: traversal always walks the underlying graph.
     * Unknown [startId] returns an empty list.
     */
    fun traverseFrom(
        startId: String,
        includeCrossLinks: Boolean = false,
        maxDepth: Int = Int.MAX_VALUE,
    ): List<String> {
        require(maxDepth >= 0) { "maxDepth must be >= 0" }
        return synchronized(lock) {
            if (!nodeOrder.containsKey(startId)) return@synchronized emptyList()
            val adjacency = HashMap<String, MutableList<String>>()
            for (edge in edgeList) {
                if (edge.kind == MindMapEdgeKind.CROSS_LINK && !includeCrossLinks) continue
                adjacency.getOrPut(edge.fromId) { ArrayList() }.add(edge.toId)
            }
            val visited = HashSet<String>()
            val result = ArrayList<String>()
            val queue = ArrayDeque<NodeDepth>()
            visited.add(startId)
            queue.addLast(NodeDepth(startId, 0))
            while (queue.isNotEmpty()) {
                val (id, depth) = queue.removeFirst()
                result.add(id)
                if (depth >= maxDepth) continue
                for (next in adjacency[id].orEmpty()) {
                    if (visited.add(next)) {
                        queue.addLast(NodeDepth(next, depth + 1))
                    }
                }
            }
            result
        }
    }

    // ── Search ──────────────────────────────────────────────────────────────

    /**
     * Case-insensitive substring search over node labels and ids.
     *
     * Every node yields at most one hit, using its best-scoring field. Scores:
     *
     *  - `100` label exact match (trimmed, case-insensitive)
     *  - `80`  label prefix match
     *  - `70`  label match starting at a word boundary
     *  - `60`  label substring match
     *  - `45`  id prefix match
     *  - `30`  id substring match
     *
     * Hits are ordered by score descending, then node insertion order. A blank
     * [query] or [limit] of `0` returns an empty list.
     *
     * @param includeHidden when `true` (default) nodes hidden behind a
     *   collapsed ancestor are searched too, so the UI can reveal the path to
     *   a match; pass `false` to restrict results to currently visible nodes.
     * @param limit maximum number of hits returned; must be `>= 0`.
     */
    fun search(
        query: String,
        includeHidden: Boolean = true,
        limit: Int = Int.MAX_VALUE,
    ): List<MindMapSearchHit> {
        require(limit >= 0) { "limit must be >= 0" }
        val needle = query.trim()
        if (needle.isEmpty() || limit == 0) return emptyList()
        return synchronized(lock) {
            val hidden = if (includeHidden) {
                emptySet()
            } else {
                computeVisibility(nodeOrder.values.toList(), edgeList.toList()).hiddenNodeIds.toHashSet()
            }
            val ranked = ArrayList<RankedHit>()
            var order = 0
            for (node in nodeOrder.values) {
                val currentOrder = order++
                if (node.id in hidden) continue
                val hit = matchNode(node, needle) ?: continue
                ranked.add(RankedHit(currentOrder, hit))
            }
            ranked.sortedWith(
                compareByDescending<RankedHit> { it.hit.score }.thenBy { it.order },
            ).take(limit).map { it.hit }
        }
    }

    // ── Mermaid export ──────────────────────────────────────────────────────

    /**
     * Exports the graph as a clean Mermaid `flowchart LR` document.
     *
     * Output format:
     *
     * ```
     * flowchart LR
     *     n_topic["Product Idea"]
     *     n_topic --> n_research["Market Research"]
     *     n_topic -.->|"related"| n_design["Visual Design"]
     * ```
     *
     * Node ids are mapped to collision-free identifiers prefixed with `n_`;
     * labels are whitespace-normalised and escaped (`#`, `"`, `<`, `>`, `&`).
     * Parent-child edges render as solid `-->` arrows, cross-links as dotted
     * `-.->` arrows; an edge label is emitted as `|"label"|` when non-blank.
     * Visible nodes are declared before edges in insertion order.
     *
     * @param includeHidden when `false` (default) hidden nodes and edges
     *   touching them are omitted, matching what the user currently sees;
     *   when `true` the complete graph is exported.
     * @param includeCrossLinks when `false` cross-link edges are omitted;
     *   nodes are unaffected.
     */
    fun exportMermaid(
        includeHidden: Boolean = false,
        includeCrossLinks: Boolean = true,
    ): String {
        return synchronized(lock) {
            val allNodes = nodeOrder.values.toList()
            val allEdges = edgeList.toList()
            val hidden = if (includeHidden) {
                emptySet()
            } else {
                computeVisibility(allNodes, allEdges).hiddenNodeIds.toHashSet()
            }
            val emittedNodes = allNodes.filter { it.id !in hidden }
            if (emittedNodes.isEmpty()) return@synchronized "flowchart LR"

            val lines = ArrayList<String>(emittedNodes.size + allEdges.size + 1)
            lines.add("flowchart LR")
            val mermaidIdByNodeId = HashMap<String, String>()
            val usedIds = HashSet<String>()
            for (node in emittedNodes) {
                val base = "n_" + sanitizeMermaidId(node.id)
                var candidate = base
                var suffix = 2
                while (!usedIds.add(candidate)) {
                    candidate = "${base}_${suffix++}"
                }
                mermaidIdByNodeId[node.id] = candidate
                val label = node.label.trim().ifEmpty { node.id }
                lines.add("    $candidate[\"${escapeMermaidLabel(label)}\"]")
            }
            for (edge in allEdges) {
                if (edge.kind == MindMapEdgeKind.CROSS_LINK && !includeCrossLinks) continue
                val from = mermaidIdByNodeId[edge.fromId] ?: continue
                val to = mermaidIdByNodeId[edge.toId] ?: continue
                val arrow = if (edge.kind == MindMapEdgeKind.CROSS_LINK) "-.->" else "-->"
                val edgeLabel = edge.label
                if (!edgeLabel.isNullOrBlank()) {
                    lines.add("    $from $arrow|\"${escapeMermaidLabel(edgeLabel)}\"| $to")
                } else {
                    lines.add("    $from $arrow $to")
                }
            }
            lines.joinToString("\n")
        }
    }

    // ── Force-directed layout ───────────────────────────────────────────────

    /**
     * Runs [iterations] deterministic steps of the 3D force-directed solver.
     *
     * Forces computed on every iteration:
     *
     *  - **Coulomb repulsion** between every unordered pair of nodes:
     *    `F = REPULSION_STRENGTH / (d² + softening²)` along the line joining
     *    them. Coincident nodes are separated along a deterministic direction
     *    derived from their indices (never random).
     *  - **Hooke springs** along every edge: `F = k · (d − restLength)`.
     *    Parent-child edges use [PARENT_SPRING_STRENGTH] and
     *    [PARENT_REST_LENGTH_METERS]; cross-links use a weaker
     *    [CROSS_LINK_SPRING_STRENGTH] and longer
     *    [CROSS_LINK_REST_LENGTH_METERS].
     *  - Each pairwise force magnitude is capped at [MAX_FORCE]; the net force
     *    on a node is scaled by [STEP_DISPLACEMENT_SCALE] and limited to
     *    [MAX_STEP_METERS] of movement per iteration.
     *  - Every non-pinned node is then clamped to the spherical comfort shell
     *    `MIN_RADIUS_METERS..MAX_RADIUS_METERS` (1.2m..3.5m) around the
     *    viewer. A node at the origin with no net force is placed at
     *    `(0, 0, -MIN_RADIUS_METERS)` directly in front of the viewer.
     *    Pinned nodes keep their exact coordinates even when outside the shell.
     *
     * Calling `stepLayout(1)` N times is bit-identical to `stepLayout(N)`.
     * Hidden (collapsed) nodes participate like any other node; collapse only
     * affects visibility, traversal results and Mermaid export.
     *
     * @param iterations number of solver steps; `0` leaves coordinates
     *   untouched and reports zero displacement. Must be `>= 0`.
     */
    fun stepLayout(iterations: Int = 1): MindMapLayoutResult {
        require(iterations >= 0) { "iterations must be >= 0" }
        return synchronized(lock) {
            val nodes = nodeOrder.values.toList()
            if (nodes.isEmpty()) {
                return@synchronized MindMapLayoutResult(
                    iterations = 0,
                    movedNodeCount = 0,
                    maxDisplacementMeters = 0f,
                    minRadiusMeters = 0f,
                    maxRadiusMeters = 0f,
                )
            }
            val count = nodes.size
            val positions = Array(count) { index ->
                val node = nodes[index]
                doubleArrayOf(node.x.toDouble(), node.y.toDouble(), node.z.toDouble())
            }
            val initialPositions = Array(count) { positions[it].copyOf() }
            val indexById = HashMap<String, Int>(count)
            nodes.forEachIndexed { index, node -> indexById[node.id] = index }

            val springs = ArrayList<Spring>(edgeList.size)
            for (edge in edgeList) {
                val a = indexById[edge.fromId] ?: continue
                val b = indexById[edge.toId] ?: continue
                val parentChild = edge.kind == MindMapEdgeKind.PARENT_CHILD
                springs.add(
                    Spring(
                        a = a,
                        b = b,
                        strength = if (parentChild) PARENT_SPRING_STRENGTH_D else CROSS_LINK_SPRING_STRENGTH_D,
                        restLength = if (parentChild) PARENT_REST_LENGTH_D else CROSS_LINK_REST_LENGTH_D,
                    ),
                )
            }

            val forces = Array(count) { DoubleArray(3) }
            for (unusedIteration in 0 until iterations) {
                for (i in 0 until count) {
                    forces[i][0] = 0.0
                    forces[i][1] = 0.0
                    forces[i][2] = 0.0
                }

                // Coulomb repulsion: every unordered pair pushes apart.
                for (i in 0 until count - 1) {
                    val pi = positions[i]
                    for (j in i + 1 until count) {
                        val pj = positions[j]
                        val dx = pi[0] - pj[0]
                        val dy = pi[1] - pj[1]
                        val dz = pi[2] - pj[2]
                        val distSq = dx * dx + dy * dy + dz * dz
                        val dist = sqrt(distSq)
                        if (dist < COINCIDENT_EPSILON) {
                            val dir = deterministicDirection(i, j)
                            val magnitude = MAX_FORCE_D
                            forces[i][0] += dir[0] * magnitude
                            forces[i][1] += dir[1] * magnitude
                            forces[i][2] += dir[2] * magnitude
                            forces[j][0] -= dir[0] * magnitude
                            forces[j][1] -= dir[1] * magnitude
                            forces[j][2] -= dir[2] * magnitude
                        } else {
                            val magnitude = min(
                                REPULSION_STRENGTH_D / (distSq + SOFTENING_SQ),
                                MAX_FORCE_D,
                            )
                            val ux = dx / dist
                            val uy = dy / dist
                            val uz = dz / dist
                            forces[i][0] += ux * magnitude
                            forces[i][1] += uy * magnitude
                            forces[i][2] += uz * magnitude
                            forces[j][0] -= ux * magnitude
                            forces[j][1] -= uy * magnitude
                            forces[j][2] -= uz * magnitude
                        }
                    }
                }

                // Hooke spring attraction along every edge.
                for (spring in springs) {
                    val pa = positions[spring.a]
                    val pb = positions[spring.b]
                    val dx = pa[0] - pb[0]
                    val dy = pa[1] - pb[1]
                    val dz = pa[2] - pb[2]
                    val dist = sqrt(dx * dx + dy * dy + dz * dz)
                    val ux: Double
                    val uy: Double
                    val uz: Double
                    if (dist < COINCIDENT_EPSILON) {
                        val dir = deterministicDirection(spring.a, spring.b)
                        ux = dir[0]
                        uy = dir[1]
                        uz = dir[2]
                    } else {
                        ux = dx / dist
                        uy = dy / dist
                        uz = dz / dist
                    }
                    val extension = dist - spring.restLength
                    val magnitude = (spring.strength * extension).coerceIn(-MAX_FORCE_D, MAX_FORCE_D)
                    // `u` points from b to a: a stretched spring pulls a toward b
                    // (-u) and b toward a (+u); a compressed spring reverses this.
                    forces[spring.a][0] -= ux * magnitude
                    forces[spring.a][1] -= uy * magnitude
                    forces[spring.a][2] -= uz * magnitude
                    forces[spring.b][0] += ux * magnitude
                    forces[spring.b][1] += uy * magnitude
                    forces[spring.b][2] += uz * magnitude
                }

                // Integrate non-pinned nodes and clamp them back into the shell.
                for (i in 0 until count) {
                    if (nodes[i].pinned) continue
                    var moveX = forces[i][0] * STEP_DISPLACEMENT_SCALE_D
                    var moveY = forces[i][1] * STEP_DISPLACEMENT_SCALE_D
                    var moveZ = forces[i][2] * STEP_DISPLACEMENT_SCALE_D
                    val moveLength = sqrt(moveX * moveX + moveY * moveY + moveZ * moveZ)
                    if (moveLength > MAX_STEP_D) {
                        val scale = MAX_STEP_D / moveLength
                        moveX *= scale
                        moveY *= scale
                        moveZ *= scale
                    }
                    positions[i][0] += moveX
                    positions[i][1] += moveY
                    positions[i][2] += moveZ
                    clampToComfortShell(positions[i])
                    // Round each iteration's result to the stored Float precision so
                    // stepLayout(1) repeated N times is bit-identical to stepLayout(N).
                    positions[i][0] = positions[i][0].toFloat().toDouble()
                    positions[i][1] = positions[i][1].toFloat().toDouble()
                    positions[i][2] = positions[i][2].toFloat().toDouble()
                }
            }

            finishLayoutLocked(
                nodes = nodes,
                positions = positions,
                initialPositions = initialPositions,
                iterations = iterations,
            )
        }
    }

    // ── Radial-arc instant preset ───────────────────────────────────────────

    /**
     * Instantly lays the graph out on concentric spherical arcs facing the
     * viewer — no iteration, fully deterministic.
     *
     * Tree roots sit straight ahead at [RADIAL_ROOT_RADIUS_METERS]; each
     * parent-child generation moves outward by [RADIAL_LEVEL_STEP_METERS] and
     * is clamped to `MIN_RADIUS_METERS..MAX_RADIUS_METERS` (so deep levels
     * stack on the outer shell at 3.5m). Each node's angular sector is split
     * evenly among its children, keeping sibling subtrees contiguous within
     * ±[RADIAL_ARC_HALF_SPAN_DEGREES] around the forward axis. Branches fan
     * vertically by [RADIAL_ELEVATION_STEP_DEGREES] per sibling (clamped to
     * ±[RADIAL_MAX_ELEVATION_DEGREES]); each sibling's elevation offset is
     * `(index - (count - 1) / 2) * RADIAL_ELEVATION_STEP_DEGREES` added to its
     * parent's elevation, so every placed node stays inside a 70° forward
     * cone. Cross-links do not influence placement.
     *
     * When the graph has several disconnected components, the horizontal fan
     * is divided evenly between their roots (primary root first). Cycles and
     * multiple parents are handled by breadth-first discovery, so every node
     * receives exactly one position and no recursion is used. Traversal order
     * for the hierarchy is parent-child edge insertion order.
     *
     * Pinned nodes keep their coordinates when [preservePinned] is `true`
     * (default). Remaining nodes are written immediately and the returned
     * result reports `iterations = 0`.
     *
     * @param rootId optional explicit root; must exist. When `null`, the first
     *   node in insertion order without an incoming parent-child edge is used,
     *   falling back to the first node when every node has a parent (cycles).
     */
    fun applyRadialArcLayout(
        rootId: String? = null,
        preservePinned: Boolean = true,
    ): MindMapLayoutResult {
        return synchronized(lock) {
            val nodes = nodeOrder.values.toList()
            if (nodes.isEmpty()) {
                return@synchronized MindMapLayoutResult(
                    iterations = 0,
                    movedNodeCount = 0,
                    maxDisplacementMeters = 0f,
                    minRadiusMeters = 0f,
                    maxRadiusMeters = 0f,
                )
            }
            val targets = computeRadialArcPositions(nodes, edgeList, rootId)
            var moved = 0
            var maxDisplacement = 0.0
            var minRadius = Double.POSITIVE_INFINITY
            var maxRadius = 0.0
            for (node in nodes) {
                val target = targets[node.id]
                var nx = node.x
                var ny = node.y
                var nz = node.z
                if (target != null && !(preservePinned && node.pinned)) {
                    nx = target[0]
                    ny = target[1]
                    nz = target[2]
                    val dx = nx.toDouble() - node.x.toDouble()
                    val dy = ny.toDouble() - node.y.toDouble()
                    val dz = nz.toDouble() - node.z.toDouble()
                    val displacement = sqrt(dx * dx + dy * dy + dz * dz)
                    if (displacement > MOVED_EPSILON) moved++
                    if (displacement > maxDisplacement) maxDisplacement = displacement
                    if (nx != node.x || ny != node.y || nz != node.z) {
                        nodeOrder[node.id] = node.copy(x = nx, y = ny, z = nz)
                    }
                }
                val radius = sqrt(
                    nx.toDouble() * nx.toDouble() +
                        ny.toDouble() * ny.toDouble() +
                        nz.toDouble() * nz.toDouble(),
                )
                minRadius = min(minRadius, radius)
                maxRadius = max(maxRadius, radius)
            }
            MindMapLayoutResult(
                iterations = 0,
                movedNodeCount = moved,
                maxDisplacementMeters = maxDisplacement.toFloat(),
                minRadiusMeters = minRadius.toFloat(),
                maxRadiusMeters = maxRadius.toFloat(),
            )
        }
    }

    // ── Field-of-view helper ────────────────────────────────────────────────

    /**
     * Returns `true` when [node] lies inside the forward field-of-view cone of
     * half-angle `fieldOfViewDegrees / 2` around the -Z axis. Nodes at the
     * viewer origin return `false`. The default is the 70° spatial FOV used by
     * the comfort-shell sizing.
     */
    fun isInsideFieldOfView(
        node: SpatialMindMapNode,
        fieldOfViewDegrees: Float = FIELD_OF_VIEW_DEGREES,
    ): Boolean {
        require(fieldOfViewDegrees > 0f && fieldOfViewDegrees < 180f) {
            "fieldOfViewDegrees must be between 0 and 180"
        }
        val x = node.x.toDouble()
        val y = node.y.toDouble()
        val z = node.z.toDouble()
        val radius = sqrt(x * x + y * y + z * z)
        if (radius < 1e-6) return false
        val cosAngle = (-z / radius).coerceIn(-1.0, 1.0)
        val angleDegrees = Math.toDegrees(acos(cosAngle))
        return angleDegrees <= fieldOfViewDegrees / 2.0 + 1e-4
    }

    // ── Internals ───────────────────────────────────────────────────────────

    private fun validateNode(node: SpatialMindMapNode) {
        require(node.id.isNotBlank()) { "Node id must not be blank" }
        require(node.x.isFinite() && node.y.isFinite() && node.z.isFinite()) {
            "Node ${node.id} has non-finite coordinates"
        }
        require(node.colorHex.isNotBlank()) { "Node ${node.id} colorHex must not be blank" }
    }

    private fun validateEdge(edge: MindMapEdge) {
        require(edge.fromId != edge.toId) {
            "Self-loop edges are not allowed: ${edge.fromId}"
        }
        require(nodeOrder.containsKey(edge.fromId)) {
            "Unknown edge source: ${edge.fromId}"
        }
        require(nodeOrder.containsKey(edge.toId)) {
            "Unknown edge target: ${edge.toId}"
        }
    }

    private fun computeVisibility(
        nodes: List<SpatialMindMapNode>,
        edges: List<MindMapEdge>,
    ): MindMapVisibility {
        val children = HashMap<String, MutableList<String>>()
        for (edge in edges) {
            if (edge.kind == MindMapEdgeKind.PARENT_CHILD) {
                children.getOrPut(edge.fromId) { ArrayList() }.add(edge.toId)
            }
        }
        val hidden = HashSet<String>()
        val stack = ArrayDeque<String>()
        for (node in nodes) {
            if (!node.collapsed || node.id in hidden) continue
            // Protect the collapsed origin itself in cyclic graphs while still
            // hiding every strict descendant.
            stack.clear()
            for (child in children[node.id].orEmpty()) {
                if (child != node.id && hidden.add(child)) {
                    stack.addLast(child)
                }
            }
            while (stack.isNotEmpty()) {
                val current = stack.removeLast()
                for (child in children[current].orEmpty()) {
                    if (child != node.id && hidden.add(child)) {
                        stack.addLast(child)
                    }
                }
            }
        }
        val visibleIds = ArrayList<String>(nodes.size)
        val hiddenIds = ArrayList<String>()
        for (node in nodes) {
            if (node.id in hidden) hiddenIds.add(node.id) else visibleIds.add(node.id)
        }
        val visibleEdges = edges.filter { it.fromId !in hidden && it.toId !in hidden }
        return MindMapVisibility(
            visibleNodeIds = visibleIds,
            hiddenNodeIds = hiddenIds,
            visibleEdges = visibleEdges,
        )
    }

    private fun matchNode(node: SpatialMindMapNode, needle: String): MindMapSearchHit? {
        val labelIndex = node.label.indexOf(needle, ignoreCase = true)
        if (labelIndex >= 0) {
            val score = when {
                node.label.trim().equals(needle, ignoreCase = true) -> 100
                node.label.startsWith(needle, ignoreCase = true) -> 80
                labelIndex == 0 || !node.label[labelIndex - 1].isLetterOrDigit() -> 70
                else -> 60
            }
            return MindMapSearchHit(
                nodeId = node.id,
                label = node.label,
                matchedField = MindMapMatchField.LABEL,
                matchStart = labelIndex,
                matchLength = needle.length,
                score = score,
            )
        }
        val idIndex = node.id.indexOf(needle, ignoreCase = true)
        if (idIndex >= 0) {
            return MindMapSearchHit(
                nodeId = node.id,
                label = node.label,
                matchedField = MindMapMatchField.ID,
                matchStart = idIndex,
                matchLength = needle.length,
                score = if (idIndex == 0) 45 else 30,
            )
        }
        return null
    }

    private fun finishLayoutLocked(
        nodes: List<SpatialMindMapNode>,
        positions: Array<DoubleArray>,
        initialPositions: Array<DoubleArray>,
        iterations: Int,
    ): MindMapLayoutResult {
        var moved = 0
        var maxDisplacement = 0.0
        var minRadius = Double.POSITIVE_INFINITY
        var maxRadius = 0.0
        for (i in nodes.indices) {
            val node = nodes[i]
            val px = positions[i][0]
            val py = positions[i][1]
            val pz = positions[i][2]
            val nx = px.toFloat()
            val ny = py.toFloat()
            val nz = pz.toFloat()
            val dx = px - initialPositions[i][0]
            val dy = py - initialPositions[i][1]
            val dz = pz - initialPositions[i][2]
            val displacement = sqrt(dx * dx + dy * dy + dz * dz)
            if (!node.pinned && displacement > MOVED_EPSILON) moved++
            if (displacement > maxDisplacement) maxDisplacement = displacement
            if (nx != node.x || ny != node.y || nz != node.z) {
                nodeOrder[node.id] = node.copy(x = nx, y = ny, z = nz)
            }
            val radius = sqrt(
                nx.toDouble() * nx.toDouble() +
                    ny.toDouble() * ny.toDouble() +
                    nz.toDouble() * nz.toDouble(),
            )
            minRadius = min(minRadius, radius)
            maxRadius = max(maxRadius, radius)
        }
        return MindMapLayoutResult(
            iterations = iterations,
            movedNodeCount = moved,
            maxDisplacementMeters = maxDisplacement.toFloat(),
            minRadiusMeters = minRadius.toFloat(),
            maxRadiusMeters = maxRadius.toFloat(),
        )
    }

    private fun computeRadialArcPositions(
        nodes: List<SpatialMindMapNode>,
        edges: List<MindMapEdge>,
        requestedRootId: String?,
    ): Map<String, FloatArray> {
        val nodeIds = nodes.map { it.id }
        val nodeSet = nodeIds.toHashSet()
        val children = HashMap<String, MutableList<String>>()
        val hasParent = HashSet<String>()
        for (edge in edges) {
            if (edge.kind != MindMapEdgeKind.PARENT_CHILD) continue
            if (edge.fromId !in nodeSet || edge.toId !in nodeSet) continue
            val siblings = children.getOrPut(edge.fromId) { ArrayList() }
            if (edge.toId !in siblings) siblings.add(edge.toId)
            hasParent.add(edge.toId)
        }
        val primaryRoot = if (requestedRootId != null) {
            require(requestedRootId in nodeSet) { "Unknown root node: $requestedRootId" }
            requestedRootId
        } else {
            nodeIds.firstOrNull { it !in hasParent } ?: nodeIds.first()
        }

        // Break cycles / multiple parents with deterministic BFS discovery.
        val visited = HashSet<String>()
        val treeChildren = HashMap<String, MutableList<String>>()
        val componentRoots = ArrayList<String>()
        fun discover(root: String) {
            componentRoots.add(root)
            val queue = ArrayDeque<String>()
            visited.add(root)
            queue.addLast(root)
            while (queue.isNotEmpty()) {
                val id = queue.removeFirst()
                for (child in children[id].orEmpty()) {
                    if (visited.add(child)) {
                        treeChildren.getOrPut(id) { ArrayList() }.add(child)
                        queue.addLast(child)
                    }
                }
            }
        }
        discover(primaryRoot)
        for (id in nodeIds) {
            if (id !in visited) discover(id)
        }

        val positions = HashMap<String, FloatArray>(nodes.size)
        val halfSpan = RADIAL_ARC_HALF_SPAN_DEGREES_D
        val componentSpan = 2.0 * halfSpan / componentRoots.size
        for ((componentIndex, root) in componentRoots.withIndex()) {
            val start = -halfSpan + componentIndex * componentSpan
            val end = start + componentSpan
            val stack = ArrayDeque<ArcFrame>()
            stack.addLast(ArcFrame(root, depth = 0, sectorStart = start, sectorEnd = end, elevationDeg = 0.0))
            while (stack.isNotEmpty()) {
                val frame = stack.removeLast()
                val thetaDeg = (frame.sectorStart + frame.sectorEnd) / 2.0
                val radius = (RADIAL_ROOT_RADIUS_D + frame.depth * RADIAL_LEVEL_STEP_D)
                    .coerceIn(MIN_RADIUS_D, MAX_RADIUS_D)
                val theta = Math.toRadians(thetaDeg)
                val elevation = Math.toRadians(frame.elevationDeg)
                val cosElevation = cos(elevation)
                positions[frame.nodeId] = floatArrayOf(
                    (radius * sin(theta) * cosElevation).toFloat(),
                    (radius * sin(elevation)).toFloat(),
                    (-radius * cos(theta) * cosElevation).toFloat(),
                )
                val kids = treeChildren[frame.nodeId].orEmpty()
                if (kids.isEmpty()) continue
                val childWidth = (frame.sectorEnd - frame.sectorStart) / kids.size
                for (i in kids.indices.reversed()) {
                    val childStart = frame.sectorStart + i * childWidth
                    val offset = (i - (kids.size - 1) / 2.0) * RADIAL_ELEVATION_STEP_DEGREES_D
                    val childElevation = (frame.elevationDeg + offset)
                        .coerceIn(-RADIAL_MAX_ELEVATION_DEGREES_D, RADIAL_MAX_ELEVATION_DEGREES_D)
                    stack.addLast(
                        ArcFrame(
                            nodeId = kids[i],
                            depth = frame.depth + 1,
                            sectorStart = childStart,
                            sectorEnd = childStart + childWidth,
                            elevationDeg = childElevation,
                        ),
                    )
                }
            }
        }
        return positions
    }

    private fun sanitizeMermaidId(id: String): String {
        val builder = StringBuilder(id.length)
        for (ch in id) {
            val safe = ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch == '_'
            builder.append(if (safe) ch else '_')
        }
        return builder.toString()
    }

    private fun escapeMermaidLabel(raw: String): String {
        val normalized = StringBuilder(raw.length)
        var pendingSpace = false
        for (ch in raw.trim()) {
            if (ch.isWhitespace()) {
                pendingSpace = true
            } else {
                if (pendingSpace && normalized.isNotEmpty()) normalized.append(' ')
                pendingSpace = false
                normalized.append(ch)
            }
        }
        val escaped = StringBuilder(normalized.length + 8)
        for (ch in normalized) {
            when (ch) {
                '#' -> escaped.append("#35;")
                '"' -> escaped.append("#quot;")
                '<' -> escaped.append("#lt;")
                '>' -> escaped.append("#gt;")
                '&' -> escaped.append("#amp;")
                else -> escaped.append(ch)
            }
        }
        return escaped.toString()
    }

    private fun clampToComfortShell(position: DoubleArray) {
        val x = position[0]
        val y = position[1]
        val z = position[2]
        val radius = sqrt(x * x + y * y + z * z)
        if (radius < COINCIDENT_EPSILON) {
            position[0] = 0.0
            position[1] = 0.0
            position[2] = -MIN_RADIUS_D
            return
        }
        if (radius < MIN_RADIUS_D) {
            val scale = MIN_RADIUS_D / radius
            position[0] = x * scale
            position[1] = y * scale
            position[2] = z * scale
        } else if (radius > MAX_RADIUS_D) {
            val scale = MAX_RADIUS_D / radius
            position[0] = x * scale
            position[1] = y * scale
            position[2] = z * scale
        }
    }

    private fun deterministicDirection(i: Int, j: Int): DoubleArray {
        val a = (i * 37 + j * 91 + 1) * GOLDEN_ANGLE
        val b = (i * 53 + j * 29 + 1) * 1.618033988749895
        val cosB = cos(b)
        return doubleArrayOf(cos(a) * cosB, sin(b), sin(a) * cosB)
    }

    private data class NodeDepth(val id: String, val depth: Int)

    private data class RankedHit(val order: Int, val hit: MindMapSearchHit)

    private data class Spring(
        val a: Int,
        val b: Int,
        val strength: Double,
        val restLength: Double,
    )

    private data class ArcFrame(
        val nodeId: String,
        val depth: Int,
        val sectorStart: Double,
        val sectorEnd: Double,
        val elevationDeg: Double,
    )

    private fun MindMapEdge.sameKey(other: MindMapEdge): Boolean =
        fromId == other.fromId && toId == other.toId && kind == other.kind

    companion object {
        /** Default bubble colour (Blood Aura violet). */
        const val DEFAULT_NODE_COLOR: String = "#7C4DFF"

        /** Inner bound of the comfort shell in metres. */
        const val MIN_RADIUS_METERS: Float = 1.2f

        /** Outer bound of the comfort shell in metres. */
        const val MAX_RADIUS_METERS: Float = 3.5f

        /** Headset field of view (degrees) the shell is sized for. */
        const val FIELD_OF_VIEW_DEGREES: Float = 70f

        /** Half-width of the radial-arc fan; keeps arcs inside the 70° cone. */
        const val RADIAL_ARC_HALF_SPAN_DEGREES: Float = 30f

        /** Distance of a radial-arc root from the viewer. */
        const val RADIAL_ROOT_RADIUS_METERS: Float = 1.6f

        /** Extra shell radius per parent-child generation in the radial preset. */
        const val RADIAL_LEVEL_STEP_METERS: Float = 0.55f

        /** Vertical fan increment per sibling in the radial preset. */
        const val RADIAL_ELEVATION_STEP_DEGREES: Float = 8f

        /** Clamp for vertical elevation in the radial preset. */
        const val RADIAL_MAX_ELEVATION_DEGREES: Float = 16f

        /** Coulomb repulsion constant (force at 1m before softening). */
        const val REPULSION_STRENGTH: Float = 0.9f

        /** Hooke spring stiffness for parent-child edges. */
        const val PARENT_SPRING_STRENGTH: Float = 2.0f

        /** Hooke spring stiffness for cross-link edges. */
        const val CROSS_LINK_SPRING_STRENGTH: Float = 0.5f

        /** Natural spring length for parent-child edges in metres. */
        const val PARENT_REST_LENGTH_METERS: Float = 1.5f

        /** Natural spring length for cross-link edges in metres. */
        const val CROSS_LINK_REST_LENGTH_METERS: Float = 2.4f

        /** Converts forces into metres of movement per iteration. */
        const val STEP_DISPLACEMENT_SCALE: Float = 0.15f

        /** Maximum distance an unpinned node can travel in one iteration. */
        const val MAX_STEP_METERS: Float = 0.25f

        /** Softening length that keeps Coulomb forces finite near d = 0. */
        const val FORCE_SOFTENING_METERS: Float = 0.05f

        /** Upper bound on any single pairwise force magnitude. */
        const val MAX_FORCE: Float = 40f

        private const val COINCIDENT_EPSILON: Double = 1e-6
        private const val MOVED_EPSILON: Double = 1e-6
        private const val GOLDEN_ANGLE: Double = 2.399963229728653
        private val MIN_RADIUS_D: Double = MIN_RADIUS_METERS.toDouble()
        private val MAX_RADIUS_D: Double = MAX_RADIUS_METERS.toDouble()
        private val RADIAL_ARC_HALF_SPAN_DEGREES_D: Double = RADIAL_ARC_HALF_SPAN_DEGREES.toDouble()
        private val RADIAL_ROOT_RADIUS_D: Double = RADIAL_ROOT_RADIUS_METERS.toDouble()
        private val RADIAL_LEVEL_STEP_D: Double = RADIAL_LEVEL_STEP_METERS.toDouble()
        private val RADIAL_ELEVATION_STEP_DEGREES_D: Double = RADIAL_ELEVATION_STEP_DEGREES.toDouble()
        private val RADIAL_MAX_ELEVATION_DEGREES_D: Double = RADIAL_MAX_ELEVATION_DEGREES.toDouble()
        private val REPULSION_STRENGTH_D: Double = REPULSION_STRENGTH.toDouble()
        private val PARENT_SPRING_STRENGTH_D: Double = PARENT_SPRING_STRENGTH.toDouble()
        private val CROSS_LINK_SPRING_STRENGTH_D: Double = CROSS_LINK_SPRING_STRENGTH.toDouble()
        private val PARENT_REST_LENGTH_D: Double = PARENT_REST_LENGTH_METERS.toDouble()
        private val CROSS_LINK_REST_LENGTH_D: Double = CROSS_LINK_REST_LENGTH_METERS.toDouble()
        private val STEP_DISPLACEMENT_SCALE_D: Double = STEP_DISPLACEMENT_SCALE.toDouble()
        private val MAX_STEP_D: Double = MAX_STEP_METERS.toDouble()
        private val MAX_FORCE_D: Double = MAX_FORCE.toDouble()
        private val SOFTENING_SQ: Double =
            FORCE_SOFTENING_METERS.toDouble() * FORCE_SOFTENING_METERS.toDouble()
    }
}
