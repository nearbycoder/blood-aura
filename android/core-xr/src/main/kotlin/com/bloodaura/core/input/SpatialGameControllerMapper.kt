package com.bloodaura.core.input

import com.bloodaura.core.protocol.AuraCommand
import com.bloodaura.core.protocol.AuraCommandCatalog
import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.CaptureKind
import com.bloodaura.core.protocol.CaptureSpatialMomentCommand
import com.bloodaura.core.protocol.GamingProfileCommand
import com.bloodaura.core.protocol.MediaAction
import com.bloodaura.core.protocol.MediaControlCommand
import com.bloodaura.core.protocol.RecenterSpaceCommand
import com.bloodaura.core.protocol.SetElectrochromicDimmingCommand
import com.bloodaura.core.protocol.SwitchModeCommand
import kotlin.math.pow
import kotlin.math.sqrt
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Controller families supported by the spatial game controller profile engine. */
@Serializable
enum class SpatialControllerFamily(
    val displayName: String,
    val vendorId: Int,
) {
    DUALSENSE("Sony DualSense", 0x054C),
    XBOX_SERIES("Xbox Series", 0x045E),
    SWITCH_PRO("Nintendo Switch Pro", 0x057E),
    EIGHTBITDO("8BitDo", 0x2DC8);

    companion object {
        /**
         * Detects a family from an advertised Bluetooth/USB product name and/or USB vendor id.
         * Product-name hints win over the vendor id because 8BitDo controllers often emulate
         * Xbox or Switch USB identities. Returns null for unknown hardware.
         */
        fun detect(productName: String? = null, vendorId: Int? = null): SpatialControllerFamily? {
            val name = productName?.trim()?.lowercase().orEmpty()
            when {
                name.contains("8bitdo") || name.contains("8-bitdo") -> return EIGHTBITDO
                name.contains("dualsense") || name.contains("dual sense") ||
                    name.contains("dualshock") || name.contains("ps5") -> return DUALSENSE
                name.contains("xbox") || name.contains("series x") || name.contains("series s") ->
                    return XBOX_SERIES
                name.contains("switch pro") || name.contains("pro controller") ->
                    return SWITCH_PRO
            }
            return vendorId?.let { id -> entries.firstOrNull { it.vendorId == id } }
        }
    }
}

/** Canonical logical buttons shared by every supported controller family. */
@Serializable
enum class SpatialControllerButton {
    A,
    B,
    X,
    Y,
    DPAD_UP,
    DPAD_DOWN,
    DPAD_LEFT,
    DPAD_RIGHT,
    L1,
    R1,
    L2,
    R2,
    L3,
    R3,
    OPTIONS,
    CREATE,
    HOME,
}

/** Response curve applied radially after deadzone removal and rescaling. */
@Serializable
enum class SpatialResponseCurve {
    LINEAR,
    CUBIC,
    EXPONENTIAL,
    S_CURVE,
}

/** Stick shaping configuration; validated at construction and during profile import. */
@Serializable
data class SpatialStickShaperConfig(
    val radialDeadzone: Float = 0.15f,
    val outerDeadzone: Float = 0.95f,
    val responseCurve: SpatialResponseCurve = SpatialResponseCurve.CUBIC,
    val exponentialExponent: Float = 2f,
    val antiDriftCenterSnap: Float = 0.02f,
) {
    init {
        require(radialDeadzone.isFinite() && radialDeadzone >= 0f && radialDeadzone < 1f) {
            "radialDeadzone must be in [0, 1)"
        }
        require(outerDeadzone.isFinite() && outerDeadzone > radialDeadzone && outerDeadzone <= 1f) {
            "outerDeadzone must be greater than radialDeadzone and at most 1"
        }
        require(exponentialExponent.isFinite() && exponentialExponent > 0f) {
            "exponentialExponent must be finite and positive"
        }
        require(antiDriftCenterSnap.isFinite() && antiDriftCenterSnap in 0f..0.5f) {
            "antiDriftCenterSnap must be in [0, 0.5]"
        }
    }
}

