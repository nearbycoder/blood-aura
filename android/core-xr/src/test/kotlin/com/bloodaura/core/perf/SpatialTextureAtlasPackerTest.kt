package com.bloodaura.core.perf

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.max

class SpatialTextureAtlasPackerTest {

    // ── Helpers ─────────────────────────────────────────────────────────────

    private fun assertIllegalArgument(message: String, block: () -> Unit) {
        var threw = false
        try {
            block()
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue("Expected IllegalArgumentException: $message", threw)
    }

    private fun assertIllegalState(message: String, block: () -> Unit) {
        var threw = false
        try {
            block()
        } catch (_: IllegalStateException) {
            threw = true
        }
        assertTrue("Expected IllegalStateException: $message", threw)
    }

    private fun assertPackedInvariants(
        entries: List<AtlasEntry>,
        pageSize: Int,
        padding: Int,
        pageCount: Int,
    ) {
        for (entry in entries) {
            val r = entry.rect
            assertTrue("${entry.id}: page ${r.page} outside 0 until $pageCount", r.page in 0 until pageCount)
            assertTrue("${entry.id}: left gutter violated (${r.x} < $padding)", r.x >= padding)
            assertTrue("${entry.id}: top gutter violated (${r.y} < $padding)", r.y >= padding)
            assertTrue(
                "${entry.id}: right gutter violated (${r.right} > ${pageSize - padding})",
                r.right <= pageSize - padding,
            )
            assertTrue(
                "${entry.id}: bottom gutter violated (${r.bottom} > ${pageSize - padding})",
                r.bottom <= pageSize - padding,
            )

            // Exact normalized UV bounds derived from texel rect.
            assertEquals(r.x.toFloat() / pageSize, r.u0, 1e-6f)
            assertEquals(r.y.toFloat() / pageSize, r.v0, 1e-6f)
            assertEquals(r.right.toFloat() / pageSize, r.u1, 1e-6f)
            assertEquals(r.bottom.toFloat() / pageSize, r.v1, 1e-6f)
            assertTrue(r.u0 >= 0f && r.v0 >= 0f && r.u1 <= 1f && r.v1 <= 1f)
            assertTrue(r.u0 < r.u1 && r.v0 < r.v1)
        }

        val byPage = entries.groupBy { it.rect.page }
        for ((page, pageEntries) in byPage) {
            for (i in pageEntries.indices) {
                for (j in i + 1 until pageEntries.size) {
                    val aEntry = pageEntries[i]
                    val bEntry = pageEntries[j]
                    val a = aEntry.rect
                    val b = bEntry.rect

                    // Content rects must never overlap.
                    val contentOverlap = a.x < b.right && b.x < a.right &&
                        a.y < b.bottom && b.y < a.bottom
                    assertFalse(
                        "Content overlap on page $page between ${aEntry.id} $a and ${bEntry.id} $b",
                        contentOverlap,
                    )

                    // Padded footprints must never overlap either (mip/bilinear bleed).
                    val expandedOverlap = (a.x - padding) < (b.right + padding) &&
                        (b.x - padding) < (a.right + padding) &&
                        (a.y - padding) < (b.bottom + padding) &&
                        (b.y - padding) < (a.bottom + padding)
                    assertFalse(
                        "Gutter bleed on page $page between ${aEntry.id} and ${bEntry.id}",
                        expandedOverlap,
                    )

                    // At least one axis must separate the content by >= 2 * padding.
                    val horizontalGap = max(b.x - a.right, a.x - b.right)
                    val verticalGap = max(b.y - a.bottom, a.y - b.bottom)
                    assertTrue(
                        "Gutter gap < ${2 * padding} between ${aEntry.id} and ${bEntry.id} " +
                            "(h=$horizontalGap, v=$verticalGap)",
                        horizontalGap >= 2 * padding || verticalGap >= 2 * padding,
                    )
                }
            }
        }
    }

    // ── Tests ───────────────────────────────────────────────────────────────

    @Test
    fun packsHundredsOfVariedSpritesWithoutOverlapOrUvDrift() {
        val pageSize = 1024
        val padding = 2
        val packer = SpatialTextureAtlasPacker(
            pageSizePx = pageSize,
            paddingPx = padding,
            maxPages = 24,
        )
        val rng = Random(0xB100D_13L)
        val spriteCount = 360
        val expected = HashMap<String, Pair<Int, Int>>(spriteCount)

        for (i in 0 until spriteCount) {
            // Mix tiny glyphs, square badges and elongated HUD strips.
            val kind = i % 3
            val width = when (kind) {
                0 -> 4 + rng.nextInt(29)          // glyph 4..32
                1 -> 16 + rng.nextInt(81)         // badge 16..96
                else -> 8 + rng.nextInt(121)      // strip 8..128
            }
            val height = when (kind) {
                0 -> 4 + rng.nextInt(29)
                1 -> 16 + rng.nextInt(81)
                else -> 8 + rng.nextInt(41)
            }
            val id = "sprite-$i"
            expected[id] = width to height
            val entry = packer.add(id, width, height)
            assertEquals(id, entry.id)
            assertEquals(width, entry.rect.width)
            assertEquals(height, entry.rect.height)
        }

        val entries = packer.activeEntries
        assertEquals(spriteCount, entries.size)
        assertEquals(spriteCount, packer.entryCount)
        assertEquals(expected.keys, entries.map { it.id }.toSet())
        assertTrue("Expected at least one page", packer.pageCount in 1..24)

        assertPackedInvariants(entries, pageSize, padding, packer.pageCount)

        val stats = packer.stats()
        assertEquals(packer.pageCount, stats.pageCount)
        assertEquals(pageSize, stats.pageSizePx)
        assertEquals(padding, stats.paddingPx)
        assertEquals(spriteCount, stats.entryCount)
        assertEquals(packer.pageCount.toLong() * pageSize * pageSize, stats.totalAreaPx)

        val expectedUsed = entries.sumOf { it.rect.width.toLong() * it.rect.height.toLong() }
        assertEquals(expectedUsed, stats.usedAreaPx)
        assertEquals(
            (expectedUsed.toDouble() / stats.totalAreaPx.toDouble()).toFloat(),
            stats.occupancyRatio,
            1e-6f,
        )
        assertTrue(stats.occupancyRatio > 0f && stats.occupancyRatio <= 1f)
        assertTrue(stats.paddedOccupancyRatio >= stats.occupancyRatio)
        assertTrue(stats.paddedOccupancyRatio <= 1f)
    }

    @Test
    fun gutterPaddingPreservedAcrossPaddingConfigurations() {
        val defaultPacker = SpatialTextureAtlasPacker()
        assertEquals(2, defaultPacker.paddingPx)
        assertTrue(defaultPacker.pageSizePx in 512..4096)
        assertTrue(defaultPacker.pageSizePx and (defaultPacker.pageSizePx - 1) == 0)
        assertEquals(0, defaultPacker.pageCount)
        assertEquals(0f, defaultPacker.stats().occupancyRatio)

        for (padding in listOf(0, 1, 2, 4, 8)) {
            val pageSize = 512
            val packer = SpatialTextureAtlasPacker(
                pageSizePx = pageSize,
                paddingPx = padding,
                maxPages = 8,
            )
            val rng = Random(77L + padding)
            repeat(30) { i ->
                val width = 12 + rng.nextInt(40)
                val height = 12 + rng.nextInt(40)
                packer.add("p$padding-$i", width, height)
            }
            assertPackedInvariants(packer.activeEntries, pageSize, padding, packer.pageCount)
            assertTrue("padding=$padding must fit within maxPages", packer.pageCount <= 8)
        }
    }

    @Test
    fun multiPageOverflowIsDeterministicAndBounded() {
        val pageSize = 512
        val padding = 2
        val packerA = SpatialTextureAtlasPacker(
            pageSizePx = pageSize,
            paddingPx = padding,
            maxPages = 12,
        )
        val packerB = SpatialTextureAtlasPacker(
            pageSizePx = pageSize,
            paddingPx = padding,
            maxPages = 12,
        )
        repeat(100) { i ->
            val id = "tile-$i"
            packerA.add(id, 100, 100)
            packerB.add(id, 100, 100)
        }

        // 104x104 footprint -> 4x4 = 16 tiles/page -> ceil(100/16) = 7 pages.
        assertEquals(7, packerA.pageCount)
        assertEquals(7, packerB.pageCount)
        assertEquals(packerA.activeEntries, packerB.activeEntries)
        assertEquals(packerA.stats(), packerB.stats())
        assertEquals((0 until 7).toSet(), packerA.activeEntries.map { it.page }.toSet())
        assertPackedInvariants(packerA.activeEntries, pageSize, padding, packerA.pageCount)

        // Exhausting maxPages throws without corrupting existing entries.
        val limited = SpatialTextureAtlasPacker(
            pageSizePx = pageSize,
            paddingPx = padding,
            maxPages = 1,
        )
        repeat(16) { i -> limited.add("slot-$i", 100, 100) }
        val before = limited.stats()
        assertIllegalState("17th tile should overflow a single 512px page") {
            limited.add("overflow", 100, 100)
        }
        assertEquals(before, limited.stats())
        assertEquals(16, limited.entryCount)
        assertNotNull(limited["slot-0"])
        assertNull(limited["overflow"])

        // Removing an entry and repacking lets the failed sprite reuse the space.
        assertTrue(limited.remove("slot-3"))
        limited.repack()
        val replacement = limited.add("overflow", 100, 100)
        assertEquals("overflow", replacement.id)
        assertEquals(16, limited.entryCount)
        assertPackedInvariants(limited.activeEntries, pageSize, padding, limited.pageCount)
        assertEquals(1, limited.pageCount)
    }

    @Test
    fun removeAndRepackCompactsFragmentedPages() {
        val pageSize = 512
        val padding = 2
        val packer = SpatialTextureAtlasPacker(
            pageSizePx = pageSize,
            paddingPx = padding,
            maxPages = 8,
        )
        repeat(40) { i -> packer.add("icon-$i", 100, 100) }
        assertEquals(3, packer.pageCount)

        assertTrue(packer.remove("icon-0"))
        assertFalse(packer.remove("icon-0"))
        for (i in 1 until 40) {
            if (i % 4 != 0) assertTrue(packer.remove("icon-$i"))
        }

        val remainingIds = (4 until 40 step 4).map { "icon-$it" }
        assertEquals(remainingIds.toSet(), packer.activeEntries.map { it.id }.toSet())
        assertEquals(9, packer.entryCount)
        // Removal alone does not reclaim skyline pages until repack().
        assertEquals(3, packer.pageCount)

        val beforeRepack = packer.stats()
        assertEquals(9, beforeRepack.entryCount)
        assertEquals(31, beforeRepack.removedCount)
        assertEquals(0, beforeRepack.repackCount)
        assertEquals(3, beforeRepack.pageCount)
        assertEquals(9L * 100 * 100, beforeRepack.usedAreaPx)

        val afterRepack = packer.repack()
        assertEquals(1, afterRepack.pageCount)
        assertEquals(1, packer.pageCount)
        assertEquals(1, afterRepack.repackCount)
        assertEquals(31, afterRepack.removedCount)
        assertEquals(9, afterRepack.entryCount)
        assertTrue(
            "Repack should increase occupancy: ${beforeRepack.occupancyRatio} -> ${afterRepack.occupancyRatio}",
            afterRepack.occupancyRatio > beforeRepack.occupancyRatio,
        )
        assertEquals(
            9f * 100f * 100f / (512f * 512f),
            afterRepack.occupancyRatio,
            1e-6f,
        )
        assertPackedInvariants(packer.activeEntries, pageSize, padding, 1)
        assertEquals(remainingIds.toSet(), packer.activeEntries.map { it.id }.toSet())
        for (id in remainingIds) assertNotNull(id, packer[id])

        // Repacking again without changes is stable and deterministic.
        val snapshot = packer.activeEntries.toList()
        val secondRepack = packer.repack()
        assertEquals(2, secondRepack.repackCount)
        assertEquals(1, secondRepack.pageCount)
        assertEquals(snapshot, packer.activeEntries)

        // Removed ids can be re-added after compaction.
        val readded = packer.add("icon-1", 100, 100)
        assertEquals("icon-1", readded.id)
        assertEquals(1, packer.pageCount)
        assertPackedInvariants(packer.activeEntries, pageSize, padding, packer.pageCount)

        // Clearing all entries and repacking collapses to zero pages.
        for (entry in packer.activeEntries.toList()) assertTrue(packer.remove(entry.id))
        val emptyStats = packer.repack()
        assertEquals(0, emptyStats.pageCount)
        assertEquals(0, emptyStats.entryCount)
        assertEquals(0L, emptyStats.totalAreaPx)
        assertEquals(0L, emptyStats.usedAreaPx)
        assertEquals(0f, emptyStats.occupancyRatio)
        assertEquals(0f, emptyStats.paddedOccupancyRatio)
    }

    @Test
    fun bestShortSideFitChoosesTightPlacement() {
        val packer = SpatialTextureAtlasPacker(pageSizePx = 512, paddingPx = 0)
        val first = packer.add("wide", 200, 100)
        assertEquals(0, first.rect.x)
        assertEquals(0, first.rect.y)

        // Placing to the right leaves short side 212 vs 312 below; BSSF picks right.
        val second = packer.add("square", 100, 100)
        assertEquals(200, second.rect.x)
        assertEquals(0, second.rect.y)

        val third = packer.add("small", 64, 64)
        assertTrue(third.rect.page == 0)
        assertPackedInvariants(packer.activeEntries, 512, 0, packer.pageCount)
    }

    @Test
    fun invalidConfigurationDimensionsAndIdsAreRejected() {
        // Page sizes must be powers of two within 512..4096 by default.
        assertIllegalArgument("non power of two page") {
            SpatialTextureAtlasPacker(pageSizePx = 1000)
        }
        assertIllegalArgument("page below min") {
            SpatialTextureAtlasPacker(pageSizePx = 256)
        }
        assertIllegalArgument("page above max") {
            SpatialTextureAtlasPacker(pageSizePx = 8192)
        }
        assertIllegalArgument("negative padding") {
            SpatialTextureAtlasPacker(paddingPx = -1)
        }
        assertIllegalArgument("zero max pages") {
            SpatialTextureAtlasPacker(maxPages = 0)
        }
        assertIllegalArgument("non power of two min") {
            SpatialTextureAtlasPacker(minPageSizePx = 300)
        }
        assertIllegalArgument("non power of two max") {
            SpatialTextureAtlasPacker(maxPageSizePx = 3000)
        }
        assertIllegalArgument("max below min") {
            SpatialTextureAtlasPacker(minPageSizePx = 2048, maxPageSizePx = 1024)
        }
        assertIllegalArgument("page outside custom range") {
            SpatialTextureAtlasPacker(pageSizePx = 4096, maxPageSizePx = 2048)
        }

        for (validSize in listOf(512, 1024, 2048, 4096)) {
            val packer = SpatialTextureAtlasPacker(pageSizePx = validSize)
            assertEquals(validSize, packer.pageSizePx)
        }

        val packer = SpatialTextureAtlasPacker(pageSizePx = 512, paddingPx = 2, maxPages = 1)
        assertIllegalArgument("blank id") { packer.add("", 8, 8) }
        assertIllegalArgument("whitespace id") { packer.add("   ", 8, 8) }
        assertIllegalArgument("zero width") { packer.add("zero-w", 0, 8) }
        assertIllegalArgument("zero height") { packer.add("zero-h", 8, 0) }
        assertIllegalArgument("negative width") { packer.add("neg-w", -4, 8) }
        assertIllegalArgument("negative height") { packer.add("neg-h", 8, -1) }
        assertIllegalArgument("sprite exceeds page after padding") {
            packer.add("too-big", 510, 510)
        }
        assertIllegalArgument("width overflow with huge int") {
            packer.add("huge", Int.MAX_VALUE, 8)
        }
        assertIllegalArgument("height overflow with huge int") {
            packer.add("huge-h", 8, Int.MAX_VALUE)
        }
        assertEquals(0, packer.entryCount)

        val first = packer.add("ok", 100, 100)
        assertEquals("ok", first.id)
        assertIllegalArgument("duplicate id") { packer.add("ok", 50, 50) }
        assertEquals(1, packer.entryCount)

        // Zero padding allows a full-page sprite exactly touching UV (0,1).
        val edge = SpatialTextureAtlasPacker(pageSizePx = 512, paddingPx = 0, maxPages = 1)
        val full = edge.add("full", 512, 512)
        assertEquals(0, full.rect.x)
        assertEquals(0, full.rect.y)
        assertEquals(512, full.rect.width)
        assertEquals(512, full.rect.height)
        assertEquals(0f, full.rect.u0, 0f)
        assertEquals(0f, full.rect.v0, 0f)
        assertEquals(1f, full.rect.u1, 0f)
        assertEquals(1f, full.rect.v1, 0f)
        assertPackedInvariants(edge.activeEntries, 512, 0, 1)
        assertIllegalState("page full") { edge.add("second", 1, 1) }
    }

    @Test
    fun serializableModelsRoundTripThroughJson() {
        val packer = SpatialTextureAtlasPacker(pageSizePx = 512, paddingPx = 2)
        packer.add("hud/wifi", 24, 16)
        val badge = packer.add("badge/pinned", 64, 32)
        packer.add("glyph/arrow-right", 12, 12)
        assertTrue(packer.remove("hud/wifi"))
        packer.repack()

        for (entry in packer.activeEntries) {
            val entryJson = Json.encodeToString(entry)
            assertEquals(entry, Json.decodeFromString<AtlasEntry>(entryJson))
            assertTrue(entryJson.contains("\"u0\""))
            val rectJson = Json.encodeToString(entry.rect)
            assertEquals(entry.rect, Json.decodeFromString<AtlasRect>(rectJson))
        }

        val badgeJson = Json.encodeToString(badge)
        assertEquals(badge.id, Json.decodeFromString<AtlasEntry>(badgeJson).id)

        val stats = packer.stats()
        val statsJson = Json.encodeToString(stats)
        assertEquals(stats, Json.decodeFromString<AtlasStats>(statsJson))
        assertTrue(statsJson.contains("\"occupancyRatio\""))
        assertTrue(statsJson.contains("\"paddedOccupancyRatio\""))
        assertTrue(statsJson.contains("\"repackCount\""))
    }
}
