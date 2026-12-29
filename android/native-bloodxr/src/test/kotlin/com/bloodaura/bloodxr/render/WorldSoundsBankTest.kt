package com.bloodaura.bloodxr.render

import com.bloodaura.bloodxr.R
import com.bloodaura.core.hardware.SpatialAudioRouter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The shared SoundPool bank: one load across worlds, callback-driven readiness, and clean release. */
class WorldSoundsBankTest {
    private data class Voice(val sample: Int, val left: Float, val right: Float, val rate: Float)

    private class Pool : WorldSoundPool {
        val samples = mutableMapOf<Int, Int>()
        val playing = mutableMapOf<Int, Voice>()
        var listener: ((Int, Int) -> Unit)? = null
        var released = 0
        private var nextSample = 0
        private var nextStream = 0

        override fun setOnLoadCompleteListener(listener: ((sample: Int, result: Int) -> Unit)?) {
            this.listener = listener
        }

        override fun load(resource: Int): Int {
            val sample = ++nextSample
            samples[sample] = resource
            return sample
        }

        override fun play(sample: Int, left: Float, right: Float, rate: Float): Int {
            val stream = ++nextStream
            playing[stream] = Voice(sample, left, right, rate)
            return stream
        }

        override fun volume(stream: Int, left: Float, right: Float) {
            playing[stream]?.let { playing[stream] = it.copy(left = left, right = right) }
        }

        override fun stop(stream: Int) {
            playing.remove(stream)
        }

        override fun release() {
            released++
            playing.clear()
        }

        fun sampleFor(resource: Int): Int = samples.entries.single { it.value == resource }.key
    }

    private val router = SpatialAudioRouter(initialVolumePercent = 50)

    private fun WorldSounds.strike(id: Int, pan: Float = 0f) {
        floatArrayOf(0f, id.toFloat(), 0.8f, 1.5f, pan).copyInto(buffer)
        play(5)
    }

    @Test
    fun multipleWorldsShareOneLoadListenerAndReleaseInvalidatesIt() {
        val pools = mutableListOf<Pool>()
        val sounds = AndroidWorldSounds({ Pool().also { pools += it } }, { it() })
        val first = WorldSounds(sounds, router.state)
        val second = WorldSounds(sounds, router.state)

        first.prepare()
        second.prepare()
        val pool = pools.single()
        assertEquals(12, pool.samples.size)
        assertEquals(12, pool.samples.values.toSet().size)

        first.strike(1)
        second.strike(1)
        assertTrue(pool.playing.isEmpty())

        val one = pool.sampleFor(R.raw.world_sound_1)
        assertNotNull(pool.listener)
        pool.listener?.invoke(one, 0)
        first.strike(1)
        second.strike(1)
        assertEquals(2, pool.playing.size)

        pool.listener?.invoke(pool.sampleFor(R.raw.world_sound_2), -1)
        first.strike(2)
        assertEquals(2, pool.playing.size)

        val listener = pool.listener
        sounds.release()
        assertNull(pool.listener)
        assertEquals(1, pool.released)

        // A callback already queued by the old pool must not revive a released bank.
        listener?.invoke(pool.sampleFor(R.raw.world_sound_3), 0)
        first.strike(3)
        assertTrue(pool.playing.isEmpty())

        first.prepare()
        assertEquals(1, pools.size)
        assertEquals(1, pool.released)
    }

    @Test
    fun releasingBeforeThePoolOpensCancelsTheBackgroundSetup() {
        val pools = mutableListOf<Pool>()
        var launches = 0
        var task: (() -> Unit)? = null
        val sounds = AndroidWorldSounds({ Pool().also { pools += it } }, { queued ->
            launches++
            task = queued
        })

        sounds.prepare()
        sounds.prepare()
        assertEquals(1, launches)
        sounds.release()
        task?.invoke()

        assertTrue(pools.isEmpty())
        assertEquals(0, sounds.play(1, 1f, 1f, 1f))
        sounds.prepare()
        assertEquals(0, sounds.play(1, 1f, 1f, 1f))
        assertEquals(1, launches)
    }
}
