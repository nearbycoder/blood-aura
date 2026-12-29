// Blood Aura — Interactive System Architecture & 24-Tool Spatial Protocol Explorer.
// Standalone ES module: exports pure data/helpers for tests and
// `mountArchitectureExplorer(containerEl, { world })` for the GitHub Pages site.
// No DOM access happens at import time.

import { MODE_BY_ID, LAYOUT_BY_ID, DIM_LABELS } from './protocol-data.js';

export const PROTOCOL_SCHEMA_VERSION = '1.0.0';

// ─────────────────────────────────────────────────────────────────────────────
// 1. Six-layer hardware → software stack
// ─────────────────────────────────────────────────────────────────────────────

export const LAYERS = Object.freeze([
  {
    id: 'aura-optics-x1s',
    order: 1,
    name: 'XREAL Aura Optics & X1S',
    kicker: 'HARDWARE · OPTICS + CO-PROCESSOR',
    shortMetric: '3 ms',
    summary: 'Dual Sony Micro-OLED optics, 5-level electrochromic film and the X1S spatial co-processor.',
    description:
      'XREAL Aura is a 70° diagonal optical see-through headset with a 61.4° × 40.7° window, 1920 × 1200 Sony Micro-OLED panels per eye and additive light output. Pure black renders transparent, so Blood Aura builds UI from luminous rims and glass. The X1S co-processor reprojects anchors at ~3 ms motion-to-photon, while the 5-level electrochromic film tunes real-world light from clear passthrough (0) to cinema blackout (5).',
    latencyBudget: '3 ms X1S motion-to-photon · 8.3 ms frame budget at 120 Hz (11.1 ms at 90 Hz, 13.9 ms at 72 Hz)',
    memoryFootprint: '4.61M px/frame (1920 × 1200 × 2 eyes) · 32 PPD · 1050 nits peak · 62–95 g glasses (0 app RAM on-glass)',
    metrics: [
      { label: 'Field of view', value: '70° diagonal' },
      { label: 'Comfort cone', value: '54° × 34°' },
      { label: 'Electrochromic', value: '5 levels · 0–5' },
      { label: 'Refresh rates', value: '72 / 90 / 120 Hz' },
    ],
    paths: [
      'android/core-xr/src/main/kotlin/com/bloodaura/core/hardware/AuraHardwareProfile.kt',
      'android/core-xr/src/main/kotlin/com/bloodaura/core/hardware/ElectrochromicDimmerController.kt',
      'docs/SPECS_XREAL_AURA.md',
    ],
    excerpt: {
      path: 'android/core-xr/src/main/kotlin/com/bloodaura/core/hardware/AuraHardwareProfile.kt',
      lines: '23–40',
      language: 'kotlin',
      code: `    /** Central ergonomic comfort cone: 54° × 34°. */
    const val COMFORT_CONE_H_DEG: Float = 54f
    const val COMFORT_CONE_V_DEG: Float = 34f

    const val RESOLUTION_PER_EYE_W: Int = 1920
    const val RESOLUTION_PER_EYE_H: Int = 1200
    const val PIXELS_PER_EYE: Int = RESOLUTION_PER_EYE_W * RESOLUTION_PER_EYE_H
    const val PIXELS_TOTAL: Int = PIXELS_PER_EYE * 2 // 4.61M px

    /** Angular pixel density: ~32 pixels per degree at the panel center. */
    const val PPD: Float = 32f

    /** Peak luminance of the dual Sony Micro-OLED panels. */
    const val PEAK_NITS: Int = 1050

    /** Up to 120 Hz (72 / 90 / 120 Hz modes). */
    const val MAX_REFRESH_HZ: Int = 120
    val REFRESH_RATES: List<Int> = listOf(72, 90, 120)`,
    },
  },
  {
    id: 'reality-elite-puck',
    order: 2,
    name: 'Snapdragon Reality Elite Puck',
    kicker: 'HARDWARE · COMPUTE PUCK + NEURAL NPU',
    shortMetric: '48 TOPS',
    summary: '48 TOPS NPU, 12/16 GB RAM and thermal LOD hibernation for unlimited floating panels.',
    description:
      'The Snapdragon Reality Elite puck is the compute half of Aura’s split design: 48 TOPS NPU, 12 or 16 GB RAM and active cooling inside a 265 g battery puck. Blood Aura spends that budget deliberately — at most five FULL-rate (120 Hz) plus three REDUCED-rate (60 Hz) resident panels, while off-FOV windows freeze as HIBERNATED so 12+ apps can remain open without breaking the frame loop.',
    latencyBudget: '5 FULL-rate (120 Hz) + 3 REDUCED-rate (60 Hz) resident panels · off-FOV windows HIBERNATED to 0 Hz render LOD',
    memoryFootprint: '12 / 16 GB RAM · 256 / 512 GB UFS 4.0 · 48 TOPS NPU · 4,455 mAh (34.84 Wh) · 57 W PD · 265 g puck',
    metrics: [
      { label: 'NPU throughput', value: '48 TOPS' },
      { label: 'Resident budget', value: '5 FULL + 3 REDUCED' },
      { label: 'Memory / storage', value: '12–16 GB / 256–512 GB' },
      { label: 'Battery / power', value: '4,455 mAh · 57 W PD' },
    ],
    paths: [
      'android/core-xr/src/main/kotlin/com/bloodaura/core/hardware/AuraHardwareProfile.kt',
      'android/feature-workspace/src/main/kotlin/com/bloodaura/workspace/SpatialWindowManager.kt',
      'android/core-xr/src/main/kotlin/com/bloodaura/core/hardware/PuckTouchpadController.kt',
    ],
    excerpt: {
      path: 'android/feature-workspace/src/main/kotlin/com/bloodaura/workspace/SpatialWindowManager.kt',
      lines: '52–71',
      language: 'kotlin',
      code: `/**
 * Unlimited multi-app spatial canvas manager.
 *
 * - Opens as many windows as the user wants (12+ simultaneous Android apps,
 *   web panels, DP-In feeds, media players and Blood XR worlds).
 * - Re-solves ergonomic placement through [SpatialLayoutEngine] on every
 *   structural change while respecting world-pinned panels.
 * - Keeps the Snapdragon Reality Elite puck responsive with off-FOV LOD
 *   hibernation: at most [maxResidentWindows] full-rate windows and a small
 *   reduced-rate allowance stay resident; the rest are frozen (\`HIBERNATED\`).
 */
class SpatialWindowManager(
    private val layoutEngine: SpatialLayoutEngine = SpatialLayoutEngine(),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val idGenerator: () -> String = { "win-" + UUID.randomUUID().toString().take(8) },
    /** Maximum number of FULL-rate resident windows (including focused/pinned). */
    val maxResidentWindows: Int = AuraHardwareProfile.DEFAULT_RESIDENT_WINDOW_BUDGET,
    /** Extra REDUCED-rate in-FOV windows tolerated above the full-rate budget. */
    val reducedWindowAllowance: Int = 3,
) {`,
    },
  },
  {
    id: 'jetpack-xr-spatial-os',
    order: 3,
    name: 'Jetpack XR Spatial OS',
    kicker: 'SOFTWARE · ANDROID XR + JETPACK COMPOSE FOR XR',
    shortMetric: '8.3 ms',
    summary: 'Unlimited spatial window manager, 6 ergonomic layout solvers and additive-optics Compose HUD.',
    description:
      'Jetpack XR Spatial OS is the user-space shell: a pure-math layout solver for six workspace presets drives SpatialWindowManager, while Jetpack Compose for XR hosts the additive-optics HUD inside Android XR Subspace / SpatialPanel surfaces. Every interaction routes through one AuraCommandBus — the same 24-command surface used by OpenAI tool calls and the live web simulator.',
    latencyBudget: '8.3 ms frame budget at 120 Hz · 6 layout solvers re-solved on structural change · 1.0–4.5 m radius · 54° × 34° comfort cone',
    memoryFootprint: 'Unlimited tracked windows · 5 FULL + 3 REDUCED resident budget · HIBERNATED panels drop to 0 Hz render LOD',
    metrics: [
      { label: 'Layout solvers', value: '6 presets' },
      { label: 'Window LOD', value: 'FULL / REDUCED / HIBERNATED' },
      { label: 'Layout radius', value: '1.0–4.5 m' },
      { label: 'Comfort cone', value: '54° × 34°' },
    ],
    paths: [
      'android/feature-workspace/src/main/kotlin/com/bloodaura/workspace/SpatialLayoutEngine.kt',
      'android/feature-workspace/src/main/kotlin/com/bloodaura/workspace/SpatialWindowManager.kt',
      'android/app/src/main/kotlin/com/bloodaura/app/xr/BloodAuraXrShell.kt',
      'android/app/src/main/kotlin/com/bloodaura/app/xr/HandRayOverlay.kt',
    ],
    excerpt: {
      path: 'android/app/src/main/kotlin/com/bloodaura/app/xr/BloodAuraXrShell.kt',
      lines: '32–52',
      language: 'kotlin',
      code: `    if (!LocalSpatialCapabilities.current.isSpatialUiEnabled) {
        OnBlack(content)
        return
    }
    val rays = rememberHandRayPolicy(showHandRays)
    Subspace {
        SpatialPanel(
            SubspaceModifier
                .width(1280.dp)
                .height(800.dp)
                .movable()
                .resizable(),
            interactionPolicy = rays,
        ) {
            OnBlack {
                content()
                rays?.let { HandRayOverlay(it) }
            }
        }
    }
}`,
    },
  },
  {
    id: 'neutts-mini-1-jni',
    order: 4,
    name: 'Local NeuTTS Mini 1 JNI',
    kicker: 'ON-DEVICE AI · NEUTTS MINI 1 JNI + GGUF Q8_0',
    shortMetric: '47 ms',
    summary: 'Local 24 kHz neural speech with word-level timings, 22 voices and 5–8 s voice cloning.',
    description:
      'NeuTTS Mini 1 runs entirely on-device inside the puck: a C++/JNI bridge links the Neuphonic runtime (or a deterministic fallback synth when the gated AAR is absent), streams 24 kHz mono float PCM to a low-latency AudioTrack, and emits word timings for spatial captions. SentenceStreamChunker flushes the first clause early for ~47 ms TTFA; returning 0 from on_audio stops a generation immediately for <10 ms barge-in.',
    latencyBudget: '~47 ms median TTFA · 20 ms PCM chunks · <10 ms barge-in stopAndFlush() · 24 kHz mono float output',
    memoryFootprint: '~80 MB Q8_0 weights (≈54 MB backbone + ≈24 MB decoder) · optional ≈49 MB encoder · 22 stock voices / 9 languages',
    metrics: [
      { label: 'Time to first audio', value: '~47 ms' },
      { label: 'Audio stream', value: '24 kHz mono PCM' },
      { label: 'Stock voices', value: '22 · 9 languages' },
      { label: 'Voice clone', value: '5–8 s → .mtv' },
    ],
    paths: [
      'android/native-neutts/src/main/cpp/neutts_jni.cpp',
      'android/native-neutts/src/main/kotlin/com/bloodaura/neutts/NeuTtsEngine.kt',
      'android/native-neutts/src/main/kotlin/com/bloodaura/neutts/NeuTtsModelManager.kt',
      'android/feature-voice/src/main/kotlin/com/bloodaura/voice/SentenceStreamChunker.kt',
    ],
    excerpt: {
      path: 'android/native-neutts/src/main/cpp/neutts_jni.cpp',
      lines: '1–13',
      language: 'cpp',
      code: `/*
 * Blood Aura JNI bridge for NeuTTS Mini 1 (neuphonic/neutts).
 *
 * When NEUTTS_HAS_NATIVE=1 this file is compiled against the real C API from
 * the prefab \`neutts.aar\` (libneutts.so). When NEUTTS_HAS_NATIVE=0 it compiles
 * against fallback_include/neutts.h + neutts_fallback.cpp, which expose the
 * same C API with a deterministic local synthesizer.
 *
 * Streaming, word timings and barge-in all follow runtime/include/neutts.h:
 *   - 24 kHz mono float PCM chunks via on_audio (returning 0 stops instantly)
 *   - word-level timings via on_word (index, word, start_s, end_s)
 *   - voice cloning via neutts_voice_create (5-8 s mono recording -> .mtv)
 */`,
    },
  },
  {
    id: 'openai-subscription-pkce',
    order: 5,
    name: 'OpenAI Subscription PKCE',
    kicker: 'CLOUD VOICE AGENT · OAUTH 2.0 PKCE + RESPONSES API',
    shortMetric: 'S256',
    summary: 'RFC 7636 PKCE login, Keystore token vault and streaming 24-tool Responses client.',
    description:
      'The OpenAI layer uses RFC 7636 PKCE S256 (no client secret) to sign in with a ChatGPT subscription through auth.openai.com and a localhost callback on 127.0.0.1:1455, storing tokens encrypted with Android Keystore. OpenAiSpatialClient streams Responses API events from chatgpt.com/backend-api/codex/responses (or api.openai.com/v1/responses with an API key), executes tool calls through the shared AuraCommandBus and returns function_call_output for up to four rounds.',
    latencyBudget: 'Streaming SSE deltas · max 4 tool-call rounds per turn · 90 s read timeout · token refresh 60 s before expiry',
    memoryFootprint: 'Keystore-encrypted token vault (0 plaintext secrets) · stateless requests · 16 history turns max · S256 PKCE',
    metrics: [
      { label: 'PKCE method', value: 'S256 · RFC 7636' },
      { label: 'Models', value: 'gpt-5.1-codex / gpt-4o-mini' },
      { label: 'Loopback callback', value: '127.0.0.1:1455' },
      { label: 'Tool rounds', value: 'max 4 / turn' },
    ],
    paths: [
      'android/feature-openai/src/main/kotlin/com/bloodaura/openai/OpenAiSubscriptionAuth.kt',
      'android/feature-openai/src/main/kotlin/com/bloodaura/openai/PkceHelper.kt',
      'android/feature-openai/src/main/kotlin/com/bloodaura/openai/OpenAiSpatialClient.kt',
      'android/feature-openai/src/main/kotlin/com/bloodaura/openai/AuraToolDefinitions.kt',
    ],
    excerpt: {
      path: 'android/feature-openai/src/main/kotlin/com/bloodaura/openai/PkceHelper.kt',
      lines: '14–33',
      language: 'kotlin',
      code: `/**
 * RFC 7636 Proof Key for Code Exchange helper.
 *
 * \`code_verifier\` = 64 random bytes base64url (no padding) = 86 chars (within 43..128).
 * \`code_challenge\` = BASE64URL(SHA-256(ASCII(code_verifier))) — method S256.
 */
object PkceHelper {
    private const val VERIFIER_BYTES = 64
    private const val STATE_BYTES = 32
    private val URL_SAFE = Base64.getUrlEncoder().withoutPadding()

    fun generateCodeVerifier(
        random: SecureRandom = SecureRandom(),
        byteLength: Int = VERIFIER_BYTES,
    ): String {
        require(byteLength in 32..96) { "PKCE verifier must be 32..96 random bytes (43..128 base64url chars)" }
        val bytes = ByteArray(byteLength)
        random.nextBytes(bytes)
        return URL_SAFE.encodeToString(bytes)
    }`,
    },
  },
  {
    id: 'blood-xr-engine',
    order: 6,
    name: 'Blood XR 0.0.25 Engine',
    kicker: '3D RUNTIME · BLOOD 0.0.25 → WASM + ANDROID-ARM64',
    shortMetric: '120 Hz',
    summary: 'Single-source Blood 3D spatial stage compiled to WebAssembly and native ARM64/OpenXR.',
    description:
      'The Blood XR engine is a real Blood 0.0.25 3D spatial OS stage described in xr-engine/*.blood and compiled from one source to both a 100.1 KB gzipped WebAssembly module for the GitHub Pages simulator and an android-arm64 OpenXR/JNI host. Entities come from fixed pools spawned once in setup (16 glass panels, 5 pedestals, 24 motes, 5 launchers), so warm frames perform zero allocations; live commands map voice and UI actions to opcodes.',
    latencyBudget: '120 Hz target · zero-allocation warm frames · 16-panel instanced pool · 14 live scene opcodes',
    memoryFootprint: '100.1 KB gzipped WASM stage · fixed pools: 16 panels, 5 pedestals, 24 motes, 5 launchers · instanced draw buffers',
    metrics: [
      { label: 'Target framerate', value: '120 Hz' },
      { label: 'Panel pool', value: '16 instanced' },
      { label: 'WASM payload', value: '100.1 KB gzip' },
      { label: 'Native target', value: 'android-arm64' },
    ],
    paths: [
      'xr-engine/stage.blood',
      'xr-engine/commands.blood',
      'xr-engine/package.blood',
      'android/native-bloodxr/src/main/cpp/render/world_renderer.cpp',
    ],
    excerpt: {
      path: 'xr-engine/stage.blood',
      lines: '1–21',
      language: 'blood',
      code: `/// Blood Aura's 3D spatial OS stage: additive-optics floating panel pool, reactive voice orb,
/// bare-hand workspace interaction and live scene commands. Every frame draws from hidden pools
/// spawned once in \`setup\`, so warm frames allocate nothing.
namespace blood_aura

pub const MODE_COMMAND: u32 = 0
pub const MODE_CINEMA: u32 = 1
pub const MODE_GAMING: u32 = 2
pub const MODE_FOCUS: u32 = 3
pub const MODE_SANDBOX: u32 = 4

pub const VOICE_IDLE: u32 = 0
pub const VOICE_LISTENING: u32 = 1
pub const VOICE_THINKING: u32 = 2
pub const VOICE_SPEAKING: u32 = 3

pub const PANEL_POOL: u64 = 16
pub const PEDESTALS: u64 = 5
pub const MOTES: u64 = 24
pub const LAUNCHER: u64 = 5
pub const TARGET_HZ: u32 = 120`,
    },
  },
]);

