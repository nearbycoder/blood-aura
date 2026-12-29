package com.bloodaura.neutts

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToLong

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
class NeuTtsEngine(
    private val modelManager: NeuTtsModelManager,
    private val audioPlayer: NeuTtsAudioPlayer = NeuTtsAudioPlayer(),
    private val nThreads: Int = 0,
    private val enableTelemetry: Boolean = false,
) : Closeable {

    private val synthesisDispatcher: ExecutorCoroutineDispatcher =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "bloodaura-neutts-synth").apply { isDaemon = true }
        }.asCoroutineDispatcher()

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

    private var model: NeuTtsNativeBridge.NativeModel? = null
    private var voice: NeuTtsNativeBridge.NativeVoice? = null
    private var currentVoice: NeuTtsVoice? = null

    private val generation = AtomicLong(0L)

    @Volatile
    private var currentGeneration: Long = 0L

    /** Fallback engine name and version are resolved lazily to avoid loading JNI on JVM unit tests. */
    val isNativeEngineAvailable: Boolean
        get() = NeuTtsNativeBridge.isNativeEngineAvailable

    val isLoaded: Boolean
        get() = model?.isOpen == true && voice?.isOpen == true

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
        runCatching { loadInternal(voiceId, language) }
            .onFailure { error ->
                if (error !is CancellationException) {
                    _state.value = NeuTtsEngineState.Error(error.message ?: "Failed to load NeuTTS Mini 1")
                }
            }
            .map { Unit }
    }

    private suspend fun loadInternal(voiceId: String?, language: String?): NeuTtsVoice {
        if (!NeuTtsNativeBridge.isLibraryLoaded) {
            throw NeuTtsException(-1, "libbloodaura_neutts.so is not available on this device/ABI.")
        }
        if (model == null) {
            _state.value = NeuTtsEngineState.Loading
            modelManager.ensureBundledAssets()
            val nativeEngine = NeuTtsNativeBridge.isNativeEngineAvailable
            val backbone = modelManager.backboneFile
            val decoder = modelManager.decoderFile
            if (nativeEngine && (!backbone.isFile || !decoder.isFile)) {
                throw NeuTtsException(
                    -1,
                    "NeuTTS Mini 1 model files are missing. Open Settings → Voice and account → Natural voice and enter your Hugging Face read token after accepting the license.",
                )
            }
            model = NeuTtsNativeBridge.openModel(
                backbonePath = backbone.absolutePath,
                decoderPath = decoder.absolutePath,
                dataDir = modelManager.dataDir.absolutePath,
                nThreads = nThreads,
                telemetry = enableTelemetry,
            )
        }
        val normalizedLanguage = NeuTtsCatalog.normalizeLanguage(language ?: _language.value)
        val target = resolveAvailableVoice(voiceId, normalizedLanguage)
        val effectiveVoiceLanguage = if (NeuTtsCatalog.baseLanguage(target.language) == NeuTtsCatalog.baseLanguage(normalizedLanguage)) {
            // Allow "en-GB" number/date reading with an English voice transcript.
            if (normalizedLanguage == "en-GB") "en-GB" else target.language
        } else {
            target.language
        }

        val m = model ?: throw NeuTtsException(-1, "NeuTTS model is not open")
        if (currentVoice?.id != target.id || voice == null || !voice!!.isOpen) {
            if (NeuTtsNativeBridge.isNativeEngineAvailable) {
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
            voice?.close()
            voice = null
            val path = modelManager.voiceFile(target).absolutePath
            voice = m.openVoice(path, target.transcript, target.language)
            currentVoice = target
        }
        _activeVoiceId.value = target.id
        _language.value = normalizedLanguage
        _state.value = readyState()
        return target
    }

    private fun resolveAvailableVoice(voiceId: String?, language: String): NeuTtsVoice {
        val requestedId = voiceId?.trim()?.lowercase()
        if (!requestedId.isNullOrEmpty()) {
            _clonedVoices.value.firstOrNull { it.id == requestedId }?.let { return it }
        }
        return NeuTtsCatalog.resolveVoice(requestedId, language)
    }

    private fun readyState(): NeuTtsEngineState.Ready {
        val usingFallback = !NeuTtsNativeBridge.isNativeEngineAvailable
        return NeuTtsEngineState.Ready(
            voiceId = currentVoice?.id ?: _activeVoiceId.value,
            language = _language.value,
            usingFallback = usingFallback,
            engineVersion = NeuTtsNativeBridge.version(),
        )
    }

    /** Switches the active voice and/or language (opens a new `neutts_voice`). */
    suspend fun setVoice(voiceId: String, language: String? = null): Result<Unit> = withContext(synthesisDispatcher) {
        runCatching {
            if (model == null) {
                loadInternal(voiceId, language ?: _language.value)
            } else {
                loadInternal(voiceId, language ?: _language.value)
            }
            Unit
        }.onFailure { error ->
            if (error !is CancellationException) {
                _state.value = NeuTtsEngineState.Error(error.message ?: "Failed to switch NeuTTS voice")
            }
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
        launch(synthesisDispatcher) {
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
                trySend(NeuTtsEvent.Failed(-1, t.message ?: "Failed to prepare NeuTTS Mini 1"))
                return@launch
            }

            val m = model
            val v = voice
            if (m == null || v == null) {
                trySend(NeuTtsEvent.Failed(-1, "NeuTTS model is not loaded"))
                return@launch
            }

            val generationId = generation.incrementAndGet()
            currentGeneration = generationId
            val startedNanos = System.nanoTime()
            var firstAudioNanos = 0L
            var totalFrames = 0L
            var chunkCount = 0
            var wordCount = 0
            var cancelled = false

            if (request.playAudio) audioPlayer.setSpeed(request.speechRate)
            _state.value = NeuTtsEngineState.Speaking(targetVoice.id, targetLanguage, request.text)

            val callbacks = object : NeuTtsStreamCallbacks {
                override fun onAudio(samples: FloatArray): Boolean {
                    if (generationId != currentGeneration) {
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
                    trySend(NeuTtsEvent.AudioChunk(samples, NeuTtsNativeBridge.SAMPLE_RATE, sequence))
                    return true
                }

                override fun onWord(index: Int, word: String, startSec: Double, endSec: Double) {
                    if (generationId != currentGeneration) return
                    wordCount++
                    val timing = NeuTtsWordTiming(
                        index = index,
                        word = word,
                        startMs = (startSec * 1000.0).roundToLong().coerceAtLeast(0L),
                        endMs = (endSec * 1000.0).roundToLong().coerceAtLeast(0L),
                    )
                    trySend(NeuTtsEvent.Word(timing))
                }
            }

            val status = try {
                NeuTtsNativeBridge.synthesizeStream(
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
                _state.value = NeuTtsEngineState.Error(t.message ?: "NeuTTS synthesis failed")
                trySend(NeuTtsEvent.Failed(-1, t.message ?: "NeuTTS synthesis failed"))
                return@launch
            }

            val finishedNanos = System.nanoTime()
            val wasCancelled = cancelled || generationId != currentGeneration
            val firstAudio = if (firstAudioNanos > 0L) firstAudioNanos else finishedNanos
            val ttfaMs = ((firstAudio - startedNanos) / 1_000_000.0).roundToLong().coerceAtLeast(0L)
            val generationMs = ((finishedNanos - startedNanos) / 1_000_000.0).roundToLong().coerceAtLeast(0L)
            val audioDurationMs = totalFrames * 1000L / NeuTtsNativeBridge.SAMPLE_RATE.toLong()
            val rtf = if (audioDurationMs > 0L) generationMs.toFloat() / audioDurationMs.toFloat() else 0f
            val usingFallback = !NeuTtsNativeBridge.isNativeEngineAvailable
            val telemetry = NeuTtsTelemetry(
                voiceId = targetVoice.id,
                language = targetLanguage,
                ttfaMs = ttfaMs,
                generationMs = generationMs,
                audioDurationMs = audioDurationMs,
                realTimeFactor = rtf,
                chunkCount = chunkCount,
                wordCount = wordCount,
                cancelled = wasCancelled,
                engine = NeuTtsNativeBridge.engineName,
                usingFallback = usingFallback,
                statusCode = status,
            )
            _telemetry.value = telemetry
            if (!request.playAudio) audioPlayer.resetSpeed()

            if (status != 0) {
                val message = "NeuTTS synthesis failed (${NeuTtsNativeBridge.statusName(status)}): " +
                    NeuTtsNativeBridge.lastError().ifBlank { "unknown error" }
                _state.value = NeuTtsEngineState.Error(message)
                trySend(NeuTtsEvent.Failed(status, message))
                return@launch
            }

            if (generationId == currentGeneration) {
                _state.value = readyState()
            }
            trySend(NeuTtsEvent.Completed(telemetry))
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
        currentGeneration = generation.incrementAndGet()
        val latencyMicros = audioPlayer.stopAndFlush()
        NeuTtsNativeBridge.requestCancel()
        audioPlayer.resetSpeed()
        if (_state.value is NeuTtsEngineState.Speaking) {
            _state.value = readyState()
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
        runCatching {
            if (!NeuTtsNativeBridge.isLibraryLoaded) {
                throw NeuTtsException(-1, "NeuTTS native library is not available on this device/ABI.")
            }
            if (transcript.isBlank()) throw IllegalArgumentException("A transcript of the recording is required for NeuTTS voice cloning.")
            if (samples.isEmpty()) throw IllegalArgumentException("Recording is empty. Record 5–8 seconds of clear speech.")
            val durationSec = samples.size.toFloat() / sampleRate.toFloat()
            if (durationSec > 20f) throw IllegalArgumentException("Recording is too long (${"%.1f".format(durationSec)} s). Use 5–8 seconds.")
            if (model == null) {
                loadInternal(_activeVoiceId.value, _language.value)
            }
            val m = model ?: throw NeuTtsException(-1, "NeuTTS model is not open")
            val normalizedLang = NeuTtsCatalog.normalizeLanguage(language)
            val encoder = modelManager.encoderFile
            if (NeuTtsNativeBridge.isNativeEngineAvailable && !encoder.isFile) {
                throw NeuTtsException(-1, "Voice encoder (neutts-voice-encoder-q8_0.gguf) is not downloaded. Select Voice cloning in Settings → Voice and account → Natural voice.")
            }
            modelManager.clonedVoicesDir.mkdirs()
            val existingIds = _clonedVoices.value.map { it.id }.toSet()
            val id = NeuTtsCatalog.clonedVoiceId(displayName, existingIds)
            val outFile = File(modelManager.clonedVoicesDir, "$id.mtv")
            val status = NeuTtsNativeBridge.createVoice(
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
                    "Voice cloning failed (${NeuTtsNativeBridge.statusName(status)}): " +
                        NeuTtsNativeBridge.lastError().ifBlank { "Check the recording is 5–8 s of clean speech." },
                )
            }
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
            NeuTtsCatalog.writeClonedVoiceMeta(meta, File(modelManager.clonedVoicesDir, "$id.meta.json"))
            refreshClonedVoices()
            _clonedVoices.value.firstOrNull { it.id == id }
                ?: throw NeuTtsException(-1, "Cloned voice was not registered.")
        }
    }

    fun deleteClonedVoice(voiceId: String): Boolean {
        val safe = voiceId.trim().lowercase()
        if (!safe.startsWith("cloned_")) return false
        val dir = modelManager.clonedVoicesDir
        val mtv = File(dir, "$safe.mtv")
        val meta = File(dir, "$safe.meta.json")
        val removed = mtv.delete() or meta.delete()
        if (currentVoice?.id == safe) {
            currentVoice = null
            runCatching { voice?.close() }
            voice = null
        }
        refreshClonedVoices()
        return removed
    }

    override fun close() {
        runCatching {
            runBlocking {
                withContext(NonCancellable + synthesisDispatcher) {
                    runCatching { voice?.close() }
                    voice = null
                    currentVoice = null
                    runCatching { model?.close() }
                    model = null
                }
            }
        }
        runCatching { synthesisDispatcher.close() }
        runCatching { audioPlayer.close() }
        _state.value = NeuTtsEngineState.Unloaded
    }
}
