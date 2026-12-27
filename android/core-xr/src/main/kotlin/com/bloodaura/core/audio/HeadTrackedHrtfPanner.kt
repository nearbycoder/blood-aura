package com.bloodaura.core.audio

import com.bloodaura.core.hardware.Vec3
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Unit quaternion describing a head rotation in the Aura tracking frame.
 *
 * The frame is right-handed for vector algebra with:
 *  - `+X` pointing to the listener's right ear,
 *  - `+Y` pointing up,
 *  - `+Z` pointing forward out of the listener's face.
 *
 * A quaternion maps head-local vectors into world space through [rotate], and
 * world vectors into ear-local (head) space through [inverseRotate]. That
 * inverse transform is the core of head-tracked spatial audio: a sound source
 * anchored in the room is rotated by the inverse of the current head pose so
 * the HRTF cues follow the user's head instead of the room.
 */
data class HeadQuaternion(
    val x: Float = 0f,
    val y: Float = 0f,
    val z: Float = 0f,
    val w: Float = 1f,
) {
    val isFinite: Boolean
        get() = x.isFinite() && y.isFinite() && z.isFinite() && w.isFinite()

    fun length(): Float = sqrt(x * x + y * y + z * z + w * w)

    /** Returns a unit quaternion, falling back to [IDENTITY] when degenerate. */
    fun normalized(): HeadQuaternion {
        if (!isFinite) return IDENTITY
        val len = length()
        if (!len.isFinite() || len < 1e-8f) return IDENTITY
        val inv = 1f / len
        return HeadQuaternion(x * inv, y * inv, z * inv, w * inv)
    }

    fun conjugate(): HeadQuaternion = HeadQuaternion(-x, -y, -z, w)

    /** Inverse rotation. For a unit quaternion this equals the conjugate. */
    fun inverse(): HeadQuaternion = normalized().conjugate()

    /** Hamilton product: `(this * other).rotate(v) == this.rotate(other.rotate(v))`. */
    operator fun times(other: HeadQuaternion): HeadQuaternion = HeadQuaternion(
        x = w * other.x + x * other.w + y * other.z - z * other.y,
        y = w * other.y - x * other.z + y * other.w + z * other.x,
        z = w * other.z + x * other.y - y * other.x + z * other.w,
        w = w * other.w - x * other.x - y * other.y - z * other.z,
    )

    /** Rotates a head-local vector into world space. */
    fun rotate(vector: Vec3): Vec3 {
        val q = normalized()
        val u = Vec3(q.x, q.y, q.z)
        val t = u.cross(vector) * 2f
        return vector + t * q.w + u.cross(t)
    }

    /** Rotates a world-space vector into head-local (ear-local) space. */
    fun inverseRotate(vector: Vec3): Vec3 = conjugate().rotate(vector)

    companion object {
        val IDENTITY = HeadQuaternion(0f, 0f, 0f, 1f)

        /** Builds a rotation of [angleRadians] around [axis]; degenerate axes give identity. */
        fun fromAxisAngle(axis: Vec3, angleRadians: Float): HeadQuaternion {
            if (!axis.isFinite || !angleRadians.isFinite()) return IDENTITY
            val len = axis.length()
            if (!len.isFinite() || len < 1e-8f) return IDENTITY
            val half = angleRadians.toDouble() * 0.5
            val s = sin(half).toFloat() / len
            return HeadQuaternion(
                x = axis.x * s,
                y = axis.y * s,
                z = axis.z * s,
                w = cos(half).toFloat(),
            ).normalized()
        }

        /**
         * Builds a head orientation from yaw / pitch / roll in degrees:
         *  - yaw > 0 turns the head to the right (toward `+X`),
         *  - pitch > 0 looks up (toward `+Y`),
         *  - roll > 0 tilts the top of the head to the right (right ear down).
         */
        fun fromYawPitchRoll(
            yawDegrees: Float = 0f,
            pitchDegrees: Float = 0f,
            rollDegrees: Float = 0f,
        ): HeadQuaternion {
            if (!yawDegrees.isFinite() || !pitchDegrees.isFinite() || !rollDegrees.isFinite()) {
                return IDENTITY
            }
            val yaw = fromAxisAngle(Vec3.UP, Math.toRadians(yawDegrees.toDouble()).toFloat())
            val pitch = fromAxisAngle(
                Vec3(1f, 0f, 0f),
                -Math.toRadians(pitchDegrees.toDouble()).toFloat(),
            )
            val roll = fromAxisAngle(
                Vec3.FORWARD,
                -Math.toRadians(rollDegrees.toDouble()).toFloat(),
            )
            return (yaw * pitch * roll).normalized()
        }
    }
}