/** Shaped stick vector; [magnitude] is always at most 1 for mapper output. */
data class SpatialStickVector(
    val x: Float,
    val y: Float,
) {
    val magnitude: Float get() = sqrt(x * x + y * y)

    companion object {
        val ZERO: SpatialStickVector = SpatialStickVector(0f, 0f)
    }
}

/** One chord of canonical buttons mapped to a canonical Aura protocol command name. */
@Serializable
data class SpatialChordBinding(
    val id: String,
    val buttons: Set<SpatialControllerButton>,
    val commandName: String,
    val params: Map<String, String> = emptyMap(),
)

/** Per-game controller profile; serializable to/from JSON via the mapper's codec helpers. */
@Serializable
data class SpatialControllerProfile(
    val schemaVersion: Int = SpatialGameControllerMapper.PROFILE_SCHEMA_VERSION,
    val gameId: String = "default",
    val family: SpatialControllerFamily = SpatialControllerFamily.DUALSENSE,
    val stick: SpatialStickShaperConfig = SpatialStickShaperConfig(),
    val invertLeftY: Boolean = false,
    val invertRightY: Boolean = false,
    val chords: List<SpatialChordBinding> = SpatialGameControllerMapper.DEFAULT_CHORDS,
) {
    init {
        SpatialProfileValidator.validate(this)
    }
}

/** Result of matching a chord against the active profile. */
data class SpatialChordResolution(
    val bindingId: String,
    val buttons: Set<SpatialControllerButton>,
    val commandName: String,
    val command: AuraCommand?,
)

/** Thrown when a per-game JSON profile cannot be decoded or fails validation. */
class SpatialProfileException(
    message: String,
    cause: Throwable? = null,
) : IllegalArgumentException(message, cause)

/**
 * Universal controller profile engine for DualSense, Xbox Series, Switch Pro and 8BitDo gamepads.
 *
 * The mapper combines three pure pipelines:
 *  1. Family-specific physical button aliases to canonical [SpatialControllerButton]s.
 *  2. Radial stick deadzone + anti-drift center snap + response curve shaper with circular
 *     clamping to the unit circle (`sqrt(x² + y²) <= 1`).
 *  3. Edge-triggered chord detection mapped to canonical Aura protocol command names and typed
 *     [AuraCommand]s, with per-game JSON profile import/export.
 *
 * Mapper instances hold only chord latch state; all math and profile operations are deterministic.
 */
