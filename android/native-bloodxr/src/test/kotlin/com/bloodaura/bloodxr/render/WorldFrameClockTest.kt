package com.bloodaura.bloodxr.render

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WorldFrameClockTest {
    @Test
    fun previewsRenderAtThirtyHzWithoutSlowingTheWorld() {
        for (hz in listOf(60, 72, 90, 120, 144)) {
            val clock = WorldFrameClock()
            var frames = 0
            var simulated = 0.0
            for (i in 0..hz * 10) {
                if (clock.advance(1_000_000_000L * i / hz, interactive = false)) {
                    frames++
                    simulated += clock.deltaSeconds
                }
            }
            assertEquals("Preview at $hz Hz", 301, frames)
            assertEquals("Elapsed time at $hz Hz", 10.0, simulated, 0.000001)
        }
    }

    @Test
    fun activeWorldNeverSkipsAnAvailableFrame() {
        for (hz in listOf(60, 90, 120, 144)) {
            val clock = WorldFrameClock()
            for (i in 0..hz) assertTrue(clock.advance(1_000_000_000L * i / hz, interactive = true))
        }
    }

    @Test
    fun aThrottledPreviewReportsWhenItWillNextDraw() {
        val clock = WorldFrameClock()
        assertEquals(0L, clock.nanosUntilNextFrame(0, interactive = false))
        assertTrue(clock.advance(0, interactive = false))
        val wait = clock.nanosUntilNextFrame(0, interactive = false)
        assertEquals(32_833_333L, wait)
        assertFalse(clock.advance(wait - 1, interactive = false))
        assertEquals(1L, clock.nanosUntilNextFrame(wait - 1, interactive = false))
        assertTrue(clock.advance(wait, interactive = false))
        assertEquals(0.032833333, clock.deltaSeconds, 0.000000001)
        assertEquals(33_333_333L, clock.nanosUntilNextFrame(wait, interactive = false))
        assertEquals(0L, clock.nanosUntilNextFrame(wait, interactive = true))
        clock.reset()
        assertEquals(0L, clock.nanosUntilNextFrame(wait, interactive = false))
        assertEquals(0L, clock.nanosUntilNextFrame(wait, interactive = true))
    }

    @Test
    fun aPauseDoesNotCatchUpOrDelayTheFirstFrameOnReturn() {
        val clock = WorldFrameClock()
        assertTrue(clock.advance(0, false))
        assertFalse(clock.advance(10_000_000, false))
        assertTrue(clock.advance(20_000_000, true))
        assertEquals(0.02, clock.deltaSeconds, 0.000001)
        clock.reset()
        assertTrue(clock.advance(21_000_000, false))
        assertEquals(0.0, clock.deltaSeconds, 0.0)
        assertTrue(clock.advance(2_000_000_000, false))
        assertEquals(0.1, clock.deltaSeconds, 0.0)
        assertFalse(clock.advance(2_008_000_000, false))
    }
}
