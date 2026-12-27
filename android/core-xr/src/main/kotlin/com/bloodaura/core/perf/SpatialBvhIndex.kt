package com.bloodaura.core.perf

import com.bloodaura.core.hardware.Vec3
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Axis-aligned bounding box in meters in Aura's head-relative frame (+Z forward).
 * Construction guarantees min <= max on every axis.
 */
data class Aabb3D(
    val minX: Float,
    val minY: Float,
    val minZ: Float,
    val maxX: Float,
    val maxY: Float,
    val maxZ: Float,
) {
    init {
        require(
            minX.isFinite() && minY.isFinite() && minZ.isFinite() &&
                maxX.isFinite() && maxY.isFinite() && maxZ.isFinite(),
        ) {
            "Aabb3D bounds must be finite"
        }
        require(minX <= maxX && minY <= maxY && minZ <= maxZ) {
            "Aabb3D min must be <= max on every axis"
        }
    }

    val center: Vec3
        get() = Vec3((minX + maxX) * 0.5f, (minY + maxY) * 0.5f, (minZ + maxZ) * 0.5f)

    /** Radius of the sphere enclosing this box (half diagonal). */
    val boundingRadius: Float
        get() {
            val hx = (maxX - minX) * 0.5f
            val hy = (maxY - minY) * 0.5f
            val hz = (maxZ - minZ) * 0.5f
            return sqrt(hx * hx + hy * hy + hz * hz)
        }

    companion object {
        fun fromCenterSize(center: Vec3, sizeX: Float, sizeY: Float, sizeZ: Float): Aabb3D {
            require(
                center.isFinite &&
                    sizeX.isFinite() && sizeY.isFinite() && sizeZ.isFinite() &&
                    sizeX >= 0f && sizeY >= 0f && sizeZ >= 0f,
            ) { "Aabb3D size must be finite and >= 0" }
            val hx = sizeX * 0.5f
            val hy = sizeY * 0.5f
            val hz = sizeZ * 0.5f
            return Aabb3D(
                center.x - hx,
                center.y - hy,
                center.z - hz,
                center.x + hx,
                center.y + hy,
                center.z + hz,
            )
        }

        fun fromCenterRadius(center: Vec3, radius: Float): Aabb3D {
            require(radius >= 0f && radius.isFinite()) { "radius must be finite and >= 0" }
            return Aabb3D(
                center.x - radius,
                center.y - radius,
                center.z - radius,
                center.x + radius,
                center.y + radius,
                center.z + radius,
            )
        }
    }
}

/**
 * A hit-testable spatial entity (window, widget, panel).
 *
 * [bounds] is the tight axis-aligned box; [center] + [radius] is the bounding
 * sphere used for coarse traversal and frustum-cone culling. [priority] breaks
 * ties at equal ray distance (higher wins).
 */
data class SpatialEntry(
    val id: String,
    val bounds: Aabb3D,
    val center: Vec3 = bounds.center,
    val radius: Float = bounds.boundingRadius,
    val priority: Int = 0,
) {
    init {
        require(center.isFinite) { "SpatialEntry center must be finite" }
        require(radius >= 0f && radius.isFinite()) { "SpatialEntry radius must be finite and >= 0" }
    }
}

/** Ray in Aura space. [direction] need not be unit length; traversal normalizes it. */
data class Ray3D(
    val origin: Vec3 = Vec3.ZERO,
    val direction: Vec3 = Vec3.FORWARD,
) {
    fun pointAt(distanceMeters: Float): Vec3 = origin + direction.normalized() * distanceMeters
}

/** Result of a successful raycast. [hitPoint] = origin + normalizedDirection * [distanceMeters]. */
data class RaycastHit(
    val id: String,
    val distanceMeters: Float,
    val hitPoint: Vec3,
)

