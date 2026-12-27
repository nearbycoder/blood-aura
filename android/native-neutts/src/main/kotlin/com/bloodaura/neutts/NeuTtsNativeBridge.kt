package com.bloodaura.neutts

import java.io.Closeable

/**
 * Callback invoked synchronously from the native synthesis thread.
 *
 * Returning `false` from [onAudio] stops synthesis on the next chunk (used for
 * instant barge-in when the user starts speaking over the assistant).
 */
interface NeuTtsStreamCallbacks {
    fun onAudio(samples: FloatArray): Boolean
    fun onWord(index: Int, word: String, startSec: Double, endSec: Double)
}

/** Raw JNI entry points. Kept internal so all lifetime handling goes through [NeuTtsNativeBridge]. */
internal object NeuTtsJni {
    init {
        System.loadLibrary("bloodaura_neutts")
    }

    external fun nativeGetSampleRate(): Int
    external fun nativeVersion(): String
    external fun nativeLastError(): String
    external fun nativeHasNativeEngine(): Boolean
    external fun nativeOpenModel(
        backbonePath: String,
        decoderPath: String,
        dataDir: String,
        nThreads: Int,
        telemetry: Boolean,
    ): Long
    external fun nativeCloseModel(handle: Long)
    external fun nativeSupportsLanguage(handle: Long, language: String): Boolean
    external fun nativeModelCompute(handle: Long): Int
    external fun nativeOpenVoice(
        modelHandle: Long,
        voicePath: String,
        transcript: String,
        language: String,
    ): Long
    external fun nativeCloseVoice(modelHandle: Long, voiceHandle: Long)
    external fun nativeSynthesizeStream(
        modelHandle: Long,
        voiceHandle: Long,
        text: String,
        language: String,
        seed: Long,
        callback: NeuTtsStreamCallbacks?,
    ): Int
    external fun nativeVoiceCreate(
        modelHandle: Long,
        encoderPath: String,
        samples: FloatArray,
        sampleRate: Int,
        transcript: String,
        language: String,
        outPath: String,
    ): Int
    external fun nativeRequestCancel()
}

class NeuTtsException(val statusCode: Int, message: String) : RuntimeException(message)

/**
 * Safe lifecycle wrapper around the NeuTTS Mini 1 JNI library.
 *
 * Every native handle is owned by exactly one [NativeModel] / [NativeVoice] and
 * closed deterministically. [isNativeEngineAvailable] reports whether the real
 * `libneutts.so` (prefab `neutts.aar`) is linked or the deterministic fallback
 * synthesizer is compiled in.
 */
object NeuTtsNativeBridge {

    const val SAMPLE_RATE: Int = 24000

    private val libraryAvailable: Boolean by lazy {
        runCatching { NeuTtsJni.nativeGetSampleRate() == SAMPLE_RATE }.getOrDefault(false)
    }

    val isLibraryLoaded: Boolean
        get() = libraryAvailable

    val isNativeEngineAvailable: Boolean
        get() = if (libraryAvailable) runCatching { NeuTtsJni.nativeHasNativeEngine() }.getOrDefault(false) else false

    val engineName: String
        get() = if (isNativeEngineAvailable) "NeuTTS Mini 1 (native)" else "NeuTTS Mini 1 (fallback synth)"

    fun version(): String =
        if (libraryAvailable) runCatching { NeuTtsJni.nativeVersion() }.getOrDefault("unavailable") else "unavailable"

    fun lastError(): String =
        if (libraryAvailable) runCatching { NeuTtsJni.nativeLastError() }.getOrDefault("") else "native library not loaded"

    fun requestCancel() {
        if (libraryAvailable) runCatching { NeuTtsJni.nativeRequestCancel() }
    }

