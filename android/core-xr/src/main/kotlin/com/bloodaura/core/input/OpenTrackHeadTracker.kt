package com.bloodaura.core.input

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/**
 * 6DoF head pose consumed by [OpenTrackHeadTracker].
 *
 * Position is in centimetres relative to the tracking origin (the neutral head
 * position). Rotation is in degrees:
 *
 * - `+X` = right, `+Y` = up, `+Z` = forward
 * - `yawDeg` = positive turns the head to the right
 * - `pitchDeg` = positive looks up
 * - `rollDeg` = positive tilts the right ear toward the right shoulder
 */
data class OpenTrackHeadPose(
    val xCm: Double = 0.0,
    val yCm: Double = 0.0,
    val zCm: Double = 0.0,
    val yawDeg: Double = 0.0,
    val pitchDeg: Double = 0.0,
    val rollDeg: Double = 0.0,
) {
    fun isFinite(): Boolean =
        xCm.isFinite() &&
            yCm.isFinite() &&
            zCm.isFinite() &&
            yawDeg.isFinite() &&
            pitchDeg.isFinite() &&
            rollDeg.isFinite()

    /** Returns a copy with the translational axes shifted by the supplied amounts. */
    fun translated(dxCm: Double, dyCm: Double, dzCm: Double): OpenTrackHeadPose =
        copy(xCm = xCm + dxCm, yCm = yCm + dyCm, zCm = zCm + dzCm)

    companion object {
        val ZERO: OpenTrackHeadPose = OpenTrackHeadPose()
    }
}

/**
 * Wire-compatible OpenTrack / TrackIR UDP payload codec.
 *
 * The packet is exactly 48 bytes: six little-endian IEEE 754 binary64 values in
 * the canonical OpenTrack order `[x_cm, y_cm, z_cm, yaw_deg, pitch_deg, roll_deg]`.
 * Standard OpenTrack listens on UDP port 4242.
 *
 * Both directions are allocation-free when callers reuse their `ByteArray`
 * and `DoubleArray` buffers (manual byte shuffling — no `ByteBuffer.wrap`).
 */
object OpenTrackPacketCodec {
    const val PACKET_SIZE_BYTES: Int = 48
    const val DEFAULT_PORT: Int = 4242
    const val AXIS_COUNT: Int = 6

    /** Writes [pose] as a 48-byte little-endian OpenTrack payload into [out]. */
    fun encode(pose: OpenTrackHeadPose, out: ByteArray, offset: Int = 0): Boolean {
        if (offset < 0 || out.size - offset < PACKET_SIZE_BYTES) return false
        if (!pose.isFinite()) return false
        writeDoubleLittleEndian(pose.xCm, out, offset)
        writeDoubleLittleEndian(pose.yCm, out, offset + 8)
        writeDoubleLittleEndian(pose.zCm, out, offset + 16)
        writeDoubleLittleEndian(pose.yawDeg, out, offset + 24)
        writeDoubleLittleEndian(pose.pitchDeg, out, offset + 32)
        writeDoubleLittleEndian(pose.rollDeg, out, offset + 40)
        return true
    }

    /**
     * Writes six precomputed axis values `[x, y, z, yaw, pitch, roll]` into
     * [out] without allocating. Returns `false` (leaving [out] untouched) if
     * the buffer is too small, [axes] is too short, or any value is non-finite.
     */
    fun encodeAxes(axes: DoubleArray, out: ByteArray, offset: Int = 0): Boolean {
        if (axes.size < AXIS_COUNT) return false
        if (offset < 0 || out.size - offset < PACKET_SIZE_BYTES) return false
        for (i in 0 until AXIS_COUNT) {
            if (!axes[i].isFinite()) return false
        }
        for (i in 0 until AXIS_COUNT) {
            writeDoubleLittleEndian(axes[i], out, offset + i * 8)
        }
        return true
    }

    /** Reads six little-endian doubles from [bytes] into [out]; no allocation. */
    fun decodeInto(bytes: ByteArray, out: DoubleArray, offset: Int = 0): Boolean {
        if (offset < 0 || bytes.size - offset < PACKET_SIZE_BYTES) return false
        if (out.size < AXIS_COUNT) return false
        for (i in 0 until AXIS_COUNT) {
            out[i] = readDoubleLittleEndian(bytes, offset + i * 8)
        }
        return true
    }

    /** Decodes a 48-byte packet, or returns `null` when the slice is too short. */
    fun decode(bytes: ByteArray, offset: Int = 0): OpenTrackHeadPose? {
        if (offset < 0 || bytes.size - offset < PACKET_SIZE_BYTES) return null
        return OpenTrackHeadPose(
            xCm = readDoubleLittleEndian(bytes, offset),
            yCm = readDoubleLittleEndian(bytes, offset + 8),
            zCm = readDoubleLittleEndian(bytes, offset + 16),
            yawDeg = readDoubleLittleEndian(bytes, offset + 24),
            pitchDeg = readDoubleLittleEndian(bytes, offset + 32),
            rollDeg = readDoubleLittleEndian(bytes, offset + 40),
        )
    }

