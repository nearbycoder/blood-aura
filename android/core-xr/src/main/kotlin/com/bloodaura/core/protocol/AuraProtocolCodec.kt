package com.bloodaura.core.protocol

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** Shared JSON configuration for the Blood Aura protocol + workspace state. */
object AuraJson {
    val protocol: Json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        encodeDefaults = false
        isLenient = true
        coerceInputValues = true
    }

    val state: Json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        encodeDefaults = true
        isLenient = true
        coerceInputValues = true
    }

    val pretty: Json = Json(from = state) {
        prettyPrint = true
    }

    fun encodeState(state: AuraWorkspaceState, prettyPrint: Boolean = false): String =
        (if (prettyPrint) pretty else this.state).encodeToString(state)

    fun decodeState(text: String): AuraWorkspaceState =
        state.decodeFromString(AuraWorkspaceState.serializer(), text)
}

/**
 * Translates between [AuraCommand] objects and the wire format defined by
 * `shared/protocol/aura_commands.json`.
 *
 * Wire envelope form:
 * ```json
 * { "name": "open_app", "parameters": { "target": "com.android.chrome", "kind": "android_app" } }
 * ```
 * For convenience [decodeFromElement] also understands `{"command": ...}`,
 * plain parameter objects with `"name"`, and OpenAI function-call payloads
 * (`{"function": {"name": "...", "arguments": "{...}"}}`).
 */
object AuraProtocolCodec {

    private val json: Json get() = AuraJson.protocol

    /** Serializes [command] into `{"name": "...", "parameters": {...}}`. */
    fun encode(command: AuraCommand): String = encodeToElement(command).toString()

    /** Embed the envelope directly in a macro or profile, without a text round-trip. */
    fun encodeToElement(command: AuraCommand): JsonObject = buildJsonObject {
        put("name", command.name)
        put("parameters", parametersOf(command))
    }

    /** Returns just the protocol `parameters` object for [command]. */
    fun parametersOf(command: AuraCommand): JsonObject = when (command) {
        is OpenAppCommand -> json.encodeToJsonElement(command).jsonObject
        is CloseAppCommand -> json.encodeToJsonElement(command).jsonObject
        is FocusWindowCommand -> json.encodeToJsonElement(command).jsonObject
        is ArrangeWorkspaceCommand -> json.encodeToJsonElement(command).jsonObject
        is MoveResizeWindowCommand -> json.encodeToJsonElement(command).jsonObject
        is PinWindowCommand -> json.encodeToJsonElement(command).jsonObject
        is SwitchModeCommand -> json.encodeToJsonElement(command).jsonObject
        is SetElectrochromicDimmingCommand -> json.encodeToJsonElement(command).jsonObject
        is SetRefreshRateCommand -> json.encodeToJsonElement(command).jsonObject
        is SetDisplayBrightnessCommand -> json.encodeToJsonElement(command).jsonObject
        is MediaControlCommand -> json.encodeToJsonElement(command).jsonObject
        is AudioControlCommand -> json.encodeToJsonElement(command).jsonObject
        is LaunchBloodXrWorldCommand -> json.encodeToJsonElement(command).jsonObject
        is MutateXrSceneCommand -> json.encodeToJsonElement(command).jsonObject
        is GamingProfileCommand -> json.encodeToJsonElement(command).jsonObject
        is SetVoicePersonaCommand -> json.encodeToJsonElement(command).jsonObject
        is StartVoiceCloneCommand -> json.encodeToJsonElement(command).jsonObject
        is SaveWorkspaceSnapshotCommand -> json.encodeToJsonElement(command).jsonObject
        is LoadWorkspaceSnapshotCommand -> json.encodeToJsonElement(command).jsonObject
        is RecenterSpaceCommand -> json.encodeToJsonElement(command).jsonObject
        is ToggleHandRaysCommand -> json.encodeToJsonElement(command).jsonObject
        is CustomizeThemeCommand -> json.encodeToJsonElement(command).jsonObject
        is ListOpenWindowsCommand -> JsonObject(emptyMap())
        is CaptureSpatialMomentCommand -> json.encodeToJsonElement(command).jsonObject
    }