/**
 * Flat primitive-array BVH for O(log N) panel/widget hit-testing at 120 Hz.
 *
 * - All tree data lives in primitive arrays; per-ray traversal reuses a
 *   preallocated `IntArray` stack and preallocated hit scratch arrays.
 * - An entry is hit when the ray intersects either its bounding sphere or its
 *   AABB (specifically, the bounding sphere expanded with the AABB). The
 *   reported distance is the nearest valid intersection >= 0 and <= maxDistance.
 * - Not thread-safe: rebuild/raycast from a single render/input thread.
 */
class SpatialBvhIndex {

    private var entryCount: Int = 0
    private var nodeCount: Int = 0
    private var maxDepth: Int = 0

    // Entries in BVH leaf order (flat primitives).
    private var ids: Array<String> = emptyArray()
    private var entryMinX = FloatArray(0)
    private var entryMinY = FloatArray(0)
    private var entryMinZ = FloatArray(0)
    private var entryMaxX = FloatArray(0)
    private var entryMaxY = FloatArray(0)
    private var entryMaxZ = FloatArray(0)
    private var entryCenterX = FloatArray(0)
    private var entryCenterY = FloatArray(0)
    private var entryCenterZ = FloatArray(0)
    private var entryRadius = FloatArray(0)
    private var entryPriority = IntArray(0)

    // BVH nodes (preorder allocation).
    private var nodeMinX = FloatArray(0)
    private var nodeMinY = FloatArray(0)
    private var nodeMinZ = FloatArray(0)
    private var nodeMaxX = FloatArray(0)
    private var nodeMaxY = FloatArray(0)
    private var nodeMaxZ = FloatArray(0)
    private var nodeLeft = IntArray(0)
    private var nodeRight = IntArray(0)
    private var nodeStart = IntArray(0)
    private var nodeLeafCount = IntArray(0)

    // Reused traversal stack (zero allocation per ray).
    private var stack = IntArray(64)

    // Reused scratch for raycastAll output ordering.
    private var scratchIndex = IntArray(0)
    private var scratchDistance = FloatArray(0)

    // Rebuild-only scratch (avoid per-node allocations during build).
    private var buildOrder = IntArray(0)
    private var buildMinX = FloatArray(0)
    private var buildMinY = FloatArray(0)
    private var buildMinZ = FloatArray(0)
    private var buildMaxX = FloatArray(0)
    private var buildMaxY = FloatArray(0)
    private var buildMaxZ = FloatArray(0)
    private var buildCenterX = FloatArray(0)
    private var buildCenterY = FloatArray(0)
    private var buildCenterZ = FloatArray(0)
    private var buildRadius = FloatArray(0)

    val size: Int get() = entryCount
    val nodeCapacity: Int get() = nodeCount
    val isEmpty: Boolean get() = entryCount == 0

