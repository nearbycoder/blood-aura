package com.bloodaura.bloodxr.render

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.SurfaceTexture
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.HapticFeedbackConstants
import android.view.InputDevice
import android.view.MotionEvent
import android.view.TextureView
import android.view.View
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner
import com.bloodaura.core.xr.WorldStatus
import com.bloodaura.core.xr.WorldView
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.asin
import kotlin.math.atan2

/**
 * Shows a [WorldSession] and hands it touches: one finger is a hand in the world, two look around and
 * pinch to walk. A TextureView rather than a SurfaceView, because windows have round corners, slide,
 * tilt and lie over each other.
 */
@SuppressLint("ViewConstructor")
internal class WorldTextureView(
    context: Context,
    private val session: WorldSession,
    private val touchable: Boolean,
) : TextureView(context), WorldView, TextureView.SurfaceTextureListener, SensorEventListener {

    override val view: View get() = this
    override val status: StateFlow<WorldStatus> get() = session.status

    private var hostLifecycle: Lifecycle? = null
    private val lifecycleObserver = LifecycleEventObserver { _, _ -> updateVisibility() }
    private val active: Boolean get() = isShown && windowVisibility == VISIBLE &&
        hostLifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) != false

    private val density = resources.displayMetrics.density
    private val sensors = context.getSystemService(SensorManager::class.java)
    private val turning: Sensor? = sensors?.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
    private var tilt = false
    private val gaze = Gaze()
    private var lastBuzz = 0L
    private var lookX = 0f
    private var lookY = 0f
    private var looking = false

    init {
        isOpaque = true
        surfaceTextureListener = this
    }

    override fun recenter() {
        session.recenter()
    }

    override fun restart() {
        session.restart()
    }

    override val canFollowTilt: Boolean get() = turning != null

    override fun followTilt(on: Boolean) {
        tilt = on
        listenForTilt()
    }

    // ── Coming and going ────────────────────────────────────────────────────────────────────────

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // Android may keep the window visible throughout the transition to Home. Pause audio, tilt
        // and drawing when the host pauses, even before the last transition frame is displayed.
        hostLifecycle = findViewTreeLifecycleOwner()?.lifecycle
        hostLifecycle?.addObserver(lifecycleObserver)
        updateVisibility()
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        session.attach(texture, width, height, density, active, touchable) { strength ->
            post { if (surfaceTexture === texture && active) buzz(strength) }
        }
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {
        session.resize(texture, width, height, density)
    }

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean =
        !session.takeForRelease(texture)

    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        updateVisibility(isVisible)
    }

    private fun updateVisibility(visible: Boolean = true) {
        val running = visible && active
        surfaceTexture?.let { session.show(it, running) }
        listenForTilt(running)
    }

    override fun onDetachedFromWindow() {
        hostLifecycle?.removeObserver(lifecycleObserver)
        sensors?.unregisterListener(this)
        super.onDetachedFromWindow()
        hostLifecycle = null
    }

    // ── Touch, mouse and trackpad ───────────────────────────────────────────────────────────────

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!touchable) return false
        val action = event.actionMasked
        val at = event.actionIndex
        if (action == MotionEvent.ACTION_DOWN) {
            // A drag in here belongs to the world, not to whatever scrolls or moves around it.
            parent?.requestDisallowInterceptTouchEvent(true)
            looking = event.isFromSource(InputDevice.SOURCE_MOUSE) && event.buttonState and MotionEvent.BUTTON_PRIMARY == 0
            lookX = event.x
            lookY = event.y
        }
        if (looking) {
            val dx = (event.x - lookX) / density
            val dy = (event.y - lookY) / density
            lookX = event.x
            lookY = event.y
            session.tell { WorldNative.dragView(it, dx, dy) }
            return true
        }
        when (action) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val (id, x, y) = finger(event, at)
                session.tell { WorldNative.fingerDown(it, id, x, y) }
            }
            MotionEvent.ACTION_MOVE -> for (i in 0 until event.pointerCount) {
                val (id, x, y) = finger(event, i)
                session.tell { WorldNative.fingerMove(it, id, x, y) }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val (id, x, y) = finger(event, at)
                session.tell { WorldNative.fingerUp(it, id, x, y, false) }
            }
            MotionEvent.ACTION_CANCEL -> session.tell { WorldNative.letGo(it) }
        }
        return true
    }

    private data class Finger(val id: Int, val x: Float, val y: Float)

    private fun finger(event: MotionEvent, at: Int) = Finger(event.getPointerId(at), event.getX(at) / density, event.getY(at) / density)

    override fun onHoverEvent(event: MotionEvent): Boolean {
        if (!touchable) return super.onHoverEvent(event)
        val x = event.x / density
        val y = event.y / density
        session.tell { WorldNative.hover(it, x, y) }
        return true
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (!touchable || event.actionMasked != MotionEvent.ACTION_SCROLL) return super.onGenericMotionEvent(event)
        val notches = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
        session.tell { WorldNative.wheel(it, notches) }
        return true
    }

    private fun buzz(strength: Float) {
        val now = System.currentTimeMillis()
        if (now - lastBuzz < SHORTEST_BUZZ_MS) return
        lastBuzz = now
        performHapticFeedback(if (strength > 0.5f) HapticFeedbackConstants.KEYBOARD_TAP else HapticFeedbackConstants.CLOCK_TICK)
    }

    // ── Turning the device ──────────────────────────────────────────────────────────────────────

    private fun listenForTilt(running: Boolean = active) {
        sensors?.unregisterListener(this)
        gaze.forget()
        if (tilt && running) turning?.let { sensors?.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
    }

    override fun onSensorChanged(event: SensorEvent) {
        val turn = gaze.turned(event.values) ?: return
        session.tell { WorldNative.turn(it, turn.yaw, turn.pitch) }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private companion object {
        const val SHORTEST_BUZZ_MS = 60L
    }
}

/**
 * Turns the way a device faces into how far a head turned since the last time. How the device is rolled
 * doesn't matter, so it works the same held upright or on its side.
 */
internal class Gaze {
    data class Turn(val yaw: Float, val pitch: Float)

    private var known = false
    private var yaw = 0f
    private var pitch = 0f

    fun forget() {
        known = false
    }

    /** [rotation] is the unit quaternion of a rotation vector sensor: x, y, z and, if there is one, w. */
    fun turned(rotation: FloatArray): Turn? {
        val (x, y, z) = rotation
        val w = if (rotation.size > 3) rotation[3] else kotlin.math.sqrt((1 - x * x - y * y - z * z).coerceAtLeast(0f))
        // Out of the back of the device, where east is x, north y and up z.
        val east = -2 * (x * z + w * y)
        val north = -2 * (y * z - w * x)
        val up = -(1 - 2 * (x * x + y * y))
        val nowPitch = asin(up.coerceIn(-1f, 1f))
        // Straight up or down there is no telling which way it faces.
        val nowYaw = if (east * east + north * north > 0.01f) atan2(-east, north) else yaw
        val turn = if (known) Turn(wrapped(nowYaw - yaw), nowPitch - pitch) else null
        known = true
        yaw = nowYaw
        pitch = nowPitch
        return turn
    }

    private fun wrapped(angle: Float): Float = when {
        angle > Math.PI -> (angle - 2 * Math.PI).toFloat()
        angle < -Math.PI -> (angle + 2 * Math.PI).toFloat()
        else -> angle
    }
}
