package com.bloodaura.core.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sqrt

class AmbientSoundscapeMixerTest {

    private val sqrtHalf = 1f / sqrt(2f)
    private val duckLinear = 10f.pow(-12f / 20f)

    private fun assertClose(expected: Float, actual: Float, tolerance: Float = 1e-4f) {
        assertTrue(
            "expected $expected but was $actual (tolerance $tolerance)",
            abs(expected - actual) <= tolerance,
        )
    }

    private fun AmbientSoundscapeMixer.output(stem: AmbientStem): AmbientStemState =
        outputFor(stem)

    private fun presetGain(id: AmbientPreset, stem: AmbientStem): Float =
        AmbientSoundscapePresets.settingFor(id, stem).gain

    // ── Enums & curated catalog ─────────────────────────────────────────────

    @Test
    fun stemsAndPresetsExposeExpectedInventory() {
        assertEquals(
            listOf(
                "RAIN_WINDOW",
                "CABIN_HUM",
                "BROWN_NOISE",
                "LOFI_LIBRARY",
                "OCEAN_SURF",
                "OBSIDIAN_DRONE",
            ),
            AmbientStem.entries.map { it.name },
        )
        assertEquals(
            listOf("DEEP_WORK", "RED_EYE_FLIGHT", "ZEN_GARDEN", "NIGHT_CODING", "SILENT"),
            AmbientPreset.entries.map { it.name },
        )
    }

    @Test
    fun curatedPresetsAreCompleteValidAndDistinct() {
        val presets = AmbientPreset.entries.map(AmbientSoundscapePresets::preset)

        assertEquals(5, presets.size)
        presets.forEach { preset ->
            assertTrue(preset.name.isNotBlank())
            assertEquals(AmbientStem.entries.toSet(), preset.stems.map { it.stem }.toSet())
            assertEquals(AmbientStem.entries.size, preset.stems.size)
            preset.stems.forEach { setting ->
                assertTrue(setting.gain in 0f..1f)
                assertTrue(setting.azimuthDeg in -180f..180f)
                assertTrue(setting.elevationDeg in -90f..90f)
            }
        }

        // SILENT has no audible stems.
        AmbientStem.entries.forEach { stem ->
            assertEquals(0f, presetGain(AmbientPreset.SILENT, stem), 0f)
        }

        // Each non-silent scene has a distinct, non-empty mix.
        val activeMixes = AmbientPreset.entries
            .filter { it != AmbientPreset.SILENT }
            .associateWith { id -> AmbientStem.entries.map { presetGain(id, it) } }
        activeMixes.forEach { (id, gains) ->
            assertTrue("$id should have at least one audible stem", gains.any { it > 0f })
        }
        assertEquals(4, activeMixes.values.toSet().size)

        // Travel preset leans on cabin hum; focus preset leans on brown noise.
        assertEquals(0.34f, presetGain(AmbientPreset.RED_EYE_FLIGHT, AmbientStem.CABIN_HUM), 0f)
        assertEquals(0.32f, presetGain(AmbientPreset.DEEP_WORK, AmbientStem.BROWN_NOISE), 0f)
        assertTrue(presetGain(AmbientPreset.ZEN_GARDEN, AmbientStem.OCEAN_SURF) > 0f)
        assertTrue(presetGain(AmbientPreset.NIGHT_CODING, AmbientStem.LOFI_LIBRARY) > 0f)
        // Cabin hum is absent outside the travel scene.
        assertEquals(0f, presetGain(AmbientPreset.DEEP_WORK, AmbientStem.CABIN_HUM), 0f)
        assertEquals(0f, presetGain(AmbientPreset.ZEN_GARDEN, AmbientStem.CABIN_HUM), 0f)
    }

    @Test
    fun presetLookupRejectsNothingAndReturnsSilentDefaultsForMissingStem() {
        val setting = AmbientSoundscapePresets.settingFor(
            AmbientPreset.DEEP_WORK,
            AmbientStem.OCEAN_SURF,
        )
        assertEquals(AmbientStem.OCEAN_SURF, setting.stem)
        assertEquals(0f, setting.gain, 0f)
        assertEquals(0f, setting.azimuthDeg, 0f)
        assertEquals(0f, setting.elevationDeg, 0f)
    }

    // ── Initial state & preset application ──────────────────────────────────

    @Test
    fun defaultsToSilentWithUnityDucking() {
        val mixer = AmbientSoundscapeMixer()

        assertEquals(AmbientPreset.SILENT, mixer.currentPreset)
        assertEquals(1f, mixer.duckingGain, 0f)
        assertFalse(mixer.voiceSpeaking)
        assertFalse(mixer.isFading)
        assertEquals(800, mixer.crossfadeMs)
        assertEquals(CrossfadeCurve.EQUAL_POWER, mixer.crossfadeCurve)
        assertEquals(-12f, mixer.duckTargetDb, 0f)

        mixer.snapshot().forEach { state ->
            assertEquals(0f, state.currentGain, 0f)
            assertEquals(0f, state.targetGain, 0f)
            assertEquals(0f, state.leftGain, 0f)
            assertEquals(0f, state.rightGain, 0f)
            assertFalse(state.isFading)
        }
    }

    @Test
    fun nullInitialPresetStartsSilentAndCustom() {
        val mixer = AmbientSoundscapeMixer(initialPreset = null)
        assertNull(mixer.currentPreset)
        AmbientStem.entries.forEach { stem ->
            assertEquals(0f, mixer.currentGain(stem), 0f)
            assertEquals(0f, mixer.targetGain(stem), 0f)
        }
    }

