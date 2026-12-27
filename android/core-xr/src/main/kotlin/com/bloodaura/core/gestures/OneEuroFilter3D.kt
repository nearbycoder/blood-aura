package com.bloodaura.core.gestures

import com.bloodaura.core.hardware.Vec3
import kotlin.math.PI

/**
 * Adaptive 3D One-Euro low-pass filter used to stabilise hand/gaze rays
 * without adding perceptible lag.
 *
 * The One-Euro filter runs two exponential low-pass stages:
 *  1. The derivative (speed) of the input is low-pass filtered at
 *     [derivativeCutoffHz].
 *  2. The adaptive cutoff `minCutoffHz + beta * speed` is used to low-pass
 *     the input itself. Slow, jittery motion gets heavy smoothing; fast
 *     motion opens the cutoff so the output tracks the hand with minimal lag.
 *
 * All vector operations are done component-wise, while the adaptive cutoff
 * is driven by the 3D speed magnitude so every axis shares the same response.
 */
class OneEuroFilter3D(
    val minCutoffHz: Float = 1.0f,
    val beta: Float = 0.7f,
    val derivativeCutoffHz: Float = 1.0f,
) {
    init {
        require(minCutoffHz > 0f && minCutoffHz.isFinite()) { "minCutoffHz must be > 0" }
        require(beta >= 0f && beta.isFinite()) { "beta must be >= 0" }
        require(derivativeCutoffHz > 0f && derivativeCutoffHz.isFinite()) {
            "derivativeCutoffHz must be > 0"
        }
    }

    private var lastTimestampSeconds: Double? = null
    private var lastRaw: Vec3 = Vec3.ZERO
    private var lastFiltered: Vec3 = Vec3.ZERO
    private var lastDerivative: Vec3 = Vec3.ZERO

    /** True once at least one finite sample has been accepted. */
    val isInitialized: Boolean get() = lastTimestampSeconds != null

    /** Most recent filtered sample, or null before the first sample. */
    val current: Vec3? get() = if (isInitialized) lastFiltered else null

    /** Clears all history so the next sample is returned untouched. */
    fun reset() {
        lastTimestampSeconds = null
        lastRaw = Vec3.ZERO
        lastFiltered = Vec3.ZERO
        lastDerivative = Vec3.ZERO
    }

    /**
     * Filters [raw] at [timestampSeconds] (monotonic seconds).
     *
     * The first sample is returned as-is. Non-finite samples and samples with a
     * non-advancing timestamp return the current filtered value unchanged.
     */
    fun filter(raw: Vec3, timestampSeconds: Float): Vec3 =
        filterAtSeconds(raw, timestampSeconds.toDouble())

    /**
     * Convenience overload taking the millisecond timestamps carried by
     * [com.bloodaura.core.hardware.HandFrame]. Uses double-second timekeeping
     * so large epoch timestamps keep sub-millisecond precision.
     */
    fun filterMillis(raw: Vec3, timestampMillis: Long): Vec3 =
        filterAtSeconds(raw, timestampMillis / 1000.0)

    private fun filterAtSeconds(raw: Vec3, timestampSeconds: Double): Vec3 {
        val safeRaw = if (raw.isFinite) raw else (if (isInitialized) lastFiltered else Vec3.ZERO)
        val previousTimestamp = lastTimestampSeconds
        if (previousTimestamp == null) {
            lastTimestampSeconds = timestampSeconds
            lastRaw = safeRaw
            lastFiltered = safeRaw
            lastDerivative = Vec3.ZERO
            return safeRaw
        }

        val dtDouble = timestampSeconds - previousTimestamp
        if (!dtDouble.isFinite() || dtDouble <= 1e-9) {
            return lastFiltered
        }
        val dt = dtDouble.toFloat()

        // 1. Low-pass the derivative to estimate the current speed.
        val rawDerivative = (safeRaw - lastRaw) / dt
        val derivativeAlpha = smoothingFactor(derivativeCutoffHz, dt)
        val derivative = lastDerivative * (1f - derivativeAlpha) + rawDerivative * derivativeAlpha
        val speed = derivative.length()

        // 2. Use the adaptive cutoff for the signal itself.
        val cutoffHz = minCutoffHz + beta * speed
        val alpha = smoothingFactor(cutoffHz, dt)
        val filtered = lastFiltered * (1f - alpha) + safeRaw * alpha

        lastTimestampSeconds = timestampSeconds
        lastRaw = safeRaw
        lastFiltered = filtered
        lastDerivative = derivative
        return filtered
    }

    companion object {
        /** Exponential smoothing factor for a cutoff frequency and frame delta. */
        fun smoothingFactor(cutoffHz: Float, dtSeconds: Float): Float {
            if (dtSeconds <= 0f) return 1f
            val cutoff = cutoffHz.coerceAtLeast(1e-4f)
            val tau = 1f / (2f * PI.toFloat() * cutoff)
            return 1f / (1f + tau / dtSeconds)
        }
    }
}
