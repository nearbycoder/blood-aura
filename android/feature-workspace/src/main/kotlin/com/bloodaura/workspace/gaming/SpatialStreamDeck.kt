package com.bloodaura.workspace.gaming

import com.bloodaura.core.protocol.AudioControlCommand
import com.bloodaura.core.protocol.AuraCommand
import com.bloodaura.core.protocol.AudioEqPreset
import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.AuraProtocolCodec
import com.bloodaura.core.protocol.CaptureKind
import com.bloodaura.core.protocol.CaptureSpatialMomentCommand
import com.bloodaura.core.protocol.CloseAppCommand
import com.bloodaura.core.protocol.CustomizeThemeCommand
import com.bloodaura.core.protocol.GamingProfileCommand
import com.bloodaura.core.protocol.LaunchBloodXrWorldCommand
import com.bloodaura.core.protocol.LoadWorkspaceSnapshotCommand
import com.bloodaura.core.protocol.MediaAction
import com.bloodaura.core.protocol.MediaControlCommand
import com.bloodaura.core.protocol.MutateXrSceneCommand
import com.bloodaura.core.protocol.RecenterSpaceCommand
import com.bloodaura.core.protocol.SaveWorkspaceSnapshotCommand
import com.bloodaura.core.protocol.SetElectrochromicDimmingCommand
import com.bloodaura.core.protocol.SetRefreshRateCommand
import com.bloodaura.core.protocol.SetVoicePersonaCommand
import com.bloodaura.core.protocol.SwitchModeCommand
import com.bloodaura.core.protocol.ThemePresetId
import com.bloodaura.core.protocol.ToggleHandRaysCommand
import com.bloodaura.core.protocol.XrBackdrop
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.math.pow

// ── Grid dimensions ─────────────────────────────────────────────────────────

/**
 * Physical / virtual layouts for the 6DoF Spatial Stream Deck.
 *
 * - [COMPACT_2X4] is the 8-key wrist-mounted pad.
 * - [CLASSIC_3X5] is the 15-key desk-pinned / hand-poke pad.
 * - [XL_4X8] is the 32-key flagship layout.
 * - [DIALS_PLUS_2X4] pairs the 8-key pad with four rotary pinch-dials
 *   (volume, dimming, mic, zoom).
 */
@Serializable
enum class StreamDeckGrid(
    val wire: String,
    val label: String,
    val rows: Int,
    val columns: Int,
    val dialCount: Int = 0,
    val wristMounted: Boolean = false,
) {
    @SerialName("compact_2x4")
    COMPACT_2X4("compact_2x4", "Wrist Compact 2×4", rows = 2, columns = 4, wristMounted = true),

    @SerialName("classic_3x5")
    CLASSIC_3X5("classic_3x5", "Classic 3×5", rows = 3, columns = 5),

    @SerialName("xl_4x8")
    XL_4X8("xl_4x8", "XL 4×8", rows = 4, columns = 8),

    @SerialName("dials_plus_2x4")
    DIALS_PLUS_2X4("dials_plus_2x4", "Dials + 2×4", rows = 2, columns = 4, dialCount = 4),
    ;

    val keyCount: Int get() = rows * columns

    val hasDials: Boolean get() = dialCount > 0

    val supportedDials: List<StreamDeckDial>
        get() = if (dialCount > 0) StreamDeckDial.entries.take(dialCount) else emptyList()

    val panelWidthMeters: Float get() = StreamDeckGeometry.contentWidth(this)

    val panelHeightMeters: Float get() = StreamDeckGeometry.contentHeight(this)

    companion object {
        const val MAX_KEY_SLOTS: Int = 32

        fun fromWire(raw: String?): StreamDeckGrid? {
            val key = raw?.trim()?.lowercase()?.replace('-', '_')?.replace(' ', '_') ?: return null
            return entries.firstOrNull { it.wire == key || it.name.lowercase() == key }
        }
    }
}

/** Rotary pinch-dial controls available on [StreamDeckGrid.DIALS_PLUS_2X4]. */
@Serializable
enum class StreamDeckDial(
    val wire: String,
    val label: String,
    val unit: String,
    val minValue: Int,
    val maxValue: Int,
    val step: Int,
    val defaultValue: Int,
    val accentHex: String,
) {
    @SerialName("volume")
    VOLUME("volume", "Volume", "%", minValue = 0, maxValue = 100, step = 5, defaultValue = 60, accentHex = "#38BDF8"),

    @SerialName("dimming")
    DIMMING("dimming", "Dimming", "/5", minValue = 0, maxValue = 5, step = 1, defaultValue = 3, accentHex = "#A78BFA"),

    @SerialName("mic")
    MIC("mic", "Mic", "%", minValue = 0, maxValue = 100, step = 5, defaultValue = 80, accentHex = "#FF3B5C"),

    @SerialName("zoom")
    ZOOM("zoom", "Zoom", "×", minValue = 100, maxValue = 300, step = 10, defaultValue = 120, accentHex = "#F5B942"),
    ;

    fun clamp(value: Int): Int = value.coerceIn(minValue, maxValue)

    companion object {
        fun fromWire(raw: String?): StreamDeckDial? {
            val key = raw?.trim()?.lowercase()?.replace('-', '_')?.replace(' ', '_') ?: return null
            return entries.firstOrNull { it.wire == key || it.name.lowercase() == key }
        }
    }
}

/** High-contrast additive-optics accent helpers. */
object StreamDeckColors {
    const val DEFAULT_ACCENT_HEX: String = "#FFFFFF"
    const val CYAN: String = "#38BDF8"
    const val CRIMSON: String = "#FF3B5C"
    const val GREEN: String = "#34D399"
    const val AMBER: String = "#F5B942"
    const val VIOLET: String = "#A78BFA"

    val HIGH_CONTRAST_ACCENTS: List<String> = listOf(CYAN, CRIMSON, GREEN, AMBER, VIOLET, DEFAULT_ACCENT_HEX)

    /** Normalizes `#RGB` / `#RRGGBB` to uppercased `#RRGGBB`, or returns [fallback]. */
    fun normalizeHex(raw: String?, fallback: String = DEFAULT_ACCENT_HEX): String {
        val trimmed = raw?.trim().orEmpty().removePrefix("#")
        if (trimmed.length == 6 && trimmed.all { it.isHexDigit() }) {
            return "#" + trimmed.uppercase()
        }
        if (trimmed.length == 3 && trimmed.all { it.isHexDigit() }) {
            val expanded = buildString {
                trimmed.forEach { ch ->
                    append(ch.uppercaseChar())
                    append(ch.uppercaseChar())
                }
            }
            return "#$expanded"
        }
        return normalizeHex(fallback, DEFAULT_ACCENT_HEX)
    }

    /** Relative luminance (0..1) so additive panels can prefer bright accents. */
    fun luminance(hex: String): Float {
        val normalized = normalizeHex(hex)
        val r = normalized.substring(1, 3).toInt(16) / 255f
        val g = normalized.substring(3, 5).toInt(16) / 255f
        val b = normalized.substring(5, 7).toInt(16) / 255f
        fun channel(v: Float): Float =
            if (v <= 0.03928f) v / 12.92f else ((v + 0.055f) / 1.055f).pow(2.4f)
        return 0.2126f * channel(r) + 0.7152f * channel(g) + 0.0722f * channel(b)
    }

    fun isHighContrast(hex: String, minLuminance: Float = 0.18f): Boolean =
        luminance(hex) >= minLuminance

    private fun Char.isHexDigit(): Boolean =
        this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'
}

// ── Programmable actions ────────────────────────────────────────────────────

/**
 * Sealed action model for a stream-deck key, rotary dial or macro step.
 * Every variant is serializable so complete profiles round-trip through JSON.
 */
@Serializable
sealed interface StreamDeckAction

/**
 * Dispatches one of the 24 Blood Aura protocol commands. [commandName] and
 * [parametersJson] mirror the wire envelope `{"name": ..., "parameters": ...}`.
 */
@Serializable
@SerialName("aura_command")
data class AuraCommandAction(
    val commandName: String,
    val parametersJson: String = "{}",
) : StreamDeckAction {
    /** Canonical protocol envelope JSON. */
    val envelopeJson: String
        get() = buildJsonObject {
            put("name", commandName.trim())
            val parsed = runCatching {
                Json.parseToJsonElement(parametersJson.trim().ifEmpty { "{}" })
            }.getOrNull() ?: JsonObject(emptyMap())
            put("parameters", parsed)
        }.toString()

    /** Decodes into the exact core-xr protocol command type, or null if malformed/unknown. */
    fun decodeProtocolCommand(): AuraCommand? = AuraProtocolCodec.decodeOrNull(envelopeJson)

    companion object {
        /** Builds a deck action from any strongly-typed protocol command. */
        fun fromCommand(command: AuraCommand): AuraCommandAction =
            AuraCommandAction(
                commandName = command.name,
                parametersJson = AuraProtocolCodec.parametersOf(command).toString(),
            )

        fun fromEnvelope(envelopeJson: String): AuraCommandAction? {
            val command = AuraProtocolCodec.decodeOrNull(envelopeJson) ?: return null
            return fromCommand(command)
        }
    }
}

/** Executes [steps] in order as one programmable macro. */
@Serializable
@SerialName("multi_step_macro")
data class MultiStepMacroAction(
    val steps: List<StreamDeckAction>,
    val stepDelayMs: Long = 120L,
) : StreamDeckAction {
    val delayMs: Long get() = stepDelayMs
}

/** Pushes a nested folder (sub-page) onto the navigation stack. */
@Serializable
@SerialName("open_folder")
data class OpenFolderAction(
    val folderId: String,
    val title: String = "",
) : StreamDeckAction {
    val targetPageId: String get() = folderId
}

/** Pops the current folder off the navigation stack. */
@Serializable
@SerialName("navigate_back")
data object NavigateBackAction : StreamDeckAction

/** Toggles a named boolean state and updates the key's active highlight. */
@Serializable
@SerialName("toggle_state")
data class ToggleStateAction(
    val stateKey: String,
    val onLabel: String = "ON",
    val offLabel: String = "OFF",
    val startActive: Boolean = false,
) : StreamDeckAction

/** Steps a rotary dial value up by [step], clamped to [minValue]..[maxValue]. */
@Serializable
@SerialName("rotary_adjust")
data class RotaryAdjustAction(
    val dial: StreamDeckDial = StreamDeckDial.VOLUME,
    val step: Int = dial.step,
    val minValue: Int = dial.minValue,
    val maxValue: Int = dial.maxValue,
) : StreamDeckAction {
    val control: StreamDeckDial get() = dial
    val min: Int get() = minValue
    val max: Int get() = maxValue
}

/** Fires an HTTP webhook event (OBS scene switch, squad ping, automation, etc.). */
@Serializable
@SerialName("webhook")
data class WebhookAction(
    val url: String,
    val method: String = "POST",
    val bodyJson: String = "{}",
) : StreamDeckAction {
    val body: String get() = bodyJson
}

/** Emits a keyboard shortcut chord, e.g. `CTRL+SHIFT+M` or `F9`. */
@Serializable
@SerialName("keystroke_chord")
data class KeystrokeChordAction(
    val keys: List<String> = emptyList(),
    val modifiers: List<String> = emptyList(),
    val holdMs: Long = 40L,
) : StreamDeckAction {
    val chordLabel: String
        get() = (modifiers + keys)
            .map { it.trim().uppercase() }
            .filter { it.isNotEmpty() }
            .joinToString("+")

    companion object {
        private val MODIFIER_TOKENS = setOf(
            "CTRL", "CONTROL", "SHIFT", "ALT", "OPTION", "META", "CMD", "COMMAND", "WIN", "FN",
        )

        fun fromChord(chord: String, holdMs: Long = 40L): KeystrokeChordAction {
            val tokens = chord.split('+').map { it.trim() }.filter { it.isNotEmpty() }
            val modifiers = mutableListOf<String>()
            val keys = mutableListOf<String>()
            tokens.forEach { token ->
                val upper = token.uppercase()
                if (upper in MODIFIER_TOKENS) modifiers += upper else keys += upper
            }
            return KeystrokeChordAction(keys = keys, modifiers = modifiers, holdMs = holdMs)
        }
    }
}

// ── Keys, pages and profile ─────────────────────────────────────────────────

