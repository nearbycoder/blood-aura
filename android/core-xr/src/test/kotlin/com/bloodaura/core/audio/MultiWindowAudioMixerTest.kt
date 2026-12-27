package com.bloodaura.core.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

class MultiWindowAudioMixerTest {

    private val sqrtHalf = 1f / sqrt(2f)
    private val duckTargetLinear = 10f.pow(-14f / 20f)

    private fun assertClose(expected: Float, actual: Float, tolerance: Float = 1e-4f) {
        assertTrue(
            "expected $expected but was $actual (tolerance $tolerance)",
            abs(expected - actual) <= tolerance,
        )
    }

    private fun settledMixer(
        vararg channels: WindowAudioChannel,
        active: Boolean = false,
    ): MultiWindowAudioMixer {
        val mixer = MultiWindowAudioMixer(channels.toList())
        if (active) {
            mixer.setVoiceActive(true)
            mixer.step(10_000L)
        }
        return mixer
    }

    private fun channel(
        id: String,
        baseGain: Float = 1f,
        muted: Boolean = false,
        solo: Boolean = false,
        isMedia: Boolean = true,
        isVoiceChat: Boolean = false,
        azimuthDeg: Float = 0f,
        distanceMeters: Float = 1.5f,
    ) = WindowAudioChannel(
        windowId = id,
        label = "Window $id",
        baseGain = baseGain,
        muted = muted,
        solo = solo,
        isMedia = isMedia,
        isVoiceChat = isVoiceChat,
        azimuthDeg = azimuthDeg,
        distanceMeters = distanceMeters,
    )

    // ── Channel management ──────────────────────────────────────────────────

    @Test
    fun channelsKeepInsertionOrderAndSupportUpdates() {
        val mixer = MultiWindowAudioMixer(listOf(channel("a"), channel("b"), channel("c")))

        assertEquals(listOf("a", "b", "c"), mixer.channels.map { it.windowId })
        assertNotNull(mixer.channel("b"))
        assertNull(mixer.channel("missing"))

        assertTrue(mixer.updateChannel("b") { it.copy(label = "Browser") })
        assertEquals("Browser", mixer.channel("b")?.label)
        assertEquals(listOf("a", "b", "c"), mixer.channels.map { it.windowId })

        assertTrue(mixer.removeChannel("b"))
        assertFalse(mixer.removeChannel("b"))
        assertEquals(listOf("a", "c"), mixer.channels.map { it.windowId })
        assertFalse(mixer.updateChannel("b") { it.copy(muted = true) })
        assertFalse(mixer.setMuted("b", true))
        assertFalse(mixer.setSolo("b", true))
        assertFalse(mixer.setBaseGain("b", 0.5f))
    }

    @Test
    fun upsertReplacesExistingChannelWithoutReordering() {
        val mixer = MultiWindowAudioMixer(listOf(channel("a"), channel("b")))

        mixer.upsertChannel(channel("a", baseGain = 0.4f))
        mixer.upsertChannel(channel("c"))

        assertEquals(listOf("a", "b", "c"), mixer.channels.map { it.windowId })
        assertEquals(0.4f, mixer.channel("a")!!.baseGain, 0f)
    }

    @Test
    fun initialDuplicateWindowIdUsesLastDefinition() {
        val mixer = MultiWindowAudioMixer(
            listOf(channel("a", baseGain = 1f), channel("a", baseGain = 0.25f)),
        )
        assertEquals(1, mixer.channels.size)
        assertClose(0.25f, mixer.effectiveLinearGain("a"))
    }