    /** Rebuilds the whole BVH from [entries]. Safe to call when entries changed. */
    fun rebuild(entries: List<SpatialEntry>) {
        val n = entries.size
        entryCount = n
        nodeCount = 0
        maxDepth = 0
        if (n == 0) {
            ids = emptyArray()
            entryMinX = FloatArray(0)
            entryMinY = FloatArray(0)
            entryMinZ = FloatArray(0)
            entryMaxX = FloatArray(0)
            entryMaxY = FloatArray(0)
            entryMaxZ = FloatArray(0)
            entryCenterX = FloatArray(0)
            entryCenterY = FloatArray(0)
            entryCenterZ = FloatArray(0)
            entryRadius = FloatArray(0)
            entryPriority = IntArray(0)
            scratchIndex = IntArray(0)
            scratchDistance = FloatArray(0)
            return
        }

        buildOrder = IntArray(n) { it }
        buildMinX = FloatArray(n)
        buildMinY = FloatArray(n)
        buildMinZ = FloatArray(n)
        buildMaxX = FloatArray(n)
        buildMaxY = FloatArray(n)
        buildMaxZ = FloatArray(n)
        buildCenterX = FloatArray(n)
        buildCenterY = FloatArray(n)
        buildCenterZ = FloatArray(n)
        buildRadius = FloatArray(n)
        val buildPriority = IntArray(n)
        val buildIds = arrayOfNulls<String>(n)

        for (i in 0 until n) {
            val e = entries[i]
            buildMinX[i] = e.bounds.minX
            buildMinY[i] = e.bounds.minY
            buildMinZ[i] = e.bounds.minZ
            buildMaxX[i] = e.bounds.maxX
            buildMaxY[i] = e.bounds.maxY
            buildMaxZ[i] = e.bounds.maxZ
            buildCenterX[i] = e.center.x
            buildCenterY[i] = e.center.y
            buildCenterZ[i] = e.center.z
            buildRadius[i] = e.radius
            buildPriority[i] = e.priority
            buildIds[i] = e.id
        }

        val maxNodes = maxOf(1, 2 * n)
        nodeMinX = FloatArray(maxNodes)
        nodeMinY = FloatArray(maxNodes)
        nodeMinZ = FloatArray(maxNodes)
        nodeMaxX = FloatArray(maxNodes)
        nodeMaxY = FloatArray(maxNodes)
        nodeMaxZ = FloatArray(maxNodes)
        nodeLeft = IntArray(maxNodes)
        nodeRight = IntArray(maxNodes)
        nodeStart = IntArray(maxNodes)
        nodeLeafCount = IntArray(maxNodes)

        buildNode(0, n - 1, 0)

        // Materialize entries in leaf order using final buildOrder.
        ids = Array(n) { buildIds[buildOrder[it]] ?: "" }
        entryMinX = FloatArray(n)
        entryMinY = FloatArray(n)
        entryMinZ = FloatArray(n)
        entryMaxX = FloatArray(n)
        entryMaxY = FloatArray(n)
        entryMaxZ = FloatArray(n)
        entryCenterX = FloatArray(n)
        entryCenterY = FloatArray(n)
        entryCenterZ = FloatArray(n)
        entryRadius = FloatArray(n)
        entryPriority = IntArray(n)
        for (pos in 0 until n) {
            val src = buildOrder[pos]
            entryMinX[pos] = buildMinX[src]
            entryMinY[pos] = buildMinY[src]
            entryMinZ[pos] = buildMinZ[src]
            entryMaxX[pos] = buildMaxX[src]
            entryMaxY[pos] = buildMaxY[src]
            entryMaxZ[pos] = buildMaxZ[src]
            entryCenterX[pos] = buildCenterX[src]
            entryCenterY[pos] = buildCenterY[src]
            entryCenterZ[pos] = buildCenterZ[src]
            entryRadius[pos] = buildRadius[src]
            entryPriority[pos] = buildPriority[src]
        }

        scratchIndex = IntArray(n)
        scratchDistance = FloatArray(n)

        val requiredStack = maxOf(64, maxDepth * 2 + 8)
        if (stack.size < requiredStack) stack = IntArray(requiredStack)
    }

