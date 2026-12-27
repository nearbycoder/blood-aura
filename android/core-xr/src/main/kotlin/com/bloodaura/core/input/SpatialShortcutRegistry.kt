package com.bloodaura.core.input

import com.bloodaura.core.protocol.ArrangeWorkspaceCommand
import com.bloodaura.core.protocol.AuraCommand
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

/** Hardware / gesture family that produced a spatial shortcut chord. */
enum class InputSource {
    /** Bluetooth keyboard (and keyboard-capable air keyboards). */
    KEYBOARD,

    /** Bluetooth gamepad / controller. */
    GAMEPAD,

    /** XREAL Compute Puck touch surface gestures. */
    PUCK,

    /** Multi-finger / two-hand micro-gesture chords. */
    HAND_CHORD,
}

/** Modifier keys/buttons that combine with a chord's primary [KeyChord.keyCode]. */
enum class KeyModifier(val label: String) {
    SUPER("Super"),
    SHIFT("Shift"),
    CTRL("Ctrl"),
    ALT("Alt"),
    LEFT_BUMPER("LB"),
    RIGHT_BUMPER("RB"),
    LEFT_TRIGGER("LT"),
    RIGHT_TRIGGER("RT"),
}

/**
 * Stable key/gesture codes used by [KeyChord]. Keyboard codes use ASCII for
 * letters and digits so they map trivially from injected key events without
 * depending on Android's `KeyEvent` constants (which are unavailable in pure
 * JVM unit tests). High ranges keep gamepad, Puck and hand codes disjoint.
 */
object KeyCodes {
    // Keyboard: ASCII letters.
    const val A: Int = 'A'.code
    const val B: Int = 'B'.code
    const val C: Int = 'C'.code
    const val D: Int = 'D'.code
    const val E: Int = 'E'.code
    const val F: Int = 'F'.code
    const val G: Int = 'G'.code
    const val H: Int = 'H'.code
    const val I: Int = 'I'.code
    const val J: Int = 'J'.code
    const val K: Int = 'K'.code
    const val L: Int = 'L'.code
    const val M: Int = 'M'.code
    const val N: Int = 'N'.code
    const val O: Int = 'O'.code
    const val P: Int = 'P'.code
    const val Q: Int = 'Q'.code
    const val R: Int = 'R'.code
    const val S: Int = 'S'.code
    const val T: Int = 'T'.code
    const val U: Int = 'U'.code
    const val V: Int = 'V'.code
    const val W: Int = 'W'.code
    const val X: Int = 'X'.code
    const val Y: Int = 'Y'.code
    const val Z: Int = 'Z'.code

    // Keyboard: ASCII digits.
    const val ZERO: Int = '0'.code
    const val ONE: Int = '1'.code
    const val TWO: Int = '2'.code
    const val THREE: Int = '3'.code
    const val FOUR: Int = '4'.code
    const val FIVE: Int = '5'.code
    const val SIX: Int = '6'.code
    const val SEVEN: Int = '7'.code
    const val EIGHT: Int = '8'.code
    const val NINE: Int = '9'.code

    // Keyboard: control / navigation keys.
    const val BACKSPACE: Int = 8
    const val TAB: Int = 9
    const val ENTER: Int = 13
    const val ESCAPE: Int = 27
    const val SPACE: Int = 32
    const val UP: Int = 0x1001
    const val DOWN: Int = 0x1002
    const val LEFT: Int = 0x1003
    const val RIGHT: Int = 0x1004
    const val F1: Int = 0x1101
    const val F2: Int = 0x1102
    const val F3: Int = 0x1103
    const val F4: Int = 0x1104
    const val F5: Int = 0x1105
    const val F6: Int = 0x1106
    const val F7: Int = 0x1107
    const val F8: Int = 0x1108
    const val F9: Int = 0x1109
    const val F10: Int = 0x110A
    const val F11: Int = 0x110B
    const val F12: Int = 0x110C

    // Gamepad buttons.
    const val GAMEPAD_A: Int = 0x2001
    const val GAMEPAD_B: Int = 0x2002
    const val GAMEPAD_X: Int = 0x2003
    const val GAMEPAD_Y: Int = 0x2004
    const val GAMEPAD_START: Int = 0x2005
    const val GAMEPAD_BACK: Int = 0x2006
    const val GAMEPAD_GUIDE: Int = 0x2007

