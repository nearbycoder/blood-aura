package com.bloodaura.app.xr

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.xr.arcore.HandJointType as XrJoint
import com.bloodaura.core.hardware.HandFrame
import com.bloodaura.core.hardware.HandJointType
import com.bloodaura.core.hardware.HandSide
import com.bloodaura.core.hardware.HandSnapshot
import com.bloodaura.core.hardware.Vec3
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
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
        assertEquals(emptyList<String>(), activity.missingAuraPermissions())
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

    @Test
    fun resumedCachedHandStateIsReportedUntrackedUntilANewFrameArrives() {
        val source = MutableStateFlow("cached-pose")
        val snapshots = mutableListOf<String?>()
        var conversions = 0
        val job = CoroutineScope(Dispatchers.Unconfined).launch {
            source.freshSnapshots { pose ->
                conversions++
                pose
            }.collect { snapshots.add(it) }
        }

        // The cached StateFlow value is from before onPause; it must not be converted or replayed.
        assertEquals(listOf<String?>(null), snapshots)
        assertEquals(0, conversions)
        snapshots.clear()

        source.value = "fresh-pose"
        assertEquals(listOf<String?>("fresh-pose"), snapshots)
        assertEquals(1, conversions)
        job.cancel()
    }

    @Test
    fun stoppingTrackingImmediatelyEndsGesturesEvenWithoutAResumeFrame() {
        val left = HandSnapshot(HandSide.LEFT, mapOf(HandJointType.WRIST to Vec3.ZERO))
        val frames = mutableListOf<HandFrame>()
        val job = CoroutineScope(Dispatchers.Unconfined).launch {
            collectHandFrames(MutableStateFlow(left), MutableStateFlow(null), frames::add)
        }
        assertEquals(listOf(left), frames.single().hands)
        job.cancel()
        assertEquals(emptyList<HandSnapshot>(), frames.last().hands)
    }
}