    /**
     * Finds the nearest entry hit by [ray] within [maxDistance] meters.
     * Equal-distance ties are resolved by higher [SpatialEntry.priority], then id.
     * Returns null when nothing is hit.
     */
    fun raycastNearest(ray: Ray3D, maxDistance: Float): RaycastHit? {
        if (entryCount == 0 || nodeCount == 0 || maxDistance < 0f) return null
        val ox = ray.origin.x
        val oy = ray.origin.y
        val oz = ray.origin.z
        val dLen = sqrt(
            ray.direction.x * ray.direction.x +
                ray.direction.y * ray.direction.y +
                ray.direction.z * ray.direction.z,
        )
        if (dLen <= 1e-9f || !dLen.isFinite()) return null
        val dx = ray.direction.x / dLen
        val dy = ray.direction.y / dLen
        val dz = ray.direction.z / dLen
        val invDx = if (dx != 0f) 1f / dx else 0f
        val invDy = if (dy != 0f) 1f / dy else 0f
        val invDz = if (dz != 0f) 1f / dz else 0f

        val rootT = rayAabb(
            ox, oy, oz, dx, dy, dz, invDx, invDy, invDz,
            nodeMinX[0], nodeMinY[0], nodeMinZ[0], nodeMaxX[0], nodeMaxY[0], nodeMaxZ[0],
            maxDistance,
        )
        if (rootT < 0f) return null

        var bestDist = maxDistance
        var bestPriority = Int.MIN_VALUE
        var bestId: String? = null
        var stackSize = 0
        stack[stackSize++] = 0

        while (stackSize > 0) {
            val node = stack[--stackSize]
            val leafCount = nodeLeafCount[node]
            if (leafCount > 0) {
                val start = nodeStart[node]
                val end = start + leafCount
                for (i in start until end) {
                    val d = entryHitDistance(
                        i, ox, oy, oz, dx, dy, dz, invDx, invDy, invDz, bestDist,
                    )
                    if (d < 0f) continue
                    val priorId = bestId
                    val better = priorId == null || d < bestDist ||
                        (d == bestDist && (entryPriority[i] > bestPriority ||
                            (entryPriority[i] == bestPriority && ids[i] < priorId)))
                    if (better) {
                        bestDist = d
                        bestPriority = entryPriority[i]
                        bestId = ids[i]
                    }
                }
            } else {
                val left = nodeLeft[node]
                val right = nodeRight[node]
                val tl = rayAabb(
                    ox, oy, oz, dx, dy, dz, invDx, invDy, invDz,
                    nodeMinX[left], nodeMinY[left], nodeMinZ[left],
                    nodeMaxX[left], nodeMaxY[left], nodeMaxZ[left],
                    bestDist,
                )
                val tr = rayAabb(
                    ox, oy, oz, dx, dy, dz, invDx, invDy, invDz,
                    nodeMinX[right], nodeMinY[right], nodeMinZ[right],
                    nodeMaxX[right], nodeMaxY[right], nodeMaxZ[right],
                    bestDist,
                )
                val hasL = tl >= 0f
                val hasR = tr >= 0f
                if (hasL && hasR) {
                    if (tl <= tr) {
                        if (hasR && stackSize < stack.size) stack[stackSize++] = right
                        if (stackSize < stack.size) stack[stackSize++] = left
                    } else {
                        if (hasL && stackSize < stack.size) stack[stackSize++] = left
                        if (stackSize < stack.size) stack[stackSize++] = right
                    }
                } else if (hasL) {
                    if (stackSize < stack.size) stack[stackSize++] = left
                } else if (hasR) {
                    if (stackSize < stack.size) stack[stackSize++] = right
                }
            }
        }

        val hitId = bestId ?: return null
        return RaycastHit(
            id = hitId,
            distanceMeters = bestDist,
            hitPoint = Vec3(ox + dx * bestDist, oy + dy * bestDist, oz + dz * bestDist),
        )
    }