@Serializable
data class StreamDeckKey(
    val slotIndex: Int,
    val label: String = "",
    val iconGlyph: String = "•",
    val accentHex: String = StreamDeckColors.DEFAULT_ACCENT_HEX,
    val action: StreamDeckAction = NavigateBackAction,
    val activeState: Boolean = false,
    val cooldownMs: Long = 0L,
    val badgeText: String = "",
    /** Optional long-press action. When null, long-press re-dispatches the primary action. */
    val secondaryAction: StreamDeckAction? = null,
) {
    val longPressAction: StreamDeckAction? get() = secondaryAction

    val displayBadge: String
        get() = when {
            badgeText.isNotBlank() -> badgeText
            action is ToggleStateAction -> if (activeState) action.onLabel else action.offLabel
            else -> ""
        }

    val accentArgb: Long
        get() = 0xFF000000L or StreamDeckColors.normalizeHex(accentHex).removePrefix("#").toLong(16)

    fun normalized(): StreamDeckKey = copy(
        label = label.trim(),
        iconGlyph = iconGlyph.trim().ifEmpty { "•" },
        accentHex = StreamDeckColors.normalizeHex(accentHex),
        action = action.normalized(),
        cooldownMs = cooldownMs.coerceAtLeast(0L),
        badgeText = badgeText.trim(),
        secondaryAction = secondaryAction?.normalized(),
    )
}

/** Normalizes every action variant: trims text, uppercases methods, filters empty tokens. */
fun StreamDeckAction.normalized(): StreamDeckAction = when (this) {
    is AuraCommandAction -> copy(
        commandName = commandName.trim(),
        parametersJson = parametersJson.trim().ifEmpty { "{}" },
    )
    is MultiStepMacroAction -> copy(
        steps = steps.map { it.normalized() },
        stepDelayMs = stepDelayMs.coerceAtLeast(0L),
    )
    is OpenFolderAction -> copy(
        folderId = folderId.trim(),
        title = title.trim(),
    )
    NavigateBackAction -> this
    is ToggleStateAction -> copy(
        stateKey = stateKey.trim(),
        onLabel = onLabel.trim().ifEmpty { "ON" },
        offLabel = offLabel.trim().ifEmpty { "OFF" },
    )
    is RotaryAdjustAction -> {
        val lo = minOf(minValue, maxValue)
        val hi = maxOf(minValue, maxValue)
        copy(
            dial = dial,
            step = step.coerceAtLeast(1),
            minValue = lo.coerceIn(dial.minValue, dial.maxValue),
            maxValue = hi.coerceIn(dial.minValue, dial.maxValue),
        )
    }
    is WebhookAction -> copy(
        url = url.trim(),
        method = method.trim().uppercase().ifEmpty { "POST" },
        bodyJson = bodyJson.trim().ifEmpty { "{}" },
    )
    is KeystrokeChordAction -> copy(
        keys = keys.map { it.trim().uppercase() }.filter { it.isNotEmpty() },
        modifiers = modifiers.map { it.trim().uppercase() }.filter { it.isNotEmpty() },
        holdMs = holdMs.coerceAtLeast(0L),
    )
}

/**
 * A flagship page or nested folder. [folders] may nest recursively to any
 * depth; each folder is itself a [StreamDeckPage] with its own keys.
 */
@Serializable
data class StreamDeckPage(
    val id: String,
    val title: String = "",
    val subtitle: String = "",
    val accentHex: String = StreamDeckColors.CYAN,
    val keys: List<StreamDeckKey> = emptyList(),
    val folders: List<StreamDeckPage> = emptyList(),
) {
    val isFolder: Boolean get() = folders.isNotEmpty()

    fun keyAt(slotIndex: Int): StreamDeckKey? = keys.firstOrNull { it.slotIndex == slotIndex }

    fun visibleKeys(grid: StreamDeckGrid): List<StreamDeckKey> =
        keys.filter { it.slotIndex in 0 until grid.keyCount }.sortedBy { it.slotIndex }

    fun normalized(): StreamDeckPage = copy(
        id = id.trim(),
        title = title.trim(),
        subtitle = subtitle.trim(),
        accentHex = StreamDeckColors.normalizeHex(accentHex),
        keys = keys.map { it.normalized() }.sortedBy { it.slotIndex },
        folders = folders.map { it.normalized() },
    )
}

/** One serialized rotary dial setting inside a profile. */
@Serializable
data class StreamDeckDialSetting(
    val dial: StreamDeckDial,
    val value: Int = dial.defaultValue,
)

@Serializable
data class StreamDeckProfile(
    val id: String = "default",
    val name: String = "Aura Spatial Stream Deck",
    val grid: StreamDeckGrid = StreamDeckGrid.CLASSIC_3X5,
    val pages: List<StreamDeckPage> = defaultStreamDeckPages(),
    val dialSettings: List<StreamDeckDialSetting> = defaultDialSettings(),
    val toggleStates: Map<String, Boolean> = emptyMap(),
    val hapticsEnabled: Boolean = true,
) {
    val dialValues: Map<StreamDeckDial, Int>
        get() = buildDialValueMap(dialSettings)

    fun dialValue(dial: StreamDeckDial): Int = dialValueMap()[dial] ?: dial.defaultValue

    fun dialValueMap(): Map<StreamDeckDial, Int> {
        val result = LinkedHashMap<StreamDeckDial, Int>()
        StreamDeckDial.entries.forEach { dial ->
            val setting = dialSettings.lastOrNull { it.dial == dial }
            result[dial] = dial.clamp(setting?.value ?: dial.defaultValue)
        }
        return result
    }

    fun findPage(pageId: String?): StreamDeckPage? {
        val key = pageId?.trim() ?: return null
        if (key.isEmpty()) return null
        fun search(page: StreamDeckPage): StreamDeckPage? {
            if (page.id == key) return page
            for (folder in page.folders) {
                search(folder)?.let { return it }
            }
            return null
        }
        for (page in pages) {
            search(page)?.let { return it }
        }
        // Case-insensitive fallback.
        fun searchLoose(page: StreamDeckPage): StreamDeckPage? {
            if (page.id.equals(key, ignoreCase = true)) return page
            for (folder in page.folders) {
                searchLoose(folder)?.let { return it }
            }
            return null
        }
        for (page in pages) {
            searchLoose(page)?.let { return it }
        }
        return null
    }

    /** Returns the sibling list that contains [pageId] (root pages or parent's folders). */
    fun siblingsOf(pageId: String?): List<StreamDeckPage> {
        val key = pageId?.trim() ?: return emptyList()
        if (pages.any { it.id == key }) return pages
        fun findChildren(parent: StreamDeckPage): List<StreamDeckPage>? {
            if (parent.folders.any { it.id == key }) return parent.folders
            for (child in parent.folders) {
                findChildren(child)?.let { return it }
            }
            return null
        }
        for (page in pages) {
            findChildren(page)?.let { return it }
        }
        return emptyList()
    }

    fun allPageIds(): Set<String> {
        val ids = LinkedHashSet<String>()
        fun collect(page: StreamDeckPage) {
            ids += page.id
            page.folders.forEach { collect(it) }
        }
        pages.forEach { collect(it) }
        return ids
    }

    fun normalized(): StreamDeckProfile {
        val cleanPages = pages.map { it.normalized() }.ifEmpty { defaultStreamDeckPages() }
        val values = dialValueMap()
        return copy(
            id = id.trim().ifEmpty { "default" },
            name = name.trim().ifEmpty { "Aura Spatial Stream Deck" },
            pages = cleanPages,
            dialSettings = StreamDeckDial.entries.map { dial ->
                StreamDeckDialSetting(dial = dial, value = dial.clamp(values[dial] ?: dial.defaultValue))
            },
            toggleStates = toggleStates.entries
                .filter { it.key.isNotBlank() }
                .associate { it.key.trim() to it.value },
        )
    }

    fun validate(): List<String> = StreamDeckProfileCodec.validate(this)

    companion object {
        const val SCHEMA_VERSION: Int = 1

        val DEFAULT: StreamDeckProfile = StreamDeckProfile()

        fun default(): StreamDeckProfile = DEFAULT

        fun builtInPages(): List<StreamDeckPage> = defaultStreamDeckPages()
    }
}

private fun buildDialValueMap(settings: List<StreamDeckDialSetting>): Map<StreamDeckDial, Int> {
    val result = LinkedHashMap<StreamDeckDial, Int>()
    StreamDeckDial.entries.forEach { dial ->
        val setting = settings.lastOrNull { it.dial == dial }
        result[dial] = dial.clamp(setting?.value ?: dial.defaultValue)
    }
    return result
}

fun defaultDialSettings(): List<StreamDeckDialSetting> =
    StreamDeckDial.entries.map { StreamDeckDialSetting(dial = it, value = it.defaultValue) }

/** Stable IDs of the built-in flagship pages and nested folders. */
object StreamDeckPageIds {
    const val GAMER_COCKPIT: String = "gamer-cockpit"
    const val STREAMER_STUDIO: String = "streamer-studio"
    const val AURA_QUICK_OS: String = "aura-quick-os"

    const val GAMER_CALIBRATION: String = "gamer-calibration"
    const val GAMER_ADVANCED: String = "gamer-advanced"
    const val STREAMER_TOOLS: String = "streamer-tools"
}

// ── Profile JSON codec + validation ─────────────────────────────────────────

sealed interface StreamDeckProfileImportResult {
    data class Success(val profile: StreamDeckProfile) : StreamDeckProfileImportResult
    data class Failure(val errors: List<String>) : StreamDeckProfileImportResult
}

/** JSON export/import plus structural validation for [StreamDeckProfile]. */
object StreamDeckProfileCodec {
    val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
        isLenient = true
        coerceInputValues = true
    }

    val pretty: Json = Json(from = json) {
        prettyPrint = true
    }

    fun encode(profile: StreamDeckProfile, prettyPrint: Boolean = false): String =
        (if (prettyPrint) pretty else json).encodeToString(StreamDeckProfile.serializer(), profile.normalized())

    fun decode(raw: String): StreamDeckProfile? = runCatching {
        val text = raw.trim()
        if (text.isEmpty()) return null
        json.decodeFromString(StreamDeckProfile.serializer(), text)
    }.getOrNull()

    fun validateJson(raw: String): List<String> {
        val decoded = decode(raw) ?: return listOf("Invalid stream deck profile JSON")
        return validate(decoded)
    }

    fun validate(profile: StreamDeckProfile): List<String> {
        val errors = mutableListOf<String>()
        if (profile.id.isBlank()) errors += "Profile id must not be blank"
        if (profile.name.isBlank()) errors += "Profile name must not be blank"
        if (profile.pages.isEmpty()) errors += "Profile must contain at least one page"

        val allIds = mutableSetOf<String>()
        val duplicates = mutableSetOf<String>()
        fun collectIds(page: StreamDeckPage) {
            if (page.id.isBlank()) {
                errors += "Page id must not be blank"
                return
            }
            if (!allIds.add(page.id)) duplicates += page.id
            page.folders.forEach { collectIds(it) }
        }
        profile.pages.forEach { collectIds(it) }
        duplicates.forEach { errors += "Duplicate page id '$it'" }

        val dialSeen = mutableSetOf<StreamDeckDial>()
        profile.dialSettings.forEach { setting ->
            if (!dialSeen.add(setting.dial)) {
                errors += "Duplicate dial setting '${setting.dial.wire}'"
            }
            if (setting.value !in setting.dial.minValue..setting.dial.maxValue) {
                errors += "Dial '${setting.dial.wire}' value ${setting.value} out of range " +
                    "${setting.dial.minValue}..${setting.dial.maxValue}"
            }
        }

        fun validateAction(action: StreamDeckAction, path: String, depth: Int) {
            if (depth > MAX_MACRO_DEPTH) {
                errors += "$path: macro nesting exceeds $MAX_MACRO_DEPTH levels"
                return
            }
            when (action) {
                is AuraCommandAction -> {
                    if (action.commandName.isBlank()) errors += "$path: commandName must not be blank"
                    val rawParams = action.parametersJson.trim().ifEmpty { "{}" }
                    val parsed = runCatching { Json.parseToJsonElement(rawParams) }.getOrNull()
                    if (parsed !is JsonObject) {
                        errors += "$path: parametersJson must be a JSON object"
                    }
                }
                is MultiStepMacroAction -> {
                    if (action.steps.isEmpty()) errors += "$path: macro must contain at least one step"
                    if (action.stepDelayMs < 0L) errors += "$path: stepDelayMs must be >= 0"
                    if (action.steps.size > MAX_MACRO_STEPS) {
                        errors += "$path: macro has more than $MAX_MACRO_STEPS steps"
                    }
                    action.steps.forEachIndexed { index, step ->
                        validateAction(step, "$path.steps[$index]", depth + 1)
                    }
                }
                is OpenFolderAction -> {
                    if (action.folderId.isBlank()) {
                        errors += "$path: folderId must not be blank"
                    } else if (action.folderId.trim() !in allIds) {
                        errors += "$path: unknown folder '${action.folderId}'"
                    }
                }
                NavigateBackAction -> Unit
                is ToggleStateAction -> {
                    if (action.stateKey.isBlank()) errors += "$path: stateKey must not be blank"
                }
                is RotaryAdjustAction -> {
                    if (action.step <= 0) errors += "$path: rotary step must be > 0"
                    if (action.minValue > action.maxValue) errors += "$path: rotary minValue > maxValue"
                }
                is WebhookAction -> {
                    val url = action.url.trim()
                    if (!url.startsWith("https://") && !url.startsWith("http://")) {
                        errors += "$path: webhook url must start with http:// or https://"
                    } else {
                        val host = url.substringAfter("://").substringBefore('/').substringBefore('?')
                        if (host.isBlank()) errors += "$path: webhook url requires a host"
                    }
                    if (action.method.trim().uppercase() !in WEBHOOK_METHODS) {
                        errors += "$path: unsupported webhook method '${action.method}'"
                    }
                    if (action.bodyJson.isNotBlank()) {
                        val body = runCatching { Json.parseToJsonElement(action.bodyJson.trim()) }.getOrNull()
                        if (body == null) errors += "$path: webhook bodyJson is not valid JSON"
                    }
                }
                is KeystrokeChordAction -> {
                    if (action.keys.isEmpty()) errors += "$path: keystroke chord requires at least one key"
                    if (action.keys.any { it.isBlank() }) errors += "$path: chord keys must not be blank"
                    if (action.modifiers.any { it.isBlank() }) errors += "$path: chord modifiers must not be blank"
                    if (action.holdMs < 0L) errors += "$path: chord holdMs must be >= 0"
                }
            }
        }

        fun validatePage(page: StreamDeckPage) {
            val path = "page '${page.id}'"
            val seenSlots = mutableSetOf<Int>()
            page.keys.forEach { key ->
                val keyPath = "$path key ${key.slotIndex}"
                if (key.slotIndex !in 0 until StreamDeckGrid.MAX_KEY_SLOTS) {
                    errors += "$keyPath: slotIndex out of range 0..${StreamDeckGrid.MAX_KEY_SLOTS - 1}"
                }
                if (!seenSlots.add(key.slotIndex)) {
                    errors += "$path: duplicate slotIndex ${key.slotIndex}"
                }
                if (key.cooldownMs < 0L) errors += "$keyPath: cooldownMs must be >= 0"
                validateAction(key.action, "$keyPath action", 0)
                key.secondaryAction?.let { validateAction(it, "$keyPath secondaryAction", 0) }
            }
            page.folders.forEach { validatePage(it) }
        }
        profile.pages.forEach { validatePage(it) }
        return errors
    }

    private val WEBHOOK_METHODS = setOf("GET", "POST", "PUT", "PATCH", "DELETE")

    const val MAX_MACRO_DEPTH: Int = 8
    const val MAX_MACRO_STEPS: Int = 64
}

