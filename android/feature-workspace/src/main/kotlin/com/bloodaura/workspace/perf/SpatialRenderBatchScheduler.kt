package com.bloodaura.workspace.perf

import kotlinx.serialization.Serializable

/**
 * One deduplicated commit for a single spatial window.
 *
 * [dirtyMask] is the bitwise union of every dirty flag submitted for
 * [windowId] since the previous commit, so a renderer can upload exactly the
 * channels that changed instead of re-uploading the whole pane.
 */
data class WindowCommit(
    val windowId: String,
    val dirtyMask: Int,
    val focused: Boolean,
    val pinned: Boolean,
    val mutationCount: Int,
    val firstSubmittedNanos: Long,
    val lastSubmittedNanos: Long,
) {
    /** Focused and pinned windows are flushed ahead of background windows. */
    val isPriority: Boolean get() = focused || pinned

    /** True when this commit carries a heavy content-texture upload. */
    val hasContentUpload: Boolean
        get() = (dirtyMask and SpatialRenderBatchScheduler.DIRTY_CONTENT) != 0

    /** True when any of the bits in [flags] is set in [dirtyMask]. */
    fun isDirty(flags: Int): Boolean = (dirtyMask and flags) != 0
}

/**
 * The result of committing one 120 Hz frame window.
 *
 * [commits] holds at most one [WindowCommit] per window id, ordered with
 * focused/pinned windows first and then in submission order. Windows whose
 * heavy content upload did not fit under
 * [SpatialRenderBatchScheduler.maxContentUploadsPerFrame] are not present;
 * they stay queued for the next frame and are reflected in [deferredUploads].
 */
data class RenderCommitBatch(
    val frameId: Long,
    val commits: List<WindowCommit>,
    val uploadsUsed: Int,
    val deferredUploads: Int,
    val flushedAtNanos: Long,
) {
    val isEmpty: Boolean get() = commits.isEmpty()

    val windowIds: List<String> get() = commits.map { it.windowId }

    fun commitFor(windowId: String): WindowCommit? =
        commits.firstOrNull { it.windowId == windowId }

    companion object {
        fun empty(frameId: Long, nowNanos: Long): RenderCommitBatch = RenderCommitBatch(
            frameId = frameId,
            commits = emptyList(),
            uploadsUsed = 0,
            deferredUploads = 0,
            flushedAtNanos = nowNanos,
        )
    }
}

/**
 * Lifetime counters for [SpatialRenderBatchScheduler], safe to persist or
 * surface in perf HUDs.
 *
 * [coalesceRatio] is `mutationsCoalesced / mutationsSubmitted` (0 when no
 * mutations have been submitted). [deferredUploads] counts every deferred
 * content-upload decision, so a window deferred across several frames
 * contributes once per frame until its upload is committed.
 */
@Serializable
data class RenderBatchStats(
    val mutationsSubmitted: Long,
    val mutationsCoalesced: Long,
    val coalesceRatio: Float,
    val framesCommitted: Long,
    val deferredUploads: Long,
)

/**
 * 120 Hz frame-batch scheduler for high-frequency spatial pane mutations.
 *
 * Spatial UI drags, curvature scrubs, opacity fades, resizes and focus/z-order
 * changes can arrive many times between two display vsyncs. Instead of
 * issuing one render commit per event, callers call [submitMutation] (or one
 * of the typed helpers) for every event and [flush] once per 8.33 ms
 * (120 Hz) frame window. All mutations for the same window within a frame are
 * folded into a single [WindowCommit] whose [WindowCommit.dirtyMask] is the
 * union of the submitted flags, and each window appears at most once per
 * batch.
 *
 * Two safeguards keep bursts of 10+ freshly spawned windows from dropping
 * frames:
 *  - Focused and pinned windows are ordered first in every flush (and can be
 *    committed on their own with [flushPriority]).
 *  - At most [maxContentUploadsPerFrame] windows may carry a
 *    [DIRTY_CONTENT] upload in one flush. Any remaining content uploads stay
 *    queued (keeping their other dirty bits too) and are spread across the
 *    following frames; light pose/size/opacity commits are still emitted.
 *
 * All members are synchronized, so UI input and render threads can share a
 * scheduler safely. Time is supplied as monotonic nanoseconds (matching
 * `Choreographer` / `System.nanoTime()`), defaulting to [clock].
 */
