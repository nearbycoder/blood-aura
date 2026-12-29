package com.bloodaura.neutts

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.ClosedSendChannelException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToLong

/** Thin seam over [NeuTtsNativeBridge] so lifecycle/cancellation logic is testable on the JVM. */
internal interface NeuTtsEngineNative {
    val isLibraryLoaded: Boolean
    val isNativeEngineAvailable: Boolean
    val engineName: String
    fun version(): String
    fun lastError(): String
    fun statusName(statusCode: Int): String
    fun requestCancel()
    fun openModel(
        backbonePath: String,
        decoderPath: String,
        dataDir: String,
        nThreads: Int,
        telemetry: Boolean,
    ): NeuTtsNativeBridge.NativeModel

    fun openVoice(
        model: NeuTtsNativeBridge.NativeModel,
        voicePath: String,
        transcript: String,
        language: String,
    ): NeuTtsNativeBridge.NativeVoice

    fun synthesizeStream(
        model: NeuTtsNativeBridge.NativeModel,
        voice: NeuTtsNativeBridge.NativeVoice,
        text: String,
        language: String,
        seed: Long,
        callbacks: NeuTtsStreamCallbacks?,
    ): Int

    fun createVoice(
        model: NeuTtsNativeBridge.NativeModel,
        encoderPath: String,
        samples: FloatArray,
        sampleRate: Int,
        transcript: String,
        language: String,
        outPath: String,
    ): Int
}

private object SystemNeuTtsEngineNative : NeuTtsEngineNative {
    override val isLibraryLoaded: Boolean
        get() = NeuTtsNativeBridge.isLibraryLoaded
    override val isNativeEngineAvailable: Boolean
        get() = NeuTtsNativeBridge.isNativeEngineAvailable
    override val engineName: String
        get() = NeuTtsNativeBridge.engineName

    override fun version(): String = NeuTtsNativeBridge.version()
    override fun lastError(): String = NeuTtsNativeBridge.lastError()
    override fun statusName(statusCode: Int): String = NeuTtsNativeBridge.statusName(statusCode)
    override fun requestCancel() = NeuTtsNativeBridge.requestCancel()

    override fun openModel(
        backbonePath: String,
        decoderPath: String,
        dataDir: String,
        nThreads: Int,
        telemetry: Boolean,
    ): NeuTtsNativeBridge.NativeModel =
        NeuTtsNativeBridge.openModel(backbonePath, decoderPath, dataDir, nThreads, telemetry)

    override fun openVoice(
        model: NeuTtsNativeBridge.NativeModel,
        voicePath: String,
        transcript: String,
        language: String,
    ): NeuTtsNativeBridge.NativeVoice =
        NeuTtsNativeBridge.openVoice(model, voicePath, transcript, language)

    override fun synthesizeStream(
        model: NeuTtsNativeBridge.NativeModel,
        voice: NeuTtsNativeBridge.NativeVoice,
        text: String,
        language: String,
        seed: Long,
        callbacks: NeuTtsStreamCallbacks?,
    ): Int = NeuTtsNativeBridge.synthesizeStream(model, voice, text, language, seed, callbacks)

    override fun createVoice(
        model: NeuTtsNativeBridge.NativeModel,
        encoderPath: String,
        samples: FloatArray,
        sampleRate: Int,
        transcript: String,
        language: String,
        outPath: String,
    ): Int = NeuTtsNativeBridge.createVoice(
        model, encoderPath, samples, sampleRate, transcript, language, outPath,
    )
}

data class NeuTtsWordTiming(
    val index: Int,
    val word: String,
    val startMs: Long,
    val endMs: Long,
)

data class NeuTtsTelemetry(
    val voiceId: String,
    val language: String,
    val ttfaMs: Long,
    val generationMs: Long,
    val audioDurationMs: Long,
    val realTimeFactor: Float,
    val chunkCount: Int,
    val wordCount: Int,
    val cancelled: Boolean,
    val engine: String,
    val usingFallback: Boolean,
    val statusCode: Int,
)

data class NeuTtsSynthesisRequest(
    val text: String,
    val language: String? = null,
    val voiceId: String? = null,
    val seed: Long = 0L,
    val speechRate: Float = 1f,
    val playAudio: Boolean = true,
)