// ── Built-in flagship pages ─────────────────────────────────────────────────

fun defaultStreamDeckPages(): List<StreamDeckPage> = listOf(
    gamerCockpitPage(),
    streamerStudioPage(),
    auraQuickOsPage(),
)

private fun aura(cmd: AuraCommand): AuraCommandAction = AuraCommandAction.fromCommand(cmd)

private fun gamerCockpitPage(): StreamDeckPage {
    val calibration = StreamDeckPage(
        id = StreamDeckPageIds.GAMER_CALIBRATION,
        title = "Calibration",
        subtitle = "Crosshair, mic and gain trim",
        accentHex = StreamDeckColors.CYAN,
        keys = listOf(
            StreamDeckKey(
                slotIndex = 0,
                label = "Recenter Crosshair",
                iconGlyph = "◎",
                accentHex = StreamDeckColors.GREEN,
                action = aura(GamingProfileCommand(crosshairHud = true)),
                cooldownMs = 300L,
            ),
            StreamDeckKey(
                slotIndex = 1,
                label = "Mic Gain +",
                iconGlyph = "🎙",
                accentHex = StreamDeckColors.CRIMSON,
                action = RotaryAdjustAction(dial = StreamDeckDial.MIC),
                cooldownMs = 120L,
            ),
            StreamDeckKey(
                slotIndex = 2,
                label = "Volume Nudge",
                iconGlyph = "🔊",
                accentHex = StreamDeckColors.CYAN,
                action = RotaryAdjustAction(dial = StreamDeckDial.VOLUME),
                cooldownMs = 120L,
            ),
            StreamDeckKey(
                slotIndex = 3,
                label = "Advanced Trim",
                iconGlyph = "⚙",
                accentHex = StreamDeckColors.VIOLET,
                action = OpenFolderAction(StreamDeckPageIds.GAMER_ADVANCED, "Advanced Trim"),
            ),
            StreamDeckKey(
                slotIndex = 4,
                label = "Back",
                iconGlyph = "↩",
                accentHex = StreamDeckColors.AMBER,
                action = NavigateBackAction,
                cooldownMs = 200L,
            ),
        ),
        folders = listOf(
            StreamDeckPage(
                id = StreamDeckPageIds.GAMER_ADVANCED,
                title = "Advanced Trim",
                subtitle = "Low-latency and audio tuning",
                accentHex = StreamDeckColors.AMBER,
                keys = listOf(
                    StreamDeckKey(
                        slotIndex = 0,
                        label = "Low Latency On",
                        iconGlyph = "⚡",
                        accentHex = StreamDeckColors.AMBER,
                        action = aura(GamingProfileCommand(lowLatencyMode = true)),
                    ),
                    StreamDeckKey(
                        slotIndex = 1,
                        label = "Low Latency Off",
                        iconGlyph = "🐢",
                        accentHex = StreamDeckColors.CYAN,
                        action = aura(GamingProfileCommand(lowLatencyMode = false)),
                    ),
                    StreamDeckKey(
                        slotIndex = 2,
                        label = "Bose Spatial EQ",
                        iconGlyph = "🎧",
                        accentHex = StreamDeckColors.GREEN,
                        action = aura(AudioControlCommand(eqPreset = AudioEqPreset.BOSE_SPATIAL)),
                    ),
                    StreamDeckKey(
                        slotIndex = 3,
                        label = "Back",
                        iconGlyph = "↩",
                        accentHex = StreamDeckColors.AMBER,
                        action = NavigateBackAction,
                    ),
                ),
            ),
        ),
    )

    return StreamDeckPage(
        id = StreamDeckPageIds.GAMER_COCKPIT,
        title = "Gamer Cockpit",
        subtitle = "120Hz combat macros",
        accentHex = StreamDeckColors.CRIMSON,
        keys = listOf(
            StreamDeckKey(
                slotIndex = 0,
                label = "Clip 30s",
                iconGlyph = "⏺",
                accentHex = StreamDeckColors.CRIMSON,
                action = aura(CaptureSpatialMomentCommand(CaptureKind.CLIP_15S)),
                cooldownMs = 2_500L,
                badgeText = "30s",
            ),
            StreamDeckKey(
                slotIndex = 1,
                label = "Mic Mute",
                iconGlyph = "🎙",
                accentHex = StreamDeckColors.AMBER,
                action = ToggleStateAction(stateKey = "mic_muted", onLabel = "MUTED", offLabel = "LIVE"),
                cooldownMs = 300L,
                badgeText = "MUTE",
            ),
            StreamDeckKey(
                slotIndex = 2,
                label = "Crosshair Toggle",
                iconGlyph = "✛",
                accentHex = StreamDeckColors.GREEN,
                action = ToggleStateAction(stateKey = "crosshair", onLabel = "ON", offLabel = "OFF"),
                cooldownMs = 250L,
                badgeText = "AIM",
            ),
            StreamDeckKey(
                slotIndex = 3,
                label = "Dimming 5",
                iconGlyph = "◐",
                accentHex = StreamDeckColors.VIOLET,
                action = aura(SetElectrochromicDimmingCommand(level = 5)),
                cooldownMs = 400L,
            ),
            StreamDeckKey(
                slotIndex = 4,
                label = "120Hz Lock",
                iconGlyph = "⚡",
                accentHex = StreamDeckColors.CYAN,
                action = aura(SetRefreshRateCommand(hz = 120)),
                cooldownMs = 500L,
                badgeText = "120",
            ),
            StreamDeckKey(
                slotIndex = 5,
                label = "Bose Footsteps",
                iconGlyph = "🎧",
                accentHex = StreamDeckColors.GREEN,
                action = aura(AudioControlCommand(eqPreset = AudioEqPreset.GAMING_FOOTSTEPS)),
                cooldownMs = 400L,
            ),
            StreamDeckKey(
                slotIndex = 6,
                label = "FPS HUD",
                iconGlyph = "📊",
                accentHex = StreamDeckColors.AMBER,
                action = ToggleStateAction(stateKey = "fps_hud", onLabel = "SHOWN", offLabel = "HIDDEN"),
                cooldownMs = 250L,
                badgeText = "FPS",
            ),
            StreamDeckKey(
                slotIndex = 7,
                label = "Pause TrackIR",
                iconGlyph = "🎯",
                accentHex = StreamDeckColors.CYAN,
                action = KeystrokeChordAction(keys = listOf("F9")),
                cooldownMs = 250L,
                badgeText = "F9",
            ),
            StreamDeckKey(
                slotIndex = 8,
                label = "Discord Squad",
                iconGlyph = "🎧",
                accentHex = StreamDeckColors.VIOLET,
                action = ToggleStateAction(stateKey = "discord_overlay", onLabel = "OPEN", offLabel = "HIDDEN"),
                cooldownMs = 300L,
                badgeText = "SQUAD",
            ),
            StreamDeckKey(
                slotIndex = 9,
                label = "Walkthrough Guide",
                iconGlyph = "📖",
                accentHex = StreamDeckColors.AMBER,
                action = ToggleStateAction(stateKey = "walkthrough_guide", onLabel = "OPEN", offLabel = "HIDDEN"),
                cooldownMs = 300L,
                badgeText = "GUIDE",
            ),
            StreamDeckKey(
                slotIndex = 10,
                label = "Aim Training Macro",
                iconGlyph = "🎮",
                accentHex = StreamDeckColors.GREEN,
                action = MultiStepMacroAction(
                    steps = listOf(
                        aura(GamingProfileCommand(crosshairHud = true, fpsOverlay = true)),
                        aura(SetElectrochromicDimmingCommand(level = 4)),
                    ),
                    stepDelayMs = 80L,
                ),
                cooldownMs = 900L,
            ),
            StreamDeckKey(
                slotIndex = 11,
                label = "Squad Ping",
                iconGlyph = "📡",
                accentHex = StreamDeckColors.CYAN,
                action = WebhookAction(
                    url = "https://webhook.example/aura/squad-ping",
                    method = "POST",
                    bodyJson = """{"squad":"alpha","game":"aura-pulse"}""",
                ),
                cooldownMs = 1_500L,
            ),
            StreamDeckKey(
                slotIndex = 12,
                label = "Calibration Folder",
                iconGlyph = "🛠",
                accentHex = StreamDeckColors.VIOLET,
                action = OpenFolderAction(StreamDeckPageIds.GAMER_CALIBRATION, "Calibration"),
                badgeText = "FOLDER",
            ),
            StreamDeckKey(
                slotIndex = 13,
                label = "Cinema Escape",
                iconGlyph = "🎬",
                accentHex = StreamDeckColors.CRIMSON,
                action = MultiStepMacroAction(
                    steps = listOf(
                        aura(SwitchModeCommand(AuraMode.IMAX_CINEMA)),
                        aura(SetRefreshRateCommand(hz = 90)),
                        aura(SetElectrochromicDimmingCommand(level = 5)),
                    ),
                    stepDelayMs = 100L,
                ),
                cooldownMs = 1_200L,
            ),
            StreamDeckKey(
                slotIndex = 14,
                label = "Back",
                iconGlyph = "↩",
                accentHex = StreamDeckColors.AMBER,
                action = NavigateBackAction,
                cooldownMs = 200L,
            ),
        ),
        folders = listOf(calibration),
    )
}