class SpatialGameControllerMapper(
    val profile: SpatialControllerProfile = DEFAULT_PROFILE,
) {
    private var latchedChordId: String? = null

    /** Id of the chord currently latched by [onButtonsChanged]/[onLabelsChanged], if any. */
    val activeChordId: String? get() = latchedChordId

    /**
     * Shapes a raw stick reading using this mapper's profile and axis inversion settings.
     * Output vector magnitude is guaranteed to be at most 1.
     */
    fun shapeStick(
        rawX: Float,
        rawY: Float,
        isRightStick: Boolean = false,
    ): SpatialStickVector {
        val invertY = if (isRightStick) profile.invertRightY else profile.invertLeftY
        val y = if (invertY) -rawY else rawY
        return shapeStick(rawX, y, profile.stick)
    }

    /** Stateless chord lookup using canonical buttons; does not change latch state. */
    fun matchChord(pressed: Set<SpatialControllerButton>): SpatialChordResolution? =
        findBinding(pressed)?.let(::resolve)

    /**
     * Edge-triggered chord detection for canonical buttons. Emits only when the matched binding
     * changes; holding a chord does not repeat, and releasing all buttons re-arms detection.
     */
    fun onButtonsChanged(pressed: Set<SpatialControllerButton>): SpatialChordResolution? {
        val binding = findBinding(pressed)
        if (binding == null) {
            latchedChordId = null
            return null
        }
        if (binding.id == latchedChordId) return null
        latchedChordId = binding.id
        return resolve(binding)
    }

    /** Stateless chord lookup from family-specific physical button labels. */
    fun matchLabels(labels: Set<String>): SpatialChordResolution? =
        matchChord(normalizeLabels(profile.family, labels))

    /**
     * Edge-triggered chord detection from physical button labels (e.g. "Options", "Menu", "Plus").
     * Unknown labels are ignored.
     */
    fun onLabelsChanged(labels: Set<String>): SpatialChordResolution? =
        onButtonsChanged(normalizeLabels(profile.family, labels))

    /** Clears any latched chord so the next matching press fires again. */
    fun reset() {
        latchedChordId = null
    }

    private fun findBinding(pressed: Set<SpatialControllerButton>): SpatialChordBinding? {
        var best: SpatialChordBinding? = null
        for (binding in profile.chords) {
            if (!pressed.containsAll(binding.buttons)) continue
            val current = best
            if (current == null ||
                binding.buttons.size > current.buttons.size ||
                (binding.buttons.size == current.buttons.size && binding.id < current.id)
            ) {
                best = binding
            }
        }
        return best
    }

    private fun resolve(binding: SpatialChordBinding): SpatialChordResolution =
        SpatialChordResolution(
            bindingId = binding.id,
            buttons = binding.buttons,
            commandName = binding.commandName,
            command = SpatialCommandFactory.build(binding),
        )

    companion object {
        const val PROFILE_SCHEMA_VERSION: Int = 1

        /** Default OS chord bindings shared by every shipped controller family. */
        val DEFAULT_CHORDS: List<SpatialChordBinding> = listOf(
            SpatialChordBinding(
                id = "dim-up",
                buttons = setOf(
                    SpatialControllerButton.L1,
                    SpatialControllerButton.R1,
                    SpatialControllerButton.DPAD_UP,
                ),
                commandName = "set_electrochromic_dimming",
                params = mapOf("level" to "5", "auto" to "false"),
            ),
            SpatialChordBinding(
                id = "dim-down",
                buttons = setOf(
                    SpatialControllerButton.L1,
                    SpatialControllerButton.R1,
                    SpatialControllerButton.DPAD_DOWN,
                ),
                commandName = "set_electrochromic_dimming",
                params = mapOf("level" to "0", "auto" to "false"),
            ),
            SpatialChordBinding(
                id = "recenter-space",
                buttons = setOf(
                    SpatialControllerButton.L1,
                    SpatialControllerButton.R1,
                    SpatialControllerButton.OPTIONS,
                ),
                commandName = "recenter_space",
                params = mapOf("includePinned" to "false"),
            ),
            SpatialChordBinding(
                id = "spatial-screenshot",
                buttons = setOf(SpatialControllerButton.CREATE),
                commandName = "capture_spatial_moment",
                params = mapOf("kind" to "photo"),
            ),
        )

        val DEFAULT_PROFILE: SpatialControllerProfile = SpatialControllerProfile(
            schemaVersion = PROFILE_SCHEMA_VERSION,
            gameId = "default",
            family = SpatialControllerFamily.DUALSENSE,
            stick = SpatialStickShaperConfig(),
            chords = DEFAULT_CHORDS,
        )

        private val JSON: Json = Json {
            encodeDefaults = true
            ignoreUnknownKeys = true
            prettyPrint = true
        }

        private val CANONICAL_LABELS: Map<String, SpatialControllerButton> =
            SpatialControllerButton.entries.associateBy { normalizeLabel(it.name) }

        private val FAMILY_ALIASES: Map<SpatialControllerFamily, Map<String, SpatialControllerButton>> =
            SpatialControllerFamily.entries.associateWith(::buildAliasTable)

        /** Per-family default stick shaping tune. */
        fun defaultStickConfig(family: SpatialControllerFamily): SpatialStickShaperConfig =
            when (family) {
                SpatialControllerFamily.DUALSENSE -> SpatialStickShaperConfig(
                    radialDeadzone = 0.10f,
                    outerDeadzone = 0.95f,
                    responseCurve = SpatialResponseCurve.CUBIC,
                    antiDriftCenterSnap = 0.02f,
                )
                SpatialControllerFamily.XBOX_SERIES -> SpatialStickShaperConfig(
                    radialDeadzone = 0.15f,
                    outerDeadzone = 0.95f,
                    responseCurve = SpatialResponseCurve.CUBIC,
                    antiDriftCenterSnap = 0.02f,
                )
                SpatialControllerFamily.SWITCH_PRO -> SpatialStickShaperConfig(
                    radialDeadzone = 0.18f,
                    outerDeadzone = 0.95f,
                    responseCurve = SpatialResponseCurve.S_CURVE,
                    antiDriftCenterSnap = 0.025f,
                )
                SpatialControllerFamily.EIGHTBITDO -> SpatialStickShaperConfig(
                    radialDeadzone = 0.12f,
                    outerDeadzone = 0.95f,
                    responseCurve = SpatialResponseCurve.CUBIC,
                    antiDriftCenterSnap = 0.02f,
                )
            }

        /** Builds a family-tuned default profile using the shipped OS chords. */
        fun defaultProfile(
            family: SpatialControllerFamily,
            gameId: String = "default",
            chords: List<SpatialChordBinding> = DEFAULT_CHORDS,
        ): SpatialControllerProfile = SpatialControllerProfile(
            schemaVersion = PROFILE_SCHEMA_VERSION,
            gameId = gameId,
            family = family,
            stick = defaultStickConfig(family),
            chords = chords,
        )

        /** Detects hardware and returns a family-tuned profile, falling back to DualSense. */
        fun detectProfile(
            productName: String? = null,
            vendorId: Int? = null,
            gameId: String = "default",
            chords: List<SpatialChordBinding> = DEFAULT_CHORDS,
        ): SpatialControllerProfile =
            defaultProfile(
                family = SpatialControllerFamily.detect(productName, vendorId)
                    ?: SpatialControllerFamily.DUALSENSE,
                gameId = gameId,
                chords = chords,
            )

        /** Maps a physical controller label to a canonical logical button. */
        fun canonicalButton(
            family: SpatialControllerFamily,
            label: String,
        ): SpatialControllerButton? {
            val key = normalizeLabel(label)
            if (key.isEmpty()) return null
            return FAMILY_ALIASES.getValue(family)[key] ?: CANONICAL_LABELS[key]
        }

        /** Converts a set of raw physical labels into canonical buttons, dropping unknowns. */
        fun normalizeLabels(
            family: SpatialControllerFamily,
            labels: Set<String>,
        ): Set<SpatialControllerButton> {
            if (labels.isEmpty()) return emptySet()
            val result = LinkedHashSet<SpatialControllerButton>()
            for (label in labels) {
                canonicalButton(family, label)?.let(result::add)
            }
            return result
        }

        /**
         * Pure stick shaper: radial deadzone, outer rescale, radial response curve, anti-drift
         * center snap, and circular clamping to the unit circle.
         */
        fun shapeStick(
            rawX: Float,
            rawY: Float,
            config: SpatialStickShaperConfig,
        ): SpatialStickVector {
            if (!rawX.isFinite() || !rawY.isFinite()) return SpatialStickVector.ZERO
            val rawMagnitude = sqrt(rawX * rawX + rawY * rawY)
            if (rawMagnitude <= config.radialDeadzone || rawMagnitude <= 0f) {
                return SpatialStickVector.ZERO
            }
            val normalized = ((rawMagnitude - config.radialDeadzone) /
                (config.outerDeadzone - config.radialDeadzone)).coerceIn(0f, 1f)
            val shapedMagnitude = applyResponseCurve(
                value = normalized,
                curve = config.responseCurve,
                exponentialExponent = config.exponentialExponent,
            )
            if (shapedMagnitude <= 0f || shapedMagnitude < config.antiDriftCenterSnap) {
                return SpatialStickVector.ZERO
            }
            val directionX = rawX / rawMagnitude
            val directionY = rawY / rawMagnitude
            var x = directionX * shapedMagnitude
            var y = directionY * shapedMagnitude
            val outMagnitude = sqrt(x * x + y * y)
            if (outMagnitude > 1f) {
                x /= outMagnitude
                y /= outMagnitude
            }
            return SpatialStickVector(x, y)
        }

        /** Applies a scalar response curve to a value in [0, 1]. */
        fun applyResponseCurve(
            value: Float,
            curve: SpatialResponseCurve,
            exponentialExponent: Float = 2f,
        ): Float {
            if (!value.isFinite()) return 0f
            val t = value.coerceIn(0f, 1f)
            val shaped = when (curve) {
                SpatialResponseCurve.LINEAR -> t
                SpatialResponseCurve.CUBIC -> t * t * t
                SpatialResponseCurve.EXPONENTIAL ->
                    t.toDouble().pow(exponentialExponent.toDouble()).toFloat()
                SpatialResponseCurve.S_CURVE -> t * t * (3f - 2f * t)
            }
            return shaped.coerceIn(0f, 1f)
        }

        /** Serializes a validated profile to pretty-printed deterministic JSON. */
        fun exportProfile(profile: SpatialControllerProfile): String =
            JSON.encodeToString(profile)

        /**
         * Decodes and validates a per-game JSON profile. Unknown JSON keys are ignored for
         * forward compatibility; unsupported schema versions, unknown commands and malformed
         * stick/chord settings are rejected with [SpatialProfileException].
         */
        fun importProfile(json: String): SpatialControllerProfile {
            if (json.isBlank()) {
                throw SpatialProfileException("Controller profile JSON must not be blank")
            }
            val decoded = try {
                JSON.decodeFromString<SpatialControllerProfile>(json)
            } catch (e: SpatialProfileException) {
                throw e
            } catch (e: Exception) {
                throw SpatialProfileException(
                    "Invalid spatial controller profile JSON: ${e.message ?: e::class.simpleName}",
                    e,
                )
            }
            return try {
                SpatialProfileValidator.validate(decoded)
                decoded
            } catch (e: SpatialProfileException) {
                throw e
            } catch (e: IllegalArgumentException) {
                throw SpatialProfileException(
                    "Invalid spatial controller profile: ${e.message}",
                    e,
                )
            }
        }

        private fun normalizeLabel(label: String): String =
            label.trim().lowercase().filterNot { it == ' ' || it == '_' || it == '-' }

        private fun buildAliasTable(
            family: SpatialControllerFamily,
        ): Map<String, SpatialControllerButton> {
            val table = LinkedHashMap<String, SpatialControllerButton>()

            // Face buttons. Canonical A/B/X/Y are diamond positions: south/east/west/north.
            when (family) {
                SpatialControllerFamily.SWITCH_PRO -> {
                    // Nintendo prints its glyphs rotated relative to Xbox: B south, A east, Y west, X north.
                    table["a"] = SpatialControllerButton.B
                    table["b"] = SpatialControllerButton.A
                    table["x"] = SpatialControllerButton.Y
                    table["y"] = SpatialControllerButton.X
                }
                SpatialControllerFamily.DUALSENSE -> {
                    table["a"] = SpatialControllerButton.A
                    table["b"] = SpatialControllerButton.B
                    table["x"] = SpatialControllerButton.X
                    table["y"] = SpatialControllerButton.Y
                    table["cross"] = SpatialControllerButton.A
                    table["circle"] = SpatialControllerButton.B
                    table["square"] = SpatialControllerButton.X
                    table["triangle"] = SpatialControllerButton.Y
                }
                SpatialControllerFamily.XBOX_SERIES,
                SpatialControllerFamily.EIGHTBITDO,
                -> {
                    table["a"] = SpatialControllerButton.A
                    table["b"] = SpatialControllerButton.B
                    table["x"] = SpatialControllerButton.X
                    table["y"] = SpatialControllerButton.Y
                }
            }

            // D-pad.
            table["dpadup"] = SpatialControllerButton.DPAD_UP
            table["up"] = SpatialControllerButton.DPAD_UP
            table["dpaddown"] = SpatialControllerButton.DPAD_DOWN
            table["down"] = SpatialControllerButton.DPAD_DOWN
            table["dpadleft"] = SpatialControllerButton.DPAD_LEFT
            table["left"] = SpatialControllerButton.DPAD_LEFT
            table["dpadright"] = SpatialControllerButton.DPAD_RIGHT
            table["right"] = SpatialControllerButton.DPAD_RIGHT

            // Shoulders and triggers across PlayStation / Xbox / Nintendo nomenclature.
            for (key in listOf("l1", "lb", "l", "shoulderl", "leftbumper", "sl")) {
                table[key] = SpatialControllerButton.L1
            }
            for (key in listOf("r1", "rb", "r", "shoulderr", "rightbumper", "sr")) {
                table[key] = SpatialControllerButton.R1
            }
            for (key in listOf("l2", "lt", "zl", "lefttrigger")) {
                table[key] = SpatialControllerButton.L2
            }
            for (key in listOf("r2", "rt", "zr", "righttrigger")) {
                table[key] = SpatialControllerButton.R2
            }
            for (key in listOf("l3", "ls", "leftstick", "leftstickclick")) {
                table[key] = SpatialControllerButton.L3
            }
            for (key in listOf("r3", "rs", "rightstick", "rightstickclick")) {
                table[key] = SpatialControllerButton.R3
            }

            // System buttons.
            for (key in listOf("options", "opt", "menu", "start", "plus")) {
                table[key] = SpatialControllerButton.OPTIONS
            }
            for (key in listOf(
                "create", "view", "share", "select", "minus", "back", "capture",
            )) {
                table[key] = SpatialControllerButton.CREATE
            }
            for (key in listOf("home", "ps", "guide", "xbox", "nexus")) {
                table[key] = SpatialControllerButton.HOME
            }

            // Explicit canonical names always resolve (except Switch face labels handled above,
            // where physical glyphs intentionally take precedence).
            for ((key, button) in CANONICAL_LABELS) {
                if (key !in table) table[key] = button
            }
            return table
        }
    }
}

