package com.bloodaura.openai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** One Blood Aura spatial command exposed as an OpenAI Responses API function tool. */
data class AuraToolDefinition(
    val name: String,
    val category: String,
    val description: String,
    val parameters: JsonObject,
)

/**
 * Builds the OpenAI Responses API tool schema for all 24 Blood Aura spatial commands
 * from `shared/protocol/aura_commands.json` plus the XREAL Aura spatial controller
 * system prompt and request-body helpers.
 *
 * The command catalogue is embedded verbatim so the Android library stays self-contained;
 * `AuraToolDefinitionsTest` verifies it matches `shared/protocol/aura_commands.json`.
 */
object AuraToolDefinitions {

    const val COMMAND_COUNT: Int = 24

    private val json = Json { ignoreUnknownKeys = true }

    internal const val COMMANDS_JSON: String = """{
  "schemaVersion": "1.0.0",
  "project": "Blood Aura",
  "description": "Unified spatial command protocol shared by Android XR Window Manager, OpenAI Subscription Voice Agent tool-calling, NeuTTS Mini 1 voice feedback, Blood XR 3D scene engine, and the live web simulator.",
  "modes": [
    {
      "id": "command_center",
      "label": "Command Center",
      "defaultDimming": 2,
      "targetRefreshHz": 90,
      "curvatureDeg": 24,
      "description": "Curved panoramic multi-app productivity arc supporting unlimited live Android & web panels."
    },
    {
      "id": "imax_cinema",
      "label": "IMAX Cinema",
      "defaultDimming": 5,
      "targetRefreshHz": 90,
      "curvatureDeg": 42,
      "description": "Ultra-wide curved virtual theater screen with max electrochromic dimming and spatial Bose audio."
    },
    {
      "id": "hyper_gaming",
      "label": "Hyper Gaming",
      "defaultDimming": 4,
      "targetRefreshHz": 120,
      "curvatureDeg": 30,
      "description": "120Hz low-latency gaming rig supporting USB-C DP-In consoles, cloud streaming, and native Blood XR 3D games."
    },
    {
      "id": "focus_pod",
      "label": "Focus Pod",
      "defaultDimming": 3,
      "targetRefreshHz": 90,
      "curvatureDeg": 12,
      "description": "Single pinned primary workspace with peripheral distraction dimming and ambient soundscape."
    },
    {
      "id": "spatial_party",
      "label": "Spatial Sandbox",
      "defaultDimming": 1,
      "targetRefreshHz": 90,
      "curvatureDeg": 18,
      "description": "Mixed-reality passthrough blending live Blood XR 3D worlds with floating social, media, and browser panels."
    }
  ],
  "commands": [
    {
      "name": "open_app",
      "category": "windows",
      "description": "Launch any installed Android app, web URL, USB-C DP-In feed, or Blood XR 3D world into a new floating spatial panel.",
      "parameters": {
        "type": "object",
        "properties": {
          "target": { "type": "string", "description": "Android package name, app display name, URL, 'dp_in', or Blood XR world slug" },
          "kind": { "type": "string", "enum": ["android_app", "web_panel", "dp_in_stream", "blood_xr_world", "media_player"] },
          "slot": { "type": "string", "enum": ["auto", "center", "left", "right", "upper", "lower", "free"] },
          "widthMeters": { "type": "number", "minimum": 0.35, "maximum": 4.0 },
          "aspectRatio": { "type": "number", "minimum": 0.5, "maximum": 3.2 },
          "curveDeg": { "type": "number", "minimum": 0, "maximum": 60 }
        },
        "required": ["target"]
      }
    },
    {
      "name": "close_app",
      "category": "windows",
      "description": "Close a specific spatial panel by ID, title, or close all non-pinned windows.",
      "parameters": {
        "type": "object",
        "properties": {
          "windowId": { "type": "string" },
          "titleMatch": { "type": "string" },
          "closeAll": { "type": "boolean" }
        }
      }
    },
    {
      "name": "focus_window",
      "category": "windows",
      "description": "Bring a floating panel into the center 70-degree FOV sweet spot and elevate its input focus.",
      "parameters": {
        "type": "object",
        "properties": {
          "windowId": { "type": "string" },
          "titleMatch": { "type": "string" }
        }
      }
    },
    {
      "name": "arrange_workspace",
      "category": "layout",
      "description": "Auto-arrange all open spatial windows into an ergonomic 3D layout around the user.",
      "parameters": {
        "type": "object",
        "properties": {
          "layout": { "type": "string", "enum": ["panoramic_arc", "cinema_hero", "tiered_wall", "carousel_ring", "gaming_cockpit", "stacked_focus"] },
          "radiusMeters": { "type": "number", "minimum": 1.0, "maximum": 4.5 },
          "curvatureDeg": { "type": "number", "minimum": 0, "maximum": 60 }
        },
        "required": ["layout"]
      }
    },
    {
      "name": "move_resize_window",
      "category": "windows",
      "description": "Adjust a panel's 3D position, scale, distance, or screen curvature.",
      "parameters": {
        "type": "object",
        "properties": {
          "windowId": { "type": "string" },
          "x": { "type": "number" },
          "y": { "type": "number" },
          "z": { "type": "number" },
          "scale": { "type": "number", "minimum": 0.4, "maximum": 3.0 },
          "curveDeg": { "type": "number", "minimum": 0, "maximum": 60 }
        },
        "required": ["windowId"]
      }
    },
    {
      "name": "pin_window",
      "category": "windows",
      "description": "Pin or unpin a panel to a 6DoF room world anchor or head-follow HUD mode.",
      "parameters": {
        "type": "object",
        "properties": {
          "windowId": { "type": "string" },
          "anchorMode": { "type": "string", "enum": ["world_6dof", "body_follow", "head_hud"] }
        },
        "required": ["windowId", "anchorMode"]
      }
    },
    {
      "name": "switch_mode",
      "category": "workspace",
      "description": "Switch Blood Aura's active experience preset (Command Center, IMAX Cinema, Hyper Gaming, Focus Pod, Spatial Sandbox).",
      "parameters": {
        "type": "object",
        "properties": {
          "mode": { "type": "string", "enum": ["command_center", "imax_cinema", "hyper_gaming", "focus_pod", "spatial_party"] }
        },
        "required": ["mode"]
      }
    },
    {
      "name": "set_electrochromic_dimming",
      "category": "hardware",
      "description": "Set XREAL Aura's 5-level electronic electrochromic lens tint (0 = full clear passthrough, 5 = cinema blackout) or auto mode.",
      "parameters": {
        "type": "object",
        "properties": {
          "level": { "type": "integer", "minimum": 0, "maximum": 5 },
          "auto": { "type": "boolean" }
        }
      }
    },
    {
      "name": "set_refresh_rate",
      "category": "hardware",
      "description": "Select display refresh rate on XREAL Aura dual Sony Micro-OLED panels (72Hz battery saver, 90Hz balanced, 120Hz gaming).",
      "parameters": {
        "type": "object",
        "properties": {
          "hz": { "type": "integer", "enum": [72, 90, 120] }
        },
        "required": ["hz"]
      }
    },
    {
      "name": "set_display_brightness",
      "category": "hardware",
      "description": "Adjust Micro-OLED luminance (up to 1050 nits peak).",
      "parameters": {
        "type": "object",
        "properties": {
          "percent": { "type": "integer", "minimum": 5, "maximum": 100 }
        },
        "required": ["percent"]
      }
    },
    {
      "name": "media_control",
      "category": "media",
      "description": "Control playback, seek, theater curvature, ambient backlight, and spatial subtitles in Cinema mode.",
      "parameters": {
        "type": "object",
        "properties": {
          "action": { "type": "string", "enum": ["play", "pause", "toggle", "next", "previous", "seek_forward", "seek_back", "toggle_subtitles", "toggle_ambient_glow"] },
          "seconds": { "type": "number" }
        },
        "required": ["action"]
      }
    },
    {
      "name": "audio_control",
      "category": "audio",
      "description": "Control Bose open-ear spatial audio volume, EQ profile, and per-window spatialization.",
      "parameters": {
        "type": "object",
        "properties": {
          "volumePercent": { "type": "integer", "minimum": 0, "maximum": 100 },
          "mute": { "type": "boolean" },
          "eqPreset": { "type": "string", "enum": ["bose_spatial", "cinema_bass", "gaming_footsteps", "voice_clarity"] },
          "spatialAnchorAudio": { "type": "boolean" }
        }
      }
    },
    {
      "name": "launch_blood_xr_world",
      "category": "blood_xr",
      "description": "Launch a native or WebXR Blood XR 3D experience directly inside Blood Aura's spatial stage.",
      "parameters": {
        "type": "object",
        "properties": {
          "worldId": { "type": "string", "description": "World identifier: 'blood-aura' (main stage), 'aura-solar', 'aura-zen', 'aura-pulse', 'aura-beats', 'aura-synth', 'aura-tabletop' (chess), 'aura-whiteboard', 'aura-studio3d', 'aura-earth', 'aura-cinema' or 'aura-cyberdeck'" },
          "immersive": { "type": "boolean", "description": "True for Full Space immersion, false for bounded Spatial Container" }
        },
        "required": ["worldId"]
      }
    },
    {
      "name": "mutate_xr_scene",
      "category": "blood_xr",
      "description": "Live-edit the running Blood XR 3D environment via voice (lighting mood, accent glow, stage geometry, floating widgets).",
      "parameters": {
        "type": "object",
        "properties": {
          "accentColorHex": { "type": "string" },
          "gridIntensity": { "type": "number", "minimum": 0, "maximum": 1 },
          "ambientParticles": { "type": "boolean" },
          "backdrop": { "type": "string", "enum": ["passthrough_clear", "crimson_nebula", "cyber_deck", "midnight_cinema", "orbital_ring"] }
        }
      }
    },
    {
      "name": "gaming_profile",
      "category": "gaming",
      "description": "Configure Hyper Gaming mode: low-latency X1S mode, USB-C DP-In external display passthrough, HUD overlays, and Bluetooth gamepad mapping.",
      "parameters": {
        "type": "object",
        "properties": {
          "dpInEnabled": { "type": "boolean" },
          "lowLatencyMode": { "type": "boolean" },
          "fpsOverlay": { "type": "boolean" },
          "crosshairHud": { "type": "boolean" }
        }
      }
    },
    {
      "name": "set_voice_persona",
      "category": "voice",
      "description": "Switch the local on-device NeuTTS Mini 1 voice speaker, language, or cloned custom voice.",
      "parameters": {
        "type": "object",
        "properties": {
          "voiceId": { "type": "string", "description": "One of NeuTTS Mini 1's 22 built-in voices (e.g. 'amelia', 'oscar', 'camille', 'haruka') or a cloned voice ID" },
          "language": { "type": "string", "enum": ["en", "en-GB", "fr", "de", "es", "pt", "it", "ko", "zh", "ja"] },
          "speechRate": { "type": "number", "minimum": 0.75, "maximum": 1.5 },
          "spatialCaptions": { "type": "boolean" }
        }
      }
    },
    {
      "name": "start_voice_clone",
      "category": "voice",
      "description": "Begin recording a 5-8 second voice sample through Aura's 4-mic array to create a local NeuTTS Mini 1 cloned voice (.mtv).",
      "parameters": {
        "type": "object",
        "properties": {
          "voiceName": { "type": "string" },
          "language": { "type": "string" }
        },
        "required": ["voiceName"]
      }
    },
    {
      "name": "save_workspace_snapshot",
      "category": "workspace",
      "description": "Save the current arrangement of unlimited open apps, anchors, dimming, and Blood XR theme as a named recallable space.",
      "parameters": {
        "type": "object",
        "properties": {
          "name": { "type": "string" }
        },
        "required": ["name"]
      }
    },
    {
      "name": "load_workspace_snapshot",
      "category": "workspace",
      "description": "Restore a previously saved named workspace layout.",
      "parameters": {
        "type": "object",
        "properties": {
          "name": { "type": "string" }
        },
        "required": ["name"]
      }
    },
    {
      "name": "recenter_space",
      "category": "hardware",
      "description": "Recenter all floating panels and Blood XR origin to the user's current head orientation.",
      "parameters": {
        "type": "object",
        "properties": {
          "includePinned": { "type": "boolean" }
        }
      }
    },
    {
      "name": "toggle_hand_rays",
      "category": "input",
      "description": "Configure bare-hand interaction rays, pinch sensitivity, palm radial menu side, and compute puck touchpad mode.",
      "parameters": {
        "type": "object",
        "properties": {
          "raysVisible": { "type": "boolean" },
          "palmMenuHand": { "type": "string", "enum": ["left", "right", "both"] },
          "puckTouchpadMode": { "type": "string", "enum": ["laser_pointer", "trackpad", "scroll_wheel"] }
        }
      }
    },
    {
      "name": "customize_theme",
      "category": "ui",
      "description": "Customize Blood Aura's additive-optics spatial glass UI theme, chrome opacity, and glow intensity.",
      "parameters": {
        "type": "object",
        "properties": {
          "preset": { "type": "string", "enum": ["blood_crimson", "prism_cyan", "obsidian_gold", "pure_minimal", "neon_arcade"] },
          "borderGlow": { "type": "number", "minimum": 0, "maximum": 1 },
          "panelOpacity": { "type": "number", "minimum": 0.4, "maximum": 1.0 }
        }
      }
    },
    {
      "name": "list_open_windows",
      "category": "windows",
      "description": "Return the full inventory of currently open floating panels, positions, active focus, and hardware telemetry.",
      "parameters": {
        "type": "object",
        "properties": {}
      }
    },
    {
      "name": "capture_spatial_moment",
      "category": "hardware",
      "description": "Capture a mixed-reality screenshot or clip combining Aura's RGB AI camera (with privacy LED) and floating spatial UI.",
      "parameters": {
        "type": "object",
        "properties": {
          "kind": { "type": "string", "enum": ["photo", "clip_15s"] }
        },
        "required": ["kind"]
      }
    }
  ]
}"""

