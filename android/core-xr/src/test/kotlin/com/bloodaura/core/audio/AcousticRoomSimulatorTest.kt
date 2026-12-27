package com.bloodaura.core.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sqrt

class AcousticRoomSimulatorTest {

    private fun assertClose(
        expected: Float,
        actual: Float,
        tolerance: Float = 1e-4f,
        message: String = "",
    ) {
        assertTrue(
            "$message expected $expected but was $actual (tolerance $tolerance)",
            abs(expected - actual) <= tolerance,
        )
    }

    private fun reflection(
        wall: RoomWall = RoomWall.FLOOR,
        delayMs: Float = 10f,
        gain: Float = 0.5f,
        pan: Float = 0f,
    ) = EarlyReflection(
        wall = wall,
        delayMs = delayMs,
        pathLengthMeters = delayMs / 1000f * AcousticRoomSimulator.SPEED_OF_SOUND_MPS,
        attenuationGain = gain,
        airAbsorptionGain = 1f,
        totalGain = gain,
        reflectionPoint = RoomVector3(0f, 0f, 0f),
        imageSource = RoomVector3(0f, -1f, 0f),
        azimuthDeg = 0f,
        pan = pan,
    )

    // ── Presets ─────────────────────────────────────────────────────────────

    @Test
    fun presetsExposeExpectedDimensionsAndControls() {
        assertEquals(4, RoomPreset.entries.size)
        assertEquals(
            listOf("IMAX_HALL", "INTIMATE_LOUNGE", "CONCERT_DOME", "DRY_STUDIO"),
            RoomPreset.entries.map { it.name },
        )

        assertEquals(25f, RoomPreset.IMAX_HALL.widthMeters, 0f)
        assertEquals(12f, RoomPreset.IMAX_HALL.heightMeters, 0f)
        assertEquals(18f, RoomPreset.IMAX_HALL.depthMeters, 0f)
        assertEquals(5400f, RoomPreset.IMAX_HALL.volumeCubicMeters, 1e-3f)
        assertEquals(1932f, RoomPreset.IMAX_HALL.surfaceAreaSquareMeters, 1e-3f)
        assertEquals(0.25f, RoomPreset.IMAX_HALL.absorption, 0f)
        assertEquals(sqrt(0.75f), RoomPreset.IMAX_HALL.reflectionCoefficient, 1e-5f)

        assertEquals(90f, RoomPreset.INTIMATE_LOUNGE.volumeCubicMeters, 1e-3f)
        assertEquals(126f, RoomPreset.INTIMATE_LOUNGE.surfaceAreaSquareMeters, 1e-3f)
        assertEquals(39600f, RoomPreset.CONCERT_DOME.volumeCubicMeters, 1e-2f)
        assertEquals(7340f, RoomPreset.CONCERT_DOME.surfaceAreaSquareMeters, 1e-2f)
        assertEquals(37.8f, RoomPreset.DRY_STUDIO.volumeCubicMeters, 1e-3f)
        assertEquals(68.5f, RoomPreset.DRY_STUDIO.surfaceAreaSquareMeters, 1e-3f)

        RoomPreset.entries.forEach { preset ->
            assertTrue(preset.displayName.isNotBlank())
            assertTrue(preset.absorption > 0f && preset.absorption < 1f)
            assertTrue(preset.reflectionCoefficient in 0f..1f)
            assertTrue(preset.airAbsorptionDbPerMeter > 0f)
            val listener = preset.defaultListenerPosition()
            val source = preset.defaultSourcePosition()
            assertTrue(listener.x > 0f && listener.x < preset.widthMeters)
            assertTrue(listener.y > 0f && listener.y < preset.heightMeters)
            assertTrue(listener.z > 0f && listener.z < preset.depthMeters)
            assertTrue(source.x > 0f && source.x < preset.widthMeters)
            assertTrue(source.y > 0f && source.y < preset.heightMeters)
            assertTrue(source.z > 0f && source.z < preset.depthMeters)
        }
    }

