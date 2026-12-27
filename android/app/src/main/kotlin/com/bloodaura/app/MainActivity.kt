package com.bloodaura.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.remember
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.bloodaura.app.xr.BloodAuraXrShell
import com.bloodaura.app.xr.XrSessionController
import com.bloodaura.workspace.ui.AuraSpatialRoot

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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        runtime = (application as BloodAuraApplication).runtime
        runtime.platform.attach(this)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        xrController = XrSessionController(applicationContext, lifecycleScope)
        xrController.start(lifecycleOwner = this) { frame ->
            runtime.onHandFrame(frame)
        }

        requestAuraPermissions()
        runtime.handleDeepLink(intent?.data)

        setContent {
            val apps = remember { runtime.installedApps() }
            BloodAuraXrShell(useXr = runtime.isXrDevice) {
                AuraSpatialRoot(
                    bus = runtime.commandBus,
                    voiceBridge = runtime.voiceBridge,
                    installedApps = apps,
                    onExit = { finish() },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        runtime.handleDeepLink(intent.data)
    }

    override fun onResume() {
        super.onResume()
        runtime.platform.attach(this)
    }

    override fun onDestroy() {
        runCatching { xrController.stop() }
        runtime.platform.detach(this)
        super.onDestroy()
    }

    private fun requestAuraPermissions() {
        val needed = listOfNotNull(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.CAMERA,
            "android.permission.HAND_TRACKING",
        ).filter { permission ->
            ContextCompat.checkSelfPermission(this, permission) != PackageManager.PERMISSION_GRANTED
        }
        if (needed.isNotEmpty()) {
            runCatching {
                ActivityCompat.requestPermissions(this, needed.toTypedArray(), REQUEST_AURA_PERMISSIONS)
            }
        }
    }

    companion object {
        private const val REQUEST_AURA_PERMISSIONS = 0xA0A
    }
}
