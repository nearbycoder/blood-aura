package com.bloodaura.bloodxr.render

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

/** Looking around by turning the device, from what its rotation sensor says. */
class GazeTest {
    private val gaze = Gaze()

    /** A device held upright facing north, turned [yaw] to the left and tilted [pitch] up. */
    private fun held(yaw: Double, pitch: Double): FloatArray {
        val x = floatArrayOf(sin((Math.PI / 2 + pitch).toFloat() / 2), cos((Math.PI / 2 + pitch).toFloat() / 2))
        val z = floatArrayOf(sin(yaw.toFloat() / 2), cos(yaw.toFloat() / 2))
        return floatArrayOf(z[1] * x[0], z[0] * x[0], z[0] * x[1], z[1] * x[1])
    }

    private fun assertTurn(yaw: Double, pitch: Double, turn: Gaze.Turn?) {
        assertEquals(yaw, turn!!.yaw.toDouble(), 1e-3)
        assertEquals(pitch, turn.pitch.toDouble(), 1e-3)
    }

    @Test
    fun theFirstReadingOnlySaysWhereItStarts() {
        assertNull(gaze.turned(held(0.7, 0.2)))
    }

    @Test
    fun turningLeftLooksLeftAndTiltingUpLooksUp() {
        gaze.turned(held(0.0, 0.0))
        assertTurn(0.3, 0.0, gaze.turned(held(0.3, 0.0)))
        assertTurn(0.0, 0.4, gaze.turned(held(0.3, 0.4)))
        assertTurn(-0.3, -0.4, gaze.turned(held(0.0, 0.0)))
    }

    @Test
    fun turningPastSouthIsNotASpin() {
        gaze.turned(held(Math.PI - 0.1, 0.0))
        assertTurn(0.2, 0.0, gaze.turned(held(-Math.PI + 0.1, 0.0)))
    }

    @Test
    fun aSensorThatLeavesOutTheLastNumberMeansTheSame() {
        gaze.turned(held(0.0, 0.0))
        assertTurn(0.3, 0.1, gaze.turned(held(0.3, 0.1).copyOf(3)))
    }

    @Test
    fun flatOnATableItKeepsItsHeading() {
        gaze.turned(held(0.5, 0.0))
        assertTurn(0.0, -Math.PI / 2, gaze.turned(held(1.8, -Math.PI / 2)))
    }

    @Test
    fun badAndStationaryReadingsDoNotMoveTheViewOrLoseThePreviousHeading() {
        gaze.turned(held(0.0, 0.0))
        assertNull(gaze.turned(held(0.0, 0.0)))
        assertNull(gaze.turned(floatArrayOf(1f)))
        assertNull(gaze.turned(floatArrayOf(0f, Float.NaN, 0f, 1f)))
        assertNull(gaze.turned(floatArrayOf(0f, 0f, 0f, Float.POSITIVE_INFINITY)))
        assertTurn(0.3, 0.1, gaze.turned(held(0.3, 0.1)))
    }

    @Test
    fun forgettingStartsAgain() {
        gaze.turned(held(0.0, 0.0))
        gaze.forget()
        assertNull(gaze.turned(held(1.0, 0.0)))
    }
}