    /** Parses a protocol envelope JSON string, returning `null` when malformed. */
    fun decodeOrNull(text: String): AuraCommand? =
        runCatching { decodeFromElement(Json.parseToJsonElement(text)) }.getOrNull()

    /** Parses a protocol envelope JSON string or throws. */
    fun decode(text: String): AuraCommand = decodeFromElement(Json.parseToJsonElement(text))

    fun decodeFromElement(element: JsonElement): AuraCommand {
        val root = element.jsonObject
        val envelope: JsonObject = (root["command"] as? JsonObject)
            ?: (root["function"] as? JsonObject)
            ?: root
        val name = envelope["name"]?.jsonPrimitive?.contentOrNull
            ?: envelope["command"]?.jsonPrimitive?.contentOrNull
            ?: error("Missing command 'name' in Aura protocol envelope")

        val rawParams: JsonElement? = envelope["parameters"] ?: envelope["arguments"] ?: envelope["args"]
        val params: JsonObject = when (rawParams) {
            null -> JsonObject(emptyMap())
            is JsonObject -> rawParams
            is JsonPrimitive -> {
                val content = rawParams.contentOrNull
                if (content.isNullOrBlank()) JsonObject(emptyMap())
                else Json.parseToJsonElement(content).jsonObject
            }
            else -> JsonObject(emptyMap())
        }

        return decodeCommand(name.trim(), params)
    }

    private fun decodeCommand(name: String, params: JsonObject): AuraCommand = when (name) {
        "open_app" -> json.decodeFromJsonElement<OpenAppCommand>(params)
        "close_app" -> json.decodeFromJsonElement<CloseAppCommand>(params)
        "focus_window" -> json.decodeFromJsonElement<FocusWindowCommand>(params)
        "arrange_workspace" -> json.decodeFromJsonElement<ArrangeWorkspaceCommand>(params)
        "move_resize_window" -> json.decodeFromJsonElement<MoveResizeWindowCommand>(params)
        "pin_window" -> json.decodeFromJsonElement<PinWindowCommand>(params)
        "switch_mode" -> json.decodeFromJsonElement<SwitchModeCommand>(params)
        "set_electrochromic_dimming" -> json.decodeFromJsonElement<SetElectrochromicDimmingCommand>(params)
        "set_refresh_rate" -> json.decodeFromJsonElement<SetRefreshRateCommand>(params)
        "set_display_brightness" -> json.decodeFromJsonElement<SetDisplayBrightnessCommand>(params)
        "media_control" -> json.decodeFromJsonElement<MediaControlCommand>(params)
        "audio_control" -> json.decodeFromJsonElement<AudioControlCommand>(params)
        "launch_blood_xr_world" -> json.decodeFromJsonElement<LaunchBloodXrWorldCommand>(params)
        "mutate_xr_scene" -> json.decodeFromJsonElement<MutateXrSceneCommand>(params)
        "gaming_profile" -> json.decodeFromJsonElement<GamingProfileCommand>(params)
        "set_voice_persona" -> json.decodeFromJsonElement<SetVoicePersonaCommand>(params)
        "start_voice_clone" -> json.decodeFromJsonElement<StartVoiceCloneCommand>(params)
        "save_workspace_snapshot" -> json.decodeFromJsonElement<SaveWorkspaceSnapshotCommand>(params)
        "load_workspace_snapshot" -> json.decodeFromJsonElement<LoadWorkspaceSnapshotCommand>(params)
        "recenter_space" -> json.decodeFromJsonElement<RecenterSpaceCommand>(params)
        "toggle_hand_rays" -> json.decodeFromJsonElement<ToggleHandRaysCommand>(params)
        "customize_theme" -> json.decodeFromJsonElement<CustomizeThemeCommand>(params)
        "list_open_windows" -> ListOpenWindowsCommand
        "capture_spatial_moment" -> json.decodeFromJsonElement<CaptureSpatialMomentCommand>(params)
        else -> error("Unknown Aura command: $name")
    }

    /** True when [name] is one of the 24 protocol commands. */
    fun isKnownCommand(name: String): Boolean = name in AuraCommandCatalog.NAMES
}
