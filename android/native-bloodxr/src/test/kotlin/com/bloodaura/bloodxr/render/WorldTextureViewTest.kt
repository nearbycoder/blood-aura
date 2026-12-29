package com.bloodaura.bloodxr.render

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Mouse and trackpad drag state for the world view. */
class WorldTextureViewTest {
    @Test
    fun lookingDragsConvertPixelsToDensityIndependentSteps() {
        val drag = LookDrag()
        drag.start(100f, 200f, looks = true)
        assertTrue(drag.move(112f, 184f, density = 2f))
        assertEquals(6f, drag.dx, 0f)
        assertEquals(-8f, drag.dy, 0f)
        assertTrue(drag.move(112f, 184f, density = 2f))
        assertEquals(0f, drag.dx, 0f)
        assertEquals(0f, drag.dy, 0f)
    }

    @Test
    fun aPrimaryPressIsHandInputNotALookDrag() {
        val drag = LookDrag()
        drag.start(20f, 30f, looks = false)
        assertFalse(drag.active)
        assertFalse(drag.move(50f, 80f, density = 1f))
    }

    @Test
    fun releaseCancelOrFocusLossEndsTheDragUntilTheNextPress() {
        val drag = LookDrag()
        drag.start(0f, 0f, looks = true)
        drag.end()
        assertFalse(drag.active)
        assertFalse(drag.move(20f, 30f, density = 1f))

        drag.start(10f, 10f, looks = true)
        drag.move(20f, 15f, density = 1f)
        drag.end()
        drag.start(100f, 50f, looks = true)
        assertTrue(drag.move(90f, 70f, density = 2f))
        assertEquals(-5f, drag.dx, 0f)
        assertEquals(10f, drag.dy, 0f)
    }
}
