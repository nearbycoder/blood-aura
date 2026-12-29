package com.bloodaura.workspace.ui

import android.content.Context
import android.hardware.input.InputManager
import android.os.Handler
import android.os.Looper
import android.view.InputDevice
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext

/** True for gamepads and joysticks, false for keyboards, mice and touchpads. */
fun isGameController(sources: Int): Boolean =
    sources and InputDevice.SOURCE_GAMEPAD == InputDevice.SOURCE_GAMEPAD ||
        sources and InputDevice.SOURCE_JOYSTICK == InputDevice.SOURCE_JOYSTICK

/** One input device as Android reports it, reduced to what controller discovery needs. */
internal data class GameControllerDevice(
    val name: String?,
    val sources: Int,
    val isVirtual: Boolean,
)

/** First physical game controller with a usable name, skipping virtual, unnamed and non-gamepad devices. */
internal fun firstGameControllerName(devices: Sequence<GameControllerDevice>): String? =
    devices
        .filter { !it.isVirtual && isGameController(it.sources) }
        .mapNotNull { device -> device.name?.takeIf { it.isNotBlank() } }
        .firstOrNull()

/** Name of the first connected game controller, kept current as controllers come and go. */
@Composable
fun rememberGameControllerName(): String? {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(Context.INPUT_SERVICE) as? InputManager }
    var name by remember(manager) { mutableStateOf<String?>(null) }
    DisposableEffect(manager) {
        val listener = object : InputManager.InputDeviceListener {
            override fun onInputDeviceAdded(deviceId: Int) = refresh()
            override fun onInputDeviceRemoved(deviceId: Int) = refresh()
            override fun onInputDeviceChanged(deviceId: Int) = refresh()
            private fun refresh() { name = manager?.controllerName() }
        }
        if (manager != null) {
            manager.registerInputDeviceListener(listener, Handler(Looper.getMainLooper()))
            // Register first so the single initial scan cannot miss a connection event.
            name = manager.controllerName()
        }
        onDispose { manager?.unregisterInputDeviceListener(listener) }
    }
    return name
}

private fun InputManager.controllerName(): String? = firstGameControllerName(
    inputDeviceIds.asSequence()
        .mapNotNull { getInputDevice(it) }
        .map { device -> GameControllerDevice(device.name, device.sources, device.isVirtual) },
)