private fun streamerStudioPage(): StreamDeckPage {
    val tools = StreamDeckPage(
        id = StreamDeckPageIds.STREAMER_TOOLS,
        title = "Stream Tools",
        subtitle = "Captions, glow and privacy",
        accentHex = StreamDeckColors.VIOLET,
        keys = listOf(
            StreamDeckKey(
                slotIndex = 0,
                label = "Toggle Subtitles",
                iconGlyph = "💬",
                accentHex = StreamDeckColors.CYAN,
                action = aura(MediaControlCommand(MediaAction.TOGGLE_SUBTITLES)),
            ),
            StreamDeckKey(
                slotIndex = 1,
                label = "Ambient Glow",
                iconGlyph = "✨",
                accentHex = StreamDeckColors.VIOLET,
                action = aura(MediaControlCommand(MediaAction.TOGGLE_AMBIENT_GLOW)),
            ),
            StreamDeckKey(
                slotIndex = 2,
                label = "Privacy Photo",
                iconGlyph = "📷",
                accentHex = StreamDeckColors.AMBER,
                action = aura(CaptureSpatialMomentCommand(CaptureKind.PHOTO)),
                cooldownMs = 1_000L,
            ),
            StreamDeckKey(
                slotIndex = 3,
                label = "Back",
                iconGlyph = "↩",
                accentHex = StreamDeckColors.AMBER,
                action = NavigateBackAction,
            ),
        ),
    )

    return StreamDeckPage(
        id = StreamDeckPageIds.STREAMER_STUDIO,
        title = "Streamer Studio",
        subtitle = "Broadcast control room",
        accentHex = StreamDeckColors.VIOLET,
        keys = listOf(
            StreamDeckKey(
                slotIndex = 0,
                label = "Scene Switch",
                iconGlyph = "🎬",
                accentHex = StreamDeckColors.VIOLET,
                action = WebhookAction(
                    url = "https://webhook.example/aura/stream/scene",
                    method = "POST",
                    bodyJson = """{"scene":"gameplay"}""",
                ),
                cooldownMs = 700L,
                badgeText = "OBS",
            ),
            StreamDeckKey(
                slotIndex = 1,
                label = "Start/Stop Rec",
                iconGlyph = "⏺",
                accentHex = StreamDeckColors.CRIMSON,
                action = ToggleStateAction(stateKey = "recording", onLabel = "REC", offLabel = "IDLE"),
                cooldownMs = 1_000L,
                badgeText = "REC",
            ),
            StreamDeckKey(
                slotIndex = 2,
                label = "BRB Privacy Blackout",
                iconGlyph = "🛑",
                accentHex = StreamDeckColors.CRIMSON,
                action = MultiStepMacroAction(
                    steps = listOf(
                        aura(SetElectrochromicDimmingCommand(level = 5)),
                        aura(AudioControlCommand(mute = true)),
                        aura(MutateXrSceneCommand(backdrop = XrBackdrop.MIDNIGHT_CINEMA)),
                    ),
                    stepDelayMs = 90L,
                ),
                cooldownMs = 1_200L,
                badgeText = "BRB",
            ),
            StreamDeckKey(
                slotIndex = 3,
                label = "Chat Pin",
                iconGlyph = "📌",
                accentHex = StreamDeckColors.CYAN,
                action = ToggleStateAction(stateKey = "chat_pinned", onLabel = "PINNED", offLabel = "UNPINNED"),
                cooldownMs = 400L,
                badgeText = "CHAT",
            ),
            StreamDeckKey(
                slotIndex = 4,
                label = "Voice Orb",
                iconGlyph = "🔮",
                accentHex = StreamDeckColors.VIOLET,
                action = aura(SetVoicePersonaCommand(voiceId = "amelia", spatialCaptions = true)),
                cooldownMs = 500L,
                badgeText = "VOICE",
            ),
            StreamDeckKey(
                slotIndex = 5,
                label = "Mic Monitor",
                iconGlyph = "🎚",
                accentHex = StreamDeckColors.GREEN,
                action = ToggleStateAction(stateKey = "mic_monitor", onLabel = "MONITOR", offLabel = "MUTED"),
                cooldownMs = 300L,
                badgeText = "MON",
            ),
            StreamDeckKey(
                slotIndex = 6,
                label = "Clip 15s",
                iconGlyph = "✂",
                accentHex = StreamDeckColors.AMBER,
                action = aura(CaptureSpatialMomentCommand(CaptureKind.CLIP_15S)),
                cooldownMs = 1_500L,
                badgeText = "15s",
            ),
            StreamDeckKey(
                slotIndex = 7,
                label = "Save Stream Snapshot",
                iconGlyph = "💾",
                accentHex = StreamDeckColors.CYAN,
                action = aura(SaveWorkspaceSnapshotCommand("stream-setup")),
                cooldownMs = 800L,
                badgeText = "SAVE",
            ),
            StreamDeckKey(
                slotIndex = 8,
                label = "Load Stream Snapshot",
                iconGlyph = "📂",
                accentHex = StreamDeckColors.CYAN,
                action = aura(LoadWorkspaceSnapshotCommand("stream-setup")),
                cooldownMs = 800L,
                badgeText = "LOAD",
            ),
            StreamDeckKey(
                slotIndex = 9,
                label = "Toggle Subtitles",
                iconGlyph = "💬",
                accentHex = StreamDeckColors.GREEN,
                action = aura(MediaControlCommand(MediaAction.TOGGLE_SUBTITLES)),
            ),
            StreamDeckKey(
                slotIndex = 10,
                label = "Spotlight Chord",
                iconGlyph = "✨",
                accentHex = StreamDeckColors.AMBER,
                action = KeystrokeChordAction(modifiers = listOf("CTRL", "ALT"), keys = listOf("S")),
                cooldownMs = 250L,
                badgeText = "HOTKEY",
            ),
            StreamDeckKey(
                slotIndex = 11,
                label = "Stream Tools",
                iconGlyph = "🛠",
                accentHex = StreamDeckColors.VIOLET,
                action = OpenFolderAction(StreamDeckPageIds.STREAMER_TOOLS, "Stream Tools"),
                badgeText = "FOLDER",
            ),
            StreamDeckKey(
                slotIndex = 12,
                label = "Privacy Photo",
                iconGlyph = "📷",
                accentHex = StreamDeckColors.AMBER,
                action = aura(CaptureSpatialMomentCommand(CaptureKind.PHOTO)),
                cooldownMs = 1_000L,
            ),
            StreamDeckKey(
                slotIndex = 13,
                label = "End Stream Macro",
                iconGlyph = "🏁",
                accentHex = StreamDeckColors.GREEN,
                action = MultiStepMacroAction(
                    steps = listOf(
                        aura(SetElectrochromicDimmingCommand(level = 2)),
                        aura(AudioControlCommand(mute = false)),
                    ),
                    stepDelayMs = 80L,
                ),
                cooldownMs = 1_000L,
            ),
            StreamDeckKey(
                slotIndex = 14,
                label = "Back",
                iconGlyph = "↩",
                accentHex = StreamDeckColors.AMBER,
                action = NavigateBackAction,
            ),
        ),
        folders = listOf(tools),
    )
}

private fun auraQuickOsPage(): StreamDeckPage = StreamDeckPage(
    id = StreamDeckPageIds.AURA_QUICK_OS,
    title = "Aura Quick OS",
    subtitle = "Instant system actions",
    accentHex = StreamDeckColors.CYAN,
    keys = listOf(
        StreamDeckKey(
            slotIndex = 0,
            label = "Recenter",
            iconGlyph = "◎",
            accentHex = StreamDeckColors.CYAN,
            action = aura(RecenterSpaceCommand(includePinned = false)),
            cooldownMs = 400L,
            badgeText = "HOME",
        ),
        StreamDeckKey(
            slotIndex = 1,
            label = "Command Center",
            iconGlyph = "🧭",
            accentHex = StreamDeckColors.CYAN,
            action = aura(SwitchModeCommand(AuraMode.COMMAND_CENTER)),
            cooldownMs = 450L,
        ),
        StreamDeckKey(
            slotIndex = 2,
            label = "IMAX Cinema",
            iconGlyph = "🎬",
            accentHex = StreamDeckColors.CRIMSON,
            action = aura(SwitchModeCommand(AuraMode.IMAX_CINEMA)),
            cooldownMs = 450L,
        ),
        StreamDeckKey(
            slotIndex = 3,
            label = "Hyper Gaming",
            iconGlyph = "⚡",
            accentHex = StreamDeckColors.GREEN,
            action = aura(SwitchModeCommand(AuraMode.HYPER_GAMING)),
            cooldownMs = 450L,
        ),
        StreamDeckKey(
            slotIndex = 4,
            label = "Focus Pod",
            iconGlyph = "🎯",
            accentHex = StreamDeckColors.VIOLET,
            action = aura(SwitchModeCommand(AuraMode.FOCUS_POD)),
            cooldownMs = 450L,
        ),
        StreamDeckKey(
            slotIndex = 5,
            label = "Spatial Sandbox",
            iconGlyph = "🎉",
            accentHex = StreamDeckColors.AMBER,
            action = aura(SwitchModeCommand(AuraMode.SPATIAL_PARTY)),
            cooldownMs = 450L,
        ),
        StreamDeckKey(
            slotIndex = 6,
            label = "Summon Voice",
            iconGlyph = "🔮",
            accentHex = StreamDeckColors.VIOLET,
            action = MultiStepMacroAction(
                steps = listOf(
                    aura(SetVoicePersonaCommand(voiceId = "amelia", spatialCaptions = true)),
                    aura(ToggleHandRaysCommand(raysVisible = true)),
                ),
                stepDelayMs = 70L,
            ),
            cooldownMs = 600L,
            badgeText = "AURA",
        ),
        StreamDeckKey(
            slotIndex = 7,
            label = "Clear All",
            iconGlyph = "🧹",
            accentHex = StreamDeckColors.CRIMSON,
            action = aura(CloseAppCommand(closeAll = true)),
            cooldownMs = 800L,
            badgeText = "CLOSE",
        ),
        StreamDeckKey(
            slotIndex = 8,
            label = "Recenter Pinned",
            iconGlyph = "📌",
            accentHex = StreamDeckColors.CYAN,
            action = aura(RecenterSpaceCommand(includePinned = true)),
            cooldownMs = 400L,
        ),
        StreamDeckKey(
            slotIndex = 9,
            label = "90Hz Balance",
            iconGlyph = "🔋",
            accentHex = StreamDeckColors.GREEN,
            action = aura(SetRefreshRateCommand(hz = 90)),
            cooldownMs = 500L,
        ),
        StreamDeckKey(
            slotIndex = 10,
            label = "72Hz Saver",
            iconGlyph = "🌿",
            accentHex = StreamDeckColors.GREEN,
            action = aura(SetRefreshRateCommand(hz = 72)),
            cooldownMs = 500L,
        ),
        StreamDeckKey(
            slotIndex = 11,
            label = "Launch Aura Pulse",
            iconGlyph = "🩸",
            accentHex = StreamDeckColors.CRIMSON,
            action = aura(LaunchBloodXrWorldCommand(worldId = "aura-pulse", immersive = true)),
            cooldownMs = 1_200L,
        ),
        StreamDeckKey(
            slotIndex = 12,
            label = "Neon Arcade Theme",
            iconGlyph = "🎨",
            accentHex = StreamDeckColors.VIOLET,
            action = aura(CustomizeThemeCommand(preset = ThemePresetId.NEON_ARCADE)),
            cooldownMs = 400L,
        ),
        StreamDeckKey(
            slotIndex = 13,
            label = "Back",
            iconGlyph = "↩",
            accentHex = StreamDeckColors.AMBER,
            action = NavigateBackAction,
            cooldownMs = 200L,
        ),
        StreamDeckKey(
            slotIndex = 14,
            label = "List Windows",
            iconGlyph = "🗂",
            accentHex = StreamDeckColors.CYAN,
            action = AuraCommandAction("list_open_windows"),
            cooldownMs = 250L,
        ),
    ),
)

// ── 3D spatial geometry + hit testing ───────────────────────────────────────

/** Axis-aligned local-space rectangle on the deck's z=0 plane. */
data class StreamDeckKeyBounds(
    val slotIndex: Int = -1,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val dial: StreamDeckDial? = null,
) {
    val centerX: Float get() = (left + right) / 2f
    val centerY: Float get() = (top + bottom) / 2f
    val width: Float get() = right - left
    val height: Float get() = top - bottom

    fun contains(localX: Float, localY: Float): Boolean =
        localX in left..right && localY in bottom..top
}

/**
 * Deterministic local-space layout for all grid sizes.
 *
 * Coordinates are in meters: +X right, +Y up, +Z toward the user. The key
 * plane sits at z=0; a finger hovers at positive Z and pokes through into
 * negative Z. Rotary dials form a vertical strip on the right for
 * [StreamDeckGrid.DIALS_PLUS_2X4].
 */
object StreamDeckGeometry {
    const val KEY_WIDTH_METERS: Float = 0.09f
    const val KEY_HEIGHT_METERS: Float = 0.09f
    const val KEY_GAP_METERS: Float = 0.012f
    const val DIAL_WIDTH_METERS: Float = 0.06f

    const val HOVER_MIN_Z_METERS: Float = -0.010f
    const val HOVER_MAX_Z_METERS: Float = 0.25f

    /** Finger must penetrate past this plane to count as a press. */
    const val PRESS_THROUGH_Z_METERS: Float = -0.010f

    /** After a press the finger must retract at least this far to re-arm. */
    const val PRESS_RELEASE_Z_METERS: Float = 0.025f

    /** Radians of pinch-twist per rotary step. */
    const val TWIST_RADIANS_PER_STEP: Float = 0.25f

    fun keysPanelWidth(grid: StreamDeckGrid): Float =
        grid.columns * KEY_WIDTH_METERS + (grid.columns - 1).coerceAtLeast(0) * KEY_GAP_METERS

    fun keysPanelHeight(grid: StreamDeckGrid): Float =
        grid.rows * KEY_HEIGHT_METERS + (grid.rows - 1).coerceAtLeast(0) * KEY_GAP_METERS

