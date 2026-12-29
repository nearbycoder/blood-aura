package com.bloodaura.voice

import android.app.Application
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import com.bloodaura.neutts.NeuTtsEngineState
import com.bloodaura.neutts.NeuTtsEvent
import com.bloodaura.neutts.NeuTtsSynthesisRequest
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowTextToSpeech
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AndroidDeviceSpeechTest {
    private val speech = AndroidDeviceSpeech(RuntimeEnvironment.getApplication())
    private val request = NeuTtsSynthesisRequest("Opened Aura Solar.", language = "en-US")

    @After fun close() = speech.close()

    private fun voice(
        name: String,
        locale: Locale = Locale.US,
        network: Boolean = false,
        features: Set<String> = emptySet(),
        quality: Int = Voice.QUALITY_NORMAL,
    ) = Voice(name, locale, quality, Voice.LATENCY_NORMAL, network, features)

    @Test fun requiresAnInstalledLocalVoiceInTheRequestedLanguage() {
        val missing = voice("missing", features = setOf(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED))
        val online = voice("remote", network = true, quality = Voice.QUALITY_VERY_HIGH)
        val wrongLanguage = voice("other", locale = Locale.GERMAN)
        val excluded = setOf(missing, online, wrongLanguage)
        assertNull(installedVoice(excluded, Locale.US))
        val local = voice("local")
        assertEquals(local, installedVoice(excluded + local, Locale.US))
        assertEquals(wrongLanguage, installedVoice(excluded, Locale.GERMANY))
    }

    @Test fun preferExactLocaleThenQualityAndStableName() {
        val voices = setOf(
            voice("wrong-region", Locale.UK, quality = Voice.QUALITY_VERY_HIGH),
            voice("standard"), voice("second", quality = Voice.QUALITY_HIGH),
            voice("first", quality = Voice.QUALITY_HIGH),
        )
        assertEquals("first", installedVoice(voices, Locale.US)?.name)
        assertEquals("wrong-region", installedVoice(voices, Locale.UK)?.name)
    }

    @Test fun blankOrMutedRequestDoesNotBindOrPlay() = runBlocking {
        assertTrue(speech.speak(request.copy(text = "  ")).toList().isEmpty())
        assertTrue(speech.speak(request.copy(playAudio = false)).toList().isEmpty())
        assertNull(ShadowTextToSpeech.getLastTextToSpeechInstance())
    }

    private suspend fun initialize(): ShadowTextToSpeech {
        awaitCondition { ShadowTextToSpeech.getLastTextToSpeechInstance() != null }
        val service = shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance())
        awaitCondition { service.onInitListener != null }
        service.onInitListener.onInit(TextToSpeech.SUCCESS)
        return service
    }

    @Test fun missingVoiceKeepsCaptionsWithoutTryingAnOnlineDefault() = runBlocking {
        ShadowTextToSpeech.addVoice(voice("remote", network = true))
        val events = async { speech.speak(request).toList() }
        val service = initialize()
        assertTrue(withTimeout(5_000) { events.await() }.isEmpty())
        assertNull(service.lastSpokenText)
        assertNull(speech.telemetry.value)
    }

    @Test fun localPlaybackCompletesWithTelemetryAndReleasesTheService() = runBlocking {
        ShadowTextToSpeech.addVoice(voice("installed"))
        val events = async { speech.speak(request).toList() }
        val service = initialize()
        awaitCondition {
            shadowOf(Looper.getMainLooper()).idle()
            events.isCompleted
        }
        val completed = events.await().filterIsInstance<NeuTtsEvent.Completed>().single()
        assertEquals(request.text, service.lastSpokenText)
        assertEquals("installed", completed.telemetry.voiceId)
        assertEquals(3, completed.telemetry.wordCount)
        assertEquals(completed.telemetry, speech.telemetry.value)
        speech.releaseService()
        assertTrue(service.isShutdown)
    }

    @Test fun consecutiveSentencesReuseTheServiceAndRespectLanguageChanges() = runBlocking {
        ShadowTextToSpeech.addVoice(voice("english"))
        ShadowTextToSpeech.addVoice(voice("french", Locale.FRANCE))
        val chunks = async {
            listOf("en", "en", "fr").map { language ->
                val events = speech.speak(request.copy(language = language)).toList()
                events.filterIsInstance<NeuTtsEvent.Completed>().single().telemetry.voiceId
            }
        }
        val service = initialize()
        awaitCondition {
            shadowOf(Looper.getMainLooper()).idle()
            chunks.isCompleted
        }
        assertEquals(listOf("english", "english", "french"), chunks.await())
        assertSame(service, shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance()))
    }

    @Test fun stoppingWhileTheServiceInitializesReturnsPromptlyAndKeepsTheNextRequest() = runBlocking {
        ShadowTextToSpeech.addVoice(voice("installed"))
        val cancelled = async { speech.speak(request).toList() }
        awaitCondition { ShadowTextToSpeech.getLastTextToSpeechInstance() != null }
        val service = shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance())
        awaitCondition { service.onInitListener != null }
        speech.stopAndFlush()
        assertTrue(withTimeout(1_000) { cancelled.await() }.isEmpty())
        assertNull(service.lastSpokenText)
        assertNull(speech.telemetry.value)
        assertEquals(NeuTtsEngineState.Unloaded, speech.state.value)

        val next = async { speech.speak(request).toList() }
        service.onInitListener.onInit(TextToSpeech.SUCCESS)
        awaitCondition {
            shadowOf(Looper.getMainLooper()).idle()
            next.isCompleted
        }
        assertEquals(request.text, service.lastSpokenText)
        assertEquals("installed", next.await().filterIsInstance<NeuTtsEvent.Completed>().single().telemetry.voiceId)
    }

    @Test fun interruptionDoesNotReportCompletionOrPlayLateCallbacks() = runBlocking {
        ShadowTextToSpeech.addVoice(voice("installed"))
        val events = async { speech.speak(request).toList() }
        val service = initialize()
        awaitCondition { service.lastSpokenText != null || events.isCompleted }
        speech.stopAndFlush()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(service.isStopped)
        assertFalse(withTimeout(5_000) { events.await() }.any { it is NeuTtsEvent.Completed })
        assertNull(speech.telemetry.value)
    }
}
