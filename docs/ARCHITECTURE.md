# Blood Aura Architecture

Blood Aura unites **Android XR's native spatial multitasking**, **Blood XR's zero-allocation 3D engine (`bloodxr.com`)**, **on-device NeuTTS Mini 1 (`neuphonic/neutts-mini-1`)**, and **OpenAI ChatGPT Subscription OAuth 2.0 PKCE** into one cohesive spatial operating layer engineered specifically for the **XREAL Aura**.

```
┌──────────────────────────────────────────────────────────────────────────────┐
│                     XREAL AURA (Android XR · 70° FOV · 120Hz)                │
│  Dual Sony Micro-OLED 1920×1200/eye · Additive Optics · 5-Level Dimming      │
│  X1S Spatial Co-Processor (3ms) · 26-Joint Hand Tracking · Bose 4-Mic Audio  │
└──────────────────────────────────┬───────────────────────────────────────────┘
                                   │
           ┌───────────────────────┴───────────────────────┐
           ▼                                               ▼
┌──────────────────────────────┐            ┌──────────────────────────────────┐
│  Android XR Spatial OS Shell │            │    Voice-to-Voice AI Engine      │
│  (:app, :core-ui, :core-xr,  │            │    (:feature-voice,              │
│   :feature-workspace)        │            │     :feature-openai,             │
│                              │  24 Tools  │     :native-neutts)              │
│ • Unlimited Spatial Panels   │◄──────────►│                                  │
│   (Android Apps, Web, DP-In) │ AuraBus    │ • 4-Mic Beamforming + VAD + STT  │
│ • 5 Modes (Cinema, Gaming,   │            │ • OpenAI Subscription PKCE OAuth │
│   Command, Focus, Sandbox)   │            │   (auth.openai.com → Codex API)  │
│ • 5-Level Electrochromic UI  │            │ • Streaming Sentence Chunker     │
│ • 26-Joint Hand & Puck UX    │            │ • Local NeuTTS Mini 1 (JNI/GGML) │
│ • Off-FOV Smart Hibernation  │            │   ~80MB · ~47ms TTFA · 24kHz PCM │
└──────────────┬───────────────┘            │ • Word-Synced Spatial Captions   │
               │                            └──────────────────────────────────┘
               ▼
┌──────────────────────────────────────────────────────────────────────────────┐
│                    Blood XR Engine (bloodxr.com · Blood 0.0.25)              │
│  Single Source `xr-engine/*.blood` → `bxr.abi` v1 (Zero-Alloc Warm Frames)   │
│                                                                              │
│  ├── android/native-bloodxr (`--target android-arm64`) → OpenXR/Vulkan Host  │
│  └── site/xr/blood-aura.wasm (`--target wasm32`)       → Live GitHub Pages   │
└──────────────────────────────────────────────────────────────────────────────┘
```

## Module Map

| Module | Path | Responsibility |
| :--- | :--- | :--- |
| **Shared Protocol** | `shared/protocol/aura_commands.json` | Canonical JSON schema for all 5 workspace modes and 24 AI/voice/hand spatial commands. |
| **Core XR** | `android/core-xr` | XREAL Aura hardware profile, 5-level electrochromic controller, 26-joint hand & puck gesture engine, Bose spatial audio router, USB-C DP-In manager, shared protocol bus. |
| **Design System** | `android/core-ui` | The theme, type, icons, controls, voice button and captions every screen is built from. |
| **Workspace OS** | `android/feature-workspace` | Unlimited multi-app spatial window manager, 6 ergonomic 3D layout solvers, off-FOV thermal hibernation, snapshot persistence, Jetpack Compose for XR additive-optics UI. |
| **NeuTTS Native** | `android/native-neutts` | C++/JNI bridge to `neuphonic/neutts` (`neutts.h`), 24 kHz low-latency `AudioTrack` streaming, live word timestamps, 22 stock voices / 9 languages, 5–8s on-device voice cloning. |
| **OpenAI Sub Auth** | `android/feature-openai` | RFC 7636 OAuth 2.0 PKCE login via Custom Tabs + localhost callback, Android Keystore encrypted token vault, streaming SSE Responses client with all 24 spatial tool definitions. |
| **Voice Orchestrator** | `android/feature-voice` | Full-duplex voice loop with instant barge-in, sentence-boundary streaming into NeuTTS Mini 1, luminous additive-optics voice orb & synced word captions UI. |
| **Blood XR Engine** | `xr-engine` + `android/native-bloodxr` | Twelve worlds written in Blood 0.0.25, compiled to WASM for the site and to native libraries for the app. The app runs each on its own thread and draws it with an OpenGL ES 3 port of the engine's renderer: live in a window, full screen, or in stereo through OpenXR. |
| **Marketing & Live Sim** | `site/` | GitHub Pages launch site with a full interactive spatial playground, electrochromic dimming demo, hand gesture tester, live voice command console, and Blood XR WebXR integration. |