/**
 * 6DoF pose of the listener's head in world space.
 *
 * @param positionMeters head position in the world, used for distance/air absorption.
 * @param orientation head rotation mapping head-local vectors to world space.
 */
data class HrtfListener(
    val positionMeters: Vec3 = Vec3.ZERO,
    val orientation: HeadQuaternion = HeadQuaternion.IDENTITY,
)

/**
 * A world-anchored mono sound source.
 *
 * @param id stable source identifier echoed in the spatial frame.
 * @param positionMeters world-space source position in meters.
 * @param gain linear source gain applied after spatialisation, clamped to `[0, 4]`.
 * @param muted hard mute; spatial cues are still computed but every output gain is zero.
 */
data class HrtfSoundSource(
    val id: String,
    val positionMeters: Vec3,
    val gain: Float = 1f,
    val muted: Boolean = false,
)

/** Coarse bands used to express the frequency-dependent HRTF cues. */
enum class HrtfFrequencyBand(val centerFrequencyHz: Float) {
    LOW(500f),
    MID(2_000f),
    HIGH(8_000f),
}

/**
 * Pinna spectral cues for elevation and front/back disambiguation.
 *
 * @param lowShelfGainDb low-shelf (warmth) gain in dB, positive for rear sources.
 * @param elevationHighShelfDb high-shelf gain in dB driven by source elevation (`+` above, `-` below).
 * @param frontBackHighShelfDb high-shelf gain in dB driven by front/back position.
 * @param notchFrequencyHz elevation-dependent pinna notch centre frequency.
 * @param notchDepthDb attenuation of the pinna notch (always `<= 0`).
 */
data class PinnaCue(
    val lowShelfGainDb: Float = 0f,
    val elevationHighShelfDb: Float = 0f,
    val frontBackHighShelfDb: Float = 0f,
    val notchFrequencyHz: Float = 0f,
    val notchDepthDb: Float = 0f,
) {
    val highShelfGainDb: Float get() = elevationHighShelfDb + frontBackHighShelfDb

    companion object {
        val SILENT = PinnaCue()
    }
}

/**
 * Complete HRTF solution for one source at one instant, expressed in ear-local bands.
 *
 * Conventions:
 *  - `azimuthDeg`: `0` ahead, `+90` right, `-90` left, `180` behind.
 *  - `elevationDeg`: `+90` directly above, `-90` directly below.
 *  - `lateralAngleDeg`: angle from the median plane, in `[-90, +90]`.
 *  - `itdMicroseconds` / `itdSamples`: positive when the source is in the
 *    right hemisphere (right ear receives sound first, left ear is delayed).
 *  - `ild*Db`: right-ear level minus left-ear level, positive when the source is right.
 *  - band gains are linear, include distance + air absorption + ILD + pinna cues + source gain.
 */
