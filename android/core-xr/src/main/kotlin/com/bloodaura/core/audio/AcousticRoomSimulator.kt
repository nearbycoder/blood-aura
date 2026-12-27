package com.bloodaura.core.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Axis-aligned 3D position in a room, in meters.
 *
 * The room occupies `x in [0, width]`, `y in [0, height]`, `z in [0, depth]`.
 * `y = 0` is the floor, `x = 0` the left wall and `z = 0` the front wall.
 */
data class RoomVector3(
    val x: Float,
    val y: Float,
    val z: Float,
) {
    fun isFinite(): Boolean = x.isFinite() && y.isFinite() && z.isFinite()
}

/** The six first-order reflective surfaces of a rectangular room. */
enum class RoomWall(val label: String) {
    FLOOR("floor"),
    CEILING("ceiling"),
    LEFT("left"),
    RIGHT("right"),
    FRONT("front"),
    BACK("back"),
}

/**
 * Acoustic room presets tuned for Bose open-ear theater immersion.
 *
 * Dimensions are interior meters (`width` = X, `height` = Y, `depth` = Z).
 * [absorption] is the Sabine average absorption coefficient (0..1) used both
 * for the pressure reflection coefficient `sqrt(1 - absorption)` and for the
 * Sabine RT60 estimate. [airAbsorptionDbPerMeter] is the one-way atmospheric
 * attenuation in dB per meter of propagation path.
 */
enum class RoomPreset(
    val displayName: String,
    val widthMeters: Float,
    val heightMeters: Float,
    val depthMeters: Float,
    val absorption: Float,
    val airAbsorptionDbPerMeter: Float,
) {
    IMAX_HALL(
        displayName = "IMAX Hall",
        widthMeters = 25f,
        heightMeters = 12f,
        depthMeters = 18f,
        absorption = 0.25f,
        airAbsorptionDbPerMeter = 0.006f,
    ),
    INTIMATE_LOUNGE(
        displayName = "Intimate Lounge",
        widthMeters = 6f,
        heightMeters = 3f,
        depthMeters = 5f,
        absorption = 0.30f,
        airAbsorptionDbPerMeter = 0.012f,
    ),
    CONCERT_DOME(
        displayName = "Concert Dome",
        widthMeters = 45f,
        heightMeters = 22f,
        depthMeters = 40f,
        absorption = 0.22f,
        airAbsorptionDbPerMeter = 0.004f,
    ),
    DRY_STUDIO(
        displayName = "Dry Studio",
        widthMeters = 4f,
        heightMeters = 2.7f,
        depthMeters = 3.5f,
        absorption = 0.55f,
        airAbsorptionDbPerMeter = 0.020f,
    );

    /** Interior volume in cubic meters. */
    val volumeCubicMeters: Float
        get() = widthMeters * heightMeters * depthMeters

    /** Total interior surface area of the six walls in square meters. */
    val surfaceAreaSquareMeters: Float
        get() = 2f * (
            widthMeters * heightMeters +
                widthMeters * depthMeters +
                heightMeters * depthMeters
            )

    /** Pressure amplitude reflection coefficient of the walls. */
    val reflectionCoefficient: Float
        get() = sqrt(1f - absorption)

    /** Default listener position: centered, at seated ear height. */
    fun defaultListenerPosition(): RoomVector3 = RoomVector3(
        x = widthMeters * 0.5f,
        y = min(DEFAULT_EAR_HEIGHT_METERS, heightMeters * 0.45f),
        z = depthMeters * 0.5f,
    )

    /** Default source position: centered in X, between listener and front wall. */
    fun defaultSourcePosition(): RoomVector3 {
        val listener = defaultListenerPosition()
        return RoomVector3(
            x = widthMeters * 0.5f,
            y = listener.y,
            z = depthMeters * 0.3f,
        )
    }

    /** Sabine RT60 reverberation time for this preset in seconds. */
    val rt60Seconds: Float
        get() = AcousticRoomSimulator.sabineRt60Seconds(
            volumeCubicMeters = volumeCubicMeters,
            surfaceAreaSquareMeters = surfaceAreaSquareMeters,
            averageAbsorption = absorption,
        )

    companion object {
        /** Seated ear height used by [defaultListenerPosition]. */
        const val DEFAULT_EAR_HEIGHT_METERS = 1.5f
    }
}