    @Test
    fun applyPresetSnapsTargetsAzimuthsAndElevationWhenFadeIsZero() {
        val mixer = AmbientSoundscapeMixer(AmbientPreset.SILENT)
        mixer.applyPreset(AmbientPreset.DEEP_WORK, fadeMs = 0)

        assertEquals(AmbientPreset.DEEP_WORK, mixer.currentPreset)
        assertFalse(mixer.isFading)
        AmbientStem.entries.forEach { stem ->
            val setting = AmbientSoundscapePresets.settingFor(AmbientPreset.DEEP_WORK, stem)
            assertEquals(setting.gain, mixer.targetGain(stem), 0f)
            assertEquals(setting.gain, mixer.currentGain(stem), 0f)
            assertEquals(setting.azimuthDeg, mixer.azimuthDeg(stem), 0f)
            assertEquals(setting.elevationDeg, mixer.elevationDeg(stem), 0f)
        }
        assertEquals(0.32f, mixer.currentGain(AmbientStem.BROWN_NOISE), 0f)
        assertEquals(-38f, mixer.azimuthDeg(AmbientStem.RAIN_WINDOW), 0f)
        assertEquals(18f, mixer.elevationDeg(AmbientStem.OBSIDIAN_DRONE), 0f)
    }

    @Test
    fun switchingPresetsUpdatesTargetsAndPositions() {
        val mixer = AmbientSoundscapeMixer(AmbientPreset.DEEP_WORK)
        mixer.applyPreset(AmbientPreset.RED_EYE_FLIGHT, fadeMs = 0)

        assertEquals(AmbientPreset.RED_EYE_FLIGHT, mixer.currentPreset)
        assertEquals(0.34f, mixer.currentGain(AmbientStem.CABIN_HUM), 0f)
        assertEquals(0f, mixer.currentGain(AmbientStem.OCEAN_SURF), 0f)
        // Positions come from the newly applied scene.
        assertEquals(45f, mixer.azimuthDeg(AmbientStem.RAIN_WINDOW), 0f)
        assertEquals(12f, mixer.elevationDeg(AmbientStem.OBSIDIAN_DRONE), 0f)
        // Stems absent from the new preset are re-centered at zero elevation.
        assertEquals(0f, mixer.azimuthDeg(AmbientStem.OCEAN_SURF), 1e-4f)
        assertEquals(0f, mixer.elevationDeg(AmbientStem.OCEAN_SURF), 0f)
    }

    // ── Crossfades ──────────────────────────────────────────────────────────

    @Test
    fun linearCrossfadeIsHalfwayAtMidpointAndSettlesExactly() {
        val mixer = AmbientSoundscapeMixer(
            initialPreset = AmbientPreset.SILENT,
            crossfadeCurve = CrossfadeCurve.LINEAR,
            crossfadeMs = 1_000,
        )
        mixer.applyPreset(AmbientPreset.DEEP_WORK)

        assertTrue(mixer.isFading)
        assertEquals(0f, mixer.currentGain(AmbientStem.BROWN_NOISE), 0f)
        assertEquals(0.32f, mixer.targetGain(AmbientStem.BROWN_NOISE), 0f)

        mixer.tick(500L)
        AmbientStem.entries.forEach { stem ->
            assertEquals(mixer.targetGain(stem) * 0.5f, mixer.currentGain(stem), 1e-4f)
        }
        assertTrue(mixer.isFading)

        mixer.tick(500L)
        AmbientStem.entries.forEach { stem ->
            assertEquals(mixer.targetGain(stem), mixer.currentGain(stem), 0f)
        }
        assertFalse(mixer.isFading)

        // Advancing past completion is harmless.
        mixer.tick(10_000L)
        assertEquals(0.32f, mixer.currentGain(AmbientStem.BROWN_NOISE), 0f)
    }

    @Test
    fun equalPowerCrossfadeRisesByRootTwoOverTwoAtMidpoint() {
        val mixer = AmbientSoundscapeMixer(
            initialPreset = AmbientPreset.SILENT,
            crossfadeCurve = CrossfadeCurve.EQUAL_POWER,
            crossfadeMs = 1_000,
        )
        mixer.applyPreset(AmbientPreset.DEEP_WORK)

        mixer.tick(500f)
        AmbientStem.entries.forEach { stem ->
            assertEquals(
                mixer.targetGain(stem) * sqrtHalf,
                mixer.currentGain(stem),
                1e-4f,
            )
        }
        // Quarter point: sqrt(0.25) = 0.5.
        val quarterMixer = AmbientSoundscapeMixer(
            initialPreset = AmbientPreset.SILENT,
            crossfadeCurve = CrossfadeCurve.EQUAL_POWER,
            crossfadeMs = 1_000,
        )
        quarterMixer.applyPreset(AmbientPreset.DEEP_WORK)
        quarterMixer.tick(250f)
        assertEquals(
            quarterMixer.targetGain(AmbientStem.BROWN_NOISE) * 0.5f,
            quarterMixer.currentGain(AmbientStem.BROWN_NOISE),
            1e-4f,
        )

        mixer.tick(500f)
        AmbientStem.entries.forEach { stem ->
            assertEquals(mixer.targetGain(stem), mixer.currentGain(stem), 0f)
        }
        assertFalse(mixer.isFading)
    }

