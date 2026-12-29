package com.bloodaura.voice

import android.app.Application
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.ResolveInfo
import android.content.pm.ServiceInfo
import android.os.Bundle
import android.os.Looper
import android.speech.RecognitionService
import android.speech.SpeechRecognizer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSpeechRecognizer

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SttBridgesTest {
    private val app = RuntimeEnvironment.getApplication()
    private val main = shadowOf(Looper.getMainLooper())

    @Suppress("DEPRECATION")
    @Before
    fun setUp() {
        ShadowSpeechRecognizer.reset()
        shadowOf(app.packageManager).addResolveInfoForIntent(
            Intent(RecognitionService.SERVICE_INTERFACE),
            ResolveInfo().apply {
                serviceInfo = ServiceInfo().apply {
                    packageName = "test.recognition"
                    name = "test.recognition.Service"
                    applicationInfo = ApplicationInfo().apply { packageName = "test.recognition" }
                }
            },
        )
    }

    @After
    fun tearDown() {
        ShadowSpeechRecognizer.reset()
    }

    @Test
    fun cancelAndRestartDestroysCancelledRecognizerAndIgnoresLateCallbacks() {
        val stt = AndroidSpeechRecognizerStt(app)
        try {
            val first = RecordingCallbacks()
            stt.start("en-US", first)
            main.idle()
            val firstRec = ShadowSpeechRecognizer.getLatestSpeechRecognizer()
            assertNotNull(firstRec)
            val firstShadow = shadowOf(firstRec)
            assertFalse(firstShadow.isDestroyed)
            firstShadow.triggerOnPartialResults(bundle("hello"))
            assertEquals(listOf("hello"), first.partials)

            val second = RecordingCallbacks()
            stt.cancel()
            stt.start("en-US", second)
            main.idle()

            assertTrue(firstShadow.isDestroyed)
            val secondRec = ShadowSpeechRecognizer.getLatestSpeechRecognizer()
            assertNotNull(secondRec)
            assertNotSame(firstRec, secondRec)
            val secondShadow = shadowOf(secondRec)
            assertFalse(secondShadow.isDestroyed)

            firstShadow.triggerOnPartialResults(bundle("stale"))
            firstShadow.triggerOnResults(bundle("stale final"))
            firstShadow.triggerOnError(SpeechRecognizer.ERROR_NO_MATCH)
            assertEquals(listOf("hello"), first.partials)
            assertTrue(first.finals.isEmpty())
            assertTrue(first.errors.isEmpty())
            assertTrue(second.partials.isEmpty())
            assertTrue(second.finals.isEmpty())
            assertTrue(second.errors.isEmpty())

            secondShadow.triggerOnPartialResults(bundle("fresh"))
            secondShadow.triggerOnResults(bundle("fresh final"))
            assertEquals(listOf("fresh"), second.partials)
            assertEquals(listOf("fresh final"), second.finals)
        } finally {
            stt.close()
        }
    }

    @Test
    fun replacingActiveSessionRecreatesRecognizerAndDropsOldCallbacks() {
        val stt = AndroidSpeechRecognizerStt(app)
        try {
            val first = RecordingCallbacks()
            stt.start("en-US", first)
            main.idle()
            val firstRec = ShadowSpeechRecognizer.getLatestSpeechRecognizer()
            assertNotNull(firstRec)
            val firstShadow = shadowOf(firstRec)

            val second = RecordingCallbacks()
            stt.start("en-US", second)
            main.idle()

            assertTrue(firstShadow.isDestroyed)
            val secondRec = ShadowSpeechRecognizer.getLatestSpeechRecognizer()
            assertNotNull(secondRec)
            assertNotSame(firstRec, secondRec)
            assertFalse(shadowOf(secondRec).isDestroyed)

            firstShadow.triggerOnResults(bundle("late from first"))
            firstShadow.triggerOnError(SpeechRecognizer.ERROR_NO_MATCH)
            assertTrue(first.finals.isEmpty())
            assertTrue(first.errors.isEmpty())
            assertTrue(second.finals.isEmpty())
            assertTrue(second.errors.isEmpty())

            shadowOf(secondRec).triggerOnPartialResults(bundle("new"))
            assertEquals(listOf("new"), second.partials)
        } finally {
            stt.close()
        }
    }

    @Test
    fun cleanlyCompletedSessionReusesRecognizerWithoutLeakingOldCallbacks() {
        val stt = AndroidSpeechRecognizerStt(app)
        try {
            val first = RecordingCallbacks()
            stt.start("en-US", first)
            main.idle()
            val rec = ShadowSpeechRecognizer.getLatestSpeechRecognizer()
            assertNotNull(rec)
            val recognizerShadow = shadowOf(rec)
            recognizerShadow.triggerOnError(SpeechRecognizer.ERROR_NO_MATCH)
            assertEquals(listOf("No speech match" to true), first.errors)

            val second = RecordingCallbacks()
            stt.start("en-US", second)
            main.idle()

            assertSame(rec, ShadowSpeechRecognizer.getLatestSpeechRecognizer())
            assertFalse(recognizerShadow.isDestroyed)
            recognizerShadow.triggerOnResults(bundle("after retry"))
            assertEquals(listOf("after retry"), second.finals)
            assertTrue(first.finals.isEmpty())
        } finally {
            stt.close()
        }
    }

    @Test
    fun cancelBeforeMainLooperSkipsQueuedStartAndNextStartCreatesRecognizer() {
        val stt = AndroidSpeechRecognizerStt(app)
        try {
            val first = RecordingCallbacks()
            stt.start("en-US", first)
            stt.cancel()
            main.idle()
            assertNull(ShadowSpeechRecognizer.getLatestSpeechRecognizer())
            assertTrue(first.partials.isEmpty())
            assertTrue(first.finals.isEmpty())
            assertTrue(first.errors.isEmpty())

            val second = RecordingCallbacks()
            stt.start("en-US", second)
            main.idle()
            val rec = ShadowSpeechRecognizer.getLatestSpeechRecognizer()
            assertNotNull(rec)
            assertFalse(shadowOf(rec).isDestroyed)
            shadowOf(rec).triggerOnPartialResults(bundle("ready"))
            assertEquals(listOf("ready"), second.partials)
            assertTrue(first.partials.isEmpty())
        } finally {
            stt.close()
        }
    }

    @Test
    fun stopStillDeliversFinalResult() {
        val stt = AndroidSpeechRecognizerStt(app)
        try {
            val callbacks = RecordingCallbacks()
            stt.start("en-US", callbacks)
            main.idle()
            val rec = ShadowSpeechRecognizer.getLatestSpeechRecognizer()
            assertNotNull(rec)
            stt.stop()
            main.idle()
            shadowOf(rec).triggerOnResults(bundle("final"))
            assertEquals(listOf("final"), callbacks.finals)
        } finally {
            stt.close()
        }
    }

    @Test
    fun closeDestroysRecognizerAndIgnoresCallbacksFromClosedSession() {
        val stt = AndroidSpeechRecognizerStt(app)
        try {
            val first = RecordingCallbacks()
            stt.start("en-US", first)
            main.idle()
            val firstRec = ShadowSpeechRecognizer.getLatestSpeechRecognizer()
            assertNotNull(firstRec)
            val firstShadow = shadowOf(firstRec)

            stt.close()
            assertTrue(firstShadow.isDestroyed)
            firstShadow.triggerOnResults(bundle("late"))
            assertTrue(first.finals.isEmpty())

            val second = RecordingCallbacks()
            stt.start("en-US", second)
            main.idle()
            val secondRec = ShadowSpeechRecognizer.getLatestSpeechRecognizer()
            assertNotNull(secondRec)
            assertNotSame(firstRec, secondRec)
            assertFalse(shadowOf(secondRec).isDestroyed)
            shadowOf(secondRec).triggerOnPartialResults(bundle("again"))
            assertEquals(listOf("again"), second.partials)
        } finally {
            stt.close()
        }
    }

    private fun bundle(text: String): Bundle = Bundle().apply {
        putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(text))
    }

    private class RecordingCallbacks : AndroidSpeechRecognizerStt.Callbacks {
        val partials = mutableListOf<String>()
        val finals = mutableListOf<String>()
        val rmsValues = mutableListOf<Float>()
        val errors = mutableListOf<Pair<String, Boolean>>()

        override fun onPartial(text: String) {
            partials += text
        }

        override fun onFinal(text: String) {
            finals += text
        }

        override fun onRms(rms: Float) {
            rmsValues += rms
        }

        override fun onError(message: String, recoverable: Boolean) {
            errors += message to recoverable
        }
    }
}
