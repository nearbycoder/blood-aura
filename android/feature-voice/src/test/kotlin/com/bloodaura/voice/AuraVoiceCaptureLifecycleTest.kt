package com.bloodaura.voice

import android.Manifest.permission.RECORD_AUDIO
import android.app.Application
import android.media.AudioRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAudioRecord
import java.util.IdentityHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AuraVoiceCaptureLifecycleTest {
    private val app = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        shadowOf(app).grantPermissions(RECORD_AUDIO)
    }

    @After
    fun tearDown() {
        ShadowAudioRecord.clearSource()
    }

    @Test
    fun stoppedCaptureDoesNotEmitAReadThatCompletesAfterStop() {
        val readEntered = CountDownLatch(1)
        val releaseRead = CountDownLatch(1)
        val reader = AtomicReference<Thread>()
        val pcm = ShortArray(160) { 1000 }
        ShadowAudioRecord.setSourceProvider {
            object : ShadowAudioRecord.AudioRecordSource {
                override fun readInShortArray(
                    audioData: ShortArray,
                    offsetInShorts: Int,
                    sizeInShorts: Int,
                    isBlocking: Boolean,
                ): Int {
                    reader.set(Thread.currentThread())
                    readEntered.countDown()
                    releaseRead.await(2, TimeUnit.SECONDS)
                    val count = minOf(sizeInShorts, pcm.size)
                    pcm.copyInto(audioData, offsetInShorts, 0, count)
                    return count
                }
            }
        }
        val capture = AuraVoiceCapture(app, VoiceCaptureConfig(enableEchoCancellation = false))
        val frames = CopyOnWriteArrayList<VoiceFrame>()
        try {
            assertTrue(capture.startContinuous(isAssistantSpeaking = { false }, onFrame = { frames += it }))
            assertTrue(readEntered.await(2, TimeUnit.SECONDS))

            capture.stopContinuous()
            assertFalse(capture.isCapturing)
            releaseRead.countDown()
            reader.get().join(2_000)
            assertFalse(reader.get().isAlive)
            assertTrue("frame emitted after stop: $frames", frames.isEmpty())
        } finally {
            releaseRead.countDown()
            capture.close()
        }
    }

    @Test
    fun staleWorkerFromStoppedCaptureCannotTearDownRestartedCapture() {
        val oldReader = AtomicReference<Thread>()
        val oldReadEntered = CountDownLatch(1)
        val releaseOldRead = CountDownLatch(1)
        val firstNewFrame = CountDownLatch(1)
        val pcm = ShortArray(160) { 2000 }
        val sources = IdentityHashMap<AudioRecord, ShadowAudioRecord.AudioRecordSource>()
        val sourceLock = Any()
        ShadowAudioRecord.setSourceProvider { record ->
            synchronized(sourceLock) {
                sources.getOrPut(record) {
                    if (sources.isEmpty()) {
                        object : ShadowAudioRecord.AudioRecordSource {
                            override fun readInShortArray(
                                audioData: ShortArray,
                                offsetInShorts: Int,
                                sizeInShorts: Int,
                                isBlocking: Boolean,
                            ): Int {
                                oldReader.set(Thread.currentThread())
                                oldReadEntered.countDown()
                                releaseOldRead.await(2, TimeUnit.SECONDS)
                                return -1
                            }
                        }
                    } else {
                        object : ShadowAudioRecord.AudioRecordSource {
                            override fun readInShortArray(
                                audioData: ShortArray,
                                offsetInShorts: Int,
                                sizeInShorts: Int,
                                isBlocking: Boolean,
                            ): Int {
                                Thread.sleep(2)
                                val count = minOf(sizeInShorts, pcm.size)
                                pcm.copyInto(audioData, offsetInShorts, 0, count)
                                return count
                            }
                        }
                    }
                }
            }
        }
        val capture = AuraVoiceCapture(app, VoiceCaptureConfig(enableEchoCancellation = false))
        val frames = AtomicInteger(0)
        try {
            assertTrue(capture.startContinuous({ false }, { frames.incrementAndGet() }))
            assertTrue(oldReadEntered.await(2, TimeUnit.SECONDS))
            val oldWorker = oldReader.get()
            // The blocked read outlives stop and must not clear its replacement.
            capture.stopContinuous()
            assertTrue(oldWorker.isAlive)

            assertTrue(
                capture.startContinuous({ false }, {
                    frames.incrementAndGet()
                    firstNewFrame.countDown()
                }),
            )
            assertTrue(firstNewFrame.await(2, TimeUnit.SECONDS))
            assertTrue(capture.isCapturing)

            releaseOldRead.countDown()
            oldWorker.join(2_000)
            assertFalse(oldWorker.isAlive)
            assertTrue("restarted capture was torn down by a stale worker", capture.isCapturing)

            val before = frames.get()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
            while (frames.get() <= before && System.nanoTime() < deadline) Thread.sleep(2)
            assertTrue("restarted capture stopped emitting frames", frames.get() > before)
        } finally {
            releaseOldRead.countDown()
            capture.close()
        }
    }

    @Test
    fun closeStopsInFlightSampleRecording() = runBlocking {
        val firstProgress = CountDownLatch(1)
        val resume = CountDownLatch(1)
        ShadowAudioRecord.setSourceProvider {
            object : ShadowAudioRecord.AudioRecordSource {
                override fun readInShortArray(
                    audioData: ShortArray,
                    offsetInShorts: Int,
                    sizeInShorts: Int,
                    isBlocking: Boolean,
                ): Int {
                    val count = minOf(sizeInShorts, 160)
                    for (i in 0 until count) audioData[offsetInShorts + i] = 1000
                    return count
                }
            }
        }
        val capture = AuraVoiceCapture(app, VoiceCaptureConfig(enableEchoCancellation = false))
        val job = async(Dispatchers.Default) {
            capture.recordSample(durationMs = 10_000L, onProgress = {
                firstProgress.countDown()
                resume.await(3, TimeUnit.SECONDS)
            })
        }
        try {
            assertTrue(firstProgress.await(2, TimeUnit.SECONDS))
            capture.close()
            resume.countDown()
            val result = withTimeout(1_000L) { job.await() }
            assertNull(result)
        } finally {
            resume.countDown()
            capture.close()
            job.cancel()
        }
    }
}