    @Test
    fun equalPowerCrossfadeBetweenStemsConservesSummedPower() {
        val custom = AmbientSoundscapePreset(
            name = "Ocean to Rain",
            stems = listOf(
                AmbientStemSetting(AmbientStem.OCEAN_SURF, gain = 0f, azimuthDeg = -30f),
                AmbientStemSetting(AmbientStem.RAIN_WINDOW, gain = 1f, azimuthDeg = 30f),
            ),
            crossfadeMs = 1_000,
            curve = CrossfadeCurve.EQUAL_POWER,
        )
        val mixer = AmbientSoundscapeMixer(
            initialPreset = null,
            crossfadeCurve = CrossfadeCurve.EQUAL_POWER,
        )
        mixer.setStemGain(AmbientStem.OCEAN_SURF, 1f, fadeMs = 0)
        mixer.setStemGain(AmbientStem.RAIN_WINDOW, 0f, fadeMs = 0)
        mixer.applyPreset(custom)

        mixer.tick(500f)
        val ocean = mixer.currentGain(AmbientStem.OCEAN_SURF)
        val rain = mixer.currentGain(AmbientStem.RAIN_WINDOW)
        assertClose(sqrtHalf, ocean)
        assertClose(sqrtHalf, rain)
        assertClose(1f, ocean * ocean + rain * rain)

        mixer.tick(500f)
        assertEquals(0f, mixer.currentGain(AmbientStem.OCEAN_SURF), 0f)
        assertEquals(1f, mixer.currentGain(AmbientStem.RAIN_WINDOW), 0f)
    }

    @Test
    fun linearCrossfadeDoesNotConservePowerAtMidpoint() {
        val custom = AmbientSoundscapePreset(
            name = "Linear Swap",
            stems = listOf(
                AmbientStemSetting(AmbientStem.OCEAN_SURF, gain = 0f),
                AmbientStemSetting(AmbientStem.RAIN_WINDOW, gain = 1f),
            ),
            crossfadeMs = 1_000,
            curve = CrossfadeCurve.LINEAR,
        )
        val mixer = AmbientSoundscapeMixer(initialPreset = null)
        mixer.setStemGain(AmbientStem.OCEAN_SURF, 1f, fadeMs = 0)
        mixer.applyPreset(custom)

        mixer.tick(500f)
        val ocean = mixer.currentGain(AmbientStem.OCEAN_SURF)
        val rain = mixer.currentGain(AmbientStem.RAIN_WINDOW)
        assertEquals(0.5f, ocean, 1e-4f)
        assertEquals(0.5f, rain, 1e-4f)
        assertEquals(0.5f, ocean * ocean + rain * rain, 1e-4f)
    }

    @Test
    fun tickIgnoresNonPositiveAndNonFiniteDeltas() {
        val mixer = AmbientSoundscapeMixer(
            initialPreset = AmbientPreset.SILENT,
            crossfadeCurve = CrossfadeCurve.LINEAR,
            crossfadeMs = 1_000,
        )
        mixer.applyPreset(AmbientPreset.DEEP_WORK)

        mixer.tick(0L)
        mixer.tick(-250L)
        mixer.tick(0f)
        mixer.tick(-5f)
        mixer.tick(Float.NaN)
        mixer.tick(Float.POSITIVE_INFINITY)
        mixer.tick(Float.NEGATIVE_INFINITY)

        AmbientStem.entries.forEach { stem ->
            assertEquals(0f, mixer.currentGain(stem), 0f)
        }
        assertTrue(mixer.isFading)

        mixer.tick(500f)
        assertEquals(0.16f, mixer.currentGain(AmbientStem.BROWN_NOISE), 1e-4f)
    }

    @Test
    fun retargetingMidFadeStartsFromCurrentGainWithoutJump() {
        val mixer = AmbientSoundscapeMixer(
            initialPreset = null,
            crossfadeCurve = CrossfadeCurve.LINEAR,
            crossfadeMs = 1_000,
        )
        mixer.setStemGain(AmbientStem.BROWN_NOISE, 1f, fadeMs = 1_000)
        mixer.tick(500f)
        assertEquals(0.5f, mixer.currentGain(AmbientStem.BROWN_NOISE), 1e-4f)

        mixer.setStemGain(AmbientStem.BROWN_NOISE, 0f, fadeMs = 1_000)
        assertEquals(0.5f, mixer.currentGain(AmbientStem.BROWN_NOISE), 0f)
        assertEquals(0f, mixer.targetGain(AmbientStem.BROWN_NOISE), 0f)

        mixer.tick(250f)
        assertEquals(0.375f, mixer.currentGain(AmbientStem.BROWN_NOISE), 1e-4f)
        mixer.tick(750f)
        assertEquals(0f, mixer.currentGain(AmbientStem.BROWN_NOISE), 0f)
        assertFalse(mixer.isFading)
    }

    @Test
    fun presetSilentFadesEverythingOut() {
        val mixer = AmbientSoundscapeMixer(
            initialPreset = AmbientPreset.DEEP_WORK,
            crossfadeCurve = CrossfadeCurve.LINEAR,
            crossfadeMs = 1_000,
        )
        mixer.applyPreset(AmbientPreset.SILENT)

        mixer.tick(500f)
        assertEquals(0.16f, mixer.currentGain(AmbientStem.BROWN_NOISE), 1e-4f)
        mixer.tick(500f)
        assertEquals(AmbientPreset.SILENT, mixer.currentPreset)
        mixer.snapshot().forEach { state ->
            assertEquals(0f, state.currentGain, 0f)
            assertEquals(0f, state.leftGain, 0f)
            assertEquals(0f, state.rightGain, 0f)
        }
    }

