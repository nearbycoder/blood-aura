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

/** Name of the first connected game controller, kept current as controllers come and go. */
@Composable
fun rememberGameControllerName(): String? {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(Context.INPUT_SERVICE) as? InputManager }
    var name by remember { mutableStateOf(manager?.controllerName()) }
    DisposableEffect(manager) {
        val listener = object : InputManager.InputDeviceListener {
            override fun onInputDeviceAdded(deviceId: Int) = refresh()
            override fun onInputDeviceRemoved(deviceId: Int) = refresh()
            override fun onInputDeviceChanged(deviceId: Int) = refresh()
            private fun refresh() { name = manager?.controllerName() }
        }
        manager?.registerInputDeviceListener(listener, Handler(Looper.getMainLooper()))
        onDispose { manager?.unregisterInputDeviceListener(listener) }
    }
    return name
}

private fun InputManager.controllerName(): String? = inputDeviceIds
    .asSequence()
    .mapNotNull { getInputDevice(it) }
    .firstOrNull { !it.isVirtual && isGameController(it.sources) }
    ?.name
    ?.takeIf { it.isNotBlank() }