/**
 * One first-order image-source reflection from a single wall.
 *
 * @param wall the surface that produced the reflection.
 * @param delayMs propagation delay of the reflected path in milliseconds,
 *   measured from source emission to listener arrival (not relative to the direct sound).
 * @param pathLengthMeters exact image-source path length in meters.
 * @param attenuationGain linear pressure gain from wall reflectivity and
 *   `1 / pathLengthMeters` geometric spreading: `sqrt(1 - absorption) / path`.
 * @param airAbsorptionGain linear pressure gain from atmospheric absorption:
 *   `10^(-airAbsorptionDbPerMeter * path / 20)`.
 * @param totalGain product `attenuationGain * airAbsorptionGain`.
 * @param reflectionPoint point where the ray hits the wall.
 * @param imageSource mirrored source position behind [wall].
 * @param azimuthDeg horizontal arrival azimuth in degrees relative to the
 *   listener: 0 ahead, +90 right, -90 left, +/-180 behind.
 * @param pan equal-power pan position in `[-1, +1]`, derived from [azimuthDeg].
 */
data class EarlyReflection(
    val wall: RoomWall,
    val delayMs: Float,
    val pathLengthMeters: Float,
    val attenuationGain: Float,
    val airAbsorptionGain: Float,
    val totalGain: Float,
    val reflectionPoint: RoomVector3,
    val imageSource: RoomVector3,
    val azimuthDeg: Float,
    val pan: Float,
)

/**
 * Image-source solver for first-order early reflections in a rectangular room.
 *
 * For each of the six walls the source is mirrored across the wall plane; the
 * straight line from that image source to the listener gives the exact path
 * length (`|image - listener|`), delay (`path / speedOfSound`), reflection
 * point (plane intersection), geometric spreading gain, wall reflectivity and
 * atmospheric air absorption. No allocations occur inside the math helpers
 * beyond the returned list of six immutable [EarlyReflection] records.
 */
