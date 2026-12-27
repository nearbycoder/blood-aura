package com.bloodaura.core.perf

import kotlinx.serialization.Serializable
import kotlin.math.max
import kotlin.math.min

/**
 * Placement of a single sprite inside one power-of-two GPU atlas page.
 *
 * [x], [y], [width] and [height] are in texels and describe the content rect
 * (excluding the packer's gutter padding). [u0], [v0], [u1], [v1] are the
 * normalized top-left / bottom-right texture coordinates in `[0, 1]`.
 */
@Serializable
data class AtlasRect(
    val page: Int,
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
    val u0: Float,
    val v0: Float,
    val u1: Float,
    val v1: Float,
) {
    init {
        require(page >= 0) { "AtlasRect page must be >= 0, got $page" }
        require(x >= 0 && y >= 0) { "AtlasRect origin must be >= 0, got ($x, $y)" }
        require(width > 0 && height > 0) {
            "AtlasRect dimensions must be positive, got ${width}x$height"
        }
        require(
            u0.isFinite() && v0.isFinite() && u1.isFinite() && v1.isFinite(),
        ) { "AtlasRect UV coordinates must be finite" }
        require(u0 >= 0f && v0 >= 0f && u1 <= 1f && v1 <= 1f && u1 > u0 && v1 > v0) {
            "AtlasRect UV bounds must lie inside [0, 1] with u1 > u0 and v1 > v0"
        }
    }

    val right: Int get() = x + width
    val bottom: Int get() = y + height
    val areaPx: Long get() = width.toLong() * height.toLong()
}

/**
 * A named sprite packed into an atlas page. [id] is caller-scoped (for example
 * `"hud/wifi"`, `"badge/window-pinned"` or `"glyph/arrow-right"`).
 */
@Serializable
data class AtlasEntry(
    val id: String,
    val rect: AtlasRect,
) {
    init {
        require(id.isNotEmpty()) { "AtlasEntry id must not be empty" }
    }

    val page: Int get() = rect.page
    val width: Int get() = rect.width
    val height: Int get() = rect.height
}

/**
 * Point-in-time occupancy snapshot for a [SpatialTextureAtlasPacker].
 *
 * [occupancyRatio] is the fraction of atlas texels covered by sprite content;
 * [paddedOccupancyRatio] additionally counts each sprite's gutter padding.
 */
@Serializable
data class AtlasStats(
    val pageCount: Int,
    val pageSizePx: Int,
    val paddingPx: Int,
    val entryCount: Int,
    val usedAreaPx: Long,
    val allocatedAreaPx: Long,
    val totalAreaPx: Long,
    val occupancyRatio: Float,
    val paddedOccupancyRatio: Float,
    val repackCount: Int = 0,
    val removedCount: Int = 0,
)

/**
 * Packs HUD icons, spatial window badges and glyph bitmaps into power-of-two
 * GPU texture atlas pages (512²..4096²) using a Best-Short-Side-Fit (BSSF)
 * skyline allocator.
 *
 * Every sprite is allocated with [paddingPx] texels of gutter on all four
 * sides so mipmap generation and bilinear filtering cannot bleed neighbouring
 * glyphs on 32-PPD Micro-OLED displays. Pages are allocated deterministically:
 * existing pages are probed in index order and a fresh page is appended only
 * when no existing page can satisfy the BSSF placement.
 *
 * Removing an entry does not immediately reclaim its skyline space; call
 * [repack] to compact remaining sprites (largest-first) and drop unused pages.
 */
