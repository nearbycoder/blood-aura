package com.bloodaura.core.input

import com.bloodaura.core.protocol.AuraCommand
import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.AuraProtocolCodec
import com.bloodaura.core.protocol.CaptureKind
import com.bloodaura.core.protocol.CaptureSpatialMomentCommand
import com.bloodaura.core.protocol.CloseAppCommand
import com.bloodaura.core.protocol.GamingProfileCommand
import com.bloodaura.core.protocol.MediaAction
import com.bloodaura.core.protocol.MediaControlCommand
import com.bloodaura.core.protocol.RecenterSpaceCommand
import com.bloodaura.core.protocol.SetElectrochromicDimmingCommand
import com.bloodaura.core.protocol.SetVoicePersonaCommand
import com.bloodaura.core.protocol.SwitchModeCommand
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Bluetooth HID device families understood by [BluetoothHidMacroEngine]. */
enum class HidDeviceKind(val wire: String, val label: String) {
    /** Standard Bluetooth keyboard (and keyboard-capable air keyboards). */
    BLUETOOTH_KEYBOARD("keyboard", "Bluetooth Keyboard"),

    /** Presentation clicker / slide remote. */
    PRESENTATION_CLICKER("presentation_clicker", "Presentation Clicker"),

    /** Smart ring surface emitting tap / double-tap / long-press patterns. */
    SMART_RING("smart_ring", "Smart Ring");

    companion object {
        fun fromWire(raw: String?): HidDeviceKind? {
            if (raw == null) return null
            val normalized = normalizeToken(raw)
            return entries.firstOrNull { it.wire == normalized || it.name.lowercase() == normalized }
                ?: entries.firstOrNull { normalizeToken(it.label) == normalized }
        }
    }
}

/** Tap gesture pattern reported by a smart ring (or remote button). */
enum class HidTapPattern(val wire: String, val label: String) {
    /** Ordinary single press of a key or button. */
    PRESS("press", "Press"),

    SINGLE_TAP("single_tap", "Single-Tap"),

    DOUBLE_TAP("double_tap", "Double-Tap"),

    LONG_PRESS("long_press", "Long-Press");

    companion object {
        fun fromWire(raw: String?): HidTapPattern? {
            if (raw == null) return null
            val normalized = normalizeToken(raw)
            return entries.firstOrNull { it.wire == normalized || it.name.lowercase() == normalized }
                ?: entries.firstOrNull { normalizeToken(it.label) == normalized }
        }
    }
}

/**
 * Stable key codes for HID devices that are not covered by [KeyCodes].
 * Presentation clicker, media and ring ranges are kept disjoint from
 * keyboard ASCII and from the gamepad/Puck/hand ranges in [KeyCodes].
 */
object HidKeyCodes {
    // Presentation clickers.
    const val PRESENTER_NEXT: Int = 0x5001
    const val PRESENTER_PREVIOUS: Int = 0x5002
    const val PRESENTER_BLACK_OUT: Int = 0x5003
    const val PRESENTER_START_STOP: Int = 0x5004
    const val PRESENTER_POINTER: Int = 0x5005

    // Keyboard multimedia keys.
    const val MEDIA_PLAY_PAUSE: Int = 0x5101
    const val MEDIA_NEXT: Int = 0x5102
    const val MEDIA_PREVIOUS: Int = 0x5103
    const val VOLUME_UP: Int = 0x5104
    const val VOLUME_DOWN: Int = 0x5105
    const val VOLUME_MUTE: Int = 0x5106

    // Smart ring physical surfaces.
    const val RING_TAP: Int = 0x6001
    const val RING_BUTTON: Int = 0x6002

    internal fun label(device: HidDeviceKind, keyCode: Int): String = when (device) {
        HidDeviceKind.BLUETOOTH_KEYBOARD -> when (keyCode) {
            MEDIA_PLAY_PAUSE -> "Play/Pause"
            MEDIA_NEXT -> "Next Track"
            MEDIA_PREVIOUS -> "Previous Track"
            VOLUME_UP -> "Volume Up"
            VOLUME_DOWN -> "Volume Down"
            VOLUME_MUTE -> "Mute"
            else -> KeyCodes.keyboardLabel(keyCode)
        }

        HidDeviceKind.PRESENTATION_CLICKER -> when (keyCode) {
            PRESENTER_NEXT -> "Next Slide"
            PRESENTER_PREVIOUS -> "Previous Slide"
            PRESENTER_BLACK_OUT -> "Black Out"
            PRESENTER_START_STOP -> "Start/Stop Slideshow"
            PRESENTER_POINTER -> "Pointer"
            else -> "PresenterKey$keyCode"
        }

        HidDeviceKind.SMART_RING -> when (keyCode) {
            RING_TAP -> "Tap Surface"
            RING_BUTTON -> "Side Button"
            else -> "RingKey$keyCode"
        }
    }
}

/**
 * A single HID chord: device family, key/button code, optional modifier set and
 * tap pattern. Data-class equality/hashCode makes it safe as a map key, and
 * modifier sets compare independent of iteration order.
 */