    fun writeDoubleLittleEndian(value: Double, out: ByteArray, offset: Int) {
        val bits = java.lang.Double.doubleToRawLongBits(value)
        out[offset] = (bits and 0xFFL).toByte()
        out[offset + 1] = ((bits ushr 8) and 0xFFL).toByte()
        out[offset + 2] = ((bits ushr 16) and 0xFFL).toByte()
        out[offset + 3] = ((bits ushr 24) and 0xFFL).toByte()
        out[offset + 4] = ((bits ushr 32) and 0xFFL).toByte()
        out[offset + 5] = ((bits ushr 40) and 0xFFL).toByte()
        out[offset + 6] = ((bits ushr 48) and 0xFFL).toByte()
        out[offset + 7] = ((bits ushr 56) and 0xFFL).toByte()
    }

    fun readDoubleLittleEndian(src: ByteArray, offset: Int): Double {
        var bits = 0L
        for (i in 0 until 8) {
            bits = bits or ((src[offset + i].toLong() and 0xFFL) shl (i * 8))
        }
        return java.lang.Double.longBitsToDouble(bits)
    }
}

/** One anchor point of an [AxisResponseCurve]: head input degrees -> sim output degrees. */
data class ResponseCurvePoint(
    val inputDeg: Double,
    val outputDeg: Double,
)

/**
 * Per-axis head-to-cockpit response curve (piecewise linear or monotone cubic
 * Hermite) with deadzone, asymmetric positive/negative anchors, output clamp
 * and an invert flag.
 *
 * Anchors are absolute input/output magnitudes in degrees. The curve always
 * starts at `(deadzoneDeg, 0)`, interpolates through the positive (or negative)
 * points, extrapolates the last segment, and saturates at [outputClampDeg].
 * Negative input uses [negativePoints] when supplied, mirrored positive points
 * otherwise.
 *
 * [map] is allocation-free and safe to call from the 90 Hz tracking hot path.
 */
class AxisResponseCurve(
    val deadzoneDeg: Double = DEFAULT_DEADZONE_DEG,
    positivePoints: List<ResponseCurvePoint> = emptyList(),
    negativePoints: List<ResponseCurvePoint> = emptyList(),
    val outputClampDeg: Double = DEFAULT_OUTPUT_CLAMP_DEG,
    val invert: Boolean = false,
    val hermite: Boolean = false,
) {
    private val posXs: DoubleArray
    private val posYs: DoubleArray
    private val posMs: DoubleArray
    private val negXs: DoubleArray
    private val negYs: DoubleArray
    private val negMs: DoubleArray

    init {
        require(deadzoneDeg.isFinite() && deadzoneDeg >= 0.0) {
            "deadzoneDeg must be finite and non-negative"
        }
        require(outputClampDeg.isFinite() && outputClampDeg > 0.0) {
            "outputClampDeg must be finite and positive"
        }
        val pos = buildNodes(deadzoneDeg, positivePoints, outputClampDeg, hermite)
        posXs = pos.xs
        posYs = pos.ys
        posMs = pos.ms
        val neg = if (negativePoints.isEmpty()) {
            pos
        } else {
            buildNodes(deadzoneDeg, negativePoints, outputClampDeg, hermite)
        }
        negXs = neg.xs
        negYs = neg.ys
        negMs = neg.ms
    }

    /** Maps one head axis input (degrees) to the virtual cockpit angle (degrees). */
    fun map(inputDeg: Double): Double {
        if (!inputDeg.isFinite()) return 0.0
        val magnitude = abs(inputDeg)
        if (magnitude <= deadzoneDeg) return 0.0
        val sign = if (inputDeg < 0.0) -1.0 else 1.0
        val useNegative = inputDeg < 0.0
        val xs = if (useNegative) negXs else posXs
        val ys = if (useNegative) negYs else posYs
        val ms = if (useNegative) negMs else posMs
        val last = xs.size - 1

        var mapped: Double
        if (magnitude >= xs[last]) {
            val slope = (ys[last] - ys[last - 1]) / (xs[last] - xs[last - 1])
            mapped = ys[last] + slope * (magnitude - xs[last])
        } else {
            var segment = 0
            while (segment < last - 1 && magnitude > xs[segment + 1]) {
                segment++
            }
            val x0 = xs[segment]
            val x1 = xs[segment + 1]
            val y0 = ys[segment]
            val y1 = ys[segment + 1]
            val h = x1 - x0
            val t = (magnitude - x0) / h
            mapped = if (hermite) {
                val t2 = t * t
                val t3 = t2 * t
                val h00 = 2.0 * t3 - 3.0 * t2 + 1.0
                val h10 = t3 - 2.0 * t2 + t
                val h01 = -2.0 * t3 + 3.0 * t2
                val h11 = t3 - t2
                h00 * y0 + h10 * h * ms[segment] + h01 * y1 + h11 * h * ms[segment + 1]
            } else {
                y0 + (y1 - y0) * t
            }
        }

        if (mapped < 0.0) mapped = 0.0
        if (mapped > outputClampDeg) mapped = outputClampDeg
        val signed = sign * mapped
        return if (invert) -signed else signed
    }

    private data class CurveNodes(
        val xs: DoubleArray,
        val ys: DoubleArray,
        val ms: DoubleArray,
    )

    private fun buildNodes(
        deadzone: Double,
        points: List<ResponseCurvePoint>,
        clamp: Double,
        hermite: Boolean,
    ): CurveNodes {
        val valid = points
            .filter { it.inputDeg.isFinite() && it.outputDeg.isFinite() && it.inputDeg > deadzone }
            .sortedBy { it.inputDeg }
        val xsList = ArrayList<Double>(valid.size + 1)
        val ysList = ArrayList<Double>(valid.size + 1)
        xsList.add(deadzone)
        ysList.add(0.0)
        if (valid.isEmpty()) {
            xsList.add(deadzone + clamp)
            ysList.add(clamp)
        } else {
            for (point in valid) {
                val y = point.outputDeg.coerceIn(0.0, clamp)
                val lastIndex = xsList.size - 1
                if (lastIndex >= 1 && xsList[lastIndex] == point.inputDeg) {
                    ysList[lastIndex] = y
                } else {
                    xsList.add(point.inputDeg)
                    ysList.add(y)
                }
            }
        }
        val n = xsList.size
        val xs = DoubleArray(n)
        val ys = DoubleArray(n)
        for (i in 0 until n) {
            xs[i] = xsList[i]
            ys[i] = ysList[i]
        }
        if (!hermite) return CurveNodes(xs, ys, DoubleArray(0))

        // Monotone cubic Hermite tangents (Fritsch-Carlson harmonic mean).
        val secants = DoubleArray(n - 1)
        for (i in 0 until n - 1) {
            secants[i] = (ys[i + 1] - ys[i]) / (xs[i + 1] - xs[i])
        }
        val ms = DoubleArray(n)
        ms[0] = secants[0]
        ms[n - 1] = secants[n - 2]
        for (i in 1 until n - 1) {
            val d0 = secants[i - 1]
            val d1 = secants[i]
            if (d0 <= 0.0 || d1 <= 0.0) {
                ms[i] = 0.0
            } else {
                val h0 = xs[i] - xs[i - 1]
                val h1 = xs[i + 1] - xs[i]
                val w1 = 2.0 * h1 + h0
                val w2 = h1 + 2.0 * h0
                ms[i] = (w1 + w2) / (w1 / d0 + w2 / d1)
            }
        }
        return CurveNodes(xs, ys, ms)
    }

    companion object {
        const val DEFAULT_DEADZONE_DEG: Double = 0.0
        const val DEFAULT_OUTPUT_CLAMP_DEG: Double = 180.0
    }
}