    @Test
    fun applyPresetWithExplicitFadeDurationOverridesDefault() {
        val mixer = AmbientSoundscapeMixer(AmbientPreset.SILENT)
        mixer.applyPreset(AmbientPreset.ZEN_GARDEN, fadeMs = 2_000)

        mixer.tick(1_000f)
        assertClose(
            AmbientSoundscapePresets.settingFor(AmbientPreset.ZEN_GARDEN, AmbientStem.OCEAN_SURF)
                .gain * sqrtHalf,
            mixer.currentGain(AmbientStem.OCEAN_SURF),
        )
        mixer.tick(1_000f)
        assertFalse(mixer.isFading)
    }

    // ── Stem gain & position editing ────────────────────────────────────────

    @Test
    fun setStemGainClampsValuesAndMarksPresetCustom() {
        val mixer = AmbientSoundscapeMixer(AmbientPreset.DEEP_WORK)

        mixer.setStemGain(AmbientStem.BROWN_NOISE, 2.5f, fadeMs = 0)
        assertEquals(1f, mixer.targetGain(AmbientStem.BROWN_NOISE), 0f)
        assertEquals(1f, mixer.currentGain(AmbientStem.BROWN_NOISE), 0f)
        assertNull(mixer.currentPreset)

        mixer.setStemGain(AmbientStem.RAIN_WINDOW, -0.4f, fadeMs = 0)
        assertEquals(0f, mixer.targetGain(AmbientStem.RAIN_WINDOW), 0f)

        mixer.setStemGain(AmbientStem.LOFI_LIBRARY, Float.NaN, fadeMs = 0)
        assertEquals(0f, mixer.targetGain(AmbientStem.LOFI_LIBRARY), 0f)

        mixer.setStemGain(AmbientStem.OCEAN_SURF, Float.POSITIVE_INFINITY, fadeMs = 0)
        assertEquals(0f, mixer.targetGain(AmbientStem.OCEAN_SURF), 0f)

        mixer.setStemGain(AmbientStem.OBSIDIAN_DRONE, 0.65f, fadeMs = 0)
        assertEquals(0.65f, mixer.targetGain(AmbientStem.OBSIDIAN_DRONE), 0f)
        assertNull(mixer.currentPreset)
    }

    @Test
    fun setStemGainFadesSmoothlyByDefault() {
        val mixer = AmbientSoundscapeMixer(
            initialPreset = null,
            crossfadeCurve = CrossfadeCurve.LINEAR,
            crossfadeMs = 400,
        )
        mixer.setStemGain(AmbientStem.OCEAN_SURF, 0.8f)

        assertEquals(0f, mixer.currentGain(AmbientStem.OCEAN_SURF), 0f)
        assertEquals(0.8f, mixer.targetGain(AmbientStem.OCEAN_SURF), 0f)
        assertTrue(mixer.isFading)

        mixer.tick(200f)
        assertEquals(0.4f, mixer.currentGain(AmbientStem.OCEAN_SURF), 1e-4f)
        mixer.tick(200f)
        assertEquals(0.8f, mixer.currentGain(AmbientStem.OCEAN_SURF), 0f)
        assertFalse(mixer.isFading)
    }

    @Test
    fun azimuthIsNormalizedAndElevationIsClamped() {
        val mixer = AmbientSoundscapeMixer(initialPreset = null)

        mixer.setStemAzimuth(AmbientStem.RAIN_WINDOW, 190f)
        assertEquals(-170f, mixer.azimuthDeg(AmbientStem.RAIN_WINDOW), 1e-4f)

        mixer.setStemAzimuth(AmbientStem.RAIN_WINDOW, -190f)
        assertEquals(170f, mixer.azimuthDeg(AmbientStem.RAIN_WINDOW), 1e-4f)

        mixer.setStemAzimuth(AmbientStem.RAIN_WINDOW, 540f)
        assertEquals(180f, mixer.azimuthDeg(AmbientStem.RAIN_WINDOW), 1e-4f)

        mixer.setStemAzimuth(AmbientStem.RAIN_WINDOW, 720f)
        assertEquals(0f, mixer.azimuthDeg(AmbientStem.RAIN_WINDOW), 1e-4f)

        mixer.setStemAzimuth(AmbientStem.RAIN_WINDOW, Float.NaN)
        assertEquals(0f, mixer.azimuthDeg(AmbientStem.RAIN_WINDOW), 0f)

        mixer.setStemAzimuth(AmbientStem.RAIN_WINDOW, Float.POSITIVE_INFINITY)
        assertEquals(0f, mixer.azimuthDeg(AmbientStem.RAIN_WINDOW), 0f)

        mixer.setStemElevation(AmbientStem.RAIN_WINDOW, 120f)
        assertEquals(90f, mixer.elevationDeg(AmbientStem.RAIN_WINDOW), 0f)

        mixer.setStemElevation(AmbientStem.RAIN_WINDOW, -200f)
        assertEquals(-90f, mixer.elevationDeg(AmbientStem.RAIN_WINDOW), 0f)

        mixer.setStemElevation(AmbientStem.RAIN_WINDOW, Float.NaN)
        assertEquals(0f, mixer.elevationDeg(AmbientStem.RAIN_WINDOW), 0f)

        mixer.setStemPosition(AmbientStem.RAIN_WINDOW, 405f, 45f)
        assertEquals(45f, mixer.azimuthDeg(AmbientStem.RAIN_WINDOW), 1e-4f)
        assertEquals(45f, mixer.elevationDeg(AmbientStem.RAIN_WINDOW), 0f)
    }

    @Test
    fun manualPositionEditMarksPresetCustom() {
        val mixer = AmbientSoundscapeMixer(AmbientPreset.DEEP_WORK)
        mixer.setStemAzimuth(AmbientStem.BROWN_NOISE, 15f)
        assertNull(mixer.currentPreset)

        mixer.applyPreset(AmbientPreset.DEEP_WORK, fadeMs = 0)
        assertEquals(AmbientPreset.DEEP_WORK, mixer.currentPreset)
        mixer.setStemElevation(AmbientStem.BROWN_NOISE, 30f)
        assertNull(mixer.currentPreset)
    }