    // Compute Puck surface gestures.
    const val PUCK_SINGLE_TAP: Int = 0x3001
    const val PUCK_DOUBLE_TAP: Int = 0x3002
    const val PUCK_TRIPLE_TAP: Int = 0x3003
    const val PUCK_SWIPE_LEFT: Int = 0x3004
    const val PUCK_SWIPE_RIGHT: Int = 0x3005
    const val PUCK_SWIPE_UP: Int = 0x3006
    const val PUCK_SWIPE_DOWN: Int = 0x3007
    const val PUCK_PRESS: Int = 0x3008

    // Hand gesture chords.
    const val HAND_RING_THUMB_DOUBLE_TAP: Int = 0x4001
    const val HAND_THUMB_INDEX_DOUBLE_TAP: Int = 0x4002
    const val HAND_TWO_HAND_PINCH: Int = 0x4003
    const val HAND_PALM_PUSH: Int = 0x4004
    const val HAND_PINKY_THUMB_HOLD: Int = 0x4005

    internal fun keyboardLabel(keyCode: Int): String = when (keyCode) {
        in A..Z -> keyCode.toChar().toString()
        in ZERO..NINE -> keyCode.toChar().toString()
        BACKSPACE -> "Backspace"
        TAB -> "Tab"
        ENTER -> "Enter"
        ESCAPE -> "Esc"
        SPACE -> "Space"
        UP -> "Up"
        DOWN -> "Down"
        LEFT -> "Left"
        RIGHT -> "Right"
        in F1..F12 -> "F${keyCode - F1 + 1}"
        else -> "Key$keyCode"
    }

    internal fun gamepadLabel(keyCode: Int): String = when (keyCode) {
        GAMEPAD_A -> "A"
        GAMEPAD_B -> "B"
        GAMEPAD_X -> "X"
        GAMEPAD_Y -> "Y"
        GAMEPAD_START -> "Start"
        GAMEPAD_BACK -> "Back"
        GAMEPAD_GUIDE -> "Guide"
        else -> "Button$keyCode"
    }

    internal fun puckLabel(keyCode: Int): String = when (keyCode) {
        PUCK_SINGLE_TAP -> "Single-Tap"
        PUCK_DOUBLE_TAP -> "Double-Tap"
        PUCK_TRIPLE_TAP -> "Triple-Tap"
        PUCK_SWIPE_LEFT -> "Swipe-Left"
        PUCK_SWIPE_RIGHT -> "Swipe-Right"
        PUCK_SWIPE_UP -> "Swipe-Up"
        PUCK_SWIPE_DOWN -> "Swipe-Down"
        PUCK_PRESS -> "Press"
        else -> "Gesture$keyCode"
    }

    internal fun handChordLabel(keyCode: Int): String = when (keyCode) {
        HAND_RING_THUMB_DOUBLE_TAP -> "Ring-Thumb Double-Tap"
        HAND_THUMB_INDEX_DOUBLE_TAP -> "Thumb-Index Double-Tap"
        HAND_TWO_HAND_PINCH -> "Two-Hand Pinch"
        HAND_PALM_PUSH -> "Palm Push"
        HAND_PINKY_THUMB_HOLD -> "Pinky-Thumb Hold"
        else -> "Chord$keyCode"
    }
}

/**
 * A single hardware or gesture chord: the exact tuple of [source],
 * [modifiers] and [keyCode] that must match for a shortcut to fire.
 *
 * Modifier sets compare independent of iteration order, and the data-class
 * equality/hashCode makes [KeyChord] safe as a hash-map key for O(1) lookup.
 */
data class KeyChord(
    val source: InputSource,
    val modifiers: Set<KeyModifier> = emptySet(),
    val keyCode: Int,
) {
    /** Human-readable chord label for settings UI and conflict messages. */
    val displayName: String
        get() = when (source) {
            InputSource.KEYBOARD, InputSource.GAMEPAD -> {
                val prefix = modifiers.sortedBy { it.ordinal }.map { it.label }
                (prefix + keyLabel()).joinToString("+")
            }
            InputSource.PUCK -> "Puck ${keyLabel()}"
            InputSource.HAND_CHORD -> "Hand ${keyLabel()}"
        }

    private fun keyLabel(): String = when (source) {
        InputSource.KEYBOARD -> KeyCodes.keyboardLabel(keyCode)
        InputSource.GAMEPAD -> KeyCodes.gamepadLabel(keyCode)
        InputSource.PUCK -> KeyCodes.puckLabel(keyCode)
        InputSource.HAND_CHORD -> KeyCodes.handChordLabel(keyCode)
    }

    companion object {
        fun keyboard(keyCode: Int, vararg modifiers: KeyModifier): KeyChord =
            KeyChord(InputSource.KEYBOARD, modifiers.toSet(), keyCode)

        fun gamepad(keyCode: Int, vararg modifiers: KeyModifier): KeyChord =
            KeyChord(InputSource.GAMEPAD, modifiers.toSet(), keyCode)

        fun puck(keyCode: Int): KeyChord =
            KeyChord(InputSource.PUCK, emptySet(), keyCode)

        fun handChord(keyCode: Int): KeyChord =
            KeyChord(InputSource.HAND_CHORD, emptySet(), keyCode)
    }
}