    @Test
    fun presetRt60MatchesSabineAndExpectedOrdering() {
        val constant = 24.0 * ln(10.0) / 343.0
        RoomPreset.entries.forEach { preset ->
            val expected = (
                constant * preset.volumeCubicMeters /
                    (preset.surfaceAreaSquareMeters * preset.absorption)
                ).toFloat()
            assertClose(expected, preset.rt60Seconds, 1e-4f, preset.name)
        }
        assertClose(1.80127f, RoomPreset.IMAX_HALL.rt60Seconds, 1e-3f)
        assertClose(0.38360f, RoomPreset.INTIMATE_LOUNGE.rt60Seconds, 1e-3f)
        assertClose(3.95102f, RoomPreset.CONCERT_DOME.rt60Seconds, 1e-3f)
        assertClose(0.16165f, RoomPreset.DRY_STUDIO.rt60Seconds, 1e-3f)

        assertTrue(RoomPreset.DRY_STUDIO.rt60Seconds < RoomPreset.INTIMATE_LOUNGE.rt60Seconds)
        assertTrue(RoomPreset.INTIMATE_LOUNGE.rt60Seconds < RoomPreset.IMAX_HALL.rt60Seconds)
        assertTrue(RoomPreset.IMAX_HALL.rt60Seconds < RoomPreset.CONCERT_DOME.rt60Seconds)
    }

