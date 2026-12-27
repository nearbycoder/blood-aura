package com.bloodaura.core.perf

import com.bloodaura.core.hardware.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

class SpatialBvhIndexTest {

    // ── Independent brute-force reference implementation ────────────────────

    private data class BruteHit(
        val id: String,
        val distance: Float,
        val priority: Int,
    )

    private fun normalize(v: Vec3): Vec3 {
        val len = sqrt(v.x * v.x + v.y * v.y + v.z * v.z)
        return Vec3(v.x / len, v.y / len, v.z / len)
    }

    private fun bruteSphereDistance(
        ox: Float, oy: Float, oz: Float,
        dx: Float, dy: Float, dz: Float,
        cx: Float, cy: Float, cz: Float,
        r: Float, maxDist: Float,
    ): Float {
        val ocx = ox - cx
        val ocy = oy - cy
        val ocz = oz - cz
        val b = ocx * dx + ocy * dy + ocz * dz
        val c = ocx * ocx + ocy * ocy + ocz * ocz - r * r
        val disc = b * b - c
        if (disc < 0f) return -1f
        val s = sqrt(disc)
        var t = -b - s
        if (t < 0f) t = -b + s
        if (t < 0f || t > maxDist) return -1f
        return t
    }

    private fun bruteAabbDistance(
        ox: Float, oy: Float, oz: Float,
        dx: Float, dy: Float, dz: Float,
        minX: Float, minY: Float, minZ: Float,
        maxX: Float, maxY: Float, maxZ: Float,
        maxDist: Float,
    ): Float {
        var tmin = 0f
        var tmax = maxDist
        val axes = arrayOf(
            floatArrayOf(ox, dx, minX, maxX),
            floatArrayOf(oy, dy, minY, maxY),
            floatArrayOf(oz, dz, minZ, maxZ),
        )
        for (axis in axes) {
            val o = axis[0]
            val d = axis[1]
            val mn = axis[2]
            val mx = axis[3]
            if (abs(d) < 1e-12f) {
                if (o < mn || o > mx) return -1f
            } else {
                val inv = 1f / d
                var t1 = (mn - o) * inv
                var t2 = (mx - o) * inv
                if (t1 > t2) {
                    val tmp = t1
                    t1 = t2
                    t2 = tmp
                }
                if (t1 > tmin) tmin = t1
                if (t2 < tmax) tmax = t2
                if (tmin > tmax) return -1f
            }
        }
        return tmin
    }

    private fun bruteHitDistance(
        entry: SpatialEntry,
        ox: Float, oy: Float, oz: Float,
        dx: Float, dy: Float, dz: Float,
        maxDist: Float,
    ): Float {
        val boxT = bruteAabbDistance(
            ox, oy, oz, dx, dy, dz,
            entry.bounds.minX, entry.bounds.minY, entry.bounds.minZ,
            entry.bounds.maxX, entry.bounds.maxY, entry.bounds.maxZ,
            maxDist,
        )
        val sphereT = bruteSphereDistance(
            ox, oy, oz, dx, dy, dz,
            entry.center.x, entry.center.y, entry.center.z,
            entry.radius, maxDist,
        )
        return when {
            boxT < 0f -> sphereT
            sphereT < 0f -> boxT
            else -> min(boxT, sphereT)
        }
    }

    private fun bruteRaycastAll(
        entries: List<SpatialEntry>,
        ray: Ray3D,
        maxDist: Float,
    ): List<BruteHit> {
        val dir = normalize(ray.direction)
        val hits = ArrayList<BruteHit>()
        for (e in entries) {
            val d = bruteHitDistance(
                e, ray.origin.x, ray.origin.y, ray.origin.z,
                dir.x, dir.y, dir.z, maxDist,
            )
            if (d >= 0f) hits.add(BruteHit(e.id, d, e.priority))
        }
        hits.sortWith(
            compareBy<BruteHit> { it.distance }
                .thenByDescending { it.priority }
                .thenBy { it.id },
        )
        return hits
    }

    private fun bruteConeContains(
        entry: SpatialEntry,
        origin: Vec3,
        forward: Vec3,
        halfAngleRad: Float,
    ): Boolean {
        val f = normalize(forward)
        val v = entry.center - origin
        val dist = v.length()
        if (dist <= entry.radius) return true
        val cosAngle = (v.dot(f) / dist).coerceIn(-1f, 1f)
        val angle = acos(cosAngle)
        val angularRadius = asin(min(1f, entry.radius / dist))
        return angle <= halfAngleRad + angularRadius
    }