/**
 * Neck-pivot compensation model.
 *
 * The IMU/eye sits ahead of the cervical spine pivot (8–10 cm is anatomical).
 * When the head yaws/pitches/rolls about the neck, an eye-point tracker reports
 * an arc translation `(R - I) * o` in addition to the rotation. Subtracting that
 * eye arc converts the measured eye translation back to the neck pivot so the
 * virtual cockpit orbits the player's neck instead of sliding sideways.
 */
data class NeckPivotModel(
    val eyeForwardCm: Double = DEFAULT_EYE_FORWARD_CM,
    val eyeUpCm: Double = DEFAULT_EYE_UP_CM,
    val enabled: Boolean = true,
) {
    init {
        require(eyeForwardCm.isFinite() && eyeUpCm.isFinite()) {
            "Neck pivot offsets must be finite"
        }
    }

    /** Returns a compensated copy; allocates a pose, use [compensateComponents] in hot paths. */
    fun compensate(pose: OpenTrackHeadPose): OpenTrackHeadPose {
        if (!enabled) return pose
        val out = DoubleArray(OpenTrackPacketCodec.AXIS_COUNT)
        compensateComponents(
            pose.xCm, pose.yCm, pose.zCm,
            pose.yawDeg, pose.pitchDeg, pose.rollDeg,
            out,
        )
        return OpenTrackHeadPose(out[0], out[1], out[2], out[3], out[4], out[5])
    }

    /**
     * Zero-allocation component form. Writes `[x, y, z, yaw, pitch, roll]` into
     * [out]; only the translation axes are changed.
     */
    fun compensateComponents(
        xCm: Double,
        yCm: Double,
        zCm: Double,
        yawDeg: Double,
        pitchDeg: Double,
        rollDeg: Double,
        out: DoubleArray,
    ) {
        if (!enabled) {
            out[0] = xCm
            out[1] = yCm
            out[2] = zCm
            out[3] = yawDeg
            out[4] = pitchDeg
            out[5] = rollDeg
            return
        }
        val yaw = Math.toRadians(yawDeg)
        val pitch = Math.toRadians(pitchDeg)
        val roll = Math.toRadians(rollDeg)
        val cy = cos(yaw)
        val sy = sin(yaw)
        val cp = cos(pitch)
        val sp = sin(pitch)
        val cr = cos(roll)
        val sr = sin(roll)

        // Eye offset vector o = (0, eyeUpCm, eyeForwardCm).
        // Apply R = Ry(yaw) * Rx(pitch) * Rz(roll).
        val x1 = -eyeUpCm * sr
        val y1 = eyeUpCm * cr
        val z1 = eyeForwardCm

        val x2 = x1
        val y2 = y1 * cp + z1 * sp
        val z2 = -y1 * sp + z1 * cp

        val x3 = x2 * cy + z2 * sy
        val y3 = y2
        val z3 = -x2 * sy + z2 * cy

        val deltaX = x3
        val deltaY = y3 - eyeUpCm
        val deltaZ = z3 - eyeForwardCm

        out[0] = xCm - deltaX
        out[1] = yCm - deltaY
        out[2] = zCm - deltaZ
        out[3] = yawDeg
        out[4] = pitchDeg
        out[5] = rollDeg
    }

    companion object {
        const val DEFAULT_EYE_FORWARD_CM: Double = 9.0
        const val DEFAULT_EYE_UP_CM: Double = 0.0
    }
}