    @Test
    fun blankWindowIdIsRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            MultiWindowAudioMixer(listOf(WindowAudioChannel(windowId = " ")))
        }
        assertThrows(IllegalArgumentException::class.java) {
            MultiWindowAudioMixer().upsertChannel(WindowAudioChannel(windowId = ""))
        }
    }

    // ── Unity gain, mute and solo ───────────────────────────────────────────

    @Test
    fun defaultChannelIsUnityMonoGainAtCenter() {
        val mixer = settledMixer(channel("media"))
        val output = mixer.outputFor("media")!!

        assertClose(1f, mixer.effectiveLinearGain("media"))
        assertClose(sqrtHalf, output.leftGain)
        assertClose(sqrtHalf, output.rightGain)
        assertFalse(output.isSilent)
        assertNull(mixer.outputFor("missing"))
        assertClose(0f, mixer.effectiveLinearGain("missing"))
    }

    @Test
    fun muteSilencesChannelAndUnmuteRestoresIt() {
        val mixer = settledMixer(channel("media", azimuthDeg = 45f))
        val loud = mixer.outputFor("media")!!

        assertTrue(mixer.setMuted("media", true))
        val muted = mixer.outputFor("media")!!
        assertClose(0f, mixer.effectiveLinearGain("media"))
        assertClose(0f, muted.leftGain)
        assertClose(0f, muted.rightGain)
        assertTrue(muted.isSilent)

        assertTrue(mixer.setMuted("media", false))
        assertClose(loud.leftGain, mixer.outputFor("media")!!.leftGain)
        assertClose(loud.rightGain, mixer.outputFor("media")!!.rightGain)
    }

    @Test
    fun soloIsolatesSoloedChannels() {
        val mixer = settledMixer(
            channel("a", azimuthDeg = -30f),
            channel("b", azimuthDeg = 0f),
            channel("c", azimuthDeg = 30f),
        )

        assertFalse(mixer.soloActive)
        assertTrue(mixer.setSolo("a", true))
        assertTrue(mixer.soloActive)

        assertClose(1f, mixer.effectiveLinearGain("a"))
        assertClose(0f, mixer.effectiveLinearGain("b"))
        assertClose(0f, mixer.effectiveLinearGain("c"))
        assertTrue(mixer.outputFor("b")!!.isSilent)

        // Multiple soloed channels stay audible together.
        assertTrue(mixer.setSolo("b", true))
        assertClose(1f, mixer.effectiveLinearGain("a"))
        assertClose(1f, mixer.effectiveLinearGain("b"))
        assertClose(0f, mixer.effectiveLinearGain("c"))

        // Mute wins over solo for the muted channel only.
        assertTrue(mixer.setMuted("a", true))
        assertClose(0f, mixer.effectiveLinearGain("a"))
        assertClose(1f, mixer.effectiveLinearGain("b"))

        // Clearing all solo flags restores the normal mix (mute still applies to a).
        assertTrue(mixer.setSolo("a", false))
        assertTrue(mixer.setSolo("b", false))
        assertFalse(mixer.soloActive)
        assertClose(0f, mixer.effectiveLinearGain("a"))
        assertClose(1f, mixer.effectiveLinearGain("b"))
        assertClose(1f, mixer.effectiveLinearGain("c"))
    }

    @Test
    fun clearSoloReleasesIsolation() {
        val mixer = settledMixer(channel("a"), channel("b"))
        mixer.setSolo("a", true)
        mixer.setSolo("b", true)
        assertTrue(mixer.soloActive)

        mixer.clearSolo()

        assertFalse(mixer.soloActive)
        assertTrue(mixer.channels.none { it.solo })
        assertClose(1f, mixer.effectiveLinearGain("a"))
        assertClose(1f, mixer.effectiveLinearGain("b"))
    }

    // ── Focus-gaze spatial bias ─────────────────────────────────────────────

    @Test
    fun focusGazeBoostsFocusedPanelAndAttenuatesPeripheralPanels() {
        val mixer = settledMixer(channel("left"), channel("center"), channel("right"))
        assertClose(1f, mixer.effectiveLinearGain("left"))

        mixer.setFocusedWindow("center")
        assertEquals("center", mixer.focusedWindowId)

        assertClose(10f.pow(3f / 20f), mixer.effectiveLinearGain("center"))
        assertClose(10f.pow(-4f / 20f), mixer.effectiveLinearGain("left"))
        assertClose(10f.pow(-4f / 20f), mixer.effectiveLinearGain("right"))

        mixer.setFocusedWindow(null)
        assertNull(mixer.focusedWindowId)
        assertClose(1f, mixer.effectiveLinearGain("left"))
        assertClose(1f, mixer.effectiveLinearGain("center"))
        assertClose(1f, mixer.effectiveLinearGain("right"))

        // Blank focus id is treated as no focus.
        mixer.setFocusedWindow("  ")
        assertNull(mixer.focusedWindowId)
        assertClose(1f, mixer.effectiveLinearGain("center"))
    }

    @Test
    fun focusOnUnknownWindowDoesNotAlterAnyChannel() {
        val mixer = settledMixer(channel("a"), channel("b"))
        mixer.setFocusedWindow("ghost")

        assertEquals("ghost", mixer.focusedWindowId)
        assertClose(1f, mixer.effectiveLinearGain("a"))
        assertClose(1f, mixer.effectiveLinearGain("b"))
    }

    @Test
    fun removingFocusedWindowClearsFocus() {
        val mixer = settledMixer(channel("a"), channel("b"))
        mixer.setFocusedWindow("a")
        assertTrue(mixer.removeChannel("a"))

        assertNull(mixer.focusedWindowId)
        assertClose(1f, mixer.effectiveLinearGain("b"))
    }

    @Test
    fun focusAppliesToStereoOutputUsingConstantPowerPanning() {
        val mixer = settledMixer(
            channel("a", azimuthDeg = 0f),
            channel("b", azimuthDeg = 90f),
        )
        mixer.setFocusedWindow("a")

        val a = mixer.outputFor("a")!!
        val b = mixer.outputFor("b")!!

        val boost = 10f.pow(3f / 20f)
        val peripheral = 10f.pow(-4f / 20f)
        assertClose(boost * sqrtHalf, a.leftGain)
        assertClose(boost * sqrtHalf, a.rightGain)
        assertClose(0f, b.leftGain)
        assertClose(peripheral, b.rightGain)
    }

    // ── Distance attenuation ────────────────────────────────────────────────

    @Test
    fun inverseDistanceAttenuationUsesOnePointFiveMeterReference() {
        val mixer = settledMixer(
            channel("ref", distanceMeters = 1.5f),
            channel("double", distanceMeters = 3f),
            channel("close", distanceMeters = 0.75f),
            channel("far", distanceMeters = 100f),
            channel("veryClose", distanceMeters = 0.1f),
            channel("veryNearFloor", distanceMeters = -1f),
            channel("nan", distanceMeters = Float.NaN),
        )

        assertClose(1f, mixer.effectiveLinearGain("ref"))
        assertClose(0.5f, mixer.effectiveLinearGain("double"))
        // 0.75 m would be +6.02 dB, clamped to the +6 dB ceiling.
        assertClose(10f.pow(6f / 20f), mixer.effectiveLinearGain("close"))
        // Clamped to [-24 dB, +6 dB].
        assertClose(10f.pow(-24f / 20f), mixer.effectiveLinearGain("far"))
        assertClose(10f.pow(6f / 20f), mixer.effectiveLinearGain("veryClose"))
        assertClose(10f.pow(6f / 20f), mixer.effectiveLinearGain("veryNearFloor"))
        // Non-finite distance falls back to the 1.5 m reference.
        assertClose(1f, mixer.effectiveLinearGain("nan"))
    }

    // ── Panning to Bose left/right speakers ─────────────────────────────────

    @Test
    fun azimuthPansWithConstantPowerLaw() {
        val azimuths = listOf(-180f, -90f, -45f, 0f, 30f, 45f, 90f, 135f, 180f, 270f, 360f)
        val mixer = MultiWindowAudioMixer(
            azimuths.mapIndexed { index, az -> channel("w$index", azimuthDeg = az) },
        )

        for ((index, az) in azimuths.withIndex()) {
            val output = mixer.outputFor("w$index")!!
            val pan = sin(Math.toRadians(az.toDouble())).toFloat().coerceIn(-1f, 1f)
            val angle = (pan + 1f) * (PI.toFloat() / 4f)
            val expectedLeft = cos(angle).coerceAtLeast(0f)
            val expectedRight = sin(angle).coerceAtLeast(0f)

            assertClose(expectedLeft, output.leftGain, 1e-3f)
            assertClose(expectedRight, output.rightGain, 1e-3f)
            // Constant power: left^2 + right^2 == monoGain^2 == 1.
            assertClose(1f, output.leftGain * output.leftGain + output.rightGain * output.rightGain, 1e-3f)
        }
    }

    @Test
    fun hardLeftAndHardRightAzimuthsSendAudioToOnlyOneSpeaker() {
        val mixer = settledMixer(
            channel("left", azimuthDeg = -90f),
            channel("right", azimuthDeg = 90f),
            channel("behind", azimuthDeg = 180f),
            channel("nan", azimuthDeg = Float.NaN),
        )

        val left = mixer.outputFor("left")!!
        assertClose(1f, left.leftGain)
        assertClose(0f, left.rightGain)

        val right = mixer.outputFor("right")!!
        assertClose(0f, right.leftGain)
        assertClose(1f, right.rightGain)

        // Behind the listener stays centered in the stereo field.
        val behind = mixer.outputFor("behind")!!
        assertClose(sqrtHalf, behind.leftGain, 1e-3f)
        assertClose(sqrtHalf, behind.rightGain, 1e-3f)

        // Invalid azimuth falls back to straight ahead (centered).
        val nan = mixer.outputFor("nan")!!
        assertClose(sqrtHalf, nan.leftGain)
        assertClose(sqrtHalf, nan.rightGain)
    }

    @Test
    fun baseGainScalesBothSpeakers() {
        val mixer = settledMixer(channel("half", baseGain = 0.5f))
        val output = mixer.outputFor("half")!!
        assertClose(0.5f * sqrtHalf, output.leftGain)
        assertClose(0.5f * sqrtHalf, output.rightGain)
        assertTrue(mixer.setBaseGain("half", 0.25f))
        assertClose(0.25f, mixer.effectiveLinearGain("half"))
    }

    // ── Voice ducking envelope ──────────────────────────────────────────────

    @Test
    fun envelopeDefaultsMatchContract() {
        val mixer = MultiWindowAudioMixer()
        val env = mixer.envelope

        assertFalse(env.active)
        assertFalse(mixer.voiceActive)
        assertEquals(-14f, env.targetDb, 0f)
        assertEquals(60, env.attackMs)
        assertEquals(320, env.releaseMs)
        assertEquals(1f, env.currentLinearGain, 0f)
    }

    @Test
    fun constructorConfigClampsInvalidDuckingParameters() {
        val clamped = MultiWindowAudioMixer(
            duckingTargetDb = 12f,
            duckAttackMs = -10,
            duckReleaseMs = -5,
        ).envelope
        assertEquals(0f, clamped.targetDb, 0f)
        assertEquals(0, clamped.attackMs)
        assertEquals(0, clamped.releaseMs)

        val floor = MultiWindowAudioMixer(duckingTargetDb = -200f).envelope
        assertEquals(-60f, floor.targetDb, 0f)

        val nonFinite = MultiWindowAudioMixer(duckingTargetDb = Float.NaN).envelope
        assertEquals(-14f, nonFinite.targetDb, 0f)

        val custom = MultiWindowAudioMixer(
            duckingTargetDb = -18f,
            duckAttackMs = 40,
            duckReleaseMs = 200,
        ).envelope
        assertEquals(-18f, custom.targetDb, 0f)
        assertEquals(40, custom.attackMs)
        assertEquals(200, custom.releaseMs)
    }

    @Test
    fun setVoiceActiveTogglesFlagWithoutJumpingGain() {
        val mixer = settledMixer(channel("media"))

        mixer.setVoiceActive(true)
        assertTrue(mixer.envelope.active)
        assertTrue(mixer.voiceActive)
        assertEquals(1f, mixer.envelope.currentLinearGain, 0f)
        assertClose(1f, mixer.effectiveLinearGain("media"))

        mixer.step(60_000L)
        val ducked = mixer.envelope.currentLinearGain
        assertClose(duckTargetLinear, ducked)

        mixer.setVoiceActive(false)
        assertFalse(mixer.envelope.active)
        assertFalse(mixer.voiceActive)
        // Releasing does not teleport the gain; only step() moves it.
        assertEquals(ducked, mixer.envelope.currentLinearGain, 0f)
    }

    @Test
    fun attackMovesSmoothlyTowardTargetAndSettles() {
        val mixer = MultiWindowAudioMixer(listOf(channel("media")))
        mixer.setVoiceActive(true)

        mixer.step(16f)
        val after16 = mixer.envelope.currentLinearGain
        assertTrue(after16 < 1f)
        assertTrue(after16 > duckTargetLinear)

        mixer.step(16f)
        val after32 = mixer.envelope.currentLinearGain
        assertTrue(after32 < after16)
        assertTrue(after32 > duckTargetLinear)

        // The remaining 28 ms brings the envelope to 90% of the total change
        // over the 60 ms attack window.
        mixer.step(28f)
        val afterAttack = mixer.envelope.currentLinearGain
        val expectedAtAttack = 1f + (duckTargetLinear - 1f) * 0.9f
        assertClose(expectedAtAttack, afterAttack, 1e-3f)

        // Long step snaps exactly onto the target.
        mixer.step(60_000L)
        assertClose(duckTargetLinear, mixer.envelope.currentLinearGain, 1e-6f)
        assertClose(duckTargetLinear, mixer.effectiveLinearGain("media"), 1e-5f)
    }

    @Test
    fun exponentialAttackIsTimeStepInvariant() {
        val single = MultiWindowAudioMixer(listOf(channel("media")))
        val split = MultiWindowAudioMixer(listOf(channel("media")))
        single.setVoiceActive(true)
        split.setVoiceActive(true)

        single.step(60L)
        split.step(30f)
        split.step(30f)

        assertClose(single.envelope.currentLinearGain, split.envelope.currentLinearGain, 1e-4f)
    }

    @Test
    fun releaseMovesSmoothlyBackToUnity() {
        val mixer = settledMixer(channel("media"), active = true)
        val ducked = mixer.envelope.currentLinearGain
        assertClose(duckTargetLinear, ducked)

        mixer.setVoiceActive(false)

        mixer.step(16f)
        val after16 = mixer.envelope.currentLinearGain
        assertTrue(after16 > ducked)
        assertTrue(after16 < 1f)

        // 320 ms release covers 90% of the return to unity.
        mixer.step(304f)
        val expectedAtRelease = ducked + (1f - ducked) * 0.9f
        assertClose(expectedAtRelease, mixer.envelope.currentLinearGain, 1e-3f)

        mixer.step(60_000L)
        assertEquals(1f, mixer.envelope.currentLinearGain, 0f)
        assertClose(1f, mixer.effectiveLinearGain("media"))
    }

    @Test
    fun retargetingMidAttackContinuesSmoothlyFromCurrentGain() {
        val mixer = MultiWindowAudioMixer(listOf(channel("media")))
        mixer.setVoiceActive(true)
        mixer.step(30f)
        val midAttack = mixer.envelope.currentLinearGain
        assertTrue(midAttack < 1f && midAttack > duckTargetLinear)

        mixer.setVoiceActive(false)
        assertEquals(midAttack, mixer.envelope.currentLinearGain, 0f)

        mixer.step(1f)
        val next = mixer.envelope.currentLinearGain
        assertTrue(next > midAttack && next < 1f)

        // Retargeting back to active mid-release also stays continuous.
        mixer.setVoiceActive(true)
        assertEquals(next, mixer.envelope.currentLinearGain, 0f)
        mixer.step(1f)
        assertTrue(mixer.envelope.currentLinearGain < next)
    }

    @Test
    fun nonPositiveOrNonFiniteStepDeltasAreIgnored() {
        val mixer = MultiWindowAudioMixer(listOf(channel("media")))
        mixer.setVoiceActive(true)

        mixer.step(0f)
        mixer.step(0L)
        mixer.step(-10f)
        mixer.step(Float.NaN)
        mixer.step(Float.POSITIVE_INFINITY)
        mixer.step(Float.NEGATIVE_INFINITY)
        assertEquals(1f, mixer.envelope.currentLinearGain, 0f)

        mixer.step(100L)
        val progressed = mixer.envelope.currentLinearGain
        mixer.step(0f)
        mixer.step(-50L)
        assertEquals(progressed, mixer.envelope.currentLinearGain, 0f)
    }

    @Test
    fun zeroAttackAndReleaseJumpImmediately() {
        val mixer = MultiWindowAudioMixer(
            initialChannels = listOf(channel("media")),
            duckAttackMs = 0,
            duckReleaseMs = 0,
        )
        mixer.setVoiceActive(true)
        mixer.step(1f)
        assertClose(duckTargetLinear, mixer.envelope.currentLinearGain, 1e-6f)

        mixer.setVoiceActive(false)
        mixer.step(1f)
        assertEquals(1f, mixer.envelope.currentLinearGain, 0f)
    }

    @Test
    fun duckingTargetOfZeroDbLeavesGainAtUnity() {
        val mixer = MultiWindowAudioMixer(
            initialChannels = listOf(channel("media")),
            duckingTargetDb = 0f,
        )
        mixer.setVoiceActive(true)
        mixer.step(10_000L)

        assertTrue(mixer.envelope.active)
        assertEquals(1f, mixer.envelope.currentLinearGain, 0f)
        assertClose(1f, mixer.effectiveLinearGain("media"))
    }

    // ── Per-channel ducking classification ──────────────────────────────────

    @Test
    fun mediaDucksFullyVoiceChatDucksHalfAndOtherChannelsIgnoreDucking() {
        val mixer = MultiWindowAudioMixer(
            listOf(
                channel("media", isMedia = true, isVoiceChat = false),
                channel("call", isMedia = false, isVoiceChat = true),
                channel("system", isMedia = false, isVoiceChat = false),
                channel("videoCall", isMedia = true, isVoiceChat = true),
            ),
        )
        mixer.setVoiceActive(true)
        mixer.step(10_000L)

        val halfDuck = sqrt(duckTargetLinear)
        assertClose(halfDuck, mixer.duckingGainFor(mixer.channel("call")!!))
        assertClose(halfDuck, mixer.effectiveLinearGain("call"))
        assertClose(10f.pow(-7f / 20f), mixer.effectiveLinearGain("call"), 1e-4f)

        assertClose(duckTargetLinear, mixer.effectiveLinearGain("media"))
        assertClose(1f, mixer.effectiveLinearGain("system"))
        // Media flag takes precedence when a channel is both media and voice chat.
        assertClose(duckTargetLinear, mixer.effectiveLinearGain("videoCall"))
    }

    @Test
    fun duckingGainFollowsEnvelopeDuringAttackAndRelease() {
        val mixer = MultiWindowAudioMixer(
            listOf(
                channel("media", isMedia = true, isVoiceChat = false),
                channel("call", isMedia = false, isVoiceChat = true),
                channel("system", isMedia = false, isVoiceChat = false),
            ),
        )
        val media = mixer.channel("media")!!
        val call = mixer.channel("call")!!
        val system = mixer.channel("system")!!

        assertEquals(1f, mixer.duckingGainFor(media), 0f)
        mixer.setVoiceActive(true)
        mixer.step(20f)

        val envelopeGain = mixer.envelope.currentLinearGain
        assertTrue(envelopeGain < 1f)
        assertClose(envelopeGain, mixer.duckingGainFor(media))
        assertClose(sqrt(envelopeGain), mixer.duckingGainFor(call))
        assertEquals(1f, mixer.duckingGainFor(system), 0f)
    }

    @Test
    fun duckingAppliesOnlyToAudibleChannels() {
        val mixer = settledMixer(
            channel("media", muted = true),
            channel("soloed", solo = true),
            active = true,
        )

        assertClose(0f, mixer.effectiveLinearGain("media"))
        assertClose(duckTargetLinear, mixer.effectiveLinearGain("soloed"))
    }

    // ── Combined gain pipeline and outputs ──────────────────────────────────

    @Test
    fun combinedPipelineMultipliesBaseDistanceFocusAndDuckingThenPans() {
        val mixer = MultiWindowAudioMixer(
            listOf(
                channel("media", baseGain = 0.5f, azimuthDeg = -30f, distanceMeters = 3f),
                channel("other", baseGain = 1f, azimuthDeg = 50f, distanceMeters = 1.5f, isMedia = false),
            ),
        )
        mixer.setFocusedWindow("media")
        mixer.setVoiceActive(true)
        mixer.step(10_000L)

        val mediaMono = 0.5f * 0.5f * 10f.pow(3f / 20f) * duckTargetLinear
        val otherMono = 10f.pow(-4f / 20f)

        assertClose(mediaMono, mixer.effectiveLinearGain("media"), 1e-4f)
        assertClose(otherMono, mixer.effectiveLinearGain("other"), 1e-4f)

        val mediaPan = sin(Math.toRadians(-30.0)).toFloat()
        val mediaAngle = (mediaPan + 1f) * (PI.toFloat() / 4f)
        val mediaOut = mixer.outputFor("media")!!
        assertClose(mediaMono * cos(mediaAngle), mediaOut.leftGain, 1e-4f)
        assertClose(mediaMono * sin(mediaAngle), mediaOut.rightGain, 1e-4f)

        val otherPan = sin(Math.toRadians(50.0)).toFloat()
        val otherAngle = (otherPan + 1f) * (PI.toFloat() / 4f)
        val otherOut = mixer.outputFor("other")!!
        assertClose(otherMono * cos(otherAngle), otherOut.leftGain, 1e-4f)
        assertClose(otherMono * sin(otherAngle), otherOut.rightGain, 1e-4f)

        // Releasing voice restores the non-ducked mix.
        mixer.setVoiceActive(false)
        mixer.step(10_000L)
        assertClose(0.5f * 0.5f * 10f.pow(3f / 20f), mixer.effectiveLinearGain("media"), 1e-4f)
    }

    @Test
    fun renderReturnsEveryWindowInInsertionOrderWithSilentEntries() {
        val mixer = settledMixer(
            channel("first", azimuthDeg = -90f),
            channel("second", muted = true),
            channel("third", azimuthDeg = 90f),
        )
        mixer.setFocusedWindow("first")

        val outputs = mixer.render()

        assertEquals(listOf("first", "second", "third"), outputs.map { it.windowId })
        val boost = 10f.pow(3f / 20f)
        assertClose(boost, outputs[0].leftGain)
        assertClose(0f, outputs[0].rightGain)
        assertTrue(outputs[1].isSilent)
        assertFalse(outputs[2].isSilent)
        assertClose(0f, outputs[2].leftGain)
        assertClose(10f.pow(-4f / 20f), outputs[2].rightGain)

        assertTrue(MultiWindowAudioMixer().render().isEmpty())
    }

    @Test
    fun extremeBoostIsLimitedToMaximumLinearGain() {
        val mixer = settledMixer(
            channel("loud", baseGain = 10f, azimuthDeg = 0f, distanceMeters = 0.5f),
        )
        mixer.setFocusedWindow("loud")

        assertClose(MultiWindowAudioMixer.MAX_LINEAR_GAIN, mixer.effectiveLinearGain("loud"))
        val output = mixer.outputFor("loud")!!
        assertClose(MultiWindowAudioMixer.MAX_LINEAR_GAIN * sqrtHalf, output.leftGain)
        assertClose(MultiWindowAudioMixer.MAX_LINEAR_GAIN * sqrtHalf, output.rightGain)
    }

    @Test
    fun nonFiniteBaseGainAndNegativeBaseGainAreSilent() {
        val mixer = settledMixer(
            channel("nan", baseGain = Float.NaN),
            channel("negative", baseGain = -1f),
        )

        assertClose(0f, mixer.effectiveLinearGain("nan"))
        assertClose(0f, mixer.effectiveLinearGain("negative"))
        assertTrue(mixer.outputFor("nan")!!.isSilent)
        assertTrue(mixer.outputFor("negative")!!.isSilent)
    }

    @Test
    fun dbConversionHelpersRoundTrip() {
        assertClose(2f, MultiWindowAudioMixer.dbToLinear(6.0206f), 1e-4f)
        assertClose(-6.0206f, MultiWindowAudioMixer.linearToDb(0.5f), 1e-3f)
        assertClose(1f, MultiWindowAudioMixer.dbToLinear(0f))
        assertEquals(Float.NEGATIVE_INFINITY, MultiWindowAudioMixer.linearToDb(0f), 0f)
        assertEquals(Float.NEGATIVE_INFINITY, MultiWindowAudioMixer.linearToDb(-1f), 0f)
        assertEquals(0f, MultiWindowAudioMixer.dbToLinear(Float.NaN), 0f)
    }
}
