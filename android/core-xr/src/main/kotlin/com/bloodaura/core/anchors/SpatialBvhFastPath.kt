package com.bloodaura.core.anchors

import com.bloodaura.core.perf.Aabb3D
import com.bloodaura.core.perf.Ray3D
import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Input box for [SpatialBvhFastPath]. Bounds are in metres in Aura's
 * head-relative room space; validation guarantees finite bounds and
 * `min <= max` on every axis.
 */
data class BvhFastPathEntry(
    val id: String,
    val minX: Float,
    val minY: Float,
    val minZ: Float,
    val maxX: Float,
    val maxY: Float,
    val maxZ: Float,
) {
    init {
        require(id.isNotEmpty()) { "BvhFastPathEntry id must not be empty" }
        require(
            minX.isFinite() && minY.isFinite() && minZ.isFinite() &&
                maxX.isFinite() && maxY.isFinite() && maxZ.isFinite(),
        ) { "BvhFastPathEntry bounds must be finite" }
        require(minX <= maxX && minY <= maxY && minZ <= maxZ) {
            "BvhFastPathEntry min must be <= max on every axis"
        }
    }

    constructor(id: String, bounds: Aabb3D) : this(
        id = id,
        minX = bounds.minX,
        minY = bounds.minY,
        minZ = bounds.minZ,
        maxX = bounds.maxX,
        maxY = bounds.maxY,
        maxZ = bounds.maxZ,
    )
}

/**
 * Serializable snapshot of the fast-path BVH build and traversal counters.
 */
@Serializable
data class BvhFastPathStats(
    val nodeCount: Int,
    val leafCount: Int,
    val maxDepth: Int,
    val lastVisitedNodes: Int,
    val refitCount: Int,
)

/**
 * Zero-allocation flat-array SoA BVH raycaster tuned for 120 Hz gaze and
 * 26-joint hand-ray hit testing against up to [MAX_ENTRIES] spatial panels or
 * anchors.
 *
 * - All node bounds live in six flat `FloatArray`s and child/item links in
 *   `IntArray`s; query traversal never allocates objects.
 * - Nearest hits are returned as a packed `Long` (see [packHit], [hitIndex],
 *   [hitDistance]) to keep [raycastNearest] and [raycastBatch] allocation-free.
 * - A single reusable `IntArray(64)` traversal stack and pre-computed
 *   reciprocal ray directions (`invDirX/Y/Z`) are reused across every ray.
 * - [updateBounds] moves one item's box and refits only its ancestor chain,
 *   avoiding a full rebuild while tracking moving anchors/panels.
 * - Zero direction components are handled explicitly; NaN/Inf origins,
 *   directions, bounds and distances are rejected without traversing.
 * - Not thread-safe: query/update from a single render/input thread.
 */
