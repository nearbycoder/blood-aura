package com.bloodaura.app.xr

import android.content.ComponentName
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.xr.compose.subspace.layout.SpatialInputEvent
import androidx.xr.runtime.math.Vector3
import androidx.xr.scenecore.InputEvent.Action
import androidx.xr.scenecore.InputEvent.Pointer
import androidx.xr.scenecore.InputEvent.Source
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = android.app.Application::class)
class HandRayOverlayTest {
    init {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app.packageManager).addActivityIfNotPresent(ComponentName(app, ComponentActivity::class.java))
    }

    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val policy = HandRayPolicy()
    private val leftHit = Vector3(-40f, 36f, 0f)
    private val rightHit = Vector3(40f, -36f, 0f)

    private fun send(pointer: Pointer, action: Action, hit: Vector3?, source: Source = Source.HANDS) {
        rule.runOnUiThread {
            policy.onInputEvent(SpatialInputEvent(source, pointer, action, 1L, hit, Vector3.Zero, Vector3.Zero))
        }
    }

    private fun markerAt(hit: Vector3): Boolean {
        val center = rule.onNodeWithTag("panel").fetchSemanticsNode().boundsInWindow.center
        return rule.runOnIdle {
            val view = rule.activity.window.decorView
            val pixels = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(pixels))
            val pixel = pixels.getPixel((center.x + hit.x).toInt(), (center.y - hit.y).toInt())
            pixels.recycle()
            pixel != android.graphics.Color.BLACK
        }
    }

    @Test fun highlightsBothLocalHitsWithoutConsumingTouches() {
        var taps = 0
        rule.setContent {
            Box(Modifier.testTag("panel").size(240.dp).background(Color.Black).clickable { taps++ }) {
                HandRayOverlay(policy)
            }
        }
        send(Pointer.LEFT, Action.HOVER_ENTER, leftHit)
        send(Pointer.RIGHT, Action.DOWN, rightHit)
        assertTrue("The left ray should be above and left of center", markerAt(leftHit))
        assertTrue(markerAt(rightHit))
        rule.onNodeWithTag("panel").performTouchInput { click() }
        rule.runOnIdle { assertEquals(1, taps) }

        send(Pointer.LEFT, Action.HOVER_EXIT, leftHit)
        assertFalse(markerAt(leftHit))
        assertTrue(markerAt(rightHit))
        send(Pointer.RIGHT, Action.CANCEL, null)
        assertFalse(markerAt(rightHit))
    }

    @Test fun inputLossAndReleaseRemoveHitsAndOtherSourcesNeverCreateThem() {
        send(Pointer.RIGHT, Action.HOVER_ENTER, rightHit, Source.CONTROLLER)
        send(Pointer.LEFT, Action.DOWN, leftHit, Source.GAZE_AND_GESTURE)
        assertTrue(policy.hits.isEmpty())
        send(Pointer.RIGHT, Action.HOVER_MOVE, rightHit)
        assertFalse(policy.hits.getValue(Pointer.RIGHT).pressed)
        send(Pointer.RIGHT, Action.DOWN, rightHit)
        assertTrue(policy.hits.getValue(Pointer.RIGHT).pressed)
        send(Pointer.RIGHT, Action.MOVE, null)
        assertTrue(policy.hits.isEmpty())
        send(Pointer.RIGHT, Action.MOVE, rightHit)
        send(Pointer.RIGHT, Action.UP, rightHit)
        assertTrue(policy.hits.isEmpty())
        send(Pointer.LEFT, Action.HOVER_ENTER, leftHit)
        send(Pointer.LEFT, Action.HOVER_MOVE, Vector3(Float.NaN, 1f, 0f))
        assertTrue(policy.hits.isEmpty())
    }

    @Test fun disablingOrPausingDropsTheEntirePolicyAndItsHits() {
        val owner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry(this)
        }
        val enabled = mutableStateOf(true)
        var current: HandRayPolicy? = null
        rule.runOnUiThread { owner.lifecycle.currentState = Lifecycle.State.RESUMED }
        rule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                current = rememberHandRayPolicy(enabled.value)
            }
        }
        val original = rule.runOnIdle { requireNotNull(current) }
        rule.runOnIdle {
            original.onInputEvent(SpatialInputEvent(Source.HANDS, Pointer.LEFT, Action.DOWN, 1L, leftHit, Vector3.Zero, Vector3.Zero))
            assertEquals(1, original.hits.size)
            owner.lifecycle.currentState = Lifecycle.State.STARTED
        }
        rule.runOnIdle { assertNull(current) }
        rule.runOnIdle { owner.lifecycle.currentState = Lifecycle.State.RESUMED }
        val resumed = rule.runOnIdle { requireNotNull(current) }
        assertNotSame(original, resumed)
        assertTrue(resumed.hits.isEmpty())
        rule.runOnIdle { enabled.value = false }
        rule.runOnIdle { assertNull(current) }
        rule.runOnIdle { enabled.value = true }
        rule.runOnIdle { assertNotSame(resumed, requireNotNull(current)) }
    }
}
