package com.bloodaura.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.AuraWorkspaceState
import com.bloodaura.core.protocol.AuraXrSceneState
import com.bloodaura.core.protocol.CaptureKind
import com.bloodaura.core.protocol.SpatialCapture
import com.bloodaura.core.protocol.SpatialWindow
import com.bloodaura.core.protocol.WindowKind
import com.bloodaura.core.xr.AuraPlatformActions
import com.bloodaura.core.xr.BloodXrHost
import com.bloodaura.core.xr.NoOpBloodXrHost
import java.io.File
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap

/**
 * Android-side implementation of [AuraPlatformActions]:
 *  - launches installed Android apps / web URLs in their own task
 *  - drives XREAL Aura's panel refresh rate and Micro-OLED brightness via the Window
 *  - forwards Blood XR world lifecycle + scene mutations to the native host
 *  - persists RGB capture metadata (privacy LED always flagged on)
 */
class AndroidAuraPlatformActions(private val appContext: Context) : AuraPlatformActions {

    @Volatile
    private var activityRef: WeakReference<Activity>? = null

    @Volatile
    private var host: BloodXrHost = NoOpBloodXrHost

    @Volatile
    var lastDimmingLevel: Int = 2
        private set

    @Volatile
    var lastAutoDimming: Boolean = false
        private set

    @Volatile
    var lastUpdatedWindow: SpatialWindow? = null
        private set

    @Volatile
    var lastCapture: SpatialCapture? = null
        private set

    val windowSnapshots = ConcurrentHashMap<String, SpatialWindow>()

    private val capturesDir: File
        get() = File(appContext.filesDir, "captures")

    fun attach(activity: Activity) {
        activityRef = WeakReference(activity)
    }

    fun detach(activity: Activity) {
        if (activityRef?.get() === activity) activityRef = null
    }

    fun attachHost(host: BloodXrHost) {
        this.host = host
    }

    override fun launchAndroidApp(target: String, title: String, windowId: String): Boolean {
        val intent = buildLaunchIntent(target) ?: return false
        intent.addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_MULTIPLE_TASK or
                Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED,
        )
        return runCatching {
            appContext.startActivity(intent)
            true
        }.onFailure { Log.w(TAG, "Unable to launch '$target' ($title) for $windowId", it) }
            .getOrDefault(false)
    }

    private fun buildLaunchIntent(target: String): Intent? {
        val trimmed = target.trim()
        if (trimmed.isEmpty()) return null
        val lower = trimmed.lowercase()
        if (lower.startsWith("http://") || lower.startsWith("https://") || lower.startsWith("www.")) {
            val url = if (lower.startsWith("www.")) "https://$trimmed" else trimmed
            return Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE)
        }
        val pm = appContext.packageManager
        pm.getLaunchIntentForPackage(trimmed)?.let { return it }
        if (!trimmed.contains('.')) {
            // Resolve a human app name (e.g. "Chrome") from the launcher activities.
            runCatching {
                val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                val resolved = pm.queryIntentActivities(query, 0)
                val match = resolved.firstOrNull { info ->
                    val label = runCatching { info.loadLabel(pm)?.toString() }.getOrNull()
                    label != null && (label.equals(trimmed, ignoreCase = true) ||
                        label.contains(trimmed, ignoreCase = true))
                }
                val pkg = match?.activityInfo?.packageName
                if (pkg != null) return pm.getLaunchIntentForPackage(pkg)
            }.onFailure { Log.w(TAG, "Launcher lookup failed for '$target'", it) }
        }
        return null
    }

    override fun closeWindow(windowId: String, target: String, kind: WindowKind) {
        windowSnapshots.remove(windowId)
    }

    override fun applyRefreshRate(hz: Int) {
        runCatching {
            val window = activityRef?.get()?.window ?: return
            val attrs = window.attributes
            attrs.preferredRefreshRate = hz.toFloat()
            window.attributes = attrs
        }.onFailure { Log.w(TAG, "Unable to apply ${hz}Hz", it) }
    }

    override fun applyBrightness(percent: Int) {
        runCatching {
            val window = activityRef?.get()?.window ?: return
            val attrs = window.attributes
            attrs.screenBrightness = (percent / 100f).coerceIn(0.05f, 1f)
            window.attributes = attrs
        }.onFailure { Log.w(TAG, "Unable to apply brightness $percent%", it) }
    }

    override fun applyDimming(level: Int, auto: Boolean) {
        lastDimmingLevel = level.coerceIn(0, 5)
        lastAutoDimming = auto
    }

    override fun launchBloodXrWorld(worldId: String, immersive: Boolean, windowId: String) {
        runCatching { host.launchWorld(worldId, immersive, windowId) }
            .onFailure { Log.w(TAG, "Blood XR launch failed for $worldId", it) }
    }

    override fun closeBloodXrWorld(worldId: String, windowId: String?) {
        runCatching { host.closeWorld(worldId, windowId) }
    }

    override fun mutateXrScene(scene: AuraXrSceneState) {
        runCatching { host.mutateScene(scene) }
    }

    override fun recenterSpace(includePinned: Boolean) {
        runCatching { host.recenter(includePinned) }
    }

    override fun captureSpatialMoment(kind: CaptureKind, capture: SpatialCapture) {
        lastCapture = capture
        runCatching {
            capturesDir.mkdirs()
            val file = File(capturesDir, "${capture.id}.json")
            val payload = buildString {
                append("{\"id\":\"").append(capture.id).append("\",")
                append("\"kind\":\"").append(kind.wire).append("\",")
                append("\"timestampMillis\":").append(capture.timestampMillis).append(",")
                append("\"cameraPrivacyLed\":").append(capture.cameraPrivacyLed).append(",")
                append("\"includedWindowIds\":[")
                append(capture.includedWindowIds.joinToString(",") { "\"$it\"" })
                append("]}")
            }
            file.writeText(payload)
        }.onFailure { Log.w(TAG, "Unable to persist capture metadata", it) }
    }

    override fun updateWindow(window: SpatialWindow) {
        lastUpdatedWindow = window
        windowSnapshots[window.id] = window
    }

    override fun onModeChanged(mode: AuraMode) {
        Log.d(TAG, "Mode changed to ${mode.wire}")
    }

    override fun onStateReplaced(state: AuraWorkspaceState) {
        windowSnapshots.clear()
        state.windows.forEach { windowSnapshots[it.id] = it }
        host.keepOnly(windowSnapshots.keys.toSet())
    }

    companion object {
        private const val TAG = "AuraPlatform"
    }
}