class SpatialBvhFastPath(
    private val maxEntries: Int = MAX_ENTRIES,
) {
    init {
        require(maxEntries in 1..MAX_ENTRIES) {
            "maxEntries must be in 1..$MAX_ENTRIES"
        }
    }

    private var entryCount: Int = 0
    private var nodeCount: Int = 0
    private var leafCount: Int = 0
    private var maxDepth: Int = 0
    private var refitCount: Int = 0
    private var lastVisitedNodes: Int = 0

    // Items stored by input index (SoA, flat primitive arrays).
    private val ids: Array<String> = Array(maxEntries) { "" }
    private val idToIndex = HashMap<String, Int>(maxEntries * 2)
    private val itemMinX = FloatArray(maxEntries)
    private val itemMinY = FloatArray(maxEntries)
    private val itemMinZ = FloatArray(maxEntries)
    private val itemMaxX = FloatArray(maxEntries)
    private val itemMaxY = FloatArray(maxEntries)
    private val itemMaxZ = FloatArray(maxEntries)
    private val leafNodeOfItem = IntArray(maxEntries)

    // Binary BVH nodes (2 * n - 1 used). Leaf nodes carry nodeItem >= 0.
    private val nodeCapacity = maxEntries * 2
    private val nodeMinX = FloatArray(nodeCapacity)
    private val nodeMinY = FloatArray(nodeCapacity)
    private val nodeMinZ = FloatArray(nodeCapacity)
    private val nodeMaxX = FloatArray(nodeCapacity)
    private val nodeMaxY = FloatArray(nodeCapacity)
    private val nodeMaxZ = FloatArray(nodeCapacity)
    private val nodeLeft = IntArray(nodeCapacity) { -1 }
    private val nodeRight = IntArray(nodeCapacity) { -1 }
    private val nodeItem = IntArray(nodeCapacity) { -1 }
    private val nodeParent = IntArray(nodeCapacity) { -1 }

    // Reused traversal stack (zero allocation per ray/batch).
    private val stack = IntArray(STACK_SIZE)

    // Reused build scratch.
    private val buildOrder = IntArray(maxEntries)

    val size: Int get() = entryCount
    val isEmpty: Boolean get() = entryCount == 0
    val capacity: Int get() = maxEntries
    val statsSnapshot: BvhFastPathStats
        get() = BvhFastPathStats(
            nodeCount = nodeCount,
            leafCount = leafCount,
            maxDepth = maxDepth,
            lastVisitedNodes = lastVisitedNodes,
            refitCount = refitCount,
        )

    /** Returns an immutable snapshot of the current build/traversal stats. */
    fun stats(): BvhFastPathStats = statsSnapshot

    /**
     * Rebuilds the whole BVH from [entries]. Allocation happens only here,
     * never during ray queries. Duplicate ids and counts above [maxEntries]
     * are rejected.
     */
    fun rebuild(entries: List<BvhFastPathEntry>) {
        val n = entries.size
        require(n <= maxEntries) {
            "SpatialBvhFastPath supports at most $maxEntries entries, got $n"
        }

        idToIndex.clear()
        nodeCount = 0
        entryCount = n
        leafCount = n
        maxDepth = 0
        refitCount = 0
        lastVisitedNodes = 0

        if (n == 0) return

        for (i in 0 until n) {
            val e = entries[i]
            require(idToIndex.put(e.id, i) == null) {
                "Duplicate BvhFastPathEntry id: ${e.id}"
            }
            ids[i] = e.id
            itemMinX[i] = e.minX
            itemMinY[i] = e.minY
            itemMinZ[i] = e.minZ
            itemMaxX[i] = e.maxX
            itemMaxY[i] = e.maxY
            itemMaxZ[i] = e.maxZ
            buildOrder[i] = i
        }

        buildNode(l = 0, r = n - 1, depth = 0, parent = -1)
    }

    /** Clears the index. Node/item arrays are retained for reuse. */
    fun clear() {
        idToIndex.clear()
        entryCount = 0
        nodeCount = 0
        leafCount = 0
        maxDepth = 0
        refitCount = 0
        lastVisitedNodes = 0
    }

    /**
     * Incrementally moves one item's AABB and refits its ancestor chain.
     * Returns false when [id] is unknown or the new bounds are invalid.
     */
    fun updateBounds(
        id: String,
        minX: Float,
        minY: Float,
        minZ: Float,
        maxX: Float,
        maxY: Float,
        maxZ: Float,
    ): Boolean {
        val item = idToIndex[id] ?: return false
        if (!minX.isFinite() || !minY.isFinite() || !minZ.isFinite() ||
            !maxX.isFinite() || !maxY.isFinite() || !maxZ.isFinite()
        ) {
            return false
        }
        if (minX > maxX || minY > maxY || minZ > maxZ) return false

        itemMinX[item] = minX
        itemMinY[item] = minY
        itemMinZ[item] = minZ
        itemMaxX[item] = maxX
        itemMaxY[item] = maxY
        itemMaxZ[item] = maxZ

        val leaf = leafNodeOfItem[item]
        nodeMinX[leaf] = minX
        nodeMinY[leaf] = minY
        nodeMinZ[leaf] = minZ
        nodeMaxX[leaf] = maxX
        nodeMaxY[leaf] = maxY
        nodeMaxZ[leaf] = maxZ

        var parent = nodeParent[leaf]
        while (parent >= 0) {
            val left = nodeLeft[parent]
            val right = nodeRight[parent]
            nodeMinX[parent] = minOf(nodeMinX[left], nodeMinX[right])
            nodeMinY[parent] = minOf(nodeMinY[left], nodeMinY[right])
            nodeMinZ[parent] = minOf(nodeMinZ[left], nodeMinZ[right])
            nodeMaxX[parent] = maxOf(nodeMaxX[left], nodeMaxX[right])
            nodeMaxY[parent] = maxOf(nodeMaxY[left], nodeMaxY[right])
            nodeMaxZ[parent] = maxOf(nodeMaxZ[left], nodeMaxZ[right])
            parent = nodeParent[parent]
        }

        refitCount++
        return true
    }

    /** Convenience overload accepting an [Aabb3D]. */
    fun updateBounds(id: String, bounds: Aabb3D): Boolean = updateBounds(
        id = id,
        minX = bounds.minX,
        minY = bounds.minY,
        minZ = bounds.minZ,
        maxX = bounds.maxX,
        maxY = bounds.maxY,
        maxZ = bounds.maxZ,
    )

    /**
     * Finds the nearest box hit by a ray within [maxDistance] metres.
     *
     * Returns a packed result (see [hitIndex] / [hitDistance]) or [MISS].
     * The direction need not be unit length. Equal-distance ties prefer the
     * lexicographically smaller id. Allocation-free.
     */
    fun raycastNearest(
        ox: Float,
        oy: Float,
        oz: Float,
        dx: Float,
        dy: Float,
        dz: Float,
        maxDistance: Float,
    ): Long {
        lastVisitedNodes = 0
        if (entryCount == 0 || nodeCount == 0) return MISS
        if (!maxDistance.isFinite() || maxDistance < 0f) return MISS
        if (!ox.isFinite() || !oy.isFinite() || !oz.isFinite()) return MISS
        if (!dx.isFinite() || !dy.isFinite() || !dz.isFinite()) return MISS

        // Scale by the largest component so huge/subnormal finite vectors
        // normalize without overflow or underflow.
        val maxAbs = max(abs(dx), max(abs(dy), abs(dz)))
        if (!maxAbs.isFinite() || maxAbs <= 0f) return MISS
        val sx = dx / maxAbs
        val sy = dy / maxAbs
        val sz = dz / maxAbs
        val scaledLen = sqrt(sx * sx + sy * sy + sz * sz)
        if (!scaledLen.isFinite() || scaledLen <= 1e-6f) return MISS

        val ndx = sx / scaledLen
        val ndy = sy / scaledLen
        val ndz = sz / scaledLen
        if (!ndx.isFinite() || !ndy.isFinite() || !ndz.isFinite()) return MISS
        if (ndx == 0f && ndy == 0f && ndz == 0f) return MISS

        // Pre-computed reciprocal direction; zero components use parallel-slab
        // checks in slabHitDistance to avoid 0 * Inf = NaN.
        val invDirX = if (ndx == 0f) 0f else 1f / ndx
        val invDirY = if (ndy == 0f) 0f else 1f / ndy
        val invDirZ = if (ndz == 0f) 0f else 1f / ndz
        if (!invDirX.isFinite() || !invDirY.isFinite() || !invDirZ.isFinite()) return MISS

        val rootT = slabHitDistance(
            ox, oy, oz, invDirX, invDirY, invDirZ,
            nodeMinX[0], nodeMinY[0], nodeMinZ[0],
            nodeMaxX[0], nodeMaxY[0], nodeMaxZ[0],
            maxDistance,
        )
        if (rootT < 0f) return MISS

        var bestDist = maxDistance
        var bestItem = -1
        var bestId = ""
        var stackSize = 0
        stack[stackSize++] = 0
        var visited = 0

        while (stackSize > 0) {
            val node = stack[--stackSize]
            visited++
            val item = nodeItem[node]
            if (item >= 0) {
                val d = slabHitDistance(
                    ox, oy, oz, invDirX, invDirY, invDirZ,
                    itemMinX[item], itemMinY[item], itemMinZ[item],
                    itemMaxX[item], itemMaxY[item], itemMaxZ[item],
                    bestDist,
                )
                if (d >= 0f) {
                    val id = ids[item]
                    if (bestItem < 0 || d < bestDist || (d == bestDist && id < bestId)) {
                        bestDist = d
                        bestItem = item
                        bestId = id
                    }
                }
            } else {
                val left = nodeLeft[node]
                val right = nodeRight[node]
                val tl = slabHitDistance(
                    ox, oy, oz, invDirX, invDirY, invDirZ,
                    nodeMinX[left], nodeMinY[left], nodeMinZ[left],
                    nodeMaxX[left], nodeMaxY[left], nodeMaxZ[left],
                    bestDist,
                )
                val tr = slabHitDistance(
                    ox, oy, oz, invDirX, invDirY, invDirZ,
                    nodeMinX[right], nodeMinY[right], nodeMinZ[right],
                    nodeMaxX[right], nodeMaxY[right], nodeMaxZ[right],
                    bestDist,
                )
                if (tl >= 0f && tr >= 0f) {
                    if (tl <= tr) {
                        if (stackSize < STACK_SIZE) stack[stackSize++] = right
                        if (stackSize < STACK_SIZE) stack[stackSize++] = left
                    } else {
                        if (stackSize < STACK_SIZE) stack[stackSize++] = left
                        if (stackSize < STACK_SIZE) stack[stackSize++] = right
                    }
                } else if (tl >= 0f) {
                    if (stackSize < STACK_SIZE) stack[stackSize++] = left
                } else if (tr >= 0f) {
                    if (stackSize < STACK_SIZE) stack[stackSize++] = right
                }
            }
        }

        lastVisitedNodes = visited
        return if (bestItem >= 0) packHit(bestItem, bestDist) else MISS
    }

    /** Convenience overload for an existing [Ray3D]. Allocation-free. */
    fun raycastNearest(ray: Ray3D, maxDistance: Float): Long = raycastNearest(
        ox = ray.origin.x,
        oy = ray.origin.y,
        oz = ray.origin.z,
        dx = ray.direction.x,
        dy = ray.direction.y,
        dz = ray.direction.z,
        maxDistance = maxDistance,
    )

    /**
     * Allocation-free batch raycast for dual-hand + head-gaze (typically
     * `rayCount = 3`) or large batches. [origins] and [directions] hold three
     * floats per ray; results are written to [outPacked] in the same order.
     * Returns the number of rays that hit.
     */
    fun raycastBatch(
        origins: FloatArray,
        directions: FloatArray,
        outPacked: LongArray,
        rayCount: Int = minOf(origins.size / 3, directions.size / 3, outPacked.size),
        maxDistance: Float = Float.MAX_VALUE,
    ): Int {
        require(rayCount >= 0) { "rayCount must be >= 0" }
        require(origins.size >= rayCount * 3) { "origins must hold rayCount * 3 floats" }
        require(directions.size >= rayCount * 3) { "directions must hold rayCount * 3 floats" }
        require(outPacked.size >= rayCount) { "outPacked must hold at least rayCount entries" }

        var hits = 0
        var i = 0
        while (i < rayCount) {
            val o = i * 3
            val packed = raycastNearest(
                ox = origins[o],
                oy = origins[o + 1],
                oz = origins[o + 2],
                dx = directions[o],
                dy = directions[o + 1],
                dz = directions[o + 2],
                maxDistance = maxDistance,
            )
            outPacked[i] = packed
            if (packed != MISS) hits++
            i++
        }
        return hits
    }

    /** Id of the item at leaf/input slot [itemIndex]. */
    fun idAt(itemIndex: Int): String {
        require(itemIndex in 0 until entryCount) {
            "itemIndex $itemIndex out of range 0 until $entryCount"
        }
        return ids[itemIndex]
    }

    /** Input slot of [id], or -1 when absent. */
    fun indexOfId(id: String): Int = idToIndex[id] ?: -1

    /** Id for a packed hit result, or null for [MISS]. */
    fun hitId(packed: Long): String? {
        val i = hitIndex(packed)
        return if (i in 0 until entryCount) ids[i] else null
    }

    // ── Geometry helpers ────────────────────────────────────────────────────

    /**
     * Ray-AABB slab test clipped to `0..maxDist` using pre-computed reciprocal
     * direction. A zero reciprocal means the ray is parallel to that axis and
     * is tested with an explicit origin-in-slab check. Returns the entry
     * distance >= 0 or -1 when missed.
     */
    private fun slabHitDistance(
        ox: Float, oy: Float, oz: Float,
        invDirX: Float, invDirY: Float, invDirZ: Float,
        minX: Float, minY: Float, minZ: Float,
        maxX: Float, maxY: Float, maxZ: Float,
        maxDist: Float,
    ): Float {
        var tmin = 0f
        var tmax = maxDist

        if (invDirX == 0f) {
            if (ox < minX || ox > maxX) return -1f
        } else {
            var t1 = (minX - ox) * invDirX
            var t2 = (maxX - ox) * invDirX
            if (t1 > t2) {
                val tmp = t1
                t1 = t2
                t2 = tmp
            }
            if (t1 > tmin) tmin = t1
            if (t2 < tmax) tmax = t2
            if (tmin > tmax) return -1f
        }

        if (invDirY == 0f) {
            if (oy < minY || oy > maxY) return -1f
        } else {
            var t1 = (minY - oy) * invDirY
            var t2 = (maxY - oy) * invDirY
            if (t1 > t2) {
                val tmp = t1
                t1 = t2
                t2 = tmp
            }
            if (t1 > tmin) tmin = t1
            if (t2 < tmax) tmax = t2
            if (tmin > tmax) return -1f
        }

        if (invDirZ == 0f) {
            if (oz < minZ || oz > maxZ) return -1f
        } else {
            var t1 = (minZ - oz) * invDirZ
            var t2 = (maxZ - oz) * invDirZ
            if (t1 > t2) {
                val tmp = t1
                t1 = t2
                t2 = tmp
            }
            if (t1 > tmin) tmin = t1
            if (t2 < tmax) tmax = t2
            if (tmin > tmax) return -1f
        }

        return tmin
    }

    // ── Build / refit ───────────────────────────────────────────────────────

    private fun buildNode(l: Int, r: Int, depth: Int, parent: Int): Int {
        if (depth > maxDepth) maxDepth = depth
        val node = nodeCount++
        nodeParent[node] = parent

        var mnx = Float.POSITIVE_INFINITY
        var mny = Float.POSITIVE_INFINITY
        var mnz = Float.POSITIVE_INFINITY
        var mxx = Float.NEGATIVE_INFINITY
        var mxy = Float.NEGATIVE_INFINITY
        var mxz = Float.NEGATIVE_INFINITY
        var cmnx = Float.POSITIVE_INFINITY
        var cmny = Float.POSITIVE_INFINITY
        var cmnz = Float.POSITIVE_INFINITY
        var cmxx = Float.NEGATIVE_INFINITY
        var cmxy = Float.NEGATIVE_INFINITY
        var cmxz = Float.NEGATIVE_INFINITY

        for (p in l..r) {
            val i = buildOrder[p]
            val minX = itemMinX[i]
            val minY = itemMinY[i]
            val minZ = itemMinZ[i]
            val maxX = itemMaxX[i]
            val maxY = itemMaxY[i]
            val maxZ = itemMaxZ[i]
            if (minX < mnx) mnx = minX
            if (minY < mny) mny = minY
            if (minZ < mnz) mnz = minZ
            if (maxX > mxx) mxx = maxX
            if (maxY > mxy) mxy = maxY
            if (maxZ > mxz) mxz = maxZ
            val cx = (minX + maxX) * 0.5f
            val cy = (minY + maxY) * 0.5f
            val cz = (minZ + maxZ) * 0.5f
            if (cx < cmnx) cmnx = cx
            if (cy < cmny) cmny = cy
            if (cz < cmnz) cmnz = cz
            if (cx > cmxx) cmxx = cx
            if (cy > cmxy) cmxy = cy
            if (cz > cmxz) cmxz = cz
        }

        nodeMinX[node] = mnx
        nodeMinY[node] = mny
        nodeMinZ[node] = mnz
        nodeMaxX[node] = mxx
        nodeMaxY[node] = mxy
        nodeMaxZ[node] = mxz

        if (l == r) {
            val item = buildOrder[l]
            nodeLeft[node] = -1
            nodeRight[node] = -1
            nodeItem[node] = item
            leafNodeOfItem[item] = node
            return node
        }

        val ex = cmxx - cmnx
        val ey = cmxy - cmny
        val ez = cmxz - cmnz
        val axis = when {
            ey >= ex && ey >= ez -> 1
            ex >= ez -> 0
            else -> 2
        }
        val mid = (l + r) ushr 1
        nthElement(l, r, mid, axis)
        nodeItem[node] = -1
        val left = buildNode(l, mid, depth + 1, node)
        val right = buildNode(mid + 1, r, depth + 1, node)
        nodeLeft[node] = left
        nodeRight[node] = right
        return node
    }

    private fun centerCoord(item: Int, axis: Int): Float = when (axis) {
        0 -> (itemMinX[item] + itemMaxX[item]) * 0.5f
        1 -> (itemMinY[item] + itemMaxY[item]) * 0.5f
        else -> (itemMinZ[item] + itemMaxZ[item]) * 0.5f
    }

    private fun nthElement(left: Int, right: Int, mid: Int, axis: Int) {
        var l = left
        var r = right
        while (l < r) {
            val pivot = centerCoord(buildOrder[(l + r) ushr 1], axis)
            var i = l
            var j = r
            while (i <= j) {
                while (centerCoord(buildOrder[i], axis) < pivot) i++
                while (centerCoord(buildOrder[j], axis) > pivot) j--
                if (i <= j) {
                    val tmp = buildOrder[i]
                    buildOrder[i] = buildOrder[j]
                    buildOrder[j] = tmp
                    i++
                    j--
                }
            }
            if (mid <= j) {
                r = j
            } else if (mid >= i) {
                l = i
            } else {
                return
            }
        }
    }

    companion object {
        /** Hard cap on supported spatial panels/anchors. */
        const val MAX_ENTRIES: Int = 2048

        /** Fixed reusable traversal stack depth (tree depth <= 12 at 2048). */
        const val STACK_SIZE: Int = 64

        /** Sentinel returned by raycast queries when nothing is hit. */
        const val MISS: Long = -1L

        /** Packs item slot (low 32 bits) and hit distance bits (high 32 bits). */
        fun packHit(index: Int, distance: Float): Long =
            (distance.toRawBits().toLong() shl 32) or (index.toLong() and 0xFFFFFFFFL)

        /** Decodes the item slot from a packed hit; -1 for [MISS]. */
        fun hitIndex(packed: Long): Int = packed.toInt()

        /** Decodes the hit distance from a packed hit; NaN for [MISS]. */
        fun hitDistance(packed: Long): Float = Float.fromBits((packed ushr 32).toInt())

        /** True when [packed] represents a hit. */
        fun isHit(packed: Long): Boolean = hitIndex(packed) >= 0
    }
}
