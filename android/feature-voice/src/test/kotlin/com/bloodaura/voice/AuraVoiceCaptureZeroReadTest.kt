package com.bloodaura.voice

import android.Manifest.permission.RECORD_AUDIO
import android.app.Application
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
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
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AuraVoiceCaptureZeroReadTest {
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
    fun continuousLoopBacksOffZeroReadsAndReleasesStalledCapture() {
        val reads = AtomicInteger(0)
        ShadowAudioRecord.setSourceProvider { zeroReadSource { reads.incrementAndGet() } }
        val capture = AuraVoiceCapture(app, VoiceCaptureConfig(enableEchoCancellation = false))
        try {
            assertTrue(capture.startContinuous(isAssistantSpeaking = { false }, onFrame = {}))
            assertTrue(waitUntil(2_000L) { reads.get() >= 1 })
            val before = reads.get()
            Thread.sleep(100L)
            val delta = reads.get() - before
            assertTrue("zero-read loop spun: $delta reads in 100 ms", delta in 1..40)

            // A permanently zero-reading record must be treated as stalled and
            // released instead of holding the microphone forever.
            assertTrue(waitUntil(2_000L) { !capture.isCapturing })
            val finalReads = reads.get()
            Thread.sleep(50L)
            assertEquals("worker kept polling after capture was released", finalReads, reads.get())
        } finally {
            capture.close()
        }
    }

    @Test
    fun bargeInLoopBacksOffZeroReadsAndReleasesStalledCapture() {
        val reads = AtomicInteger(0)
        ShadowAudioRecord.setSourceProvider { zeroReadSource { reads.incrementAndGet() } }
        val capture = AuraVoiceCapture(app, VoiceCaptureConfig(enableEchoCancellation = false))
        try {
            assertTrue(capture.startBargeInMonitor(isAssistantSpeaking = { true }, onBargeIn = {}))
            assertTrue(waitUntil(2_000L) { reads.get() >= 1 })
            val before = reads.get()
            Thread.sleep(100L)
            val delta = reads.get() - before
            assertTrue("barge-in zero-read loop spun: $delta reads in 100 ms", delta in 1..40)
            assertTrue(waitUntil(2_000L) { !capture.isCapturing })
        } finally {
            capture.close()
        }
    }

    @Test
    fun recordSampleAbortsZeroReadStallInsteadOfSpinning() = runBlocking {
        val reads = AtomicInteger(0)
        ShadowAudioRecord.setSourceProvider { zeroReadSource { reads.incrementAndGet() } }
        val capture = AuraVoiceCapture(app, VoiceCaptureConfig(enableEchoCancellation = false))
        try {
            val startedAt = System.nanoTime()
            val result = withTimeout(3_000L) { capture.recordSample(durationMs = 10_000L) }
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt)
            assertNull(result)
            assertTrue("zero-read sample capture took $elapsedMs ms", elapsedMs < 2_000L)
            assertTrue("zero-read sample loop spun: ${reads.get()} reads", reads.get() <= 110)
            assertFalse("stalled sample capture kept ownership", capture.isCapturing)
        } finally {
            capture.close()
        }
    }

    @Test
    fun recordSampleHonorsWallClockTimeoutWhenReadsTrickle() = runBlocking {
        val reads = AtomicInteger(0)
        ShadowAudioRecord.setSourceProvider {
            object : ShadowAudioRecord.AudioRecordSource {
                override fun readInShortArray(
                    audioData: ShortArray,
                    offsetInShorts: Int,
                    sizeInShorts: Int,
                    isBlocking: Boolean,
                ): Int {
                    reads.incrementAndGet()
                    if (sizeInShorts <= 0) return 0
                    Thread.sleep(10L)
                    audioData[offsetInShorts] = 1000
                    return 1
                }
            }
        }
        val capture = AuraVoiceCapture(app, VoiceCaptureConfig(enableEchoCancellation = false))
        try {
            // 20 ms at 16 kHz needs 320 samples; trickling one sample per 10 ms
            // would take >3 s without the wall-clock budget.
            val result = withTimeout(2_500L) { capture.recordSample(durationMs = 20L) }
            assertNull(result)
            assertTrue("sample capture ran past its budget: ${reads.get()} reads", reads.get() < 200)
            assertFalse("timed-out sample capture kept ownership", capture.isCapturing)
        } finally {
            capture.close()
            ShadowAudioRecord.clearSource()
        }
    }

    private fun zeroReadSource(onRead: () -> Unit): ShadowAudioRecord.AudioRecordSource =
        object : ShadowAudioRecord.AudioRecordSource {
            override fun readInShortArray(
                audioData: ShortArray,
                offsetInShorts: Int,
                sizeInShorts: Int,
                isBlocking: Boolean,
            ): Int {
                onRead()
                return 0
            }
        }

    private fun waitUntil(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (System.nanoTime() < deadline) {
            if (condition()) return true
            Thread.sleep(5L)
        }
        return condition()
    }
}
