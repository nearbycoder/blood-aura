package com.bloodaura.bloodxr.render

import android.app.Activity

/** The C++ in `cpp/render`. A handle is one running world, and belongs to the thread that opened it. */
internal object WorldNative {
    val isLoaded: Boolean = runCatching { System.loadLibrary("bloodxr_host") }.isSuccess

    external fun open(library: String, lookUp: Float): Long
    external fun openError(): String
    external fun close(handle: Long)
    external fun startGraphics(handle: Long): Boolean
    external fun frame(handle: Long, width: Int, height: Int, dt: Double): Boolean
    external fun error(handle: Long): String
    external fun feedback(handle: Long, buffer: FloatArray, spatial: Boolean): Int
    external fun command(handle: Long, op: Int, a: Int, b: Int, x: Float, y: Float, z: Float): Boolean

    external fun resize(handle: Long, width: Float, height: Float)
    external fun fingerDown(handle: Long, id: Int, x: Float, y: Float)
    external fun fingerMove(handle: Long, id: Int, x: Float, y: Float)
    external fun fingerUp(handle: Long, id: Int, x: Float, y: Float, cancelled: Boolean)
    external fun hover(handle: Long, x: Float, y: Float)
    external fun wheel(handle: Long, notches: Float)
    external fun turn(handle: Long, yaw: Float, pitch: Float)
    external fun dragView(handle: Long, dx: Float, dy: Float)
    external fun recenter(handle: Long)
    external fun letGo(handle: Long)

    /** Shows the world around the person. 0 when there is no headset for it, and [openError] says why. */
    external fun enterHeadset(handle: Long, activity: Activity): Long
    external fun headsetStep(handle: Long, headset: Long): Int
    external fun headsetError(headset: Long): String
    external fun headsetLeave(headset: Long)
    external fun headsetRecenter(headset: Long)
    external fun headsetStop(handle: Long, headset: Long)

    /** What [headsetStep] answers: `XrHeadset::Step` in `xr_headset.hpp`. */
    const val STEP_WAITING = 0
    const val STEP_FRAME = 1
    const val STEP_LEFT = 2
    const val STEP_FAILED = 3
}