// ─────────────────────────────────────────────────────────────────────────────
// 2. Shared 24-command protocol schema (mirror of shared/protocol/aura_commands.json)
// ─────────────────────────────────────────────────────────────────────────────

export const COMMAND_SCHEMAS = [
  {
    "name": "open_app",
    "category": "windows",
    "description": "Launch any installed Android app, web URL, USB-C DP-In feed, or Blood XR 3D world into a new floating spatial panel.",
    "parameters": {
      "type": "object",
      "properties": {
        "target": {
          "type": "string",
          "description": "Android package name, app display name, URL, 'dp_in', or Blood XR world slug"
        },
        "kind": {
          "type": "string",
          "enum": [
            "android_app",
            "web_panel",
            "dp_in_stream",
            "blood_xr_world",
            "media_player"
          ]
        },
        "slot": {
          "type": "string",
          "enum": [
            "auto",
            "center",
            "left",
            "right",
            "upper",
            "lower",
            "free"
          ]
        },
        "widthMeters": {
          "type": "number",
          "minimum": 0.35,
          "maximum": 4
        },
        "aspectRatio": {
          "type": "number",
          "minimum": 0.5,
          "maximum": 3.2
        },
        "curveDeg": {
          "type": "number",
          "minimum": 0,
          "maximum": 60
        }
      },
      "required": [
        "target"
      ]
    }
  },
  {
    "name": "close_app",
    "category": "windows",
    "description": "Close a specific spatial panel by ID, title, or close all non-pinned windows.",
    "parameters": {
      "type": "object",
      "properties": {
        "windowId": {
          "type": "string"
        },
        "titleMatch": {
          "type": "string"
        },
        "closeAll": {
          "type": "boolean"
        }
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
        "windowId": {
          "type": "string"
        },
        "titleMatch": {
          "type": "string"
        }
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
        "layout": {
          "type": "string",
          "enum": [
            "panoramic_arc",
            "cinema_hero",
            "tiered_wall",
            "carousel_ring",
            "gaming_cockpit",
            "stacked_focus"
          ]
        },
        "radiusMeters": {
          "type": "number",
          "minimum": 1,
          "maximum": 4.5
        },
        "curvatureDeg": {
          "type": "number",
          "minimum": 0,
          "maximum": 60
        }
      },
      "required": [
        "layout"
      ]
    }
  },
  {
    "name": "move_resize_window",
    "category": "windows",
    "description": "Adjust a panel's 3D position, scale, distance, or screen curvature.",
    "parameters": {
      "type": "object",
      "properties": {
        "windowId": {
          "type": "string"
        },
        "x": {
          "type": "number"
        },
        "y": {
          "type": "number"
        },
        "z": {
          "type": "number"
        },
        "scale": {
          "type": "number",
          "minimum": 0.4,
          "maximum": 3
        },
        "curveDeg": {
          "type": "number",
          "minimum": 0,
          "maximum": 60
        }
      },
      "required": [
        "windowId"
      ]
    }
  },
  {
    "name": "pin_window",
    "category": "windows",
    "description": "Pin or unpin a panel to a 6DoF room world anchor or head-follow HUD mode.",
    "parameters": {
      "type": "object",
      "properties": {
        "windowId": {
          "type": "string"
        },
        "anchorMode": {
          "type": "string",
          "enum": [
            "world_6dof",
            "body_follow",
            "head_hud"
          ]
        }
      },
      "required": [
        "windowId",
        "anchorMode"
      ]
    }
  },
  {
    "name": "switch_mode",
    "category": "workspace",
    "description": "Switch Blood Aura's active experience preset (Command Center, IMAX Cinema, Hyper Gaming, Focus Pod, Spatial Sandbox).",
    "parameters": {
      "type": "object",
      "properties": {
        "mode": {
          "type": "string",
          "enum": [
            "command_center",
            "imax_cinema",
            "hyper_gaming",
            "focus_pod",
            "spatial_party"
          ]
        }
      },
      "required": [
        "mode"
      ]
    }
  },
  {
    "name": "set_electrochromic_dimming",
    "category": "hardware",
    "description": "Set XREAL Aura's 5-level electronic electrochromic lens tint (0 = full clear passthrough, 5 = cinema blackout) or auto mode.",
    "parameters": {
      "type": "object",
      "properties": {
        "level": {
          "type": "integer",
          "minimum": 0,
          "maximum": 5
        },
        "auto": {
          "type": "boolean"
        }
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
        "hz": {
          "type": "integer",
          "enum": [
            72,
            90,
            120
          ]
        }
      },
      "required": [
        "hz"
      ]
    }
  },
  {
    "name": "set_display_brightness",
    "category": "hardware",
    "description": "Adjust Micro-OLED luminance (up to 1050 nits peak).",
    "parameters": {
      "type": "object",
      "properties": {
        "percent": {
          "type": "integer",
          "minimum": 5,
          "maximum": 100
        }
      },
      "required": [
        "percent"
      ]
    }
  },
  {
    "name": "media_control",
    "category": "media",
    "description": "Control playback, seek, theater curvature, ambient backlight, and spatial subtitles in Cinema mode.",
    "parameters": {
      "type": "object",
      "properties": {
        "action": {
          "type": "string",
          "enum": [
            "play",
            "pause",
            "toggle",
            "next",
            "previous",
            "seek_forward",
            "seek_back",
            "toggle_subtitles",
            "toggle_ambient_glow"
          ]
        },
        "seconds": {
          "type": "number"
        }
      },
      "required": [
        "action"
      ]
    }
  },
  {
    "name": "audio_control",
    "category": "audio",
    "description": "Control Bose open-ear spatial audio volume, EQ profile, and per-window spatialization.",
    "parameters": {
      "type": "object",
      "properties": {
        "volumePercent": {
          "type": "integer",
          "minimum": 0,
          "maximum": 100
        },
        "mute": {
          "type": "boolean"
        },
        "eqPreset": {
          "type": "string",
          "enum": [
            "bose_spatial",
            "cinema_bass",
            "gaming_footsteps",
            "voice_clarity"
          ]
        },
        "spatialAnchorAudio": {
          "type": "boolean"
        }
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
        "worldId": {
          "type": "string",
          "description": "World identifier: 'blood-aura' (main stage), 'aura-solar', 'aura-zen', 'aura-pulse', 'aura-beats', 'aura-synth', 'aura-tabletop' (chess), 'aura-whiteboard', 'aura-studio3d', 'aura-earth', 'aura-cinema' or 'aura-cyberdeck'"
        },
        "immersive": {
          "type": "boolean",
          "description": "True for Full Space immersion, false for bounded Spatial Container"
        }
      },
      "required": [
        "worldId"
      ]
    }
  },
  {
    "name": "mutate_xr_scene",
    "category": "blood_xr",
    "description": "Live-edit the running Blood XR 3D environment via voice (lighting mood, accent glow, stage geometry, floating widgets).",
    "parameters": {
      "type": "object",
      "properties": {
        "accentColorHex": {
          "type": "string"
        },
        "gridIntensity": {
          "type": "number",
          "minimum": 0,
          "maximum": 1
        },
        "ambientParticles": {
          "type": "boolean"
        },
        "backdrop": {
          "type": "string",
          "enum": [
            "passthrough_clear",
            "crimson_nebula",
            "cyber_deck",
            "midnight_cinema",
            "orbital_ring"
          ]
        }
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
        "dpInEnabled": {
          "type": "boolean"
        },
        "lowLatencyMode": {
          "type": "boolean"
        },
        "fpsOverlay": {
          "type": "boolean"
        },
        "crosshairHud": {
          "type": "boolean"
        }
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
        "voiceId": {
          "type": "string",
          "description": "One of NeuTTS Mini 1's 22 built-in voices (e.g. 'amelia', 'oscar', 'camille', 'haruka') or a cloned voice ID"
        },
        "language": {
          "type": "string",
          "enum": [
            "en",
            "en-GB",
            "fr",
            "de",
            "es",
            "pt",
            "it",
            "ko",
            "zh",
            "ja"
          ]
        },
        "speechRate": {
          "type": "number",
          "minimum": 0.75,
          "maximum": 1.5
        },
        "spatialCaptions": {
          "type": "boolean"
        }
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
        "voiceName": {
          "type": "string"
        },
        "language": {
          "type": "string"
        }
      },
      "required": [
        "voiceName"
      ]
    }
  },
  {
    "name": "save_workspace_snapshot",
    "category": "workspace",
    "description": "Save the current arrangement of unlimited open apps, anchors, dimming, and Blood XR theme as a named recallable space.",
    "parameters": {
      "type": "object",
      "properties": {
        "name": {
          "type": "string"
        }
      },
      "required": [
        "name"
      ]
    }
  },
  {
    "name": "load_workspace_snapshot",
    "category": "workspace",
    "description": "Restore a previously saved named workspace layout.",
    "parameters": {
      "type": "object",
      "properties": {
        "name": {
          "type": "string"
        }
      },
      "required": [
        "name"
      ]
    }
  },
  {
    "name": "recenter_space",
    "category": "hardware",
    "description": "Recenter all floating panels and Blood XR origin to the user's current head orientation.",
    "parameters": {
      "type": "object",
      "properties": {
        "includePinned": {
          "type": "boolean"
        }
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
        "raysVisible": {
          "type": "boolean"
        },
        "palmMenuHand": {
          "type": "string",
          "enum": [
            "left",
            "right",
            "both"
          ]
        },
        "puckTouchpadMode": {
          "type": "string",
          "enum": [
            "laser_pointer",
            "trackpad",
            "scroll_wheel"
          ]
        }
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
        "preset": {
          "type": "string",
          "enum": [
            "blood_crimson",
            "prism_cyan",
            "obsidian_gold",
            "pure_minimal",
            "neon_arcade"
          ]
        },
        "borderGlow": {
          "type": "number",
          "minimum": 0,
          "maximum": 1
        },
        "panelOpacity": {
          "type": "number",
          "minimum": 0.4,
          "maximum": 1
        }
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
        "kind": {
          "type": "string",
          "enum": [
            "photo",
            "clip_15s"
          ]
        }
      },
      "required": [
        "kind"
      ]
    }
  }
];