class AcousticRoomSimulator(
    val preset: RoomPreset = RoomPreset.INTIMATE_LOUNGE,
    val speedOfSoundMps: Float = SPEED_OF_SOUND_MPS,
    val listenerPosition: RoomVector3 = preset.defaultListenerPosition(),
) {
    init {
        require(speedOfSoundMps.isFinite() && speedOfSoundMps > 0f) {
            "speedOfSoundMps must be finite and positive"
        }
        validateInsideRoom(listenerPosition, "listenerPosition")
    }

    /** Room width (X) in meters. */
    val widthMeters: Float get() = preset.widthMeters

    /** Room height (Y) in meters. */
    val heightMeters: Float get() = preset.heightMeters

    /** Room depth (Z) in meters. */
    val depthMeters: Float get() = preset.depthMeters

    /** Volume of the room in cubic meters. */
    val volumeCubicMeters: Float get() = preset.volumeCubicMeters

    /** Sabine RT60 reverberation time of this room in seconds. */
    val rt60Seconds: Float
        get() = sabineRt60Seconds(
            volumeCubicMeters = volumeCubicMeters,
            surfaceAreaSquareMeters = preset.surfaceAreaSquareMeters,
            averageAbsorption = preset.absorption,
            speedOfSoundMps = speedOfSoundMps,
        )

    /**
     * Solves the six first-order image-source reflections for [sourcePosition]
     * arriving at [listenerPosition], in [RoomWall] declaration order:
     * floor, ceiling, left, right, front, back.
     */
    fun solveFirstOrderReflections(
        sourcePosition: RoomVector3,
        listenerPosition: RoomVector3 = this.listenerPosition,
    ): List<EarlyReflection> {
        validateInsideRoom(sourcePosition, "sourcePosition")
        validateInsideRoom(listenerPosition, "listenerPosition")
        val reflections = ArrayList<EarlyReflection>(WALL_COUNT)
        for (wall in RoomWall.entries) {
            reflections.add(solveWall(wall, sourcePosition, listenerPosition))
        }
        return reflections
    }

    /**
     * Solves the reflections using the simulator's configured listener and the
     * preset's default source position.
     */
    fun solveDefault(): List<EarlyReflection> =
        solveFirstOrderReflections(preset.defaultSourcePosition(), listenerPosition)

    /** Alias for [solveFirstOrderReflections]. */
    fun solve(
        sourcePosition: RoomVector3,
        listenerPosition: RoomVector3 = this.listenerPosition,
    ): List<EarlyReflection> = solveFirstOrderReflections(sourcePosition, listenerPosition)

    /** Sabine reverberation time for this simulator's preset. */
    fun estimateRt60Seconds(): Float = rt60Seconds

    /** Builds a zero-allocation tap-delay processor for the given reflections. */
    fun createTapDelayProcessor(
        reflections: List<EarlyReflection>,
        sampleRateHz: Int = DEFAULT_SAMPLE_RATE_HZ,
        channels: Int = 1,
        dryGain: Float = 1f,
        wetGain: Float = 1f,
    ): EarlyReflectionTapDelayProcessor = EarlyReflectionTapDelayProcessor(
        reflections = reflections,
        sampleRateHz = sampleRateHz,
        channels = channels,
        dryGain = dryGain,
        wetGain = wetGain,
    )

    private fun solveWall(
        wall: RoomWall,
        source: RoomVector3,
        listener: RoomVector3,
    ): EarlyReflection {
        val w = preset.widthMeters
        val h = preset.heightMeters
        val d = preset.depthMeters
        val sx = source.x
        val sy = source.y
        val sz = source.z

        val image: RoomVector3
        val planeAxis: Int
        val planeCoordinate: Float
        when (wall) {
            RoomWall.FLOOR -> {
                image = RoomVector3(sx, -sy, sz)
                planeAxis = AXIS_Y
                planeCoordinate = 0f
            }
            RoomWall.CEILING -> {
                image = RoomVector3(sx, 2f * h - sy, sz)
                planeAxis = AXIS_Y
                planeCoordinate = h
            }
            RoomWall.LEFT -> {
                image = RoomVector3(-sx, sy, sz)
                planeAxis = AXIS_X
                planeCoordinate = 0f
            }
            RoomWall.RIGHT -> {
                image = RoomVector3(2f * w - sx, sy, sz)
                planeAxis = AXIS_X
                planeCoordinate = w
            }
            RoomWall.FRONT -> {
                image = RoomVector3(sx, sy, -sz)
                planeAxis = AXIS_Z
                planeCoordinate = 0f
            }
            RoomWall.BACK -> {
                image = RoomVector3(sx, sy, 2f * d - sz)
                planeAxis = AXIS_Z
                planeCoordinate = d
            }
        }

        val point = intersectPlane(image, listener, planeAxis, planeCoordinate)
        val dx = listener.x - image.x
        val dy = listener.y - image.y
        val dz = listener.z - image.z
        val pathLength = sqrt(dx * dx + dy * dy + dz * dz).coerceAtLeast(MIN_PATH_LENGTH_METERS)
        val delayMs = (pathLength / speedOfSoundMps) * 1000f

        val wallReflectivity = preset.reflectionCoefficient
        val attenuationGain = wallReflectivity / pathLength
        val airExponent = -preset.airAbsorptionDbPerMeter * pathLength / 20f
        val airAbsorptionGain = 10f.pow(airExponent)
        val totalGain = attenuationGain * airAbsorptionGain

        val lateralX = point.x - listener.x
        val lateralZ = point.z - listener.z
        val horizontalDistance = hypot(lateralX, lateralZ)
        val pan = if (horizontalDistance > MIN_LATERAL_METERS) {
            (lateralX / horizontalDistance).coerceIn(-1f, 1f)
        } else {
            0f
        }
        // 0 degrees is ahead (toward the front wall at z = 0), +90 is right.
        val azimuthDeg = if (horizontalDistance > MIN_LATERAL_METERS) {
            Math.toDegrees(atan2(lateralX.toDouble(), -lateralZ.toDouble())).toFloat()
        } else {
            0f
        }

        return EarlyReflection(
            wall = wall,
            delayMs = delayMs,
            pathLengthMeters = pathLength,
            attenuationGain = attenuationGain,
            airAbsorptionGain = airAbsorptionGain,
            totalGain = totalGain,
            reflectionPoint = point,
            imageSource = image,
            azimuthDeg = azimuthDeg,
            pan = pan,
        )
    }

    private fun intersectPlane(
        image: RoomVector3,
        listener: RoomVector3,
        axis: Int,
        plane: Float,
    ): RoomVector3 {
        val imageCoord = coordinate(image, axis)
        val listenerCoord = coordinate(listener, axis)
        val denominator = listenerCoord - imageCoord
        val t = if (abs(denominator) > MIN_DENOMINATOR) {
            ((plane - imageCoord) / denominator).coerceIn(0f, 1f)
        } else {
            0f
        }
        return RoomVector3(
            x = image.x + t * (listener.x - image.x),
            y = image.y + t * (listener.y - image.y),
            z = image.z + t * (listener.z - image.z),
        )
    }

    private fun coordinate(v: RoomVector3, axis: Int): Float = when (axis) {
        AXIS_X -> v.x
        AXIS_Y -> v.y
        else -> v.z
    }

    private fun validateInsideRoom(position: RoomVector3, name: String) {
        require(position.isFinite()) { "$name must be finite" }
        require(position.x > 0f && position.x < preset.widthMeters) {
            "$name.x must be strictly inside (0, ${preset.widthMeters})"
        }
        require(position.y > 0f && position.y < preset.heightMeters) {
            "$name.y must be strictly inside (0, ${preset.heightMeters})"
        }
        require(position.z > 0f && position.z < preset.depthMeters) {
            "$name.z must be strictly inside (0, ${preset.depthMeters})"
        }
    }

    companion object {
        /** Speed of sound in dry air at 20 degrees Celsius, meters per second. */
        const val SPEED_OF_SOUND_MPS: Float = 343f

        /** Default audio sample rate for the tap-delay processor. */
        const val DEFAULT_SAMPLE_RATE_HZ: Int = 48_000

        /** Number of first-order reflections in a rectangular room. */
        const val WALL_COUNT: Int = 6

        private const val AXIS_X = 0
        private const val AXIS_Y = 1
        private const val AXIS_Z = 2
        private const val MIN_PATH_LENGTH_METERS = 1e-4f
        private const val MIN_LATERAL_METERS = 1e-4f
        private const val MIN_DENOMINATOR = 1e-6f

        /**
         * Convenience image-source solve that does not require constructing a
         * simulator explicitly. Listener and source default to the preset's
         * centered positions.
         */
        fun solvePreset(
            preset: RoomPreset,
            sourcePosition: RoomVector3 = preset.defaultSourcePosition(),
            listenerPosition: RoomVector3 = preset.defaultListenerPosition(),
            speedOfSoundMps: Float = SPEED_OF_SOUND_MPS,
        ): List<EarlyReflection> = AcousticRoomSimulator(
            preset = preset,
            speedOfSoundMps = speedOfSoundMps,
            listenerPosition = listenerPosition,
        ).solveFirstOrderReflections(sourcePosition, listenerPosition)

        /**
         * Sabine reverberation time `RT60 = 0.161 * V / (S * alpha)` in seconds
         * (at 343 m/s the exact constant is `24 * ln(10) / c = 0.1612...`).
         */
        fun sabineRt60Seconds(
            volumeCubicMeters: Float,
            surfaceAreaSquareMeters: Float,
            averageAbsorption: Float,
            speedOfSoundMps: Float = SPEED_OF_SOUND_MPS,
        ): Float {
            require(volumeCubicMeters.isFinite() && volumeCubicMeters > 0f) {
                "volumeCubicMeters must be finite and positive"
            }
            require(surfaceAreaSquareMeters.isFinite() && surfaceAreaSquareMeters > 0f) {
                "surfaceAreaSquareMeters must be finite and positive"
            }
            require(averageAbsorption.isFinite() && averageAbsorption > 0f && averageAbsorption <= 1f) {
                "averageAbsorption must be in (0, 1]"
            }
            require(speedOfSoundMps.isFinite() && speedOfSoundMps > 0f) {
                "speedOfSoundMps must be finite and positive"
            }
            val sabineConstant = 24.0 * kotlin.math.ln(10.0) / speedOfSoundMps.toDouble()
            return (sabineConstant * volumeCubicMeters /
                (surfaceAreaSquareMeters * averageAbsorption)).toFloat()
        }
    }
}