/**
 * Accela-style velocity-adaptive exponential smoothing configuration.
 *
 * Each axis uses a first-order low-pass whose cutoff frequency rises from
 * [baseCutoffHz] for slow drift up to [maxCutoffHz] as target speed grows by
 * [velocityGainHzPerUnit] per unit/second (degrees/s for rotations, cm/s for
 * translations). Slow micro-jitter is filtered while fast look-arounds keep
 * near-1:1 latency.
 */
data class AccelaSmoothingConfig(
    val enabled: Boolean = true,
    val baseCutoffHz: Double = 4.0,
    val maxCutoffHz: Double = 40.0,
    val velocityGainHzPerUnit: Double = 0.45,
) {
    init {
        require(baseCutoffHz.isFinite() && baseCutoffHz >= 0.0) {
            "baseCutoffHz must be finite and non-negative"
        }
        require(maxCutoffHz.isFinite() && maxCutoffHz >= baseCutoffHz) {
            "maxCutoffHz must be finite and >= baseCutoffHz"
        }
        require(velocityGainHzPerUnit.isFinite() && velocityGainHzPerUnit >= 0.0) {
            "velocityGainHzPerUnit must be finite and non-negative"
        }
    }

    companion object {
        val DISABLED: AccelaSmoothingConfig = AccelaSmoothingConfig(
            enabled = false,
            baseCutoffHz = 0.0,
            maxCutoffHz = 0.0,
            velocityGainHzPerUnit = 0.0,
        )
    }
}

/**
 * Allocation-free, 6-axis Accela velocity-adaptive smoothing filter.
 *
 * The filter works on `[x, y, z, yaw, pitch, roll]` arrays so the tracker hot
 * path never creates per-frame objects.
 */
class HeadSmoother(config: AccelaSmoothingConfig = AccelaSmoothingConfig()) {
    var config: AccelaSmoothingConfig = config
        private set

    private val current = DoubleArray(OpenTrackPacketCodec.AXIS_COUNT)
    private val previousTarget = DoubleArray(OpenTrackPacketCodec.AXIS_COUNT)
    private val poseTargetScratch = DoubleArray(OpenTrackPacketCodec.AXIS_COUNT)
    private var initialized = false

    val isInitialized: Boolean get() = initialized

    fun updateConfig(newConfig: AccelaSmoothingConfig) {
        config = newConfig
    }

    fun reset() {
        initialized = false
    }

    /** Copies the current smoothed axes into [out]; zeros when uninitialized. */
    fun currentInto(out: DoubleArray) {
        if (out.size < OpenTrackPacketCodec.AXIS_COUNT) return
        if (!initialized) {
            for (i in 0 until OpenTrackPacketCodec.AXIS_COUNT) out[i] = 0.0
            return
        }
        for (i in 0 until OpenTrackPacketCodec.AXIS_COUNT) out[i] = current[i]
    }

    fun processInto(
        target: OpenTrackHeadPose,
        dtSeconds: Double,
        out: DoubleArray,
    ) {
        poseTargetScratch[0] = target.xCm
        poseTargetScratch[1] = target.yCm
        poseTargetScratch[2] = target.zCm
        poseTargetScratch[3] = target.yawDeg
        poseTargetScratch[4] = target.pitchDeg
        poseTargetScratch[5] = target.rollDeg
        processInto(poseTargetScratch, dtSeconds, out)
    }

    fun processInto(
        target: DoubleArray,
        dtSeconds: Double,
        out: DoubleArray,
    ) {
        if (target.size < OpenTrackPacketCodec.AXIS_COUNT ||
            out.size < OpenTrackPacketCodec.AXIS_COUNT
        ) {
            return
        }
        if (!config.enabled || !initialized) {
            snapTo(target, out)
            return
        }
        if (dtSeconds <= 0.0 || !dtSeconds.isFinite()) {
            for (i in 0 until OpenTrackPacketCodec.AXIS_COUNT) out[i] = current[i]
            return
        }
        val dt = if (dtSeconds > MAX_DT_SECONDS) MAX_DT_SECONDS else dtSeconds
        for (i in 0 until OpenTrackPacketCodec.AXIS_COUNT) {
            val targetDelta = target[i] - previousTarget[i]
            val speed = abs(targetDelta) / dt
            var cutoff = config.baseCutoffHz + config.velocityGainHzPerUnit * speed
            if (cutoff > config.maxCutoffHz) cutoff = config.maxCutoffHz
            var alpha = 1.0 - exp(-TWO_PI * cutoff * dt)
            if (alpha < 0.0) alpha = 0.0
            if (alpha > 1.0) alpha = 1.0
            val next = current[i] + alpha * (target[i] - current[i])
            current[i] = next
            out[i] = next
            previousTarget[i] = target[i]
        }
    }

    /** Convenience allocating form for tests/UI previews. */
    fun process(target: OpenTrackHeadPose, dtSeconds: Double): OpenTrackHeadPose {
        val out = DoubleArray(OpenTrackPacketCodec.AXIS_COUNT)
        processInto(target, dtSeconds, out)
        return OpenTrackHeadPose(out[0], out[1], out[2], out[3], out[4], out[5])
    }

    private fun snapTo(target: DoubleArray, out: DoubleArray) {
        for (i in 0 until OpenTrackPacketCodec.AXIS_COUNT) {
            current[i] = target[i]
            previousTarget[i] = target[i]
            out[i] = target[i]
        }
        initialized = true
    }