    // ── 3D spatial panning ──────────────────────────────────────────────────

    @Test
    fun spatialPanningPlacesStemsAtLeftRightCenterAndRear() {
        val mixer = AmbientSoundscapeMixer(initialPreset = null)
        mixer.setStemGain(AmbientStem.BROWN_NOISE, 0.8f, fadeMs = 0)

        mixer.setStemPosition(AmbientStem.BROWN_NOISE, -90f)
        var out = mixer.output(AmbientStem.BROWN_NOISE)
        assertClose(0.8f, out.leftGain)
        assertClose(0f, out.rightGain)

        mixer.setStemPosition(AmbientStem.BROWN_NOISE, 90f)
        out = mixer.output(AmbientStem.BROWN_NOISE)
        assertClose(0f, out.leftGain)
        assertClose(0.8f, out.rightGain)

        mixer.setStemPosition(AmbientStem.BROWN_NOISE, 0f)
        out = mixer.output(AmbientStem.BROWN_NOISE)
        assertClose(0.8f * sqrtHalf, out.leftGain)
        assertClose(0.8f * sqrtHalf, out.rightGain)

        // Rear sources collapse to a centered constant-power pan.
        mixer.setStemPosition(AmbientStem.BROWN_NOISE, 180f)
        out = mixer.output(AmbientStem.BROWN_NOISE)
        assertClose(0.8f * sqrtHalf, out.leftGain)
        assertClose(0.8f * sqrtHalf, out.rightGain)

        mixer.setStemPosition(AmbientStem.BROWN_NOISE, 45f)
        out = mixer.output(AmbientStem.BROWN_NOISE)
        assertTrue(out.rightGain > out.leftGain)
        assertClose(0.8f * 0.8f, out.leftGain * out.leftGain + out.rightGain * out.rightGain)
    }

    @Test
    fun elevationProjectsIntoPanAndPreservesPower() {
        val mixer = AmbientSoundscapeMixer(initialPreset = null)
        mixer.setStemGain(AmbientStem.OCEAN_SURF, 0.6f, fadeMs = 0)

        // Directly to the right.
        mixer.setStemPosition(AmbientStem.OCEAN_SURF, 90f, 0f)
        var out = mixer.output(AmbientStem.OCEAN_SURF)
        assertClose(0f, out.leftGain)
        assertClose(0.6f, out.rightGain)

        // Overhead: horizontal pan collapses to center even at azimuth +90.
        mixer.setStemPosition(AmbientStem.OCEAN_SURF, 90f, 90f)
        out = mixer.output(AmbientStem.OCEAN_SURF)
        assertClose(0.6f * sqrtHalf, out.leftGain)
        assertClose(0.6f * sqrtHalf, out.rightGain)

        // 60 degrees up at azimuth +90: pan = cos(60) = 0.5.
        mixer.setStemPosition(AmbientStem.OCEAN_SURF, 90f, 60f)
        out = mixer.output(AmbientStem.OCEAN_SURF)
        val angle = (0.5f + 1f) * (Math.PI.toFloat() / 4f)
        assertClose((0.6f * kotlin.math.cos(angle)), out.leftGain)
        assertClose((0.6f * kotlin.math.sin(angle)), out.rightGain)
        assertClose(0.36f, out.leftGain * out.leftGain + out.rightGain * out.rightGain)
        assertTrue(out.rightGain > out.leftGain)
    }

    @Test
    fun snapshotMatchesOutputForAndKeepsStemOrder() {
        val mixer = AmbientSoundscapeMixer(AmbientPreset.NIGHT_CODING)
        val snapshot = mixer.snapshot()

        assertEquals(AmbientStem.entries, snapshot.map { it.stem })
        snapshot.forEach { state ->
            assertEquals(mixer.outputFor(state.stem), state)
            assertEquals(mixer.currentGain(state.stem), state.currentGain, 0f)
            assertEquals(mixer.targetGain(state.stem), state.targetGain, 0f)
        }
    }

    // ── NeuTTS voice ducking ────────────────────────────────────────────────

    @Test
    fun voiceDuckingSmoothlyAttenuatesByTwelveDecibelsThenReleases() {
        val mixer = AmbientSoundscapeMixer(
            initialPreset = null,
            crossfadeCurve = CrossfadeCurve.LINEAR,
        )
        mixer.setStemGain(AmbientStem.BROWN_NOISE, 1f, fadeMs = 0)
        mixer.setStemPosition(AmbientStem.BROWN_NOISE, -90f)

        assertEquals(1f, mixer.duckingGain, 0f)
        mixer.setVoiceSpeaking(true)
        assertTrue(mixer.voiceSpeaking)

        // Instantaneous query before ticking remains untouched.
        assertEquals(1f, mixer.duckingGain, 0f)

        mixer.tick(1f)
        val afterFirstTick = mixer.duckingGain
        assertTrue(afterFirstTick < 1f)
        assertTrue(afterFirstTick > duckLinear)

        mixer.tick(20f)
        val afterMore = mixer.duckingGain
        assertTrue(afterMore < afterFirstTick)
        assertTrue(afterMore > duckLinear)

        mixer.tick(10_000f)
        assertClose(duckLinear, mixer.duckingGain, 1e-4f)
        assertClose(-12f, AmbientSoundscapeMixer.linearToDb(mixer.duckingGain), 1e-3f)

        // Stem's pre-duck gain is unchanged, but rendered output is scaled.
        val ducked = mixer.output(AmbientStem.BROWN_NOISE)
        assertEquals(1f, ducked.currentGain, 0f)
        assertClose(duckLinear, ducked.leftGain, 1e-4f)
        assertClose(0f, ducked.rightGain, 1e-4f)
        assertClose(duckLinear * duckLinear, ducked.leftGain * ducked.leftGain)

        // Release eases back to unity.
        mixer.setVoiceSpeaking(false)
        assertFalse(mixer.voiceSpeaking)
        mixer.tick(1f)
        val releasing = mixer.duckingGain
        assertTrue(releasing > duckLinear)
        assertTrue(releasing < 1f)

        mixer.tick(10_000f)
        assertClose(1f, mixer.duckingGain, 1e-4f)
        val restored = mixer.output(AmbientStem.BROWN_NOISE)
        assertClose(1f, restored.leftGain, 1e-4f)
    }

