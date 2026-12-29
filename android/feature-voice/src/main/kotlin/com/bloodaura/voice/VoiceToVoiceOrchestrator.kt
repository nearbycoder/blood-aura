package com.bloodaura.voice

import android.content.Context
import android.net.Uri
import com.bloodaura.core.protocol.AuraCommandBus
import com.bloodaura.core.protocol.AuraCommandResult
import com.bloodaura.core.protocol.BloodXrCatalog
import com.bloodaura.core.protocol.LaunchBloodXrWorldCommand
import com.bloodaura.core.protocol.LoadWorkspaceSnapshotCommand
import com.bloodaura.core.protocol.RecenterSpaceCommand
import com.bloodaura.core.protocol.SwitchModeCommand
import com.bloodaura.core.voice.AuraVoiceBridge
import com.bloodaura.core.voice.AuraVoiceCloning
import com.bloodaura.core.voice.VoiceState
import com.bloodaura.core.voice.VoiceTelemetry
import com.bloodaura.core.voice.WordTiming
import com.bloodaura.core.xr.AuraModuleSlots
import com.bloodaura.neutts.NeuTtsCatalog
import com.bloodaura.neutts.NeuTtsDownloadOptions
import com.bloodaura.neutts.NeuTtsEngine
import com.bloodaura.neutts.NeuTtsEngineState
import com.bloodaura.neutts.NeuTtsEvent
import com.bloodaura.neutts.NeuTtsInstallState
import com.bloodaura.neutts.NeuTtsModelManager
import com.bloodaura.neutts.NeuTtsNativeBridge
import com.bloodaura.neutts.NeuTtsSynthesisRequest
import com.bloodaura.neutts.NeuTtsVoice
import com.bloodaura.openai.OpenAiAuthState
import com.bloodaura.openai.OpenAiConversationTurn
import com.bloodaura.openai.OpenAiLoginResult
import com.bloodaura.openai.OpenAiSpatialClient
import com.bloodaura.openai.OpenAiStreamEvent
import com.bloodaura.openai.OpenAiSubscriptionAuth
import com.bloodaura.openai.OpenAiTokenStore
import com.bloodaura.openai.OpenAiTokenStores
import com.bloodaura.openai.ToolCallOutcome
import com.bloodaura.voice.nlu.OfflineSpatialNluEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import java.io.Closeable
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

data class OrchestratorConfig(
    val defaultVoiceId: String = "amelia",
    val defaultLanguage: String = "en",
    val defaultSpeechRate: Float = 1f,
    val chunkerConfig: SentenceChunkerConfig = SentenceChunkerConfig(),
    val maxConversationTurns: Int = 16,
    val bargeInEnabled: Boolean = true,
    /** Automatically return to listening after each spoken reply (hands-free loop). */
    val continuousConversation: Boolean = true,
    val cloneDurationMs: Long = 6_500L,
    /** Sentence shown in Voice Studio that the user reads aloud for 5–8 s voice cloning. */
    val cloneTranscript: String = "Blood Aura on XREAL Aura, this is my voice.",
    val minUtteranceMs: Int = 220,
)

/**
 * Full-duplex voice-to-voice spatial orchestrator for XREAL Aura.
 *
 * Pipeline:
 *   AuraVoiceCapture / AndroidSpeechRecognizerStt (or LocalSttBridge)
 *     → OpenAiSpatialClient (live workspace summary + 24 spatial tools via AuraCommandBus)
 *     → SentenceStreamChunker (speaks on the first clause)
 *     → NeuTtsEngine (streaming 24 kHz PCM to Bose open-ear spatial audio + word captions)
 *
 * Implements [AuraVoiceBridge] (telemetry, listening, barge-in, text prompts, OpenAI
 * login, voice personas) and [AuraVoiceCloning] (5–8 s on-device voice cloning and
 * `bloodaura://auth/callback` handling).
 */