    companion object {
        private const val TWO_PI: Double = 2.0 * Math.PI
        private const val MAX_DT_SECONDS: Double = 0.25
    }
}

/**
 * Built-in head-to-sim mapping presets tuned for popular OpenTrack-enabled sims.
 *
 * The virtual cockpit amplifies physical head rotation so a comfortable ~25°
 * physical turn covers a 110°+ virtual look, keeping the eyes inside Aura's
 * 70° FOV while still seeing the whole cockpit.
 */
enum class SimTrackProfile(
    val displayName: String,
    val yawCurve: AxisResponseCurve,
    val pitchCurve: AxisResponseCurve,
    val rollCurve: AxisResponseCurve,
    val lateralTranslationGain: Double,
    val verticalTranslationGain: Double,
    val longitudinalTranslationGain: Double,
    val rollCouplingPerYawDeg: Double,
    val smoothing: AccelaSmoothingConfig,
    val neckPivot: NeckPivotModel,
) {
    /** Unmodified 1:1 mapping, no smoothing or neck compensation. */
    RAW_1_TO_1(
        displayName = "Raw 1:1",
        yawCurve = AxisResponseCurve(
            deadzoneDeg = 0.0,
            positivePoints = listOf(
                ResponseCurvePoint(30.0, 30.0),
                ResponseCurvePoint(60.0, 60.0),
                ResponseCurvePoint(120.0, 120.0),
            ),
            outputClampDeg = 180.0,
        ),
        pitchCurve = AxisResponseCurve(
            deadzoneDeg = 0.0,
            positivePoints = listOf(
                ResponseCurvePoint(30.0, 30.0),
                ResponseCurvePoint(60.0, 60.0),
                ResponseCurvePoint(120.0, 120.0),
            ),
            outputClampDeg = 180.0,
        ),
        rollCurve = AxisResponseCurve(
            deadzoneDeg = 0.0,
            positivePoints = listOf(
                ResponseCurvePoint(30.0, 30.0),
                ResponseCurvePoint(60.0, 60.0),
                ResponseCurvePoint(120.0, 120.0),
            ),
            outputClampDeg = 180.0,
        ),
        lateralTranslationGain = 1.0,
        verticalTranslationGain = 1.0,
        longitudinalTranslationGain = 1.0,
        rollCouplingPerYawDeg = 0.0,
        smoothing = AccelaSmoothingConfig.DISABLED,
        neckPivot = NeckPivotModel(enabled = false),
    ),

    /** DCS World / combat flight: 4.5x yaw at 25° and full 6DoF lean. */
    FLIGHT_COMBAT_DCS(
        displayName = "DCS World Combat",
        yawCurve = AxisResponseCurve(
            deadzoneDeg = 1.0,
            positivePoints = listOf(
                ResponseCurvePoint(5.0, 8.0),
                ResponseCurvePoint(10.0, 28.0),
                ResponseCurvePoint(18.0, 68.0),
                ResponseCurvePoint(25.0, 112.5),
                ResponseCurvePoint(32.0, 152.0),
            ),
            outputClampDeg = 170.0,
        ),
        pitchCurve = AxisResponseCurve(
            deadzoneDeg = 1.0,
            positivePoints = listOf(
                ResponseCurvePoint(5.0, 8.0),
                ResponseCurvePoint(10.0, 26.0),
                ResponseCurvePoint(18.0, 62.0),
                ResponseCurvePoint(25.0, 95.0),
                ResponseCurvePoint(32.0, 135.0),
            ),
            outputClampDeg = 160.0,
        ),
        rollCurve = AxisResponseCurve(
            deadzoneDeg = 1.0,
            positivePoints = listOf(
                ResponseCurvePoint(5.0, 6.0),
                ResponseCurvePoint(12.0, 22.0),
                ResponseCurvePoint(25.0, 55.0),
                ResponseCurvePoint(35.0, 90.0),
            ),
            outputClampDeg = 120.0,
        ),
        lateralTranslationGain = 1.0,
        verticalTranslationGain = 1.0,
        longitudinalTranslationGain = 1.0,
        rollCouplingPerYawDeg = 0.0,
        smoothing = AccelaSmoothingConfig(
            enabled = true,
            baseCutoffHz = 5.0,
            maxCutoffHz = 40.0,
            velocityGainHzPerUnit = 0.45,
        ),
        neckPivot = NeckPivotModel(eyeForwardCm = 9.0),
    ),

    /** MSFS / X-Plane: smooth 3.0x yaw with an amplified instrument look-down curve. */
    CIVIL_FLIGHT_MSFS(
        displayName = "MSFS Civil Flight",
        yawCurve = AxisResponseCurve(
            deadzoneDeg = 1.5,
            positivePoints = listOf(
                ResponseCurvePoint(8.0, 10.0),
                ResponseCurvePoint(15.0, 28.0),
                ResponseCurvePoint(25.0, 75.0),
                ResponseCurvePoint(35.0, 112.0),
            ),
            outputClampDeg = 135.0,
        ),
        pitchCurve = AxisResponseCurve(
            deadzoneDeg = 1.5,
            positivePoints = listOf(
                ResponseCurvePoint(8.0, 8.0),
                ResponseCurvePoint(15.0, 20.0),
                ResponseCurvePoint(25.0, 42.0),
                ResponseCurvePoint(35.0, 68.0),
            ),
            negativePoints = listOf(
                ResponseCurvePoint(6.0, 10.0),
                ResponseCurvePoint(12.0, 32.0),
                ResponseCurvePoint(20.0, 62.0),
                ResponseCurvePoint(28.0, 88.0),
            ),
            outputClampDeg = 100.0,
        ),
        rollCurve = AxisResponseCurve(
            deadzoneDeg = 1.5,
            positivePoints = listOf(
                ResponseCurvePoint(10.0, 12.0),
                ResponseCurvePoint(20.0, 36.0),
                ResponseCurvePoint(30.0, 65.0),
            ),
            outputClampDeg = 100.0,
        ),
        lateralTranslationGain = 0.9,
        verticalTranslationGain = 0.8,
        longitudinalTranslationGain = 0.8,
        rollCouplingPerYawDeg = 0.0,
        smoothing = AccelaSmoothingConfig(
            enabled = true,
            baseCutoffHz = 2.8,
            maxCutoffHz = 22.0,
            velocityGainHzPerUnit = 0.28,
        ),
        neckPivot = NeckPivotModel(eyeForwardCm = 9.0),
    ),

    /** iRacing / Assetto Corsa / ETS2: yaw plus slight roll-to-apex, damped pitch and Z. */
    SIM_RACING_APEX(
        displayName = "Sim Racing Apex",
        yawCurve = AxisResponseCurve(
            deadzoneDeg = 1.5,
            positivePoints = listOf(
                ResponseCurvePoint(6.0, 8.0),
                ResponseCurvePoint(15.0, 32.0),
                ResponseCurvePoint(25.0, 68.0),
                ResponseCurvePoint(35.0, 100.0),
            ),
            outputClampDeg = 120.0,
        ),
        pitchCurve = AxisResponseCurve(
            deadzoneDeg = 2.0,
            positivePoints = listOf(
                ResponseCurvePoint(10.0, 6.0),
                ResponseCurvePoint(20.0, 16.0),
                ResponseCurvePoint(30.0, 28.0),
            ),
            outputClampDeg = 35.0,
        ),
        rollCurve = AxisResponseCurve(
            deadzoneDeg = 1.5,
            positivePoints = listOf(
                ResponseCurvePoint(10.0, 15.0),
                ResponseCurvePoint(20.0, 34.0),
                ResponseCurvePoint(30.0, 52.0),
            ),
            outputClampDeg = 65.0,
        ),
        lateralTranslationGain = 0.55,
        verticalTranslationGain = 0.35,
        longitudinalTranslationGain = 0.30,
        rollCouplingPerYawDeg = 0.10,
        smoothing = AccelaSmoothingConfig(
            enabled = true,
            baseCutoffHz = 4.5,
            maxCutoffHz = 28.0,
            velocityGainHzPerUnit = 0.30,
        ),
        neckPivot = NeckPivotModel(eyeForwardCm = 8.5),
    ),

    /** Elite Dangerous: wide vertical pitch for the overhead canopy view. */
    SPACE_SIM_ELITE(
        displayName = "Elite Dangerous Space",
        yawCurve = AxisResponseCurve(
            deadzoneDeg = 1.0,
            positivePoints = listOf(
                ResponseCurvePoint(8.0, 14.0),
                ResponseCurvePoint(16.0, 42.0),
                ResponseCurvePoint(25.0, 92.0),
                ResponseCurvePoint(35.0, 135.0),
            ),
            outputClampDeg = 160.0,
        ),
        pitchCurve = AxisResponseCurve(
            deadzoneDeg = 1.0,
            positivePoints = listOf(
                ResponseCurvePoint(10.0, 22.0),
                ResponseCurvePoint(25.0, 70.0),
                ResponseCurvePoint(40.0, 128.0),
                ResponseCurvePoint(55.0, 162.0),
            ),
            negativePoints = listOf(
                ResponseCurvePoint(10.0, 14.0),
                ResponseCurvePoint(25.0, 58.0),
                ResponseCurvePoint(40.0, 105.0),
            ),
            outputClampDeg = 175.0,
        ),
        rollCurve = AxisResponseCurve(
            deadzoneDeg = 1.0,
            positivePoints = listOf(
                ResponseCurvePoint(10.0, 12.0),
                ResponseCurvePoint(20.0, 40.0),
                ResponseCurvePoint(30.0, 70.0),
            ),
            outputClampDeg = 120.0,
        ),
        lateralTranslationGain = 0.7,
        verticalTranslationGain = 0.7,
        longitudinalTranslationGain = 0.6,
        rollCouplingPerYawDeg = 0.0,
        smoothing = AccelaSmoothingConfig(
            enabled = true,
            baseCutoffHz = 4.0,
            maxCutoffHz = 32.0,
            velocityGainHzPerUnit = 0.40,
        ),
        neckPivot = NeckPivotModel(eyeForwardCm = 9.5),
    ),
}