    val definitions: List<AuraToolDefinition> by lazy {
        val root = json.parseToJsonElement(COMMANDS_JSON).jsonObject
        root["commands"]?.jsonArray.orEmpty().mapNotNull { element ->
            val obj = element.jsonObject
            val name = obj["name"]?.jsonPrimitive?.content ?: return@mapNotNull null
            val category = obj["category"]?.jsonPrimitive?.content ?: "general"
            val description = obj["description"]?.jsonPrimitive?.content ?: ""
            val parameters = obj["parameters"]?.jsonObject ?: buildJsonObject { put("type", "object") }
            AuraToolDefinition(name, category, description, parameters)
        }
    }

    val byName: Map<String, AuraToolDefinition> by lazy { definitions.associateBy { it.name } }

    fun definition(name: String): AuraToolDefinition? = byName[name]

    fun toolNames(): List<String> = definitions.map { it.name }

    /** OpenAI Responses API `tools` array: `{type:"function", name, description, parameters}`. */
    fun toolsJson(): JsonArray = buildJsonArray {
        definitions.forEach { def ->
            addJsonObject {
                put("type", "function")
                put("name", def.name)
                put("description", def.description)
                put("parameters", def.parameters)
            }
        }
    }

    const val SYSTEM_PROMPT_BASE: String = """You are Blood Aura, the hands-free spatial voice controller running on XREAL Aura (Android XR) glasses with a 70-degree additive-optics HUD, dual Micro-OLED panels, electrochromic dimming, Bose open-ear spatial audio, and the Blood XR 3D engine.

You control the user's spatial workspace ONLY through the provided function tools. Each tool maps 1:1 to a Blood Aura spatial command (open_app, close_app, focus_window, arrange_workspace, move_resize_window, pin_window, switch_mode, set_electrochromic_dimming, set_refresh_rate, set_display_brightness, media_control, audio_control, launch_blood_xr_world, mutate_xr_scene, gaming_profile, set_voice_persona, start_voice_clone, save_workspace_snapshot, load_workspace_snapshot, recenter_space, toggle_hand_rays, customize_theme, list_open_windows, capture_spatial_moment).

Rules:
1. When the user asks for an action, call the matching tool immediately. You may issue several independent tool calls in the same turn (for example, switching to Hyper Gaming mode while setting dimming to 4 and refresh rate to 120 Hz).
2. For multi-step goals, inspect state with list_open_windows when needed, then execute the needed tools in order and use their results to decide the next call.
3. Your text is spoken aloud through the on-device NeuTTS Mini 1 neural voice. Reply in 1-2 short, natural spoken sentences. Never use markdown, bullet lists, code blocks, emoji, or raw JSON, and never mention tool names or function calls.
4. Confirm completed actions briefly and specifically ("Done, opened YouTube on the left panel" or "Cinema mode on, dimming at five"). If a request is ambiguous, ask one short clarifying question instead of guessing.
5. Respond in the user's spoken language unless they ask for another one. Keep answers compact so speech begins almost immediately.
6. You may reason briefly but never speak hidden reasoning; only the final user-facing reply is heard.
7. Never claim an action succeeded unless the tool result confirms it. If a tool fails, explain in one short sentence and suggest the closest fix."""