    /**
     * Appends every entry hit within [maxDistance] to [outHits] in ascending
     * distance order (ties: priority descending, then id ascending).
     * [outHits] is cleared first. Returns the number of hits written.
     */
    fun raycastAll(ray: Ray3D, maxDistance: Float, outHits: MutableList<RaycastHit>): Int {
        outHits.clear()
        if (entryCount == 0 || nodeCount == 0 || maxDistance < 0f) return 0
        val ox = ray.origin.x
        val oy = ray.origin.y
        val oz = ray.origin.z
        val dLen = sqrt(
            ray.direction.x * ray.direction.x +
                ray.direction.y * ray.direction.y +
                ray.direction.z * ray.direction.z,
        )
        if (dLen <= 1e-9f || !dLen.isFinite()) return 0
        val dx = ray.direction.x / dLen
        val dy = ray.direction.y / dLen
        val dz = ray.direction.z / dLen
        val invDx = if (dx != 0f) 1f / dx else 0f
        val invDy = if (dy != 0f) 1f / dy else 0f
        val invDz = if (dz != 0f) 1f / dz else 0f

        val rootT = rayAabb(
            ox, oy, oz, dx, dy, dz, invDx, invDy, invDz,
            nodeMinX[0], nodeMinY[0], nodeMinZ[0], nodeMaxX[0], nodeMaxY[0], nodeMaxZ[0],
            maxDistance,
        )
        if (rootT < 0f) return 0

        var stackSize = 0
        stack[stackSize++] = 0
        var collected = 0

        while (stackSize > 0) {
            val node = stack[--stackSize]
            val leafCount = nodeLeafCount[node]
            if (leafCount > 0) {
                val start = nodeStart[node]
                val end = start + leafCount
                for (i in start until end) {
                    val d = entryHitDistance(
                        i, ox, oy, oz, dx, dy, dz, invDx, invDy, invDz, maxDistance,
                    )
                    if (d < 0f) continue
                    val prio = entryPriority[i]
                    val id = ids[i]
                    var pos = collected
                    while (pos > 0) {
                        val prevIdx = scratchIndex[pos - 1]
                        val prevDist = scratchDistance[pos - 1]
                        val prevPrio = entryPriority[prevIdx]
                        val prevId = ids[prevIdx]
                        val movePrev = when {
                            prevDist < d -> false
                            prevDist > d -> true
                            prevPrio < prio -> true
                            prevPrio > prio -> false
                            else -> prevId > id
                        }
                        if (!movePrev) break
                        scratchIndex[pos] = prevIdx
                        scratchDistance[pos] = prevDist
                        pos--
                    }
                    scratchIndex[pos] = i
                    scratchDistance[pos] = d
                    collected++
                }
            } else {
                val left = nodeLeft[node]
                val right = nodeRight[node]
                val tl = rayAabb(
                    ox, oy, oz, dx, dy, dz, invDx, invDy, invDz,
                    nodeMinX[left], nodeMinY[left], nodeMinZ[left],
                    nodeMaxX[left], nodeMaxY[left], nodeMaxZ[left],
                    maxDistance,
                )
                val tr = rayAabb(
                    ox, oy, oz, dx, dy, dz, invDx, invDy, invDz,
                    nodeMinX[right], nodeMinY[right], nodeMinZ[right],
                    nodeMaxX[right], nodeMaxY[right], nodeMaxZ[right],
                    maxDistance,
                )
                if (tl >= 0f && stackSize < stack.size) stack[stackSize++] = left
                if (tr >= 0f && stackSize < stack.size) stack[stackSize++] = right
            }
        }

        for (k in 0 until collected) {
            val idx = scratchIndex[k]
            val dist = scratchDistance[k]
            outHits.add(
                RaycastHit(
                    id = ids[idx],
                    distanceMeters = dist,
                    hitPoint = Vec3(ox + dx * dist, oy + dy * dist, oz + dz * dist),
                ),
            )
        }
        return collected
    }

