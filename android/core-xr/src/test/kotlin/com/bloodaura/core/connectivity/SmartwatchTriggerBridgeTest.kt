package com.bloodaura.core.connectivity

import com.bloodaura.core.protocol.ArrangeWorkspaceCommand
import com.bloodaura.core.protocol.AudioControlCommand
import com.bloodaura.core.protocol.AuraCommand
import com.bloodaura.core.protocol.AuraCommandResult
import com.bloodaura.core.protocol.AuraHardwareState
import com.bloodaura.core.protocol.AuraMediaState
import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.AuraAudioState
import com.bloodaura.core.protocol.AuraWorkspaceState
import com.bloodaura.core.protocol.FocusWindowCommand
import com.bloodaura.core.protocol.InMemoryAuraCommandBus
import com.bloodaura.core.protocol.MediaAction
import com.bloodaura.core.protocol.MediaControlCommand
import com.bloodaura.core.protocol.SetElectrochromicDimmingCommand
import com.bloodaura.core.protocol.SetVoicePersonaCommand
import com.bloodaura.core.protocol.SpatialWindow
import com.bloodaura.core.protocol.WindowKind
import com.bloodaura.core.protocol.WorkspaceLayout
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartwatchTriggerBridgeTest {

    // ── Helpers ───────────────────────────────────────────────────────────────

    private fun presetNoArm(
        wrist: WatchWrist = WatchWrist.LEFT,
        bindings: SmartwatchBindings = SmartwatchBindings(),
        requireArmRaise: Boolean = false,
        mirrorLeftWrist: Boolean = false,
        mirrorRightWrist: Boolean = true,
        flickCooldownMs: Long = 450L,
        doublePinchCooldownMs: Long = 320L,
        longPressCooldownMs: Long = 800L,
    ): SmartwatchPreset = SmartwatchPreset(
        name = "test",
        wrist = wrist,
        bindings = bindings,
        mirrorLeftWrist = mirrorLeftWrist,
        mirrorRightWrist = mirrorRightWrist,
        requireArmRaise = requireArmRaise,
        flickCooldownMs = flickCooldownMs,
        doublePinchCooldownMs = doublePinchCooldownMs,
        longPressCooldownMs = longPressCooldownMs,
    )

    private fun bridge(
        preset: SmartwatchPreset = presetNoArm(),
        workspace: AuraWorkspaceState? = null,
    ): SmartwatchTriggerBridge = SmartwatchTriggerBridge(
        initialPreset = preset,
        initialWorkspace = workspace,
    )

    private fun armBridge(
        bridge: SmartwatchTriggerBridge,
        startMs: Long = 1_000L,
        durationMs: Long = 400L,
        stepMs: Long = 100L,
        armRaiseDeg: Float = 75f,
        angularVelocityDps: Float = 2f,
        linearAccelG: Float = 0.02f,
    ): Long {
        var t = startMs
        val end = startMs + durationMs
        while (t <= end) {
            bridge.onWristMotion(
                WristMotionSample(
                    timestampMs = t,
                    armRaiseDeg = armRaiseDeg,
                    angularVelocityDps = angularVelocityDps,
                    linearAccelG = linearAccelG,
                ),
            )
            t += stepMs
        }
        return end
    }

    private fun workspace(
        ids: List<String> = emptyList(),
        focusedId: String? = ids.firstOrNull(),
        mode: AuraMode = AuraMode.COMMAND_CENTER,
        layout: WorkspaceLayout = mode.defaultLayout,
        curvatureDeg: Float = mode.curvatureDeg,
        dimming: Int = 2,
        refreshHz: Int = 90,
        volumePercent: Int = 70,
        nowPlayingTitle: String? = null,
        isPlaying: Boolean = false,
    ): AuraWorkspaceState = AuraWorkspaceState(
        mode = mode,
        layout = layout,
        layoutCurvatureDeg = curvatureDeg,
        windows = ids.mapIndexed { index, id ->
            SpatialWindow(
                id = id,
                title = "Window ${index + 1}",
                kind = WindowKind.ANDROID_APP,
                target = "app.$id",
                focused = id == focusedId,
            )
        },
        focusedWindowId = focusedId,
        hardware = AuraHardwareState(dimmingLevel = dimming, refreshRateHz = refreshHz),
        media = AuraMediaState(isPlaying = isPlaying, nowPlayingTitle = nowPlayingTitle),
        audio = AuraAudioState(volumePercent = volumePercent),
    )

    private fun ByteArray.withRecomputedChecksum(): ByteArray {
        val copy = copyOf()
        copy[copy.size - 1] = WatchStatusPayloadCodec.crc8(copy, 0, copy.size - 1).toByte()
        return copy
    }

    // ── Bindings & preset JSON ────────────────────────────────────────────────

    @Test
    fun defaultBindingsMatchSpec() {
        val bindings = SmartwatchBindings()
        assertEquals(SmartwatchAction.SELECT_CONFIRM, bindings.actionFor(SmartwatchGestureKind.DOUBLE_PINCH))
        assertEquals(SmartwatchAction.NEXT_WINDOW, bindings.actionFor(SmartwatchGestureKind.WRIST_FLICK_OUT))
        assertEquals(SmartwatchAction.PREVIOUS_WINDOW, bindings.actionFor(SmartwatchGestureKind.WRIST_FLICK_IN))
        assertEquals(SmartwatchAction.VOICE_ORB, bindings.actionFor(SmartwatchGestureKind.SIDE_BUTTON_LONG_PRESS))
    }

    @Test
    fun bindingsWithRebindsOnlyTargetGesture() {
        val base = SmartwatchBindings()
        val rebound = base.with(SmartwatchGestureKind.DOUBLE_PINCH, SmartwatchAction.PLAY_PAUSE)
        assertEquals(SmartwatchAction.PLAY_PAUSE, rebound.doublePinch)
        assertEquals(base.flickOut, rebound.flickOut)
        assertEquals(base.flickIn, rebound.flickIn)
        assertEquals(base.sideButtonLongPress, rebound.sideButtonLongPress)
        assertEquals(SmartwatchAction.SELECT_CONFIRM, base.doublePinch)
        assertEquals(
            SmartwatchAction.DISMISS_NOTIFICATION,
            base.with(SmartwatchGestureKind.WRIST_FLICK_OUT, SmartwatchAction.DISMISS_NOTIFICATION).flickOut,
        )
    }

    @Test
    fun defaultPresetIsValidAndHasExpectedDefaults() {
        val preset = SmartwatchPreset.DEFAULT
        assertEquals(SmartwatchPresetCodec.SCHEMA_VERSION, preset.schemaVersion)
        assertEquals(WatchWrist.LEFT, preset.wrist)
        assertFalse(preset.mirrorLeftWrist)
        assertTrue(preset.mirrorRightWrist)
        assertTrue(preset.requireArmRaise)
        assertEquals(350L, preset.armRaiseStillnessWindowMs)
        assertEquals(45f, preset.armRaiseMinDegrees, 0f)
        assertEquals(18f, preset.stillMaxAngularVelocityDps, 0f)
        assertEquals(0.25f, preset.stillMaxLinearAccelG, 0f)
        assertEquals(2_000L, preset.motionSampleStaleMs)
        assertEquals(450L, preset.flickCooldownMs)
        assertEquals(320L, preset.doublePinchCooldownMs)
        assertEquals(800L, preset.longPressCooldownMs)
        assertTrue(preset.crownAccelerationEnabled)
        assertEquals(3f, preset.crownMaxAcceleration, 0f)
        assertEquals(8f, preset.crownAccelerationThresholdDps, 0f)
        assertEquals(14f, preset.crownAccelerationSpanDps, 0f)
        assertEquals(220L, preset.crownIdleResetMs)
        assertEquals(12, preset.maxDetentsPerEvent)
        assertTrue(preset.hapticTickEnabled)
        assertEquals(8, preset.hapticTickBaseDurationMs)
        assertEquals(3f, preset.pageScrollSecondsPerDetent, 0f)
        assertEquals("amelia", preset.voiceOrbVoiceId)
        assertEquals("en", preset.voiceOrbLanguage)
        assertEquals(preset, preset.validate())
        assertFalse(preset.shouldMirror(WatchWrist.LEFT))
        assertTrue(preset.shouldMirror(WatchWrist.RIGHT))
    }

    @Test
    fun defaultPresetJsonRoundTrips() {
        val json = SmartwatchPreset.DEFAULT.exportJson()
        val decoded = SmartwatchPresetCodec.decode(json)
        assertEquals(SmartwatchPreset.DEFAULT, decoded)
        assertEquals(SmartwatchPreset.DEFAULT, SmartwatchPreset.fromJson(json))
    }

    @Test
    fun customPresetJsonRoundTripsAllFields() {
        val preset = SmartwatchPreset(
            name = "plane-mode",
            wrist = WatchWrist.RIGHT,
            bindings = SmartwatchBindings(
                doublePinch = SmartwatchAction.PLAY_PAUSE,
                flickOut = SmartwatchAction.DISMISS_NOTIFICATION,
                flickIn = SmartwatchAction.NEXT_WINDOW,
                sideButtonLongPress = SmartwatchAction.SELECT_CONFIRM,
            ),
            mirrorLeftWrist = true,
            mirrorRightWrist = false,
            requireArmRaise = false,
            armRaiseStillnessWindowMs = 500L,
            armRaiseMinDegrees = 55f,
            stillMaxAngularVelocityDps = 12f,
            stillMaxLinearAccelG = 0.15f,
            motionSampleStaleMs = 1_200L,
            flickCooldownMs = 600L,
            doublePinchCooldownMs = 250L,
            longPressCooldownMs = 1_000L,
            crownAccelerationEnabled = false,
            crownMaxAcceleration = 2.5f,
            crownAccelerationThresholdDps = 6f,
            crownAccelerationSpanDps = 10f,
            crownIdleResetMs = 300L,
            maxDetentsPerEvent = 8,
            hapticTickEnabled = false,
            hapticTickBaseDurationMs = 12,
            pageScrollSecondsPerDetent = 1.5f,
            voiceOrbVoiceId = "oscar",
            voiceOrbLanguage = "fr",
        )
        val json = preset.exportJson(pretty = false)
        assertEquals(preset, SmartwatchPreset.fromJson(json))
        assertTrue(json.contains("\"flickOut\":\"dismiss_notification\""))
        assertTrue(json.contains("\"flickIn\":\"next_window\""))
        assertTrue(json.contains("\"doublePinch\":\"play_pause\""))
        assertTrue(json.contains("\"wrist\":\"right\""))
        assertTrue(json.contains("\"oscar\""))
    }

    @Test
    fun compactAndPrettyExportFormats() {
        val compact = SmartwatchPreset.DEFAULT.exportJson(pretty = false)
        val pretty = SmartwatchPreset.DEFAULT.exportJson(pretty = true)
        assertFalse(compact.contains("\n"))
        assertTrue(pretty.contains("\n"))
        assertTrue(compact.contains("\"schemaVersion\""))
        assertTrue(compact.contains("\"doublePinch\""))
        assertTrue(compact.contains("\"select_confirm\""))
        assertTrue(compact.contains("\"flickIn\""))
        assertTrue(compact.contains("\"previous_window\""))
        assertTrue(compact.contains("\"voice_orb\""))
        assertEquals(SmartwatchPreset.DEFAULT, SmartwatchPresetCodec.decode(pretty))
        assertEquals(SmartwatchPreset.DEFAULT, SmartwatchPresetCodec.decode(compact))
    }

    @Test
    fun importAcceptsUnknownFutureFields() {
        val compact = SmartwatchPreset.DEFAULT.exportJson(pretty = false)
        val withFutureField = compact.replaceFirst("{", "{\"futureKnob\":123,")
        assertEquals(SmartwatchPreset.DEFAULT, SmartwatchPresetCodec.decode(withFutureField))
    }

    @Test
    fun decodeRejectsMalformedJson() {
        assertThrows(SmartwatchPresetException::class.java) { SmartwatchPresetCodec.decode("{not json") }
        assertThrows(SmartwatchPresetException::class.java) { SmartwatchPresetCodec.decode("[1,2,3]") }
        assertThrows(SmartwatchPresetException::class.java) { SmartwatchPresetCodec.decode("{\"wrist\":\"tail\"}") }
        assertThrows(SmartwatchPresetException::class.java) { SmartwatchPresetCodec.decode("{\"bindings\":{\"doublePinch\":\"explode\"}}") }
    }

    @Test
    fun decodeRejectsBlankJson() {
        assertThrows(SmartwatchPresetException::class.java) { SmartwatchPresetCodec.decode("") }
        assertThrows(SmartwatchPresetException::class.java) { SmartwatchPresetCodec.decode("   \n\t ") }
    }

    @Test
    fun decodeRejectsUnsupportedSchemaVersion() {
        val compact = SmartwatchPreset.DEFAULT.exportJson(pretty = false)
        val future = compact.replace("\"schemaVersion\":1", "\"schemaVersion\":99")
        assertTrue(future.contains("\"schemaVersion\":99"))
        val error = assertThrows(SmartwatchPresetException::class.java) { SmartwatchPresetCodec.decode(future) }
        assertTrue(error.message!!.contains("schemaVersion"))
    }

    @Test
    fun decodeOrNullReturnsNullOnFailure() {
        assertNull(SmartwatchPresetCodec.decodeOrNull("garbage"))
        assertNull(SmartwatchPresetCodec.decodeOrNull(""))
        assertNotNull(SmartwatchPresetCodec.decodeOrNull(SmartwatchPreset.DEFAULT.exportJson()))
    }

    @Test
    fun validateRejectsOutOfRangeTunables() {
        assertThrows(SmartwatchPresetException::class.java) { SmartwatchPreset(name = "  ").validate() }
        assertThrows(SmartwatchPresetException::class.java) { SmartwatchPreset(armRaiseStillnessWindowMs = -1L).validate() }
        assertThrows(SmartwatchPresetException::class.java) { SmartwatchPreset(armRaiseMinDegrees = 181f).validate() }
        assertThrows(SmartwatchPresetException::class.java) { SmartwatchPreset(armRaiseMinDegrees = Float.NaN).validate() }
        assertThrows(SmartwatchPresetException::class.java) { SmartwatchPreset(stillMaxAngularVelocityDps = 0f).validate() }
        assertThrows(SmartwatchPresetException::class.java) { SmartwatchPreset(stillMaxLinearAccelG = 0f).validate() }
        assertThrows(SmartwatchPresetException::class.java) { SmartwatchPreset(motionSampleStaleMs = 50L).validate() }
        assertThrows(SmartwatchPresetException::class.java) { SmartwatchPreset(flickCooldownMs = 5_001L).validate() }
        assertThrows(SmartwatchPresetException::class.java) { SmartwatchPreset(doublePinchCooldownMs = -1L).validate() }
        assertThrows(SmartwatchPresetException::class.java) { SmartwatchPreset(longPressCooldownMs = -1L).validate() }
        assertThrows(SmartwatchPresetException::class.java) { SmartwatchPreset(crownMaxAcceleration = 0.5f).validate() }
        assertThrows(SmartwatchPresetException::class.java) { SmartwatchPreset(crownMaxAcceleration = 6.5f).validate() }
        assertThrows(SmartwatchPresetException::class.java) { SmartwatchPreset(crownAccelerationThresholdDps = -1f).validate() }
        assertThrows(SmartwatchPresetException::class.java) { SmartwatchPreset(crownAccelerationSpanDps = 0f).validate() }
        assertThrows(SmartwatchPresetException::class.java) { SmartwatchPreset(crownIdleResetMs = 19L).validate() }
        assertThrows(SmartwatchPresetException::class.java) { SmartwatchPreset(maxDetentsPerEvent = 0).validate() }
        assertThrows(SmartwatchPresetException::class.java) { SmartwatchPreset(maxDetentsPerEvent = 65).validate() }
        assertThrows(SmartwatchPresetException::class.java) { SmartwatchPreset(hapticTickBaseDurationMs = 1).validate() }
        assertThrows(SmartwatchPresetException::class.java) { SmartwatchPreset(pageScrollSecondsPerDetent = 0f).validate() }
    }

    @Test
    fun validateRejectsBadVoiceAndNameFields() {
        assertThrows(SmartwatchPresetException::class.java) { SmartwatchPreset(voiceOrbLanguage = "xx").validate() }
        assertThrows(SmartwatchPresetException::class.java) { SmartwatchPreset(voiceOrbLanguage = "klingon").validate() }
        assertThrows(SmartwatchPresetException::class.java) { SmartwatchPreset(voiceOrbVoiceId = "  ").validate() }
        assertThrows(SmartwatchPresetException::class.java) { SmartwatchPreset(name = "n".repeat(65)).validate() }
        assertEquals("en", SmartwatchPreset(voiceOrbLanguage = "en").validate().voiceOrbLanguage)
        assertEquals("fr", SmartwatchPreset(voiceOrbLanguage = "fr").validate().voiceOrbLanguage)
        assertEquals("en-GB", SmartwatchPreset(voiceOrbLanguage = "en-GB").validate().voiceOrbLanguage)
    }

    @Test
    fun validateAcceptsBoundaryValues() {
        val boundary = SmartwatchPreset(
            name = "boundary",
            armRaiseStillnessWindowMs = 0L,
            armRaiseMinDegrees = 0f,
            stillMaxAngularVelocityDps = 1f,
            stillMaxLinearAccelG = 0.01f,
            motionSampleStaleMs = 100L,
            flickCooldownMs = 0L,
            doublePinchCooldownMs = 0L,
            longPressCooldownMs = 0L,
            crownMaxAcceleration = 1f,
            crownAccelerationThresholdDps = 0f,
            crownAccelerationSpanDps = 0.5f,
            crownIdleResetMs = 20L,
            maxDetentsPerEvent = 64,
            hapticTickBaseDurationMs = 2,
            pageScrollSecondsPerDetent = 60f,
        )
        assertEquals(boundary, boundary.validate())
        val maxed = boundary.copy(crownMaxAcceleration = 6f, hapticTickBaseDurationMs = 50, maxDetentsPerEvent = 1)
        assertEquals(maxed, maxed.validate())
    }

    @Test
    fun wireParsingHelpersResolveValues() {
        assertEquals(WatchWrist.LEFT, WatchWrist.fromWire("LEFT"))
        assertEquals(WatchWrist.RIGHT, WatchWrist.fromWire(" right "))
        assertNull(WatchWrist.fromWire("ankle"))
        assertEquals(WristFlickDirection.OUT, WristFlickDirection.fromWire("out"))
        assertEquals(WristFlickDirection.IN, WristFlickDirection.fromWire("IN"))
        assertNull(WristFlickDirection.fromWire(null))
        assertEquals(WristFlickDirection.IN, WristFlickDirection.OUT.mirrored())
        assertEquals(WristFlickDirection.OUT, WristFlickDirection.IN.mirrored())
        assertEquals(CrownScrollMode.DIMMING, CrownScrollMode.fromWire("dimming"))
        assertEquals(CrownScrollMode.PAGE_SCROLL, CrownScrollMode.fromWire("page_scroll"))
        assertEquals(CrownScrollMode.CURVATURE, CrownScrollMode.fromWire("CURVATURE"))
        assertNull(CrownScrollMode.fromWire("nope"))
        assertEquals(SmartwatchGestureKind.DOUBLE_PINCH, SmartwatchGestureKind.fromWire("double_pinch"))
        assertEquals(SmartwatchGestureKind.SIDE_BUTTON_LONG_PRESS, SmartwatchGestureKind.fromWire("side_button_long_press"))
        assertNull(SmartwatchGestureKind.fromWire("crown"))
        assertEquals(5f, CrownScrollMode.DIMMING.clamp(10f), 0f)
        assertEquals(0f, CrownScrollMode.DIMMING.clamp(-3f), 0f)
        assertEquals(-1_000f, CrownScrollMode.PAGE_SCROLL.clamp(-1_000f), 0f)
    }

    // ── Bridge preset management ──────────────────────────────────────────────

    @Test
    fun constructorRejectsInvalidPreset() {
        assertThrows(SmartwatchPresetException::class.java) {
            SmartwatchTriggerBridge(initialPreset = SmartwatchPreset(crownMaxAcceleration = 0f))
        }
        assertThrows(SmartwatchPresetException::class.java) {
            SmartwatchTriggerBridge(initialPreset = SmartwatchPreset(armRaiseStillnessWindowMs = -10L))
        }
    }

    @Test
    fun rebindUpdatesStateAndExport() {
        val bridge = bridge()
        val updated = bridge.rebind(SmartwatchGestureKind.DOUBLE_PINCH, SmartwatchAction.PLAY_PAUSE)
        assertEquals(SmartwatchAction.PLAY_PAUSE, updated.bindings.doublePinch)
        assertEquals(SmartwatchAction.PLAY_PAUSE, bridge.state.value.preset.bindings.doublePinch)
        assertEquals(SmartwatchAction.PLAY_PAUSE, bridge.state.value.bindings.doublePinch)
        val exported = bridge.exportPresetJson(pretty = false)
        assertTrue(exported.contains("\"play_pause\""))
        assertEquals(updated, SmartwatchPresetCodec.decode(exported))
    }

    @Test
    fun setWristAndResetPresetUpdateState() {
        val bridge = bridge()
        bridge.rebind(SmartwatchGestureKind.WRIST_FLICK_OUT, SmartwatchAction.DISMISS_NOTIFICATION)
        val moved = bridge.setWrist(WatchWrist.RIGHT)
        assertEquals(WatchWrist.RIGHT, moved.wrist)
        assertEquals(WatchWrist.RIGHT, bridge.state.value.wrist)
        assertEquals(WatchWrist.RIGHT, bridge.state.value.preset.wrist)
        // Rebinding is preserved across a wrist change.
        assertEquals(SmartwatchAction.DISMISS_NOTIFICATION, bridge.state.value.bindings.flickOut)
        val reset = bridge.resetPreset()
        assertEquals(SmartwatchPreset.DEFAULT, reset)
        assertEquals(SmartwatchPreset.DEFAULT, bridge.state.value.preset)
        assertEquals(WatchWrist.LEFT, bridge.state.value.wrist)
    }

    @Test
    fun updatePresetRejectsInvalidAndLeavesStateUnchanged() {
        val custom = presetNoArm().copy(name = "custom")
        val bridge = bridge(custom)
        assertThrows(SmartwatchPresetException::class.java) {
            bridge.updatePreset(SmartwatchPreset.DEFAULT.copy(maxDetentsPerEvent = 0))
        }
        assertEquals(custom, bridge.state.value.preset)
        val applied = bridge.updatePreset(SmartwatchPreset.DEFAULT.copy(name = "new"))
        assertEquals("new", applied.name)
        assertEquals("new", bridge.state.value.preset.name)
    }

    @Test
    fun importPresetJsonRejectsInvalidAndKeepsPreset() {
        val custom = presetNoArm(wrist = WatchWrist.RIGHT).copy(name = "keep-me")
        val bridge = bridge(custom)
        assertThrows(SmartwatchPresetException::class.java) { bridge.importPresetJson("{oops") }
        assertThrows(SmartwatchPresetException::class.java) {
            bridge.importPresetJson(SmartwatchPreset.DEFAULT.copy(flickCooldownMs = -5L).exportJson(pretty = false))
        }
        assertEquals(custom, bridge.state.value.preset)
    }

    @Test
    fun exportPresetJsonAndImportPresetJsonRoundTrip() {
        val bridgeA = bridge()
        bridgeA.rebind(SmartwatchGestureKind.WRIST_FLICK_OUT, SmartwatchAction.DISMISS_NOTIFICATION)
        bridgeA.rebind(SmartwatchGestureKind.SIDE_BUTTON_LONG_PRESS, SmartwatchAction.PLAY_PAUSE)
        bridgeA.updatePreset(bridgeA.state.value.preset.copy(name = "exported", crownMaxAcceleration = 2f))
        val json = bridgeA.exportPresetJson()
        val bridgeB = bridge(presetNoArm().copy(name = "fresh"))
        val imported = bridgeB.importPresetJson(json)
        assertEquals(bridgeA.state.value.preset, imported)
        assertEquals(bridgeA.state.value.preset, bridgeB.state.value.preset)
    }

    @Test
    fun initialStateHasExpectedDefaults() {
        val state = SmartwatchTriggerBridge().state.value
        assertTrue(state.connected)
        assertEquals("Wear OS Watch", state.watchName)
        assertEquals(SmartwatchPreset.DEFAULT, state.preset)
        assertEquals(WatchWrist.LEFT, state.wrist)
        assertEquals(WatchWrist.LEFT, state.preset.wrist)
        assertFalse(state.armRaised)
        assertFalse(state.armArmed)
        assertEquals(0L, state.armedForMs)
        assertNull(state.lastMotionAtMs)
        assertEquals(2f, state.dimmingValue, 0f)
        assertEquals(70f, state.volumeValue, 0f)
        assertEquals(24f, state.curvatureValue, 0f)
        assertEquals(0f, state.pageScrollOffset, 0f)
        assertEquals(0f, state.crownVelocityDps, 0f)
        assertNull(state.lastAction)
        assertNull(state.lastGesture)
        assertNull(state.lastSuppression)
        assertNull(state.lastHapticTick)
        assertEquals(0, state.acceptedGestures)
        assertEquals(0, state.suppressedGestures)
        assertEquals(0, state.crownTicksEmitted)
        assertEquals(0, state.totalCommandsEmitted)
        assertEquals(AuraMode.COMMAND_CENTER, state.activeMode)
        assertEquals(WorkspaceLayout.PANORAMIC_ARC, state.activeLayout)
        assertEquals(100, state.puckBatteryPercent)
        assertFalse(state.puckCharging)
        assertEquals(90, state.refreshHz)
        assertEquals("", state.nowPlayingTitle)
        assertFalse(state.isPlaying)
        assertTrue(state.openWindowIds.isEmpty())
        assertNull(state.focusedWindowId)
        assertNull(state.lastStatusPayload)
        assertFalse(state.voiceOrbOpen)
        assertEquals("amelia", state.preset.voiceOrbVoiceId)
    }

    // ── Discrete gestures ─────────────────────────────────────────────────────

    @Test
    fun doublePinchSelectConfirmIsAcceptedWithoutProtocolCommand() {
        val bridge = bridge(presetNoArm())
        val result = bridge.handleEvent(DoublePinchEvent(timestampMs = 1_000L))
        assertTrue(result.accepted)
        assertEquals(SmartwatchAction.SELECT_CONFIRM, result.action)
        assertEquals(SmartwatchGestureKind.DOUBLE_PINCH, result.gesture)
        assertEquals(WatchWrist.LEFT, result.wrist)
        assertTrue(result.commands.isEmpty())
        assertNull(result.primaryCommand)
        assertNull(result.suppression)
        val state = bridge.state.value
        assertEquals(SmartwatchAction.SELECT_CONFIRM, state.lastAction)
        assertEquals(SmartwatchGestureKind.DOUBLE_PINCH, state.lastGesture)
        assertNull(state.lastSuppression)
        assertEquals(1, state.acceptedGestures)
        assertEquals(0, state.suppressedGestures)
        assertEquals(0, state.totalCommandsEmitted)
        assertEquals(1_000L, state.lastEventAtMs)
    }

    @Test
    fun doublePinchPlayPauseEmitsMediaToggle() {
        val bridge = bridge(presetNoArm(bindings = SmartwatchBindings(doublePinch = SmartwatchAction.PLAY_PAUSE)))
        val result = bridge.onDoublePinch(timestampMs = 2_000L)
        assertTrue(result.accepted)
        assertEquals(SmartwatchAction.PLAY_PAUSE, result.action)
        assertEquals(MediaControlCommand(action = MediaAction.TOGGLE), result.primaryCommand)
        assertEquals("media_control", result.primaryCommand?.name)
        assertEquals(1, result.commands.size)
        assertEquals(1, bridge.state.value.totalCommandsEmitted)
    }

    @Test
    fun flickOutAndInCycleWindowsAndWrap() {
        val bridge = bridge(
            presetNoArm(),
            workspace = workspace(ids = listOf("w1", "w2", "w3"), focusedId = "w1"),
        )
        assertEquals(listOf("w1", "w2", "w3"), bridge.state.value.openWindowIds)
        assertEquals("w1", bridge.state.value.focusedWindowId)

        val next1 = bridge.handleEvent(WristFlickEvent(WristFlickDirection.OUT, 1_000L))
        assertTrue(next1.accepted)
        assertEquals(SmartwatchAction.NEXT_WINDOW, next1.action)
        assertEquals(SmartwatchGestureKind.WRIST_FLICK_OUT, next1.gesture)
        assertEquals(FocusWindowCommand(windowId = "w2"), next1.primaryCommand)
        assertEquals("focus_window", next1.primaryCommand?.name)
        assertEquals("w2", bridge.state.value.focusedWindowId)

        val next2 = bridge.handleEvent(WristFlickEvent(WristFlickDirection.OUT, 2_000L))
        assertEquals(FocusWindowCommand(windowId = "w3"), next2.primaryCommand)
        assertEquals("w3", bridge.state.value.focusedWindowId)

        val wrapped = bridge.handleEvent(WristFlickEvent(WristFlickDirection.OUT, 3_000L))
        assertEquals(FocusWindowCommand(windowId = "w1"), wrapped.primaryCommand)
        assertEquals("w1", bridge.state.value.focusedWindowId)

        val prev1 = bridge.handleEvent(WristFlickEvent(WristFlickDirection.IN, 4_000L))
        assertEquals(SmartwatchAction.PREVIOUS_WINDOW, prev1.action)
        assertEquals(SmartwatchGestureKind.WRIST_FLICK_IN, prev1.gesture)
        assertEquals(FocusWindowCommand(windowId = "w3"), prev1.primaryCommand)
        assertEquals("w3", bridge.state.value.focusedWindowId)

        val prev2 = bridge.handleEvent(WristFlickEvent(WristFlickDirection.IN, 5_000L))
        assertEquals(FocusWindowCommand(windowId = "w2"), prev2.primaryCommand)
        assertEquals("w2", bridge.state.value.focusedWindowId)
        assertEquals(5, bridge.state.value.acceptedGestures)
        assertEquals(5, bridge.state.value.totalCommandsEmitted)
    }

    @Test
    fun flickFromNoFocusedWindowFocusesFirstOrLast() {
        val ws = workspace(ids = listOf("a", "b", "c"), focusedId = null)
        val forwardBridge = bridge(presetNoArm(), workspace = ws)
        assertNull(forwardBridge.state.value.focusedWindowId)
        val forward = forwardBridge.handleEvent(WristFlickEvent(WristFlickDirection.OUT, 1_000L))
        assertEquals(FocusWindowCommand(windowId = "a"), forward.primaryCommand)
        assertEquals("a", forwardBridge.state.value.focusedWindowId)

        val backwardBridge = bridge(presetNoArm(), workspace = ws)
        val backward = backwardBridge.handleEvent(WristFlickEvent(WristFlickDirection.IN, 1_000L))
        assertEquals(FocusWindowCommand(windowId = "c"), backward.primaryCommand)
        assertEquals("c", backwardBridge.state.value.focusedWindowId)
    }

    @Test
    fun flickWithoutWindowsIsAcceptedWithoutCommand() {
        val bridge = bridge(presetNoArm())
        val result = bridge.handleEvent(WristFlickEvent(WristFlickDirection.OUT, 1_000L))
        assertTrue(result.accepted)
        assertEquals(SmartwatchAction.NEXT_WINDOW, result.action)
        assertTrue(result.commands.isEmpty())
        assertNull(bridge.state.value.focusedWindowId)
        assertEquals(1, bridge.state.value.acceptedGestures)
        assertEquals(0, bridge.state.value.totalCommandsEmitted)
    }

    @Test
    fun flickCanBeBoundToDismissNotification() {
        val bindings = SmartwatchBindings(
            flickOut = SmartwatchAction.DISMISS_NOTIFICATION,
            flickIn = SmartwatchAction.DISMISS_NOTIFICATION,
        )
        val bridge = bridge(presetNoArm(bindings = bindings))
        val out = bridge.handleEvent(WristFlickEvent(WristFlickDirection.OUT, 1_000L))
        assertTrue(out.accepted)
        assertEquals(SmartwatchAction.DISMISS_NOTIFICATION, out.action)
        assertEquals(SmartwatchGestureKind.WRIST_FLICK_OUT, out.gesture)
        assertTrue(out.commands.isEmpty())
        assertEquals(SmartwatchAction.DISMISS_NOTIFICATION, bridge.state.value.lastAction)

        val inward = bridge.handleEvent(WristFlickEvent(WristFlickDirection.IN, 2_000L))
        assertTrue(inward.accepted)
        assertEquals(SmartwatchAction.DISMISS_NOTIFICATION, inward.action)
        assertEquals(SmartwatchGestureKind.WRIST_FLICK_IN, inward.gesture)
        assertEquals(2, bridge.state.value.acceptedGestures)
    }

    @Test
    fun sideButtonLongPressSummonsVoiceOrb() {
        val bridge = bridge(presetNoArm())
        val result = bridge.handleEvent(SideButtonLongPressEvent(timestampMs = 5_000L))
        assertTrue(result.accepted)
        assertEquals(SmartwatchAction.VOICE_ORB, result.action)
        assertEquals(SmartwatchGestureKind.SIDE_BUTTON_LONG_PRESS, result.gesture)
        assertTrue(result.voiceOrbRequested)
        val expected = SetVoicePersonaCommand(voiceId = "amelia", language = "en", spatialCaptions = true)
        assertEquals(expected, result.primaryCommand)
        assertEquals("set_voice_persona", result.primaryCommand?.name)
        assertTrue(bridge.state.value.voiceOrbOpen)
        assertEquals(SmartwatchAction.VOICE_ORB, bridge.state.value.lastAction)
        assertEquals(1, bridge.state.value.totalCommandsEmitted)

        val closed = bridge.onVoiceOrbClosed()
        assertFalse(closed.voiceOrbOpen)
        assertEquals(SmartwatchAction.VOICE_ORB, closed.lastAction)
    }

    @Test
    fun sideButtonLongPressUsesCustomVoiceAndLanguage() {
        val preset = presetNoArm().copy(voiceOrbVoiceId = "oscar", voiceOrbLanguage = "fr")
        val bridge = bridge(preset)
        val result = bridge.onSideButtonLongPress(timestampMs = 5_000L)
        assertTrue(result.accepted)
        assertEquals(
            SetVoicePersonaCommand(voiceId = "oscar", language = "fr", spatialCaptions = true),
            result.primaryCommand,
        )
    }

    @Test
    fun noneBindingSuppressesDoublePinch() {
        val bridge = bridge(presetNoArm(bindings = SmartwatchBindings(doublePinch = SmartwatchAction.NONE)))
        val result = bridge.handleEvent(DoublePinchEvent(timestampMs = 1_000L))
        assertFalse(result.accepted)
        assertEquals(SuppressionReason.DISABLED_BINDING, result.suppression)
        assertNull(result.action)
        assertEquals(SmartwatchGestureKind.DOUBLE_PINCH, result.gesture)
        assertTrue(result.commands.isEmpty())
        val state = bridge.state.value
        assertEquals(1, state.suppressedGestures)
        assertEquals(0, state.acceptedGestures)
        assertEquals(SuppressionReason.DISABLED_BINDING, state.lastSuppression)
        assertNull(state.lastAction)

        // A disabled binding must not consume the cooldown window.
        bridge.rebind(SmartwatchGestureKind.DOUBLE_PINCH, SmartwatchAction.PLAY_PAUSE)
        val afterRebind = bridge.handleEvent(DoublePinchEvent(timestampMs = 1_000L))
        assertTrue(afterRebind.accepted)
        assertEquals(SmartwatchAction.PLAY_PAUSE, afterRebind.action)
    }

    @Test
    fun noneBindingSuppressesFlick() {
        val bridge = bridge(presetNoArm(bindings = SmartwatchBindings(flickOut = SmartwatchAction.NONE)))
        val result = bridge.handleEvent(WristFlickEvent(WristFlickDirection.OUT, 1_000L))
        assertFalse(result.accepted)
        assertEquals(SuppressionReason.DISABLED_BINDING, result.suppression)
        assertEquals(SmartwatchGestureKind.WRIST_FLICK_OUT, result.gesture)
        assertTrue(result.commands.isEmpty())
        assertEquals(1, bridge.state.value.suppressedGestures)
        assertEquals(0, bridge.state.value.acceptedGestures)
    }

    @Test
    fun sideButtonLongPressBypassesArmRaiseGuard() {
        val bridge = bridge(presetNoArm(requireArmRaise = true))
        assertFalse(bridge.state.value.armArmed)
        val result = bridge.handleEvent(SideButtonLongPressEvent(timestampMs = 5_000L))
        assertTrue(result.accepted)
        assertEquals(SmartwatchAction.VOICE_ORB, result.action)
        assertFalse(bridge.state.value.armArmed)
        assertFalse(bridge.state.value.armRaised)
        assertEquals(1, bridge.state.value.acceptedGestures)
    }

    // ── Arm-raise stillness guard ─────────────────────────────────────────────

    @Test
    fun doublePinchRejectedWithoutMotionSamples() {
        val bridge = bridge(presetNoArm(requireArmRaise = true))
        val result = bridge.handleEvent(DoublePinchEvent(timestampMs = 1_000L))
        assertFalse(result.accepted)
        assertEquals(SuppressionReason.ARM_NOT_RAISED, result.suppression)
        assertEquals(SmartwatchGestureKind.DOUBLE_PINCH, result.gesture)
        assertTrue(result.commands.isEmpty())
        val state = bridge.state.value
        assertEquals(SuppressionReason.ARM_NOT_RAISED, state.lastSuppression)
        assertEquals(1, state.suppressedGestures)
        assertEquals(0, state.acceptedGestures)
        assertNull(state.lastAction)
    }

    @Test
    fun armBelowRaiseThresholdIsNotArmed() {
        val bridge = bridge(presetNoArm(requireArmRaise = true))
        assertFalse(bridge.onWristMotion(WristMotionSample(1_000L, armRaiseDeg = 30f, angularVelocityDps = 2f, linearAccelG = 0.01f)))
        assertFalse(bridge.state.value.armRaised)
        assertFalse(bridge.state.value.armArmed)
        assertEquals(1_000L, bridge.state.value.lastMotionAtMs)
        val result = bridge.handleEvent(DoublePinchEvent(timestampMs = 1_000L))
        assertFalse(result.accepted)
        assertEquals(SuppressionReason.ARM_NOT_RAISED, result.suppression)
    }

    @Test
    fun motionSampleReportsArmedStateProgression() {
        val bridge = bridge(presetNoArm(requireArmRaise = true))
        assertFalse(bridge.onWristMotion(WristMotionSample(1_000L, 75f, 2f, 0.02f)))
        assertEquals(0L, bridge.state.value.armedForMs)
        assertFalse(bridge.onWristMotion(WristMotionSample(1_349L, 75f, 2f, 0.02f)))
        assertEquals(349L, bridge.state.value.armedForMs)
        assertFalse(bridge.state.value.armArmed)
        assertTrue(bridge.onWristMotion(WristMotionSample(1_350L, 75f, 2f, 0.02f)))
        assertTrue(bridge.state.value.armArmed)
        assertTrue(bridge.state.value.armRaised)
        assertEquals(350L, bridge.state.value.armedForMs)
    }

    @Test
    fun movingArmIsNotStill() {
        val bridge = bridge(presetNoArm(requireArmRaise = true))
        assertFalse(bridge.onWristMotion(WristMotionSample(1_000L, 75f, angularVelocityDps = 40f, linearAccelG = 0.02f)))
        assertTrue(bridge.state.value.armRaised)
        assertFalse(bridge.state.value.armArmed)
        val result = bridge.handleEvent(DoublePinchEvent(timestampMs = 1_000L))
        assertFalse(result.accepted)
        assertEquals(SuppressionReason.ARM_NOT_STILL, result.suppression)
    }

    @Test
    fun walkingLinearAccelerationIsNotStill() {
        val bridge = bridge(presetNoArm(requireArmRaise = true))
        assertFalse(bridge.onWristMotion(WristMotionSample(1_000L, 75f, angularVelocityDps = 2f, linearAccelG = 0.8f)))
        assertFalse(bridge.state.value.armArmed)
        val result = bridge.handleEvent(DoublePinchEvent(timestampMs = 1_050L))
        assertFalse(result.accepted)
        assertEquals(SuppressionReason.ARM_NOT_STILL, result.suppression)
    }

    @Test
    fun stillnessWindowMustElapseBeforeGesture() {
        val bridge = bridge(presetNoArm(requireArmRaise = true))
        bridge.onWristMotion(WristMotionSample(1_000L, 75f, 2f, 0.02f))
        val settling = bridge.handleEvent(DoublePinchEvent(timestampMs = 1_200L))
        assertFalse(settling.accepted)
        assertEquals(SuppressionReason.ARM_SETTLING, settling.suppression)
        val accepted = bridge.handleEvent(DoublePinchEvent(timestampMs = 1_350L))
        assertTrue(accepted.accepted)
        assertEquals(SmartwatchAction.SELECT_CONFIRM, accepted.action)
        assertEquals(1, bridge.state.value.acceptedGestures)
        assertEquals(1, bridge.state.value.suppressedGestures)
    }

    @Test
    fun stillnessWindowBoundaryIsExact() {
        val bridge = bridge(presetNoArm(requireArmRaise = true))
        bridge.onWristMotion(WristMotionSample(1_000L, 75f, 2f, 0.02f))
        bridge.onWristMotion(WristMotionSample(1_100L, 75f, 2f, 0.02f))
        val before = bridge.handleEvent(DoublePinchEvent(timestampMs = 1_349L))
        assertFalse(before.accepted)
        assertEquals(SuppressionReason.ARM_SETTLING, before.suppression)
        val atBoundary = bridge.handleEvent(DoublePinchEvent(timestampMs = 1_350L))
        assertTrue(atBoundary.accepted)
        assertEquals(SmartwatchAction.SELECT_CONFIRM, atBoundary.action)
    }

    @Test
    fun loweringArmResetsStillnessTimer() {
        val bridge = bridge(presetNoArm(requireArmRaise = true))
        armBridge(bridge)
        assertFalse(bridge.onWristMotion(WristMotionSample(1_500L, 10f, 1f, 0.01f)))
        assertFalse(bridge.state.value.armRaised)
        assertFalse(bridge.state.value.armArmed)
        val lowered = bridge.handleEvent(DoublePinchEvent(timestampMs = 1_500L))
        assertEquals(SuppressionReason.ARM_NOT_RAISED, lowered.suppression)

        assertFalse(bridge.onWristMotion(WristMotionSample(1_600L, 75f, 2f, 0.02f)))
        val settling = bridge.handleEvent(DoublePinchEvent(timestampMs = 1_700L))
        assertEquals(SuppressionReason.ARM_SETTLING, settling.suppression)
        val accepted = bridge.handleEvent(DoublePinchEvent(timestampMs = 1_950L))
        assertTrue(accepted.accepted)
    }

    @Test
    fun movementResetsStillnessTimer() {
        val bridge = bridge(presetNoArm(requireArmRaise = true))
        bridge.onWristMotion(WristMotionSample(1_000L, 75f, 2f, 0.02f))
        bridge.onWristMotion(WristMotionSample(1_100L, 75f, 2f, 0.02f))
        assertFalse(bridge.onWristMotion(WristMotionSample(1_200L, 75f, 50f, 0.02f)))
        assertFalse(bridge.onWristMotion(WristMotionSample(1_300L, 75f, 2f, 0.02f)))
        assertEquals(0L, bridge.state.value.armedForMs)
        val settling = bridge.handleEvent(DoublePinchEvent(timestampMs = 1_600L))
        assertFalse(settling.accepted)
        assertEquals(SuppressionReason.ARM_SETTLING, settling.suppression)
        val accepted = bridge.handleEvent(DoublePinchEvent(timestampMs = 1_650L))
        assertTrue(accepted.accepted)
    }

    @Test
    fun staleMotionSampleIsRejected() {
        val staleBridge = bridge(presetNoArm(requireArmRaise = true))
        armBridge(staleBridge)
        val stale = staleBridge.handleEvent(DoublePinchEvent(timestampMs = 3_401L))
        assertFalse(stale.accepted)
        assertEquals(SuppressionReason.ARM_NOT_RAISED, stale.suppression)

        val freshBridge = bridge(presetNoArm(requireArmRaise = true))
        armBridge(freshBridge)
        val atLimit = freshBridge.handleEvent(DoublePinchEvent(timestampMs = 3_400L))
        assertTrue(atLimit.accepted)
    }

    @Test
    fun requireArmRaiseFalseBypassesGuard() {
        val bridge = bridge(presetNoArm(requireArmRaise = false))
        assertFalse(bridge.state.value.armArmed)
        assertTrue(bridge.onWristMotion(WristMotionSample(1_000L, 10f, 500f, 5f)))
        assertTrue(bridge.state.value.armArmed)
        assertFalse(bridge.state.value.armRaised)
        val result = bridge.handleEvent(DoublePinchEvent(timestampMs = 1_000L))
        assertTrue(result.accepted)
        assertEquals(SmartwatchAction.SELECT_CONFIRM, result.action)
    }

    @Test
    fun armFieldsMirroredInState() {
        val bridge = bridge(presetNoArm(requireArmRaise = true))
        armBridge(bridge)
        val state = bridge.state.value
        assertTrue(state.armRaised)
        assertTrue(state.armArmed)
        assertEquals(400L, state.armedForMs)
        assertEquals(1_400L, state.lastMotionAtMs)
    }

    // ── Cooldowns ─────────────────────────────────────────────────────────────

    @Test
    fun doublePinchCooldownSuppressesRapidRepeats() {
        val bridge = bridge(presetNoArm(doublePinchCooldownMs = 320L))
        assertTrue(bridge.handleEvent(DoublePinchEvent(timestampMs = 10_000L)).accepted)
        val early = bridge.handleEvent(DoublePinchEvent(timestampMs = 10_100L))
        assertFalse(early.accepted)
        assertEquals(SuppressionReason.COOLDOWN, early.suppression)
        assertTrue(early.commands.isEmpty())
        val justBefore = bridge.handleEvent(DoublePinchEvent(timestampMs = 10_319L))
        assertFalse(justBefore.accepted)
        assertEquals(SuppressionReason.COOLDOWN, justBefore.suppression)
        val atBoundary = bridge.handleEvent(DoublePinchEvent(timestampMs = 10_320L))
        assertTrue(atBoundary.accepted)
        assertEquals(2, bridge.state.value.acceptedGestures)
        assertEquals(2, bridge.state.value.suppressedGestures)
        assertNull(bridge.state.value.lastSuppression)
    }

    @Test
    fun flickCooldownIsSharedBetweenDirections() {
        val bridge = bridge(presetNoArm(flickCooldownMs = 450L))
        assertTrue(bridge.handleEvent(WristFlickEvent(WristFlickDirection.OUT, 10_000L)).accepted)
        val suppressed = bridge.handleEvent(WristFlickEvent(WristFlickDirection.IN, 10_449L))
        assertFalse(suppressed.accepted)
        assertEquals(SuppressionReason.COOLDOWN, suppressed.suppression)
        assertEquals(SmartwatchGestureKind.WRIST_FLICK_IN, suppressed.gesture)
        val accepted = bridge.handleEvent(WristFlickEvent(WristFlickDirection.IN, 10_450L))
        assertTrue(accepted.accepted)
        assertEquals(2, bridge.state.value.acceptedGestures)
        assertEquals(1, bridge.state.value.suppressedGestures)
    }

    @Test
    fun suppressedGestureDoesNotExtendCooldown() {
        val bridge = bridge(presetNoArm(flickCooldownMs = 450L))
        assertTrue(bridge.handleEvent(WristFlickEvent(WristFlickDirection.OUT, 10_000L)).accepted)
        val suppressed = bridge.handleEvent(WristFlickEvent(WristFlickDirection.OUT, 10_100L))
        assertEquals(SuppressionReason.COOLDOWN, suppressed.suppression)
        val accepted = bridge.handleEvent(WristFlickEvent(WristFlickDirection.OUT, 10_450L))
        assertTrue(accepted.accepted)
        assertEquals(2, bridge.state.value.acceptedGestures)
        assertEquals(1, bridge.state.value.suppressedGestures)
    }

    @Test
    fun longPressCooldownSuppressesRapidRepeats() {
        val bridge = bridge(presetNoArm(longPressCooldownMs = 800L))
        assertTrue(bridge.handleEvent(SideButtonLongPressEvent(timestampMs = 20_000L)).accepted)
        val early = bridge.handleEvent(SideButtonLongPressEvent(timestampMs = 20_799L))
        assertFalse(early.accepted)
        assertEquals(SuppressionReason.COOLDOWN, early.suppression)
        assertTrue(early.commands.isEmpty())
        val accepted = bridge.handleEvent(SideButtonLongPressEvent(timestampMs = 20_800L))
        assertTrue(accepted.accepted)
        assertEquals(2, bridge.state.value.acceptedGestures)
        assertEquals(1, bridge.state.value.suppressedGestures)
    }

    @Test
    fun cooldownsAreIndependentPerGesture() {
        val bridge = bridge(presetNoArm())
        assertTrue(bridge.handleEvent(DoublePinchEvent(timestampMs = 30_000L)).accepted)
        assertTrue(bridge.handleEvent(WristFlickEvent(WristFlickDirection.OUT, 30_000L)).accepted)
        assertTrue(bridge.handleEvent(SideButtonLongPressEvent(timestampMs = 30_000L)).accepted)
        assertEquals(3, bridge.state.value.acceptedGestures)
        assertEquals(0, bridge.state.value.suppressedGestures)
    }

    // ── Wrist orientation mirroring ───────────────────────────────────────────

    @Test
    fun leftWristDefaultDoesNotMirrorFlick() {
        val bridge = bridge(presetNoArm(wrist = WatchWrist.LEFT))
        val out = bridge.handleEvent(WristFlickEvent(WristFlickDirection.OUT, 1_000L))
        assertEquals(SmartwatchGestureKind.WRIST_FLICK_OUT, out.gesture)
        assertEquals(SmartwatchAction.NEXT_WINDOW, out.action)
        assertEquals(WatchWrist.LEFT, out.wrist)
        val inward = bridge.handleEvent(WristFlickEvent(WristFlickDirection.IN, 2_000L))
        assertEquals(SmartwatchGestureKind.WRIST_FLICK_IN, inward.gesture)
        assertEquals(SmartwatchAction.PREVIOUS_WINDOW, inward.action)
    }

    @Test
    fun leftWristMirrorFlipsFlickDirection() {
        val bridge = bridge(presetNoArm(wrist = WatchWrist.LEFT, mirrorLeftWrist = true))
        val out = bridge.handleEvent(WristFlickEvent(WristFlickDirection.OUT, 1_000L))
        assertEquals(SmartwatchGestureKind.WRIST_FLICK_IN, out.gesture)
        assertEquals(SmartwatchAction.PREVIOUS_WINDOW, out.action)
        val inward = bridge.handleEvent(WristFlickEvent(WristFlickDirection.IN, 2_000L))
        assertEquals(SmartwatchGestureKind.WRIST_FLICK_OUT, inward.gesture)
        assertEquals(SmartwatchAction.NEXT_WINDOW, inward.action)
    }

    @Test
    fun rightWristMirrorFlipsFlickDirectionByDefault() {
        val mirrored = presetNoArm(wrist = WatchWrist.RIGHT)
        assertTrue(mirrored.mirrorRightWrist)
        assertTrue(mirrored.shouldMirror(WatchWrist.RIGHT))
        val mirroredBridge = bridge(mirrored)
        val out = mirroredBridge.handleEvent(WristFlickEvent(WristFlickDirection.OUT, 1_000L))
        assertEquals(SmartwatchGestureKind.WRIST_FLICK_IN, out.gesture)
        assertEquals(SmartwatchAction.PREVIOUS_WINDOW, out.action)

        val rawBridge = bridge(presetNoArm(wrist = WatchWrist.RIGHT, mirrorRightWrist = false))
        val rawOut = rawBridge.handleEvent(WristFlickEvent(WristFlickDirection.OUT, 1_000L))
        assertEquals(SmartwatchGestureKind.WRIST_FLICK_OUT, rawOut.gesture)
        assertEquals(SmartwatchAction.NEXT_WINDOW, rawOut.action)
    }

    @Test
    fun eventWristOverridesPresetWrist() {
        val bridge = bridge(presetNoArm(wrist = WatchWrist.LEFT, mirrorLeftWrist = false, mirrorRightWrist = true))
        val rightEvent = bridge.handleEvent(WristFlickEvent(WristFlickDirection.OUT, 1_000L, wrist = WatchWrist.RIGHT))
        assertTrue(rightEvent.accepted)
        assertEquals(WatchWrist.RIGHT, rightEvent.wrist)
        assertEquals(SmartwatchGestureKind.WRIST_FLICK_IN, rightEvent.gesture)
        assertEquals(SmartwatchAction.PREVIOUS_WINDOW, rightEvent.action)
        val leftEvent = bridge.handleEvent(WristFlickEvent(WristFlickDirection.OUT, 2_000L, wrist = WatchWrist.LEFT))
        assertTrue(leftEvent.accepted)
        assertEquals(WatchWrist.LEFT, leftEvent.wrist)
        assertEquals(SmartwatchGestureKind.WRIST_FLICK_OUT, leftEvent.gesture)
        assertEquals(SmartwatchAction.NEXT_WINDOW, leftEvent.action)
    }

    @Test
    fun leftWristMirrorFlipsCrownDirection() {
        val bridge = bridge(presetNoArm(wrist = WatchWrist.LEFT, mirrorLeftWrist = true))
        val result = bridge.handleEvent(CrownScrollEvent(detents = 1, mode = CrownScrollMode.DIMMING, timestampMs = 1_000L))
        assertTrue(result.accepted)
        assertEquals(-1, result.appliedDetents)
        assertEquals(2f, result.crownValueBefore ?: -1f, 0f)
        assertEquals(1f, result.crownValueAfter ?: -1f, 0f)
        assertEquals(SetElectrochromicDimmingCommand(level = 1, auto = false), result.primaryCommand)
        val tick = result.hapticTicks.single()
        assertEquals(-1, tick.rawDetents)
        assertEquals(-1, tick.detents)
        assertEquals(1f, bridge.state.value.dimmingValue, 0f)
    }

    @Test
    fun rightWristMirrorFlipsCrownDirection() {
        val mirroredBridge = bridge(presetNoArm(wrist = WatchWrist.RIGHT, mirrorRightWrist = true))
        val mirrored = mirroredBridge.handleEvent(CrownScrollEvent(detents = 2, mode = CrownScrollMode.VOLUME, timestampMs = 1_000L))
        assertTrue(mirrored.accepted)
        assertEquals(-2, mirrored.appliedDetents)
        assertEquals(70f, mirrored.crownValueBefore ?: -1f, 0f)
        assertEquals(66f, mirrored.crownValueAfter ?: -1f, 0f)
        assertEquals(AudioControlCommand(volumePercent = 66), mirrored.primaryCommand)
        assertEquals(-2, mirrored.hapticTicks.single().rawDetents)

        val rawBridge = bridge(presetNoArm(wrist = WatchWrist.RIGHT, mirrorRightWrist = false))
        val raw = rawBridge.handleEvent(CrownScrollEvent(detents = 1, mode = CrownScrollMode.DIMMING, timestampMs = 1_000L))
        assertTrue(raw.accepted)
        assertEquals(1, raw.appliedDetents)
        assertEquals(3f, rawBridge.state.value.dimmingValue, 0f)
    }

    // ── Crown scrolling ───────────────────────────────────────────────────────

    @Test
    fun crownDimmingSingleDetentIncreasesLevel() {
        val bridge = bridge(presetNoArm())
        val result = bridge.handleEvent(CrownScrollEvent(detents = 1, mode = CrownScrollMode.DIMMING, timestampMs = 1_000L))
        assertTrue(result.accepted)
        assertTrue(result.isCrownScroll)
        assertEquals(1, result.appliedDetents)
        assertEquals(CrownScrollMode.DIMMING, result.crownMode)
        assertEquals(2f, result.crownValueBefore ?: -1f, 0f)
        assertEquals(3f, result.crownValueAfter ?: -1f, 0f)
        assertEquals(SetElectrochromicDimmingCommand(level = 3, auto = false), result.primaryCommand)
        assertEquals("set_electrochromic_dimming", result.primaryCommand?.name)
        val tick = result.hapticTicks.single()
        assertEquals(CrownTickKind.TICK, tick.kind)
        assertEquals(CrownScrollMode.DIMMING, tick.mode)
        assertEquals(1, tick.detents)
        assertEquals(1, tick.rawDetents)
        assertEquals(0.5f, tick.intensity, 0f)
        assertEquals(8, tick.durationMs)
        assertEquals(2f, tick.valueBefore, 0f)
        assertEquals(3f, tick.valueAfter, 0f)
        assertEquals(1, tick.tickIndex)
        val state = bridge.state.value
        assertEquals(3f, state.dimmingValue, 0f)
        assertEquals(3, state.effectiveDimmingLevel)
        assertEquals(CrownScrollMode.DIMMING, state.lastCrownMode)
        assertEquals(3f, state.lastCrownValue ?: -1f, 0f)
        assertEquals(1, state.lastCrownDetents)
        assertEquals(1, state.crownTicksEmitted)
        assertEquals(1, state.acceptedGestures)
        assertEquals(1, state.totalCommandsEmitted)
        assertEquals(tick, state.lastHapticTick)
        assertNull(state.lastSuppression)
    }

    @Test
    fun crownDimmingNegativeDetentsDecreaseLevel() {
        val bridge = bridge(presetNoArm())
        val result = bridge.handleEvent(CrownScrollEvent(detents = -2, mode = CrownScrollMode.DIMMING, timestampMs = 1_000L))
        assertTrue(result.accepted)
        assertEquals(-2, result.appliedDetents)
        assertEquals(2f, result.crownValueBefore ?: -1f, 0f)
        assertEquals(0f, result.crownValueAfter ?: -1f, 0f)
        assertEquals(SetElectrochromicDimmingCommand(level = 0, auto = false), result.primaryCommand)
        val tick = result.hapticTicks.single()
        assertEquals(CrownTickKind.TICK, tick.kind)
        assertEquals(-2, tick.detents)
        assertEquals(-2, tick.rawDetents)
        assertEquals(0f, bridge.state.value.dimmingValue, 0f)
    }

    @Test
    fun crownDimmingClampsAtMaxAndEmitsEdgeBump() {
        val bridge = bridge(presetNoArm(), workspace = workspace(dimming = 5))
        val result = bridge.handleEvent(CrownScrollEvent(detents = 3, mode = CrownScrollMode.DIMMING, timestampMs = 1_000L))
        assertFalse(result.accepted)
        assertEquals(SuppressionReason.AT_RANGE_LIMIT, result.suppression)
        assertEquals(CrownScrollMode.DIMMING, result.crownMode)
        assertEquals(5f, result.crownValueBefore ?: -1f, 0f)
        assertEquals(5f, result.crownValueAfter ?: -1f, 0f)
        assertEquals(0, result.appliedDetents)
        assertTrue(result.commands.isEmpty())

        val tick = result.hapticTicks.single()
        assertEquals(CrownTickKind.EDGE_BUMP, tick.kind)
        assertEquals(0, tick.detents)
        assertEquals(3, tick.rawDetents)
        assertEquals(0.35f, tick.intensity, 0f)
        assertEquals(16, tick.durationMs)
        assertEquals(5f, tick.valueBefore, 0f)
        assertEquals(5f, tick.valueAfter, 0f)
        assertEquals(1, tick.tickIndex)

        val state = bridge.state.value
        assertEquals(5f, state.dimmingValue, 0f)
        assertEquals(SuppressionReason.AT_RANGE_LIMIT, state.lastSuppression)
        assertEquals(0, state.acceptedGestures)
        assertEquals(1, state.suppressedGestures)
        assertEquals(1, state.crownTicksEmitted)
        assertEquals(0, state.totalCommandsEmitted)
        assertEquals(0, state.lastCrownDetents)
        assertEquals(tick, state.lastHapticTick)
    }

    @Test
    fun crownDimmingClampsAtMinAndEmitsEdgeBump() {
        val bridge = bridge(presetNoArm(), workspace = workspace(dimming = 0))
        val result = bridge.handleEvent(CrownScrollEvent(detents = -2, mode = CrownScrollMode.DIMMING, timestampMs = 1_000L))
        assertFalse(result.accepted)
        assertEquals(SuppressionReason.AT_RANGE_LIMIT, result.suppression)
        assertEquals(0, result.appliedDetents)
        assertEquals(0f, result.crownValueAfter ?: -1f, 0f)
        val tick = result.hapticTicks.single()
        assertEquals(CrownTickKind.EDGE_BUMP, tick.kind)
        assertEquals(-2, tick.rawDetents)
        assertEquals(0.35f, tick.intensity, 0f)
        assertEquals(0f, bridge.state.value.dimmingValue, 0f)
        assertEquals(1, bridge.state.value.suppressedGestures)
    }

    @Test
    fun crownVolumeAdjustsByTwoPercentPerDetent() {
        val bridge = bridge(presetNoArm())
        val up = bridge.handleEvent(CrownScrollEvent(1, CrownScrollMode.VOLUME, 1_000L))
        assertTrue(up.accepted)
        assertEquals(70f, up.crownValueBefore ?: -1f, 0f)
        assertEquals(72f, up.crownValueAfter ?: -1f, 0f)
        assertEquals(AudioControlCommand(volumePercent = 72), up.primaryCommand)
        assertEquals("audio_control", up.primaryCommand?.name)

        val bigger = bridge.handleEvent(CrownScrollEvent(2, CrownScrollMode.VOLUME, 2_000L))
        assertTrue(bigger.accepted)
        assertEquals(72f, bigger.crownValueBefore ?: -1f, 0f)
        assertEquals(76f, bigger.crownValueAfter ?: -1f, 0f)
        assertEquals(AudioControlCommand(volumePercent = 76), bigger.primaryCommand)

        val down = bridge.handleEvent(CrownScrollEvent(-3, CrownScrollMode.VOLUME, 3_000L))
        assertTrue(down.accepted)
        assertEquals(76f, down.crownValueBefore ?: -1f, 0f)
        assertEquals(70f, down.crownValueAfter ?: -1f, 0f)
        assertEquals(AudioControlCommand(volumePercent = 70), down.primaryCommand)
        assertEquals(70f, bridge.state.value.volumeValue, 0f)
        assertEquals(3, bridge.state.value.acceptedGestures)
        assertEquals(3, bridge.state.value.totalCommandsEmitted)
    }

    @Test
    fun crownVolumeClampsAtMaximum() {
        val bridge = bridge(presetNoArm(), workspace = workspace(volumePercent = 98))
        val up = bridge.handleEvent(CrownScrollEvent(5, CrownScrollMode.VOLUME, 1_000L))
        assertTrue(up.accepted)
        assertEquals(100f, up.crownValueAfter ?: -1f, 0f)
        assertEquals(AudioControlCommand(volumePercent = 100), up.primaryCommand)
        assertEquals(100f, bridge.state.value.volumeValue, 0f)

        val over = bridge.handleEvent(CrownScrollEvent(1, CrownScrollMode.VOLUME, 2_000L))
        assertFalse(over.accepted)
        assertEquals(SuppressionReason.AT_RANGE_LIMIT, over.suppression)
        assertEquals(CrownTickKind.EDGE_BUMP, over.hapticTicks.single().kind)
        assertEquals(100f, bridge.state.value.volumeValue, 0f)
    }

    @Test
    fun crownCurvatureAdjustsAndUsesActiveLayout() {
        val bridge = bridge(
            presetNoArm(),
            workspace = workspace(mode = AuraMode.IMAX_CINEMA, layout = WorkspaceLayout.CINEMA_HERO, curvatureDeg = 42f),
        )
        val result = bridge.handleEvent(CrownScrollEvent(1, CrownScrollMode.CURVATURE, 1_000L))
        assertTrue(result.accepted)
        assertEquals(CrownScrollMode.CURVATURE, result.crownMode)
        assertEquals(42f, result.crownValueBefore ?: -1f, 0f)
        assertEquals(44f, result.crownValueAfter ?: -1f, 0f)
        assertEquals(
            ArrangeWorkspaceCommand(layout = WorkspaceLayout.CINEMA_HERO, curvatureDeg = 44f),
            result.primaryCommand,
        )
        assertEquals("arrange_workspace", result.primaryCommand?.name)
        assertEquals(44f, bridge.state.value.curvatureValue, 0f)

        val defaultBridge = bridge(presetNoArm())
        val defaultResult = defaultBridge.handleEvent(CrownScrollEvent(-1, CrownScrollMode.CURVATURE, 1_000L))
        assertTrue(defaultResult.accepted)
        assertEquals(24f, defaultResult.crownValueBefore ?: -1f, 0f)
        assertEquals(22f, defaultResult.crownValueAfter ?: -1f, 0f)
        assertEquals(
            ArrangeWorkspaceCommand(layout = WorkspaceLayout.PANORAMIC_ARC, curvatureDeg = 22f),
            defaultResult.primaryCommand,
        )
    }

    @Test
    fun crownCurvatureClampsAtFiftyDegrees() {
        val bridge = bridge(presetNoArm(), workspace = workspace(curvatureDeg = 49f))
        val up = bridge.handleEvent(CrownScrollEvent(1, CrownScrollMode.CURVATURE, 1_000L))
        assertTrue(up.accepted)
        assertEquals(50f, up.crownValueAfter ?: -1f, 0f)
        assertEquals(
            ArrangeWorkspaceCommand(layout = WorkspaceLayout.PANORAMIC_ARC, curvatureDeg = 50f),
            up.primaryCommand,
        )
        val over = bridge.handleEvent(CrownScrollEvent(1, CrownScrollMode.CURVATURE, 2_000L))
        assertFalse(over.accepted)
        assertEquals(SuppressionReason.AT_RANGE_LIMIT, over.suppression)
        assertEquals(CrownTickKind.EDGE_BUMP, over.hapticTicks.single().kind)
        assertEquals(50f, bridge.state.value.curvatureValue, 0f)

        val zeroBridge = bridge(presetNoArm(), workspace = workspace(curvatureDeg = 0f))
        val down = zeroBridge.handleEvent(CrownScrollEvent(-1, CrownScrollMode.CURVATURE, 1_000L))
        assertFalse(down.accepted)
        assertEquals(SuppressionReason.AT_RANGE_LIMIT, down.suppression)
    }

    @Test
    fun crownPageScrollEmitsSeekCommands() {
        val bridge = bridge(presetNoArm())
        val forward = bridge.handleEvent(CrownScrollEvent(2, CrownScrollMode.PAGE_SCROLL, 1_000L))
        assertTrue(forward.accepted)
        assertEquals(CrownScrollMode.PAGE_SCROLL, forward.crownMode)
        assertEquals(0f, forward.crownValueBefore ?: -1f, 0f)
        assertEquals(2f, forward.crownValueAfter ?: -1f, 0f)
        assertEquals(MediaControlCommand(action = MediaAction.SEEK_FORWARD, seconds = 6f), forward.primaryCommand)
        assertEquals("media_control", forward.primaryCommand?.name)
        val tick = forward.hapticTicks.single()
        assertEquals(CrownTickKind.TICK, tick.kind)
        assertEquals(CrownScrollMode.PAGE_SCROLL, tick.mode)
        assertEquals(2, tick.detents)
        assertEquals(2, tick.rawDetents)

        val backward = bridge.handleEvent(CrownScrollEvent(-3, CrownScrollMode.PAGE_SCROLL, 2_000L))
        assertTrue(backward.accepted)
        assertEquals(2f, backward.crownValueBefore ?: -1f, 0f)
        assertEquals(-1f, backward.crownValueAfter ?: -1f, 0f)
        assertEquals(MediaControlCommand(action = MediaAction.SEEK_BACK, seconds = 9f), backward.primaryCommand)
        assertEquals(-3, backward.appliedDetents)
        assertEquals(-1f, bridge.state.value.pageScrollOffset, 0f)
    }

    @Test
    fun crownPageScrollIsUnbounded() {
        val bridge = bridge(presetNoArm())
        bridge.handleEvent(CrownScrollEvent(4, CrownScrollMode.PAGE_SCROLL, 1_000L))
        val back = bridge.handleEvent(CrownScrollEvent(-10, CrownScrollMode.PAGE_SCROLL, 2_000L))
        assertTrue(back.accepted)
        assertEquals(-6f, back.crownValueAfter ?: 0f, 0f)
        assertEquals(MediaControlCommand(action = MediaAction.SEEK_BACK, seconds = 30f), back.primaryCommand)
        // Page scroll is unbounded, so it never produces an edge bump.
        assertTrue(back.hapticTicks.single().kind == CrownTickKind.TICK)
        assertEquals(-6f, bridge.state.value.pageScrollOffset, 0f)
    }

    @Test
    fun crownZeroDetentsIsSuppressed() {
        val bridge = bridge(presetNoArm())
        val result = bridge.handleEvent(CrownScrollEvent(0, CrownScrollMode.VOLUME, 1_000L))
        assertFalse(result.accepted)
        assertEquals(SuppressionReason.ZERO_DETENTS, result.suppression)
        assertEquals(CrownScrollMode.VOLUME, result.crownMode)
        assertTrue(result.hapticTicks.isEmpty())
        assertTrue(result.commands.isEmpty())
        assertNull(result.crownValueBefore)
        assertNull(result.crownValueAfter)
        val state = bridge.state.value
        assertEquals(1, state.suppressedGestures)
        assertEquals(0, state.acceptedGestures)
        assertEquals(CrownScrollMode.VOLUME, state.lastCrownMode)
        assertEquals(0, state.crownTicksEmitted)
        assertNull(state.lastHapticTick)
        assertEquals(70f, state.volumeValue, 0f)
        assertEquals(0, state.totalCommandsEmitted)
    }

    @Test
    fun crownRequiresArmedWrist() {
        val bridge = bridge(presetNoArm(requireArmRaise = true))
        val rejected = bridge.handleEvent(CrownScrollEvent(1, CrownScrollMode.DIMMING, 1_400L))
        assertFalse(rejected.accepted)
        assertEquals(SuppressionReason.ARM_NOT_RAISED, rejected.suppression)
        assertTrue(rejected.hapticTicks.isEmpty())
        assertTrue(rejected.commands.isEmpty())
        assertEquals(2f, bridge.state.value.dimmingValue, 0f)
        assertEquals(1, bridge.state.value.suppressedGestures)
        assertEquals(0, bridge.state.value.crownTicksEmitted)

        armBridge(bridge)
        val accepted = bridge.handleEvent(CrownScrollEvent(1, CrownScrollMode.DIMMING, 1_400L))
        assertTrue(accepted.accepted)
        assertEquals(3f, accepted.crownValueAfter ?: -1f, 0f)
        assertEquals(1, bridge.state.value.acceptedGestures)
        assertEquals(1, bridge.state.value.crownTicksEmitted)
    }

    @Test
    fun crownRejectsMovingWrist() {
        val bridge = bridge(presetNoArm(requireArmRaise = true))
        assertFalse(bridge.onWristMotion(WristMotionSample(1_000L, 75f, 60f, 0.02f)))
        val result = bridge.handleEvent(CrownScrollEvent(1, CrownScrollMode.DIMMING, 1_000L))
        assertFalse(result.accepted)
        assertEquals(SuppressionReason.ARM_NOT_STILL, result.suppression)
        assertTrue(result.hapticTicks.isEmpty())
        assertEquals(2f, bridge.state.value.dimmingValue, 0f)
        assertEquals(0, bridge.state.value.crownTicksEmitted)
    }

    @Test
    fun crownDetentsAreClampedPerEvent() {
        val bridge = bridge(presetNoArm().copy(maxDetentsPerEvent = 4))
        val up = bridge.handleEvent(CrownScrollEvent(50, CrownScrollMode.VOLUME, 1_000L))
        assertTrue(up.accepted)
        assertEquals(4, up.appliedDetents)
        assertEquals(70f, up.crownValueBefore ?: -1f, 0f)
        assertEquals(78f, up.crownValueAfter ?: -1f, 0f)
        val tick = up.hapticTicks.single()
        assertEquals(4, tick.rawDetents)
        assertEquals(4, tick.detents)
        assertEquals(CrownTickKind.TICK, tick.kind)

        val down = bridge.handleEvent(CrownScrollEvent(-50, CrownScrollMode.VOLUME, 2_000L))
        assertTrue(down.accepted)
        assertEquals(-4, down.appliedDetents)
        assertEquals(78f, down.crownValueBefore ?: -1f, 0f)
        assertEquals(70f, down.crownValueAfter ?: -1f, 0f)
        assertEquals(-4, down.hapticTicks.single().rawDetents)
    }

    @Test
    fun crownBurstStartDoesNotAccelerate() {
        val single = bridge(presetNoArm())
        val one = single.handleEvent(CrownScrollEvent(1, CrownScrollMode.VOLUME, 1_000L))
        assertTrue(one.accepted)
        assertEquals(1, one.appliedDetents)
        assertEquals(72f, one.crownValueAfter ?: -1f, 0f)
        assertEquals(CrownTickKind.TICK, one.hapticTicks.single().kind)
        assertEquals(1_000f / 220f, single.state.value.crownVelocityDps, 0.001f)

        val multi = bridge(presetNoArm())
        val three = multi.handleEvent(CrownScrollEvent(3, CrownScrollMode.VOLUME, 1_000L))
        assertEquals(3, three.appliedDetents)
        assertEquals(76f, three.crownValueAfter ?: -1f, 0f)
        val tick = three.hapticTicks.single()
        assertEquals(CrownTickKind.TICK, tick.kind)
        assertEquals(3, tick.detents)
        assertEquals(3, tick.rawDetents)
        assertEquals(8, tick.durationMs)
        assertEquals(0.5f, tick.intensity, 0f)
    }

    @Test
    fun crownRapidScrollAcceleratesSecondDetent() {
        val bridge = bridge(presetNoArm())
        val first = bridge.handleEvent(CrownScrollEvent(1, CrownScrollMode.VOLUME, 10_000L))
        assertTrue(first.accepted)
        assertEquals(1, first.appliedDetents)
        assertEquals(72f, first.crownValueAfter ?: -1f, 0f)
        val firstTick = first.hapticTicks.single()
        assertEquals(CrownTickKind.TICK, firstTick.kind)
        assertEquals(1, firstTick.tickIndex)
        assertEquals(0.5f, firstTick.intensity, 0f)
        assertEquals(8, firstTick.durationMs)
        assertEquals(1_000f / 220f, bridge.state.value.crownVelocityDps, 0.001f)

        val second = bridge.handleEvent(CrownScrollEvent(1, CrownScrollMode.VOLUME, 10_040L))
        assertTrue(second.accepted)
        assertEquals(2, second.appliedDetents)
        assertEquals(72f, second.crownValueBefore ?: -1f, 0f)
        assertEquals(76f, second.crownValueAfter ?: -1f, 0f)
        assertEquals(AudioControlCommand(volumePercent = 76), second.primaryCommand)
        val secondTick = second.hapticTicks.single()
        assertEquals(CrownTickKind.ACCELERATED_TICK, secondTick.kind)
        assertEquals(1, secondTick.rawDetents)
        assertEquals(2, secondTick.detents)
        assertEquals(2, secondTick.tickIndex)
        assertEquals(10, secondTick.durationMs)
        assertTrue(secondTick.intensity > 0.5f)
        assertTrue(secondTick.intensity <= 1f)
        assertEquals(0.6575f, secondTick.intensity, 0.002f)
        assertEquals(76f, bridge.state.value.volumeValue, 0f)
        assertEquals(2, bridge.state.value.crownTicksEmitted)
        assertEquals(2, bridge.state.value.totalCommandsEmitted)
    }

    @Test
    fun crownSlowTicksDoNotAccelerate() {
        val bridge = bridge(presetNoArm())
        val first = bridge.handleEvent(CrownScrollEvent(1, CrownScrollMode.VOLUME, 1_000L))
        assertEquals(72f, first.crownValueAfter ?: -1f, 0f)
        val second = bridge.handleEvent(CrownScrollEvent(1, CrownScrollMode.VOLUME, 1_100L))
        assertTrue(second.accepted)
        assertEquals(1, second.appliedDetents)
        assertEquals(74f, second.crownValueAfter ?: -1f, 0f)
        val tick = second.hapticTicks.single()
        assertEquals(CrownTickKind.TICK, tick.kind)
        assertEquals(0.5f, tick.intensity, 0f)
        assertEquals(8, tick.durationMs)
        assertEquals(7.8182f, bridge.state.value.crownVelocityDps, 0.01f)
        assertTrue(bridge.state.value.crownVelocityDps < 8f)
    }

    @Test
    fun crownAccelerationCanBeDisabled() {
        val bridge = bridge(presetNoArm().copy(crownAccelerationEnabled = false))
        bridge.handleEvent(CrownScrollEvent(1, CrownScrollMode.VOLUME, 10_000L))
        val second = bridge.handleEvent(CrownScrollEvent(1, CrownScrollMode.VOLUME, 10_001L))
        assertTrue(second.accepted)
        assertEquals(1, second.appliedDetents)
        assertEquals(74f, second.crownValueAfter ?: -1f, 0f)
        val tick = second.hapticTicks.single()
        assertEquals(CrownTickKind.TICK, tick.kind)
        assertEquals(0.5f, tick.intensity, 0f)
        assertEquals(8, tick.durationMs)
        assertTrue(bridge.state.value.crownVelocityDps > 500f)
    }

    @Test
    fun crownAccelerationIsCappedAtMax() {
        val bridge = bridge(presetNoArm())
        val first = bridge.handleEvent(CrownScrollEvent(1, CrownScrollMode.VOLUME, 1_000L))
        assertEquals(1, first.appliedDetents)
        val second = bridge.handleEvent(CrownScrollEvent(1, CrownScrollMode.VOLUME, 1_001L))
        assertTrue(second.accepted)
        assertEquals(3, second.appliedDetents)
        assertEquals(78f, second.crownValueAfter ?: -1f, 0f)
        val secondTick = second.hapticTicks.single()
        assertEquals(CrownTickKind.ACCELERATED_TICK, secondTick.kind)
        assertEquals(3, secondTick.detents)
        assertEquals(1f, secondTick.intensity, 0f)
        assertEquals(12, secondTick.durationMs)
        assertEquals(2, secondTick.tickIndex)

        val third = bridge.handleEvent(CrownScrollEvent(1, CrownScrollMode.VOLUME, 1_002L))
        assertEquals(3, third.appliedDetents)
        assertEquals(84f, third.crownValueAfter ?: -1f, 0f)
        assertEquals(1f, third.hapticTicks.single().intensity, 0f)
        assertEquals(12, third.hapticTicks.single().durationMs)
        assertTrue(bridge.state.value.crownVelocityDps > 100f)
    }

    @Test
    fun crownVelocityResetsAfterIdleGap() {
        val bridge = bridge(presetNoArm())
        bridge.handleEvent(CrownScrollEvent(1, CrownScrollMode.VOLUME, 1_000L))
        val accelerated = bridge.handleEvent(CrownScrollEvent(1, CrownScrollMode.VOLUME, 1_040L))
        assertEquals(2, accelerated.appliedDetents)
        assertEquals(76f, accelerated.crownValueAfter ?: -1f, 0f)

        // Gap of 221ms > crownIdleResetMs (220ms) starts a fresh burst.
        val fresh = bridge.handleEvent(CrownScrollEvent(1, CrownScrollMode.VOLUME, 1_261L))
        assertTrue(fresh.accepted)
        assertEquals(1, fresh.appliedDetents)
        assertEquals(78f, fresh.crownValueAfter ?: -1f, 0f)
        val tick = fresh.hapticTicks.single()
        assertEquals(CrownTickKind.TICK, tick.kind)
        assertEquals(0.5f, tick.intensity, 0f)
        assertEquals(3, tick.tickIndex)
        assertEquals(1_000f / 220f, bridge.state.value.crownVelocityDps, 0.001f)
    }

    @Test
    fun crownSameTimestampEventsTreatedAsBurstStart() {
        val bridge = bridge(presetNoArm())
        bridge.handleEvent(CrownScrollEvent(1, CrownScrollMode.VOLUME, 5_000L))
        val second = bridge.handleEvent(CrownScrollEvent(1, CrownScrollMode.VOLUME, 5_000L))
        assertTrue(second.accepted)
        assertEquals(1, second.appliedDetents)
        assertEquals(74f, second.crownValueAfter ?: -1f, 0f)
        assertEquals(CrownTickKind.TICK, second.hapticTicks.single().kind)
        assertEquals(1_000f / 220f, bridge.state.value.crownVelocityDps, 0.001f)
    }

    @Test
    fun crownMaxAccelerationOneNeverAccelerates() {
        val bridge = bridge(presetNoArm().copy(crownMaxAcceleration = 1f))
        val first = bridge.handleEvent(CrownScrollEvent(1, CrownScrollMode.VOLUME, 10_000L))
        val second = bridge.handleEvent(CrownScrollEvent(1, CrownScrollMode.VOLUME, 10_001L))
        val third = bridge.handleEvent(CrownScrollEvent(1, CrownScrollMode.VOLUME, 10_002L))
        assertEquals(1, first.appliedDetents)
        assertEquals(1, second.appliedDetents)
        assertEquals(1, third.appliedDetents)
        assertEquals(76f, third.crownValueAfter ?: -1f, 0f)
        assertEquals(CrownTickKind.TICK, second.hapticTicks.single().kind)
        assertEquals(CrownTickKind.TICK, third.hapticTicks.single().kind)
        assertEquals(0.5f, third.hapticTicks.single().intensity, 0f)
        assertEquals(8, third.hapticTicks.single().durationMs)
    }

    @Test
    fun crownHapticsDisabledEmitsNoTicks() {
        val bridge = bridge(presetNoArm().copy(hapticTickEnabled = false))
        val accepted = bridge.handleEvent(CrownScrollEvent(1, CrownScrollMode.DIMMING, 1_000L))
        assertTrue(accepted.accepted)
        assertTrue(accepted.hapticTicks.isEmpty())
        assertEquals(SetElectrochromicDimmingCommand(level = 3, auto = false), accepted.primaryCommand)
        assertEquals(3f, bridge.state.value.dimmingValue, 0f)
        assertEquals(0, bridge.state.value.crownTicksEmitted)
        assertNull(bridge.state.value.lastHapticTick)

        val edgeBridge = bridge(
            presetNoArm().copy(hapticTickEnabled = false),
            workspace = workspace(dimming = 5),
        )
        val edge = edgeBridge.handleEvent(CrownScrollEvent(1, CrownScrollMode.DIMMING, 1_000L))
        assertFalse(edge.accepted)
        assertEquals(SuppressionReason.AT_RANGE_LIMIT, edge.suppression)
        assertTrue(edge.hapticTicks.isEmpty())
        assertEquals(0, edgeBridge.state.value.crownTicksEmitted)
        assertNull(edgeBridge.state.value.lastHapticTick)
    }

    @Test
    fun crownTickIndexIncrementsAcrossModes() {
        val bridge = bridge(presetNoArm())
        val dimming = bridge.handleEvent(CrownScrollEvent(1, CrownScrollMode.DIMMING, 1_000L))
        val volume = bridge.handleEvent(CrownScrollEvent(1, CrownScrollMode.VOLUME, 2_000L))
        val curvature = bridge.handleEvent(CrownScrollEvent(1, CrownScrollMode.CURVATURE, 3_000L))
        assertEquals(1, dimming.hapticTicks.single().tickIndex)
        assertEquals(2, volume.hapticTicks.single().tickIndex)
        assertEquals(3, curvature.hapticTicks.single().tickIndex)
        assertEquals(CrownScrollMode.CURVATURE, curvature.hapticTicks.single().mode)

        val state = bridge.state.value
        assertEquals(3, state.crownTicksEmitted)
        assertEquals(3, state.acceptedGestures)
        assertEquals(3, state.totalCommandsEmitted)
        assertEquals(3f, state.dimmingValue, 0f)
        assertEquals(72f, state.volumeValue, 0f)
        assertEquals(26f, state.curvatureValue, 0f)
        assertEquals(CrownScrollMode.CURVATURE, state.lastCrownMode)
        assertEquals(26f, state.lastCrownValue ?: -1f, 0f)
        assertEquals(3, state.lastHapticTick?.tickIndex)
    }

    @Test
    fun crownEdgeBumpDoesNotIncrementAcceptedOrCommands() {
        val bridge = bridge(presetNoArm(), workspace = workspace(dimming = 5))
        val first = bridge.handleEvent(CrownScrollEvent(1, CrownScrollMode.DIMMING, 1_000L))
        val second = bridge.handleEvent(CrownScrollEvent(1, CrownScrollMode.DIMMING, 2_000L))
        assertFalse(first.accepted)
        assertFalse(second.accepted)
        val state = bridge.state.value
        assertEquals(0, state.acceptedGestures)
        assertEquals(2, state.suppressedGestures)
        assertEquals(0, state.totalCommandsEmitted)
        assertEquals(2, state.crownTicksEmitted)
        assertEquals(2, state.lastHapticTick?.tickIndex)
        assertEquals(CrownTickKind.EDGE_BUMP, state.lastHapticTick?.kind)
    }

    // ── Watch companion telemetry mirror ──────────────────────────────────────

    @Test
    fun watchStatusPayloadFromWorkspaceMapsFields() {
        val ws = workspace(
            mode = AuraMode.HYPER_GAMING,
            layout = WorkspaceLayout.GAMING_COCKPIT,
            curvatureDeg = 30f,
            dimming = 4,
            refreshHz = 120,
            volumePercent = 64,
            nowPlayingTitle = "Blood Hunt OST",
            isPlaying = true,
        )
        val payload = WatchStatusPayload.fromWorkspace(
            workspace = ws,
            puckBatteryPercent = 87,
            puckCharging = true,
            sequence = 3,
            timestampMs = 1_700_000_000_000L,
        )
        assertEquals(AuraMode.HYPER_GAMING, payload.auraMode)
        assertEquals(4, payload.dimmingLevel)
        assertEquals(87, payload.puckBatteryPercent)
        assertEquals(120, payload.refreshHz)
        assertEquals("Blood Hunt OST", payload.nowPlayingTitle)
        assertTrue(payload.isPlaying)
        assertEquals(64, payload.volumePercent)
        assertEquals(30f, payload.curvatureDeg, 0f)
        assertTrue(payload.puckCharging)
        assertEquals(3, payload.sequence)
        assertEquals(1_700_000_000_000L, payload.timestampMs)
        val encoded = payload.encode()
        assertTrue(encoded.size < 256)
        assertEquals(payload, WatchStatusPayload.decode(encoded))
    }

    @Test
    fun watchStatusPayloadEncodesExactHeaderLayout() {
        val payload = WatchStatusPayload(
            auraMode = AuraMode.SPATIAL_PARTY,
            dimmingLevel = 3,
            puckBatteryPercent = 42,
            refreshHz = 90,
            nowPlayingTitle = "Dune",
            isPlaying = true,
            volumePercent = 55,
            curvatureDeg = 18f,
            puckCharging = true,
            sequence = 7,
            timestampMs = 1_700_000_000_000L,
        )
        val bytes = payload.encode()
        assertEquals(20, bytes.size)
        assertEquals(0xBA, bytes[0].toInt() and 0xFF)
        assertEquals(0x01, bytes[1].toInt() and 0xFF)
        assertEquals(4, bytes[2].toInt() and 0xFF)
        assertEquals(3, bytes[3].toInt() and 0xFF)
        assertEquals(42, bytes[4].toInt() and 0xFF)
        assertEquals(90, bytes[5].toInt() and 0xFF)
        assertEquals(55, bytes[6].toInt() and 0xFF)
        assertEquals(0x03, bytes[7].toInt() and 0xFF)
        assertEquals(18, bytes[8].toInt() and 0xFF)
        assertEquals(0x00, bytes[9].toInt() and 0xFF)
        assertEquals(0xF1, bytes[10].toInt() and 0xFF)
        assertEquals(0x53, bytes[11].toInt() and 0xFF)
        assertEquals(0x65, bytes[12].toInt() and 0xFF)
        assertEquals(7, bytes[13].toInt() and 0xFF)
        assertEquals(4, bytes[14].toInt() and 0xFF)
        assertEquals("Dune", String(bytes, 15, 4, Charsets.UTF_8))
        assertEquals(
            WatchStatusPayloadCodec.crc8(bytes, 0, bytes.size - 1),
            bytes[bytes.size - 1].toInt() and 0xFF,
        )
    }

    @Test
    fun watchStatusPayloadRoundTrips() {
        val payload = WatchStatusPayload(
            auraMode = AuraMode.FOCUS_POD,
            dimmingLevel = 5,
            puckBatteryPercent = 0,
            refreshHz = 90,
            nowPlayingTitle = "Interstellar — Main Theme",
            isPlaying = false,
            volumePercent = 100,
            curvatureDeg = 42f,
            puckCharging = false,
            sequence = 255,
            timestampMs = 1_700_000_000_000L,
        )
        val encoded = payload.encode()
        val decoded = WatchStatusPayload.decode(encoded)
        assertEquals(payload.sanitized(), decoded)
        assertEquals(payload, decoded)
        assertEquals(AuraMode.FOCUS_POD, decoded.auraMode)
        assertEquals("Interstellar — Main Theme", decoded.nowPlayingTitle)
        assertEquals(255, decoded.sequence)
    }

    @Test
    fun watchStatusPayloadEncodedSizeStaysUnder256Bytes() {
        val titles = listOf("", "A", "A".repeat(200), "🎬".repeat(50), "血".repeat(100))
        for (title in titles) {
            val bytes = WatchStatusPayload(nowPlayingTitle = title).encode()
            assertTrue(bytes.size <= WatchStatusPayloadCodec.MAX_ENCODED_BYTES)
            assertTrue(bytes.size < 256)
            assertTrue(bytes.size < WatchStatusPayloadCodec.BLE_NOTIFICATION_LIMIT_BYTES)
            assertTrue(WatchStatusPayloadCodec.isWithinBleLimit(bytes))
            assertNotNull(WatchStatusPayloadCodec.decodeOrNull(bytes))
        }
    }

    @Test
    fun watchStatusTitleTruncatedTo48AsciiBytes() {
        val bytes = WatchStatusPayload(nowPlayingTitle = "A".repeat(200)).encode()
        assertEquals(64, bytes.size)
        assertEquals(48, bytes[14].toInt() and 0xFF)
        val decoded = WatchStatusPayload.decode(bytes)
        assertEquals("A".repeat(48), decoded.nowPlayingTitle)
        assertEquals(48, decoded.nowPlayingTitle.toByteArray(Charsets.UTF_8).size)
    }

    @Test
    fun watchStatusTitleTruncatesMultibyteUtf8Safely() {
        val title = "A" + "🎬".repeat(20)
        assertEquals(81, title.toByteArray(Charsets.UTF_8).size)
        val bytes = WatchStatusPayload(nowPlayingTitle = title).encode()
        assertEquals(61, bytes.size)
        assertEquals(45, bytes[14].toInt() and 0xFF)
        val decoded = WatchStatusPayload.decode(bytes)
        val expected = "A" + "🎬".repeat(11)
        assertEquals(expected, decoded.nowPlayingTitle)
        assertEquals(45, decoded.nowPlayingTitle.toByteArray(Charsets.UTF_8).size)
        assertFalse(decoded.nowPlayingTitle.contains('\uFFFD'))
        assertTrue(WatchStatusPayloadCodec.truncateUtf8(title, 48).size == 45)
        // Re-encoding the decoded title is stable.
        assertEquals(decoded.nowPlayingTitle, WatchStatusPayload.decode(decoded.encode()).nowPlayingTitle)
    }

    @Test
    fun watchStatusTitleTruncatesCjkSafely() {
        val title = "血".repeat(30)
        val decoded = WatchStatusPayload.decode(WatchStatusPayload(nowPlayingTitle = title).encode())
        assertEquals("血".repeat(16), decoded.nowPlayingTitle)
        assertEquals(48, decoded.nowPlayingTitle.toByteArray(Charsets.UTF_8).size)
    }

    @Test
    fun watchStatusSanitizesControlCharacters() {
        val payload = WatchStatusPayload(nowPlayingTitle = "  Hello\nWorld\u0000  ")
        assertEquals("Hello World", payload.sanitized().nowPlayingTitle)
        val bytes = payload.encode()
        assertEquals(11, bytes[14].toInt() and 0xFF)
        assertEquals("Hello World", WatchStatusPayload.decode(bytes).nowPlayingTitle)
        assertEquals("A B", WatchStatusPayload(nowPlayingTitle = "A\tB").sanitized().nowPlayingTitle)
        assertEquals("", WatchStatusPayload(nowPlayingTitle = "\u0007\u0000").sanitized().nowPlayingTitle)
    }

    @Test
    fun watchStatusSanitizesNumericFieldsAndSequence() {
        val payload = WatchStatusPayload(
            dimmingLevel = 9,
            puckBatteryPercent = 150,
            refreshHz = 300,
            volumePercent = -5,
            curvatureDeg = 99f,
            sequence = 300,
            timestampMs = -50L,
        )
        val sanitized = payload.sanitized()
        assertEquals(5, sanitized.dimmingLevel)
        assertEquals(100, sanitized.puckBatteryPercent)
        assertEquals(255, sanitized.refreshHz)
        assertEquals(0, sanitized.volumePercent)
        assertEquals(50f, sanitized.curvatureDeg, 0f)
        assertEquals(44, sanitized.sequence)
        assertEquals(0L, sanitized.timestampMs)
        assertEquals(sanitized, WatchStatusPayload.decode(payload.encode()))

        assertEquals(0, WatchStatusPayload(puckBatteryPercent = -3).sanitized().puckBatteryPercent)
        assertEquals(0, WatchStatusPayload(dimmingLevel = -1).sanitized().dimmingLevel)
        assertEquals(0f, WatchStatusPayload(curvatureDeg = Float.NaN).sanitized().curvatureDeg, 0f)
        assertEquals(0f, WatchStatusPayload(curvatureDeg = -10f).sanitized().curvatureDeg, 0f)
    }

    @Test
    fun watchStatusTimestampIsSecondResolution() {
        val decoded = WatchStatusPayload.decode(WatchStatusPayload(timestampMs = 1_700_000_000_999L).encode())
        assertEquals(1_700_000_000_000L, decoded.timestampMs)
        val exact = WatchStatusPayload.decode(WatchStatusPayload(timestampMs = 1_700_000_000_000L).encode())
        assertEquals(1_700_000_000_000L, exact.timestampMs)
        val zero = WatchStatusPayload.decode(WatchStatusPayload(timestampMs = 999L).encode())
        assertEquals(0L, zero.timestampMs)
    }

    @Test
    fun watchStatusEncodesEmptyTitle() {
        val payload = WatchStatusPayload(nowPlayingTitle = "")
        val bytes = payload.encode()
        assertEquals(16, bytes.size)
        assertEquals(0, bytes[14].toInt() and 0xFF)
        assertEquals("", WatchStatusPayload.decode(bytes).nowPlayingTitle)
        assertEquals(15, WatchStatusPayloadCodec.HEADER_BYTES)
        assertEquals(1, WatchStatusPayloadCodec.CHECKSUM_BYTES)
        assertTrue(WatchStatusPayloadCodec.isWithinBleLimit(bytes))
    }

    @Test
    fun watchStatusDecodeRejectsBadMagicAndVersion() {
        val valid = WatchStatusPayload(nowPlayingTitle = "Test").encode()
        val badMagic = valid.copyOf().also { it[0] = 0x00 }
        assertThrows(WatchStatusPayloadException::class.java) { WatchStatusPayload.decode(badMagic) }
        val badVersion = valid.copyOf().also { it[1] = 0x02 }
        assertThrows(WatchStatusPayloadException::class.java) { WatchStatusPayload.decode(badVersion) }
    }

    @Test
    fun watchStatusDecodeRejectsTruncatedAndOversized() {
        val valid = WatchStatusPayload(nowPlayingTitle = "Test").encode()
        assertThrows(WatchStatusPayloadException::class.java) { WatchStatusPayload.decode(valid.copyOf(valid.size - 1)) }
        assertThrows(WatchStatusPayloadException::class.java) { WatchStatusPayload.decode(valid.copyOf(5)) }
        assertThrows(WatchStatusPayloadException::class.java) { WatchStatusPayload.decode(ByteArray(0)) }
        assertThrows(WatchStatusPayloadException::class.java) { WatchStatusPayload.decode(ByteArray(256)) }
        assertThrows(WatchStatusPayloadException::class.java) { WatchStatusPayload.decode(ByteArray(300)) }
        assertThrows(WatchStatusPayloadException::class.java) { WatchStatusPayload.decode(valid + byteArrayOf(0)) }
    }

    @Test
    fun watchStatusDecodeRejectsBadChecksum() {
        val valid = WatchStatusPayload(nowPlayingTitle = "Test").encode()
        val flippedChecksum = valid.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 0xFF).toByte() }
        assertThrows(WatchStatusPayloadException::class.java) { WatchStatusPayload.decode(flippedChecksum) }
        val tamperedTitle = valid.copyOf().also { it[15] = 'X'.code.toByte() }
        assertThrows(WatchStatusPayloadException::class.java) { WatchStatusPayload.decode(tamperedTitle) }
        val zeroed = ByteArray(valid.size)
        assertThrows(WatchStatusPayloadException::class.java) { WatchStatusPayload.decode(zeroed) }
    }

    @Test
    fun watchStatusDecodeRejectsReservedFlags() {
        val valid = WatchStatusPayload(nowPlayingTitle = "Test").encode()
        val reserved = valid.copyOf().also { it[7] = 0x80.toByte() }.withRecomputedChecksum()
        val error = assertThrows(WatchStatusPayloadException::class.java) { WatchStatusPayload.decode(reserved) }
        assertTrue(error.message!!.contains("Reserved"))
        val anotherReserved = valid.copyOf().also { it[7] = 0x04 }.withRecomputedChecksum()
        assertThrows(WatchStatusPayloadException::class.java) { WatchStatusPayload.decode(anotherReserved) }
    }

    @Test
    fun watchStatusDecodeRejectsOutOfRangeFields() {
        val valid = WatchStatusPayload(nowPlayingTitle = "").encode()
        fun mutated(index: Int, value: Int): ByteArray =
            valid.copyOf().also { it[index] = value.toByte() }.withRecomputedChecksum()

        assertThrows(WatchStatusPayloadException::class.java) { WatchStatusPayload.decode(mutated(2, 9)) }
        assertThrows(WatchStatusPayloadException::class.java) { WatchStatusPayload.decode(mutated(3, 6)) }
        assertThrows(WatchStatusPayloadException::class.java) { WatchStatusPayload.decode(mutated(4, 101)) }
        assertThrows(WatchStatusPayloadException::class.java) { WatchStatusPayload.decode(mutated(6, 101)) }
        assertThrows(WatchStatusPayloadException::class.java) { WatchStatusPayload.decode(mutated(8, 51)) }
        assertThrows(WatchStatusPayloadException::class.java) { WatchStatusPayload.decode(mutated(14, 49)) }
        // Boundary values remain decodable.
        assertEquals(0, WatchStatusPayload.decode(mutated(4, 0)).puckBatteryPercent)
        assertEquals(100, WatchStatusPayload.decode(mutated(4, 100)).puckBatteryPercent)
        assertEquals(100, WatchStatusPayload.decode(mutated(6, 100)).volumePercent)
    }

    @Test
    fun watchStatusDecodeRejectsLengthMismatch() {
        val valid = WatchStatusPayload(nowPlayingTitle = "Dune").encode()
        assertEquals(20, valid.size)
        val shortDeclared = valid.copyOf().also { it[14] = 3 }.withRecomputedChecksum()
        assertThrows(WatchStatusPayloadException::class.java) { WatchStatusPayload.decode(shortDeclared) }
        val longDeclared = valid.copyOf().also { it[14] = 5 }.withRecomputedChecksum()
        assertThrows(WatchStatusPayloadException::class.java) { WatchStatusPayload.decode(longDeclared) }
    }

    @Test
    fun watchStatusDecodeOrNullAndBleLimit() {
        val valid = WatchStatusPayload(nowPlayingTitle = "Valid").encode()
        assertNotNull(WatchStatusPayload.decodeOrNull(valid))
        assertNull(WatchStatusPayload.decodeOrNull(ByteArray(3)))
        assertNull(WatchStatusPayload.decodeOrNull(ByteArray(20)))
        assertNull(WatchStatusPayloadCodec.decodeOrNull(ByteArray(256)))
        val maxed = WatchStatusPayload(nowPlayingTitle = "A".repeat(500)).encode()
        assertTrue(WatchStatusPayloadCodec.isWithinBleLimit(maxed))
        assertEquals(WatchStatusPayloadCodec.MAX_ENCODED_BYTES, maxed.size)
        assertTrue(maxed.size < 256)
        assertEquals(255, WatchStatusPayloadCodec.MAX_PAYLOAD_BYTES)
    }

    @Test
    fun modeCodeRoundTripsAllModes() {
        val seen = mutableSetOf<Int>()
        for (mode in AuraMode.entries) {
            val code = WatchStatusPayloadCodec.modeCode(mode)
            assertTrue(code in 0..4)
            assertTrue(seen.add(code))
            assertEquals(mode, WatchStatusPayloadCodec.modeForCode(code))
        }
        assertEquals(5, seen.size)
        assertNull(WatchStatusPayloadCodec.modeForCode(5))
        assertNull(WatchStatusPayloadCodec.modeForCode(-1))
    }

    // ── Bridge telemetry mirror & dispatch helpers ────────────────────────────

    @Test
    fun bridgeBuildsStatusPayloadFromState() {
        val ws = workspace(
            mode = AuraMode.IMAX_CINEMA,
            layout = WorkspaceLayout.CINEMA_HERO,
            curvatureDeg = 42f,
            dimming = 5,
            refreshHz = 90,
            volumePercent = 80,
            nowPlayingTitle = "Movie",
            isPlaying = false,
        )
        val bridge = bridge(presetNoArm(), workspace = ws)
        bridge.updatePuckBattery(64, charging = true)
        val crown = bridge.handleEvent(CrownScrollEvent(-1, CrownScrollMode.DIMMING, 1_000L))
        assertTrue(crown.accepted)
        assertEquals(SetElectrochromicDimmingCommand(level = 4, auto = false), crown.primaryCommand)

        val payload = bridge.buildWatchStatusPayload(1_700_000_100_000L)
        assertEquals(AuraMode.IMAX_CINEMA, payload.auraMode)
        assertEquals(4, payload.dimmingLevel)
        assertEquals(64, payload.puckBatteryPercent)
        assertEquals(90, payload.refreshHz)
        assertEquals("Movie", payload.nowPlayingTitle)
        assertFalse(payload.isPlaying)
        assertEquals(80, payload.volumePercent)
        assertEquals(42f, payload.curvatureDeg, 0f)
        assertTrue(payload.puckCharging)
        assertEquals(0, payload.sequence)
        assertEquals(1_700_000_100_000L, payload.timestampMs)
        assertEquals(payload, bridge.state.value.lastStatusPayload)
        assertEquals(payload, WatchStatusPayload.decode(payload.encode()))
    }

    @Test
    fun bridgeStatusSequenceWrapsAt256() {
        val bridge = bridge(presetNoArm())
        val payloads = (1..257).map { bridge.buildWatchStatusPayload(1_000_000L) }
        assertEquals(0, payloads[0].sequence)
        assertEquals(1, payloads[1].sequence)
        assertEquals(255, payloads[255].sequence)
        assertEquals(0, payloads[256].sequence)
        assertEquals(payloads[256], bridge.state.value.lastStatusPayload)
    }

    @Test
    fun bridgeNotificationBytesDecodeBackToPayload() {
        val ws = workspace(
            mode = AuraMode.COMMAND_CENTER,
            dimming = 3,
            refreshHz = 120,
            volumePercent = 55,
            nowPlayingTitle = "Dune",
            isPlaying = true,
        )
        val bridge = bridge(presetNoArm(), workspace = ws)
        val bytes = bridge.buildWatchStatusNotification(1_700_000_000_000L)
        assertTrue(bytes.size < 256)
        val decoded = WatchStatusPayload.decode(bytes)
        assertEquals(AuraMode.COMMAND_CENTER, decoded.auraMode)
        assertEquals(3, decoded.dimmingLevel)
        assertEquals(100, decoded.puckBatteryPercent)
        assertEquals(120, decoded.refreshHz)
        assertEquals("Dune", decoded.nowPlayingTitle)
        assertTrue(decoded.isPlaying)
        assertEquals(55, decoded.volumePercent)
        assertEquals(24f, decoded.curvatureDeg, 0f)
        assertFalse(decoded.puckCharging)
        assertEquals(0, decoded.sequence)
        assertEquals(1_700_000_000_000L, decoded.timestampMs)
        assertEquals(decoded, bridge.state.value.lastStatusPayload)
    }

    @Test
    fun bridgeWorkspaceTitleIsSanitizedAndTruncated() {
        val ws = workspace(nowPlayingTitle = "  " + "X".repeat(120) + "\n")
        val bridge = bridge(presetNoArm(), workspace = ws)
        assertEquals("X".repeat(48), bridge.state.value.nowPlayingTitle)
        val payload = bridge.buildWatchStatusPayload(1_700_000_000_000L)
        assertEquals("X".repeat(48), payload.nowPlayingTitle)
        val bytes = payload.encode()
        assertEquals(64, bytes.size)
        assertEquals("X".repeat(48), WatchStatusPayload.decode(bytes).nowPlayingTitle)
    }

    @Test
    fun dispatchEventForwardsCommandsToBus() {
        val bridge = bridge(
            presetNoArm(bindings = SmartwatchBindings(doublePinch = SmartwatchAction.PLAY_PAUSE)),
            workspace = workspace(ids = listOf("w1", "w2"), focusedId = "w1"),
        )
        val bus = InMemoryAuraCommandBus()
        val recorded = mutableListOf<AuraCommand>()
        bus.addHandler { command ->
            recorded += command
            AuraCommandResult(success = true, summary = "ok")
        }
        runBlocking {
            val flick = bridge.dispatchEvent(bus, WristFlickEvent(WristFlickDirection.OUT, 1_000L))
            assertTrue(flick.accepted)
            assertEquals(listOf<AuraCommand>(FocusWindowCommand(windowId = "w2")), flick.commands)
            assertEquals(listOf<AuraCommand>(FocusWindowCommand(windowId = "w2")), recorded)
            assertEquals("w2", bridge.state.value.focusedWindowId)

            val pinch = bridge.dispatchEvent(bus, DoublePinchEvent(2_000L))
            assertTrue(pinch.accepted)
            assertEquals(MediaControlCommand(action = MediaAction.TOGGLE), pinch.primaryCommand)
            assertEquals("media_control", pinch.primaryCommand?.name)
            assertEquals(
                listOf<AuraCommand>(
                    FocusWindowCommand(windowId = "w2"),
                    MediaControlCommand(action = MediaAction.TOGGLE),
                ),
                recorded,
            )
        }
        assertEquals(2, bridge.state.value.totalCommandsEmitted)
    }

    @Test
    fun dispatchEventForSelectConfirmSendsNothing() {
        val bridge = bridge(presetNoArm())
        val bus = InMemoryAuraCommandBus()
        val recorded = mutableListOf<AuraCommand>()
        bus.addHandler { command ->
            recorded += command
            AuraCommandResult(success = true, summary = "ok")
        }
        val result = runBlocking { bridge.dispatchEvent(bus, DoublePinchEvent(1_000L)) }
        assertTrue(result.accepted)
        assertEquals(SmartwatchAction.SELECT_CONFIRM, result.action)
        assertTrue(result.commands.isEmpty())
        assertTrue(recorded.isEmpty())
        assertEquals(SmartwatchAction.SELECT_CONFIRM, bridge.state.value.lastAction)
    }

    @Test
    fun disconnectSuppressesEventsUntilReconnect() {
        val bridge = bridge(presetNoArm())
        val disconnected = bridge.disconnect()
        assertFalse(disconnected.connected)
        val suppressed = bridge.handleEvent(DoublePinchEvent(1_000L))
        assertFalse(suppressed.accepted)
        assertEquals(SuppressionReason.NOT_CONNECTED, suppressed.suppression)
        assertTrue(suppressed.commands.isEmpty())
        assertEquals(1, bridge.state.value.suppressedGestures)
        assertEquals(SuppressionReason.NOT_CONNECTED, bridge.state.value.lastSuppression)

        val connected = bridge.connect("  Pixel Watch 3  ")
        assertTrue(connected.connected)
        assertEquals("Pixel Watch 3", connected.watchName)
        assertEquals("Pixel Watch 3", bridge.state.value.watchName)
        // Suppression while disconnected did not consume the cooldown window.
        val accepted = bridge.handleEvent(DoublePinchEvent(1_000L))
        assertTrue(accepted.accepted)
        assertEquals(SmartwatchAction.SELECT_CONFIRM, accepted.action)
        assertEquals("Pixel Watch 3", bridge.connect(null).watchName)
        assertEquals("Pixel Watch 3", bridge.connect("   ").watchName)
        assertTrue(bridge.state.value.connected)
    }

    @Test
    fun disconnectClearsArmingState() {
        val bridge = bridge(presetNoArm(requireArmRaise = true))
        armBridge(bridge)
        assertTrue(bridge.state.value.armArmed)
        val disconnected = bridge.disconnect()
        assertFalse(disconnected.armArmed)
        assertFalse(disconnected.armRaised)
        assertEquals(0L, disconnected.armedForMs)
        assertEquals(0f, disconnected.crownVelocityDps, 0f)
        bridge.connect()
        val afterReconnect = bridge.handleEvent(DoublePinchEvent(1_500L))
        assertFalse(afterReconnect.accepted)
        assertEquals(SuppressionReason.ARM_NOT_RAISED, afterReconnect.suppression)
    }

    @Test
    fun updateWorkspaceStateMirrorsState() {
        val bridge = bridge(presetNoArm())
        val ws = workspace(
            ids = listOf("w1", "w2"),
            focusedId = "w2",
            mode = AuraMode.HYPER_GAMING,
            layout = WorkspaceLayout.GAMING_COCKPIT,
            curvatureDeg = 33f,
            dimming = 4,
            refreshHz = 120,
            volumePercent = 45,
            nowPlayingTitle = "  Hi\nthere ",
            isPlaying = true,
        )
        val state = bridge.updateWorkspaceState(ws)
        assertEquals(AuraMode.HYPER_GAMING, state.activeMode)
        assertEquals(WorkspaceLayout.GAMING_COCKPIT, state.activeLayout)
        assertEquals(4f, state.dimmingValue, 0f)
        assertEquals(45f, state.volumeValue, 0f)
        assertEquals(33f, state.curvatureValue, 0f)
        assertEquals(120, state.refreshHz)
        assertEquals("Hi there", state.nowPlayingTitle)
        assertTrue(state.isPlaying)
        assertEquals(listOf("w1", "w2"), state.openWindowIds)
        assertEquals("w2", state.focusedWindowId)
        assertEquals(state, bridge.state.value)
    }

    @Test
    fun updatePuckBatteryClampsAndStores() {
        val bridge = bridge(presetNoArm())
        val high = bridge.updatePuckBattery(150, charging = true)
        assertEquals(100, high.puckBatteryPercent)
        assertTrue(high.puckCharging)
        val low = bridge.updatePuckBattery(-20)
        assertEquals(0, low.puckBatteryPercent)
        assertFalse(low.puckCharging)
        val normal = bridge.updatePuckBattery(42, charging = true)
        assertEquals(42, normal.puckBatteryPercent)
        assertTrue(normal.puckCharging)
        assertEquals(42, bridge.state.value.puckBatteryPercent)
        assertTrue(bridge.state.value.puckCharging)
        val payload = bridge.buildWatchStatusPayload(1_000_000L)
        assertEquals(42, payload.puckBatteryPercent)
        assertTrue(payload.puckCharging)
    }
}