/**
 * Mono or stereo early-reflection tap-delay processor backed by a preallocated
 * [FloatArray] ring buffer.
 *
 * All delay taps share a single input ring buffer; no allocations occur while
 * processing, including across arbitrary block boundaries. Fractional delay
 * times are read with linear interpolation, so exact millisecond delays from
 * [AcousticRoomSimulator] are preserved at any sample rate.
 *
 * For stereo output the wet reflections are derived from the mono mid signal
 * `0.5 * (L + R)` and constant-power panned per tap, while the dry signal keeps
 * its original stereo image.
 *
 * @param reflections reflections to render as taps.
 * @param sampleRateHz output sample rate, must be positive.
 * @param channels `1` for mono or `2` for stereo.
 * @param dryGain linear dry signal gain.
 * @param wetGain linear early-reflection bus gain.
 */
class EarlyReflectionTapDelayProcessor(
    reflections: List<EarlyReflection>,
    val sampleRateHz: Int = AcousticRoomSimulator.DEFAULT_SAMPLE_RATE_HZ,
    val channels: Int = 1,
    val dryGain: Float = 1f,
    val wetGain: Float = 1f,
) {
    init {
        require(sampleRateHz > 0) { "sampleRateHz must be positive" }
        require(channels == 1 || channels == 2) { "channels must be 1 (mono) or 2 (stereo)" }
        require(dryGain.isFinite()) { "dryGain must be finite" }
        require(wetGain.isFinite()) { "wetGain must be finite" }
    }

    /** Number of active reflection taps. */
    val tapCount: Int = reflections.size

    private val tapDelaySamples: FloatArray = FloatArray(tapCount)
    private val tapGain: FloatArray = FloatArray(tapCount)
    private val tapPanLeft: FloatArray = FloatArray(tapCount)
    private val tapPanRight: FloatArray = FloatArray(tapCount)

    /** Ring buffer length in samples; at least the longest tap delay plus guard samples. */
    val ringSizeSamples: Int

    private val ring: FloatArray
    private var writeIndex: Int = 0

    init {
        var maxDelaySamples = 0f
        val samplesPerMs = sampleRateHz / 1000f
        for (i in 0 until tapCount) {
            val reflection = reflections[i]
            val delaySamples = if (reflection.delayMs.isFinite()) {
                (reflection.delayMs.coerceAtLeast(0f)) * samplesPerMs
            } else {
                0f
            }
            val gain = if (reflection.totalGain.isFinite()) reflection.totalGain else 0f
            val pan = reflection.pan.coerceIn(-1f, 1f)
            val angle = (pan + 1f).toDouble() * (PI / 4.0)
            tapDelaySamples[i] = delaySamples
            tapGain[i] = gain
            tapPanLeft[i] = cos(angle).toFloat()
            tapPanRight[i] = sin(angle).toFloat()
            if (delaySamples > maxDelaySamples) maxDelaySamples = delaySamples
        }
        val maxDelayInt = floor(maxDelaySamples).toInt().coerceAtLeast(0)
        ringSizeSamples = maxOf(MIN_RING_SIZE, maxDelayInt + 2)
        ring = FloatArray(ringSizeSamples)
    }

    /**
     * Processes [frameCount] mono samples from [input] into [output].
     * Requires a mono processor (`channels == 1`).
     *
     * @return number of frames processed.
     */
    fun processMono(
        input: FloatArray,
        output: FloatArray,
        frameCount: Int = input.size,
    ): Int {
        require(channels == 1) { "processMono requires channels == 1" }
        validateBuffers(input, output, frameCount)
        for (frame in 0 until frameCount) {
            val x = input[frame]
            ring[writeIndex] = x
            var wet = 0f
            for (tap in 0 until tapCount) {
                wet += tapGain[tap] * readDelayed(tapDelaySamples[tap])
            }
            output[frame] = dryGain * x + wetGain * wet
            advanceWriteIndex()
        }
        return frameCount
    }

    /** Convenience alias for [processMono] when the processor is mono. */
    fun process(
        input: FloatArray,
        output: FloatArray,
        frameCount: Int = input.size,
    ): Int = processMono(input, output, frameCount)

    /**
     * Processes planar stereo buffers from [leftInput]/[rightInput] into
     * [leftOutput]/[rightOutput]. Requires a stereo processor (`channels == 2`).
     *
     * @return number of frames processed.
     */
    fun processStereo(
        leftInput: FloatArray,
        rightInput: FloatArray,
        leftOutput: FloatArray,
        rightOutput: FloatArray,
        frameCount: Int = minOf(
            minOf(leftInput.size, rightInput.size),
            minOf(leftOutput.size, rightOutput.size),
        ),
    ): Int {
        require(channels == 2) { "processStereo requires channels == 2" }
        validateBuffers(leftInput, leftOutput, frameCount)
        validateBuffers(rightInput, rightOutput, frameCount)
        for (frame in 0 until frameCount) {
            val left = leftInput[frame]
            val right = rightInput[frame]
            val mid = 0.5f * (left + right)
            ring[writeIndex] = mid
            var wetLeft = 0f
            var wetRight = 0f
            for (tap in 0 until tapCount) {
                val delayed = readDelayed(tapDelaySamples[tap])
                val scaled = tapGain[tap] * delayed
                wetLeft += scaled * tapPanLeft[tap]
                wetRight += scaled * tapPanRight[tap]
            }
            leftOutput[frame] = dryGain * left + wetGain * wetLeft
            rightOutput[frame] = dryGain * right + wetGain * wetRight
            advanceWriteIndex()
        }
        return frameCount
    }

    /**
     * Processes interleaved stereo frames `[L0, R0, L1, R1, ...]` from [input]
     * into [output] (which may alias [input]). Requires `channels == 2`.
     *
     * @return number of frames processed.
     */
    fun processInterleavedStereo(
        input: FloatArray,
        output: FloatArray,
        frameCount: Int = input.size / 2,
    ): Int {
        require(channels == 2) { "processInterleavedStereo requires channels == 2" }
        require(frameCount >= 0) { "frameCount must not be negative" }
        val requiredSamples = frameCount * 2
        require(input.size >= requiredSamples) {
            "input has ${input.size} samples but $requiredSamples are required"
        }
        require(output.size >= requiredSamples) {
            "output has ${output.size} samples but $requiredSamples are required"
        }
        for (frame in 0 until frameCount) {
            val base = frame * 2
            val left = input[base]
            val right = input[base + 1]
            val mid = 0.5f * (left + right)
            ring[writeIndex] = mid
            var wetLeft = 0f
            var wetRight = 0f
            for (tap in 0 until tapCount) {
                val delayed = readDelayed(tapDelaySamples[tap])
                val scaled = tapGain[tap] * delayed
                wetLeft += scaled * tapPanLeft[tap]
                wetRight += scaled * tapPanRight[tap]
            }
            output[base] = dryGain * left + wetGain * wetLeft
            output[base + 1] = dryGain * right + wetGain * wetRight
            advanceWriteIndex()
        }
        return frameCount
    }

    /** Clears all buffered samples without allocating. */
    fun reset() {
        ring.fill(0f)
        writeIndex = 0
    }

    private fun validateBuffers(
        input: FloatArray,
        output: FloatArray,
        frameCount: Int,
    ) {
        require(frameCount >= 0) { "frameCount must not be negative" }
        require(input.size >= frameCount) {
            "input has ${input.size} samples but $frameCount are required"
        }
        require(output.size >= frameCount) {
            "output has ${output.size} samples but $frameCount are required"
        }
    }

    private fun readDelayed(delaySamples: Float): Float {
        val baseDelay = floor(delaySamples).toInt()
        val fraction = delaySamples - baseDelay
        val index0 = wrap(writeIndex - baseDelay)
        if (fraction <= 0f) return ring[index0]
        val index1 = wrap(writeIndex - baseDelay - 1)
        return ring[index0] * (1f - fraction) + ring[index1] * fraction
    }

    private fun wrap(index: Int): Int {
        val mod = index % ringSizeSamples
        return if (mod < 0) mod + ringSizeSamples else mod
    }

    private fun advanceWriteIndex() {
        writeIndex++
        if (writeIndex >= ringSizeSamples) writeIndex = 0
    }

    companion object {
        private const val MIN_RING_SIZE = 4
    }
}
