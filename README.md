<p align="center">
  <img src="./assets/icon.svg" width="112" height="112" alt="Blood Aura">
</p>

<h1 align="center">Blood Aura <sup>v1.1.1</sup></h1>

<p align="center">
  <strong>An open-source Android XR workspace for XREAL Aura</strong><br>
  Floating panels · Hand and touch input · 12 interactive worlds · Local voice shortcuts · Optional ChatGPT and NeuTTS integration · Powered by <a href="https://bloodxr.com/">Blood XR</a>
</p>

<p align="center">
  <a href="LICENSE"><img alt="MIT License" src="https://img.shields.io/badge/license-MIT-ff3b5c?style=flat-square"></a>
  <a href="docs/SPECS_XREAL_AURA.md"><img alt="Target: XREAL Aura" src="https://img.shields.io/badge/target-XREAL%20Aura-38bdf8?style=flat-square"></a>
  <a href="android/"><img alt="Android XR" src="https://img.shields.io/badge/platform-Android%20XR-3ddc84?style=flat-square"></a>
  <a href="docs/BLOOD_XR_WORLDS_AND_ENGINE.md"><img alt="Blood XR 0.0.26" src="https://img.shields.io/badge/engine-Blood%200.0.26-ff3b5c?style=flat-square"></a>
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

## Try a workspace