data class HidChord(
    val device: HidDeviceKind,
    val keyCode: Int,
    val modifiers: Set<KeyModifier> = emptySet(),
    val tapPattern: HidTapPattern = HidTapPattern.PRESS,
) {
    init {
        require(keyCode > 0) { "HID key code must be positive: $keyCode" }
        if (device == HidDeviceKind.SMART_RING) {
            require(tapPattern != HidTapPattern.PRESS) {
                "Smart-ring chords must specify a tap pattern (single, double or long-press)"
            }
        }
    }

    /** Human-readable chord label for settings UI and conflict messages. */
    val displayName: String
        get() {
            val prefix = modifiers.sortedBy { it.ordinal }.map { it.label }
            val keyLabel = HidKeyCodes.label(device, keyCode)
            val core = when {
                device == HidDeviceKind.SMART_RING -> "Ring ${tapPattern.label}"
                tapPattern != HidTapPattern.PRESS -> "$keyLabel ${tapPattern.label}"
                else -> keyLabel
            }
            return (prefix + core).joinToString("+")
        }

    companion object {
        fun keyboard(keyCode: Int, vararg modifiers: KeyModifier): HidChord =
            HidChord(HidDeviceKind.BLUETOOTH_KEYBOARD, keyCode, modifiers.toSet(), HidTapPattern.PRESS)

        fun keyboardTap(
            keyCode: Int,
            tapPattern: HidTapPattern,
            vararg modifiers: KeyModifier,
        ): HidChord = HidChord(HidDeviceKind.BLUETOOTH_KEYBOARD, keyCode, modifiers.toSet(), tapPattern)

        fun presenter(keyCode: Int, vararg modifiers: KeyModifier): HidChord =
            HidChord(HidDeviceKind.PRESENTATION_CLICKER, keyCode, modifiers.toSet(), HidTapPattern.PRESS)

        fun presenterTap(
            keyCode: Int,
            tapPattern: HidTapPattern,
            vararg modifiers: KeyModifier,
        ): HidChord = HidChord(HidDeviceKind.PRESENTATION_CLICKER, keyCode, modifiers.toSet(), tapPattern)

        fun ring(tapPattern: HidTapPattern, vararg modifiers: KeyModifier): HidChord =
            ring(HidKeyCodes.RING_TAP, tapPattern, *modifiers)

        fun ring(
            keyCode: Int,
            tapPattern: HidTapPattern,
            vararg modifiers: KeyModifier,
        ): HidChord {
            require(tapPattern != HidTapPattern.PRESS) {
                "Smart-ring chords must specify SINGLE_TAP, DOUBLE_TAP or LONG_PRESS"
            }
            return HidChord(HidDeviceKind.SMART_RING, keyCode, modifiers.toSet(), tapPattern)
        }
    }
}

/**
 * One step in a macro chain. [delayMs] is the delay applied before this step
 * is dispatched (zero for immediate execution).
 */
data class HidMacroStep(
    val command: AuraCommand,
    val delayMs: Long = 0L,
) {
    init {
        require(delayMs >= 0L) { "Macro step delay must be non-negative: $delayMs" }
    }
}

/**
 * A macro binding one [chord] to a sequence of 1..[BluetoothHidMacroEngine.MAX_MACRO_STEPS]
 * protocol commands. A non-null [mode] scopes the binding to that mode and
 * overrides a global binding with the same chord while the mode is active.
 */
data class HidMacroBinding(
    val id: String,
    val chord: HidChord,
    val steps: List<HidMacroStep>,
    val label: String = "",
    val mode: AuraMode? = null,
) {
    init {
        require(id.isNotBlank()) { "HID macro id must not be blank" }
        require(steps.isNotEmpty()) { "HID macro '$id' must contain at least one step" }
        require(steps.size <= BluetoothHidMacroEngine.MAX_MACRO_STEPS) {
            "HID macro '$id' has ${steps.size} steps; maximum is ${BluetoothHidMacroEngine.MAX_MACRO_STEPS}"
        }
    }

    val isGlobal: Boolean get() = mode == null

    val isMultiStep: Boolean get() = steps.size > 1

    val displayLabel: String get() = label.ifBlank { id }

    val commands: List<AuraCommand> get() = steps.map { it.command }

    companion object {
        /** Convenience builder for a macro whose steps all fire immediately. */
        fun of(
            id: String,
            chord: HidChord,
            vararg commands: AuraCommand,
            label: String = id,
            mode: AuraMode? = null,
        ): HidMacroBinding = HidMacroBinding(
            id = id,
            chord = chord,
            steps = commands.map { HidMacroStep(it) },
            label = label,
            mode = mode,
        )
    }
}

/** A single debounced HID event delivered to [BluetoothHidMacroEngine]. */
data class HidInputEvent(
    val chord: HidChord,
    val timestampMs: Long,
    val isRepeat: Boolean = false,
)

enum class HidDispatchStatus {
    /** A binding resolved and its macro steps were dispatched. */
    EXECUTED,

    /** Same chord arrived again inside the debounce window. */
    DEBOUNCED,

    /** Keyboard/button auto-repeat event; ignored. */
    AUTO_REPEAT,

    /** No binding exists for the chord in the active mode. */
    UNBOUND,
}

/** Outcome of [BluetoothHidMacroEngine.handleEvent]. */
data class HidDispatchResult(
    val chord: HidChord,
    val mode: AuraMode,
    val status: HidDispatchStatus,
    val binding: HidMacroBinding? = null,
) {
    val steps: List<HidMacroStep> get() = binding?.steps.orEmpty()

    val commands: List<AuraCommand> get() = binding?.commands.orEmpty()

    val executed: Boolean get() = status == HidDispatchStatus.EXECUTED
}

enum class HidConflictReason {
    /** Two macros claim the same chord in the same scope (same mode, or both global). */
    SHARED_CHORD_IN_MODE,

    /** Two macros share an id. */
    DUPLICATE_ID,
}

/** Describes a chord/id collision between an existing and an incoming binding. */
data class HidMacroConflict(
    val reason: HidConflictReason,
    val mode: AuraMode?,
    val chord: HidChord,
    val existing: HidMacroBinding,
    val incoming: HidMacroBinding,
) {
    val scopeLabel: String get() = mode?.let { "mode ${HidModeIds.wireOf(it)}" } ?: "global scope"
}

