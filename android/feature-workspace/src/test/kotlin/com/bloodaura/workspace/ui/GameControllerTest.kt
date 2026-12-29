package com.bloodaura.workspace.ui

import android.view.InputDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GameControllerTest {
    private fun device(
        name: String?,
        sources: Int = InputDevice.SOURCE_GAMEPAD,
        virtual: Boolean = false,
    ) = GameControllerDevice(name, sources, virtual)

    @Test fun recognizesGamepadsAndJoysticksOnly() {
        assertTrue(isGameController(InputDevice.SOURCE_GAMEPAD))
        assertTrue(isGameController(InputDevice.SOURCE_JOYSTICK))
        assertTrue(isGameController(InputDevice.SOURCE_GAMEPAD or InputDevice.SOURCE_JOYSTICK))
        assertFalse(isGameController(InputDevice.SOURCE_KEYBOARD))
        assertFalse(isGameController(InputDevice.SOURCE_MOUSE))
        assertFalse(isGameController(InputDevice.SOURCE_TOUCHPAD))
        assertFalse(isGameController(InputDevice.SOURCE_TOUCHSCREEN))
    }

    @Test fun unnamedFirstControllerDoesNotHideLaterNamedController() {
        val name = firstGameControllerName(
            sequenceOf(
                device(null),
                device("   "),
                device("DualSense Wireless Controller"),
            ),
        )
        assertEquals("DualSense Wireless Controller", name)
    }

    @Test fun skipsVirtualAndNonControllerDevices() {
        val name = firstGameControllerName(
            sequenceOf(
                device("Virtual Gamepad", virtual = true),
                device("Keyboard", InputDevice.SOURCE_KEYBOARD),
                device("Mouse", InputDevice.SOURCE_MOUSE),
                device("Touchpad", InputDevice.SOURCE_TOUCHPAD),
                device("8BitDo Pro", InputDevice.SOURCE_JOYSTICK),
            ),
        )
        assertEquals("8BitDo Pro", name)
    }

    @Test fun noUsablePhysicalControllerReturnsNull() {
        assertNull(
            firstGameControllerName(
                sequenceOf(
                    device("Virtual Gamepad", virtual = true),
                    device(""),
                    device("Keyboard", InputDevice.SOURCE_KEYBOARD),
                ),
            ),
        )
        assertNull(firstGameControllerName(emptySequence()))
    }
}