/** Observable snapshot of [OpenTrackHeadTracker]. */
data class OpenTrackState(
    val profile: SimTrackProfile = SimTrackProfile.RAW_1_TO_1,
    val targetHost: String = OpenTrackHeadTracker.DEFAULT_TARGET_HOST,
    val targetPort: Int = OpenTrackPacketCodec.DEFAULT_PORT,
    val smoothing: AccelaSmoothingConfig = AccelaSmoothingConfig(),
    val paused: Boolean = false,
    val packetsEmitted: Long = 0L,
    val packetsRejected: Long = 0L,
    val hasTare: Boolean = false,
    val lastOutputPose: OpenTrackHeadPose? = null,
    val lastTimestampNs: Long = 0L,
)

/**
 * 6DoF head-tracking emitter that converts physical Aura head poses into
 * OpenTrack / TrackIR UDP payloads for PC sim racing and flight sims.
 *
 * Responsibilities:
 * - tare/recenter calibration ([recenter]), removing the current pose offset
 * - optional neck-pivot arc compensation
 * - per-profile response curves, roll-to-apex coupling and translation gains
 * - Accela velocity-adaptive smoothing
 * - pause/freeze lock that re-emits the last cockpit view while paused
 * - zero-allocation wire encode into a caller-supplied 48-byte packet buffer
 *
 * The tracker is transport-agnostic: callers send `outPacket48` via a UDP
 * `DatagramSocket` to [targetHost] / [targetPort] (default `127.0.0.1:4242`).
 */