    /**
     * FOV / frustum-cone culling: appends ids of every entry whose bounding
     * sphere intersects the cone with apex [origin], axis [forward], and
     * half-angle [halfAngleRad] (e.g. `Math.toRadians(35.0)` for Aura's 70° FOV).
     * [outIds] is cleared first. Returns the number of ids written.
     */
    fun queryFrustumCone(
        origin: Vec3,
        forward: Vec3,
        halfAngleRad: Float,
        outIds: MutableList<String>,
    ): Int {
        outIds.clear()
        if (entryCount == 0 || nodeCount == 0) return 0
        if (halfAngleRad.isNaN()) return 0
        val fl = forward.length()
        if (fl <= 1e-6f || !fl.isFinite()) return 0
        val fx = forward.x / fl
        val fy = forward.y / fl
        val fz = forward.z / fl
        val theta = halfAngleRad
        if (theta >= PI.toFloat()) {
            for (i in 0 until entryCount) outIds.add(ids[i])
            return entryCount
        }
        if (theta < 0f) return 0
        val ox = origin.x
        val oy = origin.y
        val oz = origin.z

        val rootCx = (nodeMinX[0] + nodeMaxX[0]) * 0.5f
        val rootCy = (nodeMinY[0] + nodeMaxY[0]) * 0.5f
        val rootCz = (nodeMinZ[0] + nodeMaxZ[0]) * 0.5f
        if (!coneIntersectsSphere(ox, oy, oz, fx, fy, fz, theta, rootCx, rootCy, rootCz, nodeBoundRadius(0))) {
            return 0
        }

        var stackSize = 0
        stack[stackSize++] = 0
        var count = 0
        while (stackSize > 0) {
            val node = stack[--stackSize]
            val leafCount = nodeLeafCount[node]
            if (leafCount > 0) {
                val start = nodeStart[node]
                val end = start + leafCount
                for (i in start until end) {
                    if (coneIntersectsSphere(
                            ox, oy, oz, fx, fy, fz, theta,
                            entryCenterX[i], entryCenterY[i], entryCenterZ[i], entryRadius[i],
                        )
                    ) {
                        outIds.add(ids[i])
                        count++
                    }
                }
            } else {
                val left = nodeLeft[node]
                val right = nodeRight[node]
                val lx = (nodeMinX[left] + nodeMaxX[left]) * 0.5f
                val ly = (nodeMinY[left] + nodeMaxY[left]) * 0.5f
                val lz = (nodeMinZ[left] + nodeMaxZ[left]) * 0.5f
                if (coneIntersectsSphere(ox, oy, oz, fx, fy, fz, theta, lx, ly, lz, nodeBoundRadius(left))) {
                    if (stackSize < stack.size) stack[stackSize++] = left
                }
                val rx = (nodeMinX[right] + nodeMaxX[right]) * 0.5f
                val ry = (nodeMinY[right] + nodeMaxY[right]) * 0.5f
                val rz = (nodeMinZ[right] + nodeMaxZ[right]) * 0.5f
                if (coneIntersectsSphere(ox, oy, oz, fx, fy, fz, theta, rx, ry, rz, nodeBoundRadius(right))) {
                    if (stackSize < stack.size) stack[stackSize++] = right
                }
            }
        }
        return count
    }

    // ── Geometry helpers ────────────────────────────────────────────────────

    private fun nodeBoundRadius(node: Int): Float {
        val hx = (nodeMaxX[node] - nodeMinX[node]) * 0.5f
        val hy = (nodeMaxY[node] - nodeMinY[node]) * 0.5f
        val hz = (nodeMaxZ[node] - nodeMinZ[node]) * 0.5f
        return sqrt(hx * hx + hy * hy + hz * hz)
    }

    private fun coneIntersectsSphere(
        ox: Float, oy: Float, oz: Float,
        fx: Float, fy: Float, fz: Float,
        theta: Float,
        cx: Float, cy: Float, cz: Float,
        radius: Float,
    ): Boolean {
        val vx = cx - ox
        val vy = cy - oy
        val vz = cz - oz
        val distSq = vx * vx + vy * vy + vz * vz
        val r2 = radius * radius
        if (distSq <= r2) return true
        val dist = sqrt(distSq)
        val axial = vx * fx + vy * fy + vz * fz
        val perpSq = distSq - axial * axial
        val perp = if (perpSq > 0f) sqrt(perpSq) else 0f
        val angle = atan2(perp, axial)
        val angularRadius = asin(min(1f, radius / dist))
        return angle <= theta + angularRadius
    }

    private fun entryHitDistance(
        i: Int,
        ox: Float, oy: Float, oz: Float,
        dx: Float, dy: Float, dz: Float,
        invDx: Float, invDy: Float, invDz: Float,
        maxDist: Float,
    ): Float {
        var best = rayAabb(
            ox, oy, oz, dx, dy, dz, invDx, invDy, invDz,
            entryMinX[i], entryMinY[i], entryMinZ[i],
            entryMaxX[i], entryMaxY[i], entryMaxZ[i],
            maxDist,
        )
        val cx = entryCenterX[i]
        val cy = entryCenterY[i]
        val cz = entryCenterZ[i]
        val r = entryRadius[i]
        val ocx = ox - cx
        val ocy = oy - cy
        val ocz = oz - cz
        val b = ocx * dx + ocy * dy + ocz * dz
        val c = ocx * ocx + ocy * ocy + ocz * ocz - r * r
        val disc = b * b - c
        if (disc >= 0f) {
            val s = sqrt(disc)
            var t = -b - s
            if (t < 0f) t = -b + s
            if (t >= 0f && t <= maxDist && (best < 0f || t < best)) best = t
        }
        return best
    }