class SpatialTextureAtlasPacker(
    val pageSizePx: Int = 1024,
    val paddingPx: Int = 2,
    val minPageSizePx: Int = 512,
    val maxPageSizePx: Int = 4096,
    val maxPages: Int = 16,
) {
    init {
        require(minPageSizePx > 0 && isPowerOfTwo(minPageSizePx)) {
            "minPageSizePx must be a positive power of two, got $minPageSizePx"
        }
        require(maxPageSizePx >= minPageSizePx && isPowerOfTwo(maxPageSizePx)) {
            "maxPageSizePx must be a power of two >= minPageSizePx, got $maxPageSizePx"
        }
        require(isPowerOfTwo(pageSizePx) && pageSizePx in minPageSizePx..maxPageSizePx) {
            "pageSizePx must be a power of two in $minPageSizePx..$maxPageSizePx, got $pageSizePx"
        }
        require(paddingPx >= 0) { "paddingPx must be >= 0, got $paddingPx" }
        require(maxPages >= 1) { "maxPages must be >= 1, got $maxPages" }
    }

    private val pages = ArrayList<SkylinePage>()

    // LinkedHashMap keeps iteration deterministic for stats and diagnostics.
    private val entries = LinkedHashMap<String, AtlasEntry>()
    private val insertionTicket = HashMap<String, Long>()
    private var nextTicket = 0L
    private var repackCount = 0
    private var removedCount = 0

    /** Number of allocated atlas pages. Zero while the atlas is empty. */
    val pageCount: Int get() = pages.size

    /** Number of active (packed) entries. */
    val entryCount: Int get() = entries.size

    /** Active entries in deterministic insertion order. */
    val activeEntries: List<AtlasEntry> get() = entries.values.toList()

    /**
     * Packs a `width × height` sprite under [id] and returns its placement.
     *
     * @throws IllegalArgumentException for blank ids, duplicate ids, non-positive
     *   dimensions, or sprites that cannot fit inside a page even with zero
     *   padding remaining.
     * @throws IllegalStateException when [maxPages] is exhausted.
     */
    fun add(id: String, width: Int, height: Int): AtlasEntry {
        require(id.isNotBlank()) { "Atlas entry id must not be blank" }
        require(width > 0 && height > 0) {
            "Sprite dimensions must be positive, got ${width}x$height"
        }
        require(id !in entries) { "Duplicate atlas entry id: $id" }

        val paddedW = width.toLong() + 2L * paddingPx
        val paddedH = height.toLong() + 2L * paddingPx
        require(paddedW <= pageSizePx && paddedH <= pageSizePx) {
            "Sprite ${width}x$height with ${paddingPx}px padding does not fit in " +
                "${pageSizePx}px atlas page"
        }

        val placed = place(targetPages = pages, paddedW.toInt(), paddedH.toInt())
        val rect = rectFor(placed, width, height)
        val entry = AtlasEntry(id = id, rect = rect)
        entries[id] = entry
        insertionTicket[id] = nextTicket++
        return entry
    }

    /** Returns the active entry for [id], or null if it is absent. */
    operator fun get(id: String): AtlasEntry? = entries[id]

    /**
     * Removes the entry with [id] from the active set. Its texels are reclaimed
     * only after [repack]. Returns true if an entry was removed.
     */
    fun remove(id: String): Boolean {
        if (entries.remove(id) == null) return false
        insertionTicket.remove(id)
        removedCount++
        return true
    }

    /** Alias for [remove] used by eviction policies. */
    fun evict(id: String): Boolean = remove(id)

    /**
     * Evicts all entries and frees every page. Counters ([AtlasStats.repackCount],
     * [AtlasStats.removedCount]) are preserved.
     */
    fun clear() {
        entries.clear()
        insertionTicket.clear()
        pages.clear()
    }

    /**
     * Rebuilds every page from the active entries, compacting fragmentation
     * caused by [remove]. Sprites are laid out largest-area first with stable
     * insertion-order tie breaking, which is deterministic across runs. Pages
     * that end up empty are dropped.
     *
     * The active atlas is only replaced if the entire repack succeeds.
     */
    fun repack(): AtlasStats {
        val sorted = entries.values.sortedWith(
            compareByDescending<AtlasEntry> { it.rect.areaPx }
                .thenByDescending { max(it.rect.width, it.rect.height) }
                .thenByDescending { it.rect.width }
                .thenByDescending { it.rect.height }
                .thenBy { insertionTicket[it.id] ?: Long.MAX_VALUE },
        )

        val newPages = ArrayList<SkylinePage>()
        val newEntries = LinkedHashMap<String, AtlasEntry>()
        for (entry in sorted) {
            val width = entry.rect.width
            val height = entry.rect.height
            val paddedW = (width.toLong() + 2L * paddingPx).toInt()
            val paddedH = (height.toLong() + 2L * paddingPx).toInt()
            val placed = place(newPages, paddedW, paddedH)
            val rect = rectFor(placed, width, height)
            newEntries[entry.id] = AtlasEntry(id = entry.id, rect = rect)
        }

        pages.clear()
        pages.addAll(newPages)
        entries.clear()
        entries.putAll(newEntries)
        repackCount++
        return stats()
    }

    /** Snapshot of page count, used area and occupancy ratios. */
    fun stats(): AtlasStats {
        val totalAreaPx = pages.size.toLong() * pageSizePx.toLong() * pageSizePx.toLong()
        var usedAreaPx = 0L
        var allocatedAreaPx = 0L
        for (entry in entries.values) {
            val rect = entry.rect
            usedAreaPx += rect.areaPx
            allocatedAreaPx += (rect.width.toLong() + 2L * paddingPx) *
                (rect.height.toLong() + 2L * paddingPx)
        }
        val occupancyRatio = if (totalAreaPx > 0L) {
            (usedAreaPx.toDouble() / totalAreaPx.toDouble()).toFloat()
        } else {
            0f
        }
        val paddedOccupancyRatio = if (totalAreaPx > 0L) {
            (allocatedAreaPx.toDouble() / totalAreaPx.toDouble()).toFloat()
        } else {
            0f
        }
        return AtlasStats(
            pageCount = pages.size,
            pageSizePx = pageSizePx,
            paddingPx = paddingPx,
            entryCount = entries.size,
            usedAreaPx = usedAreaPx,
            allocatedAreaPx = allocatedAreaPx,
            totalAreaPx = totalAreaPx,
            occupancyRatio = occupancyRatio,
            paddedOccupancyRatio = paddedOccupancyRatio,
            repackCount = repackCount,
            removedCount = removedCount,
        )
    }

    private fun place(
        targetPages: MutableList<SkylinePage>,
        paddedW: Int,
        paddedH: Int,
    ): Placed {
        for (index in targetPages.indices) {
            val placement = targetPages[index].allocate(paddedW, paddedH)
            if (placement != null) {
                return Placed(page = index, x = placement.x, y = placement.y)
            }
        }
        if (targetPages.size >= maxPages) {
            throw IllegalStateException(
                "Atlas page limit reached (${targetPages.size}/$maxPages) while " +
                    "placing ${paddedW - 2 * paddingPx}x${paddedH - 2 * paddingPx} sprite",
            )
        }
        val page = SkylinePage(pageSizePx)
        val placement = page.allocate(paddedW, paddedH)
            ?: throw IllegalStateException(
                "Sprite footprint ${paddedW}x$paddedH does not fit in " +
                    "${pageSizePx}x$pageSizePx atlas page",
            )
        targetPages.add(page)
        return Placed(page = targetPages.lastIndex, x = placement.x, y = placement.y)
    }

    private fun rectFor(placed: Placed, width: Int, height: Int): AtlasRect {
        val contentX = placed.x + paddingPx
        val contentY = placed.y + paddingPx
        val invPage = 1.0 / pageSizePx.toDouble()
        return AtlasRect(
            page = placed.page,
            x = contentX,
            y = contentY,
            width = width,
            height = height,
            u0 = (contentX * invPage).toFloat(),
            v0 = (contentY * invPage).toFloat(),
            u1 = ((contentX + width) * invPage).toFloat(),
            v1 = ((contentY + height) * invPage).toFloat(),
        )
    }

    private data class Placed(val page: Int, val x: Int, val y: Int)

    private companion object {
        fun isPowerOfTwo(value: Int): Boolean = value > 0 && (value and (value - 1)) == 0
    }
}