    @Test
    fun sabineEstimatorValidatesInputsAndScalesWithSpeedOfSound() {
        val rt60 = AcousticRoomSimulator.sabineRt60Seconds(
            volumeCubicMeters = 100f,
            surfaceAreaSquareMeters = 120f,
            averageAbsorption = 0.5f,
        )
        val expected = (24.0 * ln(10.0) / 343.0 * 100.0 / (120.0 * 0.5)).toFloat()
        assertClose(expected, rt60, 1e-4f)

        val faster = AcousticRoomSimulator.sabineRt60Seconds(
            volumeCubicMeters = 100f,
            surfaceAreaSquareMeters = 120f,
            averageAbsorption = 0.5f,
            speedOfSoundMps = 686f,
        )
        assertClose(rt60 * 0.5f, faster, 1e-4f, "Sabine constant is 24 ln(10) / c")
        assertEquals(rt60, AcousticRoomSimulator.sabineRt60Seconds(
            volumeCubicMeters = 100f,
            surfaceAreaSquareMeters = 120f,
            averageAbsorption = 0.5f,
        ), 0f)

        assertThrows(IllegalArgumentException::class.java) {
            AcousticRoomSimulator.sabineRt60Seconds(0f, 120f, 0.5f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            AcousticRoomSimulator.sabineRt60Seconds(100f, 0f, 0.5f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            AcousticRoomSimulator.sabineRt60Seconds(100f, 120f, 0f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            AcousticRoomSimulator.sabineRt60Seconds(100f, 120f, 1.1f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            AcousticRoomSimulator.sabineRt60Seconds(100f, 120f, 0.5f, 0f)
        }
    }

    // ── Image-source solver ─────────────────────────────────────────────────

    @Test
    fun centeredImaxGivesExactDelaysGainsAndReflectionPoints() {
        val source = RoomVector3(12.5f, 2f, 9f)
        val listener = RoomVector3(12.5f, 2f, 9f)
        val simulator = AcousticRoomSimulator(RoomPreset.IMAX_HALL, listenerPosition = listener)
        val reflections = simulator.solve(source)

        assertEquals(6, reflections.size)
        assertEquals(
            listOf(
                RoomWall.FLOOR,
                RoomWall.CEILING,
                RoomWall.LEFT,
                RoomWall.RIGHT,
                RoomWall.FRONT,
                RoomWall.BACK,
            ),
            reflections.map { it.wall },
        )

        val expectedPaths = mapOf(
            RoomWall.FLOOR to 4f,
            RoomWall.CEILING to 20f,
            RoomWall.LEFT to 25f,
            RoomWall.RIGHT to 25f,
            RoomWall.FRONT to 18f,
            RoomWall.BACK to 18f,
        )
        val reflectivity = RoomPreset.IMAX_HALL.reflectionCoefficient
        val airCoefficient = RoomPreset.IMAX_HALL.airAbsorptionDbPerMeter

        reflections.forEach { r ->
            val path = expectedPaths.getValue(r.wall)
            assertClose(path, r.pathLengthMeters, 1e-4f, r.wall.name)
            assertClose(path / 343f * 1000f, r.delayMs, 1e-3f, r.wall.name)
            val expectedAttenuation = reflectivity / path
            val expectedAir = 10f.pow(-airCoefficient * path / 20f)
            assertClose(expectedAttenuation, r.attenuationGain, 1e-5f, r.wall.name)
            assertClose(expectedAir, r.airAbsorptionGain, 1e-6f, r.wall.name)
            assertClose(expectedAttenuation * expectedAir, r.totalGain, 1e-5f, r.wall.name)
            assertTrue(r.airAbsorptionGain > 0f && r.airAbsorptionGain <= 1f)
            assertTrue(r.totalGain < r.attenuationGain)
        }

        val byWall = reflections.associateBy { it.wall }
        assertClose(11.6618f, byWall.getValue(RoomWall.FLOOR).delayMs, 1e-3f)
        assertClose(58.3090f, byWall.getValue(RoomWall.CEILING).delayMs, 1e-3f)
        assertClose(72.8863f, byWall.getValue(RoomWall.LEFT).delayMs, 1e-3f)
        assertClose(52.4781f, byWall.getValue(RoomWall.FRONT).delayMs, 1e-3f)

        assertClose(12.5f, byWall.getValue(RoomWall.FLOOR).reflectionPoint.x, 1e-4f)
        assertClose(0f, byWall.getValue(RoomWall.FLOOR).reflectionPoint.y, 1e-4f)
        assertClose(9f, byWall.getValue(RoomWall.FLOOR).reflectionPoint.z, 1e-4f)
        assertClose(12f, byWall.getValue(RoomWall.CEILING).reflectionPoint.y, 1e-4f)
        assertClose(0f, byWall.getValue(RoomWall.LEFT).reflectionPoint.x, 1e-4f)
        assertClose(25f, byWall.getValue(RoomWall.RIGHT).reflectionPoint.x, 1e-4f)
        assertClose(0f, byWall.getValue(RoomWall.FRONT).reflectionPoint.z, 1e-4f)
        assertClose(18f, byWall.getValue(RoomWall.BACK).reflectionPoint.z, 1e-4f)
    }

    @Test
    fun imageSourcesAreMirroredAcrossEveryWall() {
        val source = RoomVector3(12.5f, 2f, 9f)
        val listener = RoomVector3(12.5f, 2f, 9f)
        val reflections = AcousticRoomSimulator(RoomPreset.IMAX_HALL, listenerPosition = listener)
            .solveFirstOrderReflections(source)
            .associateBy { it.wall }

        assertEquals(RoomVector3(12.5f, -2f, 9f), reflections.getValue(RoomWall.FLOOR).imageSource)
        assertEquals(RoomVector3(12.5f, 22f, 9f), reflections.getValue(RoomWall.CEILING).imageSource)
        assertEquals(RoomVector3(-12.5f, 2f, 9f), reflections.getValue(RoomWall.LEFT).imageSource)
        assertEquals(RoomVector3(37.5f, 2f, 9f), reflections.getValue(RoomWall.RIGHT).imageSource)
        assertEquals(RoomVector3(12.5f, 2f, -9f), reflections.getValue(RoomWall.FRONT).imageSource)
        assertEquals(RoomVector3(12.5f, 2f, 27f), reflections.getValue(RoomWall.BACK).imageSource)
    }

    @Test
    fun asymmetricalRoomReflectionRespectsMirrorLawAndPathGeometry() {
        val preset = RoomPreset.INTIMATE_LOUNGE
        val source = RoomVector3(2f, 1.5f, 1f)
        val listener = RoomVector3(4f, 1.5f, 3.5f)
        val simulator = AcousticRoomSimulator(preset, listenerPosition = listener)
        val reflections = simulator.solveFirstOrderReflections(source)

        reflections.forEach { r ->
            // Path length equals |image - listener| and also source->point + point->listener.
            val toImage = distance(r.imageSource, listener)
            assertClose(toImage, r.pathLengthMeters, 1e-4f, r.wall.name)
            val viaPoint = distance(source, r.reflectionPoint) +
                distance(r.reflectionPoint, listener)
            assertClose(r.pathLengthMeters, viaPoint, 1e-3f, r.wall.name)

            // Reflection point lies on the corresponding wall plane and inside room bounds.
            when (r.wall) {
                RoomWall.FLOOR -> assertClose(0f, r.reflectionPoint.y, 1e-4f)
                RoomWall.CEILING -> assertClose(preset.heightMeters, r.reflectionPoint.y, 1e-4f)
                RoomWall.LEFT -> assertClose(0f, r.reflectionPoint.x, 1e-4f)
                RoomWall.RIGHT -> assertClose(preset.widthMeters, r.reflectionPoint.x, 1e-4f)
                RoomWall.FRONT -> assertClose(0f, r.reflectionPoint.z, 1e-4f)
                RoomWall.BACK -> assertClose(preset.depthMeters, r.reflectionPoint.z, 1e-4f)
            }
            assertTrue(r.reflectionPoint.x >= 0f && r.reflectionPoint.x <= preset.widthMeters)
            assertTrue(r.reflectionPoint.y >= 0f && r.reflectionPoint.y <= preset.heightMeters)
            assertTrue(r.reflectionPoint.z >= 0f && r.reflectionPoint.z <= preset.depthMeters)
        }

        val floor = reflections.first { it.wall == RoomWall.FLOOR }
        // Image (2,-1.5,1) to listener (4,1.5,3.5) crosses y=0 at t=0.5.
        assertClose(3f, floor.reflectionPoint.x, 1e-4f)
        assertClose(0f, floor.reflectionPoint.y, 1e-4f)
        assertClose(2.25f, floor.reflectionPoint.z, 1e-4f)
        assertClose(sqrt(19.25f), floor.pathLengthMeters, 1e-4f)
    }

    @Test
    fun airAbsorptionAndAttenuationIncreaseWithPathLength() {
        val reflections = AcousticRoomSimulator(
            RoomPreset.IMAX_HALL,
            listenerPosition = RoomVector3(12.5f, 2f, 9f),
        ).solve(RoomVector3(12.5f, 2f, 9f))
        val byWall = reflections.associateBy { it.wall }

        val floor = byWall.getValue(RoomWall.FLOOR)
        val ceiling = byWall.getValue(RoomWall.CEILING)
        val sides = byWall.getValue(RoomWall.LEFT)

        assertTrue(floor.pathLengthMeters < ceiling.pathLengthMeters)
        assertTrue(ceiling.pathLengthMeters < sides.pathLengthMeters)
        assertTrue(floor.airAbsorptionGain > ceiling.airAbsorptionGain)
        assertTrue(ceiling.airAbsorptionGain > sides.airAbsorptionGain)
        assertTrue(floor.attenuationGain > ceiling.attenuationGain)
        assertTrue(ceiling.attenuationGain > sides.attenuationGain)
        assertTrue(floor.totalGain > ceiling.totalGain)
        assertTrue(ceiling.totalGain > sides.totalGain)
        assertEquals(
            RoomPreset.IMAX_HALL.airAbsorptionDbPerMeter * floor.pathLengthMeters,
            -20f * kotlin.math.log10(floor.airAbsorptionGain),
            1e-2f,
        )
    }

    @Test
    fun wallPanningAndAzimuthFollowListenerOrientation() {
        val preset = RoomPreset.INTIMATE_LOUNGE
        val center = RoomVector3(3f, 1.5f, 2.5f)
        val byWall = AcousticRoomSimulator(preset, listenerPosition = center)
            .solve(center)
            .associateBy { it.wall }

        assertClose(-1f, byWall.getValue(RoomWall.LEFT).pan, 1e-4f)
        assertClose(1f, byWall.getValue(RoomWall.RIGHT).pan, 1e-4f)
        assertClose(0f, byWall.getValue(RoomWall.FRONT).pan, 1e-4f)
        assertClose(0f, byWall.getValue(RoomWall.BACK).pan, 1e-4f)
        assertClose(-90f, byWall.getValue(RoomWall.LEFT).azimuthDeg, 1e-3f)
        assertClose(90f, byWall.getValue(RoomWall.RIGHT).azimuthDeg, 1e-3f)
        assertClose(0f, byWall.getValue(RoomWall.FRONT).azimuthDeg, 1e-3f)
        assertClose(180f, kotlin.math.abs(byWall.getValue(RoomWall.BACK).azimuthDeg), 1e-3f)
    }

    @Test
    fun symmetryAndSpeedOfSoundScalingHold() {
        val preset = RoomPreset.CONCERT_DOME
        val center = RoomVector3(22.5f, 4f, 20f)
        val normal = AcousticRoomSimulator(preset, listenerPosition = center).solve(center)
            .associateBy { it.wall }
        assertClose(
            normal.getValue(RoomWall.LEFT).delayMs,
            normal.getValue(RoomWall.RIGHT).delayMs,
            1e-4f,
        )
        assertClose(
            normal.getValue(RoomWall.LEFT).totalGain,
            normal.getValue(RoomWall.RIGHT).totalGain,
            1e-6f,
        )
        assertClose(
            normal.getValue(RoomWall.FRONT).delayMs,
            normal.getValue(RoomWall.BACK).delayMs,
            1e-4f,
        )
        assertClose(
            normal.getValue(RoomWall.FRONT).totalGain,
            normal.getValue(RoomWall.BACK).totalGain,
            1e-6f,
        )

        val fast = AcousticRoomSimulator(
            preset = preset,
            speedOfSoundMps = 686f,
            listenerPosition = center,
        ).solve(center).associateBy { it.wall }
        normal.forEach { (wall, reflection) ->
            assertClose(
                reflection.delayMs * 0.5f,
                fast.getValue(wall).delayMs,
                1e-3f,
                wall.name,
            )
            assertClose(
                reflection.pathLengthMeters,
                fast.getValue(wall).pathLengthMeters,
                1e-4f,
                "speed does not change geometry",
            )
        }
    }

    @Test
    fun solverValidatesPositionsAndSpeed() {
        val preset = RoomPreset.DRY_STUDIO
        val interior = preset.defaultListenerPosition()
        assertThrows(IllegalArgumentException::class.java) {
            AcousticRoomSimulator(preset, speedOfSoundMps = 0f, listenerPosition = interior)
        }
        assertThrows(IllegalArgumentException::class.java) {
            AcousticRoomSimulator(preset, speedOfSoundMps = Float.NaN, listenerPosition = interior)
        }
        assertThrows(IllegalArgumentException::class.java) {
            AcousticRoomSimulator(
                preset,
                listenerPosition = RoomVector3(0f, 1f, 1f),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            AcousticRoomSimulator(
                preset,
                listenerPosition = RoomVector3(1f, preset.heightMeters, 1f),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            AcousticRoomSimulator(
                preset,
                listenerPosition = RoomVector3(1f, 1f, Float.POSITIVE_INFINITY),
            )
        }
        val simulator = AcousticRoomSimulator(preset, listenerPosition = interior)
        assertThrows(IllegalArgumentException::class.java) {
            simulator.solve(RoomVector3(-0.1f, 1f, 1f))
        }
        assertThrows(IllegalArgumentException::class.java) {
            simulator.solveFirstOrderReflections(interior, RoomVector3(1f, 1f, preset.depthMeters + 0.1f))
        }
    }

    @Test
    fun solvePresetAndDefaultHelpersAgree() {
        val preset = RoomPreset.DRY_STUDIO
        val defaultReflections = AcousticRoomSimulator(preset).solveDefault()
        val fromHelper = AcousticRoomSimulator.solvePreset(preset)
        assertEquals(6, defaultReflections.size)
        assertEquals(6, fromHelper.size)
        defaultReflections.zip(fromHelper).forEach { (a, b) ->
            assertEquals(a.wall, b.wall)
            assertClose(a.delayMs, b.delayMs, 1e-5f)
            assertClose(a.totalGain, b.totalGain, 1e-6f)
        }
        val simulator = AcousticRoomSimulator(preset)
        assertClose(preset.rt60Seconds, simulator.estimateRt60Seconds(), 1e-5f)
    }

    // ── Mono tap-delay processor ────────────────────────────────────────────

    @Test
    fun monoImpulseAppearsAtExactTapDelay() {
        val processor = EarlyReflectionTapDelayProcessor(
            reflections = listOf(reflection(delayMs = 10f, gain = 0.5f)),
            sampleRateHz = 48_000,
            channels = 1,
            dryGain = 1f,
            wetGain = 1f,
        )
        assertEquals(1, processor.tapCount)
        assertEquals(482, processor.ringSizeSamples)

        val input = FloatArray(600)
        val output = FloatArray(600)
        input[0] = 1f
        assertEquals(600, processor.processMono(input, output))

        assertClose(1f, output[0], 1e-6f)
        assertClose(0.5f, output[480], 1e-6f)
        for (i in 1 until 600) {
            if (i != 480) assertClose(0f, output[i], 1e-6f, "sample $i")
        }
    }

    @Test
    fun monoAppliesDryWetGainAndSumsMultipleTaps() {
        val processor = EarlyReflectionTapDelayProcessor(
            reflections = listOf(
                reflection(wall = RoomWall.FLOOR, delayMs = 5f, gain = 0.3f),
                reflection(wall = RoomWall.LEFT, delayMs = 10f, gain = 0.4f, pan = -1f),
            ),
            sampleRateHz = 48_000,
            channels = 1,
            dryGain = 0.5f,
            wetGain = 0.25f,
        )
        val input = FloatArray(700)
        val output = FloatArray(700)
        input[0] = 1f
        processor.processMono(input, output)

        assertClose(0.5f, output[0], 1e-6f, "dry scaled")
        assertClose(0.25f * 0.3f, output[240], 1e-6f, "5 ms tap")
        assertClose(0.25f * 0.4f, output[480], 1e-6f, "10 ms tap")
        // Mono ignores panning: the left-panned tap still contributes fully.
        for (i in 1 until 700) {
            if (i != 240 && i != 480) assertClose(0f, output[i], 1e-6f, "sample $i")
        }
    }

    @Test
    fun monoFractionalDelayUsesLinearInterpolation() {
        val processor = EarlyReflectionTapDelayProcessor(
            reflections = listOf(reflection(delayMs = 1f, gain = 1f)),
            sampleRateHz = 44_100,
            channels = 1,
            dryGain = 0f,
            wetGain = 1f,
        )
        val input = FloatArray(100)
        val output = FloatArray(100)
        input[0] = 1f
        processor.processMono(input, output)

        // 1 ms at 44.1 kHz = 44.1 samples => 90% at n=44, 10% at n=45.
        assertClose(0.9f, output[44], 2e-3f)
        assertClose(0.1f, output[45], 2e-3f)
        assertClose(1.0f, output[44] + output[45], 1e-4f)
    }

    @Test
    fun blockProcessingMatchesSingleShotAcrossRingWrap() {
        val reflections = listOf(
            reflection(delayMs = 2.5f, gain = 0.6f),
            reflection(delayMs = 7.3f, gain = -0.2f),
            reflection(delayMs = 15f, gain = 0.35f),
        )
        val frames = 2_500
        val input = FloatArray(frames) { i -> ((i * 37) % 101 - 50) / 50f }
        val wholeOut = FloatArray(frames)
        val chunkedOut = FloatArray(frames)

        val whole = EarlyReflectionTapDelayProcessor(reflections, 48_000, 1)
        val chunked = EarlyReflectionTapDelayProcessor(reflections, 48_000, 1)
        whole.process(input, wholeOut)

        val chunkIn = FloatArray(64)
        val chunkOut = FloatArray(64)
        var position = 0
        var chunkSize = 1
        while (position < frames) {
            val count = minOf(chunkSize, frames - position)
            for (i in 0 until count) chunkIn[i] = input[position + i]
            chunked.processMono(chunkIn, chunkOut, count)
            for (i in 0 until count) chunkedOut[position + i] = chunkOut[i]
            position += count
            chunkSize = if (chunkSize < 64) chunkSize * 2 else 64
        }

        for (i in 0 until frames) {
            assertClose(wholeOut[i], chunkedOut[i], 1e-5f, "frame $i")
        }
    }

    @Test
    fun resetClearsRingHistory() {
        val processor = EarlyReflectionTapDelayProcessor(
            reflections = listOf(reflection(delayMs = 4f, gain = 0.5f)),
            sampleRateHz = 48_000,
            channels = 1,
        )
        val impulse = FloatArray(400).also { it[0] = 1f }
        val first = FloatArray(400)
        processor.process(impulse, first)
        assertTrue(abs(first[192] - 0.5f) < 1e-5f)

        processor.reset()
        val silence = FloatArray(400)
        val afterReset = FloatArray(400)
        processor.process(silence, afterReset)
        for (i in 0 until 400) {
            assertClose(0f, afterReset[i], 1e-6f, "sample $i")
        }

        val second = FloatArray(400)
        processor.process(impulse, second)
        for (i in 0 until 400) {
            assertClose(first[i], second[i], 1e-6f, "sample $i after reset")
        }
    }

    // ── Stereo tap-delay processor ──────────────────────────────────────────

    @Test
    fun stereoPanningUsesConstantPowerAndPreservesDryStereo() {
        val leftTap = EarlyReflectionTapDelayProcessor(
            reflections = listOf(reflection(delayMs = 10f, gain = 0.5f, pan = -1f)),
            sampleRateHz = 48_000,
            channels = 2,
        )
        val leftIn = FloatArray(600).also { it[0] = 1f }
        val rightIn = FloatArray(600)
        val outL = FloatArray(600)
        val outR = FloatArray(600)
        assertEquals(600, leftTap.processStereo(leftIn, rightIn, outL, outR))

        assertClose(1f, outL[0], 1e-6f, "dry left")
        assertClose(0f, outR[0], 1e-6f, "dry right")
        // mid = 0.5, gain 0.5, pan hard left => 0.25 left, 0 right.
        assertClose(0.25f, outL[480], 1e-6f, "wet left")
        assertClose(0f, outR[480], 1e-6f, "wet right")

        val rightTap = EarlyReflectionTapDelayProcessor(
            reflections = listOf(reflection(delayMs = 10f, gain = 0.5f, pan = 1f)),
            sampleRateHz = 48_000,
            channels = 2,
        )
        val outL2 = FloatArray(600)
        val outR2 = FloatArray(600)
        rightTap.processStereo(leftIn, rightIn, outL2, outR2)
        assertClose(0f, outL2[480], 1e-6f)
        assertClose(0.25f, outR2[480], 1e-6f)

        val centerTap = EarlyReflectionTapDelayProcessor(
            reflections = listOf(reflection(delayMs = 10f, gain = 0.5f, pan = 0f)),
            sampleRateHz = 48_000,
            channels = 2,
        )
        val outL3 = FloatArray(600)
        val outR3 = FloatArray(600)
        centerTap.processStereo(leftIn, rightIn, outL3, outR3)
        val expectedSide = 0.25f * (1f / sqrt(2f))
        assertClose(expectedSide, outL3[480], 1e-6f)
        assertClose(expectedSide, outR3[480], 1e-6f)
        assertClose(
            0.25f * 0.25f,
            outL3[480] * outL3[480] + outR3[480] * outR3[480],
            1e-6f,
            "constant-power pan",
        )
    }

    @Test
    fun stereoWetUsesMidSignalAndDryKeepsBothChannels() {
        val reflections = listOf(
            reflection(delayMs = 10f, gain = 0.4f, pan = -1f),
            reflection(delayMs = 20f, gain = 0.4f, pan = 1f),
        )
        val processor = EarlyReflectionTapDelayProcessor(
            reflections = reflections,
            sampleRateHz = 48_000,
            channels = 2,
            dryGain = 1f,
            wetGain = 1f,
        )
        val frames = 1_200
        val leftIn = FloatArray(frames)
        val rightIn = FloatArray(frames)
        leftIn[0] = 1f
        leftIn[100] = -0.5f
        rightIn[100] = 0.5f
        rightIn[200] = 2f

        val outL = FloatArray(frames)
        val outR = FloatArray(frames)
        processor.processStereo(leftIn, rightIn, outL, outR)

        // Dry channels are preserved at their input frames.
        assertClose(1f, outL[0], 1e-6f)
        assertClose(0f, outR[0], 1e-6f)
        assertClose(-0.5f, outL[100], 1e-6f)
        assertClose(0.5f, outR[100], 1e-6f)
        assertClose(0f, outL[200], 1e-6f)
        assertClose(2f, outR[200], 1e-6f)
        // Frame 0: mid = 0.5 -> left echo 0.2 at 480, right echo 0.2 at 960.
        assertClose(0.2f, outL[480], 1e-6f)
        assertClose(0f, outR[480], 1e-6f)
        assertClose(0.2f, outR[960], 1e-6f)
        assertClose(0f, outL[960], 1e-6f)
        // Frame 200: mid = 1 -> left echo 0.4 at 680, right echo 0.4 at 1160.
        assertClose(0.4f, outL[200 + 480], 1e-6f)
        assertClose(0f, outR[200 + 480], 1e-6f)
        assertClose(0.4f, outR[200 + 960], 1e-6f)
        assertClose(0f, outL[200 + 960], 1e-6f)
        // Frame 100: left + right sum to zero, so mid is zero and no wet echo.
        assertClose(0f, outL[100 + 480], 1e-6f)
        assertClose(0f, outR[100 + 960], 1e-6f)
    }

    @Test
    fun interleavedStereoMatchesPlanarStereo() {
        val reflections = listOf(
            reflection(delayMs = 3.2f, gain = 0.5f, pan = -0.6f),
            reflection(delayMs = 12.7f, gain = 0.3f, pan = 0.8f),
        )
        val frames = 1_500
        val leftIn = FloatArray(frames) { i -> ((i * 13) % 29 - 14) / 14f }
        val rightIn = FloatArray(frames) { i -> ((i * 17) % 31 - 15) / 15f }
        val planarL = FloatArray(frames)
        val planarR = FloatArray(frames)
        val planar = EarlyReflectionTapDelayProcessor(reflections, 48_000, 2, 0.9f, 0.7f)
        planar.processStereo(leftIn, rightIn, planarL, planarR)

        val interleavedIn = FloatArray(frames * 2)
        for (i in 0 until frames) {
            interleavedIn[2 * i] = leftIn[i]
            interleavedIn[2 * i + 1] = rightIn[i]
        }
        val interleavedOut = FloatArray(frames * 2)
        val interleaved = EarlyReflectionTapDelayProcessor(reflections, 48_000, 2, 0.9f, 0.7f)
        assertEquals(frames, interleaved.processInterleavedStereo(interleavedIn, interleavedOut))

        for (i in 0 until frames) {
            assertClose(planarL[i], interleavedOut[2 * i], 1e-5f, "left frame $i")
            assertClose(planarR[i], interleavedOut[2 * i + 1], 1e-5f, "right frame $i")
        }

        // In-place processing must produce the same result as separate buffers.
        val inPlace = interleavedIn.copyOf()
        val inPlaceProcessor = EarlyReflectionTapDelayProcessor(reflections, 48_000, 2, 0.9f, 0.7f)
        inPlaceProcessor.processInterleavedStereo(inPlace, inPlace)
        for (i in inPlace.indices) {
            assertClose(interleavedOut[i], inPlace[i], 1e-6f, "sample $i")
        }
    }

    @Test
    fun stereoProcessorCanDriveSolvedReflections() {
        val preset = RoomPreset.DRY_STUDIO
        val listener = RoomVector3(1f, 1.2f, 1.75f)
        val source = RoomVector3(1f, 1.2f, 1f)
        val simulator = AcousticRoomSimulator(preset, listenerPosition = listener)
        val reflections = simulator.solve(source)
        val processor = simulator.createTapDelayProcessor(
            reflections,
            sampleRateHz = 48_000,
            channels = 2,
        )
        assertEquals(6, processor.tapCount)

        val frames = 4_000
        val leftIn = FloatArray(frames).also { it[0] = 1f }
        val rightIn = FloatArray(frames).also { it[0] = 1f }
        val leftOut = FloatArray(frames)
        val rightOut = FloatArray(frames)
        processor.processStereo(leftIn, rightIn, leftOut, rightOut)

        assertClose(1f, leftOut[0], 1e-6f)
        assertClose(1f, rightOut[0], 1e-6f)
        // Offset toward the left wall: its echo arrives earlier and on the left.
        val leftWall = reflections.first { it.wall == RoomWall.LEFT }
        val rightWall = reflections.first { it.wall == RoomWall.RIGHT }
        assertTrue(leftWall.delayMs < rightWall.delayMs)
        val leftIndex = (leftWall.delayMs * 48f).toInt() + 1
        val rightIndex = (rightWall.delayMs * 48f).toInt() + 1
        assertTrue(leftOut[leftIndex] > rightOut[leftIndex])
        assertTrue(rightOut[rightIndex] > leftOut[rightIndex])
    }

    @Test
    fun processorValidatesConfigurationAndBuffers() {
        val taps = listOf(reflection())
        assertThrows(IllegalArgumentException::class.java) {
            EarlyReflectionTapDelayProcessor(taps, sampleRateHz = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            EarlyReflectionTapDelayProcessor(taps, channels = 3)
        }
        assertThrows(IllegalArgumentException::class.java) {
            EarlyReflectionTapDelayProcessor(taps, dryGain = Float.NaN)
        }
        assertThrows(IllegalArgumentException::class.java) {
            EarlyReflectionTapDelayProcessor(taps, wetGain = Float.POSITIVE_INFINITY)
        }

        val mono = EarlyReflectionTapDelayProcessor(taps, channels = 1)
        val stereo = EarlyReflectionTapDelayProcessor(taps, channels = 2)
        assertThrows(IllegalArgumentException::class.java) {
            stereo.processMono(FloatArray(8), FloatArray(8))
        }
        assertThrows(IllegalArgumentException::class.java) {
            mono.processStereo(FloatArray(8), FloatArray(8), FloatArray(8), FloatArray(8))
        }
        assertThrows(IllegalArgumentException::class.java) {
            mono.processMono(FloatArray(4), FloatArray(4), frameCount = 8)
        }
        assertThrows(IllegalArgumentException::class.java) {
            mono.processMono(FloatArray(8), FloatArray(4), frameCount = 8)
        }
        assertThrows(IllegalArgumentException::class.java) {
            mono.processMono(FloatArray(8), FloatArray(8), frameCount = -1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            stereo.processInterleavedStereo(FloatArray(5), FloatArray(5), frameCount = 3)
        }
        assertThrows(IllegalArgumentException::class.java) {
            mono.processInterleavedStereo(FloatArray(8), FloatArray(8))
        }
    }

    @Test
    fun emptyTapListPassesDrySignalThrough() {
        val processor = EarlyReflectionTapDelayProcessor(
            reflections = emptyList(),
            sampleRateHz = 48_000,
            channels = 1,
            dryGain = 0.75f,
        )
        assertEquals(0, processor.tapCount)
        val input = floatArrayOf(0.5f, -1f, 0.25f, 0f)
        val output = FloatArray(4)
        processor.process(input, output)
        assertClose(0.375f, output[0], 1e-6f)
        assertClose(-0.75f, output[1], 1e-6f)
        assertClose(0.1875f, output[2], 1e-6f)
        assertClose(0f, output[3], 1e-6f)
    }

    private fun distance(a: RoomVector3, b: RoomVector3): Float {
        val dx = a.x - b.x
        val dy = a.y - b.y
        val dz = a.z - b.z
        return sqrt(dx * dx + dy * dy + dz * dz)
    }

}