    /**
     * Ray-AABB slab test clipped to [0, maxDist]. Returns entry distance >= 0
     * or -1 when missed. Zero direction components avoid 0 * Inf NaNs.
     */
    private fun rayAabb(
        ox: Float, oy: Float, oz: Float,
        dx: Float, dy: Float, dz: Float,
        invDx: Float, invDy: Float, invDz: Float,
        minX: Float, minY: Float, minZ: Float,
        maxX: Float, maxY: Float, maxZ: Float,
        maxDist: Float,
    ): Float {
        var tmin = 0f
        var tmax = maxDist
        if (dx == 0f) {
            if (ox < minX || ox > maxX) return -1f
        } else {
            var t1 = (minX - ox) * invDx
            var t2 = (maxX - ox) * invDx
            if (t1 > t2) {
                val tmp = t1
                t1 = t2
                t2 = tmp
            }
            if (t1 > tmin) tmin = t1
            if (t2 < tmax) tmax = t2
            if (tmin > tmax) return -1f
        }
        if (dy == 0f) {
            if (oy < minY || oy > maxY) return -1f
        } else {
            var t1 = (minY - oy) * invDy
            var t2 = (maxY - oy) * invDy
            if (t1 > t2) {
                val tmp = t1
                t1 = t2
                t2 = tmp
            }
            if (t1 > tmin) tmin = t1
            if (t2 < tmax) tmax = t2
            if (tmin > tmax) return -1f
        }
        if (dz == 0f) {
            if (oz < minZ || oz > maxZ) return -1f
        } else {
            var t1 = (minZ - oz) * invDz
            var t2 = (maxZ - oz) * invDz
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

    // ── Build ───────────────────────────────────────────────────────────────

    private fun buildNode(l: Int, r: Int, depth: Int): Int {
        if (depth > maxDepth) maxDepth = depth
        val node = nodeCount++
        val order = buildOrder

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
            val i = order[p]
            val rad = buildRadius[i]
            val cx = buildCenterX[i]
            val cy = buildCenterY[i]
            val cz = buildCenterZ[i]
            val minX = min(buildMinX[i], cx - rad)
            val minY = min(buildMinY[i], cy - rad)
            val minZ = min(buildMinZ[i], cz - rad)
            val maxX = maxOf(buildMaxX[i], cx + rad)
            val maxY = maxOf(buildMaxY[i], cy + rad)
            val maxZ = maxOf(buildMaxZ[i], cz + rad)
            if (minX < mnx) mnx = minX
            if (minY < mny) mny = minY
            if (minZ < mnz) mnz = minZ
            if (maxX > mxx) mxx = maxX
            if (maxY > mxy) mxy = maxY
            if (maxZ > mxz) mxz = maxZ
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
            nodeLeft[node] = -1
            nodeRight[node] = -1
            nodeStart[node] = l
            nodeLeafCount[node] = 1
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
        nthElement(order, l, r, mid, axis)
        nodeStart[node] = -1
        nodeLeafCount[node] = 0
        val left = buildNode(l, mid, depth + 1)
        val right = buildNode(mid + 1, r, depth + 1)
        nodeLeft[node] = left
        nodeRight[node] = right
        return node
    }

    private fun nthElement(order: IntArray, left: Int, right: Int, mid: Int, axis: Int) {
        val cx = buildCenterX
        val cy = buildCenterY
        val cz = buildCenterZ
        fun coord(i: Int): Float = when (axis) {
            0 -> cx[i]
            1 -> cy[i]
            else -> cz[i]
        }
        var l = left
        var r = right
        while (l < r) {
            val pivot = coord(order[(l + r) ushr 1])
            var i = l
            var j = r
            while (i <= j) {
                while (coord(order[i]) < pivot) i++
                while (coord(order[j]) > pivot) j--
                if (i <= j) {
                    val tmp = order[i]
                    order[i] = order[j]
                    order[j] = tmp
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
}
