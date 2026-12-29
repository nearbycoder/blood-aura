package com.bloodaura.bloodxr.render

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.SurfaceTexture
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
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
    private var coveredByShell = false
    private val active: Boolean get() = !coveredByShell && isAttachedToWindow && isShown && windowVisibility == VISIBLE &&
        hostLifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) != false

    private val density = resources.displayMetrics.density
    private val sensors = context.getSystemService(SensorManager::class.java)
    private val turning = if (touchable) sensors?.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR) else null
    private var tilt = false
    private var listening = false
    private val gaze = Gaze()
    private var lastBuzz = 0L
    private val drag = LookDrag()

    init {
        isOpaque = true
        surfaceTextureListener = this
    }

    override fun setCovered(covered: Boolean) {
        if (coveredByShell == covered) return
        coveredByShell = covered
        if (covered) drag.end()
        updateVisibility()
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
        hostLifecycle?.removeObserver(lifecycleObserver)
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
        // A transient 0×0 size during detach or re-layout would collapse the lens and touch positions.
        if (width > 0 && height > 0) session.resize(texture, width, height, density)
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
        // Stop drawing, audio, tilt and any held touch before the surface teardown catches up.
        hostLifecycle?.removeObserver(lifecycleObserver)
        hostLifecycle = null
        updateVisibility(false)
        drag.end()
        super.onDetachedFromWindow()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        listenForTilt(active && hasWindowFocus)
        if (!hasWindowFocus) {
            // A system overlay or app switch can drop focus without a final ACTION_CANCEL.
            drag.end()
            if (touchable) input { WorldNative.letGo(it) }
        }
    }

    // ── Touch, mouse and trackpad ───────────────────────────────────────────────────────────────

    private fun input(action: (Long) -> Unit) {
        surfaceTexture?.let { session.input(it, action) }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!touchable || coveredByShell) return false
        val action = event.actionMasked
        val at = event.actionIndex
        if (action == MotionEvent.ACTION_DOWN) {
            // A drag in here belongs to the world, not to whatever scrolls or moves around it.
            parent?.requestDisallowInterceptTouchEvent(true)
            drag.start(
                event.x,
                event.y,
                event.isFromSource(InputDevice.SOURCE_MOUSE) && event.buttonState and MotionEvent.BUTTON_PRIMARY == 0,
            )
        }
        if (drag.active) {
            when (action) {
                MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                    if (drag.move(event.x, event.y, density) && (drag.dx != 0f || drag.dy != 0f)) {
                        val dx = drag.dx
                        val dy = drag.dy
                        input { WorldNative.dragView(it, dx, dy) }
                    }
                    if (action == MotionEvent.ACTION_UP) drag.end()
                }
                MotionEvent.ACTION_CANCEL -> {
                    drag.end()
                    input { WorldNative.letGo(it) }
                }
            }
            return true
        }
        when (action) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val id = event.getPointerId(at)
                val x = event.getX(at) / density
                val y = event.getY(at) / density
                input { WorldNative.fingerDown(it, id, x, y) }
            }
            MotionEvent.ACTION_MOVE -> {
                val count = event.pointerCount
                if (count == 1) {
                    val id = event.getPointerId(0)
                    val x = event.getX(0) / density
                    val y = event.getY(0) / density
                    input { WorldNative.fingerMove(it, id, x, y) }
                } else if (count > 1) {
                    // One post per multi-touch move instead of one per finger keeps the queue short.
                    val ids = IntArray(count)
                    val places = FloatArray(count * 2)
                    for (i in 0 until count) {
                        ids[i] = event.getPointerId(i)
                        places[i * 2] = event.getX(i) / density
                        places[i * 2 + 1] = event.getY(i) / density
                    }
                    input {
                        for (i in 0 until count) {
                            WorldNative.fingerMove(it, ids[i], places[i * 2], places[i * 2 + 1])
                        }
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val id = event.getPointerId(at)
                val x = event.getX(at) / density
                val y = event.getY(at) / density
                input { WorldNative.fingerUp(it, id, x, y, false) }
            }
            MotionEvent.ACTION_CANCEL -> input { WorldNative.letGo(it) }
        }
        return true
    }

    override fun onHoverEvent(event: MotionEvent): Boolean {
        if (!touchable) return super.onHoverEvent(event)
        val x = event.x / density
        val y = event.y / density
        input { WorldNative.hover(it, x, y) }
        return true
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (!touchable || event.actionMasked != MotionEvent.ACTION_SCROLL) return super.onGenericMotionEvent(event)
        val notches = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
        input { WorldNative.wheel(it, notches) }
        return true
    }

    private fun buzz(strength: Float) {
        val now = SystemClock.uptimeMillis()
        if (now - lastBuzz < SHORTEST_BUZZ_MS) return
        lastBuzz = now
        performHapticFeedback(if (strength > 0.5f) HapticFeedbackConstants.KEYBOARD_TAP else HapticFeedbackConstants.CLOCK_TICK)
    }

    // ── Turning the device ──────────────────────────────────────────────────────────────────────

    private fun listenForTilt(running: Boolean = active) {
        val sensor = turning ?: return
        val manager = sensors ?: return
        val wanted = tilt && running && hasWindowFocus()
        if (wanted == listening) return
        gaze.forget()
        if (wanted) {
            listening = manager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME)
        } else {
            manager.unregisterListener(this)
            listening = false
        }
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (!listening || !active) return
        val turn = gaze.turned(event.values) ?: return
        input { WorldNative.turn(it, turn.yaw, turn.pitch) }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private companion object {
        const val SHORTEST_BUZZ_MS = 60L
    }
}

/** A mouse or trackpad press that turns the view instead of reaching into the world. */
internal class LookDrag {
    var active = false
        private set
    var dx = 0f
        private set
    var dy = 0f
        private set
    private var lastX = 0f
    private var lastY = 0f

    fun start(x: Float, y: Float, looks: Boolean) {
        active = looks
        lastX = x
        lastY = y
        dx = 0f
        dy = 0f
    }

    /** Reports the movement from the previous place, in dp, and whether this press is still a look. */
    fun move(x: Float, y: Float, density: Float): Boolean {
        if (!active) return false
        dx = (x - lastX) / density
        dy = (y - lastY) / density
        lastX = x
        lastY = y
        return true
    }

    /** Stops looking on release, cancellation or losing focus, so nothing stays swallowed. */
    fun end() {
        active = false
        dx = 0f
        dy = 0f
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
        if (rotation.size < 3) return null
        val (x, y, z) = rotation
        val w = if (rotation.size > 3) rotation[3] else kotlin.math.sqrt((1 - x * x - y * y - z * z).coerceAtLeast(0f))
        if (!x.isFinite() || !y.isFinite() || !z.isFinite() || !w.isFinite()) return null
        // Out of the back of the device, where east is x, north y and up z.
        val east = -2 * (x * z + w * y)
        val north = -2 * (y * z - w * x)
        val up = -(1 - 2 * (x * x + y * y))
        val nowPitch = asin(up.coerceIn(-1f, 1f))
        // Straight up or down there is no telling which way it faces.
        val nowYaw = if (east * east + north * north > 0.01f) atan2(-east, north) else yaw
        if (!nowYaw.isFinite() || !nowPitch.isFinite()) return null
        if (known && nowYaw == yaw && nowPitch == pitch) return null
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
