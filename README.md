<p align="center">
  <img src="./assets/icon.svg" width="112" height="112" alt="Blood Aura">
</p>

<h1 align="center">Blood Aura <sup>v1.1.0</sup></h1>

<p align="center">
  <strong>The Open-Source Android XR Spatial OS for XREAL Aura</strong><br>
  Unlimited floating apps · Hands-first UX · IMAX Cinema &amp; 120 Hz Gaming · Local NeuTTS Mini 1 + OpenAI Subscription Voice-to-Voice · Powered by <a href="https://bloodxr.com/">Blood XR</a>
</p>

<p align="center">
  <a href="LICENSE"><img alt="MIT License" src="https://img.shields.io/badge/license-MIT-ff3b5c?style=flat-square"></a>
  <a href="docs/SPECS_XREAL_AURA.md"><img alt="Target: XREAL Aura" src="https://img.shields.io/badge/target-XREAL%20Aura-38bdf8?style=flat-square"></a>
  <a href="android/"><img alt="Android XR" src="https://img.shields.io/badge/platform-Android%20XR-3ddc84?style=flat-square"></a>
  <a href="docs/BLOOD_XR_WORLDS_AND_ENGINE.md"><img alt="Blood XR 0.0.25" src="https://img.shields.io/badge/engine-Blood%200.0.25-ff3b5c?style=flat-square"></a>
  <a href="docs/SWARM_200_ROADMAP.md"><img alt="Tests: 9,700+ JUnit 4 · 2,240+ Node" src="https://img.shields.io/badge/tests-9%2C700%2B%20JUnit%204%20%C2%B7%202%2C240%2B%20Node-38bdf8?style=flat-square"></a>
</p>

<p align="center">
  <strong>GitHub Pages Live Showcase</strong><br>
  <a href="https://nearbycoder.github.io/blood-aura/"><strong>Spatial OS Simulator &amp; 24 Interactive Labs ↗</strong></a> ·
  <a href="https://nearbycoder.github.io/blood-aura/arcade.html"><strong>12-World Blood XR WASM Arcade ↗</strong></a> ·
  <a href="https://nearbycoder.github.io/blood-aura/#demo-reel-mount"><strong>16-Chapter Live Demo Reel ↗</strong></a> ·
  <a href="https://nearbycoder.github.io/blood-aura/remote.html"><strong>Mobile Puck LAN Remote PWA ↗</strong></a> ·
  <a href="https://nearbycoder.github.io/blood-aura/docs.html"><strong>Searchable Docs &amp; Architecture Hub ↗</strong></a>
</p>

<p align="center">
  <a href="docs/SPECS_XREAL_AURA.md">XREAL Aura Specs</a> ·
  <a href="docs/ARCHITECTURE.md">Architecture</a> ·
  <a href="docs/GESTURES_AND_UX.md">Gestures &amp; UX</a> ·
  <a href="docs/CINEMA_AND_GAMING.md">Cinema &amp; Gaming</a> ·
  <a href="docs/VOICE_AND_OPENAI.md">Voice &amp; OpenAI</a> ·
  <a href="docs/BLOOD_XR_PLUGIN_GUIDE.md">Blood XR Plugins</a> ·
  <a href="docs/PERFORMANCE_ENGINEERING.md">Performance Engineering</a> ·
  <a href="docs/WORLDS_12_SHOWCASE.md">12-World Showcase</a>
</p>

---

## Why Blood Aura?

**Blood Aura** transforms the **XREAL Aura** optical see-through spatial glasses into a limitless, hands-first, voice-controlled spatial computing workstation, personal IMAX theater, and 120 Hz gaming rig — completely open source under the MIT license.

