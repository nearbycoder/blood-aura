package com.bloodaura.bloodxr.render

import com.bloodaura.core.hardware.SpatialAudioRouter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WorldSoundsTest {
    private data class Voice(val id: Int, val left: Float, val right: Float, val rate: Float)

    private class Output : WorldSoundOutput {
        val playing = mutableMapOf<Int, Voice>()
        var started = 0
        override fun prepare() = Unit
        override fun play(id: Int, left: Float, right: Float, rate: Float): Int {
            playing[++started] = Voice(id, left, right, rate)
            return started
        }
        override fun volume(stream: Int, left: Float, right: Float) {
            playing[stream]?.let { playing[stream] = it.copy(left = left, right = right) }
        }
        override fun stop(stream: Int) {
            playing.remove(stream)
        }
    }

    private val output = Output()
    private val router = SpatialAudioRouter(initialVolumePercent = 50)
    private val sounds = WorldSounds(output, router.state)

    private fun WorldSounds.strike(id: Int, pan: Float = 0f) {
        floatArrayOf(0f, id.toFloat(), 0.8f, 1.5f, pan).copyInto(buffer)
        play(5)
    }

    @Test
    fun anEmptyFrameCannotReplayASoundAndVolumeChangesReachPlayingStreams() {
        sounds.strike(9, 1f)
        assertEquals(Voice(9, 0f, 0.4f, 1.5f), output.playing.values.single())
        router.setVolumePercent(25)
        sounds.play(0)
        assertEquals(Voice(9, 0f, 0.2f, 1.5f), output.playing.values.single())
        assertEquals(1, output.started)
        router.setMuted(true)
        sounds.play(0)
        sounds.strike(2)
        assertTrue(output.playing.isEmpty())
        router.setMuted(false)
        sounds.play(0)
        assertTrue(output.playing.isEmpty())
        assertEquals(1, output.started)
        router.setVolumePercent(0)
        sounds.strike(1)
        assertTrue(output.playing.isEmpty())
    }

    @Test
    fun stoppingAnEffectOrParkingOneWorldLeavesTheOtherAlone() {
        val other = WorldSounds(output, router.state)
        sounds.strike(9)
        sounds.strike(1)
        sounds.strike(9)
        other.strike(9)
        sounds.strike(-9)
        assertEquals(listOf(1, 9), output.playing.values.map { it.id })
        sounds.strike(0)
        assertEquals(9, output.playing.values.single().id)
        sounds.silence()
        assertEquals(1, output.playing.size)
        other.silence()
        assertTrue(output.playing.isEmpty())
    }

    @Test
    fun spatialPreferenceIsLiveAndBothChannelsAreEqualForACenteredSound() {
        assertTrue(sounds.spatial)
        router.setSpatialAnchorAudio(false)
        assertFalse(sounds.spatial)
        sounds.strike(5)
        val center = output.playing.values.single()
        assertEquals(center.left, center.right, 0.0f)
        assertTrue(center.left > 0f)
    }

    @Test
    fun longSessionsKeepOnlyABoundedSetOfStreams() {
        repeat(1000) { sounds.strike(1) }
        assertEquals(16, output.playing.size)
        sounds.silence()
        assertTrue(output.playing.isEmpty())
    }

    @Test
    fun panIsClampedAndANonFinitePanCentersTheSound() {
        sounds.strike(9, pan = 2f)
        assertEquals(Voice(9, 0f, 0.4f, 1.5f), output.playing.getValue(output.started))

        sounds.silence()
        sounds.strike(9, pan = -2f)
        assertEquals(Voice(9, 0.4f, 0f, 1.5f), output.playing.getValue(output.started))

        sounds.silence()
        sounds.strike(9, pan = Float.NaN)
        val center = output.playing.getValue(output.started)
        assertEquals(center.left, center.right, 0f)
        assertTrue(center.left.isFinite() && center.left > 0f)
    }

    @Test
    fun malformedFramesStayWithinTheDeclaredWordsAndBuffer() {
        val buffer = sounds.buffer
        floatArrayOf(0f, 9f, 0.8f, 1.5f, 1f).copyInto(buffer)
        sounds.play(4)
        assertTrue(output.playing.isEmpty())
        assertEquals(0, output.started)

        buffer.fill(0f)
        floatArrayOf(0f, 9f, 0.8f, 1.5f, 0f).copyInto(buffer)
        sounds.play(buffer.size + 64)
        assertEquals(1, output.started)
        assertTrue(output.playing.isEmpty())
    }
}
