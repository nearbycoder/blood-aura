package com.bloodaura.core.anchors

import com.bloodaura.core.perf.Aabb3D
import com.bloodaura.core.perf.Ray3D
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

class SpatialBvhFastPathTest {

    // ── Independent brute-force reference implementation ────────────────────

    private data class BruteHit(val id: String, val distance: Float)

    private fun normalize(dx: Float, dy: Float, dz: Float): FloatArray? {
        if (!dx.isFinite() || !dy.isFinite() || !dz.isFinite()) return null
        val maxAbs = max(abs(dx), max(abs(dy), abs(dz)))
        if (!maxAbs.isFinite() || maxAbs <= 0f) return null
        val sx = dx / maxAbs
        val sy = dy / maxAbs
        val sz = dz / maxAbs
        val len = sqrt(sx * sx + sy * sy + sz * sz)
        if (!len.isFinite() || len <= 1e-6f) return null
        return floatArrayOf(sx / len, sy / len, sz / len)
    }

    private fun bruteSlab(
        ox: Float, oy: Float, oz: Float,
        nx: Float, ny: Float, nz: Float,
        e: BvhFastPathEntry,
        maxDist: Float,
    ): Float {
        var tmin = 0f
        var tmax = maxDist
        if (nx == 0f) {
            if (ox < e.minX || ox > e.maxX) return -1f
        } else {
            var t1 = (e.minX - ox) / nx
            var t2 = (e.maxX - ox) / nx
            if (t1 > t2) {
                val tmp = t1
                t1 = t2
                t2 = tmp
            }
            if (t1 > tmin) tmin = t1
            if (t2 < tmax) tmax = t2
            if (tmin > tmax) return -1f
        }
        if (ny == 0f) {
            if (oy < e.minY || oy > e.maxY) return -1f
        } else {
            var t1 = (e.minY - oy) / ny
            var t2 = (e.maxY - oy) / ny
            if (t1 > t2) {
                val tmp = t1
                t1 = t2
                t2 = tmp
            }
            if (t1 > tmin) tmin = t1
            if (t2 < tmax) tmax = t2
            if (tmin > tmax) return -1f
        }
        if (nz == 0f) {
            if (oz < e.minZ || oz > e.maxZ) return -1f
        } else {
            var t1 = (e.minZ - oz) / nz
            var t2 = (e.maxZ - oz) / nz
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

    private fun bruteNearest(
        entries: List<BvhFastPathEntry>,
        ox: Float, oy: Float, oz: Float,
        dx: Float, dy: Float, dz: Float,
        maxDist: Float,
    ): BruteHit? {
        if (entries.isEmpty()) return null
        if (!maxDist.isFinite() || maxDist < 0f) return null
        if (!ox.isFinite() || !oy.isFinite() || !oz.isFinite()) return null
        val n = normalize(dx, dy, dz) ?: return null
        var best: BruteHit? = null
        for (e in entries) {
            val t = bruteSlab(ox, oy, oz, n[0], n[1], n[2], e, maxDist)
            if (t < 0f) continue
            val cur = best
            if (cur == null || t < cur.distance || (t == cur.distance && e.id < cur.id)) {
                best = BruteHit(e.id, t)
            }
        }
        return best
    }

    // ── Fixture builders ───────────────────────────────────────────────────

    private fun randomBoxes(count: Int, seed: Long): List<BvhFastPathEntry> {
        val rnd = Random(seed)
        val list = ArrayList<BvhFastPathEntry>(count)
        for (i in 0 until count) {
            val cx = (rnd.nextFloat() - 0.5f) * 10f
            val cy = (rnd.nextFloat() - 0.5f) * 6f
            val cz = (rnd.nextFloat() - 0.5f) * 12f
            val sx = 0.1f + rnd.nextFloat() * 1.2f
            val sy = 0.1f + rnd.nextFloat() * 1.2f
            val sz = 0.05f + rnd.nextFloat() * 0.6f
            list.add(
                BvhFastPathEntry(
                    id = "panel-%04d".format(i),
                    minX = cx - sx * 0.5f,
                    minY = cy - sy * 0.5f,
                    minZ = cz - sz * 0.5f,
                    maxX = cx + sx * 0.5f,
                    maxY = cy + sy * 0.5f,
                    maxZ = cz + sz * 0.5f,
                ),
            )
        }
        return list
    }

    private data class RaySpec(
        val ox: Float, val oy: Float, val oz: Float,
        val dx: Float, val dy: Float, val dz: Float,
        val maxDist: Float,
    )

    private fun randomRays(
        count: Int,
        seed: Long,
        entries: List<BvhFastPathEntry>,
    ): List<RaySpec> {
        val rnd = Random(seed)
        val rays = ArrayList<RaySpec>(count)
        for (i in 0 until count) {
            val ox = (rnd.nextFloat() - 0.5f) * 1.2f
            val oy = (rnd.nextFloat() - 0.5f) * 1.2f
            val oz = (rnd.nextFloat() - 0.5f) * 1.2f
            val dx: Float
            val dy: Float
            val dz: Float
            if (entries.isNotEmpty() && i % 5 != 4) {
                val e = entries[rnd.nextInt(entries.size)]
                val tx = (e.minX + e.maxX) * 0.5f + (rnd.nextFloat() - 0.5f) * 0.6f
                val ty = (e.minY + e.maxY) * 0.5f + (rnd.nextFloat() - 0.5f) * 0.6f
                val tz = (e.minZ + e.maxZ) * 0.5f + (rnd.nextFloat() - 0.5f) * 0.6f
                dx = tx - ox
                dy = ty - oy
                dz = tz - oz
            } else {
                dx = (rnd.nextFloat() - 0.5f) * 4f
                dy = (rnd.nextFloat() - 0.5f) * 4f
                dz = (rnd.nextFloat() - 0.5f) * 4f
            }
            val maxDist = when (i % 4) {
                0 -> 2f + rnd.nextFloat() * 3f
                1 -> 100f
                2 -> Float.MAX_VALUE
                else -> 5f + rnd.nextFloat() * 10f
            }
            rays.add(RaySpec(ox, oy, oz, dx, dy, dz, maxDist))
        }
        return rays
    }

    private fun assertParity(
        index: SpatialBvhFastPath,
        entries: List<BvhFastPathEntry>,
        rays: List<RaySpec>,
        label: String = "",
    ) {
        for ((i, ray) in rays.withIndex()) {
            val expected = bruteNearest(
                entries, ray.ox, ray.oy, ray.oz, ray.dx, ray.dy, ray.dz, ray.maxDist,
            )
            val packed = index.raycastNearest(
                ray.ox, ray.oy, ray.oz, ray.dx, ray.dy, ray.dz, ray.maxDist,
            )
            if (expected == null) {
                assertEquals("$label ray#$i expected miss", SpatialBvhFastPath.MISS, packed)
                assertFalse(SpatialBvhFastPath.isHit(packed))
            } else {
                assertTrue("$label ray#$i expected hit ${expected.id}", SpatialBvhFastPath.isHit(packed))
                val item = SpatialBvhFastPath.hitIndex(packed)
                assertEquals("$label ray#$i id", expected.id, index.idAt(item))
                assertEquals(
                    "$label ray#$i distance",
                    expected.distance,
                    SpatialBvhFastPath.hitDistance(packed),
                    1e-4f,
                )
                assertTrue(SpatialBvhFastPath.hitDistance(packed) <= ray.maxDist + 1e-4f)
                assertTrue(SpatialBvhFastPath.hitDistance(packed) >= 0f)
            }
        }
    }

    // ── Tests ───────────────────────────────────────────────────────────────

    @Test
    fun emptyIndexReturnsMissForAllQueries() {
        val index = SpatialBvhFastPath()
        assertTrue(index.isEmpty)
        assertEquals(0, index.size)
        assertEquals(2048, index.capacity)

        assertEquals(
            SpatialBvhFastPath.MISS,
            index.raycastNearest(0f, 0f, 0f, 0f, 0f, 1f, 10f),
        )
        assertEquals(
            SpatialBvhFastPath.MISS,
            index.raycastNearest(Ray3D(), 10f),
        )
        assertFalse(SpatialBvhFastPath.isHit(SpatialBvhFastPath.MISS))
        assertEquals(-1, SpatialBvhFastPath.hitIndex(SpatialBvhFastPath.MISS))
        assertTrue(SpatialBvhFastPath.hitDistance(SpatialBvhFastPath.MISS).isNaN())
        assertNull(index.hitId(SpatialBvhFastPath.MISS))

        val out = LongArray(3)
        assertEquals(0, index.raycastBatch(FloatArray(9), FloatArray(9), out, 3, 10f))
        assertEquals(0, index.raycastBatch(FloatArray(0), FloatArray(0), LongArray(0), 0, 10f))
        assertEquals(0, index.stats().nodeCount)

        index.rebuild(emptyList())
        assertTrue(index.isEmpty)
        assertEquals(SpatialBvhFastPath.MISS, index.raycastNearest(Ray3D(), 10f))
    }

    @Test
    fun singleBoxHitMissMaxDistanceAndOriginInside() {
        val entry = BvhFastPathEntry(
            id = "solo",
            minX = -0.5f, minY = -0.5f, minZ = 1.95f,
            maxX = 0.5f, maxY = 0.5f, maxZ = 2.05f,
        )
        val index = SpatialBvhFastPath()
        index.rebuild(listOf(entry))
        assertEquals(1, index.size)
        assertEquals(0, index.indexOfId("solo"))
        assertEquals("solo", index.idAt(0))
        assertEquals(-1, index.indexOfId("missing"))

        val hit = index.raycastNearest(Ray3D(), 10f)
        assertTrue(SpatialBvhFastPath.isHit(hit))
        assertEquals(0, SpatialBvhFastPath.hitIndex(hit))
        assertEquals(1.95f, SpatialBvhFastPath.hitDistance(hit), 1e-4f)
        assertEquals("solo", index.hitId(hit))

        // Miss behind, miss off-axis, miss past max distance, exact max distance hit.
        assertEquals(SpatialBvhFastPath.MISS, index.raycastNearest(0f, 0f, 0f, 0f, 0f, -1f, 10f))
        assertEquals(SpatialBvhFastPath.MISS, index.raycastNearest(0f, 3f, 0f, 0f, 0f, 1f, 10f))
        assertEquals(SpatialBvhFastPath.MISS, index.raycastNearest(0f, 0f, 0f, 0f, 0f, 1f, 1.94f))
        assertTrue(SpatialBvhFastPath.isHit(index.raycastNearest(0f, 0f, 0f, 0f, 0f, 1f, 1.95f)))

        // Origin inside the box yields distance 0.
        val inside = index.raycastNearest(0f, 0f, 2f, 0f, 0f, 1f, 10f)
        assertTrue(SpatialBvhFastPath.isHit(inside))
        assertEquals(0f, SpatialBvhFastPath.hitDistance(inside), 0f)

        // Non-unit and huge/tiny finite directions normalize correctly.
        val huge = index.raycastNearest(0f, 0f, 0f, 0f, 0f, 1e30f, 10f)
        assertTrue(SpatialBvhFastPath.isHit(huge))
        assertEquals(1.95f, SpatialBvhFastPath.hitDistance(huge), 1e-4f)
        val tiny = index.raycastNearest(0f, 0f, 0f, 0f, 0f, 1e-30f, 10f)
        assertTrue(SpatialBvhFastPath.isHit(tiny))
        assertEquals(1.95f, SpatialBvhFastPath.hitDistance(tiny), 1e-4f)
        val scaled = index.raycastNearest(0f, 0f, 0f, 0f, 0f, 7f, 10f)
        assertTrue(SpatialBvhFastPath.isHit(scaled))
        assertEquals(1.95f, SpatialBvhFastPath.hitDistance(scaled), 1e-4f)

        // Aabb3D convenience constructor + update overload.
        val moved = BvhFastPathEntry(
            "moved",
            Aabb3D.fromCenterSize(com.bloodaura.core.hardware.Vec3(1f, 0f, 2f), 0.4f, 0.4f, 0.1f),
        )
        index.rebuild(listOf(moved))
        assertTrue(
            index.updateBounds(
                "moved",
                Aabb3D.fromCenterSize(com.bloodaura.core.hardware.Vec3(0f, 0f, 3f), 0.4f, 0.4f, 0.1f),
            ),
        )
        val updated = index.raycastNearest(Ray3D(), 10f)
        assertEquals(2.95f, SpatialBvhFastPath.hitDistance(updated), 1e-4f)
    }

    @Test
    fun randomized256BoxesParityWithBruteForce() {
        val entries = randomBoxes(256, seed = 42L)
        val index = SpatialBvhFastPath()
        index.rebuild(entries)

        val stats = index.stats()
        assertEquals(256, index.size)
        assertEquals(511, stats.nodeCount) // full binary tree: 2n - 1
        assertEquals(256, stats.leafCount)
        assertEquals(8, stats.maxDepth) // ceil(log2(256))
        assertEquals(0, stats.refitCount)

        val rays = randomRays(600, seed = 7L, entries = entries)
        assertParity(index, entries, rays, "256-box")

        val after = index.stats()
        assertTrue(after.lastVisitedNodes in 1..64)
        assertEquals(0, after.refitCount)

        // Batch results must exactly match single-ray queries for the same rays.
        val origins = FloatArray(rays.size * 3)
        val directions = FloatArray(rays.size * 3)
        val out = LongArray(rays.size)
        for ((i, r) in rays.withIndex()) {
            origins[i * 3] = r.ox
            origins[i * 3 + 1] = r.oy
            origins[i * 3 + 2] = r.oz
            directions[i * 3] = r.dx
            directions[i * 3 + 1] = r.dy
            directions[i * 3 + 2] = r.dz
        }
        val expectedHits = rays.count {
            SpatialBvhFastPath.isHit(index.raycastNearest(it.ox, it.oy, it.oz, it.dx, it.dy, it.dz, it.maxDist))
        }
        // Use a uniform max distance for the batch and compare per-ray.
        val batchHits = index.raycastBatch(origins, directions, out, rays.size, 100f)
        var expectedBatchHits = 0
        for ((i, r) in rays.withIndex()) {
            val expected = index.raycastNearest(r.ox, r.oy, r.oz, r.dx, r.dy, r.dz, 100f)
            assertEquals("batch ray #$i", expected, out[i])
            if (SpatialBvhFastPath.isHit(expected)) expectedBatchHits++
        }
        assertEquals(expectedBatchHits, batchHits)
        assertTrue("expected hits in parity test", expectedHits > 50)
    }

    @Test
    fun maxCapacity2048EntriesSupported() {
        val entries = randomBoxes(2048, seed = 1337L)
        val index = SpatialBvhFastPath()
        index.rebuild(entries)

        val stats = index.stats()
        assertEquals(SpatialBvhFastPath.MAX_ENTRIES, index.size)
        assertEquals(4095, stats.nodeCount)
        assertEquals(2048, stats.leafCount)
        assertEquals(11, stats.maxDepth)
        assertTrue(stats.nodeCount <= 4096)

        val rays = randomRays(120, seed = 99L, entries = entries)
        assertParity(index, entries, rays, "2048-box")

        // Capacity guards.
        val tooMany = randomBoxes(2049, seed = 1L)
        var threw = false
        try {
            index.rebuild(tooMany)
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue("2049 entries must be rejected", threw)

        var duplicateThrew = false
        try {
            index.rebuild(
                listOf(
                    BvhFastPathEntry("dup", 0f, 0f, 1f, 1f, 1f, 2f),
                    BvhFastPathEntry("dup", 0f, 0f, 2f, 1f, 1f, 3f),
                ),
            )
        } catch (_: IllegalArgumentException) {
            duplicateThrew = true
        }
        assertTrue("duplicate ids must be rejected", duplicateThrew)
    }

    @Test
    fun equalDistanceTiesPreferLexicographicallySmallerId() {
        val box = BvhFastPathEntry(
            id = "placeholder",
            minX = -0.2f, minY = -0.2f, minZ = 2f,
            maxX = 0.2f, maxY = 0.2f, maxZ = 2.1f,
        )
        val entries = listOf(
            box.copy(id = "panel-z"),
            box.copy(id = "panel-a"),
            box.copy(id = "panel-m"),
        )
        val index = SpatialBvhFastPath()
        index.rebuild(entries)
        val hit = index.raycastNearest(Ray3D(), 10f)
        assertTrue(SpatialBvhFastPath.isHit(hit))
        assertEquals("panel-a", index.hitId(hit))
        assertEquals(2f, SpatialBvhFastPath.hitDistance(hit), 1e-4f)
    }

    @Test
    fun nanAndInfAndZeroRaysAreRejectedSafely() {
        val entries = listOf(
            BvhFastPathEntry("front", -0.5f, -0.5f, 2f, 0.5f, 0.5f, 2.1f),
            BvhFastPathEntry("side", 2f, -0.5f, -0.5f, 2.1f, 0.5f, 0.5f),
            BvhFastPathEntry("under", -0.5f, -2.1f, -0.5f, 0.5f, -2f, 0.5f),
        )
        val index = SpatialBvhFastPath()
        index.rebuild(entries)

        val nan = Float.NaN
        val inf = Float.POSITIVE_INFINITY
        val ninf = Float.NEGATIVE_INFINITY

        // Non-finite origin components.
        assertEquals(SpatialBvhFastPath.MISS, index.raycastNearest(nan, 0f, 0f, 0f, 0f, 1f, 10f))
        assertEquals(SpatialBvhFastPath.MISS, index.raycastNearest(0f, inf, 0f, 0f, 0f, 1f, 10f))
        assertEquals(SpatialBvhFastPath.MISS, index.raycastNearest(0f, 0f, ninf, 0f, 0f, 1f, 10f))

        // Non-finite direction components.
        assertEquals(SpatialBvhFastPath.MISS, index.raycastNearest(0f, 0f, 0f, nan, 0f, 1f, 10f))
        assertEquals(SpatialBvhFastPath.MISS, index.raycastNearest(0f, 0f, 0f, 0f, inf, 1f, 10f))
        assertEquals(SpatialBvhFastPath.MISS, index.raycastNearest(0f, 0f, 0f, 0f, 0f, ninf, 10f))

        // Zero / non-finite / negative max distance.
        assertEquals(SpatialBvhFastPath.MISS, index.raycastNearest(0f, 0f, 0f, 0f, 0f, 1f, nan))
        assertEquals(SpatialBvhFastPath.MISS, index.raycastNearest(0f, 0f, 0f, 0f, 0f, 1f, inf))
        assertEquals(SpatialBvhFastPath.MISS, index.raycastNearest(0f, 0f, 0f, 0f, 0f, 1f, -1f))

        // Zero direction vector.
        assertEquals(SpatialBvhFastPath.MISS, index.raycastNearest(0f, 0f, 0f, 0f, 0f, 0f, 10f))
        // Subnormal components that would overflow reciprocal are rejected, not NaN.
        assertEquals(SpatialBvhFastPath.MISS, index.raycastNearest(0f, 0f, 0f, 1e-45f, 0f, 1f, 10f))

        // Axis-aligned rays (zero direction components) still work.
        val front = index.raycastNearest(0f, 0f, 0f, 0f, 0f, 1f, 10f)
        assertTrue(SpatialBvhFastPath.isHit(front))
        assertEquals("front", index.hitId(front))
        assertEquals(2f, SpatialBvhFastPath.hitDistance(front), 1e-4f)

        val side = index.raycastNearest(0f, 0f, 0f, 1f, 0f, 0f, 10f)
        assertTrue(SpatialBvhFastPath.isHit(side))
        assertEquals("side", index.hitId(side))
        assertEquals(2f, SpatialBvhFastPath.hitDistance(side), 1e-4f)

        val under = index.raycastNearest(0f, 0f, 0f, 0f, -1f, 0f, 10f)
        assertTrue(SpatialBvhFastPath.isHit(under))
        assertEquals("under", index.hitId(under))
        assertEquals(2f, SpatialBvhFastPath.hitDistance(under), 1e-4f)

        // Parallel ray outside the box on a zero axis misses cleanly.
        assertEquals(SpatialBvhFastPath.MISS, index.raycastNearest(1.5f, 0f, 0f, 0f, 0f, 1f, 10f))

        // Mixed valid/invalid batch: valid rays still hit, invalid ones are MISS.
        val origins = floatArrayOf(
            0f, 0f, 0f,
            nan, 0f, 0f,
            0f, 0f, 0f,
        )
        val directions = floatArrayOf(
            0f, 0f, 1f,
            0f, 0f, 1f,
            0f, 0f, 0f,
        )
        val out = LongArray(3) { 12345L }
        val count = index.raycastBatch(origins, directions, out, 3, 10f)
        assertEquals(1, count)
        assertEquals("front", index.hitId(out[0]))
        assertEquals(SpatialBvhFastPath.MISS, out[1])
        assertEquals(SpatialBvhFastPath.MISS, out[2])
    }

    @Test
    fun incrementalRefitUpdatesBoundsWithoutFullRebuild() {
        val rnd = Random(2026L)
        val entries = ArrayList<BvhFastPathEntry>(64)
        for (i in 0 until 63) {
            val z = 4f + rnd.nextFloat() * 6f
            val cx = (rnd.nextFloat() - 0.5f) * 3f
            val cy = (rnd.nextFloat() - 0.5f) * 2f
            entries.add(
                BvhFastPathEntry(
                    id = "static-$i",
                    minX = cx - 0.2f, minY = cy - 0.2f, minZ = z,
                    maxX = cx + 0.2f, maxY = cy + 0.2f, maxZ = z + 0.1f,
                ),
            )
        }
        // Start the mover far behind the viewer.
        entries.add(
            BvhFastPathEntry(
                id = "mover",
                minX = -0.2f, minY = -0.2f, minZ = -10.1f,
                maxX = 0.2f, maxY = 0.2f, maxZ = -10f,
            ),
        )

        val index = SpatialBvhFastPath()
        index.rebuild(entries)
        val builtStats = index.stats()
        assertEquals(64, index.size)
        assertEquals(127, builtStats.nodeCount)
        val builtDepth = builtStats.maxDepth

        val ray = Ray3D(com.bloodaura.core.hardware.Vec3(0f, 0f, 0f), com.bloodaura.core.hardware.Vec3(0f, 0f, 1f))
        assertParity(
            index, entries,
            randomRays(100, seed = 3L, entries = entries),
            "before-refit",
        )
        assertNotEquals("mover", index.hitId(index.raycastNearest(ray, 100f)))

        // Move the anchor right in front of the gaze ray and refit.
        assertTrue(index.updateBounds("mover", -0.2f, -0.2f, 0.5f, 0.2f, 0.2f, 0.6f))
        val updatedEntries = entries.toMutableList()
        updatedEntries[63] = BvhFastPathEntry(
            "mover", -0.2f, -0.2f, 0.5f, 0.2f, 0.2f, 0.6f,
        )
        val afterMove = index.stats()
        assertEquals(builtStats.nodeCount, afterMove.nodeCount)
        assertEquals(builtStats.leafCount, afterMove.leafCount)
        assertEquals(builtDepth, afterMove.maxDepth)
        assertEquals(1, afterMove.refitCount)

        val nearHit = index.raycastNearest(ray, 100f)
        assertTrue(SpatialBvhFastPath.isHit(nearHit))
        assertEquals("mover", index.hitId(nearHit))
        assertEquals(0.5f, SpatialBvhFastPath.hitDistance(nearHit), 1e-4f)
        assertParity(
            index, updatedEntries,
            randomRays(120, seed = 4L, entries = updatedEntries),
            "after-move-near",
        )

        // Shrink the mover and push it far to the side; tree bounds must shrink/refit.
        assertTrue(index.updateBounds("mover", 20f, 20f, 20f, 20.5f, 20.5f, 20.5f))
        updatedEntries[63] = BvhFastPathEntry("mover", 20f, 20f, 20f, 20.5f, 20.5f, 20.5f)
        assertEquals(2, index.stats().refitCount)
        assertNotEquals("mover", index.hitId(index.raycastNearest(ray, 100f)))
        assertParity(
            index, updatedEntries,
            randomRays(120, seed = 5L, entries = updatedEntries),
            "after-move-far",
        )

        // Invalid updates are rejected and leave stats/bounds untouched.
        assertFalse(index.updateBounds("missing", 0f, 0f, 0f, 1f, 1f, 1f))
        assertFalse(index.updateBounds("mover", Float.NaN, 0f, 0f, 1f, 1f, 1f))
        assertFalse(index.updateBounds("mover", 0f, 0f, 0f, Float.POSITIVE_INFINITY, 1f, 1f))
        assertFalse(index.updateBounds("mover", 2f, 0f, 0f, 1f, 1f, 1f))
        assertEquals(2, index.stats().refitCount)
        assertParity(
            index, updatedEntries,
            randomRays(40, seed = 6L, entries = updatedEntries),
            "after-invalid-updates",
        )

        // Single-entry tree refit (leaf is also radius/root node).
        val single = SpatialBvhFastPath()
        single.rebuild(listOf(BvhFastPathEntry("only", 1f, 1f, 5f, 2f, 2f, 5.1f)))
        assertEquals(SpatialBvhFastPath.MISS, single.raycastNearest(ray, 10f))
        assertTrue(single.updateBounds("only", -0.5f, -0.5f, 1f, 0.5f, 0.5f, 1.1f))
        val singleHit = single.raycastNearest(ray, 10f)
        assertEquals("only", single.hitId(singleHit))
        assertEquals(1f, SpatialBvhFastPath.hitDistance(singleHit), 1e-4f)
        assertEquals(1, single.stats().refitCount)
        assertEquals(1, single.stats().nodeCount)
    }

    @Test
    fun statsSnapshotSerializesAndTracksVisitedNodes() {
        val entries = randomBoxes(32, seed = 314L)
        val index = SpatialBvhFastPath()
        index.rebuild(entries)

        val rays = randomRays(20, seed = 271L, entries = entries)
        for (r in rays) {
            index.raycastNearest(r.ox, r.oy, r.oz, r.dx, r.dy, r.dz, r.maxDist)
        }
        assertTrue(index.updateBounds("panel-0000", 0f, 0f, 0f, 0.1f, 0.1f, 0.1f))

        val stats = index.stats()
        assertEquals(63, stats.nodeCount)
        assertEquals(32, stats.leafCount)
        assertEquals(5, stats.maxDepth)
        assertEquals(1, stats.refitCount)
        assertTrue(stats.lastVisitedNodes in 1..64)

        val json = Json { encodeDefaults = true }
        val encoded = json.encodeToString(stats)
        val decoded = json.decodeFromString<BvhFastPathStats>(encoded)
        assertEquals(stats, decoded)
        assertTrue(encoded.contains("\"refitCount\":1"))
    }

    @Test
    fun dualHandAndGazeBatchMatchesIndividualQueries() {
        val entries = randomBoxes(128, seed = 555L)
        val index = SpatialBvhFastPath()
        index.rebuild(entries)

        // Head gaze + left hand ray + right hand ray (3 rays, one cache pass).
        val origins = floatArrayOf(
            0f, 0f, 0f,
            -0.8f, -0.3f, 0.4f,
            0.8f, -0.3f, 0.4f,
        )
        val directions = floatArrayOf(
            0f, 0f, 1f,
            0.4f, 0.3f, 0.9f,
            -0.4f, 0.3f, 0.9f,
        )
        val out = LongArray(3)
        val hits = index.raycastBatch(origins, directions, out, 3, 8f)

        var expectedHits = 0
        for (i in 0 until 3) {
            val expected = index.raycastNearest(
                origins[i * 3], origins[i * 3 + 1], origins[i * 3 + 2],
                directions[i * 3], directions[i * 3 + 1], directions[i * 3 + 2],
                8f,
            )
            assertEquals(expected, out[i])
            if (SpatialBvhFastPath.isHit(expected)) expectedHits++
            val brute = bruteNearest(
                entries,
                origins[i * 3], origins[i * 3 + 1], origins[i * 3 + 2],
                directions[i * 3], directions[i * 3 + 1], directions[i * 3 + 2],
                8f,
            )
            if (brute == null) {
                assertEquals(SpatialBvhFastPath.MISS, out[i])
            } else {
                assertEquals(brute.id, index.hitId(out[i]))
                assertEquals(brute.distance, SpatialBvhFastPath.hitDistance(out[i]), 1e-4f)
            }
        }
        assertEquals(expectedHits, hits)

        // Default rayCount derives from array lengths.
        val out2 = LongArray(3)
        assertEquals(hits, index.raycastBatch(origins, directions, out2, maxDistance = 8f))
        assertTrue(out.contentEquals(out2))
    }

    @Test
    fun tenThousandRayBatchThroughput() {
        val entries = randomBoxes(512, seed = 4242L)
        val index = SpatialBvhFastPath()
        index.rebuild(entries)

        val rayCount = 10_000
        val rnd = Random(20261227L)
        val origins = FloatArray(rayCount * 3)
        val directions = FloatArray(rayCount * 3)
        for (i in 0 until rayCount) {
            val ox = (rnd.nextFloat() - 0.5f) * 1.0f
            val oy = (rnd.nextFloat() - 0.5f) * 1.0f
            val oz = (rnd.nextFloat() - 0.5f) * 1.0f
            origins[i * 3] = ox
            origins[i * 3 + 1] = oy
            origins[i * 3 + 2] = oz
            if (i % 3 != 2) {
                val e = entries[rnd.nextInt(entries.size)]
                val tx = (e.minX + e.maxX) * 0.5f + (rnd.nextFloat() - 0.5f) * 0.5f
                val ty = (e.minY + e.maxY) * 0.5f + (rnd.nextFloat() - 0.5f) * 0.5f
                val tz = (e.minZ + e.maxZ) * 0.5f + (rnd.nextFloat() - 0.5f) * 0.5f
                directions[i * 3] = tx - ox
                directions[i * 3 + 1] = ty - oy
                directions[i * 3 + 2] = tz - oz
            } else {
                directions[i * 3] = (rnd.nextFloat() - 0.5f) * 4f
                directions[i * 3 + 1] = (rnd.nextFloat() - 0.5f) * 4f
                directions[i * 3 + 2] = (rnd.nextFloat() - 0.5f) * 4f
            }
        }
        val out = LongArray(rayCount)
        val maxDist = 20f

        // Warm up JIT and traverse once without timing.
        var warmHits = index.raycastBatch(origins, directions, out, rayCount, maxDist)
        assertTrue("expected hits in warmup", warmHits > 0)

        val start = System.nanoTime()
        val hits = index.raycastBatch(origins, directions, out, rayCount, maxDist)
        val elapsedMs = (System.nanoTime() - start) / 1_000_000.0
        assertEquals(warmHits, hits)
        assertEquals(512, index.size)

        var hitCount = 0
        for (i in 0 until rayCount) {
            val p = out[i]
            if (SpatialBvhFastPath.isHit(p)) {
                hitCount++
                val d = SpatialBvhFastPath.hitDistance(p)
                assertTrue("ray#$i distance finite and >= 0", d.isFinite() && d >= 0f)
                assertTrue("ray#$i within maxDist", d <= maxDist + 1e-4f)
            } else {
                assertEquals(SpatialBvhFastPath.MISS, p)
            }
        }
        assertEquals(hits, hitCount)

        // Spot-check batch hits against brute force.
        val bruteSample = 150
        for (i in 0 until bruteSample) {
            val brute = bruteNearest(
                entries,
                origins[i * 3], origins[i * 3 + 1], origins[i * 3 + 2],
                directions[i * 3], directions[i * 3 + 1], directions[i * 3 + 2],
                maxDist,
            )
            if (brute == null) {
                assertEquals(SpatialBvhFastPath.MISS, out[i])
            } else {
                assertEquals(brute.id, index.hitId(out[i]))
                assertEquals(brute.distance, SpatialBvhFastPath.hitDistance(out[i]), 1e-4f)
            }
        }

        // 10,000 rays against 512 boxes should stay far below a 120 Hz frame
        // budget (8.3 ms per frame), even on a cold CI JVM.
        assertTrue(
            "Batch BVH throughput too slow: ${"%.2f".format(elapsedMs)} ms for 10,000 rays",
            elapsedMs < 4000.0,
        )
    }
}