/** Validates profile identity, stick settings, chord uniqueness and command parameters. */
internal object SpatialProfileValidator {
    private val GAME_ID_REGEX = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")

    fun validate(profile: SpatialControllerProfile) {
        require(profile.schemaVersion == SpatialGameControllerMapper.PROFILE_SCHEMA_VERSION) {
            "Unsupported schemaVersion ${profile.schemaVersion}; expected " +
                SpatialGameControllerMapper.PROFILE_SCHEMA_VERSION
        }
        require(profile.gameId.isNotBlank() && GAME_ID_REGEX.matches(profile.gameId)) {
            "gameId must match ${GAME_ID_REGEX.pattern}"
        }
        val ids = HashSet<String>()
        val chords = HashSet<Set<SpatialControllerButton>>()
        for (binding in profile.chords) {
            require(binding.id.isNotBlank() && binding.id.length <= 64) {
                "Chord id must be non-blank and at most 64 characters"
            }
            require(ids.add(binding.id)) { "Duplicate chord id '${binding.id}'" }
            require(binding.buttons.isNotEmpty()) {
                "Chord '${binding.id}' must contain at least one button"
            }
            require(chords.add(binding.buttons)) {
                "Chord '${binding.id}' duplicates another chord's button set"
            }
            require(binding.commandName in AuraCommandCatalog.NAMES) {
                "Chord '${binding.id}' maps to unknown Aura command '${binding.commandName}'"
            }
            require(binding.params.keys.all { it.isNotBlank() }) {
                "Chord '${binding.id}' contains a blank parameter name"
            }
            // Throws IllegalArgumentException on malformed parameters for commands we can build.
            SpatialCommandFactory.build(binding)
        }
    }
}