/** Thrown when binding or importing macros would create an ambiguous mapping. */
class HidMacroConflictException(
    val conflict: HidMacroConflict,
) : IllegalArgumentException(
    when (conflict.reason) {
        HidConflictReason.SHARED_CHORD_IN_MODE ->
            "HID macro '${conflict.incoming.id}' (${conflict.chord.displayName}) conflicts with " +
                "'${conflict.existing.id}' in ${conflict.scopeLabel}"

        HidConflictReason.DUPLICATE_ID ->
            "HID macro id '${conflict.incoming.id}' is already used by " +
                "'${conflict.existing.id}'"
    },
)

/**
 * Canonical per-mode ids used by HID profiles and the settings UI.
 *
 * The protocol spells the fifth mode `spatial_party`, while the product UI
 * calls it "Spatial Sandbox". Profiles export `spatial_sandbox`; imports
 * accept both spellings as well as enum names and hyphenated variants.
 */
object HidModeIds {
    const val COMMAND_CENTER: String = "command_center"
    const val IMAX_CINEMA: String = "imax_cinema"
    const val HYPER_GAMING: String = "hyper_gaming"
    const val FOCUS_POD: String = "focus_pod"
    const val SPATIAL_SANDBOX: String = "spatial_sandbox"

    val ALL: List<String> = listOf(
        COMMAND_CENTER,
        IMAX_CINEMA,
        HYPER_GAMING,
        FOCUS_POD,
        SPATIAL_SANDBOX,
    )

    fun wireOf(mode: AuraMode): String = when (mode) {
        AuraMode.COMMAND_CENTER -> COMMAND_CENTER
        AuraMode.IMAX_CINEMA -> IMAX_CINEMA
        AuraMode.HYPER_GAMING -> HYPER_GAMING
        AuraMode.FOCUS_POD -> FOCUS_POD
        AuraMode.SPATIAL_PARTY -> SPATIAL_SANDBOX
    }

    fun parse(raw: String?): AuraMode? {
        if (raw == null) return null
        val normalized = normalizeToken(raw)
        return when (normalized) {
            COMMAND_CENTER -> AuraMode.COMMAND_CENTER
            IMAX_CINEMA -> AuraMode.IMAX_CINEMA
            HYPER_GAMING -> AuraMode.HYPER_GAMING
            FOCUS_POD -> AuraMode.FOCUS_POD
            SPATIAL_SANDBOX, "spatial_party" -> AuraMode.SPATIAL_PARTY
            else -> AuraMode.entries.firstOrNull { it.name.lowercase() == normalized }
        }
    }
}

/** Serializable snapshot of a HID macro profile. */
data class HidMacroProfile(
    val schemaVersion: Int = BluetoothHidMacroEngine.PROFILE_SCHEMA_VERSION,
    val name: String = BluetoothHidMacroEngine.DEFAULT_PROFILE_NAME,
    val debounceWindowMs: Long = BluetoothHidMacroEngine.DEFAULT_DEBOUNCE_WINDOW_MS,
    val bindings: List<HidMacroBinding> = emptyList(),
) {
    init {
        require(schemaVersion == BluetoothHidMacroEngine.PROFILE_SCHEMA_VERSION) {
            "Unsupported HID macro profile schemaVersion: $schemaVersion"
        }
        require(name.isNotBlank()) { "HID macro profile name must not be blank" }
        require(debounceWindowMs >= 0L) {
            "HID macro debounce window must be non-negative: $debounceWindowMs"
        }
    }
}

private data class HidBindingKey(
    val mode: AuraMode?,
    val chord: HidChord,
)

private fun normalizeToken(raw: String): String =
    raw.trim().lowercase().replace('-', '_').replace(' ', '_')

/**
 * Bluetooth HID macro engine for keyboards, presentation clickers and smart
 * rings.
 *
 * Maps chords (keyboard modifier chords, presenter buttons and ring tap
 * patterns) onto any of the 24 canonical Aura protocol commands or multi-step
 * macro chains of up to [MAX_MACRO_STEPS] steps. Bindings are either global or
 * scoped to one [AuraMode]; a mode-scoped override wins over the global
 * binding for the same chord while that mode is active. Two bindings may not
 * share a chord in the same scope (same mode, or both global), and duplicate
 * ids are rejected.
 *
 * Incoming events pass through a debounce filter keyed by chord: repeats
 * (`isRepeat = true`, e.g. held-key auto-repeat) are dropped, and a duplicate
 * chord inside [debounceWindowMs] is suppressed before dispatch.
 *
 * Profiles export/import as JSON with each command encoded in the shared
 * `{ "name": ..., "parameters": ... }` envelope via [AuraProtocolCodec].
 */