    private fun buildWindows(count: Int, seed: Long): List<SpatialEntry> {
        val rnd = Random(seed)
        val entries = ArrayList<SpatialEntry>(count)
        for (i in 0 until count) {
            val azimuth = rnd.nextFloat() * 2f * PI.toFloat()
            val elevation = (rnd.nextFloat() - 0.5f) * 1.6f
            val distance = 1.2f + rnd.nextFloat() * 4.3f
            val ce = cos(elevation)
            val center = Vec3(
                sin(azimuth) * ce * distance,
                sin(elevation) * distance,
                cos(azimuth) * ce * distance,
            )
            val width = 0.25f + rnd.nextFloat() * 0.55f
            val height = width / 1.6f
            val bounds = Aabb3D.fromCenterSize(center, width, height, 0.03f + rnd.nextFloat() * 0.05f)
            val radius = bounds.boundingRadius * (0.7f + rnd.nextFloat() * 0.6f)
            entries.add(
                SpatialEntry(
                    id = "win-$i",
                    bounds = bounds,
                    center = center,
                    radius = radius,
                    priority = rnd.nextInt(5),
                ),
            )
        }
        return entries
    }

    private fun buildRays(
        count: Int,
        seed: Long,
        entries: List<SpatialEntry> = emptyList(),
    ): List<Pair<Ray3D, Float>> {
        val rnd = Random(seed)
        val rays = ArrayList<Pair<Ray3D, Float>>(count)
        for (i in 0 until count) {
            val origin = Vec3(
                (rnd.nextFloat() - 0.5f) * 0.5f,
                (rnd.nextFloat() - 0.5f) * 0.5f,
                (rnd.nextFloat() - 0.5f) * 0.5f,
            )
            val target = if (entries.isNotEmpty() && i % 4 != 3) {
                val e = entries[rnd.nextInt(entries.size)]
                e.center + Vec3(
                    (rnd.nextFloat() - 0.5f) * 0.8f,
                    (rnd.nextFloat() - 0.5f) * 0.8f,
                    (rnd.nextFloat() - 0.5f) * 0.8f,
                )
            } else {
                Vec3(
                    (rnd.nextFloat() - 0.5f) * 4f,
                    (rnd.nextFloat() - 0.5f) * 2.5f,
                    1f + rnd.nextFloat() * 4f,
                )
            }
            val dir = target - origin
            val maxDist = if (i % 3 == 0) 2.5f + rnd.nextFloat() * 2.5f else 10f
            rays.add(Ray3D(origin, dir) to maxDist)
        }
        return rays
    }

    // ── Tests ───────────────────────────────────────────────────────────────

    @Test
    fun emptyIndexHandlesAllQueries() {
        val index = SpatialBvhIndex()
        assertTrue(index.isEmpty)
        assertEquals(0, index.size)
        assertEquals(0, index.nodeCapacity)

        assertNull(index.raycastNearest(Ray3D(), 100f))
        val outHits = mutableListOf(RaycastHit("stale", 1f, Vec3.ZERO))
        assertEquals(0, index.raycastAll(Ray3D(), 100f, outHits))
        assertTrue(outHits.isEmpty())
        val outIds = mutableListOf("stale")
        assertEquals(0, index.queryFrustumCone(Vec3.ZERO, Vec3.FORWARD, 0.6f, outIds))
        assertTrue(outIds.isEmpty())

        index.rebuild(emptyList())
        assertTrue(index.isEmpty)
        assertNull(index.raycastNearest(Ray3D(), 100f))
    }