[Download Blood Aura v1.1.1](https://github.com/nearbycoder/blood-aura/releases/tag/v1.1.1) · [Installation and upgrade notes](docs/RELEASE_NOTES_V1.md)

Launch **Aura Solar** from **Apps → Worlds**, then open **Beats** beside it. Bring either window forward, park it on the shelf, or use **Step inside** for a full-screen view. In **Settings → Your space**, save the layout as **Night Studio**. After a restart, select **Open Night Studio** on the empty stage. It shows up to three recent spaces. In **Your space**, you can open or delete any saved layout. Reusing a name asks for confirmation. Deleting a layout leaves your open windows in place.

The workspace has no fixed limit on the number of window records. The stage shows a working set, with other windows available on the shelf. The renderer caps unfocused worlds at 30 frames per second and suspends parked or background worlds. Android and the device determine how many external activities can run at once.

### 5 Instant Spatial Modes

| Mode | What it changes |
| --- | --- |
| **Command Center** | Arranges work across a panoramic arc. |
| **IMAX Cinema** | Makes a wide viewing surface the focus and requests darker surroundings. |
| **Hyper Gaming** | Requests 120 Hz and a low-latency gaming layout. |
| **Focus Pod** | Keeps one panel in front with the rest within reach. |
| **Spatial Sandbox** | Places windows around the room for mixed activities. |

### Use your voice or keyboard

- **Without an account**, tap the voice orb and try “Open Solar”, “Switch to Focus Pod”, “Recenter” or “Open space Night Studio”. Use the full name of a saved space. These single commands run locally. For a microphone-free alternative, type one under **Settings → Voice and account → Workspace shortcuts** and choose **Run**. Typed shortcuts stay local even when signed in.
- **With an account**, choose **Sign in with ChatGPT** or connect an API key. The app includes a PKCE sign-in flow, a streaming conversation client and [24 spatial tool commands](shared/protocol/aura_commands.json). Access depends on account and provider support. The **Run** field only accepts local shortcuts. Connected conversations use the voice orb.
- **Speech input** uses Android speech recognition by default. Its network behavior depends on the installed recognizer. The app asks for microphone access when you start listening. Stopping the app stops recognition and playback. Signing out clears the in-memory conversation.
- **Speech output** uses an installed offline Android voice while the selected neural voice is unavailable. Tap **Play sample** to check the language. Captions remain available without a matching Android voice.
- **Optional [NeuTTS Mini 1](https://huggingface.co/neuphonic/neutts-mini-1)** builds synthesize 24 kHz speech locally. The playback download includes 22 voices and takes about 81 MB. Add voice cloning (49 MB) or Japanese (108 MB) separately. Completed files survive cancellation and public voices can be repaired without a token. See [Voice setup](docs/VOICE_AND_OPENAI.md).

---

## Live Demos on GitHub Pages

| Showcase | URL | What's Inside |
| :--- | :--- | :--- |
| **Spatial OS Simulator & 24 Interactive Labs** | [nearbycoder.github.io/blood-aura/](https://nearbycoder.github.io/blood-aura/) | Live 3D spatial simulator, 5 modes, 24-tool voice console, 22-voice × 9-language matrix, 24 lazy-mounted interactive labs, feature atlas with 49 live HD video demos, command palette, and guided tour. |
| **12-World Blood XR WASM Arcade** | [nearbycoder.github.io/blood-aura/arcade.html](https://nearbycoder.github.io/blood-aura/arcade.html) | Play all 12 compiled Blood 0.0.26 WASM worlds in the browser with live benchmarks and `?world=<id>` deep links. |
| **49 Live HD Feature Demos & 16-Chapter Reel** | [nearbycoder.github.io/blood-aura/#demo-reel-mount](https://nearbycoder.github.io/blood-aura/#demo-reel-mount) | Chrome CDP + FFmpeg captured HD demos of every subsystem and world, browsable in the feature atlas, plus the 16-chapter master demo reel (`site/media/blood-aura-demo-reel.mp4`). |
| **Mobile Compute Puck LAN Remote PWA** | [nearbycoder.github.io/blood-aura/remote.html](https://nearbycoder.github.io/blood-aura/remote.html) | Installable offline-first companion remote with demo loopback, pairing/security explainer, dimming/refresh controls, and `bloodaura://` beam cheatsheet. |
| **Searchable Architecture & Docs Hub** | [nearbycoder.github.io/blood-aura/docs.html](https://nearbycoder.github.io/blood-aura/docs.html) | Cmd+K searchable guide cards linked to all 19 `docs/*.md` guides, copyable CLI commands, and embedded 24-command Architecture Explorer. |

---

## What runs on Android

| Surface | Behavior |
| --- | --- |
| Blood XR worlds | The app loads native libraries built from the same Blood sources as the web arcade. The renderer uses OpenGL ES 3. OpenXR provides stereo views on a compatible runtime. |
| Apps and sites | The launcher lists Android launchable activities. An external app or web link opens through Android. Workspace entries can bring them to the foreground. Android owns the other apps’ surfaces and lifecycle. |
| Controls | Use touch on a phone or emulator. Hand input requires an Android XR session, tracking support and permission. Brightness, refresh rate, lens tint and video input depend on available platform controls. |
| Sound | The app routes world effects through Android and updates their positions when windows move. Muting and parking silence the corresponding playback. |
| Verification | JVM tests, Android emulation, hosted browser tests and simulated OpenXR can exercise different parts of the stack. Physical Aura tracking, optics, external video, sustained frame rates and thermal behavior need hardware checks. |

The [hardware guide](docs/SPECS_XREAL_AURA.md) describes design targets. For the current Android configuration, see the [manifest](android/app/src/main/AndroidManifest.xml) and [app build](android/app/build.gradle.kts).

### Android modules

| Module | Responsibility |
| --- | --- |
| `:app` | Activity lifecycle, XR session, installed app catalog, permissions and platform actions. |
| `:core-xr` | Workspace state, command contracts, hardware models and input processing. |
| `:core-ui` | Shared Compose controls, themes, voice orb and captions. |
| `:feature-workspace` | Window layout, saved spaces, launcher, dock and settings. |
| `:feature-openai` | Account sessions, token storage, streaming responses and tool execution. |
| `:feature-voice` | Speech recognition, local shortcuts, conversation turns and speech playback. |
| `:native-neutts` | Optional NeuTTS JNI integration, model management and PCM playback. |
| `:native-bloodxr` | Native world loading, rendering, input and spatial sound effects. |

---

## 12 Compiled Blood 0.0.26 WASM XR Worlds

The Android and browser builds share world sources and the `bxr.abi` v1 contract. Frame rates in the table are targets. The [benchmark](tools/bench-all-xr.mjs) exercises WASM updates and checks linear-memory growth during warmed frames. Actual rendering, input and display latency depend on the host.

| World (`id`) | Artifact | Target | Scenario | Gzip | Raw | Page Growth |
| :--- | :--- | :---: | :--- | ---: | ---: | :---: |
| **Blood Aura Stage** (`blood-aura`) | `blood-aura.wasm` | **120 Hz** | All 5 spatial modes · flagship OS stage | 98.7 KB | 266,527 B | **+0** |
| **Aura Pulse** (`aura-pulse`) | `aura-pulse.wasm` | **120 Hz** | Playable arcade round | 59.4 KB | 156,520 B | **+0** |
| **Aura Cinema** (`aura-cinema`) | `aura-cinema.wasm` | **90 Hz** | All 4 cinema environs | 94.2 KB | 254,663 B | **+0** |
| **Aura Zen** (`aura-zen`) | `aura-zen.wasm` | **90 Hz** | Meditation ripples · steady scene | 67.9 KB | 173,651 B | **+0** |
| **Aura Solar** (`aura-solar`) | `aura-solar.wasm` | **120 Hz** | Solar system orrery · steady scene | 55.3 KB | 139,679 B | **+0** |
| **Aura Beats** (`aura-beats`) | `aura-beats.wasm` | **120 Hz** | Music grid / synth sequencer | 58.6 KB | 153,405 B | **+0** |
| **Aura Whiteboard** (`aura-whiteboard`) | `aura-whiteboard.wasm` | **120 Hz** | Air-sculpting whiteboard | 56.9 KB | 148,569 B | **+0** |
| **Aura Tabletop** (`aura-tabletop`) | `aura-tabletop.wasm` | **90 Hz** | Holographic chess / tabletop | 58.9 KB | 151,443 B | **+0** |
| **Aura Cyberdeck** (`aura-cyberdeck`) | `aura-cyberdeck.wasm` | **120 Hz** | Holographic telemetry deck | 66.4 KB | 184,185 B | **+0** |
| **Aura Earth** (`aura-earth`) | `aura-earth.wasm` | **90 Hz** | Faceted globe · city beacons & satellites | 64.4 KB | 172,039 B | **+0** |
| **Aura Synth** (`aura-synth`) | `aura-synth.wasm` | **120 Hz** | 5-bay modular synth · patch cables | 59.6 KB | 154,887 B | **+0** |
| **Aura Studio 3D** (`aura-studio3d`) | `aura-studio3d.wasm` | **120 Hz** | Voxel sculpt · CAD turntable | 62.3 KB | 160,749 B | **+0** |
| **Total** | **12 binaries** | **8 × 120 Hz, 4 × 90 Hz** | Warm WASM benchmark | **802.8 KB** | **2,116,317 B** | **+0** |

The [published manifest](site/assets/site-stats.json) records SHA-256 hashes and gzip level 9 sizes in bytes. This table uses decimal KB. The [engineering guide](docs/WORLDS_12_SHOWCASE.md) shows the same artifacts in KiB.

---

## Verification

| Check | What it covers |
| --- | --- |
| Android debug and release tests | Protocol behavior, saved layouts, window focus, installed app changes, account transitions, microphone access and playback. |
| [APK verification](tools/verify-release.mjs) | Version, supported ABIs, native library alignment, world binaries and sound effects in both packages. |
| [Browser smoke test](tools/test-world-player.mjs) | Chrome, real WASM, scoped service-worker caches, deep links and offline playback. |
| [Static site checks](tools/verify-site.mjs) | Asset and link integrity. Separate budget and security scripts inspect source and bundle characteristics. |
| [World tests](tests/android-worlds.test.mjs) | Desktop builds of the native worlds and a headless graphics check when EGL and GLES are available. |

---

## Repository Structure

```text
blood-aura/
├── android/
│   ├── app/                  # Android XR app shell, MainActivity, Jetpack XR Subspace/SpatialPanel
│   ├── core-xr/              # Shared 24-command protocol, XREAL Aura hardware profile, hand/puck/dimming/audio/DP-In
│   ├── core-ui/              # Compose design system: theme, type, icons, controls, voice orb
│   ├── feature-workspace/    # Spatial window manager, six layout solvers and saved spaces
│   ├── feature-openai/       # OpenAI ChatGPT Subscription OAuth 2.0 PKCE + 24-tool streaming Responses client
│   ├── feature-voice/        # Voice turns, shortcuts, Android speech and barge-in
│   ├── native-neutts/        # Optional NeuTTS Mini 1 bridge, AudioTrack and voice cloning
│   └── native-bloodxr/       # Runs and draws the 12 Blood XR worlds (OpenGL ES 3, OpenXR)
├── xr-engine/                # Real Blood 0.0.26 3D spatial OS worlds (compiles to WASM + android-arm64)
├── vendor/blood-xr/          # Vendored Blood XR engine (https://bloodxr.com)
├── shared/protocol/          # Canonical aura_commands.json (5 modes, 24 spatial tools)
├── site/                     # GitHub Pages showcase, 24-lab hub, 12-world arcade, 49 video demos, remote PWA
├── docs/                     # Hardware, architecture, perf, security, 12-world & subsystem guides (19 docs)
├── tools/                    # build-*-xr, bench-all-xr, perf-regression-gate, bundle-size-analyzer, build-demo-reel
├── scripts/                  # doctor, setup-neutts, sideload-aura, dev-bloodxr, release-preflight
└── tests/                    # Node test suites (protocol, conformance, site, WASM/ABI, security, benchmarks)
```

---

## Quick Start

### Browser

The checked-in WASM files work with a static HTTP server. With Node.js 22 or newer, run the following commands from the repository root.

```bash
npm run test:ci
npm run serve:site
```

Open [the showcase](http://127.0.0.1:4173/) or [launch Solar](http://127.0.0.1:4173/arcade.html?world=aura-solar). On a separate terminal, run `npm run test:browser` with Chrome or Chromium installed. Set `CHROME_BIN` to the browser executable if needed. This check runs the actual player and service worker, including offline launches.

### Android

Use JDK 21, Gradle 8.11.1, Android SDK 36, Build Tools 36.0.0, NDK 28.0.13004108 and CMake 3.22.1. Set `ANDROID_HOME` to the SDK and have `unzip` on your path. The native world libraries are checked in.

```bash
cd android
gradle testDebugUnitTest testReleaseUnitTest :app:assembleDebug :app:assembleRelease :app:lintDebug
cd ..
node tools/verify-release.mjs
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
```

The debug APK supports ARM64 devices and x86-64 emulators. The optimized release at `android/app/build/outputs/apk/release/app-release-unsigned.apk` ships ARM64 only. Sign it with your own release key before distribution. The default build uses Android’s installed voices. For native NeuTTS, supply the compatible Prefab AAR at `android/native-neutts/libs/neutts.aar` before building and follow the [model setup guide](docs/VOICE_AND_OPENAI.md).

Follow the [device checklist](docs/ANDROID_DEVICE_VALIDATION.md) to test saved spaces, voice shortcuts, rendering, audio and headset input.

### Rebuild the worlds and run the full suite

The [workspace](workspace.blood) pins Blood 0.0.26. The [CI workflow](.github/workflows/android-ci.yml) lists Linux compiler and graphics dependencies. Once Blood is on your path, fetch packages and run the checks below.

```bash
blood pkg fetch
npm run build:xr
node tools/android-worlds.mjs --check
npm run verify:all
npm run perf:gate
npm run stats:check
```

If you edit a world, set `ANDROID_NDK_HOME` to the NDK and run `node tools/android-worlds.mjs` to regenerate both Android architectures. After changing generated content, run `npm run stats:generate` and review the changed files.

---

## Documentation Index

| Guide | Focus |
| :--- | :--- |
| [SPECS_XREAL_AURA.md](docs/SPECS_XREAL_AURA.md) | XREAL Aura hardware specification, additive optics rules, and spatial UX constraints. |
| [ANDROID_DEVICE_VALIDATION.md](docs/ANDROID_DEVICE_VALIDATION.md) | Emulator setup, offline workspace checks and hardware tests for XREAL Aura. |
| [ARCHITECTURE.md](docs/ARCHITECTURE.md) | System architecture, 8-module Android XR graph, protocol bus, and Blood XR integration. |
| [GESTURES_AND_UX.md](docs/GESTURES_AND_UX.md) | 26-joint hand tracking, gesture grammar, radial wheel, Puck controls, and accessibility. |
| [CINEMA_AND_GAMING.md](docs/CINEMA_AND_GAMING.md) | IMAX Cinema modes, watch party sync, 3D LUTs, Hyper Gaming, USB-C DP-In, and controller UX. |
| [PRO_GAMING_AND_SIM_COCKPIT.md](docs/PRO_GAMING_AND_SIM_COCKPIT.md) | Pro 120 Hz gaming, cloud play, retro CRT, 6DoF flight/sim cockpit, Wave 15 multiplayer, and hardware subsystems. |
| [SPATIAL_AUDIO_AND_MEDIA.md](docs/SPATIAL_AUDIO_AND_MEDIA.md) | Per-window spatial audio buses, Bose EQ, media pipeline, and spatial sound-field math. |
| [VOICE_AND_OPENAI.md](docs/VOICE_AND_OPENAI.md) | NeuTTS Mini 1 setup, 22 voices / 9 languages, voice cloning, and OpenAI Subscription OAuth PKCE. |
| [VOICE_AI_AGENTIC_ENGINE.md](docs/VOICE_AI_AGENTIC_ENGINE.md) | On-device Whisper STT, wake word, offline 24-command NLU, agentic OpenAI workflows, and NLMS echo cancellation. |
| [PRODUCTIVITY_AND_DEVTOOLS.md](docs/PRODUCTIVITY_AND_DEVTOOLS.md) | Multi-monitor remote desktop, GitHub cards, spatial terminals, and the 17 Wave 14 productivity subsystems. |
| [ECOSYSTEM_TRAVEL_AND_PRIVACY.md](docs/ECOSYSTEM_TRAVEL_AND_PRIVACY.md) | Travel/airplane stabilization, smart home 6DoF, multi-device sync, biometric vault, and privacy shield. |
| [BLOOD_XR_WORLDS_AND_ENGINE.md](docs/BLOOD_XR_WORLDS_AND_ENGINE.md) | Current renderer and catalog links, plus the historical `bxr.abi` v1 engine design. |
| [WORLDS_12_SHOWCASE.md](docs/WORLDS_12_SHOWCASE.md) | 12-world catalog, source and artifact map, memory checks and per-world telemetry. |
| [BLOOD_XR_PLUGIN_GUIDE.md](docs/BLOOD_XR_PLUGIN_GUIDE.md) | Writing, packaging, and installing sandboxed Blood XR worlds, skills, and plugins. |
| [WEB_SHOWCASE_AND_PWA.md](docs/WEB_SHOWCASE_AND_PWA.md) | Zero-build GitHub Pages showcase, 24 interactive labs, 12-world WASM arcade, 49 HD video demos, PWA caching, and Puck LAN remote. |
| [PERFORMANCE_ENGINEERING.md](docs/PERFORMANCE_ENGINEERING.md) | 120 Hz frame budgets, C++20 hot path, 10 zero-GC Kotlin engines, WASM `+0` growth, adaptive web DPR, and perf regression SLA. |
| [SECURITY_AND_VERIFICATION.md](docs/SECURITY_AND_VERIFICATION.md) | Threat model, crypto controls, R8/ProGuard rules, C++20 audit, and full continuous verification matrix. |
| [SWARM_200_ROADMAP.md](docs/SWARM_200_ROADMAP.md) | 200-subagent expansion and performance roadmap across Waves 3–17. |
| [RELEASE_NOTES_V1.md](docs/RELEASE_NOTES_V1.md) | Current Android downloads, installation guidance and test coverage. |

Additional references: [LICENSE](LICENSE), [shared/protocol/aura_commands.json](shared/protocol/aura_commands.json), [site/assets/site-stats.json](site/assets/site-stats.json), [site/media/blood-aura-demo-reel.mp4](site/media/blood-aura-demo-reel.mp4), and [site/docs.html](https://nearbycoder.github.io/blood-aura/docs.html).

---

## License

Blood Aura is open-source software licensed under the [MIT License](LICENSE). Built with [Blood XR](https://bloodxr.com/) by Josh Hamilton ([@nearbycoder](https://github.com/nearbycoder)).