    @Test
    fun duckingAttackAndReleaseReachNinetyPercentAtConfiguredDurations() {
        val mixer = AmbientSoundscapeMixer(
            initialPreset = null,
            duckAttackMs = 80,
            duckReleaseMs = 420,
        )
        mixer.setVoiceSpeaking(true)
        mixer.tick(80f)
        val expectedAttack = 1f + (duckLinear - 1f) * 0.9f
        assertClose(expectedAttack, mixer.duckingGain, 1e-3f)

        mixer.tick(10_000f)
        mixer.setVoiceSpeaking(false)
        mixer.tick(420f)
        val expectedRelease = duckLinear + (1f - duckLinear) * 0.9f
        assertClose(expectedRelease, mixer.duckingGain, 1e-3f)
    }

    @Test
    fun zeroAttackAndReleaseDuckImmediately() {
        val mixer = AmbientSoundscapeMixer(
            initialPreset = null,
            duckAttackMs = 0,
            duckReleaseMs = 0,
        )
        mixer.setVoiceSpeaking(true)
        mixer.tick(1f)
        assertClose(duckLinear, mixer.duckingGain, 1e-4f)

        mixer.setVoiceSpeaking(false)
        mixer.tick(1f)
        assertClose(1f, mixer.duckingGain, 1e-4f)
    }

    @Test
    fun setVoiceActiveAliasDrivesDucking() {
        val mixer = AmbientSoundscapeMixer(AmbientPreset.DEEP_WORK)
        mixer.setVoiceActive(true)
        mixer.tick(10_000f)
        assertClose(duckLinear, mixer.duckingGain, 1e-4f)
        mixer.setVoiceActive(false)
        mixer.tick(10_000f)
        assertClose(1f, mixer.duckingGain, 1e-4f)
    }

    @Test
    fun duckingCombinesWithCrossfadeAndPanning() {
        val mixer = AmbientSoundscapeMixer(
            initialPreset = AmbientPreset.SILENT,
            crossfadeCurve = CrossfadeCurve.LINEAR,
            crossfadeMs = 1_000,
        )
        mixer.setVoiceSpeaking(true)
        mixer.tick(10_000f)
        assertClose(duckLinear, mixer.duckingGain, 1e-4f)

        mixer.applyPreset(AmbientPreset.DEEP_WORK)
        mixer.tick(500f)

        val state = mixer.output(AmbientStem.BROWN_NOISE)
        assertClose(0.32f * 0.5f, state.currentGain, 1e-4f)
        val mono = 0.32f * 0.5f * duckLinear
        assertClose(mono * sqrtHalf, state.leftGain, 1e-4f)
        assertClose(mono * sqrtHalf, state.rightGain, 1e-4f)
        assertClose(mono * mono, state.leftGain * state.leftGain + state.rightGain * state.rightGain)
    }

    @Test
    fun customDuckTargetIsClampedAndUsed() {
        assertClose(-12f, AmbientSoundscapeMixer(duckTargetDb = Float.NaN).duckTargetDb, 0f)
        assertClose(-60f, AmbientSoundscapeMixer(duckTargetDb = -200f).duckTargetDb)
        assertClose(0f, AmbientSoundscapeMixer(duckTargetDb = 12f).duckTargetDb, 0f)

        val soft = AmbientSoundscapeMixer(
            initialPreset = null,
            duckTargetDb = -6f,
        )
        soft.setVoiceSpeaking(true)
        soft.tick(10_000f)
        assertClose(10f.pow(-6f / 20f), soft.duckingGain, 1e-4f)
    }

    // ── JSON preset persistence ─────────────────────────────────────────────

