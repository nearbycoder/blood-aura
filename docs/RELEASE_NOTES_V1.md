# Blood Aura v1.0.0 — Open-Source Android XR Spatial OS for XREAL Aura

> **Release date:** December 2026 · **License:** MIT · **Project:** [Blood XR / Blood Aura](https://bloodxr.com/)

## Headline

**Blood Aura v1.0.0** is the first complete open-source spatial operating layer for **XREAL Aura** on **Android XR** — a 120 Hz additive Micro-OLED canvas purpose-built for the glasses' **70° field of view**, dual Sony **1920×1200 per-eye**, **120 Hz**, **1,050-nit** panels, driven by the **Snapdragon Reality Elite** Compute Puck with **48 TOPS** of on-device NPU compute.

It ships as one cohesive stack: a C++20 120 Hz Vulkan/OpenXR engine, nine real compiled **Blood 0.0.22** WASM XR worlds speaking `bxr.abi` v1, a private on-device voice agent with **NeuTTS Mini 1** and **Whisper** speech recognition, an IMAX-scale cinema and low-latency gaming cockpit, pro productivity and devtools, and a verified security and release pipeline.

## Try It Now

Live, zero-install, playable in any modern browser:

| Experience | Link |
| :--- | :--- |
| **Showcase Home** | [https://nearbycoder.github.io/blood-aura/](https://nearbycoder.github.io/blood-aura/) |
| **Live WASM Arcade** | [https://nearbycoder.github.io/blood-aura/arcade.html](https://nearbycoder.github.io/blood-aura/arcade.html) |
| **Remote Desktop Demo** | [https://nearbycoder.github.io/blood-aura/remote.html](https://nearbycoder.github.io/blood-aura/remote.html) |
| **Documentation** | [https://nearbycoder.github.io/blood-aura/docs.html](https://nearbycoder.github.io/blood-aura/docs.html) |

The arcade runs the actual compiled Blood WASM binaries in-browser through `bxr.abi` v1 — no mock videos, no server required.

## Headline Highlights

### 9 Real Compiled Blood 0.0.22 WASM XR Worlds

Nine genuine Blood 0.0.22 WebAssembly worlds ship in the release, all live-playable in-browser through the **`bxr.abi` v1** host contract:

| World | Gzip size |
| :--- | ---: |
| `blood-aura` | 101.9 KB |
| `aura-cinema` | 97.9 KB |
| `aura-zen` | 71.7 KB |
| `aura-cyberdeck` | 70.2 KB |
| `aura-tabletop` | 63.7 KB |
| `aura-pulse` | 63.2 KB |
| `aura-beats` | 61.7 KB |
| `aura-whiteboard` | 60.6 KB |
| `aura-solar` | 58.7 KB |

- **649.7 KB** gzip total (decimal KB, `tools/bench-all-xr.mjs` convention; `649,682` bytes) across all nine worlds, from `1,671,104` bytes raw.
- **`+0` WASM memory page growth** after warm-up across all nine binaries, enforced by `WasmExecutionGuard` and the unified benchmark gate.
- All nine binaries are real Blood 0.0.22 compiled outputs with valid `\0asm` headers and SHA-256 checksums recorded in [`site/assets/site-stats.json`](../site/assets/site-stats.json).
- Shared `bxr.abi` v1 runtime with a 3-world warm LRU cache, sub-5 ms hot-swap targets, and a 120 Hz frame pacing budget.

### On-Device NeuTTS Mini 1 + OpenAI Subscription PKCE + 100% Offline 24-Command NLU

- **NeuTTS Mini 1** running on-device via Q8_0 GGUF (~80 MB), with **22 voices**, **9 languages**, and **47 ms median time-to-first-audio**.
- **OpenAI subscription sign-in** through OAuth **PKCE S256** (plus API-key fallback), with encrypted token storage and no desktop dependency.
- **Whisper STT** on-device, **"Hey Aura"** wake-word with low-power pre-wake capture, and **Bose-style NLMS echo cancellation** so the agent can hear you while speaking.
- **100% offline 24-command natural-language understanding** — no network, no cloud, no telemetry required to control modes, windows, media, lighting, and the spatial stage.

### IMAX 200" Cinema, 120 Hz Hyper Gaming & 6DoF Sim Cockpit

- **IMAX 200-inch virtual cinema** with spatial audio, 3D LUT support, and **Watch Party** multi-viewer sync.
- **120 Hz hyper gaming** with **Moonlight/Sunshine** streaming and **USB-C DP-In** passthrough.
- **6DoF sim cockpit** with **TrackIR UDP `:4242`** head tracking, **Retro CRT** shader pipeline, and **OLED BFI** (black frame insertion).
- **10-band Bose-tuned parametric EQ** with soft-knee limiting and loudness normalization.

### Pro Productivity & Everyday Ecosystem

- **5-monitor remote desktop**, **120×36 SSH terminal**, and in-headset **GitHub PR / CI** workflows.
- **3D Tiling Window Manager** with spatial workspaces and hardware-aware LOD.
- **Airplane 3DoF horizon stabilizer** for travel, plus a **57 W PD governor** matching the Compute Puck's charging envelope.
- **6DoF smart-home control** with spatial calibration, **biometric vault** (Android Keystore-backed), **Guest Demo** mode, and a **RGB privacy LED shield** for camera-off assurance.

### Security, Performance & Quality Proof

| Gate | Result |
| :--- | :--- |
| **Lighthouse static budget gate** | **100/100** (`18/18` checks: 6 Performance, 8 Accessibility, 4 Best Practices) |
| **Security Audit CLI** | **100/100 · Grade A+** (`16/16` checks) |
| **Android JUnit 4 tests** | **7,576+** tests across 7 Gradle modules (148 test files) |
| **Node test suite** | **1,871+** tests |
| **C++20 strict audit** | **6 headers** compiled together with `-Wall -Wextra -Werror -Wpedantic` |
| **R8 / ProGuard** | **7-module** release hardening rules (app + 6 library consumer rule files) |
| **Web runtime dependencies** | **Zero** external npm runtime dependencies |

## Sideloading & Verification Quick-Start

Requirements: Node.js ≥ 20 (CI uses 22), Android SDK / Gradle for the APK build, and XREAL Aura glasses with the Snapdragon Reality Elite Compute Puck.

```bash
# 1. Run release preflight (site checks, security audit, WASM benchmark, test gates)
node scripts/release-preflight.mjs

# 2. Build and sideload Blood Aura to your XREAL Aura device
node scripts/sideload-aura.mjs

# 3. Download/quantize and verify the on-device NeuTTS Mini 1 model assets
node scripts/setup-neutts.mjs
```

Individual verification commands are also available:

```bash
npm test                              # all Node tests
node tools/lighthouse-budget.mjs --strict
node tools/security-audit-cli.mjs
node tools/bench-all-xr.mjs
cd android && gradle testDebugUnitTest assembleDebug --no-daemon
```

See [`docs/SECURITY_AND_VERIFICATION.md`](SECURITY_AND_VERIFICATION.md) for the full verification matrix and [`docs/SPECS_XREAL_AURA.md`](SPECS_XREAL_AURA.md) for hardware specifications.

## License & Credits

- **License:** [MIT](../LICENSE) — free to use, modify, and distribute.
- **Created by:** **Josh Hamilton** / **Blood XR** — [https://bloodxr.com/](https://bloodxr.com/)
- **On-device neural TTS:** **Neuphonic NeuTTS Mini 1**
- **Target hardware & platform:** **XREAL Aura** glasses and **Android XR**
- **Built with:** Blood 0.0.22 / `bxr.abi` v1, Kotlin, C++20, WebAssembly, and zero-dependency web technologies.

Thank you to everyone who tested, filed issues, and contributed to the Blood Aura 1.0.0 release.