    fun statusName(statusCode: Int): String = when (statusCode) {
        0 -> "OK"
        1 -> "INVALID_ARG"
        2 -> "NOT_FOUND"
        3 -> "INVALID_MODEL"
        4 -> "INVALID_VOICE"
        5 -> "UNSUPPORTED_LANGUAGE"
        6 -> "OUT_OF_MEMORY"
        7 -> "INTERNAL"
        else -> "UNKNOWN($statusCode)"
    }

    fun openModel(
        backbonePath: String,
        decoderPath: String,
        dataDir: String,
        nThreads: Int = 0,
        telemetry: Boolean = false,
    ): NativeModel {
        check(libraryAvailable) { "libbloodaura_neutts.so is not loaded on this ABI/device" }
        val handle = NeuTtsJni.nativeOpenModel(backbonePath, decoderPath, dataDir, nThreads, telemetry)
        if (handle == 0L) {
            throw NeuTtsException(-1, "neutts_model_open failed: ${lastError().ifBlank { "unknown error" }}")
        }
        return NativeModel(handle)
    }

    internal fun openVoice(model: NativeModel, voicePath: String, transcript: String, language: String): NativeVoice {
        check(model.isOpen) { "NeuTTS model is already closed" }
        val handle = NeuTtsJni.nativeOpenVoice(model.handle, voicePath, transcript, language)
        if (handle == 0L) {
            throw NeuTtsException(-1, "neutts_voice_open failed: ${lastError().ifBlank { "unknown error" }}")
        }
        return NativeVoice(model, handle)
    }

    internal fun closeVoice(model: NativeModel, voice: NativeVoice) {
        if (!voice.markClosed()) return
        runCatching { NeuTtsJni.nativeCloseVoice(model.handle, voice.handle) }
    }

    internal fun synthesizeStream(
        model: NativeModel,
        voice: NativeVoice,
        text: String,
        language: String,
        seed: Long,
        callbacks: NeuTtsStreamCallbacks?,
    ): Int {
        check(model.isOpen) { "NeuTTS model is closed" }
        check(voice.isOpen) { "NeuTTS voice is closed" }
        return NeuTtsJni.nativeSynthesizeStream(model.handle, voice.handle, text, language, seed, callbacks)
    }

    internal fun createVoice(
        model: NativeModel,
        encoderPath: String,
        samples: FloatArray,
        sampleRate: Int,
        transcript: String,
        language: String,
        outPath: String,
    ): Int {
        check(model.isOpen) { "NeuTTS model is closed" }
        return NeuTtsJni.nativeVoiceCreate(model.handle, encoderPath, samples, sampleRate, transcript, language, outPath)
    }

    class NativeModel internal constructor(internal val handle: Long) : Closeable {
        @Volatile
        private var closed = false

        val isOpen: Boolean
            get() = !closed && handle != 0L

        val computeBackend: String
            get() = if (!isOpen) "closed" else when (runCatching { NeuTtsJni.nativeModelCompute(handle) }.getOrDefault(0)) {
                2 -> "neural_engine"
                1 -> "cpu_loading"
                else -> "cpu"
            }

        fun supportsLanguage(language: String): Boolean =
            isOpen && runCatching { NeuTtsJni.nativeSupportsLanguage(handle, language) }.getOrDefault(false)

        fun openVoice(voicePath: String, transcript: String, language: String): NativeVoice =
            NeuTtsNativeBridge.openVoice(this, voicePath, transcript, language)

        override fun close() {
            if (closed) return
            closed = true
            runCatching { NeuTtsJni.nativeCloseModel(handle) }
        }
    }

    class NativeVoice internal constructor(
        private val model: NativeModel,
        internal val handle: Long,
    ) : Closeable {
        @Volatile
        private var closed = false

        val isOpen: Boolean
            get() = !closed && handle != 0L

        internal fun markClosed(): Boolean {
            if (closed) return false
            closed = true
            return true
        }

        override fun close() {
            NeuTtsNativeBridge.closeVoice(model, this)
        }
    }
}