    @Test
    fun jsonRoundTripPersistsTargetsPositionsAndSettings() {
        val mixer = AmbientSoundscapeMixer(AmbientPreset.DEEP_WORK)
        mixer.applyPreset(AmbientPreset.RED_EYE_FLIGHT, fadeMs = 0)
        mixer.setStemGain(AmbientStem.OCEAN_SURF, 0.55f, fadeMs = 0)
        mixer.setStemPosition(AmbientStem.OCEAN_SURF, 135f, -20f)
        mixer.setStemGain(AmbientStem.LOFI_LIBRARY, 0.22f, fadeMs = 0)
        mixer.setStemAzimuth(AmbientStem.LOFI_LIBRARY, -15f)

        val json = mixer.exportPresetJson("  Travel Custom  ")
        val parsed = AmbientSoundscapeMixer.presetFromJson(json)

        assertEquals("Travel Custom", parsed.name)
        assertEquals(6, parsed.stems.size)
        assertEquals(mixer.crossfadeMs, parsed.crossfadeMs)
        assertEquals(mixer.crossfadeCurve, parsed.curve)
        assertEquals(mixer.duckTargetDb, parsed.duckTargetDb, 0f)
        AmbientStem.entries.forEach { stem ->
            val setting = parsed.stems.first { it.stem == stem }
            assertEquals(mixer.targetGain(stem), setting.gain, 0f)
            assertEquals(mixer.azimuthDeg(stem), setting.azimuthDeg, 0f)
            assertEquals(mixer.elevationDeg(stem), setting.elevationDeg, 0f)
        }
        assertEquals(0.55f, parsed.stems.first { it.stem == AmbientStem.OCEAN_SURF }.gain, 0f)
        assertEquals(135f, parsed.stems.first { it.stem == AmbientStem.OCEAN_SURF }.azimuthDeg, 0f)
        assertEquals(-20f, parsed.stems.first { it.stem == AmbientStem.OCEAN_SURF }.elevationDeg, 0f)

        // Restore onto a fresh mixer.
        val restored = AmbientSoundscapeMixer(AmbientPreset.NIGHT_CODING)
        val imported = restored.importPresetJson(json, apply = true, fadeMs = 0)
        assertEquals(parsed, imported)
        assertNull(restored.currentPreset)
        AmbientStem.entries.forEach { stem ->
            val setting = parsed.stems.first { it.stem == stem }
            assertEquals(setting.gain, restored.targetGain(stem), 0f)
            assertEquals(setting.gain, restored.currentGain(stem), 0f)
            assertEquals(setting.azimuthDeg, restored.azimuthDeg(stem), 0f)
            assertEquals(setting.elevationDeg, restored.elevationDeg(stem), 0f)
        }
        assertEquals(0.22f, restored.currentGain(AmbientStem.LOFI_LIBRARY), 0f)
        assertEquals(-15f, restored.azimuthDeg(AmbientStem.LOFI_LIBRARY), 0f)
    }

    @Test
    fun exportPresetUsesCurrentTargetDuringFadeAndDefaultsName() {
        val mixer = AmbientSoundscapeMixer(
            initialPreset = AmbientPreset.SILENT,
            crossfadeCurve = CrossfadeCurve.LINEAR,
            crossfadeMs = 1_000,
        )
        mixer.applyPreset(AmbientPreset.DEEP_WORK)

        val snapshot = mixer.currentPresetSnapshot()
        assertEquals("Deep Work", snapshot.name)
        assertEquals(0.32f, snapshot.stems.first { it.stem == AmbientStem.BROWN_NOISE }.gain, 0f)
        assertEquals(CrossfadeCurve.LINEAR, snapshot.curve)

        // Even mid-fade the exported preset describes the destination mix.
        mixer.tick(250f)
        val midFade = mixer.currentPresetSnapshot("Mid")
        assertEquals("Mid", midFade.name)
        assertEquals(0.32f, midFade.stems.first { it.stem == AmbientStem.BROWN_NOISE }.gain, 0f)

        val json = mixer.exportPresetJson()
        val parsed = AmbientSoundscapeMixer.presetFromJson(json)
        assertEquals("Deep Work", parsed.name)
        assertTrue(json.contains("RAIN_WINDOW"))
        assertFalse(json.contains("DEEP_WORK"))
    }

    @Test
    fun exportJsonStartsAsCustomWhenNoPresetApplied() {
        val mixer = AmbientSoundscapeMixer(initialPreset = null)
        val parsed = AmbientSoundscapeMixer.presetFromJson(mixer.exportPresetJson())
        assertEquals(AmbientSoundscapeMixer.DEFAULT_PRESET_NAME, parsed.name)
        assertTrue(parsed.stems.all { it.gain == 0f })
    }

    @Test
    fun importWithoutApplyParsesOnlyAndLeavesMixerStateUntouched() {
        val source = AmbientSoundscapeMixer(AmbientPreset.ZEN_GARDEN)
        val json = source.exportPresetJson("Garden Copy")

        val target = AmbientSoundscapeMixer(AmbientPreset.DEEP_WORK)
        val parsed = target.importPresetJson(json, apply = false)

        assertEquals("Garden Copy", parsed.name)
        assertEquals(AmbientPreset.DEEP_WORK, target.currentPreset)
        assertEquals(
            AmbientSoundscapePresets.settingFor(AmbientPreset.DEEP_WORK, AmbientStem.BROWN_NOISE).gain,
            target.targetGain(AmbientStem.BROWN_NOISE),
            0f,
        )
    }

    @Test
    fun importPresetAppliesCrossfadeWhenRequested() {
        val source = AmbientSoundscapeMixer(AmbientPreset.ZEN_GARDEN)
        val json = source.exportPresetJson("Garden Copy")

        val target = AmbientSoundscapeMixer(
            initialPreset = AmbientPreset.SILENT,
            crossfadeCurve = CrossfadeCurve.LINEAR,
        )
        target.importPresetJson(json, apply = true)

        // Preset's default curve/duration are adopted; fade starts at 800 ms.
        assertEquals(CrossfadeCurve.EQUAL_POWER, target.crossfadeCurve)
        assertEquals(AmbientSoundscapeMixer.DEFAULT_CROSSFADE_MS, target.crossfadeMs)
        assertTrue(target.isFading)
        assertEquals(0f, target.currentGain(AmbientStem.OCEAN_SURF), 0f)

        target.tick(400f)
        assertClose(0.38f * sqrtHalf, target.currentGain(AmbientStem.OCEAN_SURF), 1e-4f)
        target.tick(400f)
        assertClose(0.38f, target.currentGain(AmbientStem.OCEAN_SURF), 1e-4f)
    }