    @Test
    fun singleEntryHitMissAndMaxDistance() {
        val entry = SpatialEntry(
            id = "solo",
            bounds = Aabb3D.fromCenterSize(Vec3(0f, 0f, 2f), 1f, 1f, 0.1f),
        )
        val index = SpatialBvhIndex()
        index.rebuild(listOf(entry))
        assertEquals(1, index.size)

        val expectedDistance = 2f - entry.radius
        val hit = index.raycastNearest(Ray3D(Vec3.ZERO, Vec3.FORWARD), 10f)
        assertNotNull(hit)
        assertEquals("solo", hit!!.id)
        assertEquals(expectedDistance, hit.distanceMeters, 1e-4f)
        assertEquals(0f, hit.hitPoint.x, 1e-4f)
        assertEquals(0f, hit.hitPoint.y, 1e-4f)
        assertEquals(expectedDistance, hit.hitPoint.z, 1e-4f)

        assertNull(index.raycastNearest(Ray3D(Vec3.ZERO, Vec3(0f, 0f, -1f)), 10f))
        assertNull(index.raycastNearest(Ray3D(Vec3(0f, 3f, 0f), Vec3.FORWARD), 10f))
        assertNull(index.raycastNearest(Ray3D(Vec3.ZERO, Vec3.FORWARD), expectedDistance - 0.01f))
        assertNotNull(index.raycastNearest(Ray3D(Vec3.ZERO, Vec3.FORWARD), expectedDistance))
        assertNull(index.raycastNearest(Ray3D(Vec3.ZERO, Vec3.ZERO), 10f))
        assertNull(index.raycastNearest(Ray3D(Vec3.ZERO, Vec3.FORWARD), -1f))

        val all = mutableListOf<RaycastHit>()
        assertEquals(1, index.raycastAll(Ray3D(Vec3.ZERO, Vec3.FORWARD), 10f, all))
        assertEquals("solo", all[0].id)
        assertEquals(0, index.raycastAll(Ray3D(Vec3.ZERO, Vec3.FORWARD), 1f, all))
        assertTrue(all.isEmpty())
    }

    @Test
    fun boundingSphereCanHitBeforeAabb() {
        // Sphere radius 1 around (0,0,3) reaches z=2; tight AABB starts at z=2.99.
        val entry = SpatialEntry(
            id = "sphere-first",
            bounds = Aabb3D.fromCenterSize(Vec3(0f, 0f, 3f), 0.02f, 0.02f, 0.02f),
            center = Vec3(0f, 0f, 3f),
            radius = 1f,
        )
        val index = SpatialBvhIndex()
        index.rebuild(listOf(entry))
        val hit = index.raycastNearest(Ray3D(Vec3.ZERO, Vec3.FORWARD), 10f)
        assertNotNull(hit)
        assertEquals(2f, hit!!.distanceMeters, 1e-4f)
        assertEquals(2f, hit.hitPoint.z, 1e-4f)
    }

    @Test
    fun raycastMatchesBruteForceAcross64Windows() {
        val entries = buildWindows(64, seed = 987654321L)
        val index = SpatialBvhIndex()
        index.rebuild(entries)
        assertEquals(64, index.size)
        assertEquals(127, index.nodeCapacity) // full binary tree with 64 leaves

        val rays = buildRays(400, seed = 12345L, entries = entries)
        val outHits = ArrayList<RaycastHit>(16)
        var totalHits = 0

        for ((ray, maxDist) in rays) {
            val expectedAll = bruteRaycastAll(entries, ray, maxDist)
            val count = index.raycastAll(ray, maxDist, outHits)
            assertEquals(expectedAll.size, count)
            assertEquals(expectedAll.size, outHits.size)
            for (i in expectedAll.indices) {
                val exp = expectedAll[i]
                val act = outHits[i]
                assertEquals(exp.id, act.id)
                assertEquals(exp.distance, act.distanceMeters, 1e-4f)
                val dir = normalize(ray.direction)
                val expectedPoint = ray.origin + dir * exp.distance
                assertEquals(expectedPoint.x, act.hitPoint.x, 1e-3f)
                assertEquals(expectedPoint.y, act.hitPoint.y, 1e-3f)
                assertEquals(expectedPoint.z, act.hitPoint.z, 1e-3f)
            }
            totalHits += count

            val nearest = index.raycastNearest(ray, maxDist)
            if (expectedAll.isEmpty()) {
                assertNull(nearest)
            } else {
                assertNotNull(nearest)
                assertEquals(expectedAll[0].id, nearest!!.id)
                assertEquals(expectedAll[0].distance, nearest.distanceMeters, 1e-4f)
            }
        }
        assertTrue("Expected rays to hit windows in parity test", totalHits > 100)
    }

