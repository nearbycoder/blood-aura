package com.bloodaura.bloodxr.render

import android.app.Activity
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.util.Log
import android.view.Choreographer
import com.bloodaura.core.xr.WorldStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * One running world and the thread it runs and draws on. It outlives the views that show it, so a world
 * goes on where it was when its window is brought back or opened to the full screen. A hidden world
 * stops immediately. After a short grace period it keeps its simulation but releases the GL context.
 */
internal class WorldSession(
    val worldId: String,
    private val library: String,
    private val lookUp: Float,
    private val sounds: WorldSounds,
    /** Runs on the world's thread each time the world has just been opened. */
    private val prepare: (Long) -> Unit = {},
) {
    private val thread = HandlerThread("world:$worldId", Process.THREAD_PRIORITY_DISPLAY).apply { start() }
    private val handler = Handler(thread.looper)

    private val mutableStatus = MutableStateFlow(WorldStatus.STARTING)
    val status: StateFlow<WorldStatus> = mutableStatus.asStateFlow()

    @Volatile
    private var released = false
    @Volatile
    private var closed = false

    // Everything below belongs to the world's thread.
    private var world = 0L
    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var config: EGLConfig? = null
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var surface: EGLSurface = EGL14.EGL_NO_SURFACE

    /** Keeps the context current while there is no view, for what is drawn elsewhere. */
    private var nowhere: EGLSurface = EGL14.EGL_NO_SURFACE
    private var problem = ""
    private var texture: SurfaceTexture? = null
    private var width = 1
    private var height = 1
    private var dpWidth = 1f
    private var dpHeight = 1f
    private var visible = false
    private var ticking = false
    private var interactive = false
    private var onHaptic: ((Float) -> Unit)? = null
    private val clock = WorldFrameClock()

    /** Set while the world is around the person. The view then waits. */
    private var headset = 0L
    private var onHeadsetEnd: ((String?) -> Unit)? = null

    private val tick = Choreographer.FrameCallback(::frame)
    private val retireGraphics = Runnable {
        // The headset can be presenting a world while its ordinary view is hidden.
        if (!released && headset == 0L && !visible) {
            dropSurface()
            closeGraphics()
        }
    }

    // ── Called from the UI thread ───────────────────────────────────────────────────────────────

    /** Draws to [texture] from now on, and no longer to whatever it drew to before. */
    fun attach(
        texture: SurfaceTexture,
        width: Int,
        height: Int,
        density: Float,
        visible: Boolean,
        interactive: Boolean,
        haptic: (Float) -> Unit,
    ) = post {
        dropSurface()
        if (world != 0L) WorldNative.letGo(world)
        this.texture = texture
        this.visible = visible
        this.interactive = interactive
        onHaptic = if (interactive) haptic else null
        measure(width, height, density)
        begin()
    }

    fun resize(texture: SurfaceTexture, width: Int, height: Int, density: Float) = post {
        if (texture === this.texture) measure(width, height, density)
    }

    /**
     * A true result transfers ownership from TextureView. Finish any in-flight EGL work before freeing
     * the texture, without blocking the UI. A late detach must never tear down a replacement view.
     * Queue cleanup even during release, until closeAll has finished on the render thread.
     */
    fun takeForRelease(texture: SurfaceTexture): Boolean = !closed && handler.post {
        try {
            if (texture === this.texture) {
                dropSurface()
                this.texture = null
                onHaptic = null
                visible = false
                if (world != 0L) WorldNative.letGo(world)
                retireWhenIdle()
            }
        } finally {
            texture.release()
        }
    }

    /** Whether the view with [texture] can be seen. One that has been replaced has no say any more. */
    fun show(texture: SurfaceTexture, visible: Boolean) = post {
        if (texture !== this.texture) return@post
        this.visible = visible
        if (visible) {
            begin()
        } else {
            stopFrames()
            if (world != 0L) WorldNative.letGo(world)
            retireWhenIdle()
        }
    }

    private fun retireWhenIdle() {
        if (context == EGL14.EGL_NO_CONTEXT || headset != 0L || released) return
        handler.removeCallbacks(retireGraphics)
        handler.postDelayed(retireGraphics, GRAPHICS_GRACE_MS)
    }

    /** A delayed touch, focus loss or sensor sample must not reach a replacement view. */
    fun input(source: SurfaceTexture, action: (Long) -> Unit) = post {
        if (source === texture && visible && interactive && headset == 0L && world != 0L) action(world)
    }

    /** Runs [action] with the world's handle, unless there is no world just now. */
    fun tell(action: (Long) -> Unit) = post { if (world != 0L) action(world) }

    fun recenter() = post {
        if (headset != 0L) WorldNative.headsetRecenter(headset) else if (world != 0L) WorldNative.recenter(world)
    }

    /**
     * Puts the world around the person on the headset, by way of [activity]. [ended] is called once on the
     * world's thread: with null when the person left, or with what went wrong.
     */
    fun enterHeadset(activity: Activity, ended: (String?) -> Unit) {
        val asked = post {
            if (headset != 0L) return@post ended("Already there.")
            if (!openWorld()) return@post ended(problem)
            sounds.prepare()
            headset = WorldNative.enterHeadset(world, activity)
            if (headset == 0L) {
                val why = WorldNative.openError()
                begin()
                return@post ended(why)
            }
            stopFrames()
            sounds.silence()
            onHeadsetEnd = ended
            handler.post(headsetTick)
        }
        if (!asked) ended("The world was closed.")
    }

    /** Asks the headset to let the person out, which takes it a moment. */
    fun leaveHeadset() = post { if (headset != 0L) WorldNative.headsetLeave(headset) }

    /** Ends it before the activity it was given goes away. */
    fun endHeadset() {
        val done = CountDownLatch(1)
        if (post { headsetEnded(null); done.countDown() }) done.await(1, TimeUnit.SECONDS)
    }

    fun restart() = post {
        closeAll()
        mutableStatus.value = WorldStatus.STARTING
        begin()
    }

    @Synchronized
    fun release() {
        if (released) return
        released = true
        handler.post {
            visible = false
            onHaptic = null
            closeAll()
            texture = null
            closed = true
        }
        // Later, because a display refresh the thread asked for may still be on its way.
        handler.postDelayed({ thread.quitSafely() }, LAST_REFRESH_MS)
    }

    @Synchronized
    private fun post(action: () -> Unit): Boolean = !released && handler.post(action)

    // ── On the world's thread ───────────────────────────────────────────────────────────────────

    private fun measure(width: Int, height: Int, density: Float) {
        this.width = width.coerceAtLeast(1)
        this.height = height.coerceAtLeast(1)
        dpWidth = this.width / density
        dpHeight = this.height / density
        if (world != 0L) WorldNative.resize(world, dpWidth, dpHeight)
    }

    /** Opens whatever isn't open yet, and starts the frames. */
    private fun begin() {
        if (released || headset != 0L || mutableStatus.value == WorldStatus.FAILED) return
        if (!visible || texture == null) return retireWhenIdle()
        if (!openWorld()) return
        if (surface == EGL14.EGL_NO_SURFACE && !openSurface()) return
        if (ticking) return
        if (interactive) sounds.prepare()
        ticking = true
        clock.reset()
        Choreographer.getInstance().postFrameCallback(tick)
    }

    private fun stopFrames() {
        if (headset == 0L) sounds.silence()
        if (ticking) Choreographer.getInstance().removeFrameCallback(tick)
        ticking = false
    }

    /** Makes sure there is a world and something to draw it with. */
    private fun openWorld(): Boolean {
        handler.removeCallbacks(retireGraphics)
        if (context != EGL14.EGL_NO_CONTEXT && world != 0L) return true
        if (context == EGL14.EGL_NO_CONTEXT) {
            mutableStatus.value = WorldStatus.STARTING
            if (!openGraphics()) {
                fail("This device can’t draw 3D worlds.")
                return false
            }
        }
        if (world == 0L) {
            world = WorldNative.open(library, lookUp)
            if (world == 0L) {
                fail(WorldNative.openError())
                return false
            }
            WorldNative.resize(world, dpWidth, dpHeight)
            prepare(world)
        }
        // A retained world needs a fresh renderer and a new upload of its existing meshes.
        if (WorldNative.startGraphics(world)) return true
        fail(WorldNative.error(world))
        return false
    }

    private val headsetTick = Runnable(::headsetFrame)

    /** The headset sets the pace: a step waits until it wants the next picture. */
    private fun headsetFrame() {
        if (headset == 0L) return
        when (WorldNative.headsetStep(world, headset)) {
            WorldNative.STEP_FRAME -> {
                feedback()
                handler.post(headsetTick)
            }
            WorldNative.STEP_WAITING -> handler.postDelayed(headsetTick, HEADSET_WAIT_MS)
            WorldNative.STEP_LEFT -> headsetEnded(null)
            else -> headsetEnded(WorldNative.headsetError(headset))
        }
    }

    private fun headsetEnded(why: String?, resume: Boolean = true) {
        if (headset == 0L) return
        if (why != null) Log.w(TAG, "$worldId left the headset: $why")
        sounds.silence()
        handler.removeCallbacks(headsetTick)
        WorldNative.headsetStop(world, headset)
        headset = 0L
        onHeadsetEnd?.invoke(why)
        onHeadsetEnd = null
        if (resume) begin()
    }

    private fun feedback() {
        val words = WorldNative.feedback(world, sounds.buffer, sounds.spatial)
        sounds.play(words)
        // OpenXR already delivers haptic events directly to the controllers.
        if (headset == 0L && words > 0 && sounds.buffer[0] > 0f) onHaptic?.invoke(sounds.buffer[0])
    }

    private fun frame(now: Long) {
        ticking = false
        if (headset != 0L || !visible || surface == EGL14.EGL_NO_SURFACE || world == 0L) return
        if (clock.advance(now, interactive)) {
            if (!WorldNative.frame(world, width, height, clock.deltaSeconds)) return fail(WorldNative.error(world))
            if (interactive) feedback()
            if (!EGL14.eglSwapBuffers(display, surface)) return recover(EGL14.eglGetError())
            mutableStatus.value = WorldStatus.RUNNING
        }
        scheduleFrame()
    }

    /** Sleeps until the next frame is due instead of waking at every display refresh to skip. */
    private fun scheduleFrame() {
        ticking = true
        val choreographer = Choreographer.getInstance()
        // The frame timestamp precedes rendering and swap. Delay from completion so slow
        // previews don't pay for their drawing time twice.
        val wait = if (interactive) 0L else clock.nanosUntilNextFrame(System.nanoTime(), interactive = false)
        val delayMs = ((wait - SCHEDULE_SLACK_NS).coerceAtLeast(0L)) / 1_000_000L
        if (delayMs > 0L) choreographer.postFrameCallbackDelayed(tick, delayMs)
        else choreographer.postFrameCallback(tick)
    }

    /** The world itself is unharmed: only what draws it has to be made again. */
    private fun recover(error: Int) {
        Log.w(TAG, "$worldId lost its surface (EGL 0x${error.toString(16)})")
        dropSurface()
        if (error != EGL14.EGL_CONTEXT_LOST) return
        closeGraphics()
        if (!openGraphics()) return fail("The graphics stopped and did not come back.")
        if (!WorldNative.startGraphics(world)) return fail(WorldNative.error(world))
        begin()
    }

    private fun fail(why: String) {
        Log.e(TAG, "$worldId stopped: $why")
        problem = why
        closeAll()
        mutableStatus.value = WorldStatus.FAILED
    }

    private fun closeAll() {
        handler.removeCallbacks(retireGraphics)
        headsetEnded(null, resume = false)
        dropSurface()
        if (world != 0L) WorldNative.close(world)
        world = 0L
        closeGraphics()
    }

    private fun openGraphics(): Boolean {
        if (config == null) {
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            val version = IntArray(2)
            if (!EGL14.eglInitialize(display, version, 0, version, 1)) return false
            // The display and its configurations are shared, even across context recreation.
            config = chooseConfig(samples = 4) ?: chooseConfig(samples = 0) ?: return false
        }
        val wanted = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE)
        context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, wanted, 0) ?: EGL14.EGL_NO_CONTEXT
        if (context == EGL14.EGL_NO_CONTEXT) return false
        val tiny = intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE)
        nowhere = EGL14.eglCreatePbufferSurface(display, config, tiny, 0) ?: EGL14.EGL_NO_SURFACE
        return EGL14.eglMakeCurrent(display, nowhere, nowhere, context)
    }

    private fun chooseConfig(samples: Int): EGLConfig? {
        val wanted = intArrayOf(
            EGL14.EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_DEPTH_SIZE, 24,
            EGL14.EGL_SAMPLE_BUFFERS, if (samples > 0) 1 else 0, EGL14.EGL_SAMPLES, samples,
            EGL14.EGL_NONE,
        )
        val found = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        val fine = EGL14.eglChooseConfig(display, wanted, 0, found, 0, 1, count, 0)
        return found[0].takeIf { fine && count[0] > 0 }
    }

    /** False when the view has gone in the meantime, which is no fault of the world's. */
    private fun openSurface(): Boolean {
        val made = runCatching {
            EGL14.eglCreateWindowSurface(display, config, texture, intArrayOf(EGL14.EGL_NONE), 0)
        }.getOrNull() ?: EGL14.EGL_NO_SURFACE
        if (made == EGL14.EGL_NO_SURFACE) return false
        surface = made
        if (EGL14.eglMakeCurrent(display, surface, surface, context)) return true
        dropSurface()
        return false
    }

    private fun dropSurface() {
        stopFrames()
        if (surface == EGL14.EGL_NO_SURFACE) return
        EGL14.eglMakeCurrent(display, nowhere, nowhere, context)
        EGL14.eglDestroySurface(display, surface)
        surface = EGL14.EGL_NO_SURFACE
    }

    private fun closeGraphics() {
        if (context == EGL14.EGL_NO_CONTEXT) return
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        if (nowhere != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, nowhere)
        EGL14.eglDestroyContext(display, context)
        nowhere = EGL14.EGL_NO_SURFACE
        context = EGL14.EGL_NO_CONTEXT
        EGL14.eglReleaseThread()
    }

    private companion object {
        const val TAG = "WorldSession"

        const val HEADSET_WAIT_MS = 10L
        const val LAST_REFRESH_MS = 200L
        // Keep rapid focus changes and view replacements off the shader compilation path.
        const val GRAPHICS_GRACE_MS = 8_000L
        /** Aim a little early so posting and dispatch delays still catch the intended vsync. */
        const val SCHEDULE_SLACK_NS = 2_000_000L
        const val EGL_OPENGL_ES3_BIT = 0x40
    }
}