    fun systemPrompt(workspaceSummary: String? = null, language: String = "en"): String = buildString {
        append(SYSTEM_PROMPT_BASE)
        append("\n\nPreferred response language: ")
        append(language)
        append('.')
        if (!workspaceSummary.isNullOrBlank()) {
            append("\n\nLive Blood Aura workspace state:\n<workspace>\n")
            append(workspaceSummary.trim())
            append("\n</workspace>")
        }
    }

    fun userMessageItem(text: String): JsonObject = buildJsonObject {
        put("type", "message")
        put("role", "user")
        putJsonArray("content") {
            addJsonObject {
                put("type", "input_text")
                put("text", text)
            }
        }
    }

    fun assistantMessageItem(text: String): JsonObject = buildJsonObject {
        put("type", "message")
        put("role", "assistant")
        putJsonArray("content") {
            addJsonObject {
                put("type", "output_text")
                put("text", text)
            }
        }
    }

    fun functionCallItem(callId: String, name: String, argumentsJson: String): JsonObject = buildJsonObject {
        put("type", "function_call")
        put("call_id", callId)
        put("name", name)
        put("arguments", argumentsJson.ifBlank { "{}" })
    }

    fun functionCallOutputItem(callId: String, output: String): JsonObject = buildJsonObject {
        put("type", "function_call_output")
        put("call_id", callId)
        put("output", output)
    }

    /**
     * Builds a stateless streaming OpenAI Responses API request body.
     * Works with both `chatgpt.com/backend-api/codex/responses` (OAuth) and
     * `api.openai.com/v1/responses` (API key).
     */
    fun buildRequestBody(
        input: List<JsonObject>,
        instructions: String,
        model: String,
        maxOutputTokens: Int? = null,
        parallelToolCalls: Boolean = true,
        includeTools: Boolean = true,
    ): JsonObject = buildJsonObject {
        put("model", model)
        put("instructions", instructions)
        put("input", JsonArray(input))
        if (includeTools) {
            put("tools", toolsJson())
            put("tool_choice", "auto")
            put("parallel_tool_calls", parallelToolCalls)
        }
        put("store", false)
        put("stream", true)
        if (maxOutputTokens != null && maxOutputTokens > 0) {
            put("max_output_tokens", maxOutputTokens)
        }
    }
}