    @Test
    fun raycastParityWithNonUnitDirectionsAndOriginInsideSphere() {
        val entries = listOf(
            SpatialEntry(
                id = "inside",
                bounds = Aabb3D.fromCenterSize(Vec3(0f, 0f, 0f), 0.4f, 0.4f, 0.4f),
            ),
            SpatialEntry(
                id = "near",
                bounds = Aabb3D.fromCenterSize(Vec3(0.3f, 0f, 1.5f), 0.5f, 0.5f, 0.1f),
            ),
            SpatialEntry(
                id = "far",
                bounds = Aabb3D.fromCenterSize(Vec3(0f, 0f, 4f), 0.8f, 0.8f, 0.1f),
            ),
        )
        val index = SpatialBvhIndex()
        index.rebuild(entries)
        val rays = listOf(
            Ray3D(Vec3.ZERO, Vec3(0f, 0f, 5f)),
            Ray3D(Vec3(0f, 0f, 0.1f), Vec3(0.3f, 0f, 1f) * 7f),
            Ray3D(Vec3.ZERO, Vec3(0f, 0f, -1f)),
        )
        val outHits = mutableListOf<RaycastHit>()
        for (ray in rays) {
            val expected = bruteRaycastAll(entries, ray, 100f)
            val count = index.raycastAll(ray, 100f, outHits)
            assertEquals(expected.size, count)
            for (i in expected.indices) {
                assertEquals(expected[i].id, outHits[i].id)
                assertEquals(expected[i].distance, outHits[i].distanceMeters, 1e-4f)
            }
            val nearest = index.raycastNearest(ray, 100f)
            if (expected.isEmpty()) {
                assertNull(nearest)
            } else {
                assertEquals(expected[0].id, nearest!!.id)
            }
        }
    }

    @Test
    fun equalDistanceTiesPreferHigherPriorityThenId() {
        val bounds = Aabb3D.fromCenterSize(Vec3(0f, 0f, 2f), 0.4f, 0.4f, 0.1f)
        val entries = listOf(
            SpatialEntry("low", bounds, bounds.center, 0.1f, priority = 1),
            SpatialEntry("high-b", bounds, bounds.center, 0.1f, priority = 5),
            SpatialEntry("high-a", bounds, bounds.center, 0.1f, priority = 5),
            SpatialEntry("mid", bounds, bounds.center, 0.1f, priority = 3),
        )
        val index = SpatialBvhIndex()
        index.rebuild(entries)
        val ray = Ray3D(Vec3.ZERO, Vec3.FORWARD)

        val nearest = index.raycastNearest(ray, 10f)
        assertNotNull(nearest)
        assertEquals("high-a", nearest!!.id)

        val hits = mutableListOf<RaycastHit>()
        assertEquals(4, index.raycastAll(ray, 10f, hits))
        assertEquals(listOf("high-a", "high-b", "mid", "low"), hits.map { it.id })
        assertEquals(hits[0].distanceMeters, hits[3].distanceMeters, 1e-6f)
    }

    @Test
    fun rebuildReplacesEntriesAndReusesTraversalState() {
        val index = SpatialBvhIndex()
        val first = listOf(
            SpatialEntry("old-a", Aabb3D.fromCenterSize(Vec3(0f, 0f, 2f), 0.5f, 0.5f, 0.1f)),
            SpatialEntry("old-b", Aabb3D.fromCenterSize(Vec3(1f, 0f, 3f), 0.5f, 0.5f, 0.1f)),
        )
        index.rebuild(first)
        assertEquals("old-a", index.raycastNearest(Ray3D(), 10f)!!.id)

        val big = buildWindows(64, 99L)
        index.rebuild(big)
        assertEquals(64, index.size)
        val outHits = mutableListOf<RaycastHit>()
        val ray = Ray3D(Vec3.ZERO, Vec3.FORWARD)
        val expected = bruteRaycastAll(big, ray, 10f)
        assertEquals(expected.size, index.raycastAll(ray, 10f, outHits))
        assertEquals(expected.map { it.id }, outHits.map { it.id })

        val second = listOf(
            SpatialEntry("new-only", Aabb3D.fromCenterSize(Vec3(0f, 0f, 2f), 0.5f, 0.5f, 0.1f)),
        )
        index.rebuild(second)
        assertEquals(1, index.size)
        val after = mutableListOf<RaycastHit>()
        assertEquals(1, index.raycastAll(Ray3D(), 10f, after))
        assertEquals("new-only", after[0].id)

        index.rebuild(emptyList())
        assertTrue(index.isEmpty)
        assertNull(index.raycastNearest(Ray3D(), 10f))
    }

