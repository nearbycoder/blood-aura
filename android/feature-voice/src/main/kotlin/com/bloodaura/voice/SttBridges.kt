package com.bloodaura.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.io.Closeable

/**
 * Pluggable local speech-to-text bridge (e.g. whisper.cpp / AICore / on-device
 * Gemma audio). When available, [AuraVoiceCapture] streams 4-mic PCM frames
 * straight into this interface for full local voice-to-voice.
 */
interface LocalSttBridge {
    val isAvailable: Boolean
    suspend fun transcribe(samples: ShortArray, sampleRate: Int, language: String): String
    fun release() {}
}

/**
 * Android system [SpeechRecognizer] adapter with partial results + RMS energy
 * callbacks. Runs on the main looper (framework requirement). Used when no local
 * STT bridge is installed.
 */
class AndroidSpeechRecognizerStt(private val context: Context) : Closeable {

    interface Callbacks {
        fun onPartial(text: String)
        fun onFinal(text: String)
        fun onRms(rms: Float)
        fun onError(message: String, recoverable: Boolean)
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val stateLock = Any()

    // The recognizer belongs to the main looper. The state lock protects callback ownership.
    private var recognizer: SpeechRecognizer? = null
    private var callbacks: Callbacks? = null
    private var generation = 0L
    private var recreateOnNextStart = false

    fun isAvailable(): Boolean = runCatching { SpeechRecognizer.isRecognitionAvailable(context) }.getOrDefault(false)

    fun start(language: String, callbacks: Callbacks) {
        val (token, replaceRecognizer) = synchronized(stateLock) {
            val replace = this.callbacks != null || recreateOnNextStart
            recreateOnNextStart = false
            this.callbacks = callbacks
            val nextToken = ++generation
            nextToken to replace
        }
        mainHandler.post {
            if (activeCallbacks(token) == null) return@post // Cancelled or replaced before the main looper ran.
            if (replaceRecognizer) {
                runCatching { recognizer?.cancel() }
                runCatching { recognizer?.destroy() }
                recognizer = null
            }
            if (recognizer == null) {
                recognizer = runCatching { SpeechRecognizer.createSpeechRecognizer(context) }.getOrNull()
            }
            val rec = recognizer
            if (rec == null) {
                clearCallbacks(token)?.onError("Speech recognition is not available on this device", false)
                return@post
            }
            if (activeCallbacks(token) == null) return@post
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag(language))
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, languageTag(language))
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 900L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 400L)
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
            }
            runCatching {
                rec.setRecognitionListener(listener(token))
                rec.startListening(intent)
            }.onFailure { error ->
                clearCallbacks(token)?.onError(error.message ?: "Could not start speech recognition", false)
            }
        }
    }

    fun stop() {
        val token = synchronized(stateLock) {
            if (callbacks == null) null else generation
        } ?: return
        mainHandler.post {
            if (activeCallbacks(token) == null) return@post
            runCatching { recognizer?.stopListening() }
        }
    }

    fun cancel() = endSession(destroy = false)

    override fun close() = endSession(destroy = true)

    private fun endSession(destroy: Boolean) {
        val token = synchronized(stateLock) {
            if (callbacks != null || destroy) recreateOnNextStart = true
            callbacks = null
            ++generation
        }
        val cleanup = Runnable {
            // A later start owns the recognizer now and handles replacing the old one.
            if (synchronized(stateLock) { token != generation }) return@Runnable
            runCatching { recognizer?.cancel() }
            if (destroy) {
                runCatching { recognizer?.destroy() }
                recognizer = null
            }
        }
        if (Looper.myLooper() === mainHandler.looper) cleanup.run() else mainHandler.post(cleanup)
    }

    private fun activeCallbacks(token: Long): Callbacks? = synchronized(stateLock) {
        if (generation == token) callbacks else null
    }

    private fun clearCallbacks(token: Long): Callbacks? = synchronized(stateLock) {
        if (generation != token) return@synchronized null
        val current = callbacks
        callbacks = null
        generation++
        current
    }

    private fun listener(token: Long) = object : RecognitionListener {
        private val active: Callbacks? get() = activeCallbacks(token)

        override fun onReadyForSpeech(params: Bundle?) = Unit
        override fun onBeginningOfSpeech() = Unit
        override fun onRmsChanged(rmsdB: Float) {
            active?.onRms(((rmsdB + 2f) / 12f).coerceIn(0f, 1f))
        }

        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = Unit

        override fun onError(error: Int) {
            val cb = clearCallbacks(token) ?: return
            val recoverable = error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
            cb.onError(errorMessage(error), recoverable)
        }

        override fun onResults(results: Bundle?) {
            val cb = clearCallbacks(token) ?: return
            val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
            if (text.isNotBlank()) cb.onFinal(text.trim()) else cb.onError("No speech recognised", true)
        }

        override fun onPartialResults(partialResults: Bundle?) {
            val cb = active ?: return
            val text = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
            if (text.isNotBlank()) cb.onPartial(text.trim())
        }

        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    companion object {
        fun languageTag(language: String): String = when (language.trim().lowercase()) {
            "en-gb" -> "en-GB"
            "de" -> "de-DE"
            "es" -> "es-ES"
            "fr" -> "fr-FR"
            "it" -> "it-IT"
            "ja" -> "ja-JP"
            "ko" -> "ko-KR"
            "pt" -> "pt-BR"
            "zh" -> "zh-CN"
            else -> "en-US"
        }

        fun errorMessage(error: Int): String = when (error) {
            SpeechRecognizer.ERROR_AUDIO -> "Audio recording error"
            SpeechRecognizer.ERROR_CLIENT -> "Speech recognizer client error"
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission is required"
            SpeechRecognizer.ERROR_NETWORK -> "Speech recognition network error"
            SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Speech recognition network timeout"
            SpeechRecognizer.ERROR_NO_MATCH -> "No speech match"
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Speech recognizer busy"
            SpeechRecognizer.ERROR_SERVER -> "Speech recognition server error"
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No speech detected"
            else -> "Speech recognition error $error"
        }
    }
}