    fun dialsPanelHeight(grid: StreamDeckGrid): Float =
        if (grid.dialCount > 0) {
            grid.dialCount * KEY_HEIGHT_METERS + (grid.dialCount - 1) * KEY_GAP_METERS
        } else {
            0f
        }

    fun contentWidth(grid: StreamDeckGrid): Float =
        keysPanelWidth(grid) + if (grid.dialCount > 0) KEY_GAP_METERS + DIAL_WIDTH_METERS else 0f

    fun contentHeight(grid: StreamDeckGrid): Float =
        maxOf(keysPanelHeight(grid), dialsPanelHeight(grid))

    fun keysLeft(grid: StreamDeckGrid): Float = -contentWidth(grid) / 2f

    fun dialsLeft(grid: StreamDeckGrid): Float =
        keysLeft(grid) + keysPanelWidth(grid) + KEY_GAP_METERS

    fun keysTop(grid: StreamDeckGrid): Float = contentHeight(grid) / 2f

    fun dialsTop(grid: StreamDeckGrid): Float = contentHeight(grid) / 2f

    fun slotBounds(grid: StreamDeckGrid, slotIndex: Int): StreamDeckKeyBounds? {
        if (slotIndex !in 0 until grid.keyCount) return null
        val col = slotIndex % grid.columns
        val row = slotIndex / grid.columns
        val left = keysLeft(grid) + col * (KEY_WIDTH_METERS + KEY_GAP_METERS)
        val top = keysTop(grid) - row * (KEY_HEIGHT_METERS + KEY_GAP_METERS)
        return StreamDeckKeyBounds(
            slotIndex = slotIndex,
            left = left,
            top = top,
            right = left + KEY_WIDTH_METERS,
            bottom = top - KEY_HEIGHT_METERS,
        )
    }

    fun dialBounds(grid: StreamDeckGrid, dial: StreamDeckDial): StreamDeckKeyBounds? {
        if (!grid.hasDials) return null
        val index = dial.ordinal
        if (index >= grid.dialCount) return null
        val left = dialsLeft(grid)
        val top = dialsTop(grid) - index * (KEY_HEIGHT_METERS + KEY_GAP_METERS)
        return StreamDeckKeyBounds(
            slotIndex = grid.keyCount + index,
            left = left,
            top = top,
            right = left + DIAL_WIDTH_METERS,
            bottom = top - KEY_HEIGHT_METERS,
            dial = dial,
        )
    }

    fun slotAt(grid: StreamDeckGrid, localX: Float, localY: Float): Int? {
        if (!localX.isFinite() || !localY.isFinite()) return null
        for (slot in 0 until grid.keyCount) {
            val bounds = slotBounds(grid, slot) ?: continue
            if (bounds.contains(localX, localY)) return slot
        }
        return null
    }

    fun dialAt(grid: StreamDeckGrid, localX: Float, localY: Float): StreamDeckDial? {
        if (!localX.isFinite() || !localY.isFinite()) return null
        if (!grid.hasDials) return null
        for (dial in grid.supportedDials) {
            val bounds = dialBounds(grid, dial) ?: continue
            if (bounds.contains(localX, localY)) return dial
        }
        return null
    }
}

// ── Action events + state ───────────────────────────────────────────────────

/**
 * One resolved leaf action emitted by the stream deck dispatcher. Macro steps
 * are flattened in execution order; [macroStepIndex]/[macroStepCount] identify
 * their position inside the top-level macro.
 */
data class StreamDeckActionEvent(
    val slotIndex: Int = -1,
    val keyLabel: String = "",
    val action: StreamDeckAction,
    val secondary: Boolean = false,
    val timestampMs: Long = 0L,
    val pageId: String = "",
    val command: AuraCommand? = null,
    val macroStepIndex: Int = 0,
    val macroStepCount: Int = 1,
    val macroDepth: Int = 0,
    val stepDelayMs: Long = 0L,
    val stateKey: String? = null,
    val stateActive: Boolean? = null,
    val dial: StreamDeckDial? = null,
    val dialValue: Int? = null,
    val dialDelta: Int = 0,
    val dialDeltaSteps: Int = 0,
    val folderId: String? = null,
    val targetPageId: String? = null,
    val navigationChanged: Boolean = false,
    val webhookUrl: String? = null,
    val webhookMethod: String? = null,
    val webhookBodyJson: String? = null,
    val chordLabel: String? = null,
    val keystrokeKeys: List<String> = emptyList(),
    val keystrokeModifiers: List<String> = emptyList(),
)

/** Result of one 3D finger poke hit-test frame. */
data class StreamDeckHitResult(
    val hoveredSlotIndex: Int? = null,
    val hoveredDial: StreamDeckDial? = null,
    val pressedSlotIndex: Int? = null,
    val pressTriggered: Boolean = false,
    val pokeThrough: Boolean = false,
    val released: Boolean = false,
    val longPressTriggered: Boolean = false,
    val secondaryActionTriggered: Boolean = false,
    val cooldownActive: Boolean = false,
    val cooldownRemainingMs: Long = 0L,
    val dialDeltaSteps: Int = 0,
    val dialValueDelta: Int = 0,
    val dial: StreamDeckDial? = null,
    val dialValue: Int? = null,
    val hoveredKey: StreamDeckKey? = null,
    val pressedKey: StreamDeckKey? = null,
    val events: List<StreamDeckActionEvent> = emptyList(),
) {
    val isHovering: Boolean get() = hoveredSlotIndex != null || hoveredDial != null
    val hoverSlotIndex: Int? get() = hoveredSlotIndex
    val activeSlotIndex: Int? get() = pressedSlotIndex
    val isPressed: Boolean get() = pressedSlotIndex != null
    val isPokeThrough: Boolean get() = pokeThrough
    val dialTwistDeltaSteps: Int get() = dialDeltaSteps
    val rotaryDeltaSteps: Int get() = dialDeltaSteps
    val dialDelta: Int get() = dialValueDelta
    val action: StreamDeckAction? get() = events.lastOrNull()?.action
    val event: StreamDeckActionEvent? get() = events.lastOrNull()
    val lastEvent: StreamDeckActionEvent? get() = events.lastOrNull()
}

/**
 * Immutable snapshot of the virtual 6DoF stream deck. Navigation is derived
 * from [profile] + [navStack], so nested folders and page changes stay in sync.
 */
data class StreamDeckState(
    val profile: StreamDeckProfile = StreamDeckProfile.DEFAULT,
    val navStack: List<String> = listOf(StreamDeckPageIds.GAMER_COCKPIT),
    val dialValues: Map<StreamDeckDial, Int> = StreamDeckProfile.DEFAULT.dialValueMap(),
    val hoveredSlotIndex: Int? = null,
    val hoveredDial: StreamDeckDial? = null,
    val pressedSlotIndex: Int? = null,
    val pressLatched: Boolean = false,
    val longPressFired: Boolean = false,
    val activeDial: StreamDeckDial? = null,
    val lastDialDelta: Int = 0,
    val lastDialDeltaSteps: Int = 0,
    val cooldownRemainingMsBySlot: Map<Int, Long> = emptyMap(),
    val lastActionEvent: StreamDeckActionEvent? = null,
    val eventLog: List<StreamDeckActionEvent> = emptyList(),
    val lastActionAtMillis: Long? = null,
    val profileRevision: Int = 0,
) {
    val grid: StreamDeckGrid get() = profile.grid

    val currentPage: StreamDeckPage
        get() = profile.findPage(navStack.lastOrNull())
            ?: profile.pages.firstOrNull()
            ?: StreamDeckPage(id = "empty", title = "Empty Deck")

    val currentPageId: String get() = currentPage.id

    val currentPageTitle: String get() = currentPage.title

    val siblings: List<StreamDeckPage>
        get() = profile.siblingsOf(currentPage.id).ifEmpty {
            if (navStack.size <= 1) profile.pages else listOf(currentPage)
        }

    val currentPageIndex: Int
        get() = siblings.indexOfFirst { it.id == currentPage.id }.coerceAtLeast(0)

    val pageCount: Int get() = siblings.size

    val canNavigateBack: Boolean get() = navStack.size > 1

    val navigationDepth: Int get() = navStack.size

    val visibleKeys: List<StreamDeckKey>
        get() = currentPage.visibleKeys(grid)

    val activeKeys: List<StreamDeckKey> get() = visibleKeys

    val hoveredKey: StreamDeckKey?
        get() = hoveredSlotIndex?.let { slot -> visibleKeys.firstOrNull { it.slotIndex == slot } }

    val pressedKey: StreamDeckKey?
        get() = pressedSlotIndex?.let { slot -> visibleKeys.firstOrNull { it.slotIndex == slot } }

    val isHovering: Boolean get() = hoveredSlotIndex != null || hoveredDial != null

    val isPressing: Boolean get() = pressedSlotIndex != null && pressLatched
    val rotaryDeltaSteps: Int get() = lastDialDeltaSteps

    val dials: List<StreamDeckDial> get() = grid.supportedDials

    val currentDialValue: (StreamDeckDial) -> Int
        get() = { dial -> dialValues[dial] ?: dial.defaultValue }
}

// ── Engine ──────────────────────────────────────────────────────────────────

/**
 * Virtual 6DoF Spatial Stream Deck engine.
 *
 * Owns the programmable profile, nested page/folder navigation stack,
 * per-key cooldowns, toggle state, rotary pinch-dial values, 3D poke-through
 * hit-testing with hysteresis + long-press secondary actions, JSON profile
 * export/import, and the resolved action event dispatcher.
 */