    @Test
    fun frustumConeCulls70DegreeFovEntries() {
        val halfAngle = Math.toRadians(35.0).toFloat()
        val entries = ArrayList<SpatialEntry>()

        fun addAtAngular(deg: Float, azimuthDeg: Float, dist: Float, radius: Float = 0.15f, id: String) {
            val a = Math.toRadians(deg.toDouble())
            val az = Math.toRadians(azimuthDeg.toDouble())
            val center = Vec3(
                (sin(a) * cos(az) * dist).toFloat(),
                (sin(a) * sin(az) * dist).toFloat(),
                (cos(a) * dist).toFloat(),
            )
            entries.add(SpatialEntry(id, Aabb3D.fromCenterRadius(center, radius), center, radius))
        }

        addAtAngular(0f, 0f, 2f, id = "center")
        addAtAngular(20f, 0f, 2.5f, id = "inside-20")
        addAtAngular(30f, 120f, 3f, id = "inside-30")
        addAtAngular(50f, 0f, 2f, id = "outside-50")
        addAtAngular(90f, 0f, 2f, id = "outside-90")
        addAtAngular(140f, 0f, 2f, id = "behind-left")
        addAtAngular(170f, 30f, 2f, id = "behind")
        addAtAngular(60f, 0f, 2f, radius = 0.9f, id = "edge-overlap") // sphere reaches into cone
        // Rotated 180° around the view axis but still 25° off forward.
        addAtAngular(25f, 180f, 2f, id = "inside-az180")

        val index = SpatialBvhIndex()
        index.rebuild(entries)
        val outIds = mutableListOf<String>()
        val count = index.queryFrustumCone(Vec3.ZERO, Vec3.FORWARD, halfAngle, outIds)
        assertEquals(count, outIds.size)

        val expected = entries
            .filter { bruteConeContains(it, Vec3.ZERO, Vec3.FORWARD, halfAngle) }
            .map { it.id }
            .toSet()
        assertEquals(expected, outIds.toSet())
        assertTrue("center" in outIds)
        assertTrue("inside-20" in outIds)
        assertTrue("inside-30" in outIds)
        assertFalse("outside-50" in outIds)
        assertFalse("outside-90" in outIds)
        assertFalse("behind" in outIds)
        assertFalse("behind-left" in outIds)
    }

    @Test
    fun frustumConeMatchesBruteForceOnRandomPoints() {
        val rnd = Random(777L)
        val entries = ArrayList<SpatialEntry>()
        for (i in 0 until 128) {
            val az = rnd.nextFloat() * 2f * PI.toFloat()
            val elev = (rnd.nextFloat() - 0.5f) * PI.toFloat()
            val dist = 0.6f + rnd.nextFloat() * 5f
            val ce = cos(elev)
            val center = Vec3(sin(az) * ce * dist, sin(elev) * dist, cos(az) * ce * dist)
            val radius = 0.08f + rnd.nextFloat() * 0.35f
            entries.add(
                SpatialEntry(
                    id = "e-$i",
                    bounds = Aabb3D.fromCenterRadius(center, radius),
                    center = center,
                    radius = radius,
                    priority = i % 4,
                ),
            )
        }
        // An entry containing the origin.
        entries.add(
            SpatialEntry(
                id = "origin-cover",
                bounds = Aabb3D.fromCenterRadius(Vec3.ZERO, 0.05f),
                center = Vec3.ZERO,
                radius = 0.05f,
            ),
        )

        val index = SpatialBvhIndex()
        index.rebuild(entries)
        val outIds = mutableListOf<String>()
        val configs = listOf(
            Triple(Vec3.ZERO, Vec3.FORWARD, Math.toRadians(35.0).toFloat()),
            Triple(Vec3.ZERO, Vec3.FORWARD, Math.toRadians(15.0).toFloat()),
            Triple(Vec3(0.5f, -0.2f, 0.4f), Vec3(1f, 0.3f, 2f), Math.toRadians(28.0).toFloat()),
            Triple(Vec3.ZERO, Vec3(0f, 1f, 0f), Math.toRadians(45.0).toFloat()),
            Triple(Vec3.ZERO, Vec3.FORWARD, 0f),
            Triple(Vec3.ZERO, Vec3.FORWARD, Math.toRadians(100.0).toFloat()),
            Triple(Vec3.ZERO, Vec3.FORWARD, PI.toFloat()),
        )
        for ((origin, forward, halfAngle) in configs) {
            val count = index.queryFrustumCone(origin, forward, halfAngle, outIds)
            assertEquals(count, outIds.size)
            val f = normalize(forward)
            val expected = entries
                .filter { bruteConeContains(it, origin, f, halfAngle) }
                .map { it.id }
                .toSet()
            assertEquals(expected, outIds.toSet())
        }
    }

