package com.bloodaura.core.xr

import android.content.Context
import android.view.View
import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.AuraVoiceSettings
import com.bloodaura.core.protocol.AuraWorkspaceState
import com.bloodaura.core.protocol.AuraXrSceneState
import com.bloodaura.core.protocol.CaptureKind
import com.bloodaura.core.protocol.SpatialCapture
import com.bloodaura.core.protocol.SpatialWindow
import com.bloodaura.core.protocol.WindowKind
import com.bloodaura.core.voice.AuraVoiceBridge
import kotlinx.coroutines.flow.StateFlow

/**
 * Platform side-effects invoked by the command dispatcher. The default
 * implementation is a no-op so the workspace logic stays unit-testable; the
 * app binds an Android XR / SceneCore implementation.
 */
interface AuraPlatformActions {
    /** Launch an Android app (or web URL) in its own panel. Return true if launched. */
    fun launchAndroidApp(target: String, title: String, windowId: String): Boolean = false

    /** Close the platform surface backing a window. */
    fun closeWindow(windowId: String, target: String, kind: WindowKind) {}

    fun applyRefreshRate(hz: Int) {}

    fun applyBrightness(percent: Int) {}

    fun applyDimming(level: Int, auto: Boolean) {}

    fun launchBloodXrWorld(worldId: String, immersive: Boolean, windowId: String) {}

    fun closeBloodXrWorld(worldId: String, windowId: String?) {}

    fun mutateXrScene(scene: AuraXrSceneState) {}

    fun captureSpatialMoment(kind: CaptureKind, capture: SpatialCapture) {}

    fun recenterSpace(includePinned: Boolean) {}

    /** Called whenever a window's pose, anchor, minimization or LOD changes. */
    fun updateWindow(window: SpatialWindow) {}

    fun onModeChanged(mode: AuraMode) {}

    fun onStateReplaced(state: AuraWorkspaceState) {}
}

object NoOpAuraPlatformActions : AuraPlatformActions

/**
 * Native Blood XR spatial container slot implemented by `:native-bloodxr`.
 * Wired reflectively by the app shell so both modules always compile together.
 */
interface BloodXrHost {
    /** World id currently mounted in the native surface, if any. */
    val mountedWorldId: StateFlow<String?>

    /** Shows worlds on screen, or null when this host can only keep track of which one is active. */
    val worldViews: WorldViews? get() = null

    fun launchWorld(worldId: String, immersive: Boolean, windowId: String)

    fun closeWorld(worldId: String, windowId: String?)

    fun mutateScene(scene: AuraXrSceneState)

    fun recenter(includePinned: Boolean)

    /** Ends every world whose window is not among [windowIds], after the whole workspace was replaced. */
    fun keepOnly(windowIds: Set<String>) {}

    fun release()
}

enum class WorldStatus { STARTING, RUNNING, FAILED }

/** A running world as something to put on screen. Two views of one window show the same world, one at a time. */
interface WorldView {
    val view: View
    val status: StateFlow<WorldStatus>

    /** A shell overlay covers the view. Retain its last frame and simulation until dismissed. */
    fun setCovered(covered: Boolean) = Unit

    /** Back to where the person started. */
    fun recenter()

    /** Starts the world again after it failed. */
    fun restart()

    /** Whether this device can feel being turned. */
    val canFollowTilt: Boolean

    /** Whether turning the device turns the head. */
    fun followTilt(on: Boolean)
}

interface WorldViews {
    /** The window whose world is around the person on their glasses, if any. Nothing else can show it meanwhile. */
    val surrounding: StateFlow<String?>

    /** Whether this app has the world at all. */
    fun canShow(worldId: String): Boolean

    /** The world lives until its window is closed, however many views come and go. */
    fun open(context: Context, worldId: String, windowId: String, touchable: Boolean): WorldView
}

object NoOpBloodXrHost : BloodXrHost {
    override val mountedWorldId: StateFlow<String?> = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)

    override fun launchWorld(worldId: String, immersive: Boolean, windowId: String) = Unit

    override fun closeWorld(worldId: String, windowId: String?) = Unit

    override fun mutateScene(scene: AuraXrSceneState) = Unit

    override fun recenter(includePinned: Boolean) = Unit

    override fun release() = Unit
}

/**
 * Process-wide binding slots that sibling modules (`:feature-voice`,
 * `:feature-openai`, `:native-bloodxr`) or the app can populate at startup.
 */
object AuraModuleSlots {
    @Volatile
    var voiceBridgeFactory: ((Context) -> AuraVoiceBridge?)? = null

    @Volatile
    var bloodXrHostFactory: ((Context) -> BloodXrHost?)? = null

    /** Receives the `bloodaura://auth/callback?...` redirect from OAuth. */
    @Volatile
    var oauthCallbackHandler: ((String) -> Unit)? = null

    /** Optional hook so sibling voice modules can react to voice persona edits. */
    @Volatile
    var voicePersonaNotifier: ((AuraVoiceSettings) -> Unit)? = null

    fun clear() {
        voiceBridgeFactory = null
        bloodXrHostFactory = null
        oauthCallbackHandler = null
        voicePersonaNotifier = null
    }
}