export const COMMAND_BY_NAME = Object.freeze(
  Object.fromEntries(COMMAND_SCHEMAS.map((command) => [command.name, command])),
);

export const COMMAND_NAMES = Object.freeze(COMMAND_SCHEMAS.map((command) => command.name));

export const COMMAND_CATEGORIES = Object.freeze([
  { id: 'windows', label: 'Windows' },
  { id: 'layout', label: 'Layout' },
  { id: 'workspace', label: 'Workspace' },
  { id: 'hardware', label: 'Hardware' },
  { id: 'media', label: 'Media' },
  { id: 'audio', label: 'Audio' },
  { id: 'blood_xr', label: 'Blood XR' },
  { id: 'gaming', label: 'Gaming' },
  { id: 'voice', label: 'Voice' },
  { id: 'input', label: 'Input' },
  { id: 'ui', label: 'UI' },
]);

export const COMMAND_CATEGORY_IDS = Object.freeze(COMMAND_CATEGORIES.map((category) => category.id));

/** Valid, realistic example arguments for every protocol command. */
export const EXAMPLE_PAYLOADS = Object.freeze({
  open_app: { target: 'vscode', kind: 'web_panel', slot: 'auto' },
  close_app: { closeAll: true },
  focus_window: { titleMatch: 'YouTube' },
  arrange_workspace: { layout: 'panoramic_arc', radiusMeters: 2.4, curvatureDeg: 28 },
  move_resize_window: { windowId: 'panel-01', scale: 1.15, curveDeg: 24 },
  pin_window: { windowId: 'panel-01', anchorMode: 'world_6dof' },
  switch_mode: { mode: 'imax_cinema' },
  set_electrochromic_dimming: { level: 5 },
  set_refresh_rate: { hz: 120 },
  set_display_brightness: { percent: 88 },
  media_control: { action: 'play', seconds: 10 },
  audio_control: { volumePercent: 78, eqPreset: 'cinema_bass', spatialAnchorAudio: true },
  launch_blood_xr_world: { worldId: 'blood-hunt', immersive: true },
  mutate_xr_scene: {
    backdrop: 'crimson_nebula',
    accentColorHex: '#ff2e58',
    gridIntensity: 0.55,
    ambientParticles: true,
  },
  gaming_profile: { dpInEnabled: true, lowLatencyMode: true, fpsOverlay: true, crosshairHud: true },
  set_voice_persona: { voiceId: 'amelia', language: 'en', speechRate: 1.02, spatialCaptions: true },
  start_voice_clone: { voiceName: 'Midnight', language: 'en' },
  save_workspace_snapshot: { name: 'Cinema Night' },
  load_workspace_snapshot: { name: 'Cinema Night' },
  recenter_space: { includePinned: false },
  toggle_hand_rays: { raysVisible: true, palmMenuHand: 'left', puckTouchpadMode: 'laser_pointer' },
  customize_theme: { preset: 'prism_cyan', borderGlow: 0.72, panelOpacity: 0.62 },
  list_open_windows: {},
  capture_spatial_moment: { kind: 'photo' },
});