/** A named shortcut mapping one [KeyChord] to an [AuraCommand]. */
data class ShortcutBinding(
    val id: String,
    val chord: KeyChord,
    val description: String,
    val command: AuraCommand,
) {
    init {
        require(id.isNotBlank()) { "Shortcut id must not be blank" }
    }
}

/** Describes a chord/ID collision between an existing and an incoming binding. */
data class ShortcutConflict(
    val chord: KeyChord,
    val existing: ShortcutBinding,
    val incoming: ShortcutBinding,
)

/** Thrown when a rebind/bind would create an ambiguous shortcut. */
class ShortcutConflictException(
    val conflict: ShortcutConflict,
) : IllegalArgumentException(
    "Shortcut '${conflict.incoming.id}' (${conflict.chord.displayName}) conflicts with " +
        "'${conflict.existing.id}' (${conflict.existing.chord.displayName})",
)

/**
 * Unified spatial shortcut and chord registry.
 *
 * Maps Bluetooth keyboard chords, Bluetooth gamepad chords, Compute Puck
 * gestures and hand chords directly onto canonical [AuraCommand]s.
 *
 * Resolution is an O(1) hash-map lookup by [KeyChord]: exact source, modifier
 * set and key code must all match. The registry ships [DEFAULT_BINDING_COUNT]
 * ergonomic defaults, supports custom rebinding with conflict detection, and
 * can restore defaults or accept a caller-provided initial binding set.
 */