class VoiceToVoiceOrchestrator(
    context: Context?,
    private val commandBus: AuraCommandBus,
    val modelManager: NeuTtsModelManager,
    val auth: OpenAiSubscriptionAuth,
    val tokenStore: OpenAiTokenStore,
    val tts: VoiceTtsEngine,
    private val spatialClient: SpatialConversationClient,
    private val capture: AuraVoiceCapture? = null,
    private val systemStt: AndroidSpeechRecognizerStt? = null,
    private val localSttBridge: LocalSttBridge? = null,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    val config: OrchestratorConfig = OrchestratorConfig(),
    private val ownsScope: Boolean = false,
    private val deviceVoice: VoiceTtsEngine? = tts as? AndroidDeviceSpeech,
) : AuraVoiceBridge, AuraVoiceCloning, Closeable {

    private val appContext: Context? = context?.applicationContext ?: context

    private val _telemetry = MutableStateFlow(
        VoiceTelemetry(
            state = VoiceState.IDLE,
            activeVoiceId = config.defaultVoiceId,
            language = NeuTtsCatalog.normalizeLanguage(config.defaultLanguage),
            authConnected = auth.authState.value is OpenAiAuthState.SignedIn,
        ),
    )
    override val telemetry: StateFlow<VoiceTelemetry> = _telemetry.asStateFlow()

    private val _history = MutableStateFlow<List<OpenAiConversationTurn>>(emptyList())
    val conversationHistory: StateFlow<List<OpenAiConversationTurn>> = _history.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private val _isCloning = MutableStateFlow(false)
    val isCloning: StateFlow<Boolean> = _isCloning.asStateFlow()

    /** NeuTTS Mini 1 word timings mapped to the shared `com.bloodaura.core.voice.WordTiming` contract. */
    private val _wordTimings = MutableStateFlow<List<WordTiming>>(emptyList())
    val wordTimings: StateFlow<List<WordTiming>> = _wordTimings.asStateFlow()

    val clonePromptSentence: String get() = config.cloneTranscript

    // ------------------------------ runtime state ------------------------------

    @Volatile
    private var wantListening = false

    @Volatile
    private var listeningGeneration = 0L

    @Volatile
    private var systemListening = false

    private val turnGeneration = AtomicLong(0L)
    private val turnLock = Any()
    private var activeTurnJob: Job? = null
    private var cloneJob: Job? = null

    @Volatile
    private var inSpeech = false

    @Volatile
    private var transcribing = false

    private val utteranceLock = Any()
    private val utteranceFrames = ArrayDeque<ShortArray>()

    @Volatile
    private var currentVoiceId: String = config.defaultVoiceId

    @Volatile
    private var currentLanguage: String = NeuTtsCatalog.normalizeLanguage(config.defaultLanguage)

    @Volatile
    private var currentSpeechRate: Float = config.defaultSpeechRate.coerceIn(0.75f, 1.5f)

    init {
        scope.launch {
            auth.authState.collect { state ->
                _telemetry.update { current ->
                    val connected = when (state) {
                        is OpenAiAuthState.SignedIn, is OpenAiAuthState.Refreshing -> true
                        OpenAiAuthState.SignedOut, OpenAiAuthState.Restoring -> false
                        is OpenAiAuthState.SigningIn, is OpenAiAuthState.Error -> current.authConnected
                    }
                    if (current.authConnected == connected) current else current.copy(authConnected = connected)
                }
                if (state is OpenAiAuthState.Error) _lastError.value = state.message
            }
        }
        scope.launch {
            tts.state.collect { state ->
                if (state is NeuTtsEngineState.Error) _lastError.value = state.message
            }
        }
    }

    private fun updateTelemetry(transform: (VoiceTelemetry) -> VoiceTelemetry) {
        _telemetry.update(transform)
    }

    // Turns publish state, captions and speech starts under the same lock that
    // interruptTurn uses to supersede them. Without this, an already-running turn
    // can overwrite a barge-in, finish a cancelled reply as IDLE, or start a stale
    // sentence after its audio was flushed.
    private fun withCurrentTurn(gen: Long, block: () -> Unit): Boolean = synchronized(turnLock) {
        if (gen != turnGeneration.get()) return@synchronized false
        block()
        true
    }

    private fun updateTurnTelemetry(
        gen: Long,
        transform: (VoiceTelemetry) -> VoiceTelemetry,
    ): Boolean = withCurrentTurn(gen) { updateTelemetry(transform) }

    // --------------------------- AuraVoiceBridge ---------------------------

    override fun startListening() {
        val st = _telemetry.value.state
        if (st == VoiceState.CLONING) return
        if (st == VoiceState.SPEAKING || st == VoiceState.THINKING) {
            bargeIn()
            return
        }
        if (st == VoiceState.LISTENING && (capture?.isCapturing == true || systemListening)) return
        wantListening = true
        _lastError.value = null
        listeningGeneration++
        resetUtterance()
        transcribing = false
        updateTelemetry {
            it.copy(
                state = VoiceState.LISTENING,
                partialTranscript = "",
                assistantCaption = "",
                activeWordIndex = -1,
                waveformRms = 0f,
            )
        }
        startListeningSources()
    }

    private fun interruptTurn(): Long = synchronized(turnLock) {
        val generation = turnGeneration.incrementAndGet()
        activeTurnJob?.cancel()
        activeTurnJob = null
        spatialClient.cancelCurrentRequest()
        runCatching { tts.stopAndFlush() }
        if (deviceVoice !== tts) runCatching { deviceVoice?.stopAndFlush() }
        generation
    }

    override fun stopListening() {
        wantListening = false
        listeningGeneration++
        interruptTurn()
        (deviceVoice as? AndroidDeviceSpeech)?.releaseService()
        resetUtterance()
        transcribing = false
        stopListeningSources(releaseRecognizer = true)
        updateTelemetry {
            it.copy(
                state = if (it.state == VoiceState.CLONING) VoiceState.CLONING else VoiceState.IDLE,
                partialTranscript = "",
                activeWordIndex = -1,
                waveformRms = 0f,
            )
        }
    }

    /**
     * Instant barge-in: stops NeuTTS playback (<10 ms flush), cancels the in-flight
     * OpenAI stream and tool loop, clears captions, and immediately listens for the
     * user's new utterance.
     */
    override fun bargeIn() {
        if (_telemetry.value.state == VoiceState.CLONING) return
        interruptTurn()
        listeningGeneration++
        resetUtterance()
        transcribing = false

        // Drop the system recognizer / barge-in monitor; local 4-mic capture keeps
        // running so the interrupting speech is captured without a gap.
        systemListening = false
        systemStt?.cancel()
        capture?.stopBargeInMonitor()

        wantListening = true
        _telemetry.value = _telemetry.value.copy(
            state = VoiceState.LISTENING,
            partialTranscript = "",
            assistantCaption = "",
            activeWordIndex = -1,
            waveformRms = 0f,
        )
        startListeningSources()
    }

    internal val hasNeuTts: Boolean get() = tts !== deviceVoice

    // The archive and the gated weights are installed separately. Keep local
    // speech working during download, on cancellation and after a failed install.
    internal fun speechFor(
        install: NeuTtsInstallState,
        language: String = currentLanguage,
        voiceId: String = currentVoiceId,
    ): VoiceTtsEngine =
        if (deviceVoice == null || install.hasPlayableVoice(language, voiceId)) tts else deviceVoice

    internal suspend fun previewDeviceVoice(): Boolean {
        if (deviceVoice == null || _telemetry.value.state !in listOf(VoiceState.IDLE, VoiceState.ERROR)) {
            return false
        }
        val language = currentLanguage
        val sample = when (NeuTtsCatalog.baseLanguage(language)) {
            "de" -> "Dein Arbeitsbereich ist bereit. Du kannst jetzt Aura Solar öffnen."
            "es" -> "Tu espacio está listo. Ya puedes abrir Aura Solar."
            "fr" -> "Votre espace est prêt. Vous pouvez ouvrir Aura Solar."
            "it" -> "Il tuo spazio è pronto. Ora puoi aprire Aura Solar."
            "ja" -> "作業スペースの準備ができました。Aura Solar を開けます。"
            "ko" -> "작업 공간이 준비되었습니다. 이제 Aura Solar를 열 수 있습니다."
            "pt" -> "Seu espaço está pronto. Você já pode abrir o Aura Solar."
            "zh" -> "你的工作空间已就绪。现在可以打开 Aura Solar。"
            else -> "Your workspace is ready. Try saying open Solar or switch to Focus mode."
        }
        val request = NeuTtsSynthesisRequest(text = sample, language = language, speechRate = currentSpeechRate)
        var played = false
        deviceVoice.speak(request).collect { if (it is NeuTtsEvent.Completed) played = true }
        return played
    }

    private val shortcutParser by lazy { OfflineSpatialNluEngine() }

    /** A local request stays on the device even if the user signs in while it runs. */
    internal suspend fun runLocalShortcut(text: String): AuraCommandResult {
        val command = shortcutParser.workspaceShortcut(text, commandBus.state.value.snapshotNames)
            ?: return AuraCommandResult(false, "Try “Open Solar”, “Focus mode”, “Recenter” or “Open space” followed by the full saved name.")
        val result = commandBus.dispatchLocal(command)
        if (!result.success) return result
        val reply = when (command) {
            is LaunchBloodXrWorldCommand -> "Opened ${BloodXrCatalog.titleFor(command.worldId)}."
            is LoadWorkspaceSnapshotCommand -> "Opened ${command.snapshotName}."
            is SwitchModeCommand -> "Switched to ${command.mode.label}."
            is RecenterSpaceCommand -> "Recentered your space."
            else -> result.summary
        }
        return result.copy(summary = reply)
    }

    // A prompt typed before account restoration finishes stays local even if
    // a saved session becomes available while that command is running.
    private fun useLocalShortcuts(): Boolean = when (auth.authState.value) {
        OpenAiAuthState.SignedOut, OpenAiAuthState.Restoring -> true
        is OpenAiAuthState.Error, is OpenAiAuthState.SigningIn -> !_telemetry.value.authConnected
        else -> false
    }

    override suspend fun submitTextPrompt(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        val localOnly = useLocalShortcuts()
        if (_telemetry.value.state == VoiceState.CLONING) cancelVoiceClone()
        val gen = interruptTurn()
        listeningGeneration++
        stopListeningSources(keepLocalCapture = false)
        resetUtterance()
        transcribing = false
        supervisorScope {
            startTurn(trimmed, gen, localOnly).join()
        }
    }

    override fun launchOpenAiLogin() {
        val context = appContext
        if (context == null) {
            _lastError.value = "Android context unavailable for Custom Tab login"
            return
        }
        scope.launch {
            auth.clearError()
            val result = auth.login(
                launchBrowser = { url -> OpenAiSubscriptionAuth.openInCustomTab(context, url) },
            )
            val connected = auth.isSignedIn
            when (result) {
                is OpenAiLoginResult.Success -> updateTelemetry {
                    it.copy(
                        authConnected = true,
                        assistantCaption = "OpenAI connected: ${result.session.planLabel}",
                    )
                }
                is OpenAiLoginResult.Failure -> {
                    _lastError.value = result.message
                    updateTelemetry {
                        it.copy(
                            authConnected = connected,
                            assistantCaption = "OpenAI sign-in failed: ${result.message}",
                        )
                    }
                }
                OpenAiLoginResult.Cancelled -> updateTelemetry { it.copy(authConnected = connected) }
            }
        }
    }

    override suspend fun setVoicePersona(voiceId: String, language: String, rate: Float) {
        val normalizedLanguage = NeuTtsCatalog.normalizeLanguage(language)
        val clampedRate = rate.coerceIn(0.75f, 1.5f)
        val resolvedVoiceId = voiceId.trim().ifEmpty {
            NeuTtsCatalog.resolveVoice(null, normalizedLanguage).id
        }
        val ok = applyVoicePersona(resolvedVoiceId, normalizedLanguage, clampedRate)
        if (!ok) {
            updateTelemetry {
                it.copy(
                    state = VoiceState.ERROR,
                    assistantCaption = _lastError.value ?: "Voice switch failed",
                    activeWordIndex = -1,
                    waveformRms = 0f,
                )
            }
        }
    }

    // --------------------------- AuraVoiceCloning ---------------------------

    override val supportsVoiceCloning: Boolean
        get() {
            val install = modelManager.state.value.installedFiles()
            return deviceVoice == null || (hasNeuTts && install?.hasVoiceEncoder == true &&
                install.hasPlayableVoice(currentLanguage))
        }

    override fun startVoiceClone(voiceName: String, language: String) {
        startVoiceClone(voiceName, language, config.cloneTranscript)
    }

    /** Voice cloning with an explicit transcript of the 5–8 s recording. */
    fun startVoiceClone(voiceName: String, language: String, transcript: String) {
        if (_telemetry.value.state == VoiceState.CLONING) return
        if (!supportsVoiceCloning) {
            _lastError.value = "Voice cloning requires the native NeuTTS library, model and voice encoder."
            return
        }
        val cap = capture
        if (cap == null || !cap.hasPermission()) {
            val message = if (cap == null) "Microphone capture unavailable" else "Microphone permission is required"
            _lastError.value = message
            updateTelemetry { it.copy(state = VoiceState.ERROR, assistantCaption = message) }
            return
        }
        val name = voiceName.trim().ifEmpty { "My Voice" }
        val normalizedLanguage = NeuTtsCatalog.normalizeLanguage(language)
        interruptTurn()
        listeningGeneration++
        stopListeningSources(keepLocalCapture = false)
        resetUtterance()
        transcribing = false
        cloneJob?.cancel()
        _isCloning.value = true
        cloneJob = scope.launch {
            try {
                updateTelemetry {
                    it.copy(
                        state = VoiceState.CLONING,
                        partialTranscript = "Recording 6-second voice sample…",
                        assistantCaption = "Read aloud: $transcript",
                        activeWordIndex = -1,
                        waveformRms = 0f,
                    )
                }
                val samples = cap.recordSample(
                    durationMs = config.cloneDurationMs,
                    onProgress = { progress ->
                        updateTelemetry {
                            it.copy(partialTranscript = "Recording voice sample… ${(progress * 100).toInt()}%")
                        }
                    },
                    onRms = { rms -> updateTelemetry { it.copy(waveformRms = rms) } },
                )
                if (samples == null || samples.isEmpty()) {
                    throw IllegalStateException("Recording failed. Check microphone permission and try again.")
                }
                updateTelemetry {
                    it.copy(
                        partialTranscript = "Creating on-device NeuTTS voice…",
                        waveformRms = 0f,
                    )
                }
                val voice = tts.cloneVoice(
                    displayName = name,
                    samples = samples,
                    sampleRate = cap.sampleRate,
                    transcript = transcript,
                    language = normalizedLanguage,
                ).getOrElse { throw it }
                val applied = tts.setVoice(voice.id, normalizedLanguage)
                if (applied.isSuccess) {
                    currentVoiceId = voice.id
                    currentLanguage = normalizedLanguage
                    updateTelemetry { it.copy(activeVoiceId = voice.id, language = normalizedLanguage) }
                }
                updateTelemetry {
                    it.copy(
                        state = VoiceState.IDLE,
                        partialTranscript = "",
                        assistantCaption = "Voice cloned on-device: ${voice.displayName}",
                        activeWordIndex = -1,
                        waveformRms = 0f,
                    )
                }
            } catch (c: CancellationException) {
                updateTelemetry {
                    it.copy(state = VoiceState.IDLE, partialTranscript = "", waveformRms = 0f)
                }
                throw c
            } catch (t: Throwable) {
                _lastError.value = t.message
                updateTelemetry {
                    it.copy(
                        state = VoiceState.ERROR,
                        partialTranscript = "",
                        assistantCaption = t.message ?: "Voice cloning failed",
                        waveformRms = 0f,
                    )
                }
            } finally {
                _isCloning.value = false
            }
        }
    }

    override fun cancelVoiceClone() {
        if (_isCloning.value) {
            cloneJob?.cancel()
            cloneJob = null
            _isCloning.value = false
            updateTelemetry { it.copy(state = VoiceState.IDLE, partialTranscript = "", waveformRms = 0f) }
        }
    }

    override fun onOAuthCallback(uri: String) {
        scope.launch {
            val result = auth.completeWithRedirectUri(Uri.parse(uri))
            when (result) {
                is OpenAiLoginResult.Success -> updateTelemetry {
                    it.copy(
                        authConnected = true,
                        assistantCaption = "OpenAI connected: ${result.session.planLabel}",
                    )
                }
                is OpenAiLoginResult.Failure -> {
                    _lastError.value = result.message
                    val connected = auth.isSignedIn
                    updateTelemetry { it.copy(authConnected = connected) }
                }
                OpenAiLoginResult.Cancelled -> Unit
            }
        }
    }

    // ----------------------------- public helpers -----------------------------

    fun signInWithApiKey(apiKey: String) {
        auth.signInWithApiKey(apiKey)
        updateTelemetry { it.copy(authConnected = true) }
    }

    fun signOut() {
        stopListening()
        auth.signOut()
        clearConversation()
        _wordTimings.value = emptyList()
        _lastError.value = null
        updateTelemetry { it.copy(authConnected = false, assistantCaption = "", ttfaMs = 0.0) }
    }

    suspend fun downloadNeuTtsModel(
        hfToken: String,
        options: NeuTtsDownloadOptions = NeuTtsDownloadOptions(),
    ): Result<NeuTtsInstallState.Ready> = modelManager.downloadModel(hfToken, options)

    suspend fun downloadNeuTtsVoices(voiceIds: List<String> = NeuTtsCatalog.voices.map { it.id }): Result<Int> =
        modelManager.downloadVoices(voiceIds)

    fun clearConversation() {
        _history.value = emptyList()
    }

    val clonedVoices: StateFlow<List<NeuTtsVoice>> get() = tts.clonedVoices

    /** Registers this orchestrator in the shared `AuraModuleSlots` used by the app shell. */
    fun bindToModuleSlots() {
        AuraModuleSlots.voiceBridgeFactory = { _ -> this }
        AuraModuleSlots.oauthCallbackHandler = { uri -> onOAuthCallback(uri) }
        AuraModuleSlots.voicePersonaNotifier = { settings ->
            scope.launch {
                runCatching { setVoicePersona(settings.voiceId, settings.language, settings.speechRate) }
            }
        }
    }

    // ------------------------------ listening ------------------------------

    private fun failListening(message: String) {
        stopListening()
        _lastError.value = message
        updateTelemetry { it.copy(state = VoiceState.ERROR, assistantCaption = message) }
    }

    private fun startListeningSources() {
        if (!wantListening) return
        if (capture?.hasPermission() == false) {
            failListening("Microphone permission is required")
            return
        }
        val useLocal = localSttBridge?.isAvailable == true
        if (useLocal) {
            systemListening = false
            systemStt?.cancel()
            capture?.stopBargeInMonitor()
            startLocalCapture()
        } else {
            capture?.stopContinuous()
            capture?.stopBargeInMonitor()
            startSystemRecognition()
        }
    }

    private fun stopListeningSources(keepLocalCapture: Boolean = false, releaseRecognizer: Boolean = false) {
        systemListening = false
        if (releaseRecognizer) systemStt?.close() else systemStt?.cancel()
        capture?.stopBargeInMonitor()
        val useLocal = localSttBridge?.isAvailable == true
        if (!(keepLocalCapture && useLocal)) {
            capture?.stopContinuous()
        }
    }

    private fun startLocalCapture() {
        val cap = capture ?: return
        if (cap.isCapturing) return
        val started = cap.startContinuous(
            isAssistantSpeaking = { _telemetry.value.state == VoiceState.SPEAKING },
            onFrame = ::onLocalFrame,
            onError = { error -> _lastError.value = error.message },
        )
        if (!started) failListening("Could not start the microphone. Tap the orb to retry.")
    }

    private fun onLocalFrame(frame: VoiceFrame) {
        val state = _telemetry.value.state
        when (state) {
            VoiceState.LISTENING -> {
                updateTelemetry { it.copy(waveformRms = frame.rms) }
                if (transcribing) return
                if (frame.isSpeech) {
                    synchronized(utteranceLock) {
                        if (!inSpeech) {
                            inSpeech = true
                            utteranceFrames.clear()
                        }
                        utteranceFrames.addLast(frame.samples)
                    }
                } else if (inSpeech) {
                    synchronized(utteranceLock) {
                        if (utteranceFrames.isNotEmpty()) utteranceFrames.addLast(frame.samples)
                    }
                }
                if (frame.speechEnded && inSpeech) {
                    inSpeech = false
                    val samples = takeUtterance()
                    if (samples.isNotEmpty()) transcribeUtterance(samples)
                }
            }

            VoiceState.SPEAKING -> {
                if (wantListening && frame.bargeIn && config.bargeInEnabled) {
                    val useLocal = localSttBridge?.isAvailable == true
                    bargeIn()
                    if (useLocal) {
                        // Keep the interrupting words: seed the new utterance with this frame.
                        synchronized(utteranceLock) {
                            inSpeech = true
                            utteranceFrames.clear()
                            utteranceFrames.addLast(frame.samples)
                        }
                        updateTelemetry { it.copy(waveformRms = frame.rms) }
                    }
                }
            }

            else -> Unit
        }
    }

    private fun transcribeUtterance(samples: ShortArray) {
        val bridge = localSttBridge ?: return
        val sampleRate = capture?.sampleRate ?: 16_000
        val durationMs = samples.size * 1000 / sampleRate
        if (durationMs < config.minUtteranceMs) {
            updateTelemetry { it.copy(waveformRms = 0f) }
            return
        }
        transcribing = true
        val gen = listeningGeneration
        val language = currentLanguage
        scope.launch {
            try {
                val text = runCatching { bridge.transcribe(samples, sampleRate, language) }
                    .getOrNull()
                    ?.trim()
                    .orEmpty()
                if (gen == listeningGeneration && _telemetry.value.state == VoiceState.LISTENING) {
                    if (text.isNotBlank()) {
                        transcribing = false
                        updateTelemetry { it.copy(partialTranscript = text) }
                        launchTurn(text)
                    } else {
                        updateTelemetry { it.copy(partialTranscript = "", waveformRms = 0f) }
                    }
                }
            } finally {
                if (gen == listeningGeneration) transcribing = false
            }
        }
    }

    private fun startSystemRecognition() {
        val stt = systemStt ?: return
        if (!stt.isAvailable()) {
            failListening("Speech recognition unavailable. Tap the orb to retry or connect a local STT bridge.")
            return
        }
        val gen = listeningGeneration
        systemListening = true
        stt.start(
            language = currentLanguage,
            callbacks = object : AndroidSpeechRecognizerStt.Callbacks {
                override fun onPartial(text: String) {
                    if (gen != listeningGeneration) return
                    when (_telemetry.value.state) {
                        VoiceState.LISTENING -> updateTelemetry { it.copy(partialTranscript = text) }
                        VoiceState.SPEAKING -> {
                            if (config.bargeInEnabled) bargeIn()
                        }
                        else -> Unit
                    }
                }

                override fun onFinal(text: String) {
                    if (gen != listeningGeneration) return
                    if (_telemetry.value.state == VoiceState.LISTENING && text.isNotBlank()) {
                        systemListening = false
                        stt.cancel()
                        updateTelemetry { it.copy(partialTranscript = text) }
                        launchTurn(text)
                    }
                }

                override fun onRms(rms: Float) {
                    if (gen == listeningGeneration && _telemetry.value.state == VoiceState.LISTENING) {
                        updateTelemetry { it.copy(waveformRms = rms) }
                    }
                }

                override fun onError(message: String, recoverable: Boolean) {
                    if (gen != listeningGeneration) return
                    systemListening = false
                    if (_telemetry.value.state != VoiceState.LISTENING || !wantListening) return
                    if (!recoverable) {
                        failListening(message)
                        return
                    }
                    // Only silence/no-match should restart the continuous conversation.
                    scope.launch {
                        delay(300L)
                        if (gen == listeningGeneration && wantListening && _telemetry.value.state == VoiceState.LISTENING && !systemListening) {
                            startListeningSources()
                        }
                    }
                }
            },
        )
    }

    private fun takeUtterance(): ShortArray {
        synchronized(utteranceLock) {
            if (utteranceFrames.isEmpty()) return ShortArray(0)
            val total = utteranceFrames.sumOf { it.size }
            val out = ShortArray(total)
            var offset = 0
            for (chunk in utteranceFrames) {
                chunk.copyInto(out, offset)
                offset += chunk.size
            }
            utteranceFrames.clear()
            return out
        }
    }

    private fun resetUtterance() {
        synchronized(utteranceLock) {
            utteranceFrames.clear()
            inSpeech = false
        }
    }

    // ------------------------------ turn loop ------------------------------

    private fun launchTurn(text: String) {
        val localOnly = useLocalShortcuts()
        val gen = interruptTurn()
        listeningGeneration++
        scope.startTurn(text, gen, localOnly)
    }

    // An immediate dispatcher can call back before launch returns. Publish the
    // cancellable job first, including when a typed turn runs in the caller's scope.
    private fun CoroutineScope.startTurn(text: String, gen: Long, localOnly: Boolean): Job {
        val job = launch(start = CoroutineStart.LAZY) { runTurnSafely(text, gen, localOnly) }
        synchronized(turnLock) {
            if (gen != turnGeneration.get()) {
                job.cancel()
                return job
            }
            activeTurnJob = job
        }
        job.invokeOnCompletion {
            synchronized(turnLock) {
                if (activeTurnJob === job) activeTurnJob = null
            }
        }
        job.start()
        return job
    }

    private fun enterSpeakingState(gen: Long): Boolean = withCurrentTurn(gen) {
        updateTelemetry {
            it.copy(state = VoiceState.SPEAKING, activeWordIndex = -1, waveformRms = 0f)
        }
        val useLocal = localSttBridge?.isAvailable == true
        if (wantListening && !useLocal && config.bargeInEnabled) {
            systemListening = false
            systemStt?.cancel()
            capture?.startBargeInMonitor(
                isAssistantSpeaking = { _telemetry.value.state == VoiceState.SPEAKING },
                onBargeIn = { if (wantListening) bargeIn() },
            )
        }
    }

    private suspend fun runTurnSafely(userText: String, gen: Long, localOnly: Boolean) {
        try {
            runTurn(userText, gen, localOnly)
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            val message = t.message ?: "Voice pipeline failure"
            withCurrentTurn(gen) {
                _lastError.value = message
                updateTelemetry {
                    it.copy(
                        state = VoiceState.ERROR,
                        assistantCaption = message,
                        activeWordIndex = -1,
                        waveformRms = 0f,
                    )
                }
            }
        }
    }

    private suspend fun runTurn(userText: String, gen: Long, localOnly: Boolean) {
        if (gen != turnGeneration.get()) return
        val useLocal = localSttBridge?.isAvailable == true
        stopListeningSources(keepLocalCapture = useLocal)
        resetUtterance()
        transcribing = false
        listeningGeneration++
        val started = withCurrentTurn(gen) {
            updateTelemetry {
                it.copy(
                    state = VoiceState.THINKING,
                    partialTranscript = "",
                    assistantCaption = "",
                    activeWordIndex = -1,
                    waveformRms = 0f,
                )
            }
            _wordTimings.value = emptyList()
        }
        if (!started) return

        val chunker = SentenceStreamChunker(config.chunkerConfig)
        val speechQueue = Channel<String>(Channel.UNLIMITED)
        val assistantText = StringBuilder()
        var wordOffset = 0
        var speakingStarted = false
        var firstTtfaMs: Double? = null
        val errorMessage = AtomicReference<String?>(null)

        try {
            coroutineScope {
                val ttsJob = launch {
                    // Keep a single voice for the whole reply even if setup completes mid-sentence.
                    val install = modelManager.state.value
                    for (sentence in speechQueue) {
                        if (gen != turnGeneration.get()) throw CancellationException("superseded")
                        val text = sentence.trim()
                        if (text.isEmpty()) continue
                        if (!speakingStarted) {
                            if (!enterSpeakingState(gen)) throw CancellationException("superseded")
                            speakingStarted = true
                        }
                        val language = currentLanguage
                        val voiceId = currentVoiceId
                        val playback = speechFor(install, language, voiceId)
                        val request = NeuTtsSynthesisRequest(
                            text = text,
                            language = language,
                            voiceId = voiceId,
                            seed = 0L,
                            speechRate = currentSpeechRate,
                            playAudio = true,
                        )
                        if (!withCurrentTurn(gen) { }) throw CancellationException("superseded")
                        val events = playback.speak(request)
                        if (!withCurrentTurn(gen) { }) throw CancellationException("superseded")
                        currentCoroutineContext().ensureActive()
                        events.collect { event ->
                            if (gen != turnGeneration.get()) throw CancellationException("superseded")
                            when (event) {
                                is NeuTtsEvent.Word -> {
                                    val globalIndex = wordOffset + event.timing.index
                                    val timing = WordTiming(
                                        index = globalIndex,
                                        text = event.timing.word,
                                        startSec = event.timing.startMs / 1000.0,
                                        endSec = event.timing.endMs / 1000.0,
                                    )
                                    val recorded = withCurrentTurn(gen) {
                                        _wordTimings.update { previous ->
                                            previous.filterNot { it.index == globalIndex } + timing
                                        }
                                        updateTelemetry {
                                            it.copy(
                                                activeWordIndex = globalIndex,
                                                assistantCaption = assistantText.toString(),
                                            )
                                        }
                                    }
                                    if (!recorded) throw CancellationException("superseded")
                                }
                                is NeuTtsEvent.Completed -> {
                                    val ttfa = event.telemetry.ttfaMs.toDouble()
                                    if (firstTtfaMs == null) firstTtfaMs = ttfa
                                    val firstTtfa = firstTtfaMs ?: ttfa
                                    if (!updateTurnTelemetry(gen) { it.copy(ttfaMs = firstTtfa) }) {
                                        throw CancellationException("superseded")
                                    }
                                }
                                is NeuTtsEvent.Failed -> {
                                    val recorded = withCurrentTurn(gen) {
                                        errorMessage.set(event.message)
                                        _lastError.value = event.message
                                    }
                                    if (!recorded) throw CancellationException("superseded")
                                }
                                is NeuTtsEvent.AudioChunk -> Unit
                            }
                        }
                        wordOffset += countWords(text)
                    }
                }

                val events = if (localOnly) {
                    val result = runLocalShortcut(userText)
                    val event = if (result.success) {
                        OpenAiStreamEvent.ResponseCompleted(null, result.summary, emptyList())
                    } else {
                        OpenAiStreamEvent.Error(result.summary)
                    }
                    flowOf(event)
                } else {
                    spatialClient.streamConversation(
                        history = _history.value,
                        userMessage = userText,
                        workspaceSummary = WorkspaceSummaryFormatter.summarize(commandBus.state.value),
                        language = currentLanguage,
                    )
                }
                events.collect { event ->
                    if (gen != turnGeneration.get()) throw CancellationException("superseded")
                    when (event) {
                        is OpenAiStreamEvent.TextDelta -> {
                            assistantText.append(event.delta)
                            if (!updateTurnTelemetry(gen) { it.copy(assistantCaption = assistantText.toString()) }) {
                                throw CancellationException("superseded")
                            }
                            if (errorMessage.get() == null) {
                                chunker.feedToken(event.delta).forEach { chunk -> speechQueue.trySend(chunk) }
                            }
                        }

                        is OpenAiStreamEvent.ToolCallCompleted -> {
                            if (event.outcome.success) handleToolSideEffect(event.outcome)
                        }

                        is OpenAiStreamEvent.ResponseCompleted -> {
                            // Fallback for backends that only emit the final text without deltas.
                            if (assistantText.isEmpty() && event.text.isNotBlank() && errorMessage.get() == null) {
                                assistantText.append(event.text)
                                if (!updateTurnTelemetry(gen) { it.copy(assistantCaption = event.text) }) {
                                    throw CancellationException("superseded")
                                }
                                chunker.feedToken(event.text).forEach { chunk -> speechQueue.trySend(chunk) }
                            }
                        }

                        is OpenAiStreamEvent.Error -> {
                            val recorded = withCurrentTurn(gen) {
                                errorMessage.set(event.message)
                                _lastError.value = event.message
                            }
                            if (!recorded) throw CancellationException("superseded")
                        }

                        is OpenAiStreamEvent.ToolCallStarted -> Unit
                    }
                }
                if (errorMessage.get() == null) {
                    chunker.flush()?.let { chunk -> speechQueue.trySend(chunk) }
                }
                speechQueue.close()
                ttsJob.join()
            }
        } finally {
            speechQueue.close()
        }

        if (gen != turnGeneration.get()) return
        val err = errorMessage.get()
        if (err != null) {
            withCurrentTurn(gen) {
                _lastError.value = err
                updateTelemetry {
                    it.copy(
                        state = VoiceState.ERROR,
                        assistantCaption = if (assistantText.isBlank()) err else assistantText.toString(),
                        activeWordIndex = -1,
                        waveformRms = 0f,
                    )
                }
            }
            return
        }
        if (!localOnly) appendHistory(userText, assistantText.toString().trim(), gen)
        finishTurn(gen)
    }

    private suspend fun handleToolSideEffect(outcome: ToolCallOutcome) {
        if (outcome.name != "set_voice_persona") return
        val args = outcome.arguments
        val voiceId = args.stringOrNull("voiceId") ?: currentVoiceId
        val languageRaw = args.stringOrNull("language")
        val language = if (languageRaw != null) {
            NeuTtsCatalog.normalizeLanguage(languageRaw)
        } else {
            currentLanguage
        }
        val rate = (args.floatOrNull("speechRate") ?: currentSpeechRate).coerceIn(0.75f, 1.5f)
        applyVoicePersona(voiceId, language, rate)
    }

    private suspend fun applyVoicePersona(voiceId: String, language: String, rate: Float): Boolean {
        val result = speechFor(modelManager.state.value, language, voiceId).setVoice(voiceId, language)
        return if (result.isSuccess) {
            currentVoiceId = voiceId
            currentLanguage = language
            currentSpeechRate = rate
            updateTelemetry { it.copy(activeVoiceId = voiceId, language = language) }
            true
        } else {
            _lastError.value = result.exceptionOrNull()?.message ?: "Voice switch failed"
            false
        }
    }

    private fun appendHistory(userText: String, assistantText: String, gen: Long) {
        val added = buildList {
            add(OpenAiConversationTurn.user(userText))
            if (assistantText.isNotBlank()) add(OpenAiConversationTurn.assistant(assistantText))
        }
        withCurrentTurn(gen) {
            _history.update { previous ->
                (previous + added).takeLast(config.maxConversationTurns.coerceAtLeast(2))
            }
        }
    }

    private fun finishTurn(gen: Long) {
        val resumeListening: Boolean
        synchronized(turnLock) {
            if (gen != turnGeneration.get()) return
            if (_telemetry.value.state == VoiceState.CLONING) return
            resumeListening = wantListening && config.continuousConversation
            updateTelemetry {
                it.copy(
                    state = if (resumeListening) VoiceState.LISTENING else VoiceState.IDLE,
                    partialTranscript = "",
                    activeWordIndex = -1,
                    waveformRms = 0f,
                )
            }
        }
        if (resumeListening) {
            startListeningSources()
        } else {
            stopListeningSources(keepLocalCapture = false)
        }
    }

    override fun close() {
        wantListening = false
        interruptTurn()
        listeningGeneration++
        cloneJob?.cancel()
        cloneJob = null
        stopListeningSources(releaseRecognizer = true)
        runCatching { capture?.close() }
        runCatching { localSttBridge?.release() }
        runCatching { tts.close() }
        if (deviceVoice !== tts) runCatching { deviceVoice?.close() }
        if (ownsScope) scope.cancel()
    }

    private fun countWords(text: String): Int =
        text.trim().split(Regex("\\s+")).count { it.isNotEmpty() }

    private fun JsonObject.stringOrNull(key: String): String? =
        runCatching { this[key]?.jsonPrimitive?.contentOrNull }.getOrNull()?.takeIf { it.isNotBlank() }

    private fun JsonObject.floatOrNull(key: String): Float? =
        runCatching { this[key]?.jsonPrimitive?.floatOrNull }.getOrNull()

    companion object {
        /**
         * Builds the full production stack (NeuTTS Mini 1 + OpenAI PKCE OAuth +
         * 4-mic capture + system SpeechRecognizer + AuraCommandBus tool executor).
         */
        fun create(
            context: Context,
            commandBus: AuraCommandBus,
            scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            ownsScope: Boolean = true,
            tokenStore: OpenAiTokenStore = OpenAiTokenStores.create(context),
            httpClient: OkHttpClient? = null,
            localSttBridge: LocalSttBridge? = null,
            config: OrchestratorConfig = OrchestratorConfig(),
        ): VoiceToVoiceOrchestrator {
            val modelManager = NeuTtsModelManager(
                context, httpClient, deferInspection = true,
            )
            scope.launch { modelManager.checkInstalledFiles() }
            val deviceVoice = AndroidDeviceSpeech(context)
            val speech = if (NeuTtsNativeBridge.isNativeEngineAvailable) {
                NeuTtsVoiceEngineAdapter(NeuTtsEngine(modelManager))
            } else {
                deviceVoice
            }
            val auth = OpenAiSubscriptionAuth(tokenStore, httpClient, restoreScope = scope)
            val spatialClient = OpenAiSpatialClient(
                toolExecutor = AuraCommandBusToolExecutor(commandBus),
                credentialsProvider = { auth.ensureValidSession() },
                refreshCredentialsProvider = { auth.ensureValidSession(forceRefresh = true) },
                httpClient = httpClient,
            )
            val capture = AuraVoiceCapture(context)
            val systemStt = AndroidSpeechRecognizerStt(context)
            return VoiceToVoiceOrchestrator(
                context = context,
                commandBus = commandBus,
                modelManager = modelManager,
                auth = auth,
                tokenStore = tokenStore,
                tts = speech,
                deviceVoice = deviceVoice,
                spatialClient = OpenAiSpatialConversationClient(spatialClient),
                capture = capture,
                systemStt = systemStt,
                localSttBridge = localSttBridge,
                scope = scope,
                config = config,
                ownsScope = ownsScope,
            )
        }
    }
}

internal fun NeuTtsInstallState.hasPlayableVoice(language: String? = null, voiceId: String? = null): Boolean {
    val ready = installedFiles() ?: return false
    if (ready.usingFallback || !ready.modelFilesPresent) return false
    if (voiceId == null) {
        if (ready.stockVoiceIds.isEmpty()) return false
    } else if (!voiceId.startsWith("cloned_") && voiceId.lowercase() !in ready.stockVoiceIds) return false
    return language == null || ready.hasJapaneseDictionary ||
        !NeuTtsCatalog.language(NeuTtsCatalog.baseLanguage(language)).needsJapaneseDictionary
}