class SpatialRenderBatchScheduler(
    val maxContentUploadsPerFrame: Int = DEFAULT_MAX_CONTENT_UPLOADS_PER_FRAME,
    val frameWindowNanos: Long = FRAME_WINDOW_NANOS,
    private val clock: () -> Long = { System.nanoTime() },
) {
    init {
        require(maxContentUploadsPerFrame >= 0) {
            "maxContentUploadsPerFrame must be >= 0, was $maxContentUploadsPerFrame"
        }
        require(frameWindowNanos > 0L) {
            "frameWindowNanos must be > 0, was $frameWindowNanos"
        }
    }

    private data class PendingMutation(
        val windowId: String,
        var dirtyMask: Int,
        var focused: Boolean,
        var pinned: Boolean,
        var mutationCount: Int,
        val firstSubmittedNanos: Long,
        var lastSubmittedNanos: Long,
    )

    private val pending = LinkedHashMap<String, PendingMutation>()

    private var frameStartNanos: Long? = null

    private var mutationsSubmitted: Long = 0L
    private var mutationsCoalesced: Long = 0L
    private var framesCommitted: Long = 0L
    private var deferredUploads: Long = 0L

    /** Number of windows with unflushed mutations, including deferred uploads. */
    val pendingWindowCount: Int
        get() = synchronized(this) { pending.size }

    /** Start timestamp of the currently accumulating frame window, if any. */
    val currentFrameStartNanos: Long?
        get() = synchronized(this) { frameStartNanos }

    /**
     * Queues one mutation for [windowId] in the current frame window.
     *
     * Repeated calls for the same window OR their [dirtyMask] values together,
     * keep the maximum priority flags seen in the window, and bump the
     * commit's mutation count. The first mutation of a window creates a
     * pending entry; every later one increments `mutationsCoalesced`.
     *
     * @return the unioned pending dirty mask for [windowId].
     */
    @Synchronized
    fun submitMutation(
        windowId: String,
        dirtyMask: Int,
        focused: Boolean = false,
        pinned: Boolean = false,
        nowNanos: Long = clock(),
    ): Int {
        require(windowId.isNotBlank()) { "windowId must not be blank" }
        require(dirtyMask != 0) { "dirtyMask must contain at least one dirty flag" }

        mutationsSubmitted++
        if (frameStartNanos == null) {
            frameStartNanos = nowNanos
        }

        val existing = pending[windowId]
        if (existing != null) {
            existing.dirtyMask = existing.dirtyMask or dirtyMask
            existing.focused = existing.focused || focused
            existing.pinned = existing.pinned || pinned
            existing.mutationCount++
            existing.lastSubmittedNanos = maxOf(existing.lastSubmittedNanos, nowNanos)
            mutationsCoalesced++
            return existing.dirtyMask
        }

        pending[windowId] = PendingMutation(
            windowId = windowId,
            dirtyMask = dirtyMask,
            focused = focused,
            pinned = pinned,
            mutationCount = 1,
            firstSubmittedNanos = nowNanos,
            lastSubmittedNanos = nowNanos,
        )
        return dirtyMask
    }

    /** Alias for [submitMutation]. */
    @Synchronized
    fun submit(
        windowId: String,
        dirtyMask: Int,
        focused: Boolean = false,
        pinned: Boolean = false,
        nowNanos: Long = clock(),
    ): Int = submitMutation(windowId, dirtyMask, focused, pinned, nowNanos)

    /** Queues a pose/focus-drag mutation ([DIRTY_POSE]). */
    @Synchronized
    fun submitPose(
        windowId: String,
        focused: Boolean = false,
        pinned: Boolean = false,
        nowNanos: Long = clock(),
    ): Int = submitMutation(windowId, DIRTY_POSE, focused, pinned, nowNanos)

    /** Queues a resize mutation ([DIRTY_SIZE]). */
    @Synchronized
    fun submitResize(
        windowId: String,
        focused: Boolean = false,
        pinned: Boolean = false,
        nowNanos: Long = clock(),
    ): Int = submitMutation(windowId, DIRTY_SIZE, focused, pinned, nowNanos)

    /** Alias for [submitResize]. */
    @Synchronized
    fun submitSize(
        windowId: String,
        focused: Boolean = false,
        pinned: Boolean = false,
        nowNanos: Long = clock(),
    ): Int = submitResize(windowId, focused, pinned, nowNanos)

    /** Queues a curvature-scrub mutation ([DIRTY_CURVE]). */
    @Synchronized
    fun submitCurve(
        windowId: String,
        focused: Boolean = false,
        pinned: Boolean = false,
        nowNanos: Long = clock(),
    ): Int = submitMutation(windowId, DIRTY_CURVE, focused, pinned, nowNanos)

    /** Queues an opacity-fade mutation ([DIRTY_OPACITY]). */
    @Synchronized
    fun submitOpacity(
        windowId: String,
        focused: Boolean = false,
        pinned: Boolean = false,
        nowNanos: Long = clock(),
    ): Int = submitMutation(windowId, DIRTY_OPACITY, focused, pinned, nowNanos)

    /** Queues a focus / z-order mutation ([DIRTY_ZORDER]). */
    @Synchronized
    fun submitZOrder(
        windowId: String,
        focused: Boolean = false,
        pinned: Boolean = false,
        nowNanos: Long = clock(),
    ): Int = submitMutation(windowId, DIRTY_ZORDER, focused, pinned, nowNanos)

    /** Queues a heavy content-texture upload ([DIRTY_CONTENT]). */
    @Synchronized
    fun submitContent(
        windowId: String,
        focused: Boolean = false,
        pinned: Boolean = false,
        nowNanos: Long = clock(),
    ): Int = submitMutation(windowId, DIRTY_CONTENT, focused, pinned, nowNanos)

    /** Unioned pending dirty mask for [windowId], or 0 when nothing is queued. */
    @Synchronized
    fun pendingDirtyMask(windowId: String): Int = pending[windowId]?.dirtyMask ?: 0

    /** True when pending mutations exist and the frame window has elapsed. */
    @Synchronized
    fun shouldFlush(nowNanos: Long = clock()): Boolean {
        val start = frameStartNanos ?: return false
        return pending.isNotEmpty() && nowNanos - start >= frameWindowNanos
    }

    /**
     * Commits the current frame window.
     *
     * Each pending window is emitted at most once, with focused/pinned
     * windows first. Content uploads are capped at
     * [maxContentUploadsPerFrame]; windows that do not fit stay pending for
     * the next frame. When [priorityOnly] is true only focused/pinned windows
     * are considered and all background mutations remain queued untouched.
     *
     * An empty flush does not increment `framesCommitted` or touch the
     * pending state.
     */
    @Synchronized
    fun flush(
        nowNanos: Long = clock(),
        priorityOnly: Boolean = false,
    ): RenderCommitBatch {
        if (pending.isEmpty()) {
            return RenderCommitBatch.empty(frameId = framesCommitted, nowNanos = nowNanos)
        }

        val candidates = pending.values
            .filter { !priorityOnly || it.focused || it.pinned }
            .sortedWith(compareByDescending<PendingMutation> { it.focused || it.pinned })

        if (candidates.isEmpty()) {
            return RenderCommitBatch.empty(frameId = framesCommitted, nowNanos = nowNanos)
        }

        val commits = ArrayList<WindowCommit>(candidates.size)
        var uploadsUsed = 0
        var deferredThisFrame = 0

        for (entry in candidates) {
            val wantsContentUpload = (entry.dirtyMask and DIRTY_CONTENT) != 0
            if (wantsContentUpload && uploadsUsed >= maxContentUploadsPerFrame) {
                // Keep every dirty bit (not just content) so the window is
                // committed atomically on a later frame. Any new mutations
                // arriving meanwhile keep coalescing into this entry.
                deferredThisFrame++
                deferredUploads++
                continue
            }

            if (wantsContentUpload) {
                uploadsUsed++
            }
            pending.remove(entry.windowId)
            commits += WindowCommit(
                windowId = entry.windowId,
                dirtyMask = entry.dirtyMask,
                focused = entry.focused,
                pinned = entry.pinned,
                mutationCount = entry.mutationCount,
                firstSubmittedNanos = entry.firstSubmittedNanos,
                lastSubmittedNanos = entry.lastSubmittedNanos,
            )
        }

        val frameId: Long
        if (commits.isNotEmpty()) {
            framesCommitted++
            frameId = framesCommitted
        } else {
            frameId = framesCommitted
        }
        frameStartNanos = if (pending.isEmpty()) null else nowNanos

        return RenderCommitBatch(
            frameId = frameId,
            commits = commits,
            uploadsUsed = uploadsUsed,
            deferredUploads = deferredThisFrame,
            flushedAtNanos = nowNanos,
        )
    }

    /** Alias for [flush] with no arguments beyond the frame timestamp. */
    @Synchronized
    fun flushFrame(nowNanos: Long = clock()): RenderCommitBatch = flush(nowNanos)

    /**
     * Priority flush: commits only focused/pinned pending windows, leaving
     * background windows queued for the regular [flush]. The content-upload
     * cap still applies to the priority set.
     */
    @Synchronized
    fun flushPriority(nowNanos: Long = clock()): RenderCommitBatch =
        flush(nowNanos = nowNanos, priorityOnly = true)

    /** Flushes only when pending work exists and the frame window is due. */
    @Synchronized
    fun flushIfDue(nowNanos: Long = clock()): RenderCommitBatch? {
        if (!shouldFlush(nowNanos)) return null
        return flush(nowNanos)
    }

    /** Snapshot of lifetime counters, including the derived coalesce ratio. */
    @Synchronized
    fun stats(): RenderBatchStats = RenderBatchStats(
        mutationsSubmitted = mutationsSubmitted,
        mutationsCoalesced = mutationsCoalesced,
        coalesceRatio = if (mutationsSubmitted == 0L) {
            0f
        } else {
            mutationsCoalesced.toFloat() / mutationsSubmitted.toFloat()
        },
        framesCommitted = framesCommitted,
        deferredUploads = deferredUploads,
    )

    /** Drops all queued mutations and resets every counter. */
    @Synchronized
    fun reset() {
        pending.clear()
        frameStartNanos = null
        mutationsSubmitted = 0L
        mutationsCoalesced = 0L
        framesCommitted = 0L
        deferredUploads = 0L
    }

    companion object {
        const val DIRTY_POSE: Int = 1 shl 0
        const val DIRTY_SIZE: Int = 1 shl 1
        const val DIRTY_CURVE: Int = 1 shl 2
        const val DIRTY_OPACITY: Int = 1 shl 3
        const val DIRTY_ZORDER: Int = 1 shl 4
        const val DIRTY_CONTENT: Int = 1 shl 5

        /** Every defined dirty flag ORed together. */
        const val DIRTY_ALL: Int =
            DIRTY_POSE or DIRTY_SIZE or DIRTY_CURVE or DIRTY_OPACITY or DIRTY_ZORDER or DIRTY_CONTENT

        /** Target display cadence for spatial panes. */
        const val TARGET_REFRESH_HZ: Int = 120

        /** 120 Hz frame budget: 8.33 ms expressed in nanoseconds. */
        const val FRAME_WINDOW_NANOS: Long = 8_333_000L

        /** Default cap on heavy content uploads committed in one frame. */
        const val DEFAULT_MAX_CONTENT_UPLOADS_PER_FRAME: Int = 2
    }
}