sealed interface NeuTtsEvent {
    data class AudioChunk(val samples: FloatArray, val sampleRate: Int, val sequence: Int) : NeuTtsEvent
    data class Word(val timing: NeuTtsWordTiming) : NeuTtsEvent
    data class Completed(val telemetry: NeuTtsTelemetry) : NeuTtsEvent
    data class Failed(val statusCode: Int, val message: String) : NeuTtsEvent
}

sealed interface NeuTtsEngineState {
    data object Unloaded : NeuTtsEngineState
    data object Loading : NeuTtsEngineState
    data class Ready(
        val voiceId: String,
        val language: String,
        val usingFallback: Boolean,
        val engineVersion: String,
    ) : NeuTtsEngineState
    data class Speaking(val voiceId: String, val language: String, val text: String) : NeuTtsEngineState
    data class Error(val message: String) : NeuTtsEngineState
}

/**
 * High-level streaming on-device TTS engine for NeuTTS Mini 1.
 *
 * - Streams 24 kHz mono float PCM chunks to [NeuTtsAudioPlayer] as they are generated.
 * - Emits word-level timings ([NeuTtsEvent.Word]) for XREAL Aura spatial captions.
 * - Tracks TTFA (time-to-first-audio), audio duration and real-time factor.
 * - Supports voice switching (22 stock voices in 9 languages + cloned `.mtv`).
 * - Supports 5-8 s on-device voice cloning from Aura's 4-mic array capture.
 * - [stopAndFlush] gives instant barge-in (<10 ms audio flush + callback stop).
 *
 * All native calls run on one dedicated thread because `neutts_model` calls must
 * not overlap.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NeuTtsEngine internal constructor(
    private val modelManager: NeuTtsModelManager,
    private val audioPlayer: NeuTtsAudioPlayer,
    private val native: NeuTtsEngineNative,
    private val nThreads: Int = 0,
    private val enableTelemetry: Boolean = false,
) : Closeable {

    constructor(
        modelManager: NeuTtsModelManager,
        audioPlayer: NeuTtsAudioPlayer = NeuTtsAudioPlayer(),
        nThreads: Int = 0,
        enableTelemetry: Boolean = false,
    ) : this(modelManager, audioPlayer, SystemNeuTtsEngineNative, nThreads, enableTelemetry)

    @Volatile private var synthesisThread: Thread? = null
    private val synthesisDispatcher: ExecutorCoroutineDispatcher =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "bloodaura-neutts-synth").apply {
                isDaemon = true
                synthesisThread = this
            }
        }.asCoroutineDispatcher()
    private val closed = AtomicBoolean(false)

    private val _state = MutableStateFlow<NeuTtsEngineState>(NeuTtsEngineState.Unloaded)
    val state: StateFlow<NeuTtsEngineState> = _state.asStateFlow()

    private val _telemetry = MutableStateFlow<NeuTtsTelemetry?>(null)
    val telemetry: StateFlow<NeuTtsTelemetry?> = _telemetry.asStateFlow()

    private val _activeVoiceId = MutableStateFlow(NeuTtsCatalog.voices.first().id)
    val activeVoiceId: StateFlow<String> = _activeVoiceId.asStateFlow()

    private val _language = MutableStateFlow("en")
    val language: StateFlow<String> = _language.asStateFlow()

    private val _clonedVoices = MutableStateFlow<List<NeuTtsVoice>>(emptyList())
    val clonedVoices: StateFlow<List<NeuTtsVoice>> = _clonedVoices.asStateFlow()

    @Volatile
    private var model: NeuTtsNativeBridge.NativeModel? = null

    @Volatile
    private var voice: NeuTtsNativeBridge.NativeVoice? = null

    @Volatile
    private var currentVoice: NeuTtsVoice? = null

    // Copying assets suspends on IO. Without a lock, every cold caller on
    // this single-thread dispatcher could resume and open another model.
    private val loadMutex = Mutex()
    private var bundledAssetsPrepared: Boolean = false

    // Capture the interruption count before queuing work. A stop discards
    // current and queued sentences but does not affect subsequently collected speech.
    private val currentGeneration = AtomicLong(0L)
    private val activeSpeech = AtomicReference<Job?>(null)

    /** Fallback engine name and version are resolved lazily to avoid loading JNI on JVM unit tests. */
    val isNativeEngineAvailable: Boolean
        get() = native.isNativeEngineAvailable

    val isLoaded: Boolean
        get() = model?.isOpen == true && voice?.isOpen == true

    private fun restoreStateAfterCancellation(previous: NeuTtsEngineState) {
        _state.value = when {
            isLoaded -> readyState()
            previous is NeuTtsEngineState.Error -> previous
            previous is NeuTtsEngineState.Unloaded -> previous
            else -> NeuTtsEngineState.Unloaded
        }
    }

    init {
        refreshClonedVoices()
    }

    val allVoices: List<NeuTtsVoice>
        get() = NeuTtsCatalog.voices + _clonedVoices.value

    fun refreshClonedVoices() {
        _clonedVoices.value = NeuTtsCatalog.parseClonedVoices(modelManager.clonedVoicesDir)
    }

    /** Copies bundled assets and opens the model + voice. Safe to call repeatedly. */
    suspend fun load(
        voiceId: String = _activeVoiceId.value,
        language: String = _language.value,
    ): Result<Unit> = withContext(synthesisDispatcher) {
        val previousState = _state.value
        try {
            loadInternal(voiceId, language)
            Result.success(Unit)
        } catch (c: CancellationException) {
            restoreStateAfterCancellation(previousState)
            throw c
        } catch (error: Throwable) {
            _state.value = NeuTtsEngineState.Error(error.message ?: "Failed to load NeuTTS Mini 1")
            Result.failure(error)
        }
    }

    private suspend fun loadInternal(voiceId: String?, language: String?): NeuTtsVoice = loadMutex.withLock {
        currentCoroutineContext().ensureActive()
        if (closed.get()) throw CancellationException("NeuTTS is closed")
        if (!native.isLibraryLoaded) {
            throw NeuTtsException(-1, "libbloodaura_neutts.so is not available on this device/ABI.")
        }
        if (model == null) {
            _state.value = NeuTtsEngineState.Loading
            val nativeEngine = native.isNativeEngineAvailable
            val backbone = modelManager.backboneFile
            val decoder = modelManager.decoderFile
            if (nativeEngine) {
                if (!bundledAssetsPrepared) {
                    // The model-free fallback synthesizer needs no APK assets or
                    // install lock; native weights need data files copied once.
                    modelManager.ensureBundledAssets()
                    currentCoroutineContext().ensureActive()
                    if (closed.get()) throw CancellationException("NeuTTS is closed")
                    bundledAssetsPrepared = true
                }
                if (!backbone.isFile || !decoder.isFile) {
                    throw NeuTtsException(
                        -1,
                        "NeuTTS Mini 1 model files are missing. Open Settings → Voice and account → Natural voice and enter your Hugging Face read token after accepting the license.",
                    )
                }
            }
            currentCoroutineContext().ensureActive()
            val openedModel = native.openModel(
                backbonePath = backbone.absolutePath,
                decoderPath = decoder.absolutePath,
                dataDir = modelManager.dataDir.absolutePath,
                nThreads = nThreads,
                telemetry = enableTelemetry,
            )
            try {
                currentCoroutineContext().ensureActive()
            } catch (c: CancellationException) {
                runCatching { openedModel.close() }
                throw c
            }
            model = openedModel
        }
        val normalizedLanguage = NeuTtsCatalog.normalizeLanguage(language ?: _language.value)
        val target = resolveAvailableVoice(voiceId, normalizedLanguage)
        val m = model ?: throw NeuTtsException(-1, "NeuTTS model is not open")
        if (currentVoice?.id != target.id || voice?.isOpen != true) {
            if (native.isNativeEngineAvailable) {
                val file = modelManager.voiceFile(target)
                if (!file.isFile) {
                    if (target.isCloned) {
                        throw NeuTtsException(-1, "Cloned voice file is missing: ${file.name}")
                    }
                    throw NeuTtsException(
                        -1,
                        "Voice '${target.id}.mtv' is not installed. Download missing voices in Settings → Voice and account → Natural voice.",
                    )
                }
            }
            currentCoroutineContext().ensureActive()
            val path = modelManager.voiceFile(target).absolutePath
            val openedVoice = native.openVoice(m, path, target.transcript, target.language)
            try {
                currentCoroutineContext().ensureActive()
            } catch (c: CancellationException) {
                runCatching { openedVoice.close() }
                throw c
            }
            val previousVoice = voice
            voice = openedVoice
            currentVoice = target
            if (previousVoice !== openedVoice) runCatching { previousVoice?.close() }
        }
        _activeVoiceId.value = target.id
        _language.value = normalizedLanguage
        _state.value = readyState()
        target
    }

    private fun resolveAvailableVoice(voiceId: String?, language: String): NeuTtsVoice {
        val requestedId = voiceId?.trim()?.lowercase()
        if (!requestedId.isNullOrEmpty()) {
            _clonedVoices.value.firstOrNull { it.id == requestedId }?.let { return it }
        }
        return NeuTtsCatalog.resolveVoice(requestedId, language)
    }

    private fun readyState(): NeuTtsEngineState.Ready {
        val usingFallback = !native.isNativeEngineAvailable
        return NeuTtsEngineState.Ready(
            voiceId = currentVoice?.id ?: _activeVoiceId.value,
            language = _language.value,
            usingFallback = usingFallback,
            engineVersion = native.version(),
        )
    }

    /** Switches the active voice and/or language (opens a new `neutts_voice`). */
    suspend fun setVoice(voiceId: String, language: String? = null): Result<Unit> = withContext(synthesisDispatcher) {
        val previousState = _state.value
        try {
            loadInternal(voiceId, language ?: _language.value)
            Result.success(Unit)
        } catch (c: CancellationException) {
            restoreStateAfterCancellation(previousState)
            throw c
        } catch (error: Throwable) {
            _state.value = NeuTtsEngineState.Error(error.message ?: "Failed to switch NeuTTS voice")
            Result.failure(error)
        }
    }

    suspend fun setLanguage(language: String): Result<Unit> {
        val normalized = NeuTtsCatalog.normalizeLanguage(language)
        val current = currentVoice
        val targetVoiceId = if (current != null && NeuTtsCatalog.baseLanguage(current.language) == NeuTtsCatalog.baseLanguage(normalized) && !current.isCloned) {
            current.id
        } else {
            NeuTtsCatalog.language(NeuTtsCatalog.baseLanguage(normalized)).defaultVoiceId
        }
        return setVoice(targetVoiceId, normalized)
    }

    suspend fun warmUp() {
        load()
    }

    /**
     * Streams synthesis of [request].
     *
     * Collectors receive [NeuTtsEvent.Word] timings (for spatial captions) and
     * [NeuTtsEvent.Completed] telemetry. Subtitle consumers do not need to handle
     * [NeuTtsEvent.AudioChunk] — audio is already played through [NeuTtsAudioPlayer]
     * unless `playAudio == false`.
     */
    fun speak(request: NeuTtsSynthesisRequest): Flow<NeuTtsEvent> = channelFlow {
        if (closed.get()) return@channelFlow
        val generationId = currentGeneration.get()
        launch(synthesisDispatcher) {
            if (generationId != currentGeneration.get() || closed.get()) return@launch
            val job = coroutineContext.job
            val previousState = _state.value
            var playbackStarted = false

            fun handleCancelled() {
                if (playbackStarted && request.playAudio && generationId == currentGeneration.get()) {
                    runCatching { audioPlayer.stopAndFlush() }
                }
                restoreStateAfterCancellation(previousState)
            }

            try {
                val targetLanguage = NeuTtsCatalog.normalizeLanguage(request.language ?: _language.value)
                val targetVoice: NeuTtsVoice = try {
                    if (model == null || voice == null || !voice!!.isOpen) {
                        loadInternal(request.voiceId ?: _activeVoiceId.value, targetLanguage)
                    } else {
                        val requested = resolveAvailableVoice(request.voiceId ?: _activeVoiceId.value, targetLanguage)
                        if (requested.id != currentVoice?.id) {
                            loadInternal(requested.id, targetLanguage)
                        } else {
                            _language.value = targetLanguage
                            requested
                        }
                    }
                } catch (c: CancellationException) {
                    throw c
                } catch (t: Throwable) {
                    val message = t.message ?: "Failed to prepare NeuTTS Mini 1"
                    if (job.isActive && currentGeneration.get() == generationId) {
                        _state.value = NeuTtsEngineState.Error(message)
                        send(NeuTtsEvent.Failed(-1, message))
                    } else {
                        handleCancelled()
                    }
                    return@launch
                }

                if (!job.isActive || currentGeneration.get() != generationId) {
                    handleCancelled()
                    return@launch
                }

                val m = model
                val v = voice
                if (m == null || v == null) {
                    if (job.isActive && currentGeneration.get() == generationId) {
                        _state.value = NeuTtsEngineState.Error("NeuTTS model is not loaded")
                        send(NeuTtsEvent.Failed(-1, "NeuTTS model is not loaded"))
                    }
                    return@launch
                }

                val startedNanos = System.nanoTime()
                var firstAudioNanos = 0L
                var totalFrames = 0L
                var chunkCount = 0
                var wordCount = 0
                var cancelled = false

                activeSpeech.set(job)
                if (generationId != currentGeneration.get()) return@launch handleCancelled()
                if (request.playAudio) audioPlayer.setSpeed(request.speechRate)
                playbackStarted = true
                _state.value = NeuTtsEngineState.Speaking(targetVoice.id, targetLanguage, request.text)

                val callbacks = object : NeuTtsStreamCallbacks {
                    private fun isActiveCall(): Boolean =
                        job.isActive && generationId == currentGeneration.get()

                    // Native callbacks cannot suspend. A slow collector can fill
                    // the bounded flow buffer. Wait only on the synthesis worker,
                    // with a cancellable parent so an interruption unblocks it.
                    private fun deliver(event: NeuTtsEvent): Boolean {
                        if (!isActiveCall()) return false
                        val sent = trySend(event)
                        if (sent.isSuccess) return true
                        if (sent.isClosed) return false
                        return try {
                            runBlocking(job) { send(event) }
                            true
                        } catch (_: CancellationException) {
                            false
                        } catch (_: ClosedSendChannelException) {
                            false
                        }
                    }

                    override fun onAudio(samples: FloatArray): Boolean {
                        if (!isActiveCall()) {
                            cancelled = true
                            return false
                        }
                        if (firstAudioNanos == 0L) firstAudioNanos = System.nanoTime()
                        totalFrames += samples.size.toLong()
                        if (request.playAudio) {
                            val written = audioPlayer.write(samples)
                            if (written <= 0) {
                                cancelled = true
                                return false
                            }
                        }
                        val sequence = chunkCount++
                        return deliver(NeuTtsEvent.AudioChunk(samples, NeuTtsNativeBridge.SAMPLE_RATE, sequence))
                    }

                    override fun onWord(index: Int, word: String, startSec: Double, endSec: Double) {
                        if (!isActiveCall()) return
                        wordCount++
                        val timing = NeuTtsWordTiming(
                            index = index,
                            word = word,
                            startMs = (startSec * 1000.0).roundToLong().coerceAtLeast(0L),
                            endMs = (endSec * 1000.0).roundToLong().coerceAtLeast(0L),
                        )
                        deliver(NeuTtsEvent.Word(timing))
                    }
                }

                val status = try {
                    native.synthesizeStream(
                        model = m,
                        voice = v,
                        text = request.text,
                        language = targetLanguage,
                        seed = request.seed,
                        callbacks = callbacks,
                    )
                } catch (c: CancellationException) {
                    throw c
                } catch (t: Throwable) {
                    val message = t.message ?: "NeuTTS synthesis failed"
                    if (job.isActive && currentGeneration.get() == generationId) {
                        _state.value = NeuTtsEngineState.Error(message)
                        send(NeuTtsEvent.Failed(-1, message))
                    } else {
                        handleCancelled()
                    }
                    return@launch
                }

                val finishedNanos = System.nanoTime()
                if (!job.isActive || generationId != currentGeneration.get()) return@launch handleCancelled()
                val firstAudio = if (firstAudioNanos > 0L) firstAudioNanos else finishedNanos
                val ttfaMs = ((firstAudio - startedNanos) / 1_000_000.0).roundToLong().coerceAtLeast(0L)
                val generationMs = ((finishedNanos - startedNanos) / 1_000_000.0).roundToLong().coerceAtLeast(0L)
                val audioDurationMs = totalFrames * 1000L / NeuTtsNativeBridge.SAMPLE_RATE.toLong()
                val rtf = if (audioDurationMs > 0L) generationMs.toFloat() / audioDurationMs.toFloat() else 0f
                val usingFallback = !native.isNativeEngineAvailable
                val telemetry = NeuTtsTelemetry(
                    voiceId = targetVoice.id,
                    language = targetLanguage,
                    ttfaMs = ttfaMs,
                    generationMs = generationMs,
                    audioDurationMs = audioDurationMs,
                    realTimeFactor = rtf,
                    chunkCount = chunkCount,
                    wordCount = wordCount,
                    cancelled = cancelled,
                    engine = native.engineName,
                    usingFallback = usingFallback,
                    statusCode = status,
                )
                _telemetry.value = telemetry

                if (status != 0) {
                    val message = "NeuTTS synthesis failed (${native.statusName(status)}): " +
                        native.lastError().ifBlank { "unknown error" }
                    if (generationId == currentGeneration.get()) {
                        _state.value = NeuTtsEngineState.Error(message)
                    }
                    send(NeuTtsEvent.Failed(status, message))
                    return@launch
                }

                if (generationId == currentGeneration.get()) {
                    _state.value = readyState()
                }
                send(NeuTtsEvent.Completed(telemetry))
            } catch (c: CancellationException) {
                handleCancelled()
                throw c
            } finally {
                activeSpeech.compareAndSet(job, null)
                if (request.playAudio) audioPlayer.resetSpeed()
            }
        }
    }

    /** Convenience: speak [request] to completion and return telemetry. */
    suspend fun speakToCompletion(request: NeuTtsSynthesisRequest): NeuTtsTelemetry? {
        var result: NeuTtsTelemetry? = null
        speak(request).collect { event ->
            if (event is NeuTtsEvent.Completed) result = event.telemetry
        }
        return result
    }

    /**
     * Instant barge-in: invalidates the current synthesis generation, asks native
     * to stop on the next chunk, and flushes queued audio (<10 ms).
     */
    fun stopAndFlush(): Long {
        currentGeneration.incrementAndGet()
        activeSpeech.getAndSet(null)?.cancel()
        val latencyMicros = audioPlayer.stopAndFlush()
        native.requestCancel()
        audioPlayer.resetSpeed()
        val previous = _state.value
        if (previous is NeuTtsEngineState.Speaking) {
            _state.compareAndSet(previous, readyState())
        }
        return latencyMicros
    }

    /**
     * On-device voice cloning from a 5-8 second mono recording (Aura's 4-mic array).
     * Writes a `.mtv` file plus metadata into `cloned_voices/` and returns the new voice.
     */
    suspend fun cloneVoice(
        displayName: String,
        samples: FloatArray,
        sampleRate: Int = NeuTtsNativeBridge.SAMPLE_RATE,
        transcript: String,
        language: String = _language.value,
    ): Result<NeuTtsVoice> = withContext(synthesisDispatcher) {
        val previousState = _state.value
        try {
            if (!native.isLibraryLoaded) {
                throw NeuTtsException(-1, "NeuTTS native library is not available on this device/ABI.")
            }
            if (transcript.isBlank()) throw IllegalArgumentException("A transcript of the recording is required for NeuTTS voice cloning.")
            if (samples.isEmpty()) throw IllegalArgumentException("Recording is empty. Record 5–8 seconds of clear speech.")
            require(sampleRate > 0) { "A positive recording sample rate is required." }
            val durationSec = samples.size.toFloat() / sampleRate.toFloat()
            if (durationSec > 20f) throw IllegalArgumentException("Recording is too long (${"%.1f".format(durationSec)} s). Use 5–8 seconds.")
            if (model == null) {
                loadInternal(_activeVoiceId.value, _language.value)
            }
            val m = model ?: throw NeuTtsException(-1, "NeuTTS model is not open")
            val normalizedLang = NeuTtsCatalog.normalizeLanguage(language)
            val encoder = modelManager.encoderFile
            if (native.isNativeEngineAvailable && !encoder.isFile) {
                throw NeuTtsException(-1, "Voice encoder (neutts-voice-encoder-q8_0.gguf) is not downloaded. Select Voice cloning in Settings → Voice and account → Natural voice.")
            }
            val dir = modelManager.clonedVoicesDir.apply { mkdirs() }
            // Also reserve names of orphaned files, e.g. after an interrupted save.
            val existingIds = dir.list()?.mapTo(mutableSetOf()) { it.substringBefore('.') }
                ?: throw NeuTtsException(-1, "Cannot read the cloned voice folder.")
            val id = NeuTtsCatalog.clonedVoiceId(displayName, existingIds)
            val outFile = File(dir, "$id.mtv")
            val metaFile = File(dir, "$id.meta.json")
            var registered = false
            try {
                val status = native.createVoice(
                    model = m,
                    encoderPath = encoder.absolutePath,
                    samples = samples,
                    sampleRate = sampleRate,
                    transcript = transcript.trim(),
                    language = normalizedLang,
                    outPath = outFile.absolutePath,
                )
                if (status != 0) {
                    throw NeuTtsException(
                        status,
                        "Voice cloning failed (${native.statusName(status)}): " +
                            native.lastError().ifBlank { "Check the recording is 5–8 s of clean speech." },
                    )
                }
                currentCoroutineContext().ensureActive()
                if (!outFile.isFile || outFile.length() == 0L) {
                    throw NeuTtsException(-1, "Voice cloning produced no .mtv file.")
                }
                val meta = NeuTtsClonedVoiceMeta(
                    id = id,
                    displayName = displayName.trim().ifEmpty { "Cloned Voice" },
                    language = normalizedLang,
                    transcript = transcript.trim(),
                    createdAtEpochMs = System.currentTimeMillis(),
                    fileName = "$id.mtv",
                )
                NeuTtsCatalog.writeClonedVoiceMeta(meta, metaFile)
                refreshClonedVoices()
                val created = _clonedVoices.value.firstOrNull { it.id == id }
                    ?: throw NeuTtsException(-1, "Cloned voice was not registered.")
                registered = true
                Result.success(created)
            } finally {
                if (!registered) {
                    metaFile.delete()
                    outFile.delete()
                }
            }
        } catch (c: CancellationException) {
            restoreStateAfterCancellation(previousState)
            throw c
        } catch (t: Throwable) {
            if (_state.value is NeuTtsEngineState.Loading) restoreStateAfterCancellation(previousState)
            Result.failure(t)
        }
    }

    /** Finish any in-flight native reads before disposing of the voice handle or its files. */
    suspend fun deleteClonedVoice(voiceId: String): Boolean = withContext(synthesisDispatcher) {
        val id = voiceId.trim().lowercase()
        val target = _clonedVoices.value.firstOrNull { it.id == id } ?: return@withContext false
        val file = modelManager.voiceFile(target)
        if (file.exists() && !file.delete()) return@withContext false
        val meta = File(modelManager.clonedVoicesDir, "$id.meta.json")
        if (meta.exists()) meta.delete()
        if (currentVoice?.id == id) {
            currentVoice = null
            runCatching { voice?.close() }
            voice = null
            _activeVoiceId.value = NeuTtsCatalog.resolveVoice(null, _language.value).id
            _state.value = NeuTtsEngineState.Unloaded
        }
        refreshClonedVoices()
        true
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { stopAndFlush() }
        val release = Runnable {
            runCatching { voice?.close() }
            voice = null
            currentVoice = null
            runCatching { model?.close() }
            model = null
            runCatching { audioPlayer.close() }
            _state.value = NeuTtsEngineState.Unloaded
        }
        // An immediate collector can close from inside a native callback.
        // In that case release only once the native stack has unwound.
        try {
            if (Thread.currentThread() === synthesisThread) synthesisDispatcher.executor.execute(release)
            else runBlocking(synthesisDispatcher) { release.run() }
        } finally {
            synthesisDispatcher.close()
        }
    }
}