    @Test
    fun jsonParsingSanitizesOutOfRangeValuesAndIgnoresUnknownKeys() {
        val raw = """
            {
              "name": "  Wild Mix  ",
              "unknownField": 42,
              "crossfadeMs": 999999,
              "duckTargetDb": -200.0,
              "curve": "LINEAR",
              "stems": [
                {"stem": "RAIN_WINDOW", "gain": 2.5, "azimuthDeg": 270.0, "elevationDeg": 200.0},
                {"stem": "BROWN_NOISE", "gain": -1.0, "azimuthDeg": -270.0, "elevationDeg": -200.0}
              ]
            }
        """.trimIndent()

        val preset = AmbientSoundscapeMixer.presetFromJson(raw)

        assertEquals("Wild Mix", preset.name)
        assertEquals(AmbientSoundscapeMixer.MAX_CROSSFADE_MS, preset.crossfadeMs)
        assertEquals(AmbientSoundscapeMixer.MIN_DUCK_TARGET_DB, preset.duckTargetDb, 0f)
        assertEquals(CrossfadeCurve.LINEAR, preset.curve)

        val rain = preset.stems.first { it.stem == AmbientStem.RAIN_WINDOW }
        assertEquals(1f, rain.gain, 0f)
        assertEquals(-90f, rain.azimuthDeg, 1e-4f)
        assertEquals(90f, rain.elevationDeg, 0f)

        val brown = preset.stems.first { it.stem == AmbientStem.BROWN_NOISE }
        assertEquals(0f, brown.gain, 0f)
        assertEquals(90f, brown.azimuthDeg, 1e-4f)
        assertEquals(-90f, brown.elevationDeg, 0f)
    }

    @Test
    fun jsonParsingRejectsMalformedBlankAndDuplicateStems() {
        assertThrows(IllegalArgumentException::class.java) {
            AmbientSoundscapeMixer.presetFromJson("{not valid json")
        }
        assertThrows(IllegalArgumentException::class.java) {
            AmbientSoundscapeMixer.presetFromJson("""{"name": "   ", "stems": []}""")
        }
        assertThrows(IllegalArgumentException::class.java) {
            AmbientSoundscapeMixer.presetFromJson(
                """
                {
                  "name": "Duplicate",
                  "stems": [
                    {"stem": "BROWN_NOISE", "gain": 0.5},
                    {"stem": "BROWN_NOISE", "gain": 0.2}
                  ]
                }
                """.trimIndent(),
            )
        }
    }

    @Test
    fun applyCustomPresetRejectsBlankNameAndDuplicateStems() {
        val mixer = AmbientSoundscapeMixer()
        val duplicate = AmbientSoundscapePreset(
            name = "Bad",
            stems = listOf(
                AmbientStemSetting(AmbientStem.RAIN_WINDOW, 0.2f),
                AmbientStemSetting(AmbientStem.RAIN_WINDOW, 0.4f),
            ),
        )
        assertThrows(IllegalArgumentException::class.java) {
            mixer.applyPreset(duplicate)
        }
        assertThrows(IllegalArgumentException::class.java) {
            mixer.applyPreset(AmbientSoundscapePreset(name = " ", stems = emptyList()))
        }
        // Rejected presets leave the mixer silent and intact.
        assertEquals(AmbientPreset.SILENT, mixer.currentPreset)
        assertEquals(0f, mixer.currentGain(AmbientStem.RAIN_WINDOW), 0f)
    }

    @Test
    fun applyCustomPresetFadesUnlistedStemsToSilenceAndAdoptsSettings() {
        val mixer = AmbientSoundscapeMixer(AmbientPreset.DEEP_WORK)
        val custom = AmbientSoundscapePreset(
            name = "Only Lofi",
            stems = listOf(AmbientStemSetting(AmbientStem.LOFI_LIBRARY, 0.5f, 20f, 10f)),
            crossfadeMs = 500,
            curve = CrossfadeCurve.LINEAR,
            duckTargetDb = -18f,
        )
        mixer.applyPreset(custom)

        assertEquals(CrossfadeCurve.LINEAR, mixer.crossfadeCurve)
        assertEquals(500, mixer.crossfadeMs)
        assertEquals(-18f, mixer.duckTargetDb, 0f)
        assertNull(mixer.currentPreset)

        mixer.tick(500f)
        assertEquals(0.5f, mixer.currentGain(AmbientStem.LOFI_LIBRARY), 0f)
        assertEquals(20f, mixer.azimuthDeg(AmbientStem.LOFI_LIBRARY), 0f)
        assertEquals(10f, mixer.elevationDeg(AmbientStem.LOFI_LIBRARY), 0f)
        AmbientStem.entries.filter { it != AmbientStem.LOFI_LIBRARY }.forEach { stem ->
            assertEquals(0f, mixer.currentGain(stem), 0f)
        }

        mixer.setVoiceSpeaking(true)
        mixer.tick(10_000f)
        assertClose(10f.pow(-18f / 20f), mixer.duckingGain, 1e-4f)
    }

    @Test
    fun presetToJsonAndFromJsonAreInverseHelpers() {
        val preset = AmbientSoundscapePresets.preset(AmbientPreset.NIGHT_CODING)
        val roundTripped = AmbientSoundscapeMixer.presetFromJson(
            AmbientSoundscapeMixer.presetToJson(preset),
        )
        assertEquals(preset, roundTripped)
        assertNotNull(roundTripped.stems.firstOrNull { it.stem == AmbientStem.LOFI_LIBRARY })
    }
}