class SpatialShortcutRegistry(
    initialBindings: List<ShortcutBinding> = DEFAULT_BINDINGS,
) {
    private val byChord = LinkedHashMap<KeyChord, ShortcutBinding>()
    private val byId = LinkedHashMap<String, ShortcutBinding>()

    init {
        replaceAll(initialBindings)
    }

    /** Current bindings in deterministic insertion order. */
    val bindings: List<ShortcutBinding> get() = byChord.values.toList()

    val size: Int get() = byChord.size

    /** O(1) lookup: resolves [chord] to its bound command, or null if unbound. */
    fun resolve(chord: KeyChord): AuraCommand? = byChord[chord]?.command

    /** O(1) lookup returning the full binding (including id/description). */
    fun resolveBinding(chord: KeyChord): ShortcutBinding? = byChord[chord]

    fun binding(id: String): ShortcutBinding? = byId[id]

    fun bindingsForSource(source: InputSource): List<ShortcutBinding> =
        byChord.values.filter { it.chord.source == source }

    /** Returns the binding currently holding [chord], ignoring [excludingId]. */
    fun findConflict(chord: KeyChord, excludingId: String? = null): ShortcutBinding? {
        val existing = byChord[chord] ?: return null
        return existing.takeIf { it.id != excludingId }
    }

    fun canBind(chord: KeyChord, excludingId: String? = null): Boolean =
        findConflict(chord, excludingId) == null

    /**
     * Adds or replaces [binding].
     *
     * If another binding already owns the same chord, throws
     * [ShortcutConflictException] unless [replaceExisting] is true, in which
     * case the displaced binding is removed. Re-binding an existing id moves it
     * from its previous chord to the new one.
     */
    fun bind(binding: ShortcutBinding, replaceExisting: Boolean = false): ShortcutBinding {
        val chordConflict = findConflict(binding.chord, excludingId = binding.id)
        if (chordConflict != null && !replaceExisting) {
            throw ShortcutConflictException(ShortcutConflict(binding.chord, chordConflict, binding))
        }
        if (chordConflict != null) {
            byChord.remove(chordConflict.chord)
            byId.remove(chordConflict.id)
        }
        val previous = byId[binding.id]
        if (previous != null && previous.chord != binding.chord) {
            if (byChord[previous.chord] == previous) byChord.remove(previous.chord)
        }
        byId[binding.id] = binding
        byChord[binding.chord] = binding
        return binding
    }

    /**
     * Rebinds an existing shortcut to [chord], optionally updating its
     * [description] and/or [command]. If [id] is unknown, both [description]
     * and [command] must be supplied to create a custom shortcut.
     *
     * @throws ShortcutConflictException if [chord] is already owned by a
     *   different shortcut id; the registry is left unchanged.
     * @throws IllegalArgumentException if creating a new id without a command
     *   or description.
     */
    fun rebind(
        id: String,
        chord: KeyChord,
        description: String? = null,
        command: AuraCommand? = null,
    ): ShortcutBinding {
        val existing = byId[id]
        val resolvedDescription = description ?: existing?.description
        val resolvedCommand = command ?: existing?.command
        require(!resolvedDescription.isNullOrBlank()) {
            "Cannot create shortcut '$id' without a description"
        }
        require(resolvedCommand != null) {
            "Cannot create shortcut '$id' without an AuraCommand"
        }
        return bind(
            ShortcutBinding(
                id = id,
                chord = chord,
                description = resolvedDescription,
                command = resolvedCommand,
            ),
        )
    }

    /** Removes a shortcut by id. Returns true if it existed. */
    fun unbind(id: String): Boolean {
        val existing = byId.remove(id) ?: return false
        if (byChord[existing.chord] == existing) byChord.remove(existing.chord)
        return true
    }

    /** Drops all customizations and restores the shipped default bindings. */
    fun resetToDefaults() {
        replaceAll(DEFAULT_BINDINGS)
    }

    private fun replaceAll(bindings: List<ShortcutBinding>) {
        val conflicts = findConflicts(bindings)
        if (conflicts.isNotEmpty()) {
            throw ShortcutConflictException(conflicts.first())
        }
        byChord.clear()
        byId.clear()
        for (binding in bindings) {
            byChord[binding.chord] = binding
            byId[binding.id] = binding
        }
    }

    companion object {
        const val DEFAULT_BINDING_COUNT: Int = 16

        /**
         * Ships-with-the-product bindings. Every command is one of the 24
         * canonical [AuraCommand]s from `shared/protocol/aura_commands.json`.
         *
         * Notable mappings where the protocol has no dedicated macro command:
         *  - `Super+Space` / ring-thumb double-tap summon the Voice Orb by
         *    activating the default spatial voice persona
         *    ([SetVoicePersonaCommand]).
         *  - `Super+Up` / `Super+Down` drive electrochromic dimming to its two
         *    deterministic endpoints (max tint level 5 / clear passthrough 0).
         */
        val DEFAULT_BINDINGS: List<ShortcutBinding> = listOf(
            ShortcutBinding(
                id = "mode-command-center",
                chord = KeyChord(InputSource.KEYBOARD, setOf(KeyModifier.SUPER), KeyCodes.ONE),
                description = "Switch to Command Center mode",
                command = SwitchModeCommand(AuraMode.COMMAND_CENTER),
            ),
            ShortcutBinding(
                id = "mode-imax-cinema",
                chord = KeyChord(InputSource.KEYBOARD, setOf(KeyModifier.SUPER), KeyCodes.TWO),
                description = "Switch to IMAX Cinema mode",
                command = SwitchModeCommand(AuraMode.IMAX_CINEMA),
            ),
            ShortcutBinding(
                id = "mode-hyper-gaming",
                chord = KeyChord(InputSource.KEYBOARD, setOf(KeyModifier.SUPER), KeyCodes.THREE),
                description = "Switch to Hyper Gaming mode",
                command = SwitchModeCommand(AuraMode.HYPER_GAMING),
            ),
            ShortcutBinding(
                id = "mode-focus-pod",
                chord = KeyChord(InputSource.KEYBOARD, setOf(KeyModifier.SUPER), KeyCodes.FOUR),
                description = "Switch to Focus Pod mode",
                command = SwitchModeCommand(AuraMode.FOCUS_POD),
            ),
            ShortcutBinding(
                id = "mode-spatial-party",
                chord = KeyChord(InputSource.KEYBOARD, setOf(KeyModifier.SUPER), KeyCodes.FIVE),
                description = "Switch to Spatial Sandbox mode",
                command = SwitchModeCommand(AuraMode.SPATIAL_PARTY),
            ),
            ShortcutBinding(
                id = "recenter-keyboard",
                chord = KeyChord(InputSource.KEYBOARD, setOf(KeyModifier.SUPER), KeyCodes.R),
                description = "Recenter spatial workspace",
                command = RecenterSpaceCommand(),
            ),
            ShortcutBinding(
                id = "dimming-up",
                chord = KeyChord(InputSource.KEYBOARD, setOf(KeyModifier.SUPER), KeyCodes.UP),
                description = "Electrochromic dimming up to maximum tint",
                command = SetElectrochromicDimmingCommand(level = 5, auto = false),
            ),
            ShortcutBinding(
                id = "dimming-down",
                chord = KeyChord(InputSource.KEYBOARD, setOf(KeyModifier.SUPER), KeyCodes.DOWN),
                description = "Electrochromic dimming down to clear passthrough",
                command = SetElectrochromicDimmingCommand(level = 0, auto = false),
            ),
            ShortcutBinding(
                id = "voice-orb",
                chord = KeyChord(InputSource.KEYBOARD, setOf(KeyModifier.SUPER), KeyCodes.SPACE),
                description = "Summon Voice Orb with the default spatial voice",
                command = SetVoicePersonaCommand(
                    voiceId = "amelia",
                    language = "en",
                    spatialCaptions = true,
                ),
            ),
            ShortcutBinding(
                id = "close-focused",
                chord = KeyChord(InputSource.KEYBOARD, setOf(KeyModifier.SUPER), KeyCodes.W),
                description = "Close the focused window",
                command = CloseAppCommand(),
            ),
            ShortcutBinding(
                id = "arrange-arc",
                chord = KeyChord(InputSource.KEYBOARD, setOf(KeyModifier.SUPER), KeyCodes.A),
                description = "Arrange open windows in a Panoramic Arc",
                command = ArrangeWorkspaceCommand(WorkspaceLayout.PANORAMIC_ARC),
            ),
            ShortcutBinding(
                id = "media-play-pause",
                chord = KeyChord(InputSource.KEYBOARD, setOf(KeyModifier.SUPER), KeyCodes.M),
                description = "Play or pause media",
                command = MediaControlCommand(MediaAction.TOGGLE),
            ),
            ShortcutBinding(
                id = "gaming-cockpit",
                chord = KeyChord(
                    InputSource.GAMEPAD,
                    setOf(KeyModifier.LEFT_BUMPER, KeyModifier.RIGHT_BUMPER),
                    KeyCodes.GAMEPAD_START,
                ),
                description = "Arrange the gaming cockpit layout",
                command = ArrangeWorkspaceCommand(WorkspaceLayout.GAMING_COCKPIT),
            ),
            ShortcutBinding(
                id = "puck-recenter",
                chord = KeyChord(InputSource.PUCK, emptySet(), KeyCodes.PUCK_DOUBLE_TAP),
                description = "Recenter space from the Compute Puck double-tap",
                command = RecenterSpaceCommand(),
            ),
            ShortcutBinding(
                id = "hand-voice-orb",
                chord = KeyChord(
                    InputSource.HAND_CHORD,
                    emptySet(),
                    KeyCodes.HAND_RING_THUMB_DOUBLE_TAP,
                ),
                description = "Summon Voice Orb with a ring-thumb double-tap chord",
                command = SetVoicePersonaCommand(
                    voiceId = "amelia",
                    language = "en",
                    spatialCaptions = true,
                ),
            ),
            ShortcutBinding(
                id = "hand-capture-photo",
                chord = KeyChord(
                    InputSource.HAND_CHORD,
                    emptySet(),
                    KeyCodes.HAND_TWO_HAND_PINCH,
                ),
                description = "Capture a spatial photo with a two-hand pinch chord",
                command = CaptureSpatialMomentCommand(CaptureKind.PHOTO),
            ),
        )

        /**
         * Scans [bindings] for duplicate chords or duplicate ids without
         * mutating anything. Each collision is reported once in input order.
         */
        fun findConflicts(bindings: List<ShortcutBinding>): List<ShortcutConflict> {
            val conflicts = mutableListOf<ShortcutConflict>()
            val seenByChord = HashMap<KeyChord, ShortcutBinding>()
            val seenById = HashMap<String, ShortcutBinding>()
            for (binding in bindings) {
                val existing = seenByChord[binding.chord] ?: seenById[binding.id]
                if (existing != null) {
                    conflicts += ShortcutConflict(binding.chord, existing, binding)
                }
                seenByChord.putIfAbsent(binding.chord, binding)
                seenById.putIfAbsent(binding.id, binding)
            }
            return conflicts
        }
    }
}