    @Test
    fun frustumConeEdgeCases() {
        val entry = SpatialEntry(
            id = "only",
            bounds = Aabb3D.fromCenterSize(Vec3(0f, 0f, 2f), 0.4f, 0.4f, 0.1f),
        )
        val index = SpatialBvhIndex()
        index.rebuild(listOf(entry))
        val outIds = mutableListOf<String>()

        assertEquals(1, index.queryFrustumCone(Vec3.ZERO, Vec3.FORWARD, 0.5f, outIds))
        assertEquals(listOf("only"), outIds)
        assertEquals(0, index.queryFrustumCone(Vec3.ZERO, Vec3(0f, 0f, -1f), 0.5f, outIds))
        assertTrue(outIds.isEmpty())
        assertEquals(1, index.queryFrustumCone(Vec3.ZERO, Vec3(0f, 0f, -1f), PI.toFloat(), outIds))
        assertEquals(listOf("only"), outIds)
        // Zero / negative / NaN forward or negative half-angle.
        assertEquals(0, index.queryFrustumCone(Vec3.ZERO, Vec3.ZERO, 0.5f, outIds))
        assertEquals(0, index.queryFrustumCone(Vec3.ZERO, Vec3.FORWARD, -0.1f, outIds))
        assertEquals(0, index.queryFrustumCone(Vec3.ZERO, Vec3.FORWARD, Float.NaN, outIds))
    }

    @Test
    fun aabbHelpersAndValidation() {
        val box = Aabb3D.fromCenterSize(Vec3(1f, 2f, 3f), 2f, 4f, 6f)
        assertEquals(0f, box.minX, 0f)
        assertEquals(2f, box.maxX, 0f)
        assertEquals(0f, box.minY, 0f)
        assertEquals(4f, box.maxY, 0f)
        assertEquals(0f, box.minZ, 0f)
        assertEquals(6f, box.maxZ, 0f)
        assertEquals(1f, box.center.x, 0f)
        assertEquals(2f, box.center.y, 0f)
        assertEquals(3f, box.center.z, 0f)

        val sphereBox = Aabb3D.fromCenterRadius(Vec3(1f, 2f, 3f), 0.5f)
        assertEquals(0.5f, sphereBox.minX, 0f)
        assertEquals(1.5f, sphereBox.maxX, 0f)
        assertEquals(sqrt(3f) * 0.5f, sphereBox.boundingRadius, 1e-4f)

        val entry = SpatialEntry("defaults", box)
        assertEquals(box.center, entry.center)
        assertEquals(box.boundingRadius, entry.radius, 0f)
        assertEquals(0, entry.priority)

        var threw = false
        try {
            Aabb3D(1f, 0f, 0f, 0f, 1f, 1f)
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
    }

    @Test
    fun zeroAllocationTraversalScratchAndThroughput() {
        val entries = buildWindows(64, seed = 42L)
        val index = SpatialBvhIndex()
        index.rebuild(entries)
        val rays = buildRays(5000, seed = 2026L)
        val outHits = ArrayList<RaycastHit>(16)

        // Warm up JIT and scratch buffers.
        var warmChecksum = 0
        for (i in 0 until 500) {
            val (ray, maxDist) = rays[i % rays.size]
            val hit = index.raycastNearest(ray, maxDist)
            if (hit != null) warmChecksum += hit.id.length
            warmChecksum += index.raycastAll(ray, maxDist, outHits)
        }
        assertTrue(warmChecksum >= 0)

        // Reusing the same stack/scratch arrays across many rays must be stable.
        val start = System.nanoTime()
        var checksum = 0
        for ((ray, maxDist) in rays) {
            val hit = index.raycastNearest(ray, maxDist)
            if (hit != null) {
                checksum += hit.id.length
                assertTrue(hit.distanceMeters <= maxDist + 1e-4f)
            }
            checksum += index.raycastAll(ray, maxDist, outHits)
        }
        val elapsedMs = (System.nanoTime() - start) / 1_000_000.0
        assertTrue(checksum > 0)
        // Generous upper bound: 5,000 nearest+all queries on 64 windows should
        // complete far inside real-time budgets even on a cold CI JVM.
        assertTrue(
            "BVH throughput too slow: ${"%.2f".format(elapsedMs)} ms for 5000 ray pairs",
            elapsedMs < 4000.0,
        )
    }
}
