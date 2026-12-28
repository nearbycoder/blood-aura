package com.bloodaura.bloodxr.render

/** Tracks elapsed simulation time across skipped preview frames. The OpenXR runtime paces its own frames. */
internal class WorldFrameClock {
    private var lastDraw = -1L
    private var nextPreview = -1L
    var deltaSeconds = 0.0
        private set

    fun reset() {
        lastDraw = -1L
        nextPreview = -1L
    }

    fun advance(now: Long, interactive: Boolean): Boolean {
        if (!interactive && now + TOLERANCE_NS < nextPreview) return false
        deltaSeconds = if (lastDraw < 0L) 0.0 else ((now - lastDraw) / 1e9).coerceIn(0.0, 0.1)
        lastDraw = now
        // Keep the original cadence at fractional display rates, but never catch up after a stall.
        nextPreview = if (interactive || nextPreview < 0L || now - nextPreview >= PREVIEW_NS) {
            now + PREVIEW_NS
        } else {
            nextPreview + PREVIEW_NS
        }
        return true
    }

    private companion object {
        const val PREVIEW_NS = 1_000_000_000L / 30
        const val TOLERANCE_NS = 500_000L
    }
}