const COMMAND_SEARCH_ALIASES = {
  open_app: 'launch spawn start app browser url website panel',
  close_app: 'kill dismiss remove quit window panel close all',
  focus_window: 'center centre bring front sweet spot 70 fov',
  arrange_workspace: 'layout arc cinema hero tiered wall carousel ring gaming cockpit stacked focus',
  move_resize_window: 'move resize scale position curve bend distance depth',
  pin_window: 'anchor pin unpin 6dof hud world follow',
  switch_mode: 'preset command center imax cinema hyper gaming focus pod spatial sandbox party',
  set_electrochromic_dimming: 'lens tint dim blackout sunglasses shade electrochromic auto',
  set_refresh_rate: 'hz hertz fps 72 90 120 display',
  set_display_brightness: 'nits luminance bright screen oled',
  media_control: 'play pause next previous seek subtitles ambient glow cinema video',
  audio_control: 'volume mute eq bass bose spatial speakers footsteps',
  launch_blood_xr_world: 'blood xr world game 3d experience full space immersive',
  mutate_xr_scene: 'scene lighting accent glow particles backdrop grid world theme',
  gaming_profile: 'game gaming console dp in low latency fps overlay crosshair hud controller',
  set_voice_persona: 'voice speaker language speech rate captions persona tts',
  start_voice_clone: 'clone record sample 5 8 seconds custom voice mtv',
  save_workspace_snapshot: 'save snapshot workspace layout preset',
  load_workspace_snapshot: 'restore load snapshot workspace layout',
  recenter_space: 'recenter reset origin head orientation panels',
  toggle_hand_rays: 'hands hand rays pinch palm radial menu puck touchpad trackpad cursor',
  customize_theme: 'theme color palette glass glow opacity chrome presets',
  list_open_windows: 'list inventory panels windows telemetry state',
  capture_spatial_moment: 'screenshot photo clip capture camera recording',
};

// ─────────────────────────────────────────────────────────────────────────────
// 3. Pure helpers (importable in Node without a DOM)
// ─────────────────────────────────────────────────────────────────────────────

function cloneJson(value) {
  return value === undefined ? undefined : JSON.parse(JSON.stringify(value));
}

export function normalizeSearchText(value) {
  return String(value ?? '')
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, ' ')
    .trim();
}

function searchHaystack(command) {
  const alias = COMMAND_SEARCH_ALIASES[command.name] || '';
  const params = JSON.stringify(command.parameters || {});
  const example = JSON.stringify(EXAMPLE_PAYLOADS[command.name] || {});
  return normalizeSearchText(`${command.name} ${command.category} ${command.description} ${params} ${example} ${alias}`);
}

const SEARCH_HAYSTACKS = new Map(COMMAND_SCHEMAS.map((command) => [command.name, searchHaystack(command)]));

/**
 * Filter the 24 protocol commands by category and/or keyword query.
 * Every whitespace-separated query token must match name, category,
 * description, JSON schema, example payload or built-in aliases.
 * @param {{category?: string, query?: string}} [filters]
 */
export function filterCommands(filters = {}) {
  const rawCategory = filters.category == null ? 'all' : String(filters.category).toLowerCase();
  const category = rawCategory === '' ? 'all' : rawCategory;
  if (category !== 'all' && !COMMAND_CATEGORY_IDS.includes(category)) return [];
  const tokens = normalizeSearchText(filters.query).split(' ').filter(Boolean);
  return COMMAND_SCHEMAS.filter((command) => {
    if (category !== 'all' && command.category !== category) return false;
    if (!tokens.length) return true;
    const haystack = SEARCH_HAYSTACKS.get(command.name) || '';
    return tokens.every((token) => haystack.includes(token));
  });
}

/** Exact OpenAI Responses API function-tool object for one command. */
export function buildToolSchema(name) {
  const command = COMMAND_BY_NAME[name];
  if (!command) return null;
  return {
    type: 'function',
    name: command.name,
    description: command.description,
    parameters: cloneJson(command.parameters),
  };
}

/** Example `{ name, arguments }` payload used by the explorer's copy + Run Live actions. */
export function buildExampleCall(name) {
  if (!COMMAND_BY_NAME[name]) return null;
  const payload = EXAMPLE_PAYLOADS[name] || {};
  return { name, arguments: cloneJson(payload) };
}

/**
 * Fire one protocol command at a SpatialWorld-compatible simulator.
 * Missing worlds return a failed record instead of throwing so the UI can explain.
 */