/**
 * Per-page skyline allocator implementing Best-Short-Side-Fit (BSSF).
 *
 * The skyline is a contiguous partition of `[0, size)` into segments describing
 * the current height profile of occupied texels. A candidate rect is placed at
 * each segment's left edge, raised to the maximum skyline height it spans, and
 * scored by the leftover short side (then long side, height, x). The winning
 * placement is committed by raising the skyline across the rect's span.
 */
private class SkylinePage(private val size: Int) {

    private data class Segment(val x: Int, val y: Int, val width: Int)

    internal data class Placement(val x: Int, val y: Int)

    private var segments: List<Segment> = listOf(Segment(0, 0, size))

    /** Finds the best BSSF placement and commits it, or returns null if none fits. */
    fun allocate(width: Int, height: Int): Placement? {
        if (width <= 0 || height <= 0 || width > size || height > size) return null

        var bestX = -1
        var bestY = -1
        var bestShort = Int.MAX_VALUE
        var bestLong = Int.MAX_VALUE

        for (i in segments.indices) {
            val x = segments[i].x
            val endX = x + width
            if (endX > size) continue

            var y = 0
            var last = i
            var j = i
            while (j < segments.size && segments[j].x < endX) {
                if (segments[j].y > y) y = segments[j].y
                last = j
                j++
            }
            if (y + height > size) continue

            // Width available at elevation y starting at x + width.
            var freeEnd = segments[last].x + segments[last].width
            var m = last + 1
            while (m < segments.size && segments[m].y <= y) {
                freeEnd = segments[m].x + segments[m].width
                m++
            }
            val remainingW = freeEnd - endX
            val remainingH = size - (y + height)
            val shortSide = min(remainingW, remainingH)
            val longSide = max(remainingW, remainingH)

            val better = shortSide < bestShort ||
                (shortSide == bestShort && (
                    longSide < bestLong ||
                        (longSide == bestLong && (
                            y < bestY ||
                                (y == bestY && x < bestX)
                            ))
                    ))
            if (better) {
                bestX = x
                bestY = y
                bestShort = shortSide
                bestLong = longSide
            }
        }

        if (bestX < 0) return null
        commit(bestX, bestY, width, height)
        return Placement(bestX, bestY)
    }

    private fun commit(x: Int, y: Int, width: Int, height: Int) {
        val endX = x + width
        val top = y + height
        val raw = ArrayList<Segment>(segments.size + 2)
        for (segment in segments) {
            val segEnd = segment.x + segment.width
            when {
                segEnd <= x || segment.x >= endX -> raw.add(segment)
                else -> {
                    if (segment.x < x) {
                        raw.add(Segment(segment.x, segment.y, x - segment.x))
                    }
                    if (segEnd > endX) {
                        raw.add(Segment(endX, segment.y, segEnd - endX))
                    }
                }
            }
        }
        raw.add(Segment(x, top, width))
        raw.sortBy { it.x }

        val merged = ArrayList<Segment>(raw.size)
        for (segment in raw) {
            if (segment.width <= 0) continue
            val previous = merged.lastOrNull()
            if (previous != null &&
                previous.x + previous.width == segment.x &&
                previous.y == segment.y
            ) {
                merged[merged.lastIndex] =
                    Segment(previous.x, previous.y, previous.width + segment.width)
            } else {
                merged.add(segment)
            }
        }
        segments = merged
    }
}