data class HrtfSpatialFrame(
    val sourceId: String,
    val isValid: Boolean,
    val localDirection: Vec3,
    val azimuthDeg: Float,
    val elevationDeg: Float,
    val lateralAngleDeg: Float,
    val distanceMeters: Float,
    val effectiveDistanceMeters: Float,
    val itdMicroseconds: Float,
    val itdSamples: Float,
    val leftDelaySamples: Float,
    val rightDelaySamples: Float,
    val ildLowDb: Float,
    val ildMidDb: Float,
    val ildHighDb: Float,
    val pinna: PinnaCue,
    val inverseDistanceGainDb: Float,
    val airAbsorptionLowDb: Float,
    val airAbsorptionMidDb: Float,
    val airAbsorptionHighDb: Float,
    val lowLeftGain: Float,
    val lowRightGain: Float,
    val midLeftGain: Float,
    val midRightGain: Float,
    val highLeftGain: Float,
    val highRightGain: Float,
) {
    val isSilent: Boolean
        get() = lowLeftGain <= 0f && lowRightGain <= 0f &&
            midLeftGain <= 0f && midRightGain <= 0f &&
            highLeftGain <= 0f && highRightGain <= 0f

    fun leftGain(band: HrtfFrequencyBand): Float = when (band) {
        HrtfFrequencyBand.LOW -> lowLeftGain
        HrtfFrequencyBand.MID -> midLeftGain
        HrtfFrequencyBand.HIGH -> highLeftGain
    }

    fun rightGain(band: HrtfFrequencyBand): Float = when (band) {
        HrtfFrequencyBand.LOW -> lowRightGain
        HrtfFrequencyBand.MID -> midRightGain
        HrtfFrequencyBand.HIGH -> highRightGain
    }

    fun ildDb(band: HrtfFrequencyBand): Float = when (band) {
        HrtfFrequencyBand.LOW -> ildLowDb
        HrtfFrequencyBand.MID -> ildMidDb
        HrtfFrequencyBand.HIGH -> ildHighDb
    }

    fun airAbsorptionDb(band: HrtfFrequencyBand): Float = when (band) {
        HrtfFrequencyBand.LOW -> airAbsorptionLowDb
        HrtfFrequencyBand.MID -> airAbsorptionMidDb
        HrtfFrequencyBand.HIGH -> airAbsorptionHighDb
    }
}

/**
 * Tunable parameters for the spherical-head HRTF model.
 *
 * All values have sane defaults for the XREAL Aura's Bose open-ear speakers at 48 kHz.
 */
data class HrtfPannerConfig(
    val sampleRateHz: Int = 48_000,
    val headRadiusMeters: Float = 0.0875f,
    val speedOfSoundMetersPerSecond: Float = 343f,
    val referenceDistanceMeters: Float = 1f,
    val minDistanceMeters: Float = 0.25f,
    val maxDistanceMeters: Float = 100f,
    val maxIldDb: Float = 14f,
    val ildCornerHz: Float = 2_400f,
    val frontHighShelfDb: Float = 1f,
    val rearHighShelfDb: Float = -4.5f,
    val elevationHighShelfDb: Float = 4f,
    val rearLowShelfDb: Float = 1.8f,
    val pinnaNotchMinHz: Float = 4_500f,
    val pinnaNotchMaxHz: Float = 10_500f,
    val pinnaNotchDepthDb: Float = 6f,
    val airAbsorptionLowDbPerMeter: Float = 0.01f,
    val airAbsorptionMidDbPerMeter: Float = 0.06f,
    val airAbsorptionHighDbPerMeter: Float = 0.30f,
) {
    init {
        require(sampleRateHz > 0) { "sampleRateHz must be positive" }
        require(headRadiusMeters.isFinite() && headRadiusMeters > 0f) { "headRadiusMeters must be positive" }
        require(
            speedOfSoundMetersPerSecond.isFinite() && speedOfSoundMetersPerSecond > 0f,
        ) { "speedOfSoundMetersPerSecond must be positive" }
        require(referenceDistanceMeters.isFinite() && referenceDistanceMeters > 0f) {
            "referenceDistanceMeters must be positive"
        }
        require(minDistanceMeters.isFinite() && minDistanceMeters > 0f) {
            "minDistanceMeters must be positive"
        }
        require(maxDistanceMeters.isFinite() && maxDistanceMeters >= minDistanceMeters) {
            "maxDistanceMeters must be finite and >= minDistanceMeters"
        }
        require(maxIldDb.isFinite() && maxIldDb >= 0f) { "maxIldDb must be non-negative" }
        require(ildCornerHz.isFinite() && ildCornerHz > 0f) { "ildCornerHz must be positive" }
        require(frontHighShelfDb.isFinite()) { "frontHighShelfDb must be finite" }
        require(rearHighShelfDb.isFinite()) { "rearHighShelfDb must be finite" }
        require(elevationHighShelfDb.isFinite() && elevationHighShelfDb >= 0f) {
            "elevationHighShelfDb must be non-negative"
        }
        require(rearLowShelfDb.isFinite() && rearLowShelfDb >= 0f) { "rearLowShelfDb must be non-negative" }
        require(pinnaNotchMinHz.isFinite() && pinnaNotchMinHz > 0f) { "pinnaNotchMinHz must be positive" }
        require(pinnaNotchMaxHz.isFinite() && pinnaNotchMaxHz >= pinnaNotchMinHz) {
            "pinnaNotchMaxHz must be >= pinnaNotchMinHz"
        }
        require(pinnaNotchDepthDb.isFinite() && pinnaNotchDepthDb >= 0f) {
            "pinnaNotchDepthDb must be non-negative"
        }
        require(airAbsorptionLowDbPerMeter.isFinite() && airAbsorptionLowDbPerMeter >= 0f) {
            "airAbsorptionLowDbPerMeter must be non-negative"
        }
        require(airAbsorptionMidDbPerMeter.isFinite() && airAbsorptionMidDbPerMeter >= 0f) {
            "airAbsorptionMidDbPerMeter must be non-negative"
        }
        require(airAbsorptionHighDbPerMeter.isFinite() && airAbsorptionHighDbPerMeter >= 0f) {
            "airAbsorptionHighDbPerMeter must be non-negative"
        }
    }
}

