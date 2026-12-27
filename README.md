<p align="center">
  <img src="assets/icon.svg" width="112" height="112" alt="Blood Aura">
</p>

<h1 align="center">Blood Aura</h1>

<p align="center">
  <strong>The Open-Source Android XR Spatial OS for XREAL Aura</strong><br>
  Unlimited floating apps · Hands-first UX · IMAX Cinema &amp; 120Hz Gaming · Local NeuTTS Mini 1 + OpenAI Subscription Voice-to-Voice · Powered by <a href="https://bloodxr.com/">Blood XR</a>
</p>

<p align="center">
  <a href="https://nearbycoder.github.io/blood-aura/"><strong>Launch Interactive Live Showcase &amp; Spatial Simulator ↗</strong></a> ·
  <a href="docs/SPECS_XREAL_AURA.md">XREAL Aura Specs</a> ·
  <a href="docs/ARCHITECTURE.md">Architecture</a> ·
  <a href="docs/GESTURES_AND_UX.md">Gestures &amp; UX</a> ·
  <a href="docs/CINEMA_AND_GAMING.md">Cinema &amp; Gaming</a> ·
  <a href="docs/VOICE_AND_OPENAI.md">Voice &amp; OpenAI</a> ·
  <a href="docs/BLOOD_XR_PLUGIN_GUIDE.md">Blood XR Plugins</a>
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
  - Full-duplex streaming + `<10 ms` voice barge-in wired to **24 spatial tool commands** ([aura_commands.json](shared/protocol/aura_commands.json)) that control every aspect of the OS.
- **Powered by [Blood XR](https://bloodxr.com/):** Real **Blood 0.0.22** 3D spatial engine (`xr-engine/`) compiling from a single codebase to both a `99.5 KB` gzipped WebAssembly module (running live in our GitHub Pages showcase!) and a native `android-arm64` OpenXR/JNI library (`android/native-bloodxr`).

---

## Engineered for XREAL Aura Hardware

| Subsystem | XREAL Aura Spec | How Blood Aura Uses It |
| :--- | :--- | :--- |
| **Optics & Display** | Dual Sony Micro-OLED `1920×1200`/eye, **70° FOV**, 32 PPD, 1050 nits, up to **120 Hz** | Pure-black (`#000000`) additive-optics UI with luminous crimson/cyan prism edges; 54°×34° comfort-cone layouts. |
| **Electrochromic Lenses** | **5-level electronic dimming** (0 = clear, 5 = blackout) + Auto | Automatic mode dimming (`Cinema → 5`, `Gaming → 4`, `Command → 2`) + instant voice/gesture dimming. |
| **Split Compute** | **X1S Co-Processor** (3 ms MTP) + **Snapdragon Reality Elite** Puck (48 TOPS, 12/16 GB RAM) | Runs unlimited floating apps + local NeuTTS Mini 1 + Blood XR 3D worlds simultaneously. |
| **Input & Audio** | 26-joint hand tracking, Puck touchpad, **Bose spatial speakers**, **4-mic array**, USB-C **DP Alt Mode** | Bare-hand radial wheel & gestures, beamforming voice capture, spatialized per-window audio, wired console gaming. |

Read the complete hardware breakdown in [docs/SPECS_XREAL_AURA.md](docs/SPECS_XREAL_AURA.md).

---

## Repository Structure

```text
blood-aura/
├── android/
│   ├── app/                  # Android XR app shell, MainActivity, Jetpack XR Subspace/SpatialPanel
│   ├── core-xr/              # Shared 24-command protocol, XREAL Aura hardware profile, hand/puck/dimming/audio/DP-In
│   ├── feature-workspace/    # Unlimited spatial window manager, 6 layout solvers, Compose additive-optics UI
│   ├── feature-openai/       # OpenAI ChatGPT Subscription OAuth 2.0 PKCE + 24-tool streaming SSE client
│   ├── feature-voice/        # Full-duplex voice-to-voice orchestrator, barge-in, Voice Orb & word-synced HUD
│   ├── native-neutts/        # Real NeuTTS Mini 1 C++/JNI bridge (neutts.h), 24kHz AudioTrack, 5s voice cloning
│   └── native-bloodxr/       # Native ARM64 OpenXR/JNI Blood XR host + 8-world Blood XR catalog
├── xr-engine/                # Real Blood 0.0.22 3D spatial OS stage (compiles to WASM + android-arm64)
├── vendor/blood-xr/          # Vendored Blood XR engine (https://bloodxr.com)
├── shared/protocol/          # Canonical aura_commands.json (5 modes, 24 spatial tools)
├── site/                     # GitHub Pages marketing site + live interactive 3D spatial simulator
├── docs/                     # Hardware specs, system architecture, NeuTTS + OpenAI setup guide
├── tools/                    # build-xr.mjs, serve-site.mjs, verify-site.mjs
└── tests/                    # Protocol, Blood XR WASM/ABI, and site/simulator test suites
```

---

## Quick Start

### 1. Try the Live Spatial Simulator & Marketing Page
Visit **[https://nearbycoder.github.io/blood-aura/](https://nearbycoder.github.io/blood-aura/)** — or run it locally:

```bash
npm run build:xr          # Compiles xr-engine/ via Blood 0.0.22 → dist/blood-aura.wasm (99.5 KB gz)
npm test                  # Runs all 58 protocol, Blood XR WASM/ABI, and site/simulator tests
npm run serve:site        # Serves the live interactive showcase on http://localhost:4173
```

### 2. Build the Android XR App for XREAL Aura
Requires JDK 21, Android SDK 36, Android NDK r28+, and CMake 3.22.1:

```bash
cd android
gradle testDebugUnitTest assembleDebug
```

> **Note on NeuTTS Mini 1 weights:** Because `neuphonic/neutts-mini-1` is hosted in a gated Hugging Face repository (NeuTTS Open License 1.1), the repository compiles cleanly out of the box with a deterministic PCM fallback synthesizer. To enable full on-device neural speech & 5-second voice cloning, accept the license on Hugging Face and follow [docs/VOICE_AND_OPENAI.md](docs/VOICE_AND_OPENAI.md).

---

## License

Blood Aura is open-source software licensed under the [MIT License](LICENSE). Built with [Blood XR](https://bloodxr.com/) by Josh Hamilton ([@nearbycoder](https://github.com/nearbycoder)).
