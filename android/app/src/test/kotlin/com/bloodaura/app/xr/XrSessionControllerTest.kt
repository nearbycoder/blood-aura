package com.bloodaura.app.xr

import android.Manifest
import android.app.Application
import androidx.activity.ComponentActivity
import androidx.xr.arcore.HandJointType as XrJoint
import com.bloodaura.core.hardware.HandJointType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class XrSessionControllerTest {
    @Test
    fun phoneSkipsSessionCreationAndXrPermissions() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        assertEquals(listOf(Manifest.permission.RECORD_AUDIO), activity.missingAuraPermissions())
        shadowOf(activity.application).grantPermissions("android.permission.HAND_TRACKING")
        var attempts = 0
        val controller = XrSessionController(activity, CoroutineScope(Dispatchers.Unconfined)) {
            attempts++
            awaitCancellation()
        }
        controller.start { error("Phone has no XR tracking") }
        assertEquals(0, attempts)
        assertNull(controller.lastError)
        controller.stop()
    }

    @Test
    fun permissionEnablesOneStreamAndStoppingCancelsCreation() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        shadowOf(activity.packageManager).setSystemFeature("android.software.xr.api.spatial", true)
        shadowOf(activity.application).grantPermissions(Manifest.permission.RECORD_AUDIO)
        assertEquals(listOf("android.permission.HAND_TRACKING"), activity.missingAuraPermissions())
        var started = 0
        var stopped = 0
        val controller = XrSessionController(activity, CoroutineScope(Dispatchers.Unconfined)) {
            started++
            try {
                awaitCancellation()
            } finally {
                stopped++
            }
        }
        controller.start {}
        assertEquals(0, started)
        shadowOf(activity.application).grantPermissions("android.permission.HAND_TRACKING")
        assertEquals(emptyList<String>(), activity.missingAuraPermissions())
        controller.start {}
        controller.start {}
        assertEquals(1, started)
        controller.stop()
        controller.stop()
        assertEquals(1, stopped)
        assertNull(controller.lastError)
        assertNull(controller.session)
        controller.start {}
        controller.stop()
        assertEquals(2, started)
        assertEquals(2, stopped)
    }

    @Test
    fun allJointsAgreeByNameEvenThoughPalmAndWristHaveDifferentOrdinals() {
        assertEquals(26, XrJoint.entries.size)
        for (joint in XrJoint.entries) assertEquals(HandJointType.valueOf(joint.name), joint.toAuraJoint())
    }
}