class SpatialStreamDeckEngine(
    initialProfile: StreamDeckProfile = StreamDeckProfile.DEFAULT,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val longPressThresholdMs: Long = DEFAULT_LONG_PRESS_MS,
    private val onActionEvent: (StreamDeckActionEvent) -> Unit = {},
) {
    private data class SlotCooldownKey(val pageId: String, val slotIndex: Int)

    private val lock = Any()

    private var profile: StreamDeckProfile
    private val navStack = mutableListOf<String>()
    private val dialValues = LinkedHashMap<StreamDeckDial, Int>()
    private val dialTwistAccumulators = HashMap<StreamDeckDial, Float>()
    private val cooldowns = HashMap<SlotCooldownKey, Long>()

    private var hoveredSlotIndex: Int? = null
    private var hoveredDial: StreamDeckDial? = null
    private var pressedSlotIndex: Int? = null
    private var pressLatched: Boolean = false
    private var pressStartedAtMs: Long? = null
    private var pressActivated: Boolean = false
    private var longPressFired: Boolean = false
    private var lastPointerX: Float = 0f
    private var lastPointerY: Float = 0f
    private var lastPointerZ: Float = 0f
    private var hasPointerSample: Boolean = false

    private var activeDial: StreamDeckDial? = null
    private var lastDialDelta: Int = 0
    private var lastDialDeltaSteps: Int = 0

    private var eventLog: List<StreamDeckActionEvent> = emptyList()
    private var lastActionEvent: StreamDeckActionEvent? = null
    private var lastActionAtMillis: Long? = null
    private var profileRevision: Int = 0

    private val _state: MutableStateFlow<StreamDeckState>
    val state: StateFlow<StreamDeckState>

    private val _events = MutableSharedFlow<StreamDeckActionEvent>(
        replay = MAX_EVENT_LOG,
        extraBufferCapacity = MAX_EVENT_LOG,
    )
    val events: SharedFlow<StreamDeckActionEvent> = _events

    init {
        val normalized = initialProfile.normalized()
        profile = normalized
        normalized.dialValueMap().forEach { (dial, value) -> dialValues[dial] = value }
        navStack += normalized.pages.firstOrNull()?.id ?: StreamDeckPageIds.GAMER_COCKPIT
        _state = MutableStateFlow(buildState(clock()))
        state = _state
    }

    val current: StreamDeckState get() = _state.value

    // ── Navigation ──────────────────────────────────────────────────────────

    fun enterFolder(folderId: String): Boolean {
        var changed = false
        synchronized(lock) {
            changed = enterFolderInternal(folderId)
            if (changed) {
                clearPointerState()
                publishState(clock())
            }
        }
        return changed
    }

    fun navigateBack(): Boolean {
        var changed = false
        synchronized(lock) {
            changed = navigateBackInternal()
            if (changed) {
                clearPointerState()
                publishState(clock())
            }
        }
        return changed
    }

    fun nextPage(wrap: Boolean = false): Boolean {
        var changed = false
        synchronized(lock) {
            changed = nextPageInternal(wrap)
            if (changed) {
                clearPointerState()
                publishState(clock())
            }
        }
        return changed
    }

    fun prevPage(wrap: Boolean = false): Boolean {
        var changed = false
        synchronized(lock) {
            changed = prevPageInternal(wrap)
            if (changed) {
                clearPointerState()
                publishState(clock())
            }
        }
        return changed
    }

    fun previousPage(wrap: Boolean = false): Boolean = prevPage(wrap)

    fun goHome(): Boolean {
        var changed = false
        synchronized(lock) {
            changed = goHomeInternal()
            if (changed) {
                clearPointerState()
                publishState(clock())
            }
        }
        return changed
    }

    private fun enterFolderInternal(folderId: String): Boolean {
        val key = folderId.trim()
        if (key.isEmpty()) return false
        val page = profile.findPage(key) ?: return false
        if (navStack.any { it.equals(page.id, ignoreCase = true) }) return false
        navStack += page.id
        suppressLongPressAfterNavigation()
        return true
    }

    private fun navigateBackInternal(): Boolean {
        if (navStack.size <= 1) return false
        navStack.removeAt(navStack.lastIndex)
        suppressLongPressAfterNavigation()
        return true
    }

    private fun currentSiblingsInternal(): List<StreamDeckPage> {
        val current = currentPageInternal()
        return profile.siblingsOf(current.id).ifEmpty {
            if (navStack.size <= 1) profile.pages else listOf(current)
        }
    }

    private fun nextPageInternal(wrap: Boolean): Boolean {
        val siblings = currentSiblingsInternal()
        if (siblings.size <= 1) return false
        val current = currentPageInternal()
        val index = siblings.indexOfFirst { it.id == current.id }
        if (index < 0) return false
        val next = index + 1
        val target = when {
            next < siblings.size -> next
            wrap -> 0
            else -> return false
        }
        if (target == index) return false
        if (navStack.isEmpty()) navStack += siblings[target].id else navStack[navStack.lastIndex] = siblings[target].id
        suppressLongPressAfterNavigation()
        return true
    }

    private fun prevPageInternal(wrap: Boolean): Boolean {
        val siblings = currentSiblingsInternal()
        if (siblings.size <= 1) return false
        val current = currentPageInternal()
        val index = siblings.indexOfFirst { it.id == current.id }
        if (index < 0) return false
        val previous = index - 1
        val target = when {
            previous >= 0 -> previous
            wrap -> siblings.lastIndex
            else -> return false
        }
        if (target == index) return false
        if (navStack.isEmpty()) navStack += siblings[target].id else navStack[navStack.lastIndex] = siblings[target].id
        suppressLongPressAfterNavigation()
        return true
    }

    private fun goHomeInternal(): Boolean {
        val homeId = profile.pages.firstOrNull()?.id ?: return false
        if (navStack.size == 1 && navStack.firstOrNull() == homeId) return false
        navStack.clear()
        navStack += homeId
        suppressLongPressAfterNavigation()
        return true
    }

    private fun suppressLongPressAfterNavigation() {
        // Keep the press latch until the finger retracts so a page change never
        // causes a double-tap, but never fire a long-press on the new page.
        hoveredSlotIndex = null
        hoveredDial = null
        longPressFired = true
    }

    // ── Profile / grid / dials ──────────────────────────────────────────────

    fun setGrid(grid: StreamDeckGrid): StreamDeckState {
        synchronized(lock) {
            if (profile.grid != grid) {
                profile = profile.copy(grid = grid)
                profileRevision++
                clearPointerState()
            }
            publishState(clock())
            return _state.value
        }
    }

    fun selectGrid(grid: StreamDeckGrid): StreamDeckState = setGrid(grid)

    fun dialValue(dial: StreamDeckDial): Int = synchronized(lock) {
        dialValues[dial] ?: dial.defaultValue
    }

    fun setDialValue(dial: StreamDeckDial, value: Int): Int = synchronized(lock) {
        val clamped = dial.clamp(value)
        applyDialValueInternal(dial, clamped)
        publishState(clock())
        clamped
    }

    // ── Action dispatcher ───────────────────────────────────────────────────

    /**
     * Dispatches [action] immediately (without slot cooldown) and returns the
     * resolved leaf events in execution order.
     */
    fun dispatchAction(
        action: StreamDeckAction,
        slotIndex: Int = -1,
        keyLabel: String = "",
        secondary: Boolean = false,
        timestampMs: Long = clock(),
    ): List<StreamDeckActionEvent> {
        var produced: List<StreamDeckActionEvent> = emptyList()
        synchronized(lock) {
            val out = mutableListOf<StreamDeckActionEvent>()
            dispatchActionRecursive(
                action = action,
                slotIndex = slotIndex,
                keyLabel = keyLabel,
                secondary = secondary,
                timestampMs = timestampMs,
                macroDepth = 0,
                macroStepIndex = 0,
                macroStepCount = 1,
                stepDelayMs = 0L,
                out = out,
            )
            if (out.any { it.navigationChanged }) {
                clearPointerState()
            }
            recordEventsInternal(out, timestampMs)
            publishState(timestampMs)
            produced = out
        }
        deliver(produced)
        return produced
    }

    /**
     * Activates the key currently occupying [slotIndex] on the active page,
     * enforcing the key's cooldown. Returns the events emitted (empty when the
     * slot is empty, hidden by the current grid, or cooling down).
     */
    fun pressKey(
        slotIndex: Int,
        secondary: Boolean = false,
        timestampMs: Long = clock(),
    ): List<StreamDeckActionEvent> {
        var produced: List<StreamDeckActionEvent> = emptyList()
        synchronized(lock) {
            val page = currentPageInternal()
            val key = visibleKeyAt(page, slotIndex)
            if (key != null) {
                val remaining = if (secondary) {
                    0L
                } else {
                    remainingCooldownMs(page.id, slotIndex, key.cooldownMs, timestampMs)
                }
                if (remaining <= 0L) {
                    markActivated(page.id, slotIndex, key.cooldownMs, timestampMs)
                    val out = mutableListOf<StreamDeckActionEvent>()
                    dispatchKeyTopLevel(key, secondary, timestampMs, out)
                    if (out.any { it.navigationChanged }) {
                        clearPointerState()
                    }
                    recordEventsInternal(out, timestampMs)
                    produced = out
                }
            }
            publishState(timestampMs)
        }
        deliver(produced)
        return produced
    }

    fun activateSlot(
        slotIndex: Int,
        secondary: Boolean = false,
        timestampMs: Long = clock(),
    ): List<StreamDeckActionEvent> = pressKey(slotIndex, secondary, timestampMs)

    fun activateKey(
        slotIndex: Int,
        secondary: Boolean = false,
        timestampMs: Long = clock(),
    ): List<StreamDeckActionEvent> = pressKey(slotIndex, secondary, timestampMs)

    fun dispatch(action: StreamDeckAction): List<StreamDeckActionEvent> = dispatchAction(action)

    fun cooldownRemainingMs(slotIndex: Int, timestampMs: Long = clock()): Long = synchronized(lock) {
        val page = currentPageInternal()
        val key = visibleKeyAt(page, slotIndex) ?: return@synchronized 0L
        remainingCooldownMs(page.id, slotIndex, key.cooldownMs, timestampMs)
    }

    fun isOnCooldown(slotIndex: Int, timestampMs: Long = clock()): Boolean =
        cooldownRemainingMs(slotIndex, timestampMs) > 0L

    private fun dispatchKeyTopLevel(
        key: StreamDeckKey,
        secondary: Boolean,
        timestampMs: Long,
        out: MutableList<StreamDeckActionEvent>,
    ) {
        val action = if (secondary) {
            key.secondaryAction ?: key.action
        } else {
            key.action
        }
        dispatchActionRecursive(
            action = action,
            slotIndex = key.slotIndex,
            keyLabel = key.label,
            secondary = secondary,
            timestampMs = timestampMs,
            macroDepth = 0,
            macroStepIndex = 0,
            macroStepCount = 1,
            stepDelayMs = 0L,
            out = out,
        )
    }

    private fun dispatchActionRecursive(
        action: StreamDeckAction,
        slotIndex: Int,
        keyLabel: String,
        secondary: Boolean,
        timestampMs: Long,
        macroDepth: Int,
        macroStepIndex: Int,
        macroStepCount: Int,
        stepDelayMs: Long,
        out: MutableList<StreamDeckActionEvent>,
    ) {
        val pageId = currentPageInternal().id
        when (action) {
            is AuraCommandAction -> {
                val command = action.decodeProtocolCommand()
                out += StreamDeckActionEvent(
                    slotIndex = slotIndex,
                    keyLabel = keyLabel,
                    action = action,
                    secondary = secondary,
                    timestampMs = timestampMs,
                    pageId = pageId,
                    command = command,
                    macroStepIndex = macroStepIndex,
                    macroStepCount = macroStepCount,
                    macroDepth = macroDepth,
                    stepDelayMs = stepDelayMs,
                )
            }
            is MultiStepMacroAction -> {
                if (macroDepth >= StreamDeckProfileCodec.MAX_MACRO_DEPTH) return
                val steps = action.steps.take(StreamDeckProfileCodec.MAX_MACRO_STEPS)
                steps.forEachIndexed { index, step ->
                    dispatchActionRecursive(
                        action = step,
                        slotIndex = slotIndex,
                        keyLabel = keyLabel,
                        secondary = secondary,
                        timestampMs = timestampMs,
                        macroDepth = macroDepth + 1,
                        macroStepIndex = index,
                        macroStepCount = steps.size,
                        stepDelayMs = action.stepDelayMs,
                        out = out,
                    )
                }
            }
            is OpenFolderAction -> {
                val changed = enterFolderInternal(action.folderId)
                out += StreamDeckActionEvent(
                    slotIndex = slotIndex,
                    keyLabel = keyLabel,
                    action = action,
                    secondary = secondary,
                    timestampMs = timestampMs,
                    pageId = pageId,
                    folderId = action.folderId,
                    targetPageId = if (changed) navStack.lastOrNull() else null,
                    navigationChanged = changed,
                    macroStepIndex = macroStepIndex,
                    macroStepCount = macroStepCount,
                    macroDepth = macroDepth,
                    stepDelayMs = stepDelayMs,
                )
            }
            NavigateBackAction -> {
                val changed = navigateBackInternal()
                out += StreamDeckActionEvent(
                    slotIndex = slotIndex,
                    keyLabel = keyLabel,
                    action = action,
                    secondary = secondary,
                    timestampMs = timestampMs,
                    pageId = pageId,
                    targetPageId = navStack.lastOrNull(),
                    navigationChanged = changed,
                    macroStepIndex = macroStepIndex,
                    macroStepCount = macroStepCount,
                    macroDepth = macroDepth,
                    stepDelayMs = stepDelayMs,
                )
            }
            is ToggleStateAction -> {
                val nextActive = toggleStateInternal(action, slotIndex)
                out += StreamDeckActionEvent(
                    slotIndex = slotIndex,
                    keyLabel = keyLabel,
                    action = action,
                    secondary = secondary,
                    timestampMs = timestampMs,
                    pageId = pageId,
                    stateKey = action.stateKey.trim(),
                    stateActive = nextActive,
                    macroStepIndex = macroStepIndex,
                    macroStepCount = macroStepCount,
                    macroDepth = macroDepth,
                    stepDelayMs = stepDelayMs,
                )
            }
            is RotaryAdjustAction -> {
                val change = applyDialDeltaInternal(
                    dial = action.dial,
                    steps = 1,
                    stepSize = action.step.coerceAtLeast(1),
                    minValue = action.minValue.coerceIn(action.dial.minValue, action.dial.maxValue),
                    maxValue = action.maxValue.coerceIn(action.dial.minValue, action.dial.maxValue),
                )
                out += StreamDeckActionEvent(
                    slotIndex = slotIndex,
                    keyLabel = keyLabel,
                    action = action,
                    secondary = secondary,
                    timestampMs = timestampMs,
                    pageId = pageId,
                    dial = action.dial,
                    dialValue = change.newValue,
                    dialDelta = change.valueDelta,
                    dialDeltaSteps = change.steps,
                    macroStepIndex = macroStepIndex,
                    macroStepCount = macroStepCount,
                    macroDepth = macroDepth,
                    stepDelayMs = stepDelayMs,
                )
            }
            is WebhookAction -> {
                out += StreamDeckActionEvent(
                    slotIndex = slotIndex,
                    keyLabel = keyLabel,
                    action = action,
                    secondary = secondary,
                    timestampMs = timestampMs,
                    pageId = pageId,
                    webhookUrl = action.url,
                    webhookMethod = action.method.trim().uppercase().ifEmpty { "POST" },
                    webhookBodyJson = action.bodyJson,
                    macroStepIndex = macroStepIndex,
                    macroStepCount = macroStepCount,
                    macroDepth = macroDepth,
                    stepDelayMs = stepDelayMs,
                )
            }
            is KeystrokeChordAction -> {
                val normalized = action.normalized() as KeystrokeChordAction
                out += StreamDeckActionEvent(
                    slotIndex = slotIndex,
                    keyLabel = keyLabel,
                    action = normalized,
                    secondary = secondary,
                    timestampMs = timestampMs,
                    pageId = pageId,
                    chordLabel = normalized.chordLabel,
                    keystrokeKeys = normalized.keys,
                    keystrokeModifiers = normalized.modifiers,
                    macroStepIndex = macroStepIndex,
                    macroStepCount = macroStepCount,
                    macroDepth = macroDepth,
                    stepDelayMs = stepDelayMs,
                )
            }
        }
    }

    private fun toggleStateInternal(action: ToggleStateAction, slotIndex: Int): Boolean {
        val stateKey = action.stateKey.trim()
        val current = when {
            profile.toggleStates.containsKey(stateKey) -> profile.toggleStates[stateKey] == true
            else -> findKeyActiveStateForStateKey(stateKey, slotIndex) ?: action.startActive
        }
        val next = !current
        profile = profile.copy(
            toggleStates = profile.toggleStates + (stateKey to next),
            pages = profile.pages.map { page -> updatePageToggleState(page, stateKey, next) },
        )
        profileRevision++
        return next
    }

    private fun findKeyActiveStateForStateKey(stateKey: String, preferredSlot: Int): Boolean? {
        val page = currentPageInternal()
        val preferred = page.keys.firstOrNull {
            it.slotIndex == preferredSlot && (it.action as? ToggleStateAction)?.stateKey?.trim() == stateKey
        }
        if (preferred != null) return preferred.activeState

        fun search(pageToSearch: StreamDeckPage): Boolean? {
            pageToSearch.keys.forEach { key ->
                val toggle = key.action as? ToggleStateAction
                if (toggle?.stateKey?.trim() == stateKey) return key.activeState
            }
            pageToSearch.folders.forEach { folder ->
                search(folder)?.let { return it }
            }
            return null
        }
        profile.pages.forEach { pageToSearch ->
            search(pageToSearch)?.let { return it }
        }
        return null
    }

    private fun updatePageToggleState(page: StreamDeckPage, stateKey: String, active: Boolean): StreamDeckPage {
        val updatedKeys = page.keys.map { key ->
            val toggle = key.action as? ToggleStateAction
            if (toggle != null && toggle.stateKey.trim() == stateKey) {
                key.copy(activeState = active)
            } else {
                key
            }
        }
        return page.copy(
            keys = updatedKeys,
            folders = page.folders.map { updatePageToggleState(it, stateKey, active) },
        )
    }

    data class DialChange(val newValue: Int, val valueDelta: Int, val steps: Int)

    private fun applyDialDeltaInternal(
        dial: StreamDeckDial,
        steps: Int,
        stepSize: Int,
        minValue: Int = dial.minValue,
        maxValue: Int = dial.maxValue,
        updatePointerFields: Boolean = true,
    ): DialChange {
        val oldValue = dialValues[dial] ?: dial.defaultValue
        val lo = minOf(minValue, maxValue)
        val hi = maxOf(minValue, maxValue)
        val requested = steps.toLong() * stepSize.toLong()
        val raw = oldValue.toLong() + requested
        val newValue = raw.coerceIn(lo.toLong(), hi.toLong()).toInt()
        val appliedDelta = newValue - oldValue
        dialValues[dial] = newValue
        profile = profile.copy(
            dialSettings = StreamDeckDial.entries.map { entry ->
                StreamDeckDialSetting(entry, dialValues[entry] ?: entry.defaultValue)
            },
        )
        if (appliedDelta != 0) profileRevision++
        if (updatePointerFields) {
            activeDial = dial
            lastDialDelta = appliedDelta
            lastDialDeltaSteps = steps
        }
        return DialChange(newValue = newValue, valueDelta = appliedDelta, steps = steps)
    }

    private fun applyDialValueInternal(dial: StreamDeckDial, newValue: Int) {
        val oldValue = dialValues[dial] ?: dial.defaultValue
        val clamped = dial.clamp(newValue)
        dialValues[dial] = clamped
        profile = profile.copy(
            dialSettings = StreamDeckDial.entries.map { entry ->
                StreamDeckDialSetting(entry, dialValues[entry] ?: entry.defaultValue)
            },
        )
        activeDial = dial
        lastDialDelta = clamped - oldValue
        lastDialDeltaSteps = 0
        profileRevision++
    }

    // ── 3D finger poke hit testing + rotary pinch twist ─────────────────────

    /**
     * Feed one 6DoF fingertip sample in deck-local meters.
     *
     * Hover: x/y inside a visible key and z in [StreamDeckGeometry.HOVER_MIN_Z_METERS]..
     * [StreamDeckGeometry.HOVER_MAX_Z_METERS]. Press: z crosses
     * [StreamDeckGeometry.PRESS_THROUGH_Z_METERS] while armed. Hysteresis: after
     * a press, the finger must retract beyond
     * [StreamDeckGeometry.PRESS_RELEASE_Z_METERS] before another press can fire,
     * preventing accidental double-taps from mid-air finger jitter. Holding the
     * poke for [longPressThresholdMs] triggers the secondary action once.
     * [pinchTwistDelta] (radians) over a rotary dial accumulates into stepped
     * deltas.
     */
    fun hitTestFingerPoke(
        localX: Float,
        localY: Float,
        localZ: Float,
        twistDeltaRadians: Float,
    ): StreamDeckHitResult = hitTestFingerPoke(
        localX = localX,
        localY = localY,
        localZ = localZ,
        timestampMs = clock(),
        pinchTwistDelta = twistDeltaRadians,
    )

    fun hitTestFingerPoke(
        localX: Float,
        localY: Float,
        localZ: Float,
        timestampMs: Long = clock(),
        pinchTwistDelta: Float = 0f,
    ): StreamDeckHitResult {
        var result = StreamDeckHitResult()
        var produced: List<StreamDeckActionEvent> = emptyList()

        synchronized(lock) {
            val stateBefore = currentPageInternal()
            val grid = profile.grid
            val finite = localX.isFinite() && localY.isFinite() && localZ.isFinite()

            if (!finite) {
                val wasLatched = pressLatched
                clearPointerState()
                publishState(timestampMs)
                result = StreamDeckHitResult(released = wasLatched)
                return@synchronized
            }

            lastPointerX = localX
            lastPointerY = localY
            lastPointerZ = localZ
            hasPointerSample = true

            val rawSlot = StreamDeckGeometry.slotAt(grid, localX, localY)
            val hoveredKey = rawSlot?.let { visibleKeyAt(stateBefore, it) }
            val slot = hoveredKey?.slotIndex

            val rawDial = StreamDeckGeometry.dialAt(grid, localX, localY)
            val dialHover = if (rawDial != null && localZ >= -0.10f && localZ <= StreamDeckGeometry.HOVER_MAX_Z_METERS) {
                rawDial
            } else {
                null
            }

            hoveredSlotIndex = if (slot != null &&
                localZ >= StreamDeckGeometry.HOVER_MIN_Z_METERS &&
                localZ <= StreamDeckGeometry.HOVER_MAX_Z_METERS
            ) {
                slot
            } else {
                null
            }
            hoveredDial = dialHover
            if (dialHover != null) activeDial = dialHover

            val keyForPointer = hoveredKey ?: pressedSlotIndex?.let { pressed ->
                visibleKeyAt(currentPageInternal(), pressed)
            }
            val remainingForPointer = keyForPointer?.let { key ->
                remainingCooldownMs(currentPageInternal().id, key.slotIndex, key.cooldownMs, timestampMs)
            } ?: 0L

            var pressTriggered = false
            var pokeThrough = false
            var released = false
            var longPressTriggered = false
            var secondaryTriggered = false
            var cooldownActive = false
            var cooldownRemaining = 0L
            val newEvents = mutableListOf<StreamDeckActionEvent>()
            var triggeredSlot: Int? = null

            if (!pressLatched) {
                if (hoveredKey != null && localZ <= StreamDeckGeometry.PRESS_THROUGH_Z_METERS) {
                    // Arm the press latch for every poke-through; release requires full retract.
                    pressLatched = true
                    pressedSlotIndex = hoveredKey.slotIndex
                    pressStartedAtMs = timestampMs
                    longPressFired = false
                    triggeredSlot = hoveredKey.slotIndex

                    val page = currentPageInternal()
                    val remaining = remainingCooldownMs(page.id, hoveredKey.slotIndex, hoveredKey.cooldownMs, timestampMs)
                    if (remaining > 0L) {
                        pressActivated = false
                        cooldownActive = true
                        cooldownRemaining = remaining
                    } else {
                        pressActivated = true
                        pokeThrough = true
                        pressTriggered = true
                        markActivated(page.id, hoveredKey.slotIndex, hoveredKey.cooldownMs, timestampMs)
                        dispatchKeyTopLevel(hoveredKey, secondary = false, timestampMs = timestampMs, out = newEvents)
                        if (newEvents.any { it.navigationChanged }) {
                            suppressLongPressAfterNavigation()
                            hoveredSlotIndex = null
                            hoveredDial = null
                        }
                    }
                }
            } else {
                // Keep highlighting the pressed key even if the hover window changes.
                if (pressedSlotIndex != null && hoveredSlotIndex == null && localZ <= StreamDeckGeometry.HOVER_MAX_Z_METERS) {
                    val pressedKey = visibleKeyAt(currentPageInternal(), pressedSlotIndex!!)
                    if (pressedKey != null && slot == pressedSlotIndex) hoveredSlotIndex = slot
                }
                if (localZ >= StreamDeckGeometry.PRESS_RELEASE_Z_METERS) {
                    released = true
                    pressLatched = false
                    pressedSlotIndex = null
                    pressStartedAtMs = null
                    pressActivated = false
                    longPressFired = false
                } else if (pressActivated && !longPressFired && pressedSlotIndex != null) {
                    val started = pressStartedAtMs
                    val pressedKey = visibleKeyAt(currentPageInternal(), pressedSlotIndex!!)
                    if (started != null && pressedKey != null &&
                        timestampMs - started >= longPressThresholdMs &&
                        StreamDeckGeometry.slotBounds(profile.grid, pressedKey.slotIndex)?.contains(localX, localY) == true
                    ) {
                        longPressFired = true
                        longPressTriggered = true
                        secondaryTriggered = true
                        val page = currentPageInternal()
                        markActivated(page.id, pressedKey.slotIndex, pressedKey.cooldownMs, timestampMs)
                        dispatchKeyTopLevel(pressedKey, secondary = true, timestampMs = timestampMs, out = newEvents)
                        if (newEvents.any { it.navigationChanged }) {
                            suppressLongPressAfterNavigation()
                            hoveredSlotIndex = null
                            hoveredDial = null
                        }
                    }
                }
            }

            var dialDeltaSteps = 0
            var dialValueDelta = 0
            var changedDial: StreamDeckDial? = null
            var changedDialValue: Int? = null
            if (dialHover != null && pinchTwistDelta.isFinite() && pinchTwistDelta != 0f) {
                val accumulator = (dialTwistAccumulators[dialHover] ?: 0f) + pinchTwistDelta
                val steps = (accumulator / StreamDeckGeometry.TWIST_RADIANS_PER_STEP).toInt()
                val remainder = accumulator - steps * StreamDeckGeometry.TWIST_RADIANS_PER_STEP
                dialTwistAccumulators[dialHover] = remainder
                if (steps != 0) {
                    val change = applyDialDeltaInternal(
                        dial = dialHover,
                        steps = steps,
                        stepSize = dialHover.step,
                    )
                    val dialAction = RotaryAdjustAction(
                        dial = dialHover,
                        step = dialHover.step,
                        minValue = dialHover.minValue,
                        maxValue = dialHover.maxValue,
                    )
                    newEvents += StreamDeckActionEvent(
                        slotIndex = profile.grid.keyCount + dialHover.ordinal,
                        keyLabel = dialHover.label,
                        action = dialAction,
                        timestampMs = timestampMs,
                        pageId = currentPageInternal().id,
                        dial = dialHover,
                        dialValue = change.newValue,
                        dialDelta = change.valueDelta,
                        dialDeltaSteps = change.steps,
                    )
                    dialDeltaSteps = change.steps
                    dialValueDelta = change.valueDelta
                    changedDial = dialHover
                    changedDialValue = change.newValue
                }
            }

            recordEventsInternal(newEvents, timestampMs)
            produced = newEvents
            publishState(timestampMs)

            val stateNow = _state.value
            val currentPressedKey = pressedSlotIndex?.let { slotNow ->
                visibleKeyAt(currentPageInternal(), slotNow)
            }
            val displayedHoveredKey = hoveredSlotIndex?.let { slotNow ->
                visibleKeyAt(currentPageInternal(), slotNow)
            } ?: hoveredKey?.takeIf { it.slotIndex == hoveredSlotIndex }
            result = StreamDeckHitResult(
                hoveredSlotIndex = hoveredSlotIndex,
                hoveredDial = hoveredDial,
                pressedSlotIndex = pressedSlotIndex,
                pressTriggered = pressTriggered,
                pokeThrough = pokeThrough,
                released = released,
                longPressTriggered = longPressTriggered,
                secondaryActionTriggered = secondaryTriggered,
                cooldownActive = cooldownActive || (remainingForPointer > 0L && pressTriggered.not() && triggeredSlot != null),
                cooldownRemainingMs = if (cooldownActive) cooldownRemaining else remainingForPointer,
                dialDeltaSteps = dialDeltaSteps,
                dialValueDelta = dialValueDelta,
                dial = changedDial ?: hoveredDial,
                dialValue = changedDialValue ?: hoveredDial?.let { stateNow.dialValues[it] ?: it.defaultValue },
                hoveredKey = displayedHoveredKey,
                pressedKey = currentPressedKey,
                events = newEvents,
            )
        }
        deliver(produced)
        return result
    }

    /**
     * Polls the active poke for a long-press when the UI does not deliver new
     * finger samples (for example, a stationary held finger).
     */
    fun tick(timestampMs: Long = clock()): StreamDeckHitResult {
        var result = StreamDeckHitResult()
        var produced: List<StreamDeckActionEvent> = emptyList()
        synchronized(lock) {
            if (!pressLatched) {
                publishState(timestampMs)
                result = StreamDeckHitResult(
                    hoveredSlotIndex = hoveredSlotIndex,
                    hoveredDial = hoveredDial,
                    hoveredKey = hoveredSlotIndex?.let { visibleKeyAt(currentPageInternal(), it) },
                    dial = hoveredDial,
                    dialValue = hoveredDial?.let { dialValues[it] ?: it.defaultValue },
                )
                return@synchronized
            }

            val started = pressStartedAtMs
            var longPressTriggered = false
            val newEvents = mutableListOf<StreamDeckActionEvent>()
            if (pressActivated && !longPressFired && pressedSlotIndex != null && started != null &&
                timestampMs - started >= longPressThresholdMs
            ) {
                val pressedKey = visibleKeyAt(currentPageInternal(), pressedSlotIndex!!)
                if (pressedKey != null && hasPointerSample &&
                    StreamDeckGeometry.slotBounds(profile.grid, pressedKey.slotIndex)?.contains(lastPointerX, lastPointerY) == true &&
                    lastPointerZ < StreamDeckGeometry.PRESS_RELEASE_Z_METERS
                ) {
                    longPressFired = true
                    longPressTriggered = true
                    val page = currentPageInternal()
                    markActivated(page.id, pressedKey.slotIndex, pressedKey.cooldownMs, timestampMs)
                    dispatchKeyTopLevel(pressedKey, secondary = true, timestampMs = timestampMs, out = newEvents)
                    if (newEvents.any { it.navigationChanged }) {
                        suppressLongPressAfterNavigation()
                        hoveredSlotIndex = null
                        hoveredDial = null
                    }
                }
            }
            recordEventsInternal(newEvents, timestampMs)
            produced = newEvents
            publishState(timestampMs)
            val pressedKey = pressedSlotIndex?.let { visibleKeyAt(currentPageInternal(), it) }
            val hoveredKey = hoveredSlotIndex?.let { visibleKeyAt(currentPageInternal(), it) }
            result = StreamDeckHitResult(
                hoveredSlotIndex = hoveredSlotIndex,
                hoveredDial = hoveredDial,
                pressedSlotIndex = pressedSlotIndex,
                pressTriggered = false,
                longPressTriggered = longPressTriggered,
                secondaryActionTriggered = longPressTriggered,
                dial = hoveredDial,
                dialValue = hoveredDial?.let { dialValues[it] ?: it.defaultValue },
                hoveredKey = hoveredKey,
                pressedKey = pressedKey,
                events = newEvents,
            )
        }
        deliver(produced)
        return result
    }

    /** Applies a pinch-twist delta directly to a rotary dial (no pointer needed). */
    fun applyRotaryTwist(
        dial: StreamDeckDial,
        twistDeltaRadians: Float,
        timestampMs: Long = clock(),
    ): StreamDeckHitResult {
        var result = StreamDeckHitResult()
        var produced: List<StreamDeckActionEvent> = emptyList()
        synchronized(lock) {
            if (!twistDeltaRadians.isFinite() || twistDeltaRadians == 0f) {
                val value = dialValues[dial] ?: dial.defaultValue
                result = StreamDeckHitResult(dial = dial, dialValue = value)
                return@synchronized
            }
            val accumulator = (dialTwistAccumulators[dial] ?: 0f) + twistDeltaRadians
            val steps = (accumulator / StreamDeckGeometry.TWIST_RADIANS_PER_STEP).toInt()
            dialTwistAccumulators[dial] = accumulator - steps * StreamDeckGeometry.TWIST_RADIANS_PER_STEP
            var newValue = dialValues[dial] ?: dial.defaultValue
            var valueDelta = 0
            val newEvents = mutableListOf<StreamDeckActionEvent>()
            if (steps != 0) {
                val change = applyDialDeltaInternal(
                    dial = dial,
                    steps = steps,
                    stepSize = dial.step,
                )
                newValue = change.newValue
                valueDelta = change.valueDelta
                val dialAction = RotaryAdjustAction(
                    dial = dial,
                    step = dial.step,
                    minValue = dial.minValue,
                    maxValue = dial.maxValue,
                )
                newEvents += StreamDeckActionEvent(
                    slotIndex = profile.grid.keyCount + dial.ordinal,
                    keyLabel = dial.label,
                    action = dialAction,
                    timestampMs = timestampMs,
                    pageId = currentPageInternal().id,
                    dial = dial,
                    dialValue = newValue,
                    dialDelta = valueDelta,
                    dialDeltaSteps = change.steps,
                )
            }
            recordEventsInternal(newEvents, timestampMs)
            produced = newEvents
            publishState(timestampMs)
            result = StreamDeckHitResult(
                dial = dial,
                dialValue = newValue,
                dialDeltaSteps = steps,
                dialValueDelta = valueDelta,
                events = newEvents,
            )
        }
        deliver(produced)
        return result
    }

    // ── JSON profile export / import ────────────────────────────────────────

    fun exportProfile(prettyPrint: Boolean = false): String = synchronized(lock) {
        StreamDeckProfileCodec.encode(profile, prettyPrint)
    }

    fun exportProfileJson(prettyPrint: Boolean = false): String = exportProfile(prettyPrint)

    /**
     * Validates and applies a JSON profile. Returns false (leaving current state
     * untouched) for malformed JSON or structural validation errors.
     */
    fun importProfile(jsonText: String): Boolean = when (val outcome = importProfileResult(jsonText)) {
        is StreamDeckProfileImportResult.Success -> {
            val now = clock()
            synchronized(lock) {
                applyProfileInternal(outcome.profile)
                publishState(now)
            }
            true
        }
        is StreamDeckProfileImportResult.Failure -> false
    }

    fun importProfileResult(jsonText: String): StreamDeckProfileImportResult {
        val decoded = StreamDeckProfileCodec.decode(jsonText)
            ?: return StreamDeckProfileImportResult.Failure(listOf("Invalid stream deck profile JSON"))
        val errors = StreamDeckProfileCodec.validate(decoded)
        if (errors.isNotEmpty()) return StreamDeckProfileImportResult.Failure(errors)
        return StreamDeckProfileImportResult.Success(decoded.normalized())
    }

    fun validateProfileJson(jsonText: String): List<String> = StreamDeckProfileCodec.validateJson(jsonText)

    fun parseProfile(jsonText: String): StreamDeckProfile? = StreamDeckProfileCodec.decode(jsonText)

    fun resetToDefaultProfile(): StreamDeckState {
        synchronized(lock) {
            applyProfileInternal(StreamDeckProfile.DEFAULT.normalized())
            publishState(clock())
            return _state.value
        }
    }

    private fun applyProfileInternal(newProfile: StreamDeckProfile) {
        profile = newProfile
        navStack.clear()
        navStack += newProfile.pages.firstOrNull()?.id ?: StreamDeckPageIds.GAMER_COCKPIT
        dialValues.clear()
        newProfile.dialValueMap().forEach { (dial, value) -> dialValues[dial] = value }
        dialTwistAccumulators.clear()
        cooldowns.clear()
        clearPointerState()
        eventLog = emptyList()
        lastActionEvent = null
        lastActionAtMillis = null
        profileRevision++
    }

    // ── Geometry helpers ────────────────────────────────────────────────────

    fun keyBounds(slotIndex: Int): StreamDeckKeyBounds? =
        StreamDeckGeometry.slotBounds(current.grid, slotIndex)

    fun dialBounds(dial: StreamDeckDial): StreamDeckKeyBounds? =
        StreamDeckGeometry.dialBounds(current.grid, dial)

    fun slotCenter(slotIndex: Int): Triple<Float, Float, Float>? {
        val bounds = keyBounds(slotIndex) ?: return null
        return Triple(bounds.centerX, bounds.centerY, 0f)
    }

    // ── Internal helpers ────────────────────────────────────────────────────

    private fun currentPageInternal(): StreamDeckPage =
        profile.findPage(navStack.lastOrNull()) ?: profile.pages.firstOrNull()
            ?: StreamDeckPage(id = "empty", title = "Empty Deck")

    private fun visibleKeyAt(page: StreamDeckPage, slotIndex: Int): StreamDeckKey? {
        if (slotIndex !in 0 until profile.grid.keyCount) return null
        return page.keys.firstOrNull { it.slotIndex == slotIndex }
    }

    private fun remainingCooldownMs(pageId: String, slotIndex: Int, cooldownMs: Long, now: Long): Long {
        if (cooldownMs <= 0L) return 0L
        val last = cooldowns[SlotCooldownKey(pageId, slotIndex)] ?: return 0L
        return (last + cooldownMs - now).coerceAtLeast(0L)
    }

    private fun markActivated(pageId: String, slotIndex: Int, cooldownMs: Long, now: Long) {
        if (cooldownMs > 0L) {
            cooldowns[SlotCooldownKey(pageId, slotIndex)] = now
        }
    }

    private fun currentCooldownSnapshot(now: Long): Map<Int, Long> {
        val page = currentPageInternal()
        val result = LinkedHashMap<Int, Long>()
        page.visibleKeys(profile.grid).forEach { key ->
            val remaining = remainingCooldownMs(page.id, key.slotIndex, key.cooldownMs, now)
            if (remaining > 0L) result[key.slotIndex] = remaining
        }
        return result
    }

    private fun clearPointerState() {
        hoveredSlotIndex = null
        hoveredDial = null
        pressedSlotIndex = null
        pressLatched = false
        pressStartedAtMs = null
        pressActivated = false
        longPressFired = false
        hasPointerSample = false
    }

    private fun recordEventsInternal(events: List<StreamDeckActionEvent>, now: Long) {
        if (events.isEmpty()) return
        eventLog = (eventLog + events).takeLast(MAX_EVENT_LOG)
        lastActionEvent = events.lastOrNull()
        lastActionAtMillis = now
    }

    private fun buildState(now: Long): StreamDeckState = StreamDeckState(
        profile = profile,
        navStack = navStack.toList(),
        dialValues = dialValues.toMap(),
        hoveredSlotIndex = hoveredSlotIndex,
        hoveredDial = hoveredDial,
        pressedSlotIndex = if (pressLatched) pressedSlotIndex else null,
        pressLatched = pressLatched,
        longPressFired = longPressFired,
        activeDial = activeDial,
        lastDialDelta = lastDialDelta,
        lastDialDeltaSteps = lastDialDeltaSteps,
        cooldownRemainingMsBySlot = currentCooldownSnapshot(now),
        lastActionEvent = lastActionEvent,
        eventLog = eventLog,
        lastActionAtMillis = lastActionAtMillis,
        profileRevision = profileRevision,
    )

    private fun publishState(now: Long) {
        _state.value = buildState(now)
    }

    private fun deliver(events: List<StreamDeckActionEvent>) {
        if (events.isEmpty()) return
        events.forEach { event ->
            _events.tryEmit(event)
            runCatching { onActionEvent(event) }
        }
    }

    companion object {
        const val DEFAULT_LONG_PRESS_MS: Long = 600L
        const val MAX_EVENT_LOG: Int = 64

        const val KEY_WIDTH_METERS: Float = StreamDeckGeometry.KEY_WIDTH_METERS
        const val KEY_HEIGHT_METERS: Float = StreamDeckGeometry.KEY_HEIGHT_METERS
        const val KEY_GAP_METERS: Float = StreamDeckGeometry.KEY_GAP_METERS
        const val HOVER_MIN_Z_METERS: Float = StreamDeckGeometry.HOVER_MIN_Z_METERS
        const val HOVER_MAX_Z_METERS: Float = StreamDeckGeometry.HOVER_MAX_Z_METERS
        const val PRESS_THROUGH_Z_METERS: Float = StreamDeckGeometry.PRESS_THROUGH_Z_METERS
        const val PRESS_RELEASE_Z_METERS: Float = StreamDeckGeometry.PRESS_RELEASE_Z_METERS
        const val TWIST_RADIANS_PER_STEP: Float = StreamDeckGeometry.TWIST_RADIANS_PER_STEP
    }
}