- **Unlimited Floating Apps in View:** Open as many Android apps, web panels, USB-C DisplayPort-In streams, media players, and Blood XR 3D worlds as you want. Smart off-FOV thermal LOD hibernation keeps 12+ concurrent windows silky smooth on the Compute Puck's Snapdragon Reality Elite.
- **5 Instant Spatial Modes:**
  - **Command Center** — Curved multi-monitor panoramic arc (90 Hz, Dim Level 2)
  - **IMAX Cinema** — Ultra-wide curved theater screen, Level 5 electrochromic blackout dimming, reactive ambient glow, Bose cinema bass EQ
  - **Hyper Gaming** — 120 Hz Micro-OLED lock, USB-C DP-In console/Steam Deck/PC passthrough, Bluetooth gamepad support, floating Discord/FPS HUD, and native Blood XR games
  - **Focus Pod** — Minimalist center-pinned distraction-free space
  - **Spatial Sandbox** — Mixed-reality passthrough blending live Blood XR 3D worlds with floating apps
- **Native Hands-First & Puck UX:** Built for XREAL Aura's 26-joint bare-hand tracking (pinch-drag, two-hand scale & curve bend, left palm-up 8-sector radial command wheel, quick wrist-flick park/close, gaze+pinch) plus Compute Puck capacitive touchpad cursor/laser control.
- **Direct Voice-to-Voice Control (OpenAI Subscription + Local NeuTTS Mini 1):**
  - Sign in directly with your **OpenAI ChatGPT Subscription** via RFC 7636 OAuth 2.0 PKCE (`auth.openai.com`, Android Keystore-encrypted token vault) — or optional BYO API key.
  - Speaks back locally on-device using **[Neuphonic NeuTTS Mini 1](https://huggingface.co/neuphonic/neutts-mini-1)** (`~80 MB` Q8_0 GGUF, `~47 ms` median TTFA on ARM64 CPU, 24 kHz mono PCM streaming, **22 stock voices across 9 languages**, **5–8 s on-device voice cloning**, and **word-synced spatial HUD captions**).
  - Full-duplex streaming + `<10 ms` voice barge-in wired to **24 spatial tool commands** ([aura_commands.json](shared/protocol/aura_commands.json)) that control every aspect of the OS, with a **100% offline 24-command spatial NLU fallback**, on-device **Whisper / Sherpa-ONNX STT**, and **Bose open-ear NLMS echo cancellation**.
- **Powered by [Blood XR](https://bloodxr.com/):** Real **Blood 0.0.25** 3D spatial engine (`xr-engine/`) compiling from a single codebase to both 12 portable `bxr.abi` v1 WebAssembly worlds (running live in our GitHub Pages arcade!) and native libraries the Android app runs and draws itself, in a window, full screen or in stereo through OpenXR (`android/native-bloodxr`).

---

## Live Demos on GitHub Pages

| Showcase | URL | What's Inside |
| :--- | :--- | :--- |
| **Spatial OS Simulator & 24 Interactive Labs** | [nearbycoder.github.io/blood-aura/](https://nearbycoder.github.io/blood-aura/) | Live 3D spatial simulator, 5 modes, 24-tool voice console, 22-voice × 9-language matrix, 24 lazy-mounted interactive labs, feature atlas with 49 live HD video demos, command palette, and guided tour. |
| **12-World Blood XR WASM Arcade** | [nearbycoder.github.io/blood-aura/arcade.html](https://nearbycoder.github.io/blood-aura/arcade.html) | Play all 12 compiled Blood 0.0.25 WASM worlds in the browser with live benchmarks and `?world=<id>` deep links. |
| **49 Live HD Feature Demos & 16-Chapter Reel** | [nearbycoder.github.io/blood-aura/#demo-reel-mount](https://nearbycoder.github.io/blood-aura/#demo-reel-mount) | Chrome CDP + FFmpeg captured HD demos of every subsystem and world, browsable in the feature atlas, plus the 16-chapter master demo reel (`site/media/blood-aura-demo-reel.mp4`). |
| **Mobile Compute Puck LAN Remote PWA** | [nearbycoder.github.io/blood-aura/remote.html](https://nearbycoder.github.io/blood-aura/remote.html) | Installable offline-first companion remote with demo loopback, pairing/security explainer, dimming/refresh controls, and `bloodaura://` beam cheatsheet. |
| **Searchable Architecture & Docs Hub** | [nearbycoder.github.io/blood-aura/docs.html](https://nearbycoder.github.io/blood-aura/docs.html) | Cmd+K searchable guide cards linked to all 18 `docs/*.md` guides, copyable CLI commands, and embedded 24-command Architecture Explorer. |

---

## Engineered for XREAL Aura Hardware

| Subsystem | XREAL Aura Hardware Target | How Blood Aura Uses It |
| :--- | :--- | :--- |
| **Optics & Display** | Dual **Sony Micro-OLED** `1920×1200`/eye, **70°** diagonal FOV, **32 PPD**, **72 / 90 / 120 Hz**, up to **1050 nits** | Pure-black (`#000000`) additive-optics UI with luminous crimson/cyan prism edges; 54°×34° comfort-cone layouts; 120 Hz lock for gaming. |
| **Optical Blend Mode** | **`#000000` additive optics** (pure black renders transparent) | Luminous rim-lit panels, shadow-free typography, and true floating glass ergonomics over the real world. |
| **Electrochromic Lenses** | **5-level electrochromic dimming** (0 = clear, 5 = blackout) + Auto | Automatic mode dimming (`IMAX Cinema → 5`, `Hyper Gaming → 4`, `Command Center → 2`) plus instant voice/gesture dimming. |
| **Glasses Co-Processor** | **XREAL X1S** Spatial Co-Processor · **3 ms** motion-to-photon | Rock-solid 3DoF/6DoF stabilization and ultra-low-latency anchor reprojection on the additive displays. |
| **Split Compute Puck** | **Snapdragon Reality Elite** · **48 TOPS** NPU, 12/16 GB RAM, 256/512 GB UFS 4.0 | Runs unlimited floating apps + local NeuTTS Mini 1 + on-device Whisper STT + 12 Blood XR 3D worlds simultaneously. |
| **Battery & Power** | **4,455 mAh / 34.84 Wh**, **57W USB-C PD** | Active-cooled puck sustains long spatial sessions, wired DP-In gaming, and local TTS/STT inference. |
| **Audio** | **Bose open-ear audio** spatial speakers + 4-mic beamforming array | Spatialized per-window audio, cinema bass EQ, beamforming capture, and 128-tap NLMS full-duplex echo cancellation. |
| **Hand Tracking** | **26-joint** bare-hand tracking (2 SLAM/hand cameras) | Pinch-drag, two-hand scale & curve bend, palm-up 8-sector radial wheel, wrist-flick park/close, gaze+pinch. |
| **Camera & Privacy** | High-res **RGB AI camera + privacy LED** | Scene-aware spatial anchors, AI vision workflows, and a hardware-visible privacy LED with software LED shield. |
| **Input & Video I/O** | Puck capacitive touchpad, 4-mic voice, BT 5.3, USB-C **DP Alt Mode** | Precision puck cursor/laser, gamepad/keyboard input, wired console/Steam Deck/PC passthrough as a curved 120 Hz panel. |

Read the complete hardware breakdown in [docs/SPECS_XREAL_AURA.md](docs/SPECS_XREAL_AURA.md).

---

## Flagship Capabilities

### Eight-Module Android XR Architecture

| Android Module | Responsibility |
| :--- | :--- |
| **`:core-xr`** | Shared 24-command protocol bus, XREAL Aura hardware profile, 5-level electrochromic controller, 26-joint hand & puck gesture engine, Bose spatial audio router, Bose NLMS echo canceller, USB-C DP-In manager. |
| **`:core-ui`** | The design system: theme, type, icons, buttons, sliders, panels and the voice orb and captions that every screen is built from. |
| **`:feature-workspace`** | Unlimited spatial window manager, 6 ergonomic 3D layout solvers, off-FOV thermal LOD hibernation, workspace snapshot persistence, Jetpack Compose additive-optics UI. |
| **`:feature-openai`** | OpenAI ChatGPT Subscription **OAuth 2.0 PKCE** login (RFC 7636 S256, Custom Tabs + loopback callback, Android Keystore token vault) and streaming Responses API client with all 24 spatial tool definitions. |
| **`:feature-voice`** | Full-duplex voice-to-voice orchestrator, sentence-streaming barge-in, Voice Orb & word-synced spatial HUD captions, on-device Whisper / Sherpa-ONNX STT, 100% offline 24-command NLU. |
| **`:native-neutts`** | Real **NeuTTS Mini 1** C++/JNI bridge (`neutts.h`), Q8_0 GGUF model manager, 24 kHz low-latency `AudioTrack` streaming, phrase cache, 22 stock voices / 9 languages, 5–8 s voice cloning. |
| **`:native-bloodxr`** | Runs and draws the 12 Blood XR worlds in the app: native libraries, an OpenGL ES 3 renderer, touch controls and OpenXR stereo, plus the catalog, hot reload and `bxr.abi` v1 validation. |
| **`:app`** | Android XR app shell, MainActivity, Jetpack XR Subspace/SpatialPanel wiring, OAuth callback handling, and release R8/ProGuard configuration. |

### Local Voice + Subscription AI Stack

- **NeuTTS Mini 1 on-device TTS:** `~80 MB` Q8_0 GGUF, **`47 ms` median TTFA**, **22 voices across 9 languages** (10 locales), **24 kHz** mono PCM streaming, **5–8 s** on-device voice cloning, and word-synced spatial HUD captions.
- **OpenAI ChatGPT Subscription OAuth 2.0 PKCE:** Sign in with your ChatGPT subscription via RFC 7636 PKCE S256 against `auth.openai.com`; tokens are stored in an Android Keystore-encrypted vault. Optional BYO API key remains supported.
- **100% Offline 24-Command NLU:** `OfflineSpatialNluEngine` maps natural speech to all 24 canonical commands ([aura_commands.json](shared/protocol/aura_commands.json)) with zero network calls — covering modes, windows, dimming, audio, media, Blood XR worlds, voice personas, and workspace snapshots.
- **On-Device Whisper STT:** `OfflineWhisperSttEngine` (Whisper / Sherpa-ONNX) with 16 kHz resampling, streaming partials, energy/ZCR VAD, and 300 ms pre-roll on the 48 TOPS NPU.
- **Bose NLMS Echo Cancellation:** `BoseNlmsEchoCanceller` — 128-tap NLMS + Geigel double-talk freeze, >15 dB ERLE, `<10 ms` flush, enabling open-ear full-duplex barge-in.

---

## 12 Compiled Blood 0.0.25 WASM XR Worlds

Every world is a real **Blood 0.0.25** compile targeting the portable `bxr.abi` v1 contract, verified by `tools/bench-all-xr.mjs` and the Node test suite. Wave 14 adds **Aura Earth**, **Aura Synth**, and **Aura Studio 3D** to the original nine worlds — **12 binaries total** (8 × 120 Hz, 4 × 90 Hz), all **`+0` linear-memory page growth**, documented in [docs/WORLDS_12_SHOWCASE.md](docs/WORLDS_12_SHOWCASE.md).

| World (`id`) | Artifact | Target | Scenario | Gzip | Raw | Page Growth |
| :--- | :--- | :---: | :--- | ---: | ---: | :---: |
| **Blood Aura Stage** (`blood-aura`) | `blood-aura.wasm` | **120 Hz** | All 5 spatial modes · flagship OS stage | 100.1 KB | 273,836 B | **+0** |
| **Aura Pulse** (`aura-pulse`) | `aura-pulse.wasm` | **120 Hz** | Playable arcade round | 60.8 KB | 162,312 B | **+0** |
| **Aura Cinema** (`aura-cinema`) | `aura-cinema.wasm` | **90 Hz** | All 4 cinema environs | 95.8 KB | 263,301 B | **+0** |
| **Aura Zen** (`aura-zen`) | `aura-zen.wasm` | **90 Hz** | Meditation ripples · steady scene | 69.3 KB | 179,163 B | **+0** |
| **Aura Solar** (`aura-solar`) | `aura-solar.wasm` | **120 Hz** | Solar system orrery · steady scene | 56.7 KB | 143,776 B | **+0** |
| **Aura Beats** (`aura-beats`) | `aura-beats.wasm` | **120 Hz** | Music grid / synth sequencer | 58.8 KB | 154,247 B | **+0** |
| **Aura Whiteboard** (`aura-whiteboard`) | `aura-whiteboard.wasm` | **120 Hz** | Air-sculpting whiteboard | 58.2 KB | 153,629 B | **+0** |
| **Aura Tabletop** (`aura-tabletop`) | `aura-tabletop.wasm` | **90 Hz** | Holographic chess / tabletop | 60.0 KB | 156,425 B | **+0** |
| **Aura Cyberdeck** (`aura-cyberdeck`) | `aura-cyberdeck.wasm` | **120 Hz** | Holographic telemetry deck | 67.6 KB | 189,546 B | **+0** |
| **Aura Earth** (`aura-earth`) | `aura-earth.wasm` | **90 Hz** | Faceted globe · city beacons & satellites | 65.9 KB | 178,166 B | **+0** |
| **Aura Synth** (`aura-synth`) | `aura-synth.wasm` | **120 Hz** | 5-bay modular synth · patch cables | 60.8 KB | 159,029 B | **+0** |
| **Aura Studio 3D** (`aura-studio3d`) | `aura-studio3d.wasm` | **120 Hz** | Voxel sculpt · CAD turntable | 64.3 KB | 167,810 B | **+0** |
| **Fleet Total** | **12 binaries** | **120 / 90 Hz** | 12/12 PASS · p99 ≤ 50% frame budget | **818.3 KB** | **2,181,240 B** | **+0** |

> Gzip sizes shown use the KiB (`bytes / 1024`) build-manifest convention (exact fleet total `837,944` bytes); `site/assets/site-stats.json` records zlib level-9 sizes and SHA-256 checksums for every binary. Deep link any world from the arcade at `arcade.html?world=<id>`.

---

## Verification & Quality Posture

| Gate | Result | Details |
| :--- | :--- | :--- |
| **Lighthouse Budget Gate** | **100/100** | `node tools/lighthouse-budget.mjs --strict` — 18/18 checks (Performance 6/6, Accessibility 8/8, Best Practices 4/4). |
| **Security Audit CLI** | **100/100 · Grade A+** | `node tools/security-audit-cli.mjs` — 16/16 posture checks, secret/dynamic-exec scans, 12 WASM header + SHA-256 verification, zero external npm runtime deps. |
| **Android Unit Tests & Build** | **9,700+ JUnit 4 tests** | 8 modules · 216 Kotlin test files including 11 hardening/fuzz/stress files (122 cases) plus Wave 13 zero-GC perf mirrors; `:app` debug APK builds. |
| **Node Test Suite** | **2,240+ Node tests** | 80 test files via `node --test tests/*.test.mjs` covering protocol, conformance, site, WASM worlds, PWA, 24 labs, security, and benchmarks. |
| **Performance Regression Gate** | **PASS** | `node tools/perf-regression-gate.mjs` — aggregates all-12 WASM p99/mean frame budgets, `+0` page growth, gzip budgets, Lighthouse static budget, and Web renderer telemetry against the checked-in baseline. |
| **C++20 Header Audit** | **10-header audit** | Six foundation headers plus the four Wave 13 perf headers compile with `-std=c++20 -Wall -Wextra -Werror -Wpedantic -O2`; the original `ALL_6_CPP20_HEADERS_PASS` gate remains green. |
| **Bundle Size Analyzer** | **PASS** | `node tools/bundle-size-analyzer.mjs --strict` — reports JS/CSS/media/WASM budgets, including the 12-world fleet at 818.3 KB gzip. |
| **R8/ProGuard Rules** | **8/8 modules** | `android/app/proguard-rules.pro` plus one `consumer-rules.pro` in each of the seven library modules. |
| **Runtime Dependencies** | **0 external npm deps** | Zero-build static GitHub Pages site and zero-dependency Node tooling. |

---

## Repository Structure

```text
blood-aura/
├── android/
│   ├── app/                  # Android XR app shell, MainActivity, Jetpack XR Subspace/SpatialPanel
│   ├── core-xr/              # Shared 24-command protocol, XREAL Aura hardware profile, hand/puck/dimming/audio/DP-In
│   ├── core-ui/              # Compose design system: theme, type, icons, controls, voice orb
│   ├── feature-workspace/    # Unlimited spatial window manager, 6 layout solvers, Compose additive-optics UI
│   ├── feature-openai/       # OpenAI ChatGPT Subscription OAuth 2.0 PKCE + 24-tool streaming Responses client
│   ├── feature-voice/        # Full-duplex voice-to-voice orchestrator, barge-in, Whisper STT, offline NLU, Voice Orb
│   ├── native-neutts/        # Real NeuTTS Mini 1 C++/JNI bridge (neutts.h), 24 kHz AudioTrack, 5–8 s voice cloning
│   └── native-bloodxr/       # Runs and draws the 12 Blood XR worlds (OpenGL ES 3, OpenXR)
├── xr-engine/                # Real Blood 0.0.25 3D spatial OS worlds (compiles to WASM + android-arm64)
├── vendor/blood-xr/          # Vendored Blood XR engine (https://bloodxr.com)
├── shared/protocol/          # Canonical aura_commands.json (5 modes, 24 spatial tools)
├── site/                     # GitHub Pages showcase, 24-lab hub, 12-world arcade, 49 video demos, remote PWA
├── docs/                     # Hardware, architecture, perf, security, 12-world & subsystem guides (18 docs)
├── tools/                    # build-*-xr, bench-all-xr, perf-regression-gate, bundle-size-analyzer, build-demo-reel
├── scripts/                  # doctor, setup-neutts, sideload-aura, dev-bloodxr, release-preflight
└── tests/                    # 80 Node test suites (protocol, conformance, site, WASM/ABI, security, benchmarks)
```

---

## Quick Start

### 1. Try the Live Showcase Locally

```bash
npm test                  # Run all 80 Node suites (2,240+ tests)
npm run build:xr          # Compile all 12 Blood XR WASM worlds via Blood 0.0.25
npm run serve:site        # Serve the live showcase on http://localhost:4173
```

Useful developer and verification commands:

```bash
node tools/build-all-xr.mjs              # Compile all 12 Blood 0.0.25 WASM worlds
node tools/bench-all-xr.mjs              # Benchmark all 12 worlds (+0 page growth gate)
node tools/perf-regression-gate.mjs      # Aggregate WASM + web performance regression gate
node tools/bundle-size-analyzer.mjs --strict # JS/CSS/media/WASM bundle budgets
node tools/build-demo-reel.mjs           # Rebuild the 16-chapter HD demo reel
node tools/verify-site.mjs               # Verify static site assets and links
node tools/lighthouse-budget.mjs --strict # 100/100 static Lighthouse budget gate
node tools/security-audit-cli.mjs        # 100/100 Grade A+ security audit
node --test tests/conformance.test.mjs   # Cross-stack single-source-of-truth conformance
```

### 2. Build the Android XR App for XREAL Aura

Requires JDK 21, Android SDK 36, Android NDK r28+, and CMake 3.22.1:

```bash
cd android
gradle testDebugUnitTest assembleDebug
```

> **Note on NeuTTS Mini 1 weights:** Because `neuphonic/neutts-mini-1` is hosted in a gated Hugging Face repository (NeuTTS Open License 1.1), the repository compiles cleanly out of the box with a deterministic PCM fallback synthesizer. To enable full on-device neural speech & 5–8 s voice cloning, accept the license on Hugging Face and follow [docs/VOICE_AND_OPENAI.md](docs/VOICE_AND_OPENAI.md).

---

## Documentation Index

| Guide | Focus |
| :--- | :--- |
| [SPECS_XREAL_AURA.md](docs/SPECS_XREAL_AURA.md) | XREAL Aura hardware specification, additive optics rules, and spatial UX constraints. |
| [ARCHITECTURE.md](docs/ARCHITECTURE.md) | System architecture, 8-module Android XR graph, protocol bus, and Blood XR integration. |
| [GESTURES_AND_UX.md](docs/GESTURES_AND_UX.md) | 26-joint hand tracking, gesture grammar, radial wheel, Puck controls, and accessibility. |
| [CINEMA_AND_GAMING.md](docs/CINEMA_AND_GAMING.md) | IMAX Cinema modes, watch party sync, 3D LUTs, Hyper Gaming, USB-C DP-In, and controller UX. |
| [PRO_GAMING_AND_SIM_COCKPIT.md](docs/PRO_GAMING_AND_SIM_COCKPIT.md) | Pro 120 Hz gaming, cloud play, retro CRT, 6DoF flight/sim cockpit, Wave 15 multiplayer, and hardware subsystems. |
| [SPATIAL_AUDIO_AND_MEDIA.md](docs/SPATIAL_AUDIO_AND_MEDIA.md) | Per-window spatial audio buses, Bose EQ, media pipeline, and spatial sound-field math. |
| [VOICE_AND_OPENAI.md](docs/VOICE_AND_OPENAI.md) | NeuTTS Mini 1 setup, 22 voices / 9 languages, voice cloning, and OpenAI Subscription OAuth PKCE. |
| [VOICE_AI_AGENTIC_ENGINE.md](docs/VOICE_AI_AGENTIC_ENGINE.md) | On-device Whisper STT, wake word, offline 24-command NLU, agentic OpenAI workflows, and NLMS echo cancellation. |
| [PRODUCTIVITY_AND_DEVTOOLS.md](docs/PRODUCTIVITY_AND_DEVTOOLS.md) | Multi-monitor remote desktop, GitHub cards, spatial terminals, and the 17 Wave 14 productivity subsystems. |
| [ECOSYSTEM_TRAVEL_AND_PRIVACY.md](docs/ECOSYSTEM_TRAVEL_AND_PRIVACY.md) | Travel/airplane stabilization, smart home 6DoF, multi-device sync, biometric vault, and privacy shield. |
| [BLOOD_XR_WORLDS_AND_ENGINE.md](docs/BLOOD_XR_WORLDS_AND_ENGINE.md) | Blood 0.0.25 12-world catalog, `bxr.abi` v1 contract, and 120 Hz Vulkan/OpenXR C++20 engine pipeline. |
| [WORLDS_12_SHOWCASE.md](docs/WORLDS_12_SHOWCASE.md) | Complete 12-world showcase: fleet table, source→artifact map, `+0` page-growth contract, and per-world telemetry. |
| [BLOOD_XR_PLUGIN_GUIDE.md](docs/BLOOD_XR_PLUGIN_GUIDE.md) | Writing, packaging, and installing sandboxed Blood XR worlds, skills, and plugins. |
| [WEB_SHOWCASE_AND_PWA.md](docs/WEB_SHOWCASE_AND_PWA.md) | Zero-build GitHub Pages showcase, 24 interactive labs, 12-world WASM arcade, 49 HD video demos, PWA caching, and Puck LAN remote. |
| [PERFORMANCE_ENGINEERING.md](docs/PERFORMANCE_ENGINEERING.md) | 120 Hz frame budgets, C++20 hot path, 10 zero-GC Kotlin engines, WASM `+0` growth, adaptive web DPR, and perf regression SLA. |
| [SECURITY_AND_VERIFICATION.md](docs/SECURITY_AND_VERIFICATION.md) | Threat model, crypto controls, R8/ProGuard rules, C++20 audit, and full continuous verification matrix. |
| [SWARM_200_ROADMAP.md](docs/SWARM_200_ROADMAP.md) | 200-subagent expansion and performance roadmap across Waves 3–17. |
| [RELEASE_NOTES_V1.md](docs/RELEASE_NOTES_V1.md) | Consolidated v1.0.0 and v1.1.0 release notes, upgrade guidance, and verification summary. |

Additional references: [LICENSE](LICENSE), [shared/protocol/aura_commands.json](shared/protocol/aura_commands.json), [site/assets/site-stats.json](site/assets/site-stats.json), [site/media/blood-aura-demo-reel.mp4](site/media/blood-aura-demo-reel.mp4), and [site/docs.html](https://nearbycoder.github.io/blood-aura/docs.html).

---

## License

Blood Aura is open-source software licensed under the [MIT License](LICENSE). Built with [Blood XR](https://bloodxr.com/) by Josh Hamilton ([@nearbycoder](https://github.com/nearbycoder)).
