package com.bloodaura.workspace.gaming

import com.bloodaura.core.protocol.AudioControlCommand
import com.bloodaura.core.protocol.AudioEqPreset
import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.CaptureKind
import com.bloodaura.core.protocol.CaptureSpatialMomentCommand
import com.bloodaura.core.protocol.CloseAppCommand
import com.bloodaura.core.protocol.GamingProfileCommand
import com.bloodaura.core.protocol.RecenterSpaceCommand
import com.bloodaura.core.protocol.SetElectrochromicDimmingCommand
import com.bloodaura.core.protocol.SetRefreshRateCommand
import com.bloodaura.core.protocol.SetVoicePersonaCommand
import com.bloodaura.core.protocol.SwitchModeCommand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpatialStreamDeckTest {

    private class Harness(
        initialProfile: StreamDeckProfile = StreamDeckProfile.DEFAULT,
        val longPressMs: Long = 600L,
    ) {
        var now: Long = 10_000L
        val callbackEvents = mutableListOf<StreamDeckActionEvent>()
        val engine = SpatialStreamDeckEngine(
            initialProfile = initialProfile,
            clock = { now },
            longPressThresholdMs = longPressMs,
            onActionEvent = { callbackEvents += it },
        )
        val state: StreamDeckState get() = engine.state.value

        fun advance(ms: Long) {
            now += ms
        }

        fun keyCenter(slotIndex: Int): Triple<Float, Float, Float> =
            engine.slotCenter(slotIndex) ?: error("No slot center for $slotIndex")

        fun hover(slotIndex: Int, z: Float = 0.05f): StreamDeckHitResult {
            val (x, y, _) = keyCenter(slotIndex)
            return engine.hitTestFingerPoke(x, y, z)
        }

        fun poke(
            slotIndex: Int,
            z: Float = -0.03f,
            pinchTwistDelta: Float = 0f,
        ): StreamDeckHitResult {
            val (x, y, _) = keyCenter(slotIndex)
            return engine.hitTestFingerPoke(x, y, z, pinchTwistDelta = pinchTwistDelta)
        }

        fun retract(slotIndex: Int, z: Float = 0.05f): StreamDeckHitResult {
            val (x, y, _) = keyCenter(slotIndex)
            return engine.hitTestFingerPoke(x, y, z)
        }
    }

    private fun key(
        slot: Int,
        label: String = "Key $slot",
        action: StreamDeckAction,
        cooldownMs: Long = 0L,
        secondaryAction: StreamDeckAction? = null,
    ): StreamDeckKey = StreamDeckKey(
        slotIndex = slot,
        label = label,
        iconGlyph = "•",
        accentHex = "#38BDF8",
        action = action,
        activeState = false,
        cooldownMs = cooldownMs,
        badgeText = "",
        secondaryAction = secondaryAction,
    )

    private fun singlePageProfile(
        keys: List<StreamDeckKey>,
        grid: StreamDeckGrid = StreamDeckGrid.CLASSIC_3X5,
        folders: List<StreamDeckPage> = emptyList(),
    ): StreamDeckProfile = StreamDeckProfile(
        id = "test",
        name = "Test Deck",
        grid = grid,
        pages = listOf(
            StreamDeckPage(
                id = "test-page",
                title = "Test Page",
                keys = keys,
                folders = folders,
            ),
        ),
    )

    private fun gamerPage(): StreamDeckPage =
        StreamDeckProfile.DEFAULT.pages.first { it.id == StreamDeckPageIds.GAMER_COCKPIT }

    // ── Grid dimensions + dials ─────────────────────────────────────────────

    @Test
    fun gridDimensions_matchRequiredKeyAndDialCounts() {
        assertEquals(8, StreamDeckGrid.COMPACT_2X4.keyCount)
        assertEquals(2, StreamDeckGrid.COMPACT_2X4.rows)
        assertEquals(4, StreamDeckGrid.COMPACT_2X4.columns)
        assertTrue(StreamDeckGrid.COMPACT_2X4.wristMounted)
        assertFalse(StreamDeckGrid.COMPACT_2X4.hasDials)

        assertEquals(15, StreamDeckGrid.CLASSIC_3X5.keyCount)
        assertEquals(3, StreamDeckGrid.CLASSIC_3X5.rows)
        assertEquals(5, StreamDeckGrid.CLASSIC_3X5.columns)
        assertFalse(StreamDeckGrid.CLASSIC_3X5.wristMounted)

        assertEquals(32, StreamDeckGrid.XL_4X8.keyCount)
        assertEquals(4, StreamDeckGrid.XL_4X8.rows)
        assertEquals(8, StreamDeckGrid.XL_4X8.columns)

        assertEquals(8, StreamDeckGrid.DIALS_PLUS_2X4.keyCount)
        assertEquals(4, StreamDeckGrid.DIALS_PLUS_2X4.dialCount)
        assertTrue(StreamDeckGrid.DIALS_PLUS_2X4.hasDials)
        assertEquals(
            listOf(StreamDeckDial.VOLUME, StreamDeckDial.DIMMING, StreamDeckDial.MIC, StreamDeckDial.ZOOM),
            StreamDeckGrid.DIALS_PLUS_2X4.supportedDials,
        )
        assertTrue(StreamDeckGrid.COMPACT_2X4.supportedDials.isEmpty())
        assertTrue(StreamDeckGrid.XL_4X8.panelWidthMeters > StreamDeckGrid.CLASSIC_3X5.panelWidthMeters)
    }

    @Test
    fun gridFromWire_acceptsWireAndEnumNamesAndRejectsBogus() {
        assertEquals(StreamDeckGrid.COMPACT_2X4, StreamDeckGrid.fromWire("compact_2x4"))
        assertEquals(StreamDeckGrid.CLASSIC_3X5, StreamDeckGrid.fromWire("CLASSIC_3X5"))
        assertEquals(StreamDeckGrid.XL_4X8, StreamDeckGrid.fromWire(" xl-4x8 "))
        assertEquals(StreamDeckGrid.DIALS_PLUS_2X4, StreamDeckGrid.fromWire("dials_plus_2x4"))
        assertNull(StreamDeckGrid.fromWire("huge_9x9"))
        assertNull(StreamDeckGrid.fromWire(null))
    }

    @Test
    fun dialCatalog_hasVolumeDimmingMicZoomWithClamps() {
        assertEquals(4, StreamDeckDial.entries.size)
        assertEquals(listOf("volume", "dimming", "mic", "zoom"), StreamDeckDial.entries.map { it.wire })
        assertEquals(StreamDeckDial.MIC, StreamDeckDial.fromWire("mic"))
        assertEquals(StreamDeckDial.DIMMING, StreamDeckDial.fromWire("DIMMING"))
        assertNull(StreamDeckDial.fromWire("brightness"))

        assertEquals(0, StreamDeckDial.VOLUME.clamp(-10))
        assertEquals(100, StreamDeckDial.VOLUME.clamp(250))
        assertEquals(5, StreamDeckDial.DIMMING.clamp(9))
        assertEquals(300, StreamDeckDial.ZOOM.clamp(900))
        assertTrue(StreamDeckDial.entries.all { it.defaultValue in it.minValue..it.maxValue })
        assertTrue(StreamDeckDial.entries.all { it.step > 0 })
    }

    // ── Built-in profiles ───────────────────────────────────────────────────

    @Test
    fun defaultProfile_hasThreeFlagshipPagesInOrder() {
        val profile = StreamDeckProfile.DEFAULT
        assertEquals(3, profile.pages.size)
        assertEquals(
            listOf(
                StreamDeckPageIds.GAMER_COCKPIT,
                StreamDeckPageIds.STREAMER_STUDIO,
                StreamDeckPageIds.AURA_QUICK_OS,
            ),
            profile.pages.map { it.id },
        )
        assertEquals(
            listOf("Gamer Cockpit", "Streamer Studio", "Aura Quick OS"),
            profile.pages.map { it.title },
        )
        assertEquals(StreamDeckGrid.CLASSIC_3X5, profile.grid)
        assertEquals(StreamDeckProfile.DEFAULT, StreamDeckProfile.default())
        assertEquals(StreamDeckProfile.DEFAULT.pages, StreamDeckProfile.builtInPages())
    }

    @Test
    fun gamerCockpit_hasRequiredFlagshipKeysInFirstEightSlots() {
        val keys = gamerPage().keys.sortedBy { it.slotIndex }
        assertEquals(
            listOf(
                "Clip 30s",
                "Mic Mute",
                "Crosshair Toggle",
                "Dimming 5",
                "120Hz Lock",
                "Bose Footsteps",
                "FPS HUD",
                "Pause TrackIR",
            ),
            keys.take(8).map { it.label },
        )
        assertTrue(keys[0].action is AuraCommandAction)
        assertEquals("capture_spatial_moment", (keys[0].action as AuraCommandAction).commandName)
        assertTrue(keys[1].action is ToggleStateAction)
        assertTrue(keys[2].action is ToggleStateAction)
        assertTrue(keys[3].action is AuraCommandAction)
        assertTrue(keys[4].action is AuraCommandAction)
        assertTrue(keys[5].action is AuraCommandAction)
        assertTrue(keys[6].action is ToggleStateAction)
        assertTrue(keys[7].action is KeystrokeChordAction)
        assertEquals("F9", (keys[7].action as KeystrokeChordAction).chordLabel)
        assertTrue(keys.take(8).all { it.cooldownMs >= 0L && it.accentHex.startsWith("#") && it.accentHex.length == 7 })
        assertTrue(keys.any { it.action is OpenFolderAction })
        assertTrue(keys.any { it.action is MultiStepMacroAction })
        assertTrue(keys.any { it.action is WebhookAction })
        assertTrue(keys.any { it.label == "Cinema Escape" && it.action is MultiStepMacroAction })
        assertTrue(gamerPage().folders.any { it.id == StreamDeckPageIds.GAMER_CALIBRATION })
    }

    @Test
    fun streamerStudio_hasRequiredBroadcastKeys() {
        val page = StreamDeckProfile.DEFAULT.pages.first { it.id == StreamDeckPageIds.STREAMER_STUDIO }
        val keys = page.keys.sortedBy { it.slotIndex }
        assertEquals(
            listOf("Scene Switch", "Start/Stop Rec", "BRB Privacy Blackout", "Chat Pin", "Voice Orb"),
            keys.take(5).map { it.label },
        )
        assertTrue(keys[0].action is WebhookAction)
        assertTrue(keys[1].action is ToggleStateAction)
        assertTrue(keys[2].action is MultiStepMacroAction)
        assertEquals(3, (keys[2].action as MultiStepMacroAction).steps.size)
        assertTrue(keys[3].action is ToggleStateAction)
        assertTrue(keys[4].action is AuraCommandAction)
        assertEquals("set_voice_persona", (keys[4].action as AuraCommandAction).commandName)
        assertTrue(page.folders.any { it.id == StreamDeckPageIds.STREAMER_TOOLS })
    }

    @Test
    fun auraQuickOs_coversAllFiveModesRecenterVoiceAndClearAll() {
        val page = StreamDeckProfile.DEFAULT.pages.first { it.id == StreamDeckPageIds.AURA_QUICK_OS }
        val keys = page.keys.sortedBy { it.slotIndex }
        assertEquals("Recenter", keys[0].label)
        assertEquals("Summon Voice", keys.first { it.label == "Summon Voice" }.label)
        assertEquals("Clear All", keys.first { it.label == "Clear All" }.label)

        val modes = keys.take(8)
            .mapNotNull { key -> (key.action as? AuraCommandAction)?.decodeProtocolCommand() }
            .filterIsInstance<SwitchModeCommand>()
            .map { it.mode }
        assertEquals(AuraMode.entries.toSet(), modes.toSet())

        val recenter = keys[0].action as AuraCommandAction
        assertTrue(recenter.decodeProtocolCommand() is RecenterSpaceCommand)
        val clearAll = keys.first { it.label == "Clear All" }.action as AuraCommandAction
        assertTrue((clearAll.decodeProtocolCommand() as CloseAppCommand).closeAll)

        val summon = keys.first { it.label == "Summon Voice" }.action as MultiStepMacroAction
        assertTrue(summon.steps.any { (it as? AuraCommandAction)?.decodeProtocolCommand() is SetVoicePersonaCommand })
    }

    @Test
    fun builtInProfile_passesValidationAndExportsDeterministically() {
        assertTrue(StreamDeckProfile.DEFAULT.validate().isEmpty())
        val first = StreamDeckProfileCodec.encode(StreamDeckProfile.DEFAULT)
        val second = StreamDeckProfileCodec.encode(StreamDeckProfile.DEFAULT)
        assertEquals(first, second)
        val decoded = StreamDeckProfileCodec.decode(first)
        assertNotNull(decoded)
        assertEquals(StreamDeckProfile.DEFAULT.normalized(), decoded)
    }

    // ── Navigation stack ────────────────────────────────────────────────────

    @Test
    fun initialDeckState_startsOnGamerCockpit() {
        val h = Harness()
        assertEquals(StreamDeckPageIds.GAMER_COCKPIT, h.state.currentPageId)
        assertEquals("Gamer Cockpit", h.state.currentPageTitle)
        assertEquals(0, h.state.currentPageIndex)
        assertEquals(3, h.state.pageCount)
        assertFalse(h.state.canNavigateBack)
        assertEquals(1, h.state.navigationDepth)
        assertEquals(15, h.state.visibleKeys.size)
        assertNull(h.state.hoveredSlotIndex)
        assertNull(h.state.pressedSlotIndex)
        assertFalse(h.state.isPressing)
        assertFalse(h.state.isHovering)
    }

    @Test
    fun pageNavigation_clampsAtEndsAndSupportsWrapAndGoHome() {
        val h = Harness()
        assertFalse(h.engine.prevPage())
        assertTrue(h.engine.nextPage())
        assertEquals(StreamDeckPageIds.STREAMER_STUDIO, h.state.currentPageId)
        assertEquals(1, h.state.currentPageIndex)
        assertTrue(h.engine.nextPage())
        assertEquals(StreamDeckPageIds.AURA_QUICK_OS, h.state.currentPageId)
        assertEquals(2, h.state.currentPageIndex)
        assertFalse(h.engine.nextPage())
        assertEquals(StreamDeckPageIds.AURA_QUICK_OS, h.state.currentPageId)

        assertTrue(h.engine.nextPage(wrap = true))
        assertEquals(StreamDeckPageIds.GAMER_COCKPIT, h.state.currentPageId)
        assertTrue(h.engine.prevPage(wrap = true))
        assertEquals(StreamDeckPageIds.AURA_QUICK_OS, h.state.currentPageId)

        assertTrue(h.engine.goHome())
        assertEquals(StreamDeckPageIds.GAMER_COCKPIT, h.state.currentPageId)
        assertFalse(h.engine.goHome())
        assertFalse(h.engine.prevPage())
        assertTrue(h.engine.previousPage(wrap = true))
        assertEquals(StreamDeckPageIds.AURA_QUICK_OS, h.state.currentPageId)
    }

    @Test
    fun nestedFolders_pushPopAndBlockDuplicateStackEntries() {
        val h = Harness()
        assertTrue(h.engine.enterFolder(StreamDeckPageIds.GAMER_CALIBRATION))
        assertEquals(StreamDeckPageIds.GAMER_CALIBRATION, h.state.currentPageId)
        assertEquals(2, h.state.navigationDepth)
        assertTrue(h.state.canNavigateBack)

        assertTrue(h.engine.enterFolder(StreamDeckPageIds.GAMER_ADVANCED))
        assertEquals(StreamDeckPageIds.GAMER_ADVANCED, h.state.currentPageId)
        assertEquals(3, h.state.navigationDepth)
        assertFalse(h.engine.enterFolder(StreamDeckPageIds.GAMER_CALIBRATION))
        assertFalse(h.engine.enterFolder(StreamDeckPageIds.GAMER_ADVANCED))
        assertFalse(h.engine.enterFolder("does-not-exist"))
        assertFalse(h.engine.enterFolder("   "))

        assertTrue(h.engine.navigateBack())
        assertEquals(StreamDeckPageIds.GAMER_CALIBRATION, h.state.currentPageId)
        assertTrue(h.engine.navigateBack())
        assertEquals(StreamDeckPageIds.GAMER_COCKPIT, h.state.currentPageId)
        assertFalse(h.engine.navigateBack())
        assertFalse(h.state.canNavigateBack)
    }

    @Test
    fun folderSiblingsPageWithinParentFolder() {
        val h = Harness()
        val folderA = StreamDeckPage(id = "folder-a", title = "Folder A", keys = listOf(key(0, "Back", NavigateBackAction)))
        val folderB = StreamDeckPage(id = "folder-b", title = "Folder B", keys = listOf(key(0, "Back", NavigateBackAction)))
        val profile = singlePageProfile(
            keys = listOf(key(0, "Open A", OpenFolderAction("folder-a"))),
            folders = listOf(folderA, folderB),
        )
        val folderHarness = Harness(initialProfile = profile)
        assertTrue(folderHarness.engine.enterFolder("folder-a"))
        assertEquals(2, folderHarness.state.pageCount)
        assertTrue(folderHarness.engine.nextPage())
        assertEquals("folder-b", folderHarness.state.currentPageId)
        assertTrue(folderHarness.engine.prevPage())
        assertEquals("folder-a", folderHarness.state.currentPageId)
        folderHarness.engine.goHome()
        assertTrue(folderHarness.engine.enterFolder("folder-b"))
        assertEquals("folder-b", folderHarness.state.currentPageId)
        assertEquals(listOf("folder-a", "folder-b"), profile.siblingsOf("folder-b").map { it.id })

        // Also verify pageCount inside root folder list.
        val multiRoot = Harness(
            initialProfile = profile.copy(
                pages = profile.pages + StreamDeckPage(id = "second-root", title = "Second", keys = listOf(key(0, "Home", NavigateBackAction))),
            ),
        )
        assertTrue(multiRoot.engine.enterFolder("folder-b"))
        assertTrue(multiRoot.engine.nextPage(wrap = true))
        assertEquals("folder-a", multiRoot.state.currentPageId)
        assertTrue(multiRoot.engine.prevPage(wrap = true))
        assertEquals("folder-b", multiRoot.state.currentPageId)
        assertTrue(multiRoot.engine.goHome())
        assertEquals("test-page", multiRoot.state.currentPageId)
    }

    @Test
    fun enterFolder_clearsHoverAndPressedPointerState() {
        val h = Harness()
        h.hover(0)
        assertEquals(0, h.state.hoveredSlotIndex)
        h.poke(0)
        assertNotNull(h.state.pressedSlotIndex)
        assertTrue(h.engine.enterFolder(StreamDeckPageIds.GAMER_CALIBRATION))
        assertNull(h.state.hoveredSlotIndex)
        assertNull(h.state.pressedSlotIndex)
        assertFalse(h.state.pressLatched)
        assertNull(h.state.hoveredDial)
    }

    // ── Action dispatch ─────────────────────────────────────────────────────

    @Test
    fun dispatchAuraCommandAction_decodesExactProtocolCommandAndNotifiesDispatcher() {
        val h = Harness()
        val events = h.engine.dispatchAction(AuraCommandAction("set_refresh_rate", """{"hz":120}"""))
        assertEquals(1, events.size)
        val event = events.single()
        assertEquals(SetRefreshRateCommand(hz = 120), event.command)
        assertEquals(AuraCommandAction("set_refresh_rate", """{"hz":120}"""), event.action)
        assertEquals(SetRefreshRateCommand(hz = 120), event.action.let { (it as AuraCommandAction).decodeProtocolCommand() })
        assertEquals(listOf(event), h.callbackEvents)
        assertEquals(event, h.state.lastActionEvent)
        assertEquals(listOf(event), h.state.eventLog)
        assertEquals(10_000L, h.state.lastActionAtMillis)
    }

    @Test
    fun auraCommandAction_fromCommandRoundTripsEnvelope() {
        val action = AuraCommandAction.fromCommand(SetElectrochromicDimmingCommand(level = 3))
        assertEquals("set_electrochromic_dimming", action.commandName)
        assertEquals(SetElectrochromicDimmingCommand(level = 3), action.decodeProtocolCommand())
        assertEquals(action, AuraCommandAction.fromEnvelope(action.envelopeJson))
        assertTrue(action.envelopeJson.contains("\"name\":\"set_electrochromic_dimming\""))
        assertEquals("list_open_windows", AuraCommandAction.fromCommand(com.bloodaura.core.protocol.ListOpenWindowsCommand).commandName)
        assertNull(AuraCommandAction("not_a_real_command", "{}").decodeProtocolCommand())
    }

    @Test
    fun gamerCockpit_firstEightKeysDispatchTypedProtocolCommands() {
        val h = Harness()
        val clip = h.engine.pressKey(0).singleOrNull()
        assertNotNull(clip)
        assertEquals(CaptureSpatialMomentCommand(CaptureKind.CLIP_15S), clip!!.command)

        val dimming = h.engine.pressKey(3).singleOrNull()
        assertEquals(SetElectrochromicDimmingCommand(level = 5), dimming!!.command)

        val refresh = h.engine.pressKey(4).singleOrNull()
        assertEquals(SetRefreshRateCommand(hz = 120), refresh!!.command)

        val audio = h.engine.pressKey(5).singleOrNull()
        assertEquals(AudioControlCommand(eqPreset = AudioEqPreset.GAMING_FOOTSTEPS), audio!!.command)

        val micMute = h.engine.pressKey(1).single()
        assertEquals(true, micMute.stateActive)
        assertTrue(micMute.action is ToggleStateAction)

        val crosshair = h.engine.pressKey(2).single()
        assertEquals(true, crosshair.stateActive)

        val fps = h.engine.pressKey(6).single()
        assertEquals(true, fps.stateActive)

        val trackIr = h.engine.pressKey(7).single()
        assertTrue(trackIr.action is KeystrokeChordAction)
        assertEquals("F9", trackIr.chordLabel)
        assertEquals(8, h.callbackEvents.size)
    }

    @Test
    fun multiStepMacro_expandsStepsInOrderWithMacroMetadata() {
        val h = Harness()
        val events = h.engine.pressKey(10)
        assertEquals(2, events.size)
        assertEquals(GamingProfileCommand(crosshairHud = true, fpsOverlay = true), events[0].command)
        assertEquals(SetElectrochromicDimmingCommand(level = 4), events[1].command)
        assertEquals(0, events[0].macroStepIndex)
        assertEquals(1, events[1].macroStepIndex)
        assertEquals(2, events[0].macroStepCount)
        assertEquals(2, events[1].macroStepCount)
        assertEquals(1, events[0].macroDepth)
        assertEquals(80L, events[0].stepDelayMs)
        assertEquals("Aim Training Macro", events[0].keyLabel)
        assertEquals(10, events[0].slotIndex)
        assertEquals(events.toList(), h.callbackEvents)
        assertEquals(2, h.state.eventLog.size)
    }

    @Test
    fun nestedMacros_flattenRecursivelyInOrder() {
        val h = Harness()
        val macro = MultiStepMacroAction(
            steps = listOf(
                AuraCommandAction("recenter_space"),
                MultiStepMacroAction(
                    steps = listOf(
                        AuraCommandAction("set_refresh_rate", """{"hz":90}"""),
                    ),
                    stepDelayMs = 40L,
                ),
            ),
            stepDelayMs = 100L,
        )
        val events = h.engine.dispatchAction(macro)
        assertEquals(2, events.size)
        assertEquals(RecenterSpaceCommand(includePinned = false), events[0].command)
        assertEquals(SetRefreshRateCommand(hz = 90), events[1].command)
        assertEquals(1, events[0].macroDepth)
        assertEquals(2, events[1].macroDepth)
        assertEquals(100L, events[0].stepDelayMs)
        assertEquals(40L, events[1].stepDelayMs)
        assertEquals(0, events[0].macroStepIndex)
        assertEquals(0, events[1].macroStepIndex)
    }

    @Test
    fun toggleStateAction_flipsActiveHighlightAndToggleMap() {
        val h = Harness()
        val first = h.engine.pressKey(1).single()
        assertEquals(true, first.stateActive)
        assertEquals("mic_muted", first.stateKey)
        assertEquals(true, h.state.profile.toggleStates["mic_muted"])
        assertTrue(h.state.visibleKeys.first { it.slotIndex == 1 }.activeState)

        // Cooldown is 300ms; exactly at expiry it is allowed.
        h.advance(300L)
        val second = h.engine.pressKey(1).single()
        assertEquals(false, second.stateActive)
        assertEquals(false, h.state.profile.toggleStates["mic_muted"])
        assertFalse(h.state.visibleKeys.first { it.slotIndex == 1 }.activeState)
    }

    @Test
    fun toggleStateAction_updatesAllKeysSharingStateKey() {
        val profile = singlePageProfile(
            keys = listOf(
                key(0, "Mute A", ToggleStateAction("shared_mute", "MUTED", "LIVE")),
                key(1, "Mute B", ToggleStateAction("shared_mute", "MUTED", "LIVE")),
            ),
        )
        val h = Harness(initialProfile = profile)
        val event = h.engine.pressKey(0).single()
        assertEquals(true, event.stateActive)
        assertTrue(h.state.visibleKeys.first { it.slotIndex == 0 }.activeState)
        assertTrue(h.state.visibleKeys.first { it.slotIndex == 1 }.activeState)
        assertEquals("MUTED", h.state.visibleKeys.first { it.slotIndex == 0 }.displayBadge)
    }

    @Test
    fun openFolderAction_navigatesAndEmitsFolderEvent() {
        val h = Harness()
        val event = h.engine.pressKey(12).single()
        assertTrue(event.action is OpenFolderAction)
        assertEquals(StreamDeckPageIds.GAMER_CALIBRATION, event.folderId)
        assertEquals(StreamDeckPageIds.GAMER_CALIBRATION, event.targetPageId)
        assertTrue(event.navigationChanged)
        assertEquals(StreamDeckPageIds.GAMER_COCKPIT, event.pageId)
        assertEquals(StreamDeckPageIds.GAMER_CALIBRATION, h.state.currentPageId)
        assertTrue(h.state.canNavigateBack)
    }

    @Test
    fun navigateBackAction_popsFolderAndStillEmitsAtRoot() {
        val h = Harness()
        assertTrue(h.engine.enterFolder(StreamDeckPageIds.GAMER_CALIBRATION))
        val backEvent = h.engine.pressKey(4).single()
        assertTrue(backEvent.action is NavigateBackAction)
        assertTrue(backEvent.navigationChanged)
        assertEquals(StreamDeckPageIds.GAMER_COCKPIT, backEvent.targetPageId)
        assertEquals(StreamDeckPageIds.GAMER_COCKPIT, h.state.currentPageId)
        assertFalse(h.state.canNavigateBack)

        val rootBack = h.engine.pressKey(14).single()
        assertTrue(rootBack.action is NavigateBackAction)
        assertFalse(rootBack.navigationChanged)
        assertEquals(StreamDeckPageIds.GAMER_COCKPIT, rootBack.targetPageId)
    }

    @Test
    fun rotaryAdjustActionKey_stepsDialAndClampsToRange() {
        val h = Harness()
        assertTrue(h.engine.enterFolder(StreamDeckPageIds.GAMER_CALIBRATION))
        val micEvent = h.engine.pressKey(1).single()
        assertTrue(micEvent.action is RotaryAdjustAction)
        assertEquals(StreamDeckDial.MIC, micEvent.dial)
        assertEquals(85, micEvent.dialValue)
        assertEquals(5, micEvent.dialDelta)
        assertEquals(1, micEvent.dialDeltaSteps)
        assertEquals(85, h.state.dialValues[StreamDeckDial.MIC])

        val volumeEvent = h.engine.pressKey(2).single()
        assertEquals(StreamDeckDial.VOLUME, volumeEvent.dial)
        assertEquals(65, volumeEvent.dialValue)
        assertEquals(65, h.state.dialValues[StreamDeckDial.VOLUME])

        val clampEvent = h.engine.dispatchAction(
            RotaryAdjustAction(dial = StreamDeckDial.DIMMING, step = 10, minValue = 0, maxValue = 5),
        ).single()
        assertEquals(5, clampEvent.dialValue)
        assertEquals(2, clampEvent.dialDelta)
        assertEquals(5, h.state.dialValues[StreamDeckDial.DIMMING])
    }

    @Test
    fun webhookAction_emitsEndpointMethodAndBody() {
        val h = Harness()
        val event = h.engine.pressKey(11).single()
        assertTrue(event.action is WebhookAction)
        assertEquals("https://webhook.example/aura/squad-ping", event.webhookUrl)
        assertEquals("POST", event.webhookMethod)
        assertEquals("""{"squad":"alpha","game":"aura-pulse"}""", event.webhookBodyJson)
        assertEquals(event, h.callbackEvents.single())
    }

    @Test
    fun keystrokeChordAction_emitsChordLabelAndParsesChordString() {
        val h = Harness()
        val event = h.engine.pressKey(7).single()
        assertTrue(event.action is KeystrokeChordAction)
        assertEquals("F9", event.chordLabel)
        assertEquals(listOf("F9"), event.keystrokeKeys)
        assertTrue(event.keystrokeModifiers.isEmpty())

        val chord = KeystrokeChordAction.fromChord("ctrl+shift+m", holdMs = 55L)
        assertEquals(listOf("CTRL", "SHIFT"), chord.modifiers)
        assertEquals(listOf("M"), chord.keys)
        assertEquals("CTRL+SHIFT+M", chord.chordLabel)
        assertEquals(55L, chord.holdMs)
    }

    // ── Cooldowns ───────────────────────────────────────────────────────────

    @Test
    fun cooldown_blocksRapidReactivationUntilElapsed() {
        val h = Harness()
        assertEquals(1, h.engine.pressKey(4).size)
        assertTrue(h.engine.isOnCooldown(4))
        assertEquals(500L, h.engine.cooldownRemainingMs(4))
        assertEquals(500L, h.state.cooldownRemainingMsBySlot[4])

        assertTrue(h.engine.pressKey(4).isEmpty())
        assertEquals(1, h.callbackEvents.size)

        h.advance(200L)
        assertTrue(h.engine.isOnCooldown(4))
        assertEquals(300L, h.engine.cooldownRemainingMs(4))
        assertTrue(h.engine.pressKey(4).isEmpty())

        h.advance(301L)
        assertFalse(h.engine.isOnCooldown(4))
        assertEquals(1, h.engine.pressKey(4).size)
        assertEquals(2, h.callbackEvents.size)
        assertEquals(500L, h.state.cooldownRemainingMsBySlot[4])
        h.advance(500L)
        assertFalse(h.engine.isOnCooldown(4))
        assertEquals(1, h.engine.pressKey(4).size)
        assertEquals(3, h.callbackEvents.size)
    }

    @Test
    fun cooldown_isScopedPerPageAndSlot() {
        val h = Harness()
        assertEquals(1, h.engine.pressKey(4).size)
        assertTrue(h.engine.isOnCooldown(4))
        assertTrue(h.engine.nextPage())
        assertEquals(StreamDeckPageIds.STREAMER_STUDIO, h.state.currentPageId)
        val streamerEvent = h.engine.pressKey(4).single()
        assertEquals(StreamDeckPageIds.STREAMER_STUDIO, streamerEvent.pageId)
        assertEquals("Voice Orb", streamerEvent.keyLabel)
        // Still cooling on the original page.
        assertTrue(h.engine.prevPage())
        assertTrue(h.engine.isOnCooldown(4))
        assertTrue(h.engine.pressKey(4).isEmpty())
    }

    @Test
    fun cooldown_zeroCooldownAllowsImmediateRepeat() {
        val h = Harness(initialProfile = singlePageProfile(listOf(key(0, "Free", AuraCommandAction("recenter_space"), cooldownMs = 0L))))
        assertEquals(1, h.engine.pressKey(0).size)
        assertEquals(1, h.engine.pressKey(0).size)
        assertEquals(2, h.callbackEvents.size)
    }

    @Test
    fun pressKey_secondaryBypassesPrimaryCooldown() {
        val h = Harness()
        val primary = h.engine.pressKey(1).single()
        assertEquals(true, primary.stateActive)
        val secondary = h.engine.pressKey(1, secondary = true).single()
        assertTrue(secondary.secondary)
        assertEquals(false, secondary.stateActive)
        assertEquals(2, h.callbackEvents.size)
    }

    @Test
    fun activateSlot_aliasMatchesPressKey() {
        val h = Harness()
        val events = h.engine.activateSlot(0)
        assertEquals(1, events.size)
        assertEquals("Clip 30s", events.single().keyLabel)
    }

    // ── 3D hit testing ──────────────────────────────────────────────────────

    @Test
    fun hitTest_hoverInsideKeyReportsHoverWithoutPress() {
        val h = Harness()
        val result = h.hover(0, z = 0.05f)
        assertEquals(0, result.hoveredSlotIndex)
        assertTrue(result.isHovering)
        assertFalse(result.pressTriggered)
        assertFalse(result.pokeThrough)
        assertNull(result.pressedSlotIndex)
        assertEquals("Clip 30s", result.hoveredKey?.label)
        assertEquals(0, h.state.hoveredSlotIndex)
        assertNull(h.state.pressedSlotIndex)
        assertTrue(h.callbackEvents.isEmpty())
    }

    @Test
    fun hitTest_outsideBoundsAndNonFiniteSamplesReportNoHover() {
        val h = Harness()
        val outside = h.engine.hitTestFingerPoke(5f, 5f, 0.05f)
        assertNull(outside.hoveredSlotIndex)
        assertFalse(outside.isHovering)
        assertFalse(outside.pressTriggered)

        val nan = h.engine.hitTestFingerPoke(Float.NaN, 0f, 0.05f)
        assertNull(nan.hoveredSlotIndex)
        assertNull(nan.hoveredDial)
        assertTrue(nan.events.isEmpty())
        assertEquals(0, h.callbackEvents.size)
    }

    @Test
    fun hitTest_pokeThroughTriggersPrimaryActionAndLatches() {
        val h = Harness()
        val result = h.poke(0, z = -0.03f)
        assertTrue(result.pressTriggered)
        assertTrue(result.pokeThrough)
        assertFalse(result.isHovering)
        assertEquals(0, result.pressedSlotIndex)
        assertEquals(1, result.events.size)
        val event = result.events.single()
        assertEquals(CaptureSpatialMomentCommand(CaptureKind.CLIP_15S), event.command)
        assertEquals("Clip 30s", event.keyLabel)
        assertFalse(event.secondary)
        assertEquals(0, h.state.pressedSlotIndex)
        assertTrue(h.state.pressLatched)
        assertTrue(h.state.isPressing)
        assertEquals(1, h.callbackEvents.size)
    }

    @Test
    fun hitTest_hysteresisPreventsMidAirDoubleTap() {
        val h = Harness()
        val (x, y, _) = h.keyCenter(0)
        val first = h.engine.hitTestFingerPoke(x, y, -0.02f)
        assertTrue(first.pressTriggered)
        assertEquals(1, h.callbackEvents.size)

        // Jitter back to +0.015 stays latched (below +0.025 release plane).
        val jitter = h.engine.hitTestFingerPoke(x, y, 0.015f)
        assertFalse(jitter.pressTriggered)
        assertFalse(jitter.released)
        assertEquals(0, jitter.pressedSlotIndex)
        assertTrue(jitter.events.isEmpty())

        // Second poke without passing the release plane is ignored.
        val repeat = h.engine.hitTestFingerPoke(x, y, -0.02f)
        assertFalse(repeat.pressTriggered)
        assertTrue(repeat.events.isEmpty())
        assertEquals(1, h.callbackEvents.size)
        assertTrue(h.state.pressLatched)

        // Retract past release plane; cooldown still blocks immediate re-poke.
        val released = h.engine.hitTestFingerPoke(x, y, 0.05f)
        assertTrue(released.released)
        assertFalse(h.state.pressLatched)
        assertNull(h.state.pressedSlotIndex)
        val blocked = h.engine.hitTestFingerPoke(x, y, -0.02f)
        assertFalse(blocked.pressTriggered)
        assertTrue(blocked.cooldownActive)
        assertEquals(1, h.callbackEvents.size)
        h.engine.hitTestFingerPoke(x, y, 0.05f)

        h.advance(2_600L)
        val second = h.engine.hitTestFingerPoke(x, y, -0.02f)
        assertTrue(second.pressTriggered)
        assertEquals(2, h.callbackEvents.size)
    }

    @Test
    fun hitTest_releaseThresholdRearmsAtExactPositiveZ() {
        val profile = singlePageProfile(listOf(key(0, "Recenter", AuraCommandAction("recenter_space"))))
        val h = Harness(initialProfile = profile)
        val (x, y, _) = h.keyCenter(0)

        assertEquals(0, h.engine.hitTestFingerPoke(x, y, 0.05f).hoveredSlotIndex)
        assertTrue(h.engine.hitTestFingerPoke(x, y, -0.02f).pressTriggered)
        val almost = h.engine.hitTestFingerPoke(x, y, 0.024f)
        assertFalse(almost.released)
        assertFalse(h.engine.hitTestFingerPoke(x, y, -0.02f).pressTriggered)
        val released = h.engine.hitTestFingerPoke(x, y, 0.025f)
        assertTrue(released.released)
        val again = h.engine.hitTestFingerPoke(x, y, -0.02f)
        assertTrue(again.pressTriggered)
        assertEquals(2, h.callbackEvents.size)
    }

    @Test
    fun hitTest_pressThresholdAndHoverZBoundaries() {
        val profile = singlePageProfile(listOf(key(0, "Recenter", AuraCommandAction("recenter_space"))))
        val h = Harness(initialProfile = profile)
        val (x, y, _) = h.keyCenter(0)

        val tooFar = h.engine.hitTestFingerPoke(x, y, SpatialStreamDeckEngine.HOVER_MAX_Z_METERS + 0.01f)
        assertNull(tooFar.hoveredSlotIndex)
        val nearThreshold = h.engine.hitTestFingerPoke(x, y, SpatialStreamDeckEngine.PRESS_THROUGH_Z_METERS + 0.001f)
        assertFalse(nearThreshold.pressTriggered)
        val atThreshold = h.engine.hitTestFingerPoke(x, y, SpatialStreamDeckEngine.PRESS_THROUGH_Z_METERS)
        assertTrue(atThreshold.pressTriggered)
    }

    @Test
    fun hitTest_longPressTriggersSecondaryActionOnce() {
        val profile = singlePageProfile(
            listOf(
                key(
                    slot = 0,
                    label = "Armed Toggle",
                    action = ToggleStateAction("armed", "ARMED", "SAFE"),
                    secondaryAction = AuraCommandAction("recenter_space"),
                ),
            ),
        )
        val h = Harness(initialProfile = profile)
        val (x, y, _) = h.keyCenter(0)

        val press = h.engine.hitTestFingerPoke(x, y, -0.03f)
        assertTrue(press.pressTriggered)
        assertFalse(press.longPressTriggered)
        val primary = press.events.single()
        assertTrue(primary.action is ToggleStateAction)
        assertEquals(true, primary.stateActive)
        assertEquals(1, h.callbackEvents.size)

        h.advance(599L)
        val notYet = h.engine.hitTestFingerPoke(x, y, -0.02f)
        assertFalse(notYet.longPressTriggered)
        assertTrue(notYet.events.isEmpty())

        h.advance(1L)
        val longPress = h.engine.hitTestFingerPoke(x, y, -0.02f)
        assertTrue(longPress.longPressTriggered)
        assertTrue(longPress.secondaryActionTriggered)
        assertEquals(0, longPress.pressedSlotIndex)
        val secondary = longPress.events.single()
        assertTrue(secondary.secondary)
        assertEquals(AuraCommandAction("recenter_space"), secondary.action)
        assertEquals(RecenterSpaceCommand(includePinned = false), secondary.command)
        assertEquals(2, h.callbackEvents.size)

        h.advance(500L)
        val held = h.engine.hitTestFingerPoke(x, y, -0.02f)
        assertFalse(held.longPressTriggered)
        assertTrue(held.events.isEmpty())
        assertEquals(2, h.callbackEvents.size)
    }

    @Test
    fun hitTest_longPressViaTickWithoutNewSamples() {
        val profile = singlePageProfile(
            listOf(
                key(
                    slot = 0,
                    label = "Ping",
                    action = AuraCommandAction("recenter_space"),
                    secondaryAction = WebhookAction("https://example.com/aura/ping", "POST", "{}"),
                ),
            ),
        )
        val h = Harness(initialProfile = profile)
        val (x, y, _) = h.keyCenter(0)
        assertTrue(h.engine.hitTestFingerPoke(x, y, -0.03f).pressTriggered)

        h.advance(700L)
        val ticked = h.engine.tick()
        assertTrue(ticked.longPressTriggered)
        assertTrue(ticked.secondaryActionTriggered)
        val event = ticked.events.single()
        assertTrue(event.secondary)
        assertTrue(event.action is WebhookAction)
        assertEquals("https://example.com/aura/ping", event.webhookUrl)
        assertEquals(2, h.callbackEvents.size)

        val secondTick = h.engine.tick()
        assertFalse(secondTick.longPressTriggered)
        assertTrue(secondTick.events.isEmpty())
    }

    @Test
    fun hitTest_longPressFallsBackToPrimaryToggle() {
        val h = Harness()
        val (x, y, _) = h.keyCenter(1)
        val press = h.engine.hitTestFingerPoke(x, y, -0.03f)
        assertEquals(true, press.events.single().stateActive)
        assertTrue(h.state.visibleKeys.first { it.slotIndex == 1 }.activeState)

        h.advance(600L)
        val longPress = h.engine.hitTestFingerPoke(x, y, -0.02f)
        assertTrue(longPress.longPressTriggered)
        val secondary = longPress.events.single()
        assertTrue(secondary.secondary)
        assertEquals(false, secondary.stateActive)
        assertFalse(h.state.visibleKeys.first { it.slotIndex == 1 }.activeState)
    }

    @Test
    fun hitTest_movingBetweenKeysUpdatesHover() {
        val h = Harness()
        val first = h.hover(0)
        assertEquals(0, first.hoveredSlotIndex)
        assertEquals("Clip 30s", h.state.hoveredKey?.label)
        val second = h.hover(1)
        assertEquals(1, second.hoveredSlotIndex)
        assertEquals("Mic Mute", second.hoveredKey?.label)
        assertEquals(1, h.state.hoveredSlotIndex)
        assertEquals("Mic Mute", h.state.hoveredKey?.label)
    }

    @Test
    fun hitTest_nonFiniteSampleReleasesLatchedPress() {
        val h = Harness()
        h.poke(0)
        assertTrue(h.state.pressLatched)
        val result = h.engine.hitTestFingerPoke(Float.POSITIVE_INFINITY, 0f, 0f)
        assertTrue(result.released)
        assertFalse(h.state.pressLatched)
        assertNull(h.state.pressedSlotIndex)
    }

    @Test
    fun hitTest_cooldownBlocksPokeAndReportsRemaining() {
        val h = Harness()
        val first = h.poke(0)
        assertTrue(first.pressTriggered)
        assertEquals(1, h.callbackEvents.size)
        assertTrue(h.retract(0).released)

        h.advance(100L)
        val blocked = h.poke(0)
        assertFalse(blocked.pressTriggered)
        assertFalse(blocked.pokeThrough)
        assertTrue(blocked.cooldownActive)
        assertEquals(2_400L, blocked.cooldownRemainingMs)
        assertTrue(blocked.events.isEmpty())
        assertEquals(1, h.callbackEvents.size)
        assertTrue(h.retract(0).released)

        h.advance(2_500L)
        val second = h.poke(0)
        assertTrue(second.pressTriggered)
        assertEquals(2, h.callbackEvents.size)
    }

    // ── Rotary pinch dials ──────────────────────────────────────────────────

    @Test
    fun dialsGrid_hoverAndPinchTwistUpdatesDialAndEmitsEvent() {
        val h = Harness()
        h.engine.setGrid(StreamDeckGrid.DIALS_PLUS_2X4)
        assertEquals(StreamDeckGrid.DIALS_PLUS_2X4, h.state.grid)
        val bounds = h.engine.dialBounds(StreamDeckDial.VOLUME) ?: error("Missing volume dial")
        val result = h.engine.hitTestFingerPoke(
            bounds.centerX,
            bounds.centerY,
            0.04f,
            pinchTwistDelta = 0.5f,
        )
        assertEquals(StreamDeckDial.VOLUME, result.hoveredDial)
        assertNull(result.hoveredSlotIndex)
        assertEquals(2, result.dialDeltaSteps)
        assertEquals(10, result.dialValueDelta)
        assertEquals(70, result.dialValue)
        assertEquals(70, h.state.dialValues[StreamDeckDial.VOLUME])
        val event = result.events.single()
        assertTrue(event.action is RotaryAdjustAction)
        assertEquals(StreamDeckDial.VOLUME, event.dial)
        assertEquals(70, event.dialValue)
        assertEquals(2, event.dialDeltaSteps)
        assertEquals(8, event.slotIndex)
        assertEquals(10, event.dialDelta)
        assertEquals(1, h.callbackEvents.size)
    }

    @Test
    fun dials_negativeTwistDecrementsAndClampsAtMinimum() {
        val h = Harness()
        h.engine.setGrid(StreamDeckGrid.DIALS_PLUS_2X4)
        assertEquals(5, h.engine.setDialValue(StreamDeckDial.VOLUME, 5))
        assertEquals(5, h.state.dialValues[StreamDeckDial.VOLUME])
        val result = h.engine.applyRotaryTwist(StreamDeckDial.VOLUME, -1.0f)
        assertEquals(-4, result.dialDeltaSteps)
        assertEquals(-5, result.dialValueDelta)
        assertEquals(0, result.dialValue)
        assertEquals(0, h.state.dialValues[StreamDeckDial.VOLUME])
        assertEquals(1, result.events.size)

        val clamped = h.engine.applyRotaryTwist(StreamDeckDial.VOLUME, -0.3f)
        assertEquals(0, clamped.dialValue)
        assertEquals(0, clamped.dialValueDelta)
        assertEquals(0, h.state.dialValues[StreamDeckDial.VOLUME])
    }

    @Test
    fun dials_twistAccumulatorCarriesResidualAcrossSamples() {
        val h = Harness()
        h.engine.setGrid(StreamDeckGrid.DIALS_PLUS_2X4)
        val partial = h.engine.applyRotaryTwist(StreamDeckDial.VOLUME, 0.20f)
        assertEquals(0, partial.dialDeltaSteps)
        assertEquals(60, partial.dialValue)
        assertTrue(partial.events.isEmpty())

        val crossed = h.engine.applyRotaryTwist(StreamDeckDial.VOLUME, 0.10f)
        assertEquals(1, crossed.dialDeltaSteps)
        assertEquals(65, crossed.dialValue)
        assertEquals(1, crossed.events.size)
        assertEquals(65, h.state.dialValues[StreamDeckDial.VOLUME])
    }

    @Test
    fun dials_zoomAndDimmingUseTheirOwnRanges() {
        val h = Harness()
        h.engine.setGrid(StreamDeckGrid.DIALS_PLUS_2X4)
        val zoomUp = h.engine.applyRotaryTwist(StreamDeckDial.ZOOM, 0.5f)
        assertEquals(140, zoomUp.dialValue)
        val dimDown = h.engine.applyRotaryTwist(StreamDeckDial.DIMMING, -1.0f)
        // Default 3, -4 steps * 1 = -4 -> clamped to 0.
        assertEquals(0, dimDown.dialValue)
        assertEquals(-3, dimDown.dialValueDelta)
    }

    @Test
    fun nonDialsGrid_ignoresDialRegionTwist() {
        val h = Harness()
        val dialBounds = StreamDeckGeometry.dialBounds(StreamDeckGrid.DIALS_PLUS_2X4, StreamDeckDial.VOLUME)!!
        val result = h.engine.hitTestFingerPoke(
            dialBounds.centerX,
            dialBounds.centerY,
            0.04f,
            pinchTwistDelta = 0.9f,
        )
        assertNull(result.hoveredDial)
        assertEquals(0, result.dialDeltaSteps)
        assertTrue(result.events.isEmpty())
        assertEquals(60, h.state.dialValues[StreamDeckDial.VOLUME])
    }

    // ── Grid switching + geometry ───────────────────────────────────────────

    @Test
    fun setGrid_updatesVisibleKeysAndDials() {
        val h = Harness()
        assertEquals(15, h.state.visibleKeys.size)

        h.engine.setGrid(StreamDeckGrid.COMPACT_2X4)
        assertEquals(StreamDeckGrid.COMPACT_2X4, h.state.profile.grid)
        assertEquals(8, h.state.visibleKeys.size)
        assertEquals((0..7).toList(), h.state.visibleKeys.map { it.slotIndex })

        h.engine.setGrid(StreamDeckGrid.XL_4X8)
        assertEquals(15, h.state.visibleKeys.size)
        assertEquals(StreamDeckGrid.XL_4X8, h.state.grid)

        h.engine.selectGrid(StreamDeckGrid.DIALS_PLUS_2X4)
        assertEquals(8, h.state.visibleKeys.size)
        assertEquals(4, h.state.dials.size)
        assertTrue(h.state.grid.hasDials)
    }

    @Test
    fun compactWristGrid_hidesOutOfRangeKeysFromActivationAndHitTesting() {
        val h = Harness()
        h.engine.setGrid(StreamDeckGrid.COMPACT_2X4)
        assertTrue(h.engine.pressKey(12).isEmpty())
        assertEquals(StreamDeckPageIds.GAMER_COCKPIT, h.state.currentPageId)
        val hiddenBounds = StreamDeckGeometry.slotBounds(StreamDeckGrid.COMPACT_2X4, 12)
        assertNull(hiddenBounds)
        assertTrue(h.engine.pressKey(0).isNotEmpty())
    }

    @Test
    fun geometry_allGridSlotsAndDialsHaveConsistentBounds() {
        StreamDeckGrid.entries.forEach { grid ->
            for (slot in 0 until grid.keyCount) {
                val bounds = StreamDeckGeometry.slotBounds(grid, slot)
                assertNotNull(bounds)
                bounds!!
                assertTrue(bounds.contains(bounds.centerX, bounds.centerY))
                assertEquals(slot, StreamDeckGeometry.slotAt(grid, bounds.centerX, bounds.centerY))
                assertTrue(bounds.width > 0f && bounds.height > 0f)
            }
            if (grid.hasDials) {
                for (dial in grid.supportedDials) {
                    val bounds = StreamDeckGeometry.dialBounds(grid, dial)
                    assertNotNull(bounds)
                    bounds!!
                    assertEquals(dial, StreamDeckGeometry.dialAt(grid, bounds.centerX, bounds.centerY))
                }
                assertEquals(4, grid.supportedDials.size)
            } else {
                assertNull(StreamDeckGeometry.dialAt(grid, 0f, 0f))
            }
        }
        assertNull(StreamDeckGeometry.slotAt(StreamDeckGrid.CLASSIC_3X5, 10f, 10f))
        assertNull(StreamDeckGeometry.slotBounds(StreamDeckGrid.CLASSIC_3X5, -1))
        assertNull(StreamDeckGeometry.slotBounds(StreamDeckGrid.CLASSIC_3X5, 15))
        assertNull(StreamDeckGeometry.dialBounds(StreamDeckGrid.CLASSIC_3X5, StreamDeckDial.VOLUME))
    }

    @Test
    fun engineGeometryHelpersExposeBoundsAndCenters() {
        val h = Harness()
        val bounds = h.engine.keyBounds(0)!!
        val center = h.engine.slotCenter(0)!!
        assertFloatEquals(bounds.centerX, center.first)
        assertFloatEquals(bounds.centerY, center.second)
        assertFloatEquals(0f, center.third)
        assertNull(h.engine.keyBounds(99))
        h.engine.setGrid(StreamDeckGrid.DIALS_PLUS_2X4)
        assertNotNull(h.engine.dialBounds(StreamDeckDial.ZOOM))
    }

    // ── Profile export / import + validation ────────────────────────────────

    @Test
    fun profileExportImport_roundTripsTogglesGridAndDialValues() {
        val h = Harness()
        h.engine.pressKey(1) // toggle mic_muted on
        h.engine.setGrid(StreamDeckGrid.XL_4X8)
        h.engine.setDialValue(StreamDeckDial.VOLUME, 75)

        val json = h.engine.exportProfile(prettyPrint = true)
        assertTrue(json.contains("\n"))
        assertTrue(json.contains("\"grid\""))
        assertTrue(json.contains("\"mic_muted\": true"))
        assertEquals(json, h.engine.exportProfileJson(prettyPrint = true))

        val restored = SpatialStreamDeckEngine(clock = { 20_000L })
        assertTrue(restored.importProfile(json))
        val state = restored.state.value
        assertEquals(StreamDeckGrid.XL_4X8, state.profile.grid)
        assertEquals(true, state.profile.toggleStates["mic_muted"])
        assertTrue(state.visibleKeys.first { it.slotIndex == 1 }.activeState)
        assertEquals(75, state.dialValues[StreamDeckDial.VOLUME])
        assertEquals(StreamDeckPageIds.GAMER_COCKPIT, state.currentPageId)
        assertEquals(listOf(StreamDeckPageIds.GAMER_COCKPIT), state.navStack)
        assertTrue(state.eventLog.isEmpty())
        assertNull(state.lastActionEvent)
    }

    @Test
    fun importProfile_rejectsMalformedOrInvalidJsonWithoutMutation() {
        val h = Harness()
        assertTrue(h.engine.nextPage())
        assertEquals(StreamDeckPageIds.STREAMER_STUDIO, h.state.currentPageId)

        assertFalse(h.engine.importProfile("not json at all"))
        assertEquals(StreamDeckPageIds.STREAMER_STUDIO, h.state.currentPageId)

        val emptyPages = """{"id":"bad","name":"Bad","grid":"classic_3x5","pages":[]}"""
        assertFalse(h.engine.importProfile(emptyPages))
        assertEquals(StreamDeckPageIds.STREAMER_STUDIO, h.state.currentPageId)
        assertTrue(h.engine.validateProfileJson(emptyPages).isNotEmpty())

        assertFalse(h.engine.importProfile(""))
        val result = h.engine.importProfileResult(emptyPages)
        assertTrue(result is StreamDeckProfileImportResult.Failure)
        assertTrue((result as StreamDeckProfileImportResult.Failure).errors.isNotEmpty())
    }

    @Test
    fun importProfileResult_returnsSuccessForValidProfile() {
        val json = StreamDeckProfileCodec.encode(singlePageProfile(listOf(key(0, "Home", NavigateBackAction))))
        val result = Harness().engine.importProfileResult(json)
        assertTrue(result is StreamDeckProfileImportResult.Success)
        val profile = (result as StreamDeckProfileImportResult.Success).profile
        assertEquals("test", profile.id)
        assertEquals("test-page", profile.pages.single().id)
    }

    @Test
    fun profileValidation_catchesDuplicatePagesSlotsRangesAndFolderRefs() {
        val duplicatePages = StreamDeckProfile(
            id = "dup",
            name = "Dup",
            pages = listOf(
                StreamDeckPage(id = "same", title = "A"),
                StreamDeckPage(id = "same", title = "B"),
            ),
        )
        assertTrue(duplicatePages.validate().any { it.contains("Duplicate page id") })

        val duplicateSlots = singlePageProfile(
            keys = listOf(
                key(0, "A", AuraCommandAction("recenter_space")),
                key(0, "B", AuraCommandAction("recenter_space")),
            ),
        )
        assertTrue(duplicateSlots.validate().any { it.contains("duplicate slotIndex") })

        val outOfRange = singlePageProfile(listOf(key(99, "TooHigh", AuraCommandAction("recenter_space"))))
        assertTrue(outOfRange.validate().any { it.contains("slotIndex out of range") })

        val badFolder = singlePageProfile(listOf(key(0, "Missing", OpenFolderAction("missing-folder"))))
        assertTrue(badFolder.validate().any { it.contains("unknown folder") })

        val negativeCooldown = singlePageProfile(listOf(key(0, "Neg", NavigateBackAction, cooldownMs = -5L)))
        assertTrue(negativeCooldown.validate().any { it.contains("cooldownMs must be >= 0") })
    }

    @Test
    fun profileValidation_catchesMalformedActionsAndDials() {
        val actions = listOf(
            key(0, "Blank command", AuraCommandAction("   ")),
            key(1, "Bad params", AuraCommandAction("recenter_space", "[]")),
            key(2, "Empty macro", MultiStepMacroAction(emptyList())),
            key(3, "Bad webhook", WebhookAction("ftp://example.com/hook", "POST", "{}")),
            key(4, "Bad method", WebhookAction("https://example.com/hook", "TRACE", "{}")),
            key(5, "Bad body", WebhookAction("https://example.com/hook", "POST", "{")),
            key(6, "Empty chord", KeystrokeChordAction(keys = emptyList())),
            key(7, "Bad rotary", RotaryAdjustAction(dial = StreamDeckDial.VOLUME, step = 0)),
            key(8, "Blank toggle", ToggleStateAction("   ")),
        )
        val errors = singlePageProfile(actions).validate()
        assertTrue(errors.any { it.contains("commandName must not be blank") })
        assertTrue(errors.any { it.contains("parametersJson must be a JSON object") })
        assertTrue(errors.any { it.contains("macro must contain at least one step") })
        assertTrue(errors.any { it.contains("webhook url must start with") })
        assertTrue(errors.any { it.contains("unsupported webhook method") })
        assertTrue(errors.any { it.contains("webhook bodyJson is not valid JSON") })
        assertTrue(errors.any { it.contains("keystroke chord requires at least one key") })
        assertTrue(errors.any { it.contains("rotary step must be > 0") })
        assertTrue(errors.any { it.contains("stateKey must not be blank") })

        val badDial = StreamDeckProfile(dialSettings = listOf(StreamDeckDialSetting(StreamDeckDial.VOLUME, 200)))
        assertTrue(badDial.validate().any { it.contains("out of range") })

        val duplicateDial = StreamDeckProfile(
            dialSettings = listOf(
                StreamDeckDialSetting(StreamDeckDial.MIC, 50),
                StreamDeckDialSetting(StreamDeckDial.MIC, 60),
            ),
        )
        assertTrue(duplicateDial.validate().any { it.contains("Duplicate dial setting") })
    }

    @Test
    fun customProfileWithAllActionTypes_roundTripsAndDispatches() {
        val folder = StreamDeckPage(
            id = "folder-1",
            title = "Folder One",
            keys = listOf(key(0, "Back", NavigateBackAction)),
        )
        val allActions = listOf(
            key(0, "Refresh 120", AuraCommandAction("set_refresh_rate", """{"hz":120}""")),
            key(
                1,
                "Macro",
                MultiStepMacroAction(
                    steps = listOf(
                        AuraCommandAction("recenter_space"),
                        WebhookAction("https://example.com/hook", "POST", "{}"),
                    ),
                    stepDelayMs = 50L,
                ),
            ),
            key(2, "Open Folder", OpenFolderAction("folder-1", "Folder One")),
            key(3, "Back", NavigateBackAction),
            key(4, "Toggle", ToggleStateAction("custom_toggle", "ON", "OFF")),
            key(5, "Mic +", RotaryAdjustAction(StreamDeckDial.MIC, step = 5, minValue = 0, maxValue = 100)),
            key(6, "Hook", WebhookAction("https://example.com/hook2", "PUT", """{"ok":true}""")),
            key(7, "Chord", KeystrokeChordAction(keys = listOf("M"), modifiers = listOf("CTRL", "SHIFT"), holdMs = 50L)),
        )
        val profile = singlePageProfile(keys = allActions, folders = listOf(folder))
        assertTrue(profile.validate().isEmpty())

        val h = Harness(initialProfile = profile)
        val json = h.engine.exportProfile()
        val restored = SpatialStreamDeckEngine()
        assertTrue(restored.importProfile(json))
        val restoredKeys = restored.state.value.visibleKeys.associateBy { it.slotIndex }
        assertEquals(allActions.map { it.normalized() }, restoredKeys.values.sortedBy { it.slotIndex }.map { it.normalized() })
        assertEquals(allActions[0].action.normalized(), restoredKeys.getValue(0).action)
        assertEquals(allActions[1].action.normalized(), restoredKeys.getValue(1).action)
        assertEquals(allActions[2].action.normalized(), restoredKeys.getValue(2).action)
        assertEquals(allActions[3].action.normalized(), restoredKeys.getValue(3).action)
        assertEquals(allActions[4].action.normalized(), restoredKeys.getValue(4).action)
        assertEquals(allActions[5].action.normalized(), restoredKeys.getValue(5).action)
        assertEquals(allActions[6].action.normalized(), restoredKeys.getValue(6).action)
        assertEquals(allActions[7].action.normalized(), restoredKeys.getValue(7).action)

        val macroEvents = restored.pressKey(1)
        assertEquals(2, macroEvents.size)
        assertEquals(RecenterSpaceCommand(), macroEvents[0].command)
        assertTrue(macroEvents[1].action is WebhookAction)

        val folderEvent = restored.pressKey(2).single()
        assertTrue(folderEvent.navigationChanged)
        assertEquals("folder-1", restored.state.value.currentPageId)
        assertTrue(restored.pressKey(0).single().let { it.action is NavigateBackAction && it.navigationChanged })
        assertEquals("test-page", restored.state.value.currentPageId)
    }

    @Test
    fun eventDispatcher_logsBoundedHistoryAndInvokesCallback() {
        val h = Harness()
        val all = mutableListOf<StreamDeckActionEvent>()
        repeat(70) {
            all += h.engine.dispatchAction(AuraCommandAction("recenter_space"))
        }
        assertEquals(70, h.callbackEvents.size)
        assertEquals(70, all.size)
        assertEquals(SpatialStreamDeckEngine.MAX_EVENT_LOG, h.state.eventLog.size)
        assertEquals(all.last(), h.state.lastActionEvent)
        assertEquals(h.callbackEvents.last(), h.state.lastActionEvent)
        assertEquals(SpatialStreamDeckEngine.MAX_EVENT_LOG, h.engine.events.replayCache.size)
        assertEquals(all.last(), h.engine.events.replayCache.last())
    }

    @Test
    fun actionNormalization_trimsUppercasesAndClamps() {
        val chord = KeystrokeChordAction(keys = listOf(" m "), modifiers = listOf(" ctrl "), holdMs = -5L)
            .normalized() as KeystrokeChordAction
        assertEquals(listOf("M"), chord.keys)
        assertEquals(listOf("CTRL"), chord.modifiers)
        assertEquals(0L, chord.holdMs)
        assertEquals("CTRL+M", chord.chordLabel)

        val hook = WebhookAction(" https://example.com/hook ", " post ", "").normalized() as WebhookAction
        assertEquals("https://example.com/hook", hook.url)
        assertEquals("POST", hook.method)
        assertEquals("{}", hook.bodyJson)

        val rotary = RotaryAdjustAction(StreamDeckDial.VOLUME, step = 0, minValue = 120, maxValue = -5)
            .normalized() as RotaryAdjustAction
        assertEquals(1, rotary.step)
        assertEquals(0, rotary.minValue)
        assertEquals(100, rotary.maxValue)

        val key = StreamDeckKey(
            slotIndex = 0,
            label = "  Trim  ",
            iconGlyph = " ",
            accentHex = "#abc",
            action = AuraCommandAction("  recenter_space  ", "  "),
            cooldownMs = -10L,
            badgeText = "  GO  ",
        ).normalized()
        assertEquals("Trim", key.label)
        assertEquals("•", key.iconGlyph)
        assertEquals("#AABBCC", key.accentHex)
        assertEquals(AuraCommandAction("recenter_space", "{}"), key.action)
        assertEquals(0L, key.cooldownMs)
        assertEquals("GO", key.badgeText)
    }

    @Test
    fun colors_normalizeAndMeasureAdditiveLuminance() {
        assertEquals("#AABBCC", StreamDeckColors.normalizeHex("#abc"))
        assertEquals("#38BDF8", StreamDeckColors.normalizeHex("nonsense", StreamDeckColors.CYAN))
        assertEquals("#FFFFFF", StreamDeckColors.normalizeHex("", "also-bad"))
        assertFloatEquals(1f, StreamDeckColors.luminance("#FFFFFF"), 0.001f)
        assertFloatEquals(0f, StreamDeckColors.luminance("#000000"), 0.001f)
        assertTrue(StreamDeckColors.isHighContrast("#FFFFFF"))
        assertTrue(StreamDeckColors.isHighContrast(StreamDeckColors.CYAN))
        assertFalse(StreamDeckColors.isHighContrast("#000000"))
        assertTrue(StreamDeckColors.HIGH_CONTRAST_ACCENTS.all { it.length == 7 })
    }

    @Test
    fun resetToDefaultProfile_restoresPagesGridAndDials() {
        val h = Harness()
        h.engine.setGrid(StreamDeckGrid.DIALS_PLUS_2X4)
        h.engine.nextPage()
        h.engine.setDialValue(StreamDeckDial.VOLUME, 10)
        val state = h.engine.resetToDefaultProfile()
        assertEquals(StreamDeckGrid.CLASSIC_3X5, state.grid)
        assertEquals(StreamDeckPageIds.GAMER_COCKPIT, state.currentPageId)
        assertEquals(60, state.dialValues[StreamDeckDial.VOLUME])
    }

    private fun assertFloatEquals(expected: Float, actual: Float, delta: Float = 0.0001f) {
        assertEquals(expected.toDouble(), actual.toDouble(), delta.toDouble())
    }
}