/** Builds typed canonical Aura commands from serializable chord parameters. */
internal object SpatialCommandFactory {
    fun build(binding: SpatialChordBinding): AuraCommand? {
        val params = binding.params
        return when (binding.commandName) {
            "set_electrochromic_dimming" -> {
                val level = params["level"]?.let { raw ->
                    val parsed = raw.trim().toIntOrNull()
                        ?: throw IllegalArgumentException(
                            "Invalid dimming level '$raw' in chord '${binding.id}'",
                        )
                    require(parsed in 0..5) {
                        "Dimming level $parsed in chord '${binding.id}' must be in 0..5"
                    }
                    parsed
                }
                val auto = params["auto"]?.let { parseBoolean(it, binding.id, "auto") }
                SetElectrochromicDimmingCommand(level = level, auto = auto)
            }

            "recenter_space" -> {
                val includePinned = params["includePinned"]
                    ?.let { parseBoolean(it, binding.id, "includePinned") } ?: false
                RecenterSpaceCommand(includePinned = includePinned)
            }

            "capture_spatial_moment" -> {
                val kind = params["kind"]?.let { raw ->
                    CaptureKind.fromWire(raw)
                        ?: throw IllegalArgumentException(
                            "Invalid capture kind '$raw' in chord '${binding.id}'",
                        )
                } ?: CaptureKind.PHOTO
                CaptureSpatialMomentCommand(kind = kind)
            }

            "switch_mode" -> {
                val raw = params["mode"]
                    ?: throw IllegalArgumentException(
                        "Chord '${binding.id}' requires a 'mode' parameter for switch_mode",
                    )
                val mode = AuraMode.fromWire(raw)
                    ?: throw IllegalArgumentException(
                        "Invalid Aura mode '$raw' in chord '${binding.id}'",
                    )
                SwitchModeCommand(mode = mode)
            }

            "media_control" -> {
                val raw = params["action"]
                    ?: throw IllegalArgumentException(
                        "Chord '${binding.id}' requires an 'action' parameter for media_control",
                    )
                val action = MediaAction.fromWire(raw)
                    ?: throw IllegalArgumentException(
                        "Invalid media action '$raw' in chord '${binding.id}'",
                    )
                val seconds = params["seconds"]?.let { value ->
                    val parsed = value.trim().toFloatOrNull()
                    require(parsed != null && parsed.isFinite() && parsed >= 0f) {
                        "Invalid media seconds '$value' in chord '${binding.id}'"
                    }
                    parsed
                }
                MediaControlCommand(action = action, seconds = seconds)
            }

            "gaming_profile" -> GamingProfileCommand(
                dpInEnabled = params["dpInEnabled"]?.let { parseBoolean(it, binding.id, "dpInEnabled") },
                lowLatencyMode = params["lowLatencyMode"]
                    ?.let { parseBoolean(it, binding.id, "lowLatencyMode") },
                fpsOverlay = params["fpsOverlay"]?.let { parseBoolean(it, binding.id, "fpsOverlay") },
                crosshairHud = params["crosshairHud"]
                    ?.let { parseBoolean(it, binding.id, "crosshairHud") },
            )

            // Other canonical Aura commands need richer structured parameters; profiles may
            // still bind their canonical names, and resolution exposes command as null.
            else -> null
        }
    }

    private fun parseBoolean(raw: String, chordId: String, key: String): Boolean =
        when (raw.trim().lowercase()) {
            "true" -> true
            "false" -> false
            else -> throw IllegalArgumentException(
                "Invalid boolean '$raw' for '$key' in chord '$chordId'",
            )
        }
}
