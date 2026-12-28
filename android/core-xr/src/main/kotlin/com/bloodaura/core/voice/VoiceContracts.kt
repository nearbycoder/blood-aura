package com.bloodaura.core.voice

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

/** Lifecycle of the on-device voice loop. */
@Serializable
enum class VoiceState {
    IDLE,
    LISTENING,
    THINKING,
    SPEAKING,
    CLONING,
    ERROR,
}

/** Word-level timestamp emitted by NeuTTS Mini 1 for karaoke captions. */
@Serializable
data class WordTiming(
    val index: Int,
    val text: String,
    val startSec: Double,
    val endSec: Double,
) {
    val durationSec: Double get() = (endSec - startSec).coerceAtLeast(0.0)

    fun isActiveAt(seconds: Double): Boolean = seconds >= startSec && seconds < endSec
}

/**
 * Live telemetry published by [AuraVoiceBridge] for the spatial orb,
 * karaoke-caption overlay and cinema/gaming HUDs.
 */
data class VoiceTelemetry(
    val state: VoiceState = VoiceState.IDLE,
    val partialTranscript: String = "",
    val assistantCaption: String = "",
    val activeWordIndex: Int = -1,
    val ttfaMs: Double = 0.0,
    val activeVoiceId: String = "amelia",
    val language: String = "en",
    val authConnected: Boolean = false,
    val waveformRms: Float = 0f,
)

/**
 * Contract implemented by `:feature-voice` / `:feature-openai` and consumed by
 * the app shell and the spatial workspace UI.
 */
interface AuraVoiceBridge {
    val telemetry: StateFlow<VoiceTelemetry>

    fun startListening()

    fun stopListening()

    /** Immediately interrupt TTS playback and start listening (barge-in). */
    fun bargeIn()

    suspend fun submitTextPrompt(text: String)

    fun launchOpenAiLogin()

    suspend fun setVoicePersona(voiceId: String, language: String, rate: Float)
}

/**
 * Optional add-on implemented by voice providers that support local
 * NeuTTS Mini 1 voice cloning from a 5–8 second 4-mic sample.
 */
interface AuraVoiceCloning {
    val supportsVoiceCloning: Boolean get() = true

    fun startVoiceClone(voiceName: String, language: String)

    fun cancelVoiceClone()

    /** Called after the OAuth redirect `bloodaura://auth/callback?...` completes. */
    fun onOAuthCallback(uri: String) {}
}

/** Safe no-op fallback used when no voice module is bound (previews/tests). */
class IdleAuraVoiceBridge(
    initial: VoiceTelemetry = VoiceTelemetry(),
) : AuraVoiceBridge {
    private val _telemetry = MutableStateFlow(initial)
    override val telemetry: StateFlow<VoiceTelemetry> = _telemetry

    override fun startListening() {
        _telemetry.value = _telemetry.value.copy(state = VoiceState.LISTENING, partialTranscript = "")
    }

    override fun stopListening() {
        _telemetry.value = _telemetry.value.copy(state = VoiceState.IDLE, partialTranscript = "")
    }

    override fun bargeIn() {
        _telemetry.value = _telemetry.value.copy(
            state = VoiceState.LISTENING,
            assistantCaption = "",
            activeWordIndex = -1,
            waveformRms = 0f,
        )
    }

    override suspend fun submitTextPrompt(text: String) {
        _telemetry.value = _telemetry.value.copy(
            state = VoiceState.SPEAKING,
            assistantCaption = "Voice module not bound. Prompt: $text",
            activeWordIndex = -1,
        )
    }

    override fun launchOpenAiLogin() {
        _telemetry.value = _telemetry.value.copy(
            state = VoiceState.ERROR,
            assistantCaption = "Voice module not bound. Install :feature-voice / :feature-openai.",
        )
    }

    override suspend fun setVoicePersona(voiceId: String, language: String, rate: Float) {
        _telemetry.value = _telemetry.value.copy(activeVoiceId = voiceId, language = language)
    }
}
