package com.bloodaura.voice

import android.Manifest.permission.RECORD_AUDIO
import android.app.Application
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.ResolveInfo
import android.content.pm.ServiceInfo
import android.os.Looper
import android.speech.RecognitionService
import android.speech.SpeechRecognizer
import com.bloodaura.core.voice.VoiceState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSpeechRecognizer

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class VoiceRecordingTest {
    private val app = RuntimeEnvironment.getApplication()
    private val main = shadowOf(Looper.getMainLooper())

    @Suppress("DEPRECATION")
    private fun TestScope.voice(): VoiceToVoiceOrchestrator {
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
        return buildTestOrchestrator(
            scope = backgroundScope, // The auth and TTS state collectors live for the process lifetime.
            tts = FakeVoiceTtsEngine(),
            spatial = ScriptedSpatialClient { emptyFlow() },
            capture = AuraVoiceCapture(app),
            systemStt = AndroidSpeechRecognizerStt(app),
        )
    }

    @Test
    fun noPermissionMeansNoRecordingOrRetryAndManualRetryCanRecover() = runTest {
        shadowOf(app).denyPermissions(RECORD_AUDIO)
        voice().use { voice ->
            voice.startListening()
            advanceTimeBy(5000)
            main.idle()
            assertEquals(VoiceState.ERROR, voice.telemetry.value.state)
            assertTrue(voice.telemetry.value.assistantCaption.contains("permission"))
            assertNull(ShadowSpeechRecognizer.getLatestSpeechRecognizer())
            voice.startVoiceClone("Sample", "en")
            assertTrue(!voice.isCloning.value)
            shadowOf(app).grantPermissions(RECORD_AUDIO)
            voice.startListening()
            main.idle()
            assertEquals(VoiceState.LISTENING, voice.telemetry.value.state)
            assertEquals("", voice.telemetry.value.assistantCaption)
            assertNull(voice.lastError.value)
        }
    }

    @Test
    fun stopBeforeMainLooperRunsCancelsTheQueuedStart() = runTest {
        shadowOf(app).grantPermissions(RECORD_AUDIO)
        voice().use { voice ->
            voice.startListening()
            assertEquals(VoiceState.LISTENING, voice.telemetry.value.state)
            voice.stopListening()
            main.idle()
            assertNull(ShadowSpeechRecognizer.getLatestSpeechRecognizer())
            assertEquals(VoiceState.IDLE, voice.telemetry.value.state)
        }
    }

    @Test
    fun terminalFailureDoesNotRetryButSilenceRechecksPermission() = runTest {
        shadowOf(app).grantPermissions(RECORD_AUDIO)
        voice().use { voice ->
            voice.startListening()
            main.idle()
            val recognizer = shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer())
            recognizer.triggerOnError(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS)
            advanceTimeBy(4000)
            main.idle()
            assertEquals(VoiceState.ERROR, voice.telemetry.value.state)
            assertTrue(voice.lastError.value.orEmpty().contains("permission"))
            assertTrue(recognizer.isDestroyed)
            voice.startListening()
            main.idle()
            shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer()).triggerOnError(SpeechRecognizer.ERROR_NO_MATCH)
            assertEquals(VoiceState.LISTENING, voice.telemetry.value.state)
            shadowOf(app).denyPermissions(RECORD_AUDIO)
            advanceTimeBy(301)
            runCurrent()
            main.idle()
            assertEquals(VoiceState.ERROR, voice.telemetry.value.state)
            assertTrue(voice.lastError.value.orEmpty().contains("permission"))
        }
    }

    @Test
    fun stoppingCancelsPendingAutomaticRestart() = runTest {
        shadowOf(app).grantPermissions(RECORD_AUDIO)
        voice().use { voice ->
            voice.startListening()
            main.idle()
            val recognizer = shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer())
            recognizer.triggerOnError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
            voice.stopListening()
            assertTrue(recognizer.isDestroyed)
            shadowOf(app).denyPermissions(RECORD_AUDIO)
            advanceTimeBy(5000)
            main.idle()
            assertEquals(VoiceState.IDLE, voice.telemetry.value.state)
            assertNull(voice.lastError.value)
        }
    }
}