class BluetoothHidMacroEngine(
    initialBindings: List<HidMacroBinding> = DEFAULT_BINDINGS,
    debounceWindowMs: Long = DEFAULT_DEBOUNCE_WINDOW_MS,
) {
    private val byKey = LinkedHashMap<HidBindingKey, HidMacroBinding>()
    private val byId = LinkedHashMap<String, HidMacroBinding>()
    private val lastAcceptedAt = HashMap<HidChord, Long>()

    var debounceWindowMs: Long = debounceWindowMs
        set(value) {
            require(value >= 0L) { "Debounce window must be non-negative: $value" }
            field = value
        }

    var executedCount: Int = 0
        private set

    var debouncedCount: Int = 0
        private set

    var autoRepeatDroppedCount: Int = 0
        private set

    var unboundCount: Int = 0
        private set

    init {
        require(debounceWindowMs >= 0L) { "Debounce window must be non-negative: $debounceWindowMs" }
        replaceAll(initialBindings)
    }

    /** Current bindings in deterministic insertion order. */
    val bindings: List<HidMacroBinding> get() = byKey.values.toList()

    val size: Int get() = byKey.size

    /** Global bindings followed by overrides registered for [mode]. */
    fun bindingsForMode(mode: AuraMode?): List<HidMacroBinding> =
        byKey.values.filter { it.mode == mode }

    /** Mode-scoped overrides for [mode]. */
    fun modeOverrides(mode: AuraMode): List<HidMacroBinding> = bindingsForMode(mode)

    /**
     * Effective bindings while [mode] is active: every global binding, with
     * same-chord mode overrides replacing their global counterpart.
     */
    fun effectiveBindings(mode: AuraMode): List<HidMacroBinding> {
        val resolved = LinkedHashMap<HidChord, HidMacroBinding>()
        for (binding in byKey.values) {
            if (binding.mode == null) resolved[binding.chord] = binding
        }
        for (binding in byKey.values) {
            if (binding.mode == mode) resolved[binding.chord] = binding
        }
        return resolved.values.toList()
    }

    fun binding(id: String): HidMacroBinding? = byId[id]

    /** O(1) lookup: mode override first, then global fallback. */
    fun resolve(chord: HidChord, mode: AuraMode): HidMacroBinding? =
        byKey[HidBindingKey(mode, chord)] ?: byKey[HidBindingKey(null, chord)]

    fun resolveBinding(chord: HidChord, mode: AuraMode): HidMacroBinding? = resolve(chord, mode)

    fun resolveCommands(chord: HidChord, mode: AuraMode): List<AuraCommand>? =
        resolve(chord, mode)?.commands

    /** The binding currently holding [chord] in [mode], ignoring [excludingId]. */
    fun findConflict(
        chord: HidChord,
        mode: AuraMode? = null,
        excludingId: String? = null,
    ): HidMacroBinding? {
        val existing = byKey[HidBindingKey(mode, chord)] ?: return null
        return existing.takeIf { it.id != excludingId }
    }

    fun findConflict(binding: HidMacroBinding): HidMacroConflict? {
        val existing = findConflict(binding.chord, binding.mode, excludingId = binding.id)
            ?: return null
        return HidMacroConflict(
            reason = HidConflictReason.SHARED_CHORD_IN_MODE,
            mode = binding.mode,
            chord = binding.chord,
            existing = existing,
            incoming = binding,
        )
    }

    fun canBind(binding: HidMacroBinding): Boolean = findConflict(binding) == null

    /**
     * Adds or replaces [binding].
     *
     * If another macro owns the same chord in the same scope (same mode, or
     * both global), throws [HidMacroConflictException] unless
     * [replaceExisting] is true, in which case the displaced macro is removed.
     * Re-binding an existing id moves it to the new chord/scope.
     */
    fun bind(binding: HidMacroBinding, replaceExisting: Boolean = false): HidMacroBinding {
        applyBind(byKey, byId, binding, replaceExisting)
        return binding
    }

    /**
     * Binds [binding] as a mode-scoped override for [mode], forcing the
     * binding's scope regardless of its incoming [HidMacroBinding.mode].
     */
    fun bindOverride(
        mode: AuraMode,
        binding: HidMacroBinding,
        replaceExisting: Boolean = false,
    ): HidMacroBinding = bind(binding.copy(mode = mode), replaceExisting)

    /**
     * Atomically adds all [bindings]. If any conflict is found, the engine is
     * left unchanged.
     */
    fun bindAll(bindings: List<HidMacroBinding>, replaceExisting: Boolean = false) {
        if (bindings.isEmpty()) return
        val nextByKey = LinkedHashMap(byKey)
        val nextById = LinkedHashMap(byId)
        for (binding in bindings) {
            applyBind(nextByKey, nextById, binding, replaceExisting)
        }
        byKey.clear()
        byKey.putAll(nextByKey)
        byId.clear()
        byId.putAll(nextById)
    }

    /** Removes a binding by id. Returns true if it existed. */
    fun unbind(id: String): Boolean {
        val existing = byId.remove(id) ?: return false
        if (byKey[HidBindingKey(existing.mode, existing.chord)] == existing) {
            byKey.remove(HidBindingKey(existing.mode, existing.chord))
        }
        return true
    }

    /** Removes every mode-scoped override for [mode]. Returns the count removed. */
    fun clearModeOverrides(mode: AuraMode): Int {
        val ids = byId.values.filter { it.mode == mode }.map { it.id }
        ids.forEach { unbind(it) }
        return ids.size
    }

    /** Removes all bindings and clears debounce history. */
    fun clear() {
        byKey.clear()
        byId.clear()
        resetDebounce()
    }

    /** Drops all customizations and restores the shipped default bindings. */
    fun resetToDefaults() {
        replaceAll(DEFAULT_BINDINGS)
        resetDebounce()
    }

    /**
     * Feeds a HID event into the debounce filter and dispatches the matching
     * macro in [mode].
     */
    fun handleEvent(
        chord: HidChord,
        mode: AuraMode,
        timestampMs: Long,
        isRepeat: Boolean = false,
    ): HidDispatchResult {
        if (isRepeat) {
            autoRepeatDroppedCount++
            return HidDispatchResult(chord, mode, HidDispatchStatus.AUTO_REPEAT)
        }
        val last = lastAcceptedAt[chord]
        if (last != null && timestampMs >= last && timestampMs - last < debounceWindowMs) {
            debouncedCount++
            return HidDispatchResult(chord, mode, HidDispatchStatus.DEBOUNCED)
        }
        val binding = resolve(chord, mode)
        if (binding == null) {
            unboundCount++
            return HidDispatchResult(chord, mode, HidDispatchStatus.UNBOUND)
        }
        lastAcceptedAt[chord] = timestampMs
        executedCount++
        return HidDispatchResult(chord, mode, HidDispatchStatus.EXECUTED, binding)
    }

    fun handleEvent(event: HidInputEvent, mode: AuraMode): HidDispatchResult =
        handleEvent(event.chord, mode, event.timestampMs, event.isRepeat)

    /** Clears debounce timestamps so the next event is always accepted. */
    fun resetDebounce() {
        lastAcceptedAt.clear()
    }

    fun resetStats() {
        executedCount = 0
        debouncedCount = 0
        autoRepeatDroppedCount = 0
        unboundCount = 0
    }

    // ── Profile export / import ───────────────────────────────────────────

    fun toProfile(profileName: String = DEFAULT_PROFILE_NAME): HidMacroProfile =
        HidMacroProfile(
            schemaVersion = PROFILE_SCHEMA_VERSION,
            name = profileName.ifBlank { DEFAULT_PROFILE_NAME },
            debounceWindowMs = debounceWindowMs,
            bindings = bindings,
        )

    fun exportProfileJson(
        profileName: String = DEFAULT_PROFILE_NAME,
        prettyPrint: Boolean = false,
    ): String = encodeProfile(toProfile(profileName), prettyPrint)

    /** Replaces the engine contents with [profile] atomically. */
    fun loadProfile(profile: HidMacroProfile) {
        val conflicts = findConflicts(profile.bindings)
        if (conflicts.isNotEmpty()) throw HidMacroConflictException(conflicts.first())
        debounceWindowMs = profile.debounceWindowMs
        replaceAll(profile.bindings)
        resetDebounce()
    }

    fun loadProfileJson(jsonText: String) {
        loadProfile(decodeProfile(jsonText))
    }

    private fun replaceAll(bindings: List<HidMacroBinding>) {
        val conflicts = findConflicts(bindings)
        if (conflicts.isNotEmpty()) throw HidMacroConflictException(conflicts.first())
        byKey.clear()
        byId.clear()
        for (binding in bindings) {
            byKey[HidBindingKey(binding.mode, binding.chord)] = binding
            byId[binding.id] = binding
        }
    }

    companion object {
        /** Maximum number of command steps in a single macro chain. */
        const val MAX_MACRO_STEPS: Int = 8

        /** Duplicate chords within this window are treated as bounce. */
        const val DEFAULT_DEBOUNCE_WINDOW_MS: Long = 80L

        const val PROFILE_SCHEMA_VERSION: Int = 1

        const val DEFAULT_PROFILE_NAME: String = "default"

        const val DEFAULT_BINDING_COUNT: Int = 14

        private val compactJson: Json = Json {
            ignoreUnknownKeys = true
            explicitNulls = false
            isLenient = true
        }

        private val prettyJson: Json = Json(from = compactJson) {
            prettyPrint = true
            encodeDefaults = true
        }

        private fun applyBind(
            byKey: MutableMap<HidBindingKey, HidMacroBinding>,
            byId: MutableMap<String, HidMacroBinding>,
            binding: HidMacroBinding,
            replaceExisting: Boolean,
        ) {
            val existingById = byId[binding.id]
            val key = HidBindingKey(binding.mode, binding.chord)
            val chordConflict = byKey[key]
            if (chordConflict != null && chordConflict.id != binding.id && !replaceExisting) {
                throw HidMacroConflictException(
                    HidMacroConflict(
                        reason = HidConflictReason.SHARED_CHORD_IN_MODE,
                        mode = binding.mode,
                        chord = binding.chord,
                        existing = chordConflict,
                        incoming = binding,
                    ),
                )
            }
            if (chordConflict != null && chordConflict.id != binding.id) {
                byKey.remove(HidBindingKey(chordConflict.mode, chordConflict.chord))
                byId.remove(chordConflict.id)
            }
            if (existingById != null) {
                val oldKey = HidBindingKey(existingById.mode, existingById.chord)
                if (oldKey != key && byKey[oldKey]?.id == existingById.id) {
                    byKey.remove(oldKey)
                }
            }
            byKey[key] = binding
            byId[binding.id] = binding
        }

        /**
         * Scans [bindings] for duplicate chords in the same scope or duplicate
         * ids without mutating anything.
         */
        fun findConflicts(bindings: List<HidMacroBinding>): List<HidMacroConflict> {
            val conflicts = mutableListOf<HidMacroConflict>()
            val seenByKey = HashMap<HidBindingKey, HidMacroBinding>()
            val seenById = HashMap<String, HidMacroBinding>()
            for (binding in bindings) {
                val key = HidBindingKey(binding.mode, binding.chord)
                val chordExisting = seenByKey[key]
                if (chordExisting != null) {
                    conflicts += HidMacroConflict(
                        reason = HidConflictReason.SHARED_CHORD_IN_MODE,
                        mode = binding.mode,
                        chord = binding.chord,
                        existing = chordExisting,
                        incoming = binding,
                    )
                } else {
                    val idExisting = seenById[binding.id]
                    if (idExisting != null) {
                        conflicts += HidMacroConflict(
                            reason = HidConflictReason.DUPLICATE_ID,
                            mode = binding.mode,
                            chord = binding.chord,
                            existing = idExisting,
                            incoming = binding,
                        )
                    }
                }
                seenByKey.putIfAbsent(key, binding)
                seenById.putIfAbsent(binding.id, binding)
            }
            return conflicts
        }

        fun fromProfile(profile: HidMacroProfile): BluetoothHidMacroEngine =
            BluetoothHidMacroEngine(
                initialBindings = profile.bindings,
                debounceWindowMs = profile.debounceWindowMs,
            )

        fun decodeProfile(jsonText: String): HidMacroProfile {
            val rootElement = try {
                compactJson.parseToJsonElement(jsonText)
            } catch (error: Exception) {
                throw IllegalArgumentException(
                    "Malformed HID macro profile JSON: ${error.message}",
                    error,
                )
            }
            val root = rootElement as? JsonObject
                ?: throw IllegalArgumentException("HID macro profile must be a JSON object")

            val schemaVersion = root["schemaVersion"]?.let { parseLong(it, "schemaVersion") }
                ?: PROFILE_SCHEMA_VERSION.toLong()
            if (schemaVersion != PROFILE_SCHEMA_VERSION.toLong()) {
                throw IllegalArgumentException(
                    "Unsupported HID macro profile schemaVersion $schemaVersion " +
                        "(expected $PROFILE_SCHEMA_VERSION)",
                )
            }
            val name = optionalString(root, "name")?.takeIf { it.isNotBlank() }
                ?: DEFAULT_PROFILE_NAME
            val debounceWindowMs = root["debounceWindowMs"]?.let {
                parseLong(it, "debounceWindowMs")
            } ?: DEFAULT_DEBOUNCE_WINDOW_MS
            if (debounceWindowMs < 0L) {
                throw IllegalArgumentException(
                    "HID macro debounce window must be non-negative: $debounceWindowMs",
                )
            }
            val bindingsElement = root["bindings"] ?: JsonArray(emptyList())
            val bindingsArray = bindingsElement as? JsonArray
                ?: throw IllegalArgumentException("'bindings' must be a JSON array")
            val bindings = bindingsArray.mapIndexed { index, element ->
                decodeBinding(element, index)
            }

            val conflicts = findConflicts(bindings)
            if (conflicts.isNotEmpty()) throw HidMacroConflictException(conflicts.first())

            return HidMacroProfile(
                schemaVersion = schemaVersion.toInt(),
                name = name,
                debounceWindowMs = debounceWindowMs,
                bindings = bindings,
            )
        }

        fun encodeProfile(
            profile: HidMacroProfile,
            prettyPrint: Boolean = false,
        ): String {
            val root = buildJsonObject {
                put("schemaVersion", JsonPrimitive(profile.schemaVersion))
                put("name", profile.name)
                put("debounceWindowMs", JsonPrimitive(profile.debounceWindowMs))
                put("bindings", JsonArray(profile.bindings.map { encodeBinding(it) }))
            }
            val encoder = if (prettyPrint) prettyJson else compactJson
            return encoder.encodeToString(JsonElement.serializer(), root)
        }

        fun importProfileJson(
            jsonText: String,
            debounceOverrideMs: Long? = null,
        ): BluetoothHidMacroEngine {
            val profile = decodeProfile(jsonText)
            return BluetoothHidMacroEngine(
                initialBindings = profile.bindings,
                debounceWindowMs = debounceOverrideMs ?: profile.debounceWindowMs,
            )
        }

        private fun encodeBinding(binding: HidMacroBinding): JsonObject = buildJsonObject {
            put("id", binding.id)
            put("label", binding.label)
            binding.mode?.let { put("mode", HidModeIds.wireOf(it)) }
            put("chord", encodeChord(binding.chord))
            put("steps", JsonArray(binding.steps.map { encodeStep(it) }))
        }

        private fun encodeChord(chord: HidChord): JsonObject = buildJsonObject {
            put("device", chord.device.wire)
            put("keyCode", JsonPrimitive(chord.keyCode))
            put(
                "modifiers",
                JsonArray(
                    chord.modifiers.sortedBy { it.ordinal }.map { JsonPrimitive(it.name) },
                ),
            )
            put("tapPattern", chord.tapPattern.wire)
        }

        private fun encodeStep(step: HidMacroStep): JsonObject = buildJsonObject {
            put("delayMs", JsonPrimitive(step.delayMs))
            put(
                "command",
                compactJson.parseToJsonElement(AuraProtocolCodec.encode(step.command)),
            )
        }

        private fun decodeBinding(element: JsonElement, index: Int): HidMacroBinding {
            val obj = element as? JsonObject
                ?: throw IllegalArgumentException("Binding at index $index must be a JSON object")
            val id = requireString(obj, "id", "binding[$index]")
            if (id.isBlank()) {
                throw IllegalArgumentException("Binding at index $index has a blank id")
            }
            val label = optionalString(obj, "label") ?: ""
            val mode = optionalString(obj, "mode")?.let { raw ->
                HidModeIds.parse(raw) ?: throw IllegalArgumentException(
                    "Binding '$id' has unknown mode '$raw'",
                )
            }
            val chord = decodeChord(obj["chord"], id)
            val stepsElement = obj["steps"] as? JsonArray
                ?: throw IllegalArgumentException("Binding '$id' is missing a 'steps' array")
            if (stepsElement.isEmpty()) {
                throw IllegalArgumentException("Binding '$id' must contain at least one step")
            }
            if (stepsElement.size > MAX_MACRO_STEPS) {
                throw IllegalArgumentException(
                    "Binding '$id' has ${stepsElement.size} steps; maximum is $MAX_MACRO_STEPS",
                )
            }
            val steps = stepsElement.mapIndexed { stepIndex, stepElement ->
                decodeStep(stepElement, id, stepIndex)
            }
            return try {
                HidMacroBinding(id = id, chord = chord, steps = steps, label = label, mode = mode)
            } catch (error: IllegalArgumentException) {
                throw IllegalArgumentException("Invalid binding '$id': ${error.message}", error)
            }
        }

        private fun decodeChord(element: JsonElement?, bindingId: String): HidChord {
            val obj = element as? JsonObject
                ?: throw IllegalArgumentException("Binding '$bindingId' is missing a 'chord' object")
            val deviceRaw = requireString(obj, "device", "chord of '$bindingId'")
            val device = HidDeviceKind.fromWire(deviceRaw)
                ?: throw IllegalArgumentException(
                    "Binding '$bindingId' has unknown device '$deviceRaw'",
                )
            val keyCodeLong = obj["keyCode"]?.let { parseLong(it, "keyCode") }
                ?: throw IllegalArgumentException("Binding '$bindingId' chord is missing 'keyCode'")
            if (keyCodeLong !in 1L..Int.MAX_VALUE.toLong()) {
                throw IllegalArgumentException(
                    "Binding '$bindingId' has out-of-range keyCode $keyCodeLong",
                )
            }
            val modifiers = when (val modifiersElement = obj["modifiers"]) {
                null, JsonNull -> emptySet()
                is JsonArray -> modifiersElement.map { modifierElement ->
                    val raw = (modifierElement as? JsonPrimitive)
                        ?.takeIf { it.isString }
                        ?.content
                        ?: throw IllegalArgumentException(
                            "Binding '$bindingId' has a non-string modifier entry",
                        )
                    parseModifier(raw, bindingId)
                }.toSet()

                else -> throw IllegalArgumentException(
                    "Binding '$bindingId' chord 'modifiers' must be an array",
                )
            }
            val tapPattern = optionalString(obj, "tapPattern")?.let { raw ->
                HidTapPattern.fromWire(raw) ?: throw IllegalArgumentException(
                    "Binding '$bindingId' has unknown tapPattern '$raw'",
                )
            } ?: HidTapPattern.PRESS
            return try {
                HidChord(
                    device = device,
                    keyCode = keyCodeLong.toInt(),
                    modifiers = modifiers,
                    tapPattern = tapPattern,
                )
            } catch (error: IllegalArgumentException) {
                throw IllegalArgumentException(
                    "Invalid chord for binding '$bindingId': ${error.message}",
                    error,
                )
            }
        }

        private fun decodeStep(
            element: JsonElement,
            bindingId: String,
            stepIndex: Int,
        ): HidMacroStep {
            val obj = element as? JsonObject
                ?: throw IllegalArgumentException(
                    "Binding '$bindingId' step $stepIndex must be a JSON object",
                )
            val delayMs = obj["delayMs"]?.let { parseLong(it, "delayMs") } ?: 0L
            if (delayMs < 0L) {
                throw IllegalArgumentException(
                    "Binding '$bindingId' step $stepIndex has negative delayMs $delayMs",
                )
            }
            val commandElement = obj["command"]
                ?: throw IllegalArgumentException(
                    "Binding '$bindingId' step $stepIndex is missing 'command'",
                )
            val command = try {
                AuraProtocolCodec.decodeFromElement(commandElement)
            } catch (error: Exception) {
                throw IllegalArgumentException(
                    "Binding '$bindingId' step $stepIndex has invalid command: ${error.message}",
                    error,
                )
            }
            return HidMacroStep(command = command, delayMs = delayMs)
        }

        private fun parseModifier(raw: String, bindingId: String): KeyModifier {
            val normalized = normalizeToken(raw)
            return KeyModifier.entries.firstOrNull {
                it.name.lowercase() == normalized || normalizeToken(it.label) == normalized
            } ?: throw IllegalArgumentException(
                "Binding '$bindingId' has unknown modifier '$raw'",
            )
        }

        private fun requireString(obj: JsonObject, key: String, context: String): String {
            val element = obj[key]
                ?: throw IllegalArgumentException("$context is missing '$key'")
            val primitive = element as? JsonPrimitive
                ?: throw IllegalArgumentException("$context '$key' must be a string")
            if (!primitive.isString) {
                throw IllegalArgumentException("$context '$key' must be a string")
            }
            return primitive.content
        }

        private fun optionalString(obj: JsonObject, key: String): String? {
            val element = obj[key] ?: return null
            if (element is JsonNull) return null
            val primitive = element as? JsonPrimitive
                ?: throw IllegalArgumentException("'$key' must be a string")
            if (!primitive.isString) {
                throw IllegalArgumentException("'$key' must be a string")
            }
            return primitive.content
        }

        private fun parseLong(element: JsonElement, key: String): Long {
            val primitive = element as? JsonPrimitive
                ?: throw IllegalArgumentException("'$key' must be a number")
            if (primitive.isString) {
                throw IllegalArgumentException("'$key' must be a number")
            }
            return primitive.content.toLongOrNull()
                ?: throw IllegalArgumentException("'$key' must be an integer")
        }

        // ── Shipped defaults ──────────────────────────────────────────────

        /**
         * Ships-with-the-product bindings covering Bluetooth keyboards,
         * presentation clickers and smart-ring tap patterns, including
         * multi-step macros (dimming cycle, black-out cinema setup) and
         * per-mode overrides (IMAX subtitles, Hyper Gaming profile).
         *
         * Every command is one of the 24 canonical [AuraCommand]s from
         * `shared/protocol/aura_commands.json`.
         */
        val DEFAULT_BINDINGS: List<HidMacroBinding> = listOf(
            HidMacroBinding(
                id = "keyboard-recenter",
                chord = HidChord.keyboard(KeyCodes.R, KeyModifier.ALT),
                label = "Recenter space",
                steps = listOf(HidMacroStep(RecenterSpaceCommand())),
            ),
            HidMacroBinding(
                id = "keyboard-voice-orb",
                chord = HidChord.keyboard(KeyCodes.SPACE, KeyModifier.CTRL),
                label = "Summon Voice Orb",
                steps = listOf(
                    HidMacroStep(
                        SetVoicePersonaCommand(
                            voiceId = "amelia",
                            language = "en",
                            spatialCaptions = true,
                        ),
                    ),
                ),
            ),
            HidMacroBinding(
                id = "keyboard-capture-photo",
                chord = HidChord.keyboard(
                    KeyCodes.P,
                    KeyModifier.CTRL,
                    KeyModifier.SHIFT,
                ),
                label = "Capture spatial photo",
                steps = listOf(HidMacroStep(CaptureSpatialMomentCommand(CaptureKind.PHOTO))),
            ),
            HidMacroBinding(
                id = "keyboard-close-window",
                chord = HidChord.keyboard(KeyCodes.W, KeyModifier.ALT),
                label = "Close focused window",
                steps = listOf(HidMacroStep(CloseAppCommand())),
            ),
            HidMacroBinding(
                id = "keyboard-dimming-cycle",
                chord = HidChord.keyboard(
                    KeyCodes.D,
                    KeyModifier.ALT,
                    KeyModifier.SHIFT,
                ),
                label = "Cycle maximum dimming to clear",
                steps = listOf(
                    HidMacroStep(SetElectrochromicDimmingCommand(level = 5, auto = false)),
                    HidMacroStep(
                        SetElectrochromicDimmingCommand(level = 0, auto = false),
                        delayMs = 250L,
                    ),
                ),
            ),
            HidMacroBinding(
                id = "presenter-next",
                chord = HidChord.presenter(HidKeyCodes.PRESENTER_NEXT),
                label = "Next slide / track",
                steps = listOf(HidMacroStep(MediaControlCommand(MediaAction.NEXT))),
            ),
            HidMacroBinding(
                id = "presenter-previous",
                chord = HidChord.presenter(HidKeyCodes.PRESENTER_PREVIOUS),
                label = "Previous slide / track",
                steps = listOf(HidMacroStep(MediaControlCommand(MediaAction.PREVIOUS))),
            ),
            HidMacroBinding(
                id = "presenter-blackout",
                chord = HidChord.presenter(HidKeyCodes.PRESENTER_BLACK_OUT),
                label = "IMAX black-out macro",
                steps = listOf(
                    HidMacroStep(SwitchModeCommand(AuraMode.IMAX_CINEMA)),
                    HidMacroStep(
                        SetElectrochromicDimmingCommand(level = 5, auto = false),
                        delayMs = 120L,
                    ),
                ),
            ),
            HidMacroBinding(
                id = "ring-single-tap",
                chord = HidChord.ring(HidTapPattern.SINGLE_TAP),
                label = "Recenter with a single ring tap",
                steps = listOf(HidMacroStep(RecenterSpaceCommand())),
            ),
            HidMacroBinding(
                id = "ring-double-tap",
                chord = HidChord.ring(HidTapPattern.DOUBLE_TAP),
                label = "Voice Orb with a double ring tap",
                steps = listOf(
                    HidMacroStep(
                        SetVoicePersonaCommand(
                            voiceId = "amelia",
                            language = "en",
                            spatialCaptions = true,
                        ),
                    ),
                ),
            ),
            HidMacroBinding(
                id = "ring-long-press",
                chord = HidChord.ring(HidTapPattern.LONG_PRESS),
                label = "Command Center focus macro",
                steps = listOf(
                    HidMacroStep(SetElectrochromicDimmingCommand(level = 2, auto = false)),
                    HidMacroStep(
                        SwitchModeCommand(AuraMode.COMMAND_CENTER),
                        delayMs = 100L,
                    ),
                ),
            ),
            HidMacroBinding(
                id = "ring-ctrl-double-tap-photo",
                chord = HidChord.ring(HidTapPattern.DOUBLE_TAP, KeyModifier.CTRL),
                label = "Capture photo with Ctrl + ring double tap",
                steps = listOf(HidMacroStep(CaptureSpatialMomentCommand(CaptureKind.PHOTO))),
            ),
            // Per-mode override: IMAX Cinema remaps the clicker advance button
            // to subtitle toggling for foreign-language screenings.
            HidMacroBinding(
                id = "imax-presenter-next-subtitles",
                chord = HidChord.presenter(HidKeyCodes.PRESENTER_NEXT),
                label = "Toggle IMAX subtitles",
                steps = listOf(HidMacroStep(MediaControlCommand(MediaAction.TOGGLE_SUBTITLES))),
                mode = AuraMode.IMAX_CINEMA,
            ),
            // Per-mode override: Hyper Gaming repurposes the ring single tap
            // to arm the low-latency gaming profile.
            HidMacroBinding(
                id = "hyper-ring-single-gaming-profile",
                chord = HidChord.ring(HidTapPattern.SINGLE_TAP),
                label = "Arm Hyper Gaming profile",
                steps = listOf(
                    HidMacroStep(
                        GamingProfileCommand(
                            lowLatencyMode = true,
                            fpsOverlay = true,
                            crosshairHud = true,
                        ),
                    ),
                ),
                mode = AuraMode.HYPER_GAMING,
            ),
        )
    }
}
