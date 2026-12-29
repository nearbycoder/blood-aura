package com.bloodaura.neutts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class NeuTtsAudioPlayerTest {

    private class FakeOutput : NeuTtsAudioOutput {
        private val frames = ArrayList<Float>()
        val writeSizes = ArrayDeque<Int>()
        val speedChanges = ArrayList<Float>()
        override var playState: Int = 2 // PAUSED
        var flushCount: Int = 0
            private set
        var pauseCount: Int = 0
            private set
        var releaseCount: Int = 0
            private set
        val speed get() = speedChanges.lastOrNull()

        override fun play() {
            playState = 3 // PLAYING
        }

        override fun pause() {
            playState = 2 // PAUSED
            pauseCount++
        }

        override fun flush() {
            flushCount++
            synchronized(this) { frames.clear() }
        }

        override fun writeFloat(samples: FloatArray, offset: Int, size: Int, blocking: Boolean): Int {
            val limit = writeSizes.removeFirstOrNull()
            val n = if (limit == null) size else minOf(limit, size)
            synchronized(this) {
                for (i in 0 until n) frames.add(samples[offset + i])
            }
            return n
        }

        override fun setSpeed(speed: Float) {
            speedChanges.add(speed)
        }

        override fun release() {
            playState = 0 // STOPPED
            releaseCount++
        }

        fun framesSnapshot(): List<Float> = synchronized(this) { frames.toList() }
    }

    private class BlockingFirstWriteOutput : NeuTtsAudioOutput {
        private val frames = ArrayList<Float>()
        private val firstWriteClaimed = AtomicBoolean(false)
        val firstWriteEntered = CountDownLatch(1)
        val releaseFirstWrite = CountDownLatch(1)
        @Volatile
        override var playState: Int = 2
        @Volatile
        var released = false
            private set
        @Volatile
        var flushCount = 0
            private set

        override fun play() {
            playState = 3
        }

        override fun pause() {
            playState = 2
        }

        override fun flush() {
            flushCount++
            synchronized(this) { frames.clear() }
        }

        override fun writeFloat(samples: FloatArray, offset: Int, size: Int, blocking: Boolean): Int {
            if (firstWriteClaimed.compareAndSet(false, true)) {
                firstWriteEntered.countDown()
                assertTrue(
                    "test did not release blocked write",
                    releaseFirstWrite.await(5, TimeUnit.SECONDS),
                )
            }
            synchronized(this) {
                for (i in 0 until size) frames.add(samples[offset + i])
            }
            return size
        }

        override fun setSpeed(speed: Float) = Unit

        override fun release() {
            playState = 0
            released = true
        }

        fun framesSnapshot(): List<Float> = synchronized(this) { frames.toList() }
    }

    @Test
    fun shortWritesAreRetriedAndOffsetIsPreserved() {
        val output = FakeOutput()
        output.writeSizes.addAll(listOf(1, 2, 1))
        val player = NeuTtsAudioPlayer(sampleRate = 24_000, outputFactory = { output })
        val pcm = floatArrayOf(99f, 0.1f, 0.2f, 0.3f, 0.4f, 88f)

        val written = player.write(pcm, offset = 1, size = 4)

        assertEquals(4, written)
        assertEquals(listOf(0.1f, 0.2f, 0.3f, 0.4f), output.framesSnapshot())
        assertEquals(playStatePlaying, output.playState)
        player.close()
        assertEquals(1, output.releaseCount)
    }

    @Test
    fun stopAndFlushCancelsInFlightWriteWithoutLeakingLatePcmIntoNextUtterance() {
        val output = BlockingFirstWriteOutput()
        val player = NeuTtsAudioPlayer(sampleRate = 24_000, outputFactory = { output })
        val cancelledPcm = floatArrayOf(0.1f, 0.2f, 0.3f, 0.4f)
        val nextPcm = floatArrayOf(-0.5f, 0.5f)
        val writeResult = AtomicReference(Int.MIN_VALUE)

        val writer = Thread {
            writeResult.set(player.write(cancelledPcm))
        }
        writer.start()
        assertTrue("first write should reach output", output.firstWriteEntered.await(2, TimeUnit.SECONDS))

        player.stopAndFlush()

        // The cancelled write is still blocked in the output when barge-in completes.
        assertEquals(0, output.framesSnapshot().size)
        output.releaseFirstWrite.countDown()
        writer.join(2_000)
        assertFalse("writer thread should finish", writer.isAlive)

        assertEquals("cancelled write must report no delivered frames", 0, writeResult.get())
        assertTrue(
            "late PCM from cancelled write must not remain queued",
            output.framesSnapshot().isEmpty(),
        )

        val nextWritten = player.write(nextPcm)
        assertEquals(nextPcm.size, nextWritten)
        assertEquals(nextPcm.toList(), output.framesSnapshot())
        player.close()
        assertTrue(output.released)
    }

    @Test
    fun aQueuedWriteCannotRestartCancelledSpeech() {
        val output = BlockingFirstWriteOutput()
        val player = NeuTtsAudioPlayer(24_000) { output }
        val first = Thread { player.write(floatArrayOf(0.1f)) }
        val result = AtomicReference(Int.MIN_VALUE)
        val queued = Thread { result.set(player.write(floatArrayOf(0.2f))) }
        try {
            first.start()
            assertTrue(output.firstWriteEntered.await(2, TimeUnit.SECONDS))
            queued.start()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1)
            while (queued.state != Thread.State.BLOCKED && System.nanoTime() < deadline) Thread.yield()
            assertEquals(Thread.State.BLOCKED, queued.state)
            player.stopAndFlush()
            output.releaseFirstWrite.countDown()
            queued.join(2_000)
            assertEquals(0, result.get())
            assertTrue(output.framesSnapshot().isEmpty())
            assertFalse(player.isPlaying)
        } finally {
            output.releaseFirstWrite.countDown()
            first.join(2_000)
            queued.join(2_000)
            player.close()
        }
    }

    @Test
    fun speedChangesApplyToTheNextChunkEvenIfTheOutputIsStillPlaying() {
        val output = FakeOutput()
        NeuTtsAudioPlayer(24_000) { output }.use { player ->
            player.write(floatArrayOf(0.1f))
            player.setSpeed(1.5f)
            player.write(floatArrayOf(0.2f))
            player.write(floatArrayOf(0.3f))
            player.resetSpeed()
            player.write(floatArrayOf(0.4f))
            assertEquals(listOf(1f, 1.5f, 1f), output.speedChanges)
        }
    }

    @Test
    fun failedPlaybackDoesNotAcceptOrQueueSamples() {
        val output = FakeOutput()
        val unavailable = object : NeuTtsAudioOutput by output {
            override fun play() = error("Output unavailable")
        }
        NeuTtsAudioPlayer(24_000) { unavailable }.use { player ->
            assertTrue(player.write(floatArrayOf(0.5f)) < 0)
            assertFalse(player.isPlaying)
            assertTrue(output.framesSnapshot().isEmpty())
        }
    }

    private companion object {
        const val playStatePlaying = 3
    }
}