/**
 * 6DoF head-tracked HRTF spatial audio panner for the XREAL Aura's Bose open-ear speakers.
 *
 * Each source goes through this chain:
 *  1. World-anchored position minus listener position, rotated by the inverse
 *     head quaternion into ear-local coordinates (`x` right, `y` up, `z` forward).
 *  2. Woodworth-Schlosberg spherical-head ITD:
 *     `ITD = (a / c) * (|theta| + sin |theta|)` with lateral angle `theta = asin(x)`.
 *     Positive ITD means the source is to the right and the left ear is delayed.
 *  3. Frequency-dependent ILD: `maxIldDb * shadow(f) * x`, where
 *     `shadow(f) = (f / f_c)^2 / (1 + (f / f_c)^2)` rises with frequency, giving
 *     near-zero bass ILD and strong high-frequency head shadowing. Evaluated per
 *     band (500 Hz / 2 kHz / 8 kHz).
 *  4. Pinna cues: elevation high shelf, front/back high shelf, rear low shelf, and
 *     an elevation-driven pinna notch (4.5 kHz below -> 10.5 kHz above).
 *  5. Distance rolloff: inverse-distance `20 log10(ref / d)` plus frequency-dependent
 *     excess air absorption (increasing dB/m from low to high band).
 */
class HeadTrackedHrtfPanner(
    val config: HrtfPannerConfig = HrtfPannerConfig(),
) {
    /**
     * Returns the signed Woodworth-Schlosberg ITD for a head-local direction.
     * Positive values indicate a right-hemisphere source; the sign follows `direction.x`.
     */
    fun computeItdMicroseconds(localDirection: Vec3): Float {
        val unit = localDirection.normalized()
        if (unit == Vec3.ZERO) return 0f
        val lateral = asin(unit.x.coerceIn(-1f, 1f).toDouble())
        val absLateral = abs(lateral)
        val maxItdSeconds =
            config.headRadiusMeters.toDouble() / config.speedOfSoundMetersPerSecond.toDouble() *
                (absLateral + sin(absLateral))
        val signed = when {
            unit.x > 0f -> maxItdSeconds
            unit.x < 0f -> -maxItdSeconds
            else -> 0.0
        }
        return (signed * 1_000_000.0).toFloat()
    }

    /**
     * Frequency-dependent ILD at an arbitrary frequency, in dB, defined as
     * right-ear level minus left-ear level. Positive when the source is to the right.
     */
    fun computeIldDb(frequencyHz: Float, localDirection: Vec3): Float {
        if (!frequencyHz.isFinite() || frequencyHz <= 0f) return 0f
        val unit = localDirection.normalized()
        if (unit == Vec3.ZERO) return 0f
        return ildDbForUnitDirection(frequencyHz, unit.x)
    }

    /** World position -> ear-local offset vector using the listener's 6DoF pose. */
    fun toHeadLocal(listener: HrtfListener, worldPositionMeters: Vec3): Vec3 =
        listener.orientation.inverseRotate(worldPositionMeters - listener.positionMeters)

    /** Spatialises one source against the listener's current head pose. */
    fun pan(listener: HrtfListener, source: HrtfSoundSource): HrtfSpatialFrame {
        if (!isValidListener(listener) || !source.positionMeters.isFinite) {
            return silentFrame(source.id, isValid = false)
        }

        val localOffset = toHeadLocal(listener, source.positionMeters)
        if (!localOffset.isFinite) return silentFrame(source.id, isValid = false)
        val rawDistance = localOffset.length()
        if (!rawDistance.isFinite()) return silentFrame(source.id, isValid = false)

        val direction = if (rawDistance > DIRECTION_EPSILON) {
            localOffset * (1f / rawDistance)
        } else {
            Vec3.FORWARD
        }
        val dx = direction.x.coerceIn(-1f, 1f)
        val dy = direction.y.coerceIn(-1f, 1f)
        val dz = direction.z.coerceIn(-1f, 1f)

        var azimuthDeg = Math.toDegrees(atan2(dx.toDouble(), dz.toDouble())).toFloat()
        if (abs(azimuthDeg) < 1e-6f) azimuthDeg = 0f
        if (azimuthDeg <= -180f) azimuthDeg = 180f

        val horizontal = sqrt((dx * dx + dz * dz).toDouble())
        val elevationDeg = Math.toDegrees(atan2(dy.toDouble(), horizontal)).toFloat()
        val lateralRad = asin(dx.toDouble())
        val lateralDeg = Math.toDegrees(lateralRad).toFloat()

        // 1. Woodworth-Schlosberg ITD.
        val itdMicroseconds = computeItdMicroseconds(direction)
        val itdSamples = (itdMicroseconds.toDouble() * 1e-6 * config.sampleRateHz.toDouble()).toFloat()
        val leftDelaySamples = if (itdSamples > 0f) itdSamples else 0f
        val rightDelaySamples = if (itdSamples < 0f) -itdSamples else 0f

        // 2. Frequency-dependent ILD in three representative bands.
        val ildLowDb = ildDbForUnitDirection(HrtfFrequencyBand.LOW.centerFrequencyHz, dx)
        val ildMidDb = ildDbForUnitDirection(HrtfFrequencyBand.MID.centerFrequencyHz, dx)
        val ildHighDb = ildDbForUnitDirection(HrtfFrequencyBand.HIGH.centerFrequencyHz, dx)

        // 3. Pinna elevation and front/back spectral shelf cues.
        val elevationShelfDb = config.elevationHighShelfDb * dy
        val frontBackShelfDb = if (dz >= 0f) {
            config.frontHighShelfDb * dz
        } else {
            config.rearHighShelfDb * (-dz)
        }
        val lowShelfDb = config.rearLowShelfDb * max(0f, -dz)
        val elevationNorm = ((dy + 1f) * 0.5f).coerceIn(0f, 1f)
        val notchHz = config.pinnaNotchMinHz +
            (config.pinnaNotchMaxHz - config.pinnaNotchMinHz) * elevationNorm
        val pinna = PinnaCue(
            lowShelfGainDb = lowShelfDb,
            elevationHighShelfDb = elevationShelfDb,
            frontBackHighShelfDb = frontBackShelfDb,
            notchFrequencyHz = notchHz,
            notchDepthDb = -config.pinnaNotchDepthDb,
        )

        // 4. Distance rolloff and excess air absorption beyond the reference distance.
        val effectiveDistance = rawDistance.coerceIn(
            config.minDistanceMeters,
            config.maxDistanceMeters,
        )
        val inverseDistanceGainDb = (
            20.0 * log10(config.referenceDistanceMeters.toDouble() / effectiveDistance.toDouble())
            ).toFloat()
        val excessDistance = max(0f, effectiveDistance - config.referenceDistanceMeters)
        val airLowDb = -config.airAbsorptionLowDbPerMeter * excessDistance
        val airMidDb = -config.airAbsorptionMidDbPerMeter * excessDistance
        val airHighDb = -config.airAbsorptionHighDbPerMeter * excessDistance

        // 5. Combine everything into per-ear band gains.
        val commonLowDb = inverseDistanceGainDb + airLowDb + pinna.lowShelfGainDb
        val commonMidDb = inverseDistanceGainDb + airMidDb
        val commonHighDb = inverseDistanceGainDb + airHighDb + pinna.highShelfGainDb

        val lowLeftDb = commonLowDb - ildLowDb * 0.5f
        val lowRightDb = commonLowDb + ildLowDb * 0.5f
        val midLeftDb = commonMidDb - ildMidDb * 0.5f
        val midRightDb = commonMidDb + ildMidDb * 0.5f
        val highLeftDb = commonHighDb - ildHighDb * 0.5f
        val highRightDb = commonHighDb + ildHighDb * 0.5f

        val sourceGain = when {
            source.muted -> 0f
            !source.gain.isFinite() -> 0f
            else -> source.gain.coerceIn(0f, MAX_SOURCE_GAIN)
        }

        return HrtfSpatialFrame(
            sourceId = source.id,
            isValid = true,
            localDirection = direction,
            azimuthDeg = azimuthDeg,
            elevationDeg = elevationDeg,
            lateralAngleDeg = lateralDeg,
            distanceMeters = rawDistance,
            effectiveDistanceMeters = effectiveDistance,
            itdMicroseconds = itdMicroseconds,
            itdSamples = itdSamples,
            leftDelaySamples = leftDelaySamples,
            rightDelaySamples = rightDelaySamples,
            ildLowDb = ildLowDb,
            ildMidDb = ildMidDb,
            ildHighDb = ildHighDb,
            pinna = pinna,
            inverseDistanceGainDb = inverseDistanceGainDb,
            airAbsorptionLowDb = airLowDb,
            airAbsorptionMidDb = airMidDb,
            airAbsorptionHighDb = airHighDb,
            lowLeftGain = bandGain(lowLeftDb, sourceGain),
            lowRightGain = bandGain(lowRightDb, sourceGain),
            midLeftGain = bandGain(midLeftDb, sourceGain),
            midRightGain = bandGain(midRightDb, sourceGain),
            highLeftGain = bandGain(highLeftDb, sourceGain),
            highRightGain = bandGain(highRightDb, sourceGain),
        )
    }

    /** Spatialises every source in order, preserving ids and input ordering. */
    fun panAll(listener: HrtfListener, sources: List<HrtfSoundSource>): List<HrtfSpatialFrame> =
        sources.map { pan(listener, it) }

    private fun ildDbForUnitDirection(frequencyHz: Float, unitX: Float): Float {
        val ratio = frequencyHz.toDouble() / config.ildCornerHz.toDouble()
        val ratio2 = ratio * ratio
        val shadow = ratio2 / (1.0 + ratio2)
        return (config.maxIldDb.toDouble() * shadow * unitX.toDouble()).toFloat()
    }

    private fun isValidListener(listener: HrtfListener): Boolean {
        if (!listener.positionMeters.isFinite) return false
        val q = listener.orientation
        if (!q.isFinite) return false
        val len = q.length()
        return len.isFinite() && len > 1e-6f
    }

    private fun bandGain(db: Float, sourceGain: Float): Float {
        if (sourceGain <= 0f || !db.isFinite()) return 0f
        val clampedDb = db.coerceIn(MIN_GAIN_DB, MAX_GAIN_DB)
        return 10.0.pow(clampedDb / 20.0).toFloat() * sourceGain
    }

    private fun silentFrame(sourceId: String, isValid: Boolean): HrtfSpatialFrame = HrtfSpatialFrame(
        sourceId = sourceId,
        isValid = isValid,
        localDirection = Vec3.ZERO,
        azimuthDeg = 0f,
        elevationDeg = 0f,
        lateralAngleDeg = 0f,
        distanceMeters = 0f,
        effectiveDistanceMeters = 0f,
        itdMicroseconds = 0f,
        itdSamples = 0f,
        leftDelaySamples = 0f,
        rightDelaySamples = 0f,
        ildLowDb = 0f,
        ildMidDb = 0f,
        ildHighDb = 0f,
        pinna = PinnaCue.SILENT,
        inverseDistanceGainDb = 0f,
        airAbsorptionLowDb = 0f,
        airAbsorptionMidDb = 0f,
        airAbsorptionHighDb = 0f,
        lowLeftGain = 0f,
        lowRightGain = 0f,
        midLeftGain = 0f,
        midRightGain = 0f,
        highLeftGain = 0f,
        highRightGain = 0f,
    )

    companion object {
        const val DEFAULT_SAMPLE_RATE_HZ = 48_000
        const val DEFAULT_HEAD_RADIUS_METERS = 0.0875f
        const val DEFAULT_SPEED_OF_SOUND_MPS = 343f
        const val MAX_SOURCE_GAIN = 4f

        private const val DIRECTION_EPSILON = 1e-5f
        private const val MIN_GAIN_DB = -120f
        private const val MAX_GAIN_DB = 48f
    }
}