class OpenTrackHeadTracker(
    initialProfile: SimTrackProfile = SimTrackProfile.RAW_1_TO_1,
    targetHost: String = DEFAULT_TARGET_HOST,
    targetPort: Int = OpenTrackPacketCodec.DEFAULT_PORT,
    smoothingConfig: AccelaSmoothingConfig? = null,
) {
    private var currentProfile: SimTrackProfile = initialProfile
    private var customSmoothing: AccelaSmoothingConfig? = smoothingConfig
    private var effectiveSmoothing: AccelaSmoothingConfig = smoothingConfig ?: initialProfile.smoothing
    private var host: String = targetHost.trim()
    private var port: Int = targetPort

    private val smoother = HeadSmoother(effectiveSmoothing)
    private val tare = DoubleArray(OpenTrackPacketCodec.AXIS_COUNT)
    private val compensated = DoubleArray(OpenTrackPacketCodec.AXIS_COUNT)
    private val mapped = DoubleArray(OpenTrackPacketCodec.AXIS_COUNT)
    private val smoothed = DoubleArray(OpenTrackPacketCodec.AXIS_COUNT)
    private val lockedPose = DoubleArray(OpenTrackPacketCodec.AXIS_COUNT)

    private var tareActive = false
    private var paused = false
    private var hasLastTimestamp = false
    private var lastTimestampNs = 0L
    private var emittedPackets = 0L
    private var rejectedPackets = 0L
    private var lastOutputPose: OpenTrackHeadPose? = null

    private val _state = MutableStateFlow(
        OpenTrackState(
            profile = currentProfile,
            targetHost = host,
            targetPort = port,
            smoothing = effectiveSmoothing,
        )
    )
    val state: StateFlow<OpenTrackState> = _state.asStateFlow()

    init {
        require(targetHost.isNotBlank()) { "targetHost must not be blank" }
        require(targetPort in 1..65535) { "targetPort must be in 1..65535" }
    }

    val profile: SimTrackProfile get() = currentProfile
    val targetHost: String get() = host
    val targetPort: Int get() = port
    val isPaused: Boolean get() = paused
    val hasTare: Boolean get() = tareActive
    val packetsEmitted: Long get() = emittedPackets
    val packetsRejected: Long get() = rejectedPackets
    val smoothingConfig: AccelaSmoothingConfig get() = effectiveSmoothing

    /** Current tare offset, or `null` when the tracker has not been recentered. */
    val tarePose: OpenTrackHeadPose?
        get() = if (!tareActive) {
            null
        } else {
            OpenTrackHeadPose(tare[0], tare[1], tare[2], tare[3], tare[4], tare[5])
        }

    /** Pose currently locked by pause, or `null` when not paused. */
    val lockedOutputPose: OpenTrackHeadPose?
        get() = if (!paused) {
            null
        } else {
            OpenTrackHeadPose(
                lockedPose[0], lockedPose[1], lockedPose[2],
                lockedPose[3], lockedPose[4], lockedPose[5],
            )
        }

    /**
     * Hot path: transforms [pose] for [timestampNs] (monotonic nanoseconds) and
     * writes the 48-byte OpenTrack packet into [outPacket48].
     *
     * While paused, the last locked cockpit pose is re-emitted and tracking
     * input is ignored. Returns `true` when a packet was written; returns
     * `false` for an undersized buffer or a non-finite input pose (counted in
     * [OpenTrackState.packetsRejected]).
     */
    fun processHeadPose(
        pose: OpenTrackHeadPose,
        timestampNs: Long,
        outPacket48: ByteArray,
    ): Boolean {
        if (outPacket48.size < OpenTrackPacketCodec.PACKET_SIZE_BYTES) {
            rejectedPackets++
            publishState()
            return false
        }
        if (paused) {
            if (!OpenTrackPacketCodec.encodeAxes(lockedPose, outPacket48, 0)) {
                rejectedPackets++
                publishState()
                return false
            }
            emittedPackets++
            lastTimestampNs = timestampNs
            hasLastTimestamp = true
            lastOutputPose = OpenTrackHeadPose(
                lockedPose[0], lockedPose[1], lockedPose[2],
                lockedPose[3], lockedPose[4], lockedPose[5],
            )
            publishState()
            return true
        }
        if (!pose.isFinite()) {
            rejectedPackets++
            publishState()
            return false
        }

        val dtSeconds = if (hasLastTimestamp) {
            (timestampNs - lastTimestampNs).coerceAtLeast(0L).toDouble() / NANOS_PER_SECOND
        } else {
            0.0
        }

        val rawX = pose.xCm - tare[0]
        val rawY = pose.yCm - tare[1]
        val rawZ = pose.zCm - tare[2]
        val rawYaw = pose.yawDeg - tare[3]
        val rawPitch = pose.pitchDeg - tare[4]
        val rawRoll = pose.rollDeg - tare[5]

        currentProfile.neckPivot.compensateComponents(
            rawX, rawY, rawZ, rawYaw, rawPitch, rawRoll, compensated,
        )

        val yawOut = currentProfile.yawCurve.map(compensated[3])
        val pitchOut = currentProfile.pitchCurve.map(compensated[4])
        var rollOut = currentProfile.rollCurve.map(compensated[5]) +
            yawOut * currentProfile.rollCouplingPerYawDeg
        val rollClamp = currentProfile.rollCurve.outputClampDeg
        rollOut = rollOut.coerceIn(-rollClamp, rollClamp)

        mapped[0] = compensated[0] * currentProfile.lateralTranslationGain
        mapped[1] = compensated[1] * currentProfile.verticalTranslationGain
        mapped[2] = compensated[2] * currentProfile.longitudinalTranslationGain
        mapped[3] = yawOut
        mapped[4] = pitchOut
        mapped[5] = rollOut

        smoother.processInto(mapped, dtSeconds, smoothed)

        if (!OpenTrackPacketCodec.encodeAxes(smoothed, outPacket48, 0)) {
            smoother.reset()
            rejectedPackets++
            publishState()
            return false
        }

        emittedPackets++
        lastTimestampNs = timestampNs
        hasLastTimestamp = true
        val output = OpenTrackHeadPose(
            smoothed[0], smoothed[1], smoothed[2],
            smoothed[3], smoothed[4], smoothed[5],
        )
        lastOutputPose = output
        publishState()
        return true
    }

    /**
     * Tare calibration: treats [currentHeadPose] as the neutral forward pose for
     * all subsequent frames and clears smoothing history.
     */
    fun recenter(currentHeadPose: OpenTrackHeadPose) {
        if (!currentHeadPose.isFinite()) return
        tare[0] = currentHeadPose.xCm
        tare[1] = currentHeadPose.yCm
        tare[2] = currentHeadPose.zCm
        tare[3] = currentHeadPose.yawDeg
        tare[4] = currentHeadPose.pitchDeg
        tare[5] = currentHeadPose.rollDeg
        tareActive = true
        smoother.reset()
        publishState()
    }

    /** Removes the tare offset and returns to absolute tracking coordinates. */
    fun clearTare() {
        for (i in 0 until OpenTrackPacketCodec.AXIS_COUNT) tare[i] = 0.0
        tareActive = false
        smoother.reset()
        publishState()
    }

    /**
     * Pause/freeze toggle. Pausing snapshots the current cockpit output into a
     * lock that is re-emitted until resumed, so the player can look at chat or
     * notes without moving the sim camera.
     */
    fun setPaused(pausedValue: Boolean) {
        if (paused == pausedValue) return
        if (pausedValue) {
            if (smoother.isInitialized) {
                smoother.currentInto(lockedPose)
            } else {
                for (i in 0 until OpenTrackPacketCodec.AXIS_COUNT) lockedPose[i] = 0.0
            }
            paused = true
            smoother.reset()
        } else {
            paused = false
            smoother.reset()
        }
        publishState()
    }

    /** Toggles pause/freeze and returns the new paused state. */
    fun togglePause(): Boolean {
        setPaused(!paused)
        return paused
    }

    /** Switches the sim profile and clears smoothing history. */
    fun setProfile(newProfile: SimTrackProfile) {
        if (newProfile == currentProfile) return
        currentProfile = newProfile
        effectiveSmoothing = customSmoothing ?: newProfile.smoothing
        smoother.updateConfig(effectiveSmoothing)
        smoother.reset()
        publishState()
    }

    /**
     * Overrides the smoothing config for all profiles, or pass `null` to return
     * to the active profile's built-in smoothing config.
     */
    fun setSmoothingConfig(config: AccelaSmoothingConfig?) {
        customSmoothing = config
        effectiveSmoothing = config ?: currentProfile.smoothing
        smoother.updateConfig(effectiveSmoothing)
        smoother.reset()
        publishState()
    }

    /** Updates the UDP destination host/port carried in [OpenTrackState]. */
    fun updateTarget(newHost: String, newPort: Int) {
        val trimmed = newHost.trim()
        require(trimmed.isNotEmpty()) { "targetHost must not be blank" }
        require(newPort in 1..65535) { "targetPort must be in 1..65535" }
        host = trimmed
        port = newPort
        publishState()
    }

    private fun publishState() {
        _state.value = OpenTrackState(
            profile = currentProfile,
            targetHost = host,
            targetPort = port,
            smoothing = effectiveSmoothing,
            paused = paused,
            packetsEmitted = emittedPackets,
            packetsRejected = rejectedPackets,
            hasTare = tareActive,
            lastOutputPose = lastOutputPose,
            lastTimestampNs = lastTimestampNs,
        )
    }

    companion object {
        const val DEFAULT_TARGET_HOST: String = "127.0.0.1"
        const val DEFAULT_TARGET_PORT: Int = OpenTrackPacketCodec.DEFAULT_PORT
        const val PACKET_SIZE_BYTES: Int = OpenTrackPacketCodec.PACKET_SIZE_BYTES
        private const val NANOS_PER_SECOND: Double = 1_000_000_000.0
    }
}
