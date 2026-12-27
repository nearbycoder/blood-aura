package com.bloodaura.core.input

import com.bloodaura.core.protocol.AnchorMode
import com.bloodaura.core.protocol.ArrangeWorkspaceCommand
import com.bloodaura.core.protocol.AudioControlCommand
import com.bloodaura.core.protocol.AuraCommand
import com.bloodaura.core.protocol.AuraCommandCatalog
import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.CaptureKind
import com.bloodaura.core.protocol.CaptureSpatialMomentCommand
import com.bloodaura.core.protocol.CloseAppCommand
import com.bloodaura.core.protocol.CustomizeThemeCommand
import com.bloodaura.core.protocol.FocusWindowCommand
import com.bloodaura.core.protocol.GamingProfileCommand
import com.bloodaura.core.protocol.LaunchBloodXrWorldCommand
import com.bloodaura.core.protocol.ListOpenWindowsCommand
import com.bloodaura.core.protocol.LoadWorkspaceSnapshotCommand
import com.bloodaura.core.protocol.MediaAction
import com.bloodaura.core.protocol.MediaControlCommand
import com.bloodaura.core.protocol.MoveResizeWindowCommand
import com.bloodaura.core.protocol.MutateXrSceneCommand
import com.bloodaura.core.protocol.OpenAppCommand
import com.bloodaura.core.protocol.PinWindowCommand
import com.bloodaura.core.protocol.RecenterSpaceCommand
import com.bloodaura.core.protocol.SaveWorkspaceSnapshotCommand
import com.bloodaura.core.protocol.SetDisplayBrightnessCommand
import com.bloodaura.core.protocol.SetElectrochromicDimmingCommand
import com.bloodaura.core.protocol.SetRefreshRateCommand
import com.bloodaura.core.protocol.SetVoicePersonaCommand
import com.bloodaura.core.protocol.StartVoiceCloneCommand
import com.bloodaura.core.protocol.SwitchModeCommand
import com.bloodaura.core.protocol.ThemePresetId
import com.bloodaura.core.protocol.ToggleHandRaysCommand
import com.bloodaura.core.protocol.WorkspaceLayout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BluetoothHidMacroEngineTest {

    // ── Helpers ───────────────────────────────────────────────────────────

    private fun engine(
        bindings: List<HidMacroBinding> = emptyList(),
        debounceWindowMs: Long = BluetoothHidMacroEngine.DEFAULT_DEBOUNCE_WINDOW_MS,
    ): BluetoothHidMacroEngine =
        BluetoothHidMacroEngine(initialBindings = bindings, debounceWindowMs = debounceWindowMs)

    private fun single(
        id: String,
        chord: HidChord,
        command: AuraCommand = RecenterSpaceCommand(),
        mode: AuraMode? = null,
        label: String = id,
    ): HidMacroBinding = HidMacroBinding(
        id = id,
        chord = chord,
        steps = listOf(HidMacroStep(command)),
        label = label,
        mode = mode,
    )

    private fun kb(keyCode: Int = KeyCodes.A, vararg modifiers: KeyModifier): HidChord =
        HidChord.keyboard(keyCode, *modifiers)

    private fun ring(pattern: HidTapPattern, vararg modifiers: KeyModifier): HidChord =
        HidChord.ring(pattern, *modifiers)

    private val ctrlA = kb(KeyCodes.A, KeyModifier.CTRL)
    private val ctrlB = kb(KeyCodes.B, KeyModifier.CTRL)
    private val ringSingle = ring(HidTapPattern.SINGLE_TAP)
    private val ringDouble = ring(HidTapPattern.DOUBLE_TAP)
    private val ringLong = ring(HidTapPattern.LONG_PRESS)
    private val presenterNext = HidChord.presenter(HidKeyCodes.PRESENTER_NEXT)

    /** One representative command instance for each of the 24 protocol commands. */
    private val all24Commands: List<AuraCommand> = listOf(
        OpenAppCommand(target = "com.android.chrome"),
        CloseAppCommand(),
        FocusWindowCommand(windowId = "win-1"),
        ArrangeWorkspaceCommand(WorkspaceLayout.PANORAMIC_ARC),
        MoveResizeWindowCommand(windowId = "win-1", x = 1.2f, scale = 1.1f),
        PinWindowCommand(windowId = "win-1", anchorMode = AnchorMode.WORLD_6DOF),
        SwitchModeCommand(AuraMode.IMAX_CINEMA),
        SetElectrochromicDimmingCommand(level = 4, auto = false),
        SetRefreshRateCommand(hz = 120),
        SetDisplayBrightnessCommand(percent = 70),
        MediaControlCommand(MediaAction.TOGGLE),
        AudioControlCommand(volumePercent = 60, mute = false),
        LaunchBloodXrWorldCommand(worldId = "crimson-arena", immersive = true),
        MutateXrSceneCommand(accentColorHex = "#FF2244", gridIntensity = 0.8f),
        GamingProfileCommand(lowLatencyMode = true, fpsOverlay = true),
        SetVoicePersonaCommand(voiceId = "amelia", language = "en", spatialCaptions = true),
        StartVoiceCloneCommand(voiceName = "my-voice", language = "en"),
        SaveWorkspaceSnapshotCommand(snapshotName = "desk-1"),
        LoadWorkspaceSnapshotCommand(snapshotName = "desk-1"),
        RecenterSpaceCommand(includePinned = true),
        ToggleHandRaysCommand(raysVisible = true),
        CustomizeThemeCommand(preset = ThemePresetId.BLOOD_CRIMSON),
        ListOpenWindowsCommand,
        CaptureSpatialMomentCommand(kind = CaptureKind.CLIP_15S),
    )

    // ── Chords and validation ─────────────────────────────────────────────

    @Test
    fun chords_buildersAndDisplayNamesCoverKeyboardPresenterAndRing() {
        val keyboard = HidChord.keyboard(KeyCodes.P, KeyModifier.CTRL, KeyModifier.SHIFT)
        assertEquals(HidDeviceKind.BLUETOOTH_KEYBOARD, keyboard.device)
        assertEquals(KeyCodes.P, keyboard.keyCode)
        assertEquals(setOf(KeyModifier.CTRL, KeyModifier.SHIFT), keyboard.modifiers)
        assertEquals(HidTapPattern.PRESS, keyboard.tapPattern)
        // Modifiers display in KeyModifier ordinal order (Shift before Ctrl).
        assertEquals("Shift+Ctrl+P", keyboard.displayName)

        val superA = HidChord.keyboard(KeyCodes.A, KeyModifier.SUPER)
        assertEquals("Super+A", superA.displayName)

        val presenter = HidChord.presenter(HidKeyCodes.PRESENTER_NEXT)
        assertEquals(HidDeviceKind.PRESENTATION_CLICKER, presenter.device)
        assertEquals("Next Slide", presenter.displayName)

        val ringSingleTap = HidChord.ring(HidTapPattern.SINGLE_TAP)
        assertEquals(HidDeviceKind.SMART_RING, ringSingleTap.device)
        assertEquals(HidKeyCodes.RING_TAP, ringSingleTap.keyCode)
        assertEquals(HidTapPattern.SINGLE_TAP, ringSingleTap.tapPattern)
        assertEquals("Ring Single-Tap", ringSingleTap.displayName)

        val ringDoubleTap = ring(HidTapPattern.DOUBLE_TAP)
        val ringLongPress = ring(HidTapPattern.LONG_PRESS)
        assertEquals("Ring Double-Tap", ringDoubleTap.displayName)
        assertEquals("Ring Long-Press", ringLongPress.displayName)
        assertEquals(
            "Ctrl+Ring Double-Tap",
            HidChord.ring(HidTapPattern.DOUBLE_TAP, KeyModifier.CTRL).displayName,
        )

        // Same key with different tap patterns produces distinct chords.
        assertEquals(3, setOf(ringSingleTap, ringDoubleTap, ringLongPress).size)
        // Ring surface single tap and long press differ from key press chords.
        assertFalse(ringSingleTap == HidChord.keyboard(HidKeyCodes.RING_TAP))
    }

    @Test
    fun chords_rejectInvalidDefinitions() {
        assertThrows(IllegalArgumentException::class.java) {
            HidChord(HidDeviceKind.SMART_RING, HidKeyCodes.RING_TAP)
        }
        assertThrows(IllegalArgumentException::class.java) {
            HidChord.ring(HidTapPattern.PRESS)
        }
        assertThrows(IllegalArgumentException::class.java) {
            HidChord(HidDeviceKind.BLUETOOTH_KEYBOARD, 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            HidChord(HidDeviceKind.BLUETOOTH_KEYBOARD, -5)
        }
    }

    @Test
    fun bindings_enforceStepLimitsAndDelays() {
        val noSteps = assertThrows(IllegalArgumentException::class.java) {
            HidMacroBinding("empty", ctrlA, emptyList())
        }
        assertTrue(noSteps.message!!.contains("at least one step"))

        val nineSteps = List(9) { HidMacroStep(RecenterSpaceCommand()) }
        val tooMany = assertThrows(IllegalArgumentException::class.java) {
            HidMacroBinding("too-long", ctrlA, nineSteps)
        }
        assertTrue(tooMany.message!!.contains("maximum is 8"))

        val eightSteps = List(8) { index ->
            HidMacroStep(SetElectrochromicDimmingCommand(level = index % 6), delayMs = index * 10L)
        }
        val max = HidMacroBinding("max-length", ctrlA, eightSteps)
        assertEquals(8, max.steps.size)
        assertTrue(max.isMultiStep)
        assertEquals(8, max.commands.size)

        assertThrows(IllegalArgumentException::class.java) {
            HidMacroStep(RecenterSpaceCommand(), delayMs = -1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            HidMacroBinding("   ", ctrlA, listOf(HidMacroStep(RecenterSpaceCommand())))
        }
        assertThrows(IllegalArgumentException::class.java) {
            BluetoothHidMacroEngine(emptyList(), debounceWindowMs = -1)
        }
    }

    @Test
    fun defaults_shipConflictFreeBindingsAcrossAllDeviceKinds() {
        val bindings = BluetoothHidMacroEngine.DEFAULT_BINDINGS
        assertEquals(BluetoothHidMacroEngine.DEFAULT_BINDING_COUNT, bindings.size)
        assertEquals(14, bindings.size)
        assertEquals(bindings.size, bindings.map { it.id }.toSet().size)
        assertTrue(BluetoothHidMacroEngine.findConflicts(bindings).isEmpty())

        val defaults = BluetoothHidMacroEngine()
        assertEquals(14, defaults.size)
        assertTrue(defaults.bindings.any { it.mode == null && it.chord.device == HidDeviceKind.BLUETOOTH_KEYBOARD })
        assertTrue(defaults.bindings.any { it.chord.device == HidDeviceKind.PRESENTATION_CLICKER })
        assertTrue(defaults.bindings.any { it.chord.device == HidDeviceKind.SMART_RING })
        assertTrue(defaults.bindings.any { it.isMultiStep })
        assertTrue(defaults.bindings.any { it.mode != null })

        // Every default uses one of the 24 canonical protocol command names.
        for (binding in bindings) {
            for (command in binding.commands) {
                assertTrue(
                    "Unexpected command ${command.name}",
                    command.name in AuraCommandCatalog.NAMES,
                )
            }
        }

        // Every ring tap pattern and a modifier chord ship in defaults.
        assertNotNull(defaults.resolve(ringSingle, AuraMode.SPATIAL_PARTY))
        assertNotNull(defaults.resolve(ringDouble, AuraMode.SPATIAL_PARTY))
        assertNotNull(defaults.resolve(ringLong, AuraMode.SPATIAL_PARTY))
        assertNotNull(
            defaults.resolve(ring(HidTapPattern.DOUBLE_TAP, KeyModifier.CTRL), AuraMode.SPATIAL_PARTY),
        )
    }

    @Test
    fun defaults_presenterAndRingMappingsResolveInEveryMode() {
        val defaults = BluetoothHidMacroEngine()
        for (mode in AuraMode.entries) {
            val next = defaults.resolve(presenterNext, mode)
            assertNotNull(next)
            val expectedNext = if (mode == AuraMode.IMAX_CINEMA) {
                MediaControlCommand(MediaAction.TOGGLE_SUBTITLES)
            } else {
                MediaControlCommand(MediaAction.NEXT)
            }
            assertEquals(listOf(expectedNext), next!!.commands)
        }

        val ringDefault = defaults.resolve(ringSingle, AuraMode.SPATIAL_PARTY)
        assertEquals(listOf(RecenterSpaceCommand()), ringDefault!!.commands)
        val ringHyper = defaults.resolve(ringSingle, AuraMode.HYPER_GAMING)
        assertEquals(
            listOf(
                GamingProfileCommand(
                    lowLatencyMode = true,
                    fpsOverlay = true,
                    crosshairHud = true,
                ),
            ),
            ringHyper!!.commands,
        )

        val dimmingCycle = defaults.binding("keyboard-dimming-cycle")!!
        assertEquals(2, dimmingCycle.steps.size)
        assertEquals(250L, dimmingCycle.steps[1].delayMs)
        assertEquals(
            SetElectrochromicDimmingCommand(level = 5, auto = false),
            dimmingCycle.steps[0].command,
        )
        assertEquals(
            SetElectrochromicDimmingCommand(level = 0, auto = false),
            dimmingCycle.steps[1].command,
        )
    }

    // ── Global binding and resolution ─────────────────────────────────────

    @Test
    fun bind_globalChordsResolveInAllFiveModes() {
        val bindings = listOf(
            single("kb", ctrlA, RecenterSpaceCommand()),
            single("presenter", presenterNext, MediaControlCommand(MediaAction.NEXT)),
            single("ring-single", ringSingle, ListOpenWindowsCommand),
            single("ring-double", ringDouble, CaptureSpatialMomentCommand(CaptureKind.PHOTO)),
            single("ring-long", ringLong, SetDisplayBrightnessCommand(percent = 50)),
        )
        val e = engine(bindings)
        assertEquals(5, e.size)
        assertTrue(bindings.all { it.isGlobal })

        for (mode in AuraMode.entries) {
            assertEquals("kb", e.resolve(ctrlA, mode)?.id)
            assertEquals("presenter", e.resolve(presenterNext, mode)?.id)
            assertEquals("ring-single", e.resolve(ringSingle, mode)?.id)
            assertEquals("ring-double", e.resolve(ringDouble, mode)?.id)
            assertEquals("ring-long", e.resolve(ringLong, mode)?.id)
            assertEquals(
                listOf(RecenterSpaceCommand()),
                e.resolveCommands(ctrlA, mode),
            )
            assertNull(e.resolve(kb(KeyCodes.Z), mode))
        }
    }

    @Test
    fun bind_multiStepMacroPreservesOrderDelaysAndCommands() {
        val steps = listOf(
            HidMacroStep(SwitchModeCommand(AuraMode.IMAX_CINEMA), delayMs = 0L),
            HidMacroStep(SetElectrochromicDimmingCommand(level = 5, auto = false), delayMs = 100L),
            HidMacroStep(MediaControlCommand(MediaAction.TOGGLE), delayMs = 250L),
            HidMacroStep(ListOpenWindowsCommand, delayMs = 25L),
        )
        val binding = HidMacroBinding(
            id = "cinema-macro",
            chord = kb(KeyCodes.C, KeyModifier.ALT),
            steps = steps,
            label = "Cinema mode macro",
        )
        val e = engine(listOf(binding))
        val resolved = e.bindings.single()
        assertEquals(binding, resolved)
        assertEquals(4, resolved.steps.size)
        assertTrue(resolved.isMultiStep)
        assertEquals("Cinema mode macro", resolved.displayLabel)
        assertEquals(
            listOf("switch_mode", "set_electrochromic_dimming", "media_control", "list_open_windows"),
            resolved.commands.map { it.name },
        )
        assertEquals(listOf(100L, 250L, 25L), resolved.steps.drop(1).map { it.delayMs })
    }

    @Test
    fun bind_rebindingExistingIdMovesItAndUnbindRemovesIt() {
        val e = engine()
        e.bind(single("macro", ctrlA, RecenterSpaceCommand()))
        assertNotNull(e.binding("macro"))
        assertEquals("macro", e.resolve(ctrlA, AuraMode.COMMAND_CENTER)?.id)

        // Re-bind same id to a new chord: old chord is released.
        e.bind(single("macro", ctrlB, CloseAppCommand()))
        assertEquals(1, e.size)
        assertNull(e.resolve(ctrlA, AuraMode.COMMAND_CENTER))
        assertEquals(CloseAppCommand(), e.resolve(ctrlB, AuraMode.COMMAND_CENTER)?.commands?.single())

        // Same id at same chord updates steps/label in place.
        e.bind(single("macro", ctrlB, RecenterSpaceCommand(), label = "Updated"))
        assertEquals(1, e.size)
        assertEquals("Updated", e.binding("macro")?.displayLabel)
        assertEquals(RecenterSpaceCommand(), e.resolve(ctrlB, AuraMode.COMMAND_CENTER)?.commands?.single())

        assertTrue(e.unbind("macro"))
        assertFalse(e.unbind("macro"))
        assertNull(e.binding("macro"))
        assertNull(e.resolve(ctrlB, AuraMode.COMMAND_CENTER))
        assertEquals(0, e.size)
    }

    @Test
    fun bind_replaceExistingDisplacesConflictingMacro() {
        val e = engine()
        val first = single("first", ctrlA, RecenterSpaceCommand())
        val second = single("second", ctrlA, CloseAppCommand())
        e.bind(first)

        assertThrows(HidMacroConflictException::class.java) {
            e.bind(second)
        }
        assertEquals("first", e.resolve(ctrlA, AuraMode.COMMAND_CENTER)?.id)

        e.bind(second, replaceExisting = true)
        assertEquals(1, e.size)
        assertNull(e.binding("first"))
        assertEquals("second", e.resolve(ctrlA, AuraMode.COMMAND_CENTER)?.id)
        assertEquals(CloseAppCommand(), e.resolve(ctrlA, AuraMode.COMMAND_CENTER)?.commands?.single())
    }

    @Test
    fun bindAll_isAtomicAndCanReplaceExisting() {
        val e = engine(listOf(single("existing", ctrlA, RecenterSpaceCommand())))

        val failure = assertThrows(HidMacroConflictException::class.java) {
            e.bindAll(
                listOf(
                    single("new-ok", ctrlB, CloseAppCommand()),
                    single("new-conflict", ctrlA, MediaControlCommand(MediaAction.NEXT)),
                ),
            )
        }
        assertEquals(HidConflictReason.SHARED_CHORD_IN_MODE, failure.conflict.reason)
        assertEquals(1, e.size)
        assertNull(e.binding("new-ok"))
        assertNull(e.resolve(ctrlB, AuraMode.COMMAND_CENTER))

        e.bindAll(
            listOf(
                single("new-ok", ctrlB, CloseAppCommand()),
                single("replacement", ctrlA, MediaControlCommand(MediaAction.NEXT)),
            ),
            replaceExisting = true,
        )
        assertEquals(2, e.size)
        assertNull(e.binding("existing"))
        assertEquals("new-ok", e.resolve(ctrlB, AuraMode.COMMAND_CENTER)?.id)
        assertEquals("replacement", e.resolve(ctrlA, AuraMode.COMMAND_CENTER)?.id)
    }

    // ── Per-mode overrides ────────────────────────────────────────────────

    @Test
    fun modeOverrides_winOnlyInTheirModeAndFallBackToGlobal() {
        val global = single("global", ctrlA, RecenterSpaceCommand())
        val imax = single("imax-override", ctrlA, SwitchModeCommand(AuraMode.IMAX_CINEMA), AuraMode.IMAX_CINEMA)
        val focus = single("focus-override", ctrlA, SetDisplayBrightnessCommand(percent = 20), AuraMode.FOCUS_POD)
        val sandbox = single("sandbox-override", ctrlA, CaptureSpatialMomentCommand(CaptureKind.PHOTO), AuraMode.SPATIAL_PARTY)

        val e = engine(listOf(global, imax, focus, sandbox))
        assertEquals(4, e.size)
        assertEquals(1, e.modeOverrides(AuraMode.IMAX_CINEMA).size)

        assertEquals("imax-override", e.resolve(ctrlA, AuraMode.IMAX_CINEMA)?.id)
        assertEquals("focus-override", e.resolve(ctrlA, AuraMode.FOCUS_POD)?.id)
        assertEquals("sandbox-override", e.resolve(ctrlA, AuraMode.SPATIAL_PARTY)?.id)
        assertEquals("global", e.resolve(ctrlA, AuraMode.COMMAND_CENTER)?.id)
        assertEquals("global", e.resolve(ctrlA, AuraMode.HYPER_GAMING)?.id)

        // effectiveBindings replaces the global entry with the active override.
        val imaxEffective = e.effectiveBindings(AuraMode.IMAX_CINEMA)
        assertEquals(1, imaxEffective.size)
        assertEquals("imax-override", imaxEffective.single().id)
        val hyperEffective = e.effectiveBindings(AuraMode.HYPER_GAMING)
        assertEquals(1, hyperEffective.size)
        assertEquals("global", hyperEffective.single().id)

        assertEquals(listOf(global, imax, focus, sandbox), e.bindingsForMode(null) + e.bindingsForMode(AuraMode.IMAX_CINEMA) + e.bindingsForMode(AuraMode.FOCUS_POD) + e.bindingsForMode(AuraMode.SPATIAL_PARTY))
    }

    @Test
    fun modeOverrides_bindOverrideForcesScopeAndClearRemovesOnlyMode() {
        val e = engine(listOf(single("global", ctrlA, RecenterSpaceCommand())))
        // Incoming binding has a different mode; bindOverride forces the target mode.
        val incoming = single("override", ctrlA, CloseAppCommand(), AuraMode.FOCUS_POD)
        e.bindOverride(AuraMode.IMAX_CINEMA, incoming)

        assertEquals(AuraMode.IMAX_CINEMA, e.binding("override")?.mode)
        assertEquals("override", e.resolve(ctrlA, AuraMode.IMAX_CINEMA)?.id)
        assertEquals("global", e.resolve(ctrlA, AuraMode.FOCUS_POD)?.id)

        // Overrides are only allowed to share a chord with global, not with each other in the same mode.
        assertThrows(HidMacroConflictException::class.java) {
            e.bindOverride(AuraMode.IMAX_CINEMA, single("second", ctrlA, MediaControlCommand(MediaAction.NEXT)))
        }

        assertEquals(1, e.clearModeOverrides(AuraMode.IMAX_CINEMA))
        assertNull(e.binding("override"))
        assertEquals(1, e.size)
        assertEquals("global", e.resolve(ctrlA, AuraMode.IMAX_CINEMA)?.id)
    }

    @Test
    fun modeIds_coverAllFiveModesIncludingSpatialSandboxAlias() {
        assertEquals(
            listOf("command_center", "imax_cinema", "hyper_gaming", "focus_pod", "spatial_sandbox"),
            HidModeIds.ALL,
        )
        assertEquals(5, AuraMode.entries.size)
        for (mode in AuraMode.entries) {
            val wire = HidModeIds.wireOf(mode)
            assertTrue(wire in HidModeIds.ALL)
            assertEquals(mode, HidModeIds.parse(wire))
            assertEquals(mode, HidModeIds.parse(wire.uppercase()))
            assertEquals(mode, HidModeIds.parse(wire.replace('_', '-')))
        }
        assertEquals(AuraMode.SPATIAL_PARTY, HidModeIds.parse("spatial_sandbox"))
        assertEquals(AuraMode.SPATIAL_PARTY, HidModeIds.parse("spatial_party"))
        assertEquals(AuraMode.SPATIAL_PARTY, HidModeIds.parse("SPATIAL_PARTY"))
        assertNull(HidModeIds.parse("warp_drive"))
        assertNull(HidModeIds.parse(null))
    }

    // ── Conflict detection ────────────────────────────────────────────────

    @Test
    fun conflicts_sameChordInSameScopeThrowsWithDetails() {
        val e = engine()
        val first = single("first", ctrlA, RecenterSpaceCommand())
        e.bind(first)

        assertNull(e.findConflict(ctrlA, null, excludingId = "first"))
        assertEquals(first, e.findConflict(ctrlA))
        assertNull(e.findConflict(ctrlA, AuraMode.IMAX_CINEMA))
        assertNull(e.findConflict(ctrlB))
        assertFalse(e.canBind(single("second", ctrlA, CloseAppCommand())))
        assertTrue(e.canBind(single("ok", ctrlB, CloseAppCommand())))

        val incoming = single("second", ctrlA, CloseAppCommand())
        val error = assertThrows(HidMacroConflictException::class.java) {
            e.bind(incoming)
        }
        assertEquals(HidConflictReason.SHARED_CHORD_IN_MODE, error.conflict.reason)
        assertNull(error.conflict.mode)
        assertEquals(ctrlA, error.conflict.chord)
        assertEquals(first, error.conflict.existing)
        assertEquals(incoming, error.conflict.incoming)
        assertEquals("global scope", error.conflict.scopeLabel)
        assertTrue(error.message!!.contains("second"))
        assertTrue(error.message!!.contains("first"))

        // Moving an existing id onto a chord owned by another macro conflicts too.
        e.bind(single("other", ctrlB, CloseAppCommand()))
        val moving = single("first", ctrlB, CloseAppCommand())
        assertFalse(e.canBind(moving))
        assertEquals("other", e.findConflict(moving)?.existing?.id)
        assertTrue(e.canBind(single("first", ctrlA, RecenterSpaceCommand())))

        // Same chord in an explicit mode is an override, not a conflict.
        e.bind(single("imax", ctrlA, CloseAppCommand(), AuraMode.IMAX_CINEMA))
        assertEquals("imax", e.findConflict(ctrlA, AuraMode.IMAX_CINEMA)?.id)

        // Second override in the same mode conflicts.
        val overrideError = assertThrows(HidMacroConflictException::class.java) {
            e.bind(single("imax-2", ctrlA, MediaControlCommand(MediaAction.NEXT), AuraMode.IMAX_CINEMA))
        }
        assertEquals(AuraMode.IMAX_CINEMA, overrideError.conflict.mode)
        assertEquals("mode imax_cinema", overrideError.conflict.scopeLabel)
        assertTrue(overrideError.message!!.contains("mode imax_cinema"))
    }

    @Test
    fun conflicts_duplicateIdsAndStaticScannerReportAllCollisions() {
        val a1 = single("dup-id", ctrlA, RecenterSpaceCommand())
        val a2 = single("dup-id", ctrlB, CloseAppCommand())
        val chord1 = single("one", ringSingle, RecenterSpaceCommand())
        val chord2 = single("two", ringSingle, CloseAppCommand())
        val overrideDifferentMode = single("three", ringSingle, MediaControlCommand(MediaAction.NEXT), AuraMode.IMAX_CINEMA)

        val conflicts = BluetoothHidMacroEngine.findConflicts(
            listOf(a1, a2, chord1, chord2, overrideDifferentMode),
        )
        assertEquals(2, conflicts.size)
        assertTrue(conflicts.any { it.reason == HidConflictReason.DUPLICATE_ID && it.existing.id == "dup-id" })
        assertTrue(
            conflicts.any {
                it.reason == HidConflictReason.SHARED_CHORD_IN_MODE &&
                    it.existing.id == "one" &&
                    it.incoming.id == "two"
            },
        )

        // Constructor rejects conflicting initial bindings atomically.
        assertThrows(HidMacroConflictException::class.java) {
            BluetoothHidMacroEngine(listOf(a1, a2))
        }
        assertThrows(HidMacroConflictException::class.java) {
            BluetoothHidMacroEngine(listOf(chord1, chord2))
        }
        // Global and override sharing a chord is valid.
        assertEquals(emptyList<HidMacroConflict>(), BluetoothHidMacroEngine.findConflicts(
            listOf(chord1, overrideDifferentMode),
        ))
    }

    // ── Debounce filtering ────────────────────────────────────────────────

    @Test
    fun debounce_suppressesDuplicatesInsideWindowButAllowsBoundary() {
        val e = engine(listOf(single("macro", ctrlA, RecenterSpaceCommand())), debounceWindowMs = 100L)

        val first = e.handleEvent(ctrlA, AuraMode.COMMAND_CENTER, timestampMs = 1000L)
        assertEquals(HidDispatchStatus.EXECUTED, first.status)
        assertTrue(first.executed)
        assertEquals("macro", first.binding?.id)
        assertEquals(listOf<AuraCommand>(RecenterSpaceCommand()), first.commands)

        val tooSoon = e.handleEvent(ctrlA, AuraMode.COMMAND_CENTER, timestampMs = 1099L)
        assertEquals(HidDispatchStatus.DEBOUNCED, tooSoon.status)
        assertFalse(tooSoon.executed)
        assertNull(tooSoon.binding)
        assertTrue(tooSoon.steps.isEmpty())

        val atBoundary = e.handleEvent(ctrlA, AuraMode.COMMAND_CENTER, timestampMs = 1100L)
        assertEquals(HidDispatchStatus.EXECUTED, atBoundary.status)

        assertEquals(2, e.executedCount)
        assertEquals(1, e.debouncedCount)
        assertEquals(0, e.autoRepeatDroppedCount)
        assertEquals(0, e.unboundCount)
    }

    @Test
    fun debounce_autoRepeatEventsAreDroppedWithoutConsumingWindow() {
        val e = engine(listOf(single("macro", ctrlA, RecenterSpaceCommand())), debounceWindowMs = 50L)

        val repeat = e.handleEvent(
            HidInputEvent(ctrlA, timestampMs = 500L, isRepeat = true),
            AuraMode.COMMAND_CENTER,
        )
        assertEquals(HidDispatchStatus.AUTO_REPEAT, repeat.status)
        assertFalse(repeat.executed)
        assertEquals(1, e.autoRepeatDroppedCount)
        assertEquals(0, e.executedCount)

        // Repeat did not record a timestamp, so a press at the same time fires.
        val press = e.handleEvent(HidInputEvent(ctrlA, timestampMs = 500L), AuraMode.COMMAND_CENTER)
        assertEquals(HidDispatchStatus.EXECUTED, press.status)

        // A repeat after the window is still dropped.
        val lateRepeat = e.handleEvent(ctrlA, AuraMode.COMMAND_CENTER, 9000L, isRepeat = true)
        assertEquals(HidDispatchStatus.AUTO_REPEAT, lateRepeat.status)
        assertEquals(2, e.autoRepeatDroppedCount)
    }

    @Test
    fun debounce_differentChordsAndUnboundEventsDoNotBlockEachOther() {
        val e = engine(
            listOf(
                single("a", ctrlA, RecenterSpaceCommand()),
                single("b", ctrlB, CloseAppCommand()),
                single("ring", ringSingle, ListOpenWindowsCommand),
            ),
            debounceWindowMs = 200L,
        )
        assertEquals(HidDispatchStatus.EXECUTED, e.handleEvent(ctrlA, AuraMode.COMMAND_CENTER, 10L).status)
        assertEquals(HidDispatchStatus.EXECUTED, e.handleEvent(ctrlB, AuraMode.COMMAND_CENTER, 10L).status)
        assertEquals(HidDispatchStatus.EXECUTED, e.handleEvent(ringSingle, AuraMode.COMMAND_CENTER, 10L).status)

        // Unbound chord at t = 20 does not set a debounce timestamp.
        val unbound = e.handleEvent(ringDouble, AuraMode.COMMAND_CENTER, 20L)
        assertEquals(HidDispatchStatus.UNBOUND, unbound.status)
        assertEquals(1, e.unboundCount)
        e.bind(single("late", ringDouble, CaptureSpatialMomentCommand(CaptureKind.PHOTO)))
        assertEquals(HidDispatchStatus.EXECUTED, e.handleEvent(ringDouble, AuraMode.COMMAND_CENTER, 30L).status)
    }

    @Test
    fun debounce_zeroWindowResetAndOutOfOrderTimestamps() {
        val zero = engine(listOf(single("macro", ctrlA, RecenterSpaceCommand())), debounceWindowMs = 0L)
        assertEquals(HidDispatchStatus.EXECUTED, zero.handleEvent(ctrlA, AuraMode.COMMAND_CENTER, 42L).status)
        assertEquals(HidDispatchStatus.EXECUTED, zero.handleEvent(ctrlA, AuraMode.COMMAND_CENTER, 42L).status)
        assertEquals(2, zero.executedCount)

        val e = engine(listOf(single("macro", ctrlA, RecenterSpaceCommand())), debounceWindowMs = 100L)
        assertEquals(HidDispatchStatus.EXECUTED, e.handleEvent(ctrlA, AuraMode.COMMAND_CENTER, 1000L).status)
        // A clock that steps backwards is treated as a fresh baseline, not bounce.
        assertEquals(HidDispatchStatus.EXECUTED, e.handleEvent(ctrlA, AuraMode.COMMAND_CENTER, 500L).status)
        // After resetDebounce the next event is accepted immediately.
        e.resetDebounce()
        assertEquals(HidDispatchStatus.EXECUTED, e.handleEvent(ctrlA, AuraMode.COMMAND_CENTER, 501L).status)
        assertEquals(3, e.executedCount)
        assertEquals(0, e.debouncedCount)
    }

    @Test
    fun debounce_perModeDispatchUsesModeOverrideDuringEventHandling() {
        val e = engine(
            listOf(
                single("global", presenterNext, MediaControlCommand(MediaAction.NEXT)),
                single(
                    "imax",
                    presenterNext,
                    MediaControlCommand(MediaAction.TOGGLE_SUBTITLES),
                    mode = AuraMode.IMAX_CINEMA,
                ),
            ),
        )

        val presenterEvent = HidInputEvent(presenterNext, timestampMs = 100L)
        val cinema = e.handleEvent(presenterEvent, AuraMode.IMAX_CINEMA)
        assertEquals(HidDispatchStatus.EXECUTED, cinema.status)
        assertEquals("imax", cinema.binding?.id)
        assertEquals(
            listOf<AuraCommand>(MediaControlCommand(MediaAction.TOGGLE_SUBTITLES)),
            cinema.commands,
        )

        // Same timestamp in another mode still shares the chord debounce.
        val debounced = e.handleEvent(presenterEvent, AuraMode.COMMAND_CENTER)
        assertEquals(HidDispatchStatus.DEBOUNCED, debounced.status)

        val later = e.handleEvent(
            HidInputEvent(presenterNext, timestampMs = 500L),
            AuraMode.COMMAND_CENTER,
        )
        assertEquals(HidDispatchStatus.EXECUTED, later.status)
        assertEquals("global", later.binding?.id)
        assertEquals(listOf<AuraCommand>(MediaControlCommand(MediaAction.NEXT)), later.commands)
    }

    @Test
    fun stats_canBeResetAndDebounceWindowCanBeChangedAtRuntime() {
        val e = engine(listOf(single("macro", ctrlA, RecenterSpaceCommand())), debounceWindowMs = 80L)
        e.handleEvent(ctrlA, AuraMode.COMMAND_CENTER, 0L)
        e.handleEvent(ctrlA, AuraMode.COMMAND_CENTER, 10L)
        e.handleEvent(ctrlA, AuraMode.COMMAND_CENTER, 20L, isRepeat = true)
        e.handleEvent(ctrlB, AuraMode.COMMAND_CENTER, 30L)
        assertEquals(1, e.executedCount)
        assertEquals(1, e.debouncedCount)
        assertEquals(1, e.autoRepeatDroppedCount)
        assertEquals(1, e.unboundCount)

        e.resetStats()
        assertEquals(0, e.executedCount)
        assertEquals(0, e.debouncedCount)
        assertEquals(0, e.autoRepeatDroppedCount)
        assertEquals(0, e.unboundCount)

        e.resetDebounce()
        e.debounceWindowMs = 0L
        assertEquals(HidDispatchStatus.EXECUTED, e.handleEvent(ctrlA, AuraMode.COMMAND_CENTER, 100L).status)
        assertEquals(HidDispatchStatus.EXECUTED, e.handleEvent(ctrlA, AuraMode.COMMAND_CENTER, 100L).status)
        assertThrows(IllegalArgumentException::class.java) {
            e.debounceWindowMs = -10L
        }
    }

    // ── JSON profile export / import ──────────────────────────────────────

    @Test
    fun profileExport_hasStableSchemaAndEncodesAllDeviceKinds() {
        val bindings = listOf(
            HidMacroBinding(
                id = "kb-macro",
                chord = HidChord.keyboard(KeyCodes.R, KeyModifier.CTRL, KeyModifier.SHIFT),
                steps = listOf(
                    HidMacroStep(RecenterSpaceCommand(), delayMs = 0L),
                    HidMacroStep(SetElectrochromicDimmingCommand(level = 3, auto = false), delayMs = 150L),
                ),
                label = "Recenter and dim",
            ),
            HidMacroBinding(
                id = "clicker-blackout",
                chord = HidChord.presenter(HidKeyCodes.PRESENTER_BLACK_OUT),
                steps = listOf(HidMacroStep(SwitchModeCommand(AuraMode.IMAX_CINEMA))),
                label = "Cinema blackout",
            ),
            HidMacroBinding(
                id = "ring-clip",
                chord = ring(HidTapPattern.LONG_PRESS, KeyModifier.CTRL),
                steps = listOf(HidMacroStep(CaptureSpatialMomentCommand(CaptureKind.CLIP_15S))),
                label = "Ring clip",
                mode = AuraMode.SPATIAL_PARTY,
            ),
        )
        val e = BluetoothHidMacroEngine(bindings, debounceWindowMs = 120L)
        val json = e.exportProfileJson(profileName = "studio-profile")

        val root = Json.parseToJsonElement(json).jsonObject
        assertEquals(1, root["schemaVersion"]!!.jsonPrimitive.int)
        assertEquals("studio-profile", root["name"]!!.jsonPrimitive.content)
        assertEquals(120, root["debounceWindowMs"]!!.jsonPrimitive.int)

        val bindingsJson = root["bindings"]!!.jsonArray
        assertEquals(3, bindingsJson.size)

        val kb = bindingsJson[0].jsonObject
        assertEquals("kb-macro", kb["id"]!!.jsonPrimitive.content)
        assertEquals("Recenter and dim", kb["label"]!!.jsonPrimitive.content)
        assertFalse(kb.containsKey("mode"))
        val kbChord = kb["chord"]!!.jsonObject
        assertEquals("keyboard", kbChord["device"]!!.jsonPrimitive.content)
        assertEquals(KeyCodes.R, kbChord["keyCode"]!!.jsonPrimitive.int)
        assertEquals(
            listOf("SHIFT", "CTRL"),
            kbChord["modifiers"]!!.jsonArray.map { it.jsonPrimitive.content },
        )
        assertEquals("press", kbChord["tapPattern"]!!.jsonPrimitive.content)
        val kbSteps = kb["steps"]!!.jsonArray
        assertEquals(2, kbSteps.size)
        assertEquals(0, kbSteps[0].jsonObject["delayMs"]!!.jsonPrimitive.int)
        assertEquals(
            "recenter_space",
            kbSteps[0].jsonObject["command"]!!.jsonObject["name"]!!.jsonPrimitive.content,
        )
        assertEquals(150, kbSteps[1].jsonObject["delayMs"]!!.jsonPrimitive.int)
        val dimCommand = kbSteps[1].jsonObject["command"]!!.jsonObject
        assertEquals("set_electrochromic_dimming", dimCommand["name"]!!.jsonPrimitive.content)
        val dimParameters = dimCommand["parameters"]!!.jsonObject
        assertEquals(3, dimParameters["level"]!!.jsonPrimitive.int)
        assertFalse(dimParameters["auto"]!!.jsonPrimitive.content.toBoolean())

        val clickerChord = bindingsJson[1].jsonObject["chord"]!!.jsonObject
        assertEquals("presentation_clicker", clickerChord["device"]!!.jsonPrimitive.content)
        assertEquals(HidKeyCodes.PRESENTER_BLACK_OUT, clickerChord["keyCode"]!!.jsonPrimitive.int)

        val ringBinding = bindingsJson[2].jsonObject
        assertEquals("spatial_sandbox", ringBinding["mode"]!!.jsonPrimitive.content)
        val ringChord = ringBinding["chord"]!!.jsonObject
        assertEquals("smart_ring", ringChord["device"]!!.jsonPrimitive.content)
        assertEquals("long_press", ringChord["tapPattern"]!!.jsonPrimitive.content)
        assertEquals(
            listOf("CTRL"),
            ringChord["modifiers"]!!.jsonArray.map { it.jsonPrimitive.content },
        )
    }

    @Test
    fun profileRoundTrip_preservesBindingsDebounceAndModeScopes() {
        val bindings = listOf(
            HidMacroBinding(
                id = "kb-macro",
                chord = HidChord.keyboard(KeyCodes.R, KeyModifier.CTRL, KeyModifier.SHIFT),
                steps = listOf(
                    HidMacroStep(RecenterSpaceCommand(), delayMs = 0L),
                    HidMacroStep(SetElectrochromicDimmingCommand(level = 3, auto = false), delayMs = 150L),
                ),
                label = "Recenter and dim",
            ),
            HidMacroBinding(
                id = "clicker-blackout",
                chord = HidChord.presenter(HidKeyCodes.PRESENTER_BLACK_OUT),
                steps = listOf(HidMacroStep(SwitchModeCommand(AuraMode.IMAX_CINEMA))),
                label = "Cinema blackout",
                mode = AuraMode.IMAX_CINEMA,
            ),
            HidMacroBinding(
                id = "ring-clip",
                chord = ring(HidTapPattern.LONG_PRESS, KeyModifier.CTRL),
                steps = listOf(HidMacroStep(CaptureSpatialMomentCommand(CaptureKind.CLIP_15S))),
                label = "Ring clip",
                mode = AuraMode.SPATIAL_PARTY,
            ),
        )

        val original = BluetoothHidMacroEngine(bindings, debounceWindowMs = 120L)
        val json = original.exportProfileJson("round-trip", prettyPrint = true)
        assertTrue(json.contains("\n"))
        assertTrue(json.contains("\"schemaVersion\": 1"))

        val decoded = BluetoothHidMacroEngine.decodeProfile(json)
        assertEquals("round-trip", decoded.name)
        assertEquals(120L, decoded.debounceWindowMs)
        assertEquals(bindings, decoded.bindings)

        val imported = BluetoothHidMacroEngine.importProfileJson(json)
        assertEquals(120L, imported.debounceWindowMs)
        assertEquals(bindings, imported.bindings)
        assertEquals(
            "ring-clip",
            imported.resolve(ring(HidTapPattern.LONG_PRESS, KeyModifier.CTRL), AuraMode.SPATIAL_PARTY)?.id,
        )
        assertEquals(
            "clicker-blackout",
            imported.resolve(HidChord.presenter(HidKeyCodes.PRESENTER_BLACK_OUT), AuraMode.IMAX_CINEMA)?.id,
        )
        assertNull(imported.resolve(HidChord.presenter(HidKeyCodes.PRESENTER_BLACK_OUT), AuraMode.COMMAND_CENTER))
        assertEquals("kb-macro", imported.resolve(
            HidChord.keyboard(KeyCodes.R, KeyModifier.CTRL, KeyModifier.SHIFT),
            AuraMode.HYPER_GAMING,
        )?.id)

        val overriddenDebounce = BluetoothHidMacroEngine.importProfileJson(json, debounceOverrideMs = 5L)
        assertEquals(5L, overriddenDebounce.debounceWindowMs)
        assertEquals(bindings, overriddenDebounce.bindings)
    }

    @Test
    fun profileRoundTrip_coversAll24AuraProtocolCommands() {
        assertEquals(24, all24Commands.size)
        assertEquals(
            AuraCommandCatalog.NAMES,
            all24Commands.map { it.name },
        )
        assertEquals(24, all24Commands.map { it.name }.toSet().size)

        val bindings = all24Commands.mapIndexed { index, command ->
            single(
                id = "cmd-$index",
                chord = kb(KeyCodes.A + index),
                command = command,
            )
        }
        val e = engine(bindings)
        assertEquals(24, e.size)

        val json = e.exportProfileJson("all-24")
        val imported = BluetoothHidMacroEngine.importProfileJson(json)
        assertEquals(24, imported.size)
        assertEquals(bindings, imported.bindings)
        assertEquals(all24Commands, imported.bindings.flatMap { it.commands })
        assertEquals(AuraCommandCatalog.NAMES, imported.bindings.flatMap { it.commands }.map { it.name })
    }

    @Test
    fun profileImport_acceptsModeAliasesAndOptionalFields() {
        val json = """
            {
              "schemaVersion": 1,
              "bindings": [
                {
                  "id": "party-alias",
                  "mode": "spatial_party",
                  "chord": { "device": "keyboard", "keyCode": 65, "modifiers": ["ctrl", "Shift"] },
                  "steps": [ { "command": { "name": "recenter_space", "parameters": {} } } ]
                },
                {
                  "id": "hyphen-mode",
                  "mode": "imax-cinema",
                  "chord": { "device": "smart_ring", "keyCode": 24577, "tapPattern": "double-tap" },
                  "steps": [
                    { "delayMs": 40, "command": { "name": "list_open_windows", "parameters": {} } }
                  ]
                },
                {
                  "id": "enum-mode",
                  "mode": "FOCUS_POD",
                  "chord": { "device": "PRESENTATION_CLICKER", "keyCode": 20481 },
                  "steps": [ { "command": { "name": "close_app", "parameters": {} } } ]
                }
              ]
            }
        """.trimIndent()

        val profile = BluetoothHidMacroEngine.decodeProfile(json)
        assertEquals("default", profile.name)
        assertEquals(BluetoothHidMacroEngine.DEFAULT_DEBOUNCE_WINDOW_MS, profile.debounceWindowMs)
        assertEquals(3, profile.bindings.size)
        assertEquals(AuraMode.SPATIAL_PARTY, profile.bindings[0].mode)
        assertEquals(AuraMode.IMAX_CINEMA, profile.bindings[1].mode)
        assertEquals(AuraMode.FOCUS_POD, profile.bindings[2].mode)
        assertEquals(
            setOf(KeyModifier.CTRL, KeyModifier.SHIFT),
            profile.bindings[0].chord.modifiers,
        )
        assertEquals(HidTapPattern.DOUBLE_TAP, profile.bindings[1].chord.tapPattern)
        assertEquals(40L, profile.bindings[1].steps.single().delayMs)
        assertEquals(HidTapPattern.PRESS, profile.bindings[2].chord.tapPattern)
        assertEquals(0L, profile.bindings[2].steps.single().delayMs)

        val e = BluetoothHidMacroEngine.fromProfile(profile)
        assertEquals("party-alias", e.resolve(kb(KeyCodes.A, KeyModifier.CTRL, KeyModifier.SHIFT), AuraMode.SPATIAL_PARTY)?.id)
        assertEquals("hyphen-mode", e.resolve(ring(HidTapPattern.DOUBLE_TAP), AuraMode.IMAX_CINEMA)?.id)
        assertEquals("enum-mode", e.resolve(presenterNext, AuraMode.FOCUS_POD)?.id)
        assertEquals(profile, e.toProfile("default"))
    }

    @Test
    fun profileImport_loadProfileJsonReplacesEngineContents() {
        val e = BluetoothHidMacroEngine()
        assertEquals(BluetoothHidMacroEngine.DEFAULT_BINDING_COUNT, e.size)
        e.handleEvent(presenterNext, AuraMode.COMMAND_CENTER, 0L)

        val profileJson = """
            {
              "schemaVersion": 1,
              "name": "loaded",
              "debounceWindowMs": 25,
              "bindings": [
                {
                  "id": "only",
                  "label": "Only macro",
                  "chord": { "device": "keyboard", "keyCode": 81, "modifiers": ["ALT"] },
                  "steps": [ { "command": { "name": "recenter_space", "parameters": {} } } ]
                }
              ]
            }
        """.trimIndent()
        e.loadProfileJson(profileJson)
        assertEquals(1, e.size)
        assertEquals(25L, e.debounceWindowMs)
        assertEquals("Only macro", e.binding("only")?.displayLabel)
        assertEquals("only", e.resolve(kb(KeyCodes.Q, KeyModifier.ALT), AuraMode.IMAX_CINEMA)?.id)
        assertNull(e.binding("presenter-next"))

        // Loading rejects conflicting profiles without mutating the engine.
        val conflicting = """
            {
              "schemaVersion": 1,
              "bindings": [
                {
                  "id": "a",
                  "chord": { "device": "keyboard", "keyCode": 81 },
                  "steps": [ { "command": { "name": "recenter_space", "parameters": {} } } ]
                },
                {
                  "id": "b",
                  "chord": { "device": "keyboard", "keyCode": 81 },
                  "steps": [ { "command": { "name": "close_app", "parameters": {} } } ]
                }
              ]
            }
        """.trimIndent()
        assertThrows(HidMacroConflictException::class.java) {
            e.loadProfileJson(conflicting)
        }
        assertEquals(1, e.size)
        assertEquals("only", e.binding("only")?.id)
    }

    @Test
    fun profileImport_rejectsMalformedAndInvalidPayloads() {
        // Malformed JSON / wrong top-level type.
        assertThrows(IllegalArgumentException::class.java) {
            BluetoothHidMacroEngine.decodeProfile("{ not valid json")
        }
        assertThrows(IllegalArgumentException::class.java) {
            BluetoothHidMacroEngine.decodeProfile("[]")
        }
        // Unsupported schema version.
        assertThrows(IllegalArgumentException::class.java) {
            BluetoothHidMacroEngine.decodeProfile("""{"schemaVersion": 2, "bindings": []}""")
        }
        // Unknown command name.
        assertThrows(IllegalArgumentException::class.java) {
            BluetoothHidMacroEngine.decodeProfile(
                """
                {"bindings":[{"id":"x","chord":{"device":"keyboard","keyCode":65},
                "steps":[{"command":{"name":"self_destruct","parameters":{}}}]}]}
                """.trimIndent(),
            )
        }
        // Too many steps (9 > max 8).
        val manySteps = List(9) {
            """{"command":{"name":"recenter_space","parameters":{}}}"""
        }.joinToString(",")
        val tooManyError = assertThrows(IllegalArgumentException::class.java) {
            BluetoothHidMacroEngine.decodeProfile(
                """{"bindings":[{"id":"x","chord":{"device":"keyboard","keyCode":65},"steps":[$manySteps]}]}""",
            )
        }
        assertTrue(tooManyError.message!!.contains("maximum is 8"))
        // Empty steps.
        assertThrows(IllegalArgumentException::class.java) {
            BluetoothHidMacroEngine.decodeProfile(
                """{"bindings":[{"id":"x","chord":{"device":"keyboard","keyCode":65},"steps":[]}]}""",
            )
        }
        // Unknown mode, device, modifier, tap pattern.
        apocryphalBinding(
            """{"id":"x","mode":"warp_drive","chord":{"device":"keyboard","keyCode":65},"steps":[%s]}""",
        )
        apocryphalBinding(
            """{"id":"x","chord":{"device":"fax_machine","keyCode":65},"steps":[%s]}""",
        )
        apocryphalBinding(
            """{"id":"x","chord":{"device":"keyboard","keyCode":65,"modifiers":["HYPER"]},"steps":[%s]}""",
        )
        apocryphalBinding(
            """{"id":"x","chord":{"device":"smart_ring","keyCode":24577,"tapPattern":"quadruple_tap"},"steps":[%s]}""",
        )
        // Ring chord without a tap pattern (defaults to PRESS, rejected).
        assertThrows(IllegalArgumentException::class.java) {
            BluetoothHidMacroEngine.decodeProfile(
                """{"bindings":[{"id":"x","chord":{"device":"smart_ring","keyCode":24577},"steps":[%s]}]}""".replace("%s", singleStepJson()),
            )
        }
        // Negative delay, negative debounce, duplicate chord in same mode.
        assertThrows(IllegalArgumentException::class.java) {
            BluetoothHidMacroEngine.decodeProfile(
                """{"bindings":[{"id":"x","chord":{"device":"keyboard","keyCode":65},"steps":[{"delayMs":-1,"command":{"name":"recenter_space","parameters":{}}}]}]}""",
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            BluetoothHidMacroEngine.decodeProfile("""{"debounceWindowMs": -5, "bindings": []}""")
        }
        assertThrows(HidMacroConflictException::class.java) {
            BluetoothHidMacroEngine.decodeProfile(
                """
                {"bindings":[
                  {"id":"a","chord":{"device":"keyboard","keyCode":65},"steps":[%s]},
                  {"id":"b","chord":{"device":"keyboard","keyCode":65},"steps":[%s]}
                ]}
                """.trimIndent().replace("%s", singleStepJson()),
            )
        }
        // Duplicate ids without shared chords.
        assertThrows(HidMacroConflictException::class.java) {
            BluetoothHidMacroEngine.decodeProfile(
                """
                {"bindings":[
                  {"id":"dup","chord":{"device":"keyboard","keyCode":65},"steps":[%s]},
                  {"id":"dup","chord":{"device":"keyboard","keyCode":66},"steps":[%s]}
                ]}
                """.trimIndent().replace("%s", singleStepJson()),
            )
        }
        // Blank id and missing chord/steps.
        apocryphalBinding(
            """{"id":" ","chord":{"device":"keyboard","keyCode":65},"steps":[%s]}""",
        )
        apocryphalBinding("""{"id":"x","steps":[%s]}""")
        apocryphalBinding("""{"id":"x","chord":{"device":"keyboard","keyCode":65}}""")
        // Non-string modifier entry.
        apocryphalBinding(
            """{"id":"x","chord":{"device":"keyboard","keyCode":65,"modifiers":[1]},"steps":[%s]}""",
        )
    }

    private fun singleStepJson(): String =
        """{"command":{"name":"recenter_space","parameters":{}}}"""

    private fun apocryphalBinding(template: String) {
        val json = """{"bindings":[${template.replace("%s", singleStepJson())}]}"""
        assertThrows(IllegalArgumentException::class.java) {
            BluetoothHidMacroEngine.decodeProfile(json)
        }
    }

    @Test
    fun profileImport_rejectsInvalidHidMacroProfileDataClassValues() {
        assertThrows(IllegalArgumentException::class.java) {
            HidMacroProfile(schemaVersion = 99)
        }
        assertThrows(IllegalArgumentException::class.java) {
            HidMacroProfile(name = " ")
        }
        assertThrows(IllegalArgumentException::class.java) {
            HidMacroProfile(debounceWindowMs = -1)
        }
        // fromProfile surfaces stored conflicts.
        val conflicting = HidMacroProfile(
            bindings = listOf(
                single("a", ctrlA, RecenterSpaceCommand()),
                single("b", ctrlA, CloseAppCommand()),
            ),
        )
        assertThrows(HidMacroConflictException::class.java) {
            BluetoothHidMacroEngine.fromProfile(conflicting)
        }
    }
}
