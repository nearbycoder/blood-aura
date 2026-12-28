package com.bloodaura.app

import android.content.Context
import android.net.Uri
import com.bloodaura.bloodxr.render.WorldHost
import com.bloodaura.core.hardware.AuraHandGestureEngine
import com.bloodaura.core.hardware.FlickDirection
import com.bloodaura.core.hardware.GestureEvent
import com.bloodaura.core.hardware.HandFrame
import com.bloodaura.core.protocol.AuraCommandBus
import com.bloodaura.core.protocol.CloseAppCommand
import com.bloodaura.core.protocol.LaunchBloodXrWorldCommand
import com.bloodaura.core.voice.AuraVoiceBridge
import com.bloodaura.core.voice.AuraVoiceCloning
import com.bloodaura.core.xr.AuraModuleSlots
import com.bloodaura.core.xr.BloodXrHost
import com.bloodaura.core.xr.NoOpBloodXrHost
import com.bloodaura.voice.VoiceToVoiceOrchestrator
import com.bloodaura.workspace.AuraCommandDispatcher
import com.bloodaura.workspace.FileSnapshotStorage
import com.bloodaura.workspace.WorkspaceSnapshotStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Process-wide Blood Aura runtime wiring:
 *  - [AuraCommandDispatcher] (Workstream A)
 *  - [VoiceToVoiceOrchestrator] from `:feature-voice` / `:feature-openai` / `:native-neutts` (Workstream B)
 *  - [WorldHost] from `:native-bloodxr` (Workstream C)
 *  - file-backed [WorkspaceSnapshotStore] + Android XR platform actions
 *
 * All cross-module bindings are guarded with runCatching so partial builds
 * (e.g. missing native library) still boot into the spatial shell.
 */
class BloodAuraRuntime private constructor(
    val appContext: Context,
    val platform: AndroidAuraPlatformActions,
    val snapshotStore: WorkspaceSnapshotStore,
    val dispatcher: AuraCommandDispatcher,
    val voiceBridge: AuraVoiceBridge,
    val bloodXrHost: BloodXrHost,
) {
    val commandBus: AuraCommandBus get() = dispatcher

    val handGestureEngine: AuraHandGestureEngine get() = dispatcher.handGestures

    @Volatile
    var lastOAuthCallback: OAuthCallbackParser.Callback? = null
        private set

    private val oauthListeners = CopyOnWriteArrayList<(OAuthCallbackParser.Callback) -> Unit>()

    private val runtimeScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    init {
        runtimeScope.launch { dispatcher.refreshSnapshotNames() }
    }

    private val _lastGestureEvents = MutableStateFlow<List<GestureEvent>>(emptyList())

    /** Gesture events emitted by the most recent 26-joint hand tracking frame. */
    val lastGestureEvents: StateFlow<List<GestureEvent>> = _lastGestureEvents

    private val _palmMenu = MutableSharedFlow<Boolean>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** True when a palm turns up to ask for the quick wheel, false when it turns away again. */
    val palmMenu: SharedFlow<Boolean> = _palmMenu

    fun addOAuthCallbackListener(listener: (OAuthCallbackParser.Callback) -> Unit) {
        oauthListeners += listener
    }

    fun onHandFrame(frame: HandFrame) {
        val events = runCatching { handGestureEngine.process(frame) }.getOrDefault(emptyList())
        _lastGestureEvents.value = events
        if (events.isEmpty()) return
        var flick: GestureEvent.WristFlick? = null
        for (event in events) {
            when (event) {
                is GestureEvent.WristFlick -> flick = event
                is GestureEvent.PalmMenuOpened -> _palmMenu.tryEmit(true)
                is GestureEvent.PalmMenuClosed -> _palmMenu.tryEmit(false)
                else -> Unit
            }
        }
        // Quick wrist flick: right closes the focused panel, left parks it on the shelf.
        val direction = flick?.direction ?: return
        val focused = dispatcher.state.value.focusedWindow ?: return
        runtimeScope.launch {
            when (direction) {
                FlickDirection.RIGHT -> dispatcher.dispatchLocal(CloseAppCommand(windowId = focused.id))
                FlickDirection.LEFT -> dispatcher.minimizeWindow(focused.id)
                else -> Unit
            }
        }
    }

    fun handleDeepLink(uri: Uri?) {
        handleDeepLink(uri?.toString())
    }

    fun handleDeepLink(uri: String?) {
        val callback = OAuthCallbackParser.parse(uri) ?: return
        lastOAuthCallback = callback
        val raw = callback.raw
        val slotHandler = AuraModuleSlots.oauthCallbackHandler
        if (slotHandler != null) {
            runCatching { slotHandler(raw) }
        } else {
            (voiceBridge as? AuraVoiceCloning)?.let { cloning ->
                runCatching { cloning.onOAuthCallback(raw) }
            }
        }
        oauthListeners.forEach { runCatching { it(callback) } }
    }

    companion object {
        private const val SNAPSHOT_FILE = "workspace_snapshots.json"

        fun create(context: Context): BloodAuraRuntime {
            val app = context.applicationContext
            val snapshotStore = WorkspaceSnapshotStore(
                FileSnapshotStorage(File(app.filesDir, SNAPSHOT_FILE)),
            )
            val platform = AndroidAuraPlatformActions(app)
            val dispatcher = AuraCommandDispatcher(
                snapshotStore = snapshotStore,
                platform = platform,
            )

            // Workstream B: bind the full voice stack (NeuTTS Mini 1 + OpenAI Subscription + 4-mic capture).
            val orchestrator = runCatching {
                VoiceToVoiceOrchestrator.create(
                    context = app,
                    commandBus = dispatcher,
                ).also { it.bindToModuleSlots() }
            }.getOrNull()
            val voice: AuraVoiceBridge = orchestrator
                ?: AuraModuleSlots.voiceBridgeFactory?.invoke(app)
                ?: com.bloodaura.core.voice.IdleAuraVoiceBridge()
            dispatcher.attachVoiceBridge(voice)

            // Workstream C: runs and draws the Blood XR worlds.
            val host: BloodXrHost = AuraModuleSlots.bloodXrHostFactory?.invoke(app)
                ?: runCatching { WorldHost(app, dispatcher.audioRouter.state) }.getOrNull()?.also { created ->
                    // Someone who comes out by the glasses' own means finds the world in its window again.
                    created.onLeft = { worldId ->
                        CoroutineScope(Dispatchers.Default).launch { dispatcher.dispatchLocal(LaunchBloodXrWorldCommand(worldId, immersive = false)) }
                    }
                    AuraModuleSlots.bloodXrHostFactory = { _ -> created }
                }
                ?: NoOpBloodXrHost
            platform.attachHost(host)

            return BloodAuraRuntime(
                appContext = app,
                platform = platform,
                snapshotStore = snapshotStore,
                dispatcher = dispatcher,
                voiceBridge = voice,
                bloodXrHost = host,
            )
        }
    }
}