export function executeExample(world, name, args, source = 'architecture-explorer') {
  if (!COMMAND_BY_NAME[name]) throw new Error(`Unknown Blood Aura command "${name}".`);
  const payload = cloneJson(args === undefined ? EXAMPLE_PAYLOADS[name] || {} : args);
  if (!world || typeof world.execute !== 'function') {
    return {
      seq: null,
      name,
      args: payload,
      ok: false,
      message: 'Live world simulator is not attached. Mount with mountArchitectureExplorer(el, { world }).',
      error: 'missing-world',
      result: null,
      source,
      at: Date.now(),
    };
  }
  return world.execute(name, payload, { source });
}

export function categoryCounts() {
  const counts = { all: COMMAND_SCHEMAS.length };
  for (const id of COMMAND_CATEGORY_IDS) counts[id] = 0;
  for (const command of COMMAND_SCHEMAS) counts[command.category] = (counts[command.category] || 0) + 1;
  return counts;
}

// ─────────────────────────────────────────────────────────────────────────────
// 4. DOM rendering helpers
// ─────────────────────────────────────────────────────────────────────────────

function escapeHtml(value) {
  return String(value ?? '').replace(/[&<>"']/g, (ch) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[ch]);
}

function escapeAttr(value) {
  return escapeHtml(value);
}

function closestFromEvent(event, selector) {
  const target = event?.target;
  if (target && typeof target.closest === 'function') return target.closest(selector);
  return null;
}

async function copyToClipboard(text) {
  try {
    if (typeof navigator !== 'undefined' && navigator.clipboard?.writeText) {
      await navigator.clipboard.writeText(text);
      return true;
    }
  } catch {
    /* fall through to execCommand */
  }
  try {
    if (typeof document === 'undefined') return false;
    const area = document.createElement('textarea');
    area.value = text;
    area.setAttribute('readonly', '');
    area.style.position = 'fixed';
    area.style.top = '-1000px';
    area.style.opacity = '0';
    document.body.appendChild(area);
    area.select();
    const ok = document.execCommand('copy');
    area.remove();
    return ok;
  } catch {
    return false;
  }
}

function parameterCount(command) {
  return Object.keys(command?.parameters?.properties || {}).length;
}

function copyFeedback(button, ok) {
  const original = button.dataset.copyLabel || button.textContent;
  button.dataset.copyLabel = original;
  button.textContent = ok ? 'Copied ✓' : 'Copy failed';
  button.classList.toggle('is-copied', ok);
  button.classList.toggle('is-copy-failed', !ok);
  if (button._copyTimer) clearTimeout(button._copyTimer);
  button._copyTimer = setTimeout(() => {
    if (!button.isConnected) return;
    button.textContent = button.dataset.copyLabel || original;
    button.classList.remove('is-copied', 'is-copy-failed');
  }, 1500);
}

// ─────────────────────────────────────────────────────────────────────────────
// 5. Mounted explorer
// ─────────────────────────────────────────────────────────────────────────────

let mountSequence = 0;

class ArchitectureExplorer {
  constructor(containerEl, options = {}) {
    this.container = containerEl;
    this.options = options;
    this.instanceId = `arch-${++mountSequence}`;
    this.world = options.world || (typeof window !== 'undefined' && window.__bloodAura?.world) || null;
    this.selectedLayerId = LAYERS[0].id;
    this.selectedCategory = 'all';
    this.searchQuery = '';
    this.selectedCommandName = COMMAND_SCHEMAS[0].name;
    this._renderedCommandName = null;
    this.lastRun = null;
    this._listeners = [];
    this._unsubscribeWorld = null;
    this._destroyed = false;

    this.container.innerHTML = this._shellHtml();
    this.root = this.container.querySelector('.arch-explorer') || this.container;
    this.el = {
      stack: this.root.querySelector('[data-arch-stack]'),
      layerDetail: this.root.querySelector('[data-arch-layer-detail]'),
      categories: this.root.querySelector('[data-arch-categories]'),
      search: this.root.querySelector('[data-arch-search]'),
      searchClear: this.root.querySelector('[data-action="clear-search"]'),
      resultsMeta: this.root.querySelector('[data-arch-results-meta]'),
      commandList: this.root.querySelector('[data-arch-command-list]'),
      commandDetail: this.root.querySelector('[data-arch-command-detail]'),
      liveMain: this.root.querySelector('[data-arch-live-main]'),
      liveMeta: this.root.querySelector('[data-arch-live-meta]'),
    };

    this._boundClick = this._handleClick.bind(this);
    this._boundInput = this._handleInput.bind(this);
    this._boundKeydown = this._handleKeydown.bind(this);
    this.root.addEventListener('click', this._boundClick);
    this.root.addEventListener('input', this._boundInput);
    this.root.addEventListener('keydown', this._boundKeydown);
    this._listeners.push(['click', this._boundClick], ['input', this._boundInput], ['keydown', this._boundKeydown]);

    this._connectWorld();
    this._renderAll();
  }

  _shellHtml() {
    const id = this.instanceId;
    return `
      <div class="arch-explorer" data-arch-explorer data-live="off">
        <div class="arch-aurora" aria-hidden="true"></div>
        <header class="arch-head">
          <div class="arch-head-copy">
            <p class="arch-eyebrow"><span class="arch-pulse" aria-hidden="true"></span> SYSTEM ARCHITECTURE <span class="arch-slash">/</span> LIVE 24-TOOL PROTOCOL</p>
            <h2 class="arch-title">Six layers. One spatial OS. <span class="arch-grad">Every tool live.</span></h2>
            <p class="arch-lede">Click any layer to open its latency budget, memory footprint, exact repo paths and a real source excerpt. Then search or filter all 24 OpenAI-compatible spatial tools, inspect their exact JSON schema, copy a payload and fire it against the live simulator.</p>
          </div>
          <aside class="arch-live-card" aria-label="Live simulator telemetry">
            <span class="arch-live-label"><span class="arch-live-dot" aria-hidden="true"></span> LIVE SIMULATOR</span>
            <strong data-arch-live-main>Checking world…</strong>
            <span data-arch-live-meta>Waiting for telemetry</span>
          </aside>
        </header>

        <div class="arch-stat-row" aria-label="Explorer summary">
          <span class="arch-stat"><b>6</b> stack layers</span>
          <span class="arch-stat"><b>24</b> protocol tools</span>
          <span class="arch-stat"><b>11</b> categories</span>
          <span class="arch-stat"><b>70°</b> FOV</span>
          <span class="arch-stat"><b>120 Hz</b> target</span>
          <span class="arch-stat"><b>0</b> client secrets</span>
        </div>

        <section class="arch-section" aria-labelledby="${id}-stack-title">
          <div class="arch-section-head">
            <div>
              <p class="arch-kicker">01 / HARDWARE → SOFTWARE STACK</p>
              <h3 class="arch-section-title" id="${id}-stack-title">Interactive System Architecture</h3>
            </div>
            <p class="arch-section-note">Click a layer to open its budget, paths and source.</p>
          </div>
          <div class="arch-stack-layout">
            <div class="arch-stack" role="tablist" aria-label="Blood Aura system layers" aria-orientation="vertical" data-arch-stack></div>
            <article class="arch-layer-detail arch-glass" id="${id}-layer-panel" role="tabpanel" data-arch-layer-detail></article>
          </div>
        </section>

        <section class="arch-section" aria-labelledby="${id}-protocol-title">
          <div class="arch-section-head">
            <div>
              <p class="arch-kicker">02 / SHARED PROTOCOL · v${PROTOCOL_SCHEMA_VERSION}</p>
              <h3 class="arch-section-title" id="${id}-protocol-title">24-Command Spatial Protocol Explorer</h3>
            </div>
            <p class="arch-section-note">Filter, search, inspect the exact OpenAI tool schema and run each tool live.</p>
          </div>

          <div class="arch-toolbar arch-glass">
            <div class="arch-search">
              <svg class="arch-search-icon" viewBox="0 0 24 24" width="18" height="18" aria-hidden="true" focusable="false"><path fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" d="m20 20-4.2-4.2M10.5 18a7.5 7.5 0 1 1 0-15 7.5 7.5 0 0 1 0 15Z"/></svg>
              <label class="arch-sr-only" for="${id}-search">Search the 24 spatial protocol commands</label>
              <input id="${id}-search" class="arch-search-input" type="search" data-arch-search placeholder="Search 24 tools — name, category, parameter, keyword…" autocomplete="off" spellcheck="false" />
              <button type="button" class="arch-search-clear" data-action="clear-search" aria-label="Clear search" hidden>×</button>
            </div>
            <div class="arch-categories" role="group" aria-label="Filter commands by category" data-arch-categories></div>
          </div>

          <p class="arch-results-meta" role="status" aria-live="polite" data-arch-results-meta></p>

          <div class="arch-protocol-grid">
            <div class="arch-command-list arch-glass" role="group" aria-label="Spatial protocol commands" data-arch-command-list></div>
            <article class="arch-command-detail arch-glass" data-arch-command-detail></article>
          </div>
        </section>
      </div>
    `;
  }

  _connectWorld() {
    if (!this.world || typeof this.world.subscribe !== 'function') return;
    const unsubscribe = this.world.subscribe(() => {
      if (this._destroyed) return;
      this._renderLiveStatus();
    });
    if (typeof unsubscribe === 'function') this._unsubscribeWorld = unsubscribe;
  }

  _renderAll() {
    this._renderLayerStack();
    this._syncLayerButtons();
    this._renderLayerDetail();
    this._renderCategories();
    this._renderLiveStatus();
    this._updateSearchClear();
    this._refreshCommandView({ forceDetail: true });
  }

  // ── Layer stack ───────────────────────────────────────────────────────────

  _renderLayerStack() {
    if (!this.el.stack) return;
    const id = this.instanceId;
    this.el.stack.innerHTML = LAYERS.map((layer, index) => {
      const active = layer.id === this.selectedLayerId;
      return `
        <button type="button" class="arch-layer-btn${active ? ' is-active' : ''}" id="${id}-layer-${escapeAttr(layer.id)}" data-layer-id="${escapeAttr(layer.id)}" role="tab" aria-selected="${active}" aria-controls="${id}-layer-panel" tabindex="${active ? '0' : '-1'}">
          <span class="arch-layer-node" aria-hidden="true">${String(index + 1).padStart(2, '0')}</span>
          <span class="arch-layer-copy">
            <span class="arch-layer-kicker">${escapeHtml(layer.kicker)}</span>
            <span class="arch-layer-name">${escapeHtml(layer.name)}</span>
          </span>
          <span class="arch-layer-metric">${escapeHtml(layer.shortMetric)}</span>
        </button>
      `;
    }).join('');
  }

  _syncLayerButtons() {
    if (!this.el.stack) return;
    for (const button of this.el.stack.querySelectorAll('[data-layer-id]')) {
      const active = button.dataset.layerId === this.selectedLayerId;
      button.classList.toggle('is-active', active);
      button.setAttribute('aria-selected', String(active));
      button.tabIndex = active ? 0 : -1;
    }
    const panel = this.el.layerDetail;
    if (panel) {
      const activeButton = this.el.stack.querySelector(`[data-layer-id="${this.selectedLayerId}"]`);
      if (activeButton?.id) panel.setAttribute('aria-labelledby', activeButton.id);
    }
  }

  _renderLayerDetail() {
    if (!this.el.layerDetail) return;
    const layer = LAYERS.find((item) => item.id === this.selectedLayerId) || LAYERS[0];
    if (!layer) return;
    const position = LAYERS.findIndex((item) => item.id === layer.id) + 1;
    const metrics = (layer.metrics || [])
      .map((metric) => `<div class="arch-metric"><dt>${escapeHtml(metric.label)}</dt><dd>${escapeHtml(metric.value)}</dd></div>`)
      .join('');
    const paths = (layer.paths || [])
      .map((repoPath) => `<li><span class="arch-path-dot" aria-hidden="true"></span><code>${escapeHtml(repoPath)}</code></li>`)
      .join('');
    const excerpt = layer.excerpt || { path: '', language: '', code: '' };
    const badge = [excerpt.language, excerpt.lines ? `L${excerpt.lines}` : ''].filter(Boolean).join(' · ');
    this.el.layerDetail.innerHTML = `
      <div class="arch-detail-topline">
        <span class="arch-detail-index">LAYER ${String(position).padStart(2, '0')} / ${String(LAYERS.length).padStart(2, '0')}</span>
        <span class="arch-cat" data-cat="hardware">${escapeHtml(layer.kicker)}</span>
      </div>
      <div class="arch-layer-heading">
        <span class="arch-layer-badge" aria-hidden="true">${String(position).padStart(2, '0')}</span>
        <div>
          <h4 class="arch-detail-title">${escapeHtml(layer.name)}</h4>
          <p class="arch-detail-sub">${escapeHtml(layer.summary)}</p>
        </div>
      </div>
      <p class="arch-layer-desc">${escapeHtml(layer.description)}</p>
      <div class="arch-budget-grid">
        <div class="arch-budget-card">
          <span class="arch-budget-label"><span class="arch-budget-dot" aria-hidden="true"></span> Latency budget</span>
          <p class="arch-budget-value">${escapeHtml(layer.latencyBudget)}</p>
        </div>
        <div class="arch-budget-card">
          <span class="arch-budget-label"><span class="arch-budget-dot arch-budget-dot-alt" aria-hidden="true"></span> Memory footprint</span>
          <p class="arch-budget-value">${escapeHtml(layer.memoryFootprint)}</p>
        </div>
      </div>
      <dl class="arch-metrics">${metrics}</dl>
      <div class="arch-block">
        <div class="arch-block-head">
          <h5>Exact repo paths</h5>
          <span class="arch-block-badge">${(layer.paths || []).length} files</span>
        </div>
        <ul class="arch-path-list">${paths}</ul>
      </div>
      <div class="arch-block">
        <div class="arch-block-head">
          <h5>Real code excerpt</h5>
          <span class="arch-block-badge">${escapeHtml(badge)}</span>
        </div>
        <div class="arch-code">
          <div class="arch-code-bar">
            <span class="arch-code-dots" aria-hidden="true"><i></i><i></i><i></i></span>
            <code class="arch-code-path">${escapeHtml(excerpt.path)}</code>
          </div>
          <pre tabindex="0"><code>${escapeHtml(excerpt.code)}</code></pre>
        </div>
      </div>
    `;
  }

  // ── Live world status ─────────────────────────────────────────────────────

  _renderLiveStatus() {
    if (!this.root) return;
    const attached = Boolean(this.world && typeof this.world.execute === 'function');
    this.root.dataset.live = attached ? 'on' : 'off';
    if (!this.el.liveMain || !this.el.liveMeta) return;
    if (!attached) {
      this.el.liveMain.textContent = this.world ? 'World simulator not ready' : 'World simulator not attached';
      this.el.liveMeta.textContent = 'Pass { world } to mountArchitectureExplorer()';
      return;
    }
    const mode = MODE_BY_ID[this.world.mode]?.label || this.world.mode || 'Command Center';
    const layout = LAYOUT_BY_ID[this.world.layout]?.label || this.world.layout || 'Panoramic Arc';
    const panels = Array.isArray(this.world.windows) ? this.world.windows.length : 0;
    const hz = this.world.refreshHz ?? 90;
    const dim = this.world.dimming ?? 2;
    const dimLabel = DIM_LABELS[dim] || '';
    this.el.liveMain.textContent = mode;
    this.el.liveMeta.textContent = `${panels} panel${panels === 1 ? '' : 's'} · ${hz} Hz · dim ${dim}/5${dimLabel ? ` (${dimLabel})` : ''} · ${layout}`;
  }

  _worldAfterLine() {
    if (!this.world || typeof this.world.execute !== 'function') return '';
    const panels = Array.isArray(this.world.windows) ? this.world.windows.length : 0;
    const mode = MODE_BY_ID[this.world.mode]?.label || this.world.mode || '—';
    return `${mode} · ${panels} panel${panels === 1 ? '' : 's'} · ${this.world.refreshHz ?? 90} Hz · dim ${this.world.dimming ?? 0}/5`;
  }

  // ── Protocol explorer ─────────────────────────────────────────────────────

  _renderCategories() {
    if (!this.el.categories) return;
    const counts = categoryCounts();
    const items = [{ id: 'all', label: 'All tools' }, ...COMMAND_CATEGORIES];
    this.el.categories.innerHTML = items.map((category) => {
      const active = category.id === this.selectedCategory;
      const count = counts[category.id] || 0;
      return `
        <button type="button" class="arch-chip${active ? ' is-active' : ''}" data-category="${escapeAttr(category.id)}" aria-pressed="${active}">
          <span>${escapeHtml(category.label)}</span><b>${count}</b>
        </button>
      `;
    }).join('');
  }

  _syncCategoryButtons() {
    if (!this.el.categories) return;
    for (const button of this.el.categories.querySelectorAll('[data-category]')) {
      const active = button.dataset.category === this.selectedCategory;
      button.classList.toggle('is-active', active);
      button.setAttribute('aria-pressed', String(active));
    }
  }

  _visibleCommands() {
    return filterCommands({ category: this.selectedCategory, query: this.searchQuery });
  }

  _refreshCommandView({ forceDetail = false } = {}) {
    const visible = this._visibleCommands();
    if (!visible.some((command) => command.name === this.selectedCommandName)) {
      this.selectedCommandName = visible[0]?.name || null;
    }
    this._renderCommandList(visible);
    this._renderResultsMeta(visible);
    if (forceDetail || this._renderedCommandName !== this.selectedCommandName) {
      this._renderCommandDetail();
    } else {
      this._syncCommandCards();
    }
  }

  _renderCommandList(visible) {
    if (!this.el.commandList) return;
    if (!visible.length) {
      this.el.commandList.innerHTML = `
        <div class="arch-empty">
          <span class="arch-empty-glyph" aria-hidden="true">∅</span>
          <strong>No tools match.</strong>
          <p>Try “voice”, “theme”, “layout” or clear the filters to see all 24 tools.</p>
          <button type="button" class="arch-btn arch-btn-sm" data-action="clear-filters">Clear filters</button>
        </div>
      `;
      return;
    }
    this.el.commandList.innerHTML = visible.map((command) => {
      const active = command.name === this.selectedCommandName;
      const count = parameterCount(command);
      return `
        <button type="button" class="arch-command-card${active ? ' is-active' : ''}" data-command="${escapeAttr(command.name)}" data-cat="${escapeAttr(command.category)}" aria-pressed="${active}">
          <span class="arch-command-card-top">
            <code class="arch-command-id">${escapeHtml(command.name)}</code>
            <span class="arch-cat" data-cat="${escapeAttr(command.category)}">${escapeHtml(command.category)}</span>
          </span>
          <span class="arch-command-desc">${escapeHtml(command.description)}</span>
          <span class="arch-command-card-foot">
            <span>${count} parameter${count === 1 ? '' : 's'}</span>
            <span class="arch-command-run-hint">${active ? 'Selected' : 'Inspect →'}</span>
          </span>
        </button>
      `;
    }).join('');
  }

  _syncCommandCards() {
    if (!this.el.commandList) return;
    for (const card of this.el.commandList.querySelectorAll('[data-command]')) {
      const active = card.dataset.command === this.selectedCommandName;
      card.classList.toggle('is-active', active);
      card.setAttribute('aria-pressed', String(active));
      const hint = card.querySelector('.arch-command-run-hint');
      if (hint) hint.textContent = active ? 'Selected' : 'Inspect →';
    }
  }

  _renderResultsMeta(visible) {
    if (!this.el.resultsMeta) return;
    const total = COMMAND_SCHEMAS.length;
    const category = COMMAND_CATEGORIES.find((item) => item.id === this.selectedCategory);
    const query = this.searchQuery.trim();
    const bits = [`Showing ${visible.length} of ${total} command${total === 1 ? '' : 's'}`];
    bits.push(category ? `category: ${category.label}` : 'category: all');
    if (query) bits.push(`search: “${query}”`);
    if (!visible.length) bits.push('no matches');
    this.el.resultsMeta.textContent = bits.join(' · ');
  }

  _renderCommandDetail() {
    if (!this.el.commandDetail) return;
    const command = COMMAND_BY_NAME[this.selectedCommandName];
    if (!command) {
      this._renderedCommandName = null;
      this.el.commandDetail.innerHTML = `
        <div class="arch-empty arch-empty-detail">
          <span class="arch-empty-glyph" aria-hidden="true">∅</span>
          <strong>No command selected.</strong>
          <p>Adjust the search or category filter to bring a spatial tool back into view.</p>
          <button type="button" class="arch-btn arch-btn-sm" data-action="clear-filters">Clear filters</button>
        </div>
      `;
      return;
    }

    this._renderedCommandName = command.name;
    const index = COMMAND_SCHEMAS.findIndex((item) => item.name === command.name) + 1;
    const schema = buildToolSchema(command.name);
    const exampleCall = buildExampleCall(command.name);
    const required = command.parameters?.required || [];
    const count = parameterCount(command);
    const toolCode = JSON.stringify(schema, null, 2);
    const exampleCode = JSON.stringify(exampleCall, null, 2);
    const hint = command.name === 'load_workspace_snapshot'
      ? '<p class="arch-run-note">Tip: click <code>save_workspace_snapshot</code> first so “Cinema Night” exists in the live world.</p>'
      : '';

    this.el.commandDetail.innerHTML = `
      <div class="arch-command-head">
        <div>
          <p class="arch-kicker">OPENAI RESPONSES FUNCTION TOOL · ${String(index).padStart(2, '0')} / ${COMMAND_SCHEMAS.length}</p>
          <h4 class="arch-command-title"><code>${escapeHtml(command.name)}</code></h4>
        </div>
        <div class="arch-command-actions">
          <button type="button" class="arch-btn arch-btn-primary" data-action="run-live"><span class="arch-btn-icon" aria-hidden="true">▶</span> Run Live</button>
          <button type="button" class="arch-btn" data-action="copy-example">Copy Example</button>
        </div>
      </div>
      <div class="arch-command-meta">
        <span class="arch-cat" data-cat="${escapeAttr(command.category)}">${escapeHtml(command.category)}</span>
        <span class="arch-meta-chip">${count} parameter${count === 1 ? '' : 's'}</span>
        <span class="arch-meta-chip">${required.length ? `required: ${escapeHtml(required.join(', '))}` : 'no required fields'}</span>
        <span class="arch-meta-chip">world.execute()</span>
      </div>
      <p class="arch-command-long">${escapeHtml(command.description)}</p>
      ${hint}
      <div class="arch-code-grid">
        <div class="arch-code-block">
          <div class="arch-block-head">
            <h5>OpenAI JSON Tool Schema</h5>
            <div class="arch-block-tools">
              <span class="arch-block-badge">Responses API</span>
              <button type="button" class="arch-mini-btn" data-action="copy-schema">Copy Schema</button>
            </div>
          </div>
          <div class="arch-code">
            <div class="arch-code-bar">
              <span class="arch-code-dots" aria-hidden="true"><i></i><i></i><i></i></span>
              <code class="arch-code-path">tools[${index - 1}] · ${escapeHtml(command.name)}</code>
            </div>
            <pre tabindex="0"><code>${escapeHtml(toolCode)}</code></pre>
          </div>
        </div>
        <div class="arch-code-block">
          <div class="arch-block-head">
            <h5>Example Payload</h5>
            <div class="arch-block-tools">
              <span class="arch-block-badge">exact · copy &amp; run</span>
              <button type="button" class="arch-mini-btn" data-action="copy-example">Copy Example</button>
            </div>
          </div>
          <div class="arch-code">
            <div class="arch-code-bar">
              <span class="arch-code-dots" aria-hidden="true"><i></i><i></i><i></i></span>
              <code class="arch-code-path">function_call · ${escapeHtml(command.name)}</code>
            </div>
            <pre tabindex="0" data-example-code><code>${escapeHtml(exampleCode)}</code></pre>
          </div>
        </div>
      </div>
      <div class="arch-result" data-arch-result data-state="idle">
        <div class="arch-result-head">
          <div class="arch-result-title"><span class="arch-result-dot" aria-hidden="true"></span><h5>Live Result</h5></div>
          <span class="arch-result-badge" data-arch-result-badge role="status" aria-live="polite">idle</span>
        </div>
        <div class="arch-result-body" data-arch-result-body></div>
      </div>
      <p class="arch-run-note">Run Live fires <code>world.execute("${escapeHtml(command.name)}", arguments, { source: "architecture-explorer" })</code> against the live <code>SpatialWorld</code>.</p>
    `;
    this._renderResult();
  }

  _renderResult() {
    const resultEl = this.el.commandDetail?.querySelector('[data-arch-result]');
    if (!resultEl) return;
    const badge = resultEl.querySelector('[data-arch-result-badge]');
    const body = resultEl.querySelector('[data-arch-result-body]');
    if (!badge || !body) return;
    const command = COMMAND_BY_NAME[this.selectedCommandName];
    const run = this.lastRun && this.lastRun.commandName === this.selectedCommandName ? this.lastRun : null;

    if (!run) {
      resultEl.dataset.state = 'idle';
      badge.textContent = 'idle';
      body.innerHTML = `<p class="arch-result-placeholder">Press <b>Run Live</b> to fire <code>${escapeHtml(command?.name || '')}</code> into the live <code>SpatialWorld</code> simulator. The full tool record and mutated world state come back here.</p>`;
      return;
    }

    const record = run.record || {};
    const ok = record.ok !== false;
    resultEl.dataset.state = ok ? 'ok' : 'error';
    badge.textContent = ok ? 'ok' : 'error';
    const meta = [];
    if (record.seq != null) meta.push(`seq #${record.seq}`);
    if (Number.isFinite(run.elapsedMs)) meta.push(`${run.elapsedMs < 0.01 ? '<0.01' : run.elapsedMs.toFixed(2)} ms`);
    meta.push(`source ${record.source || 'architecture-explorer'}`);
    const worldLine = this._worldAfterLine();
    const recordJson = JSON.stringify(record, null, 2);
    body.innerHTML = `
      <p class="arch-result-message ${ok ? 'is-ok' : 'is-error'}">
        <span class="arch-result-mark" aria-hidden="true">${ok ? '✓' : '✕'}</span>
        <span>${escapeHtml(record.message || record.error || (ok ? 'Command applied.' : 'Command failed.'))}</span>
      </p>
      <div class="arch-result-meta">${escapeHtml(meta.join(' · '))}${worldLine ? ` · ${escapeHtml(worldLine)}` : ''}</div>
      <pre class="arch-result-json" tabindex="0"><code>${escapeHtml(recordJson)}</code></pre>
    `;
  }

  // ── Event handlers ────────────────────────────────────────────────────────

  _handleClick(event) {
    const layerButton = closestFromEvent(event, '[data-layer-id]');
    if (layerButton) {
      this.selectLayer(layerButton.dataset.layerId);
      return;
    }
    const commandButton = closestFromEvent(event, '[data-command]');
    if (commandButton) {
      this.selectCommand(commandButton.dataset.command);
      return;
    }
    const categoryButton = closestFromEvent(event, '[data-category]');
    if (categoryButton) {
      this.setCategory(categoryButton.dataset.category);
      return;
    }
    const actionEl = closestFromEvent(event, '[data-action]');
    if (!actionEl) return;
    const action = actionEl.dataset.action;
    if (action === 'run-live') {
      this.runCommand(this.selectedCommandName);
    } else if (action === 'copy-example') {
      this._copyFromButton(actionEl, 'example');
    } else if (action === 'copy-schema') {
      this._copyFromButton(actionEl, 'schema');
    } else if (action === 'clear-search') {
      this.setSearch('');
      this.el.search?.focus();
    } else if (action === 'clear-filters') {
      this.searchQuery = '';
      if (this.el.search) this.el.search.value = '';
      this.selectedCategory = 'all';
      this._updateSearchClear();
      this._syncCategoryButtons();
      this._refreshCommandView({ forceDetail: true });
    }
  }

  _handleInput(event) {
    const target = event?.target;
    if (target && typeof target.matches === 'function' && target.matches('[data-arch-search]')) {
      this.setSearch(target.value);
    }
  }

  _handleKeydown(event) {
    const target = event?.target;
    const key = event.key;
    const layerButton = closestFromEvent(event, '[data-layer-id]');
    if (layerButton && ['ArrowDown', 'ArrowUp', 'Home', 'End'].includes(key)) {
      event.preventDefault();
      const current = Math.max(0, LAYERS.findIndex((layer) => layer.id === this.selectedLayerId));
      let next = current;
      if (key === 'ArrowDown') next = (current + 1) % LAYERS.length;
      if (key === 'ArrowUp') next = (current - 1 + LAYERS.length) % LAYERS.length;
      if (key === 'Home') next = 0;
      if (key === 'End') next = LAYERS.length - 1;
      const layer = LAYERS[next];
      this.selectLayer(layer.id);
      this.el.stack?.querySelector(`[data-layer-id="${layer.id}"]`)?.focus();
      return;
    }
    const commandCard = closestFromEvent(event, '[data-command]');
    if (commandCard && ['ArrowDown', 'ArrowUp', 'Home', 'End'].includes(key)) {
      const cards = [...(this.el.commandList?.querySelectorAll('[data-command]') || [])];
      if (!cards.length) return;
      event.preventDefault();
      const current = Math.max(0, cards.indexOf(commandCard));
      let next = current;
      if (key === 'ArrowDown') next = (current + 1) % cards.length;
      if (key === 'ArrowUp') next = (current - 1 + cards.length) % cards.length;
      if (key === 'Home') next = 0;
      if (key === 'End') next = cards.length - 1;
      const nextCard = cards[next];
      this.selectCommand(nextCard.dataset.command);
      nextCard.focus();
      return;
    }
    if (target && typeof target.matches === 'function' && target.matches('[data-arch-search]') && key === 'Escape' && this.searchQuery) {
      event.preventDefault();
      this.setSearch('');
    }
  }

  // ── Copy + run ────────────────────────────────────────────────────────────

  _copyTextFor(kind) {
    if (!this.selectedCommandName) return '';
    if (kind === 'schema') {
      const schema = buildToolSchema(this.selectedCommandName);
      return schema ? JSON.stringify(schema, null, 2) : '';
    }
    const call = buildExampleCall(this.selectedCommandName);
    return call ? JSON.stringify(call, null, 2) : '';
  }

  async _copyFromButton(button, kind) {
    const text = this._copyTextFor(kind);
    if (!text) return;
    const copied = await copyToClipboard(text);
    if (!this._destroyed && button?.isConnected !== false) copyFeedback(button, copied);
  }

  // ── Public controller methods ─────────────────────────────────────────────

  selectLayer(id) {
    if (!LAYERS.some((layer) => layer.id === id)) return false;
    this.selectedLayerId = id;
    this._syncLayerButtons();
    this._renderLayerDetail();
    return true;
  }

  setCategory(category) {
    const next = COMMAND_CATEGORY_IDS.includes(String(category)) ? String(category) : 'all';
    this.selectedCategory = next;
    this._syncCategoryButtons();
    this._refreshCommandView({ forceDetail: false });
    return this.selectedCategory;
  }

  setSearch(query) {
    this.searchQuery = String(query ?? '');
    if (this.el.search && this.el.search.value !== this.searchQuery) this.el.search.value = this.searchQuery;
    this._updateSearchClear();
    this._refreshCommandView({ forceDetail: false });
    return this.searchQuery;
  }

  selectCommand(name) {
    if (!COMMAND_BY_NAME[name]) return false;
    const visible = this._visibleCommands();
    if (!visible.some((command) => command.name === name)) {
      // Reveal a command even if the current filters hide it.
      this.selectedCategory = 'all';
      this.searchQuery = '';
      if (this.el.search) this.el.search.value = '';
      this._updateSearchClear();
      this._syncCategoryButtons();
      this._renderCommandList(this._visibleCommands());
      this._renderResultsMeta(this._visibleCommands());
    }
    if (this.selectedCommandName === name && this._renderedCommandName === name) return true;
    this.selectedCommandName = name;
    this._syncCommandCards();
    this._renderCommandDetail();
    return true;
  }

  runCommand(name = this.selectedCommandName) {
    if (!COMMAND_BY_NAME[name]) return null;
    const args = cloneJson(EXAMPLE_PAYLOADS[name] || {});
    const started = typeof performance !== 'undefined' && typeof performance.now === 'function' ? performance.now() : Date.now();
    let record;
    try {
      record = executeExample(this.world, name, args, 'architecture-explorer');
    } catch (error) {
      const message = error instanceof Error ? error.message : String(error);
      record = {
        seq: null,
        name,
        args,
        ok: false,
        message,
        error: message,
        result: null,
        source: 'architecture-explorer',
        at: Date.now(),
      };
    }
    const ended = typeof performance !== 'undefined' && typeof performance.now === 'function' ? performance.now() : Date.now();
    const elapsedMs = Math.max(0, ended - started);
    this.lastRun = { commandName: name, args, record, elapsedMs, at: Date.now() };

    if (this.selectedCommandName !== name) {
      this.selectedCommandName = name;
      this._syncCommandCards();
      this._renderCommandDetail();
    } else {
      this._renderResult();
    }
    this._renderLiveStatus();
    try {
      this.options.onRun?.(record, { name, args, elapsedMs });
    } catch {
      /* optional observer must never break the explorer */
    }
    return record;
  }

  getState() {
    return {
      layer: this.selectedLayerId,
      category: this.selectedCategory,
      query: this.searchQuery,
      command: this.selectedCommandName,
      visible: this._visibleCommands().map((command) => command.name),
      total: COMMAND_SCHEMAS.length,
    };
  }

  refresh() {
    if (this._destroyed) return;
    this._renderLayerStack();
    this._syncLayerButtons();
    this._renderLayerDetail();
    this._renderCategories();
    this._renderLiveStatus();
    this._updateSearchClear();
    this._refreshCommandView({ forceDetail: true });
  }

  _updateSearchClear() {
    if (this.el.searchClear) this.el.searchClear.hidden = !this.searchQuery;
  }

  destroy() {
    if (this._destroyed) return;
    this._destroyed = true;
    for (const [type, handler] of this._listeners) this.root.removeEventListener(type, handler);
    this._listeners = [];
    if (typeof this._unsubscribeWorld === 'function') {
      try {
        this._unsubscribeWorld();
      } catch {
        /* ignore */
      }
    }
    this._unsubscribeWorld = null;
    for (const button of this.root.querySelectorAll('[data-action]')) {
      if (button._copyTimer) clearTimeout(button._copyTimer);
    }
    this.container.innerHTML = '';
  }
}

/**
 * Mount the Interactive System Architecture & 24-Tool Spatial Protocol Explorer.
 * @param {HTMLElement|string} containerEl
 * @param {{world?: object, onRun?: (record: object, meta: {name: string, args: object, elapsedMs: number}) => void}} [options]
 */
export function mountArchitectureExplorer(containerEl, options = {}) {
  const target = typeof containerEl === 'string' && typeof document !== 'undefined'
    ? document.querySelector(containerEl)
    : containerEl;
  if (!target) return null;
  return new ArchitectureExplorer(target, options);
}

export default mountArchitectureExplorer;
