package com.bloodaura.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.bloodaura.app.xr.BloodAuraXrShell
import com.bloodaura.app.xr.XrSessionController
import com.bloodaura.app.xr.missingAuraPermissions
import com.bloodaura.core.protocol.SetVoicePersonaCommand
import com.bloodaura.core.voice.AuraVoiceCloning
import com.bloodaura.voice.VoiceSettingsPanel
import com.bloodaura.voice.VoiceToVoiceOrchestrator
import com.bloodaura.workspace.ui.AuraSpatialRoot
import com.bloodaura.workspace.ui.LocalAppIcons
import com.bloodaura.workspace.ui.LocalWorldViews
import com.bloodaura.workspace.ui.VoicePanel
import com.bloodaura.workspace.ui.rememberGameControllerName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Blood Aura's Android XR entry point for the XREAL Aura.
 *
 * Wires:
 *  - Jetpack XR runtime `Session` + ARCore 26-joint hand tracking (`XrSessionController`)
 *  - Compose for XR spatial panel shell (`BloodAuraXrShell`) around the shared
 *    additive-optics [AuraSpatialRoot]
 *  - [AuraCommandDispatcher] as the single command bus
 *  - `AuraVoiceBridge` (NeuTTS Mini 1 + OpenAI Subscription) and the native
 *    Blood XR spatial container through [BloodAuraRuntime]
 *  - `bloodaura://auth/callback` OAuth PKCE deep links
 */
class MainActivity : ComponentActivity() {

    private lateinit var runtime: BloodAuraRuntime
    private lateinit var xrController: XrSessionController
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) xrController.start(runtime::onHandFrame)
    }

    private var microphoneBlocked by mutableStateOf(false)
    private val microphoneRequests = MicrophoneRequestGate(
        isStarted = { lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) },
        isResumed = { lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) },
    )
    private val microphone = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        microphoneRequests.onPermissionResult(granted) { microphoneBlocked = true }
    }

    private fun withMicrophone(record: () -> Unit) {
        val granted = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (microphoneRequests.request(granted, record)) {
            microphone.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        runtime = (application as BloodAuraApplication).runtime
        runtime.platform.attach(this)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        xrController = XrSessionController(this, lifecycleScope)
        val needed = missingAuraPermissions()
        if (needed.isNotEmpty()) permissions.launch(needed.toTypedArray())
        runtime.handleDeepLink(intent?.data)

        setContent {
            val launcher by runtime.platform.launcher.snapshots.collectAsStateWithLifecycle(initialValue = null)
            val icons = launcher?.icon ?: remember { { _: String -> null } }
            val scope = rememberCoroutineScope()
            val voicePanel = remember { voicePanelFor(scope) }
            val showHandRays by remember {
                runtime.commandBus.state.map { it.input.raysVisible }.distinctUntilChanged()
            }.collectAsStateWithLifecycle(initialValue = false)
            BloodAuraXrShell(showHandRays = showHandRays) {
                CompositionLocalProvider(LocalAppIcons provides icons, LocalWorldViews provides runtime.bloodXrHost.worldViews) {
                    AuraSpatialRoot(
                        bus = runtime.commandBus,
                        voiceBridge = runtime.voiceBridge,
                        installedApps = launcher?.apps.orEmpty(),
                        palmMenu = runtime.palmMenu,
                        controllerName = rememberGameControllerName(),
                        voicePanel = voicePanel,
                        withMicrophone = ::withMicrophone,
                        onExit = { finish() },
                    )
                }
            }
            if (microphoneBlocked) {
                AlertDialog(
                    onDismissRequest = { microphoneBlocked = false },
                    title = { Text(stringResource(R.string.microphone_off_title)) },
                    text = { Text(stringResource(R.string.microphone_off_body)) },
                    confirmButton = {
                        TextButton(onClick = {
                            microphoneBlocked = false
                            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$packageName".toUri()))
                        }) { Text(stringResource(R.string.open_settings)) }
                    },
                    dismissButton = {
                        TextButton(onClick = { microphoneBlocked = false }) { Text(stringResource(R.string.keep_microphone_off)) }
                    },
                )
            }
        }
    }

    /** Account and voice settings, when the full voice engine is running. */
    private fun voicePanelFor(scope: CoroutineScope): VoicePanel? {
        val orchestrator = runtime.voiceBridge as? VoiceToVoiceOrchestrator ?: return null
        val select: (String, String) -> Unit = { voiceId, language ->
            scope.launch { runtime.commandBus.dispatchLocal(SetVoicePersonaCommand(voiceId = voiceId, language = language)) }
        }
        return { howItTalks -> VoiceSettingsPanel(orchestrator, select, howItTalks, withMicrophone = ::withMicrophone) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        runtime.handleDeepLink(intent.data)
    }

    override fun onResume() {
        super.onResume()
        xrController.start(runtime::onHandFrame)
        microphoneRequests.onResume()
    }

    override fun onPause() {
        xrController.stop()
        super.onPause()
    }

    override fun onStop() {
        microphoneRequests.onStop()
        runtime.voiceBridge.stopListening()
        (runtime.voiceBridge as? AuraVoiceCloning)?.cancelVoiceClone()
        super.onStop()
    }

    override fun onDestroy() {
        runtime.platform.detach(this)
        super.onDestroy()
    }
}

/**
 * Holds a microphone action across the permission prompt and starts it only while
 * the activity is resumed. A result delivered during onStart is deferred to onResume;
 * one delivered after the activity stopped is dropped instead of recording in the background.
 */
internal class MicrophoneRequestGate(
    private val isStarted: () -> Boolean,
    private val isResumed: () -> Boolean,
) {
    private var waitingForPermission: (() -> Unit)? = null
    private var waitingForResume: (() -> Unit)? = null

    /** Returns true when the caller must launch the permission request. */
    fun request(granted: Boolean, record: () -> Unit): Boolean {
        if (granted) {
            if (isResumed()) record()
            return false
        }
        if (waitingForPermission != null) return false
        waitingForPermission = record
        return true
    }

    fun onPermissionResult(granted: Boolean, onDenied: () -> Unit) {
        val record = waitingForPermission ?: return
        waitingForPermission = null
        when {
            !granted -> onDenied()
            isResumed() -> record()
            isStarted() -> waitingForResume = record
        }
    }

    fun onResume() {
        val record = waitingForResume ?: return
        waitingForResume = null
        record()
    }

    fun onStop() {
        waitingForResume = null
    }
}
