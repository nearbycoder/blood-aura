package com.bloodaura.core.input

import com.bloodaura.core.protocol.ArrangeWorkspaceCommand
import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.CaptureKind
import com.bloodaura.core.protocol.CaptureSpatialMomentCommand
import com.bloodaura.core.protocol.CloseAppCommand
import com.bloodaura.core.protocol.MediaAction
import com.bloodaura.core.protocol.MediaControlCommand
import com.bloodaura.core.protocol.RecenterSpaceCommand
import com.bloodaura.core.protocol.SetElectrochromicDimmingCommand
import com.bloodaura.core.protocol.SetVoicePersonaCommand
import com.bloodaura.core.protocol.SwitchModeCommand
import com.bloodaura.core.protocol.WorkspaceLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SpatialShortcutRegistryTest {

    private val registry = SpatialShortcutRegistry()

    private fun superChord(keyCode: Int): KeyChord =
        KeyChord(InputSource.KEYBOARD, setOf(KeyModifier.SUPER), keyCode)

    private fun superChord(keyCode: Int, vararg extra: KeyModifier): KeyChord =
        KeyChord(InputSource.KEYBOARD, setOf(KeyModifier.SUPER) + extra, keyCode)

    private val puckDoubleTap: KeyChord =
        KeyChord(InputSource.PUCK, emptySet(), KeyCodes.PUCK_DOUBLE_TAP)

    private val gamingCockpitChord: KeyChord = KeyChord(
        InputSource.GAMEPAD,
        setOf(KeyModifier.LEFT_BUMPER, KeyModifier.RIGHT_BUMPER),
        KeyCodes.GAMEPAD_START,
    )

    // ── Shipped defaults ──────────────────────────────────────────────────

    @Test
    fun defaults_shipExactlySixteenConflictFreeBindings() {
        val bindings = SpatialShortcutRegistry.DEFAULT_BINDINGS
        assertEquals(16, SpatialShortcutRegistry.DEFAULT_BINDING_COUNT)
        assertEquals(16, bindings.size)
        assertEquals(16, registry.size)
        assertEquals(bindings, registry.bindings)

        // Every id and every chord is unique and the static conflict scanner is clean.
        assertEquals(16, bindings.map { it.id }.toSet().size)
        assertEquals(16, bindings.map { it.chord }.toSet().size)
        assertTrue(SpatialShortcutRegistry.findConflicts(bindings).isEmpty())
    }

    @Test
    fun defaults_superNumbersSwitchAllFiveModes() {
        val expected = listOf(
            KeyCodes.ONE to AuraMode.COMMAND_CENTER,
            KeyCodes.TWO to AuraMode.IMAX_CINEMA,
            KeyCodes.THREE to AuraMode.HYPER_GAMING,
            KeyCodes.FOUR to AuraMode.FOCUS_POD,
            KeyCodes.FIVE to AuraMode.SPATIAL_PARTY,
        )
        assertEquals(AuraMode.entries.size, expected.size)
        for ((keyCode, mode) in expected) {
            val chord = superChord(keyCode)
            assertEquals(SwitchModeCommand(mode), registry.resolve(chord))
            assertEquals("Super+${keyCode.toChar()}", chord.displayName)
            val binding = registry.resolveBinding(chord)
            assertNotNull(binding)
            assertEquals(chord, binding!!.chord)
            assertEquals(mode.name.lowercase().replace('_', '-'), binding.id.removePrefix("mode-"))
        }
    }

    @Test
    fun defaults_keyboardShortcutsMapToCanonicalCommands() {
        assertEquals(RecenterSpaceCommand(), registry.resolve(superChord(KeyCodes.R)))
        assertEquals(CloseAppCommand(), registry.resolve(superChord(KeyCodes.W)))
        assertEquals(
            ArrangeWorkspaceCommand(WorkspaceLayout.PANORAMIC_ARC),
            registry.resolve(superChord(KeyCodes.A)),
        )
        assertEquals(
            MediaControlCommand(MediaAction.TOGGLE),
            registry.resolve(superChord(KeyCodes.M)),
        )

        // Super+Up dims up to max tint; Super+Down clears to passthrough.
        val dimUp = registry.resolve(superChord(KeyCodes.UP))
        val dimDown = registry.resolve(superChord(KeyCodes.DOWN))
        assertTrue(dimUp is SetElectrochromicDimmingCommand)
        assertTrue(dimDown is SetElectrochromicDimmingCommand)
        assertEquals(5, (dimUp as SetElectrochromicDimmingCommand).level)
        assertFalse(dimUp.auto ?: true)
        assertEquals(0, (dimDown as SetElectrochromicDimmingCommand).level)
        assertFalse(dimDown.auto ?: true)

        // Super+Space summons the Voice Orb with the default spatial persona.
        assertEquals(
            SetVoicePersonaCommand(
                voiceId = "amelia",
                language = "en",
                spatialCaptions = true,
            ),
            registry.resolve(superChord(KeyCodes.SPACE)),
        )
    }

    @Test
    fun defaults_gamepadPuckAndHandChordsResolve() {
        assertEquals(
            ArrangeWorkspaceCommand(WorkspaceLayout.GAMING_COCKPIT),
            registry.resolve(gamingCockpitChord),
        )
        assertEquals(RecenterSpaceCommand(), registry.resolve(puckDoubleTap))
        assertEquals(
            SetVoicePersonaCommand(voiceId = "amelia", language = "en", spatialCaptions = true),
            registry.resolve(
                KeyChord(InputSource.HAND_CHORD, emptySet(), KeyCodes.HAND_RING_THUMB_DOUBLE_TAP),
            ),
        )
        assertEquals(
            CaptureSpatialMomentCommand(CaptureKind.PHOTO),
            registry.resolve(
                KeyChord(InputSource.HAND_CHORD, emptySet(), KeyCodes.HAND_TWO_HAND_PINCH),
            ),
        )
    }

    @Test
    fun defaults_everyBindingResolvesToItsOwnCommand() {
        for (binding in SpatialShortcutRegistry.DEFAULT_BINDINGS) {
            assertEquals(binding, registry.resolveBinding(binding.chord))
            assertEquals(binding.id, registry.resolveBinding(binding.chord)?.id)
            assertEquals(binding.command, registry.resolve(binding.chord))
            assertEquals(binding, registry.binding(binding.id))
        }
    }

    @Test
    fun defaults_groupIntoExpectedInputSources() {
        val expectations = mapOf(
            InputSource.KEYBOARD to 12,
            InputSource.GAMEPAD to 1,
            InputSource.PUCK to 1,
            InputSource.HAND_CHORD to 2,
        )
        val total = expectations.values.sum()
        assertEquals(SpatialShortcutRegistry.DEFAULT_BINDING_COUNT, total)
        for ((source, count) in expectations) {
            val sourceBindings = registry.bindingsForSource(source)
            assertEquals("source $source", count, sourceBindings.size)
            assertTrue(sourceBindings.all { it.chord.source == source })
        }
    }

    @Test
    fun resolve_isStrictAboutSourceModifiersAndKeyCode() {
        // Missing Super modifier.
        assertNull(registry.resolve(KeyChord(InputSource.KEYBOARD, emptySet(), KeyCodes.ONE)))
        // Extra modifier does not alias the unmodified chord.
        assertNull(registry.resolve(superChord(KeyCodes.ONE, KeyModifier.SHIFT)))
        // Same key code on a different source is distinct.
        assertNull(registry.resolve(KeyChord(InputSource.GAMEPAD, setOf(KeyModifier.SUPER), KeyCodes.R)))
        // Only double-tap is bound on the Puck, not single-tap or press.
        assertNull(registry.resolve(KeyChord.puck(KeyCodes.PUCK_SINGLE_TAP)))
        assertNull(registry.resolve(KeyChord.puck(KeyCodes.PUCK_PRESS)))
        // Unbound hand chords stay unbound.
        assertNull(registry.resolve(KeyChord.handChord(KeyCodes.HAND_PALM_PUSH)))
        // A gamepad button id used as a keyboard key code must not resolve.
        assertNull(
            registry.resolve(
                KeyChord(InputSource.KEYBOARD, setOf(KeyModifier.SUPER), KeyCodes.GAMEPAD_START),
            ),
        )
    }

    @Test
    fun resolve_modifierSetOrderDoesNotMatter() {
        val reversed = KeyChord(
            InputSource.GAMEPAD,
            setOf(KeyModifier.RIGHT_BUMPER, KeyModifier.LEFT_BUMPER),
            KeyCodes.GAMEPAD_START,
        )
        assertEquals(gamingCockpitChord, reversed)
        assertEquals(gamingCockpitChord.hashCode(), reversed.hashCode())
        assertEquals(
            ArrangeWorkspaceCommand(WorkspaceLayout.GAMING_COCKPIT),
            registry.resolve(reversed),
        )
    }

    // ── Conflict detection ────────────────────────────────────────────────

    @Test
    fun findConflictAndCanBind_reportChordOwners() {
        val superOne = superChord(KeyCodes.ONE)
        assertFalse(registry.canBind(superOne))
        assertEquals("mode-command-center", registry.findConflict(superOne)?.id)
        assertTrue(registry.canBind(superOne, excludingId = "mode-command-center"))
        assertNull(registry.findConflict(superOne, excludingId = "mode-command-center"))
        assertTrue(registry.canBind(KeyChord.keyboard(KeyCodes.Z, KeyModifier.CTRL)))
        assertNull(registry.findConflict(KeyChord.keyboard(KeyCodes.Z, KeyModifier.CTRL)))
    }

    @Test
    fun findConflicts_detectsDuplicateChordsAndDuplicateIds() {
        val first = ShortcutBinding(
            id = "first",
            chord = KeyChord.keyboard(KeyCodes.K, KeyModifier.SUPER),
            description = "First",
            command = RecenterSpaceCommand(),
        )
        val chordClash = ShortcutBinding(
            id = "second",
            chord = KeyChord.keyboard(KeyCodes.K, KeyModifier.SUPER),
            description = "Same chord, different id",
            command = CloseAppCommand(),
        )
        val idClash = ShortcutBinding(
            id = "first",
            chord = KeyChord.keyboard(KeyCodes.L, KeyModifier.SUPER),
            description = "Same id, different chord",
            command = CloseAppCommand(),
        )
        val unique = ShortcutBinding(
            id = "third",
            chord = KeyChord.keyboard(KeyCodes.P, KeyModifier.SUPER),
            description = "Unique",
            command = CloseAppCommand(),
        )

        val conflicts = SpatialShortcutRegistry.findConflicts(
            listOf(first, chordClash, idClash, unique),
        )
        assertEquals(2, conflicts.size)

        assertEquals(chordClash.chord, conflicts[0].chord)
        assertEquals("first", conflicts[0].existing.id)
        assertEquals("second", conflicts[0].incoming.id)

        assertEquals(idClash.chord, conflicts[1].chord)
        assertEquals("first", conflicts[1].existing.id)
        assertEquals("first", conflicts[1].incoming.id)
    }

    @Test
    fun constructor_rejectsConflictingInitialBindings() {
        val chord = KeyChord.puck(KeyCodes.PUCK_DOUBLE_TAP)
        val existing = ShortcutBinding("a", chord, "First", RecenterSpaceCommand())
        val incoming = ShortcutBinding("b", chord, "Second", CloseAppCommand())

        val error = assertThrows(ShortcutConflictException::class.java) {
            SpatialShortcutRegistry(listOf(existing, incoming))
        }
        assertEquals("a", error.conflict.existing.id)
        assertEquals("b", error.conflict.incoming.id)
        assertEquals(chord, error.conflict.chord)
        assertTrue(error.message!!.contains("Puck Double-Tap"))
    }

    @Test
    fun customInitialRegistry_acceptsValidBindingsAndCanResetToDefaults() {
        val customChord = KeyChord.keyboard(KeyCodes.Q, KeyModifier.SUPER, KeyModifier.SHIFT)
        val customBinding = ShortcutBinding(
            id = "custom-quit",
            chord = customChord,
            description = "Custom quit",
            command = CloseAppCommand(closeAll = true),
        )
        val custom = SpatialShortcutRegistry(listOf(customBinding))
        assertEquals(1, custom.size)
        assertEquals(CloseAppCommand(closeAll = true), custom.resolve(customChord))
        assertNull(custom.resolve(superChord(KeyCodes.ONE)))

        custom.resetToDefaults()
        assertEquals(SpatialShortcutRegistry.DEFAULT_BINDINGS, custom.bindings)
        assertEquals(16, custom.size)
        assertNull(custom.resolve(customChord))
        assertEquals(SwitchModeCommand(AuraMode.COMMAND_CENTER), custom.resolve(superChord(KeyCodes.ONE)))
    }

    // ── Rebinding & binding ───────────────────────────────────────────────

    @Test
    fun rebind_existingShortcutMovesChordAndCanUpdateCommand() {
        val newChord = superChord(KeyCodes.ONE, KeyModifier.SHIFT)
        val newCommand = SwitchModeCommand(AuraMode.FOCUS_POD)
        val updated = registry.rebind(
            id = "mode-command-center",
            chord = newChord,
            description = "Focus Pod from Shift+Super+1",
            command = newCommand,
        )

        assertEquals("mode-command-center", updated.id)
        assertEquals(newChord, updated.chord)
        assertEquals("Focus Pod from Shift+Super+1", updated.description)
        assertEquals(newCommand, updated.command)
        assertEquals(16, registry.size)
        assertNull(registry.resolve(superChord(KeyCodes.ONE)))
        assertEquals(newCommand, registry.resolve(newChord))
        assertEquals(updated, registry.binding("mode-command-center"))
    }

    @Test
    fun rebind_existingShortcutPreservesOmittedDescriptionAndCommand() {
        val original = registry.binding("mode-imax-cinema")!!
        val newChord = KeyChord.gamepad(KeyCodes.GAMEPAD_Y)
        val updated = registry.rebind("mode-imax-cinema", newChord)

        assertEquals(original.id, updated.id)
        assertEquals(newChord, updated.chord)
        assertEquals(original.description, updated.description)
        assertEquals(original.command, updated.command)
        assertEquals(16, registry.size)
        assertNull(registry.resolve(superChord(KeyCodes.TWO)))
        assertEquals(SwitchModeCommand(AuraMode.IMAX_CINEMA), registry.resolve(newChord))
    }

    @Test
    fun rebind_unknownIdAddsCustomShortcut() {
        val chord = KeyChord.puck(KeyCodes.PUCK_TRIPLE_TAP)
        val command = CaptureSpatialMomentCommand(CaptureKind.CLIP_15S)
        val created = registry.rebind(
            id = "puck-clip",
            chord = chord,
            description = "Record a 15 second spatial clip",
            command = command,
        )

        assertEquals("puck-clip", created.id)
        assertEquals(17, registry.size)
        assertEquals(created, registry.resolveBinding(chord))
        assertEquals(command, registry.resolve(chord))
        assertEquals(created, registry.binding("puck-clip"))
    }

    @Test
    fun rebind_unknownIdRequiresDescriptionAndCommand() {
        val chord = KeyChord.puck(KeyCodes.PUCK_PRESS)
        assertThrows(IllegalArgumentException::class.java) {
            registry.rebind("missing-command", chord, description = "No command")
        }
        assertThrows(IllegalArgumentException::class.java) {
            registry.rebind("missing-description", chord, command = RecenterSpaceCommand())
        }
        assertThrows(IllegalArgumentException::class.java) {
            registry.rebind("missing-both", chord)
        }
        assertEquals(16, registry.size)
        assertNull(registry.resolve(chord))
    }

    @Test
    fun rebind_conflictThrowsAndLeavesRegistryUnchanged() {
        val before = registry.bindings
        val superOne = superChord(KeyCodes.ONE)
        val error = assertThrows(ShortcutConflictException::class.java) {
            registry.rebind(
                id = "mode-imax-cinema",
                chord = superOne,
                command = CloseAppCommand(),
            )
        }

        assertEquals(superOne, error.conflict.chord)
        assertEquals("mode-command-center", error.conflict.existing.id)
        assertEquals("mode-imax-cinema", error.conflict.incoming.id)
        assertTrue(error.message!!.contains("Super+1"))
        assertEquals(before, registry.bindings)
        assertEquals(SwitchModeCommand(AuraMode.COMMAND_CENTER), registry.resolve(superOne))
        assertEquals(
            SwitchModeCommand(AuraMode.IMAX_CINEMA),
            registry.resolve(superChord(KeyCodes.TWO)),
        )
    }

    @Test
    fun rebind_sameChordOnSameIdIsANoOpUpdate() {
        val superOne = superChord(KeyCodes.ONE)
        val updated = registry.rebind(
            id = "mode-command-center",
            chord = superOne,
            description = "Updated description",
        )
        assertEquals(16, registry.size)
        assertEquals(superOne, updated.chord)
        assertEquals("Updated description", updated.description)
        assertEquals(SwitchModeCommand(AuraMode.COMMAND_CENTER), registry.resolve(superOne))
    }

    @Test
    fun bind_conflictThrowsUnlessReplaceExisting() {
        val replacement = ShortcutBinding(
            id = "custom-recenter",
            chord = puckDoubleTap,
            description = "Custom recenter including pinned windows",
            command = RecenterSpaceCommand(includePinned = true),
        )

        val error = assertThrows(ShortcutConflictException::class.java) {
            registry.bind(replacement)
        }
        assertEquals("puck-recenter", error.conflict.existing.id)
        assertEquals(16, registry.size)
        assertEquals(RecenterSpaceCommand(), registry.resolve(puckDoubleTap))

        val bound = registry.bind(replacement, replaceExisting = true)
        assertEquals(replacement, bound)
        assertEquals(16, registry.size)
        assertNull(registry.binding("puck-recenter"))
        assertEquals(replacement, registry.binding("custom-recenter"))
        assertEquals(RecenterSpaceCommand(includePinned = true), registry.resolve(puckDoubleTap))
    }

    @Test
    fun bind_sameIdDifferentChordMovesWithoutOrphaningOldChord() {
        val oldChord = superChord(KeyCodes.ONE)
        val newChord = KeyChord.keyboard(KeyCodes.Z, KeyModifier.SUPER)
        val updated = ShortcutBinding(
            id = "mode-command-center",
            chord = newChord,
            description = "Moved to Super+Z",
            command = RecenterSpaceCommand(),
        )

        registry.bind(updated)
        assertEquals(16, registry.size)
        assertNull(registry.resolve(oldChord))
        assertNull(registry.resolveBinding(oldChord))
        assertEquals(updated, registry.binding("mode-command-center"))
        assertEquals(RecenterSpaceCommand(), registry.resolve(newChord))
    }

    @Test
    fun unbind_removesBindingAndReportsWhetherItExisted() {
        assertTrue(registry.unbind("puck-recenter"))
        assertFalse(registry.unbind("puck-recenter"))
        assertFalse(registry.unbind("never-existed"))
        assertEquals(15, registry.size)
        assertNull(registry.resolve(puckDoubleTap))
        assertNull(registry.binding("puck-recenter"))
        assertTrue(registry.canBind(puckDoubleTap))
    }

    // ── Reset to defaults ─────────────────────────────────────────────────

    @Test
    fun resetToDefaults_restoresShippedBindingsAndClearsCustomizations() {
        registry.rebind(
            id = "mode-command-center",
            chord = KeyChord.keyboard(KeyCodes.F1, KeyModifier.SUPER),
            command = CloseAppCommand(closeAll = true),
        )
        registry.unbind("puck-recenter")
        registry.rebind(
            id = "custom-snip",
            chord = KeyChord.puck(KeyCodes.PUCK_TRIPLE_TAP),
            description = "Custom snippet",
            command = CaptureSpatialMomentCommand(CaptureKind.CLIP_15S),
        )
        assertEquals(16, registry.size)

        registry.resetToDefaults()

        assertEquals(16, registry.size)
        assertEquals(SpatialShortcutRegistry.DEFAULT_BINDINGS, registry.bindings)
        assertNull(registry.binding("custom-snip"))
        assertNull(registry.resolve(KeyChord.puck(KeyCodes.PUCK_TRIPLE_TAP)))
        assertEquals(
            SwitchModeCommand(AuraMode.COMMAND_CENTER),
            registry.resolve(superChord(KeyCodes.ONE)),
        )
        assertEquals(RecenterSpaceCommand(), registry.resolve(puckDoubleTap))
    }

    // ── Labels & validation ───────────────────────────────────────────────

    @Test
    fun keyChord_displayNameFormatsAllSources() {
        assertEquals("Super+1", superChord(KeyCodes.ONE).displayName)
        assertEquals("Super+Space", superChord(KeyCodes.SPACE).displayName)
        assertEquals(
            "Super+Shift+Up",
            KeyChord.keyboard(KeyCodes.UP, KeyModifier.SUPER, KeyModifier.SHIFT).displayName,
        )
        assertEquals("LB+RB+Start", gamingCockpitChord.displayName)
        assertEquals("Puck Double-Tap", puckDoubleTap.displayName)
        assertEquals(
            "Hand Ring-Thumb Double-Tap",
            KeyChord.handChord(KeyCodes.HAND_RING_THUMB_DOUBLE_TAP).displayName,
        )
        assertEquals("Key999", KeyChord.keyboard(999).displayName)
        assertEquals("Button999", KeyChord.gamepad(999).displayName)
        assertEquals("Puck Gesture999", KeyChord.puck(999).displayName)
        assertEquals("Hand Chord999", KeyChord.handChord(999).displayName)
    }

    @Test
    fun shortcutBinding_rejectsBlankId() {
        assertThrows(IllegalArgumentException::class.java) {
            ShortcutBinding(
                id = "   ",
                chord = KeyChord.puck(KeyCodes.PUCK_PRESS),
                description = "Blank id",
                command = RecenterSpaceCommand(),
            )
        }
    }

    // ── Scale sanity ──────────────────────────────────────────────────────

    @Test
    fun customBindings_scaleAcrossSourcesWithoutCollisions() {
        val large = SpatialShortcutRegistry(emptyList())
        val command = RecenterSpaceCommand()
        val bindings = (0 until 400).map { i ->
            val chord = when (i % 4) {
                0 -> KeyChord.keyboard(1000 + i, KeyModifier.SUPER)
                1 -> KeyChord.gamepad(2000 + i)
                2 -> KeyChord.puck(3000 + i)
                else -> KeyChord.handChord(4000 + i)
            }
            ShortcutBinding(
                id = "custom-$i",
                chord = chord,
                description = "Custom shortcut $i",
                command = command,
            )
        }
        bindings.forEach { large.bind(it) }

        assertEquals(400, large.size)
        assertEquals(100, large.bindingsForSource(InputSource.KEYBOARD).size)
        assertEquals(100, large.bindingsForSource(InputSource.GAMEPAD).size)
        assertEquals(100, large.bindingsForSource(InputSource.PUCK).size)
        assertEquals(100, large.bindingsForSource(InputSource.HAND_CHORD).size)
        for (binding in bindings) {
            assertEquals(binding, large.resolveBinding(binding.chord))
            assertEquals(command, large.resolve(binding.chord))
        }
        assertNull(large.resolve(KeyChord.keyboard(9999)))
    }
}
