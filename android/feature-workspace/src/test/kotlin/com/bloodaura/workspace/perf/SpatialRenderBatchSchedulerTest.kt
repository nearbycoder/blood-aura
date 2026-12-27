package com.bloodaura.workspace.perf

import com.bloodaura.core.protocol.AuraJson
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SpatialRenderBatchSchedulerTest {

    private val frame = SpatialRenderBatchScheduler.FRAME_WINDOW_NANOS

    // ── Coalescing 500 drag events into one commit ───────────────────────────

    @Test
    fun fiveHundredRapidDragEventsInOneFrameCoalesceIntoOneCommit() {
        val scheduler = SpatialRenderBatchScheduler()

        // 500 drag samples spread across 8 ms (< one 8.33 ms frame window).
        val stepNanos = 16_000L
        for (i in 0 until 500) {
            scheduler.submitPose(
                windowId = "drag-window",
                focused = true,
                nowNanos = i * stepNanos,
            )
        }

        assertEquals(1, scheduler.pendingWindowCount)
        assertEquals(SpatialRenderBatchScheduler.DIRTY_POSE, scheduler.pendingDirtyMask("drag-window"))

        val batch = scheduler.flush(nowNanos = 8_000_000L)

        assertEquals(1, batch.commits.size)
        assertEquals(1, batch.commits.count { it.windowId == "drag-window" })
        val commit = batch.commits.single()
        assertEquals("drag-window", commit.windowId)
        assertEquals(SpatialRenderBatchScheduler.DIRTY_POSE, commit.dirtyMask)
        assertTrue(commit.focused)
        assertFalse(commit.pinned)
        assertTrue(commit.isPriority)
        assertEquals(500, commit.mutationCount)
        assertEquals(0L, commit.firstSubmittedNanos)
        assertEquals(499L * stepNanos, commit.lastSubmittedNanos)
        assertEquals(1L, batch.frameId)
        assertEquals(0, batch.uploadsUsed)
        assertEquals(0, batch.deferredUploads)
        assertFalse(batch.isEmpty)

        val stats = scheduler.stats()
        assertEquals(500L, stats.mutationsSubmitted)
        assertEquals(499L, stats.mutationsCoalesced)
        assertEquals(499f / 500f, stats.coalesceRatio, 1e-6f)
        assertEquals(1L, stats.framesCommitted)
        assertEquals(0L, stats.deferredUploads)

        // The window is no longer dirty after commit.
        assertEquals(0, scheduler.pendingDirtyMask("drag-window"))
        assertEquals(0, scheduler.pendingWindowCount)
    }

    @Test
    fun separateFlushWindowsProduceOneCommitPerWindowPerFrame() {
        val scheduler = SpatialRenderBatchScheduler()

        repeat(50) { i ->
            scheduler.submitPose("w1", nowNanos = i * 100_000L)
        }
        val first = scheduler.flush(nowNanos = frame)
        assertEquals(1, first.commits.size)
        assertEquals(50, first.commits.single().mutationCount)

        repeat(50) { i ->
            scheduler.submitPose("w1", nowNanos = frame + i * 100_000L)
        }
        val second = scheduler.flush(nowNanos = frame * 2)
        assertEquals(1, second.commits.size)
        assertEquals(50, second.commits.single().mutationCount)
        assertEquals(2L, second.frameId)

        val stats = scheduler.stats()
        assertEquals(100L, stats.mutationsSubmitted)
        assertEquals(98L, stats.mutationsCoalesced)
        assertEquals(0.98f, stats.coalesceRatio, 1e-6f)
        assertEquals(2L, stats.framesCommitted)
    }

    // ── Dirty bitmask unioning ───────────────────────────────────────────────

    @Test
    fun dirtyFlagsAreDistinctBitsAndUnionAcrossEveryMutationKind() {
        val flags = listOf(
            SpatialRenderBatchScheduler.DIRTY_POSE,
            SpatialRenderBatchScheduler.DIRTY_SIZE,
            SpatialRenderBatchScheduler.DIRTY_CURVE,
            SpatialRenderBatchScheduler.DIRTY_OPACITY,
            SpatialRenderBatchScheduler.DIRTY_ZORDER,
            SpatialRenderBatchScheduler.DIRTY_CONTENT,
        )
        assertEquals(flags.size, flags.toSet().size)
        assertTrue(flags.all { it > 0 && (it and (it - 1)) == 0 })
        assertEquals(flags.reduce { acc, flag -> acc or flag }, SpatialRenderBatchScheduler.DIRTY_ALL)

        val scheduler = SpatialRenderBatchScheduler()
        scheduler.submitPose("pane", nowNanos = 0)
        scheduler.submitResize("pane", nowNanos = 1)
        scheduler.submitCurve("pane", nowNanos = 2)
        scheduler.submitOpacity("pane", nowNanos = 3)
        scheduler.submitZOrder("pane", nowNanos = 4)
        scheduler.submitContent("pane", nowNanos = 5)

        assertEquals(SpatialRenderBatchScheduler.DIRTY_ALL, scheduler.pendingDirtyMask("pane"))

        val batch = scheduler.flush(nowNanos = 6_000L)
        val commit = batch.commits.single()
        assertEquals(SpatialRenderBatchScheduler.DIRTY_ALL, commit.dirtyMask)
        assertEquals(6, commit.mutationCount)
        assertTrue(commit.hasContentUpload)
        assertTrue(commit.isDirty(SpatialRenderBatchScheduler.DIRTY_POSE))
        assertTrue(commit.isDirty(SpatialRenderBatchScheduler.DIRTY_SIZE))
        assertTrue(commit.isDirty(SpatialRenderBatchScheduler.DIRTY_CURVE))
        assertTrue(commit.isDirty(SpatialRenderBatchScheduler.DIRTY_OPACITY))
        assertTrue(commit.isDirty(SpatialRenderBatchScheduler.DIRTY_ZORDER))
        assertTrue(commit.isDirty(SpatialRenderBatchScheduler.DIRTY_CONTENT))
        assertTrue(commit.isDirty(SpatialRenderBatchScheduler.DIRTY_SIZE or SpatialRenderBatchScheduler.DIRTY_ZORDER))
        assertFalse(commit.isDirty(0))

        val stats = scheduler.stats()
        assertEquals(6L, stats.mutationsSubmitted)
        assertEquals(5L, stats.mutationsCoalesced)
        assertEquals(5f / 6f, stats.coalesceRatio, 1e-6f)
    }

    @Test
    fun combinedDirtyMaskIsDeduplicatedPerWindowId() {
        val scheduler = SpatialRenderBatchScheduler()
        val lightMask =
            SpatialRenderBatchScheduler.DIRTY_POSE or
                SpatialRenderBatchScheduler.DIRTY_CURVE or
                SpatialRenderBatchScheduler.DIRTY_OPACITY or
                SpatialRenderBatchScheduler.DIRTY_SIZE or
                SpatialRenderBatchScheduler.DIRTY_ZORDER

        scheduler.submitMutation("a", SpatialRenderBatchScheduler.DIRTY_CURVE, nowNanos = 0)
        scheduler.submitMutation("b", SpatialRenderBatchScheduler.DIRTY_OPACITY, nowNanos = 1)
        scheduler.submitMutation("a", SpatialRenderBatchScheduler.DIRTY_POSE, nowNanos = 2)
        scheduler.submitMutation("b", SpatialRenderBatchScheduler.DIRTY_SIZE, nowNanos = 3)
        scheduler.submitMutation("c", lightMask, nowNanos = 4)
        scheduler.submitMutation("a", SpatialRenderBatchScheduler.DIRTY_CURVE, nowNanos = 5)

        val batch = scheduler.flush(nowNanos = frame)
        assertEquals(3, batch.commits.size)
        assertEquals(listOf("a", "b", "c"), batch.windowIds)
        assertEquals(batch.windowIds.size, batch.windowIds.toSet().size)
        assertEquals(
            SpatialRenderBatchScheduler.DIRTY_POSE or SpatialRenderBatchScheduler.DIRTY_CURVE,
            batch.commitFor("a")!!.dirtyMask,
        )
        assertEquals(
            SpatialRenderBatchScheduler.DIRTY_OPACITY or SpatialRenderBatchScheduler.DIRTY_SIZE,
            batch.commitFor("b")!!.dirtyMask,
        )
        assertEquals(lightMask, batch.commitFor("c")!!.dirtyMask)
        assertFalse(batch.commitFor("c")!!.hasContentUpload)
        assertEquals(3, batch.commitFor("a")!!.mutationCount)
        assertEquals(2, batch.commitFor("b")!!.mutationCount)
        assertEquals(1, batch.commitFor("c")!!.mutationCount)
        assertEquals(0, batch.uploadsUsed)
        assertEquals(0, batch.deferredUploads)

        val stats = scheduler.stats()
        assertEquals(6L, stats.mutationsSubmitted)
        assertEquals(3L, stats.mutationsCoalesced)
        assertEquals(0.5f, stats.coalesceRatio, 0f)
    }

    @Test
    fun submitSizeAliasMatchesSubmitResize() {
        val scheduler = SpatialRenderBatchScheduler()
        scheduler.submitSize("w", nowNanos = 0)
        assertEquals(SpatialRenderBatchScheduler.DIRTY_SIZE, scheduler.pendingDirtyMask("w"))
        scheduler.submitMutation("w", SpatialRenderBatchScheduler.DIRTY_OPACITY, nowNanos = 1)
        val commit = scheduler.flush(nowNanos = frame).commits.single()
        assertEquals(
            SpatialRenderBatchScheduler.DIRTY_SIZE or SpatialRenderBatchScheduler.DIRTY_OPACITY,
            commit.dirtyMask,
        )
    }

    // ── Deferred heavy content uploads ───────────────────────────────────────

    @Test
    fun spawningTenWindowsSpreadsHeavyContentUploadsAcrossFrames() {
        val scheduler = SpatialRenderBatchScheduler(maxContentUploadsPerFrame = 2)

        // Ten windows spawn in one frame window, each needing content + pose.
        (0 until 10).forEach { i ->
            scheduler.submitMutation(
                windowId = "spawn-$i",
                dirtyMask = SpatialRenderBatchScheduler.DIRTY_CONTENT or
                    SpatialRenderBatchScheduler.DIRTY_POSE,
                nowNanos = i * 1_000L,
            )
        }
        // A light pose-only update must not be blocked by the upload cap.
        scheduler.submitPose("light", nowNanos = 20_000L)

        val first = scheduler.flush(nowNanos = frame)
        assertEquals(2, first.commits.count { it.hasContentUpload })
        assertEquals(2, first.uploadsUsed)
        assertEquals(8, first.deferredUploads)
        assertNotNull(first.commitFor("light"))
        assertEquals(3, first.commits.size)
        assertEquals(
            listOf("spawn-0", "spawn-1"),
            first.commits.filter { it.hasContentUpload }.map { it.windowId },
        )
        assertNull(first.commitFor("spawn-2"))
        assertEquals(8, scheduler.pendingWindowCount)
        // Deferred windows keep every dirty bit until committed.
        assertEquals(
            SpatialRenderBatchScheduler.DIRTY_CONTENT or SpatialRenderBatchScheduler.DIRTY_POSE,
            scheduler.pendingDirtyMask("spawn-2"),
        )
        assertEquals(1L, first.frameId)

        val committedSpawns = mutableSetOf("spawn-0", "spawn-1")
        var deferredTotal = first.deferredUploads
        var expectedDeferredThisFrame = 6

        // 8 remaining uploads at 2/frame -> 4 more frames.
        for (frameNumber in 2..5) {
            val batch = scheduler.flush(nowNanos = frame * frameNumber)
            assertEquals(2, batch.commits.size)
            assertEquals(2, batch.commits.count { it.hasContentUpload })
            assertEquals(2, batch.uploadsUsed)
            assertEquals(expectedDeferredThisFrame, batch.deferredUploads)
            assertEquals(frameNumber.toLong(), batch.frameId)
            committedSpawns += batch.windowIds
            deferredTotal += batch.deferredUploads
            expectedDeferredThisFrame -= 2
        }

        assertEquals(expectedSpawnIds(), committedSpawns)
        assertEquals(20, deferredTotal) // 8 + 6 + 4 + 2 deferral decisions.
        assertEquals(0, scheduler.pendingWindowCount)
        assertEquals(0, scheduler.pendingDirtyMask("spawn-9"))

        val stats = scheduler.stats()
        assertEquals(11L, stats.mutationsSubmitted)
        assertEquals(0L, stats.mutationsCoalesced)
        assertEquals(0f, stats.coalesceRatio, 0f)
        assertEquals(5L, stats.framesCommitted)
        assertEquals(20L, stats.deferredUploads)

        val empty = scheduler.flush(nowNanos = frame * 6)
        assertTrue(empty.isEmpty)
        assertEquals(5L, scheduler.stats().framesCommitted)
        assertEquals(20L, scheduler.stats().deferredUploads)
    }

    @Test
    fun deferredWindowKeepsCoalescingNewMutationsAndKeepsPriority() {
        val scheduler = SpatialRenderBatchScheduler(maxContentUploadsPerFrame = 1)

        scheduler.submitMutation(
            "a",
            SpatialRenderBatchScheduler.DIRTY_CONTENT or SpatialRenderBatchScheduler.DIRTY_POSE,
            nowNanos = 0,
        )
        scheduler.submitMutation(
            "b",
            SpatialRenderBatchScheduler.DIRTY_CONTENT or SpatialRenderBatchScheduler.DIRTY_POSE,
            nowNanos = 1,
        )

        val first = scheduler.flush(nowNanos = frame)
        assertEquals(listOf("a"), first.windowIds)
        assertEquals(1, first.deferredUploads)
        assertEquals(
            SpatialRenderBatchScheduler.DIRTY_CONTENT or SpatialRenderBatchScheduler.DIRTY_POSE,
            scheduler.pendingDirtyMask("b"),
        )

        // Next frame: new pose + opacity mutations arrive for the deferred
        // window and it becomes pinned. They merge into the same pending entry.
        val union = scheduler.submitMutation(
            windowId = "b",
            dirtyMask = SpatialRenderBatchScheduler.DIRTY_POSE or SpatialRenderBatchScheduler.DIRTY_OPACITY,
            pinned = true,
            nowNanos = frame + 500L,
        )
        val expectedMask =
            SpatialRenderBatchScheduler.DIRTY_CONTENT or
                SpatialRenderBatchScheduler.DIRTY_POSE or
                SpatialRenderBatchScheduler.DIRTY_OPACITY
        assertEquals(expectedMask, union)
        assertEquals(expectedMask, scheduler.pendingDirtyMask("b"))

        // A background window is also pending; pinned "b" commits first.
        scheduler.submitPose("bg", nowNanos = frame + 600L)
        val second = scheduler.flush(nowNanos = frame * 2)
        assertEquals("b", second.commits.first().windowId)
        val b = second.commitFor("b")!!
        assertEquals(expectedMask, b.dirtyMask)
        assertEquals(2, b.mutationCount)
        assertTrue(b.pinned)
        assertTrue(b.isPriority)
        assertEquals(1L, b.firstSubmittedNanos)
        assertEquals(2L * frame + 500L, b.lastSubmittedNanos)
        assertEquals(1, second.uploadsUsed)
        assertEquals(0, second.deferredUploads)
        assertNotNull(second.commitFor("bg"))

        val stats = scheduler.stats()
        assertEquals(4L, stats.mutationsSubmitted)
        assertEquals(1L, stats.mutationsCoalesced)
        assertEquals(0.25f, stats.coalesceRatio, 0f)
        assertEquals(2L, stats.framesCommitted)
        assertEquals(1L, stats.deferredUploads)
    }

    @Test
    fun zeroUploadCapDefersAllContentButStillCommitsLightMutations() {
        val scheduler = SpatialRenderBatchScheduler(maxContentUploadsPerFrame = 0)

        scheduler.submitContent("heavy", nowNanos = 0)
        scheduler.submitPose("light", nowNanos = 1)

        val first = scheduler.flush(nowNanos = frame)
        assertEquals(1, first.commits.size)
        assertEquals("light", first.commits.single().windowId)
        assertEquals(0, first.uploadsUsed)
        assertEquals(1, first.deferredUploads)
        assertEquals(1, scheduler.pendingWindowCount)
        assertEquals(SpatialRenderBatchScheduler.DIRTY_CONTENT, scheduler.pendingDirtyMask("heavy"))

        val second = scheduler.flush(nowNanos = frame * 2)
        assertTrue(second.isEmpty)
        assertEquals(1, second.deferredUploads)
        assertEquals(1L, scheduler.stats().framesCommitted)
        assertEquals(2L, scheduler.stats().deferredUploads)
    }

    // ── Focused / pinned priority ────────────────────────────────────────────

    @Test
    fun focusedWindowJumpsAheadOfBackgroundWindowsForUploadSlot() {
        val scheduler = SpatialRenderBatchScheduler(maxContentUploadsPerFrame = 1)

        scheduler.submitContent("bg-0", nowNanos = 0)
        scheduler.submitContent("bg-1", nowNanos = 1)
        scheduler.submitContent("bg-2", nowNanos = 2)
        scheduler.submitContent("focus", focused = true, nowNanos = 3)

        val first = scheduler.flush(nowNanos = frame)
        assertEquals(1, first.commits.size)
        val commit = first.commits.single()
        assertEquals("focus", commit.windowId)
        assertTrue(commit.focused)
        assertTrue(commit.isPriority)
        assertTrue(commit.hasContentUpload)
        assertEquals(1, first.uploadsUsed)
        assertEquals(3, first.deferredUploads)
        assertEquals(3, scheduler.pendingWindowCount)

        // Remaining background windows drain in submission order.
        val second = scheduler.flush(nowNanos = frame * 2)
        assertEquals(listOf("bg-0"), second.windowIds)
        val third = scheduler.flush(nowNanos = frame * 3)
        assertEquals(listOf("bg-1"), third.windowIds)
        val fourth = scheduler.flush(nowNanos = frame * 4)
        assertEquals(listOf("bg-2"), fourth.windowIds)
        assertEquals(0, fourth.deferredUploads)
    }

    @Test
    fun pinnedWindowAlsoTakesPriorityAndIsOrderedBeforeBackground() {
        val scheduler = SpatialRenderBatchScheduler(maxContentUploadsPerFrame = 2)

        scheduler.submitContent("bg-0", nowNanos = 0)
        scheduler.submitContent("bg-1", nowNanos = 1)
        scheduler.submitContent("pin", pinned = true, nowNanos = 2)
        scheduler.submitContent("focus", focused = true, nowNanos = 3)

        val batch = scheduler.flush(nowNanos = frame)
        // Pin and focus own both upload slots; background uploads are deferred.
        assertEquals(listOf("pin", "focus"), batch.windowIds)
        assertTrue(batch.commits[0].pinned)
        assertFalse(batch.commits[0].focused)
        assertTrue(batch.commits[1].focused)
        assertEquals(2, batch.uploadsUsed)
        assertEquals(2, batch.deferredUploads)
        assertEquals(2, scheduler.pendingWindowCount)

        val next = scheduler.flush(nowNanos = frame * 2)
        assertEquals(listOf("bg-0", "bg-1"), next.windowIds)
        assertEquals(2, next.uploadsUsed)
        assertEquals(0, next.deferredUploads)
    }

    @Test
    fun flushPriorityCommitsOnlyFocusedAndPinnedWindows() {
        val scheduler = SpatialRenderBatchScheduler()
        val base = 1_000_000L

        scheduler.submitPose("bg", nowNanos = base)
        scheduler.submitMutation(
            "pin",
            SpatialRenderBatchScheduler.DIRTY_POSE or SpatialRenderBatchScheduler.DIRTY_ZORDER,
            pinned = true,
            nowNanos = base + 1,
        )
        scheduler.submitMutation(
            "focus",
            SpatialRenderBatchScheduler.DIRTY_POSE or SpatialRenderBatchScheduler.DIRTY_ZORDER,
            focused = true,
            nowNanos = base + 2,
        )

        val priority = scheduler.flushPriority(nowNanos = base + frame)
        assertEquals(listOf("pin", "focus"), priority.windowIds)
        assertEquals(1L, priority.frameId)
        assertEquals(2, priority.commits.size)
        assertTrue(priority.commits.all { it.isPriority })
        assertTrue(priority.commits.all { it.isDirty(SpatialRenderBatchScheduler.DIRTY_ZORDER) })
        assertEquals(1, scheduler.pendingWindowCount)
        assertEquals(SpatialRenderBatchScheduler.DIRTY_POSE, scheduler.pendingDirtyMask("bg"))
        assertEquals(1L, scheduler.stats().framesCommitted)

        // A second priority flush with nothing prioritized is a no-op.
        val nothing = scheduler.flushPriority(nowNanos = base + frame * 2)
        assertTrue(nothing.isEmpty)
        assertEquals(1, scheduler.pendingWindowCount)
        assertEquals(1L, scheduler.stats().framesCommitted)

        val rest = scheduler.flush(nowNanos = base + frame * 3)
        assertEquals(listOf("bg"), rest.windowIds)
        assertEquals(base, rest.commits.single().firstSubmittedNanos)
        assertEquals(0, scheduler.pendingWindowCount)
        assertEquals(2L, scheduler.stats().framesCommitted)
        assertEquals(3L, scheduler.stats().mutationsSubmitted)
    }

    @Test
    fun flushPriorityRespectsContentUploadCap() {
        val scheduler = SpatialRenderBatchScheduler(maxContentUploadsPerFrame = 1)

        scheduler.submitContent("bg", nowNanos = 0)
        scheduler.submitContent("focus-a", focused = true, nowNanos = 1)
        scheduler.submitContent("focus-b", focused = true, nowNanos = 2)

        val priority = scheduler.flushPriority(nowNanos = frame)
        assertEquals(listOf("focus-a"), priority.windowIds)
        assertEquals(1, priority.uploadsUsed)
        assertEquals(1, priority.deferredUploads)
        // Background and the second focused window stay pending.
        assertEquals(2, scheduler.pendingWindowCount)
        assertEquals(SpatialRenderBatchScheduler.DIRTY_CONTENT, scheduler.pendingDirtyMask("focus-b"))

        // Second focused window takes the single slot; background stays queued.
        val second = scheduler.flush(nowNanos = frame * 2)
        assertEquals(listOf("focus-b"), second.windowIds)
        assertEquals(1, second.uploadsUsed)
        assertEquals(1, second.deferredUploads)
        assertEquals(1, scheduler.pendingWindowCount)

        val third = scheduler.flush(nowNanos = frame * 3)
        assertEquals(listOf("bg"), third.windowIds)
        assertEquals(1, third.uploadsUsed)
        assertEquals(0, third.deferredUploads)
        assertEquals(0, scheduler.pendingWindowCount)
    }

    // ── Frame window timing ──────────────────────────────────────────────────

    @Test
    fun frameWindowConstantsMatch120HzAndFlushIfDueHonorsWindow() {
        assertEquals(120, SpatialRenderBatchScheduler.TARGET_REFRESH_HZ)
        assertEquals(8_333_000L, SpatialRenderBatchScheduler.FRAME_WINDOW_NANOS)
        assertEquals(2, SpatialRenderBatchScheduler.DEFAULT_MAX_CONTENT_UPLOADS_PER_FRAME)

        val scheduler = SpatialRenderBatchScheduler()
        assertEquals(frame, scheduler.frameWindowNanos)
        assertEquals(2, scheduler.maxContentUploadsPerFrame)

        val base = 5_000_000_000L
        assertFalse(scheduler.shouldFlush(base))
        assertNull(scheduler.flushIfDue(base))

        scheduler.submitPose("w", nowNanos = base)
        assertEquals(base, scheduler.currentFrameStartNanos)
        assertFalse(scheduler.shouldFlush(base))
        assertFalse(scheduler.shouldFlush(base + frame - 1))
        assertTrue(scheduler.shouldFlush(base + frame))
        assertNull(scheduler.flushIfDue(base + frame - 1))

        val batch = scheduler.flushIfDue(base + frame)
        assertNotNull(batch)
        assertEquals(listOf("w"), batch!!.windowIds)
        assertEquals(base + frame, batch.flushedAtNanos)
        assertEquals(1L, batch.frameId)
        assertNull(scheduler.currentFrameStartNanos)

        // No pending work -> no further flush even after more frames elapse.
        assertNull(scheduler.flushIfDue(base + frame * 10))
        assertEquals(1L, scheduler.stats().framesCommitted)
    }

    @Test
    fun customFrameWindowIsHonored() {
        val scheduler = SpatialRenderBatchScheduler(frameWindowNanos = 16_666_000L)
        scheduler.submitPose("w", nowNanos = 0)
        assertFalse(scheduler.shouldFlush(8_333_000L))
        assertTrue(scheduler.shouldFlush(16_666_000L))
    }

    // ── Stats accuracy, reset, serialization ─────────────────────────────────

    @Test
    fun statsStartAtZeroAndEmptyFlushesDoNotCount() {
        val scheduler = SpatialRenderBatchScheduler()
        val initial = scheduler.stats()
        assertEquals(0L, initial.mutationsSubmitted)
        assertEquals(0L, initial.mutationsCoalesced)
        assertEquals(0f, initial.coalesceRatio, 0f)
        assertEquals(0L, initial.framesCommitted)
        assertEquals(0L, initial.deferredUploads)

        val empty = scheduler.flush(nowNanos = frame)
        assertTrue(empty.isEmpty)
        assertEquals(0L, empty.frameId)
        assertEquals(initial, scheduler.stats())
    }

    @Test
    fun statsTrackCoalescingAcrossMixedWindowsAndFrames() {
        val scheduler = SpatialRenderBatchScheduler(maxContentUploadsPerFrame = 2)

        // Frame 1: w1 gets 4 mutations, w2 gets 2, w3 gets 1 => 7 submitted, 4 coalesced.
        scheduler.submitPose("w1", nowNanos = 0)
        scheduler.submitPose("w1", nowNanos = 1)
        scheduler.submitCurve("w1", nowNanos = 2)
        scheduler.submitOpacity("w1", nowNanos = 3)
        scheduler.submitPose("w2", nowNanos = 4)
        scheduler.submitSize("w2", nowNanos = 5)
        scheduler.submitZOrder("w3", nowNanos = 6)
        val batch1 = scheduler.flush(nowNanos = frame)
        assertEquals(3, batch1.commits.size)

        var stats = scheduler.stats()
        assertEquals(7L, stats.mutationsSubmitted)
        assertEquals(4L, stats.mutationsCoalesced)
        assertEquals(4f / 7f, stats.coalesceRatio, 1e-6f)
        assertEquals(1L, stats.framesCommitted)
        assertEquals(0L, stats.deferredUploads)

        // Frame 2: a single mutation, no coalescing, one content upload.
        scheduler.submitContent("w4", nowNanos = frame + 1)
        val batch2 = scheduler.flush(nowNanos = frame * 2)
        assertTrue(batch2.commitFor("w4")!!.hasContentUpload)

        stats = scheduler.stats()
        assertEquals(8L, stats.mutationsSubmitted)
        assertEquals(4L, stats.mutationsCoalesced)
        assertEquals(0.5f, stats.coalesceRatio, 0f)
        assertEquals(2L, stats.framesCommitted)
        assertEquals(0L, stats.deferredUploads)

        // Frame 3: three content windows with cap 2 => one deferred, one frame.
        scheduler.submitContent("c1", nowNanos = frame * 2 + 1)
        scheduler.submitContent("c2", nowNanos = frame * 2 + 2)
        scheduler.submitContent("c3", nowNanos = frame * 2 + 3)
        val batch3 = scheduler.flush(nowNanos = frame * 3)
        assertEquals(2, batch3.commits.size)
        assertEquals(1, batch3.deferredUploads)

        stats = scheduler.stats()
        assertEquals(11L, stats.mutationsSubmitted)
        assertEquals(4L, stats.mutationsCoalesced)
        assertEquals(3L, stats.framesCommitted)
        assertEquals(1L, stats.deferredUploads)

        val batch4 = scheduler.flush(nowNanos = frame * 4)
        assertEquals(listOf("c3"), batch4.windowIds)
        assertEquals(0, batch4.deferredUploads)
        stats = scheduler.stats()
        assertEquals(4L, stats.framesCommitted)
        assertEquals(1L, stats.deferredUploads)
    }

    @Test
    fun resetDropsPendingWorkAndClearsCounters() {
        val scheduler = SpatialRenderBatchScheduler(maxContentUploadsPerFrame = 1)
        scheduler.submitContent("a", nowNanos = 0)
        scheduler.submitContent("b", nowNanos = 1)
        scheduler.flush(nowNanos = frame)
        assertTrue(scheduler.stats().framesCommitted == 1L)
        assertTrue(scheduler.stats().deferredUploads == 1L)

        scheduler.reset()
        assertEquals(0, scheduler.pendingWindowCount)
        assertNull(scheduler.currentFrameStartNanos)
        assertEquals(
            RenderBatchStats(
                mutationsSubmitted = 0L,
                mutationsCoalesced = 0L,
                coalesceRatio = 0f,
                framesCommitted = 0L,
                deferredUploads = 0L,
            ),
            scheduler.stats(),
        )
        assertTrue(scheduler.flush(nowNanos = frame * 2).isEmpty)
    }

    @Test
    fun renderBatchStatsRoundTripsThroughSerialization() {
        val scheduler = SpatialRenderBatchScheduler()
        scheduler.submitPose("w", nowNanos = 0)
        scheduler.submitPose("w", nowNanos = 1)
        scheduler.flush(nowNanos = frame)
        val stats = scheduler.stats()
        assertEquals(0.5f, stats.coalesceRatio, 0f)

        val json = AuraJson.state.encodeToString(stats)
        assertTrue(json.contains("\"mutationsSubmitted\":2"))
        assertTrue(json.contains("\"mutationsCoalesced\":1"))
        assertTrue(json.contains("\"coalesceRatio\":0.5"))
        assertTrue(json.contains("\"framesCommitted\":1"))
        assertTrue(json.contains("\"deferredUploads\":0"))

        val decoded = AuraJson.state.decodeFromString<RenderBatchStats>(json)
        assertEquals(stats, decoded)
    }

    // ── Validation ───────────────────────────────────────────────────────────

    @Test
    fun invalidArgumentsAreRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            SpatialRenderBatchScheduler(maxContentUploadsPerFrame = -1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            SpatialRenderBatchScheduler(frameWindowNanos = 0L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            SpatialRenderBatchScheduler(frameWindowNanos = -8_333_000L)
        }

        val scheduler = SpatialRenderBatchScheduler()
        assertThrows(IllegalArgumentException::class.java) {
            scheduler.submitMutation(" ", SpatialRenderBatchScheduler.DIRTY_POSE)
        }
        assertThrows(IllegalArgumentException::class.java) {
            scheduler.submitMutation("w", 0)
        }
    }

    private fun expectedSpawnIds(): Set<String> = (0 until 10).map { "spawn-$it" }.toSet()
}
