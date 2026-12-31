# Contributing to Blood Aura

Thank you for helping build **Blood Aura** — the open-source Android XR spatial OS for **XREAL Aura**, powered by **Blood XR** (`bloodxr.com`, Blood 0.0.28), local **NeuTTS Mini 1**, and **OpenAI Subscription** voice control.

Blood Aura is MIT-licensed. By contributing, you agree your contributions are licensed under the same [MIT License](LICENSE). For security vulnerabilities, **do not open a public issue** — follow [SECURITY.md](SECURITY.md).

---

## Code of Conduct

Be respectful, assume good faith, and keep discussion focused on the work. Harassment, personal attacks, and discriminatory language are not welcome in issues, pull requests, or reviews; maintainers may moderate or close contributions that break this standard. Disagree with ideas, not people, and keep technical feedback specific and actionable.

---

## 1. Quick Start

### Prerequisites

| Tool | Version | Used for |
| :--- | :--- | :--- |
| **Git** + GitHub account | any recent | Fork, clone, PRs |
| **Node.js** | **≥ 20** (CI uses 22) | Site, simulator, WASM build scripts, Node tests |
| **Blood compiler** | **0.0.28** (pinned in `workspace.blood`) | `xr-engine/` world/game packages → WASM + ARM64 |
| **Clang + LLD (`wasm-ld`)** | Clang 19+ | WebAssembly builds |
| **g++ / Clang++** | C++20-capable | Host compile audit of C++20 engine headers |
| **JDK** | **21** (Kotlin `jvmTarget = 17`) | Android/Kotlin builds |
| **Kotlin** | **2.1.20** (resolved via Gradle version catalog) | Android XR modules |
| **Android SDK** | Platform **36**, build-tools **36.0.0** | Android XR app & modules |
| **Android NDK** | **r28+** (`28.0.13004108`) | `native-neutts`, `native-bloodxr`, `android-arm64` Blood builds |
| **CMake** | **3.22.1** | Native modules |
| **Gradle** | **8.11.1** (AGP 8.10.1) | Android builds/tests |
| **ADB** | Android platform-tools | Installing on the XREAL Aura Compute Puck |

Optional: a physical XREAL Aura (glasses + Compute Puck), a Hugging Face account with the NeuTTS Mini 1 license accepted (only for real on-device neural TTS, see [VOICE_AND_OPENAI.md](docs/VOICE_AND_OPENAI.md)), and Android Studio for Compose/XR previews.

### Fork and clone

```sh
gh repo fork nearbycoder/blood-aura --clone   # or fork on GitHub, then git clone your fork
cd blood-aura
git remote add upstream https://github.com/nearbycoder/blood-aura.git
git checkout -b feat/short-description
```

### Install the Blood compiler (0.0.28)

```sh
curl -fsSLO https://raw.githubusercontent.com/anomalyco/blood/c3b7430d145ebedb7248e0b92a86780d14c8c211/tools/install/install.sh
echo "29e42b571c5a519500dd65a94a285d20ade25f9a953f78c935f139309b526251  install.sh" | sha256sum --check
sh install.sh --version 0.0.28
export PATH="$HOME/.blood/bin:$PATH"
blood --version
blood pkg fetch
```

`workspace.blood` pins `toolchain: "0.0.28"`. Blood fetches the pinned version if you have another installed. The builders use `~/.blood/bin/blood` by default. Set `BLOOD_BIN=/path/to/blood` for a custom installation. Run `npm run doctor` from the project root to check the active compiler.

### Quick verification commands

All commands run from the repository root with **zero npm runtime dependencies**. Use `npm run doctor` first on a fresh checkout, and `npm run verify:all` (or `npm run preflight` before a release) before opening or merging a PR.

| Command | What it verifies | When to run |
| :--- | :--- | :--- |
| `npm run verify:all` | `verify:site` → `verify:lighthouse --strict` (100/100 budget gate) → `verify:security --strict` → `bench:xr` → `npm test` | Before every PR / release candidate |
| `npm run preflight` | Unified release gate (`scripts/release-preflight.mjs`) running 5 in-process gates: site verification, Lighthouse budget (`≥ 95`), security audit (Grade A+ / `ok`), site manifest freshness, and the 9-WASM benchmark gate (`--fast` skips the benchmark) | Before tagging a release or merging release work |
| `npm run doctor` | Environment health report (`scripts/doctor.mjs`): Node, Blood 0.0.28, Clang/wasm-ld, g++, JDK, Android SDK/NDK, CMake, Gradle, ADB. Add `-- --strict` to exit non-zero on required failures | After cloning or changing your toolchain |
| `npm run bench:xr` | Unified 120 Hz benchmark + memory-leak regression gate (`tools/bench-all-xr.mjs`) across every `site/xr/*.wasm`: zero WASM page growth after warm-up, p99 ≤ 50% of the refresh budget | After changing any XR world, host, or engine |
| `npm run build:xr` | Builds all Blood 0.0.28 worlds via `tools/build-all-xr.mjs` into `site/xr/*.wasm` and validates `\0asm` magic/version, sizes and digests | After changing `xr-engine/` |
| `npm run dev:xr` | LAN-only watch → rebuild → HTTP + SSE hot-reload server (`scripts/dev-bloodxr.mjs`) for on-device iteration. e.g. `npm run dev:xr -- --world solar --host 192.168.1.40 --port 7788` | While live-editing a world on XREAL Aura |

Focused gates used during development:

```sh
npm test                                  # all Node --test suites
npm run test:ci                           # curated CI protocol/site/labs suite
npm run verify:site                       # node tools/verify-site.mjs
npm run verify:lighthouse                 # node tools/lighthouse-budget.mjs --strict (must be 100/100)
npm run verify:security                   # node tools/security-audit-cli.mjs --strict
node --test tests/cpp-headers-audit.test.mjs
node --test tests/proguard-rules.test.mjs
node --test tests/lighthouse-budget.test.mjs tests/pwa-offline.test.mjs tests/labs-hub.test.mjs
node --test tests/build-all-xr.test.mjs tests/dev-bloodxr.test.mjs tests/bench-all-xr.test.mjs
```

### Build the web showcase & Blood XR stage

```sh
npm run build:xr          # tools/build-all-xr.mjs -> site/xr/*.wasm (12 worlds)
npm test                  # Node test suites (protocol, site, xr-engine, labs, gates, …)
npm run build:site        # build:xr + node tools/verify-site.mjs
npm run serve:site        # local preview at http://localhost:4173
```

There are **no npm runtime dependencies**; the site is plain ES modules. `tools/build-all-xr.mjs` discovers every `tools/build-*.mjs` world builder, prints raw and gzipped sizes for each `.wasm`, copies each binary into `site/xr/`, and can emit a deterministic manifest (`--manifest-only --json`). Do not hand-edit `site/xr/host/`; edit `vendor/blood-xr/host/` if the host itself needs a change. Regenerate `site/assets/site-stats.json` with `npm run stats:generate` after changing `site/js`, `docs`, or `site/xr`; `npm run stats:check` must pass.

### Build and test the Android XR app

```sh
cd android

# Full test and packaging checks used by CI
gradle testDebugUnitTest testReleaseUnitTest :app:assembleDebug :app:assembleRelease --no-daemon
node ../tools/verify-release.mjs   # requires unzip

# Faster targeted runs while iterating
gradle :core-ui:testDebugUnitTest
gradle :core-xr:testDebugUnitTest
gradle :feature-workspace:testDebugUnitTest
gradle :feature-openai:testDebugUnitTest
gradle :feature-voice:testDebugUnitTest
gradle :native-neutts:testDebugUnitTest
gradle :native-bloodxr:testDebugUnitTest
```

Install on the Compute Puck (Developer options + USB debugging enabled):

```sh
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb logcat -s BloodAura BloodXrHost AuraVoice NeuTts
```

> A clean checkout uses offline Android speech. Native tests include a deterministic PCM implementation. **Never commit** `android/native-neutts/libs/neutts.aar`, `.gguf` model files, `cloned_voices/`, or APKs (see `.gitignore`).

The app ships prebuilt `libworld_*.so` files in `android/native-bloodxr`. CI builds the desktop and web worlds from source and checks the Android libraries against the lockfile. After changing a world under `xr-engine/` or the engine, rebuild the Android libraries and commit them together with the updated lockfile.

```sh
cd ..  # repository root
export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/28.0.13004108"   # r27 or newer
node tools/android-worlds.mjs                 # every world, for glasses and the emulator
node tools/android-worlds.mjs --only aura-zen # or just one
node tools/android-shaders.mjs                # after changing vendor/blood-xr/host/gl/shaders.js
node tools/android-sounds.mjs                 # after changing the engine's built-in sound effects
node tools/android-worlds.mjs --desktop /tmp/worlds && node tools/android-world-pictures.mjs /tmp/worlds   # launcher pictures
```

The Android player uses one pre-rendered variation of each built-in Blood XR effect. Focused windows and immersive worlds play through SoundPool with head-relative stereo, distance, pitch, volume and mute. Side previews run silently at up to 30 fps. Parking a world pauses its simulation. On Linux with Mesa, run the same checks as the world build in CI with the following command.

```sh
AURA_REQUIRE_RENDERER=1 LIBGL_ALWAYS_SOFTWARE=1 node --test tests/android-worlds.test.mjs tests/android-sounds.test.mjs
```

### Test the Blood packages directly

```sh
export PATH="$HOME/.blood/bin:$PATH"
blood pkg lock                 # after adding/changing a package dependency
blood check xr-engine --frozen # typecheck the main stage and check ownership
blood test xr-engine --frozen  # test stage handles and panel isolation
(cd xr-engine/pulse && blood test . --frozen)  # test one standalone world
blood guide                    # offline language guide
blood guide traps
```

Run `blood check` and `blood test` sequentially in a workspace. Each standalone world has its own workspace. [Android CI](.github/workflows/android-ci.yml) runs the main stage tests and each world with a `*_tests.blood` file after `npm run build:xr`.

---

## 2. Repository Map

| Path | Responsibility |
| :--- | :--- |
| `shared/protocol/aura_commands.json` | **Canonical** spatial protocol: schemaVersion `1.0.0`, 5 modes, 24 AI/voice/hand commands |
| `android/core-xr/` | Shared protocol models/codec/bus, XREAL Aura hardware profile, dimming, hand-gesture engine, Puck touchpad, spatial audio router, DP-In manager, module slots |
| `android/feature-workspace/` | Unlimited spatial window manager, 6 layout solvers, LOD hibernation, snapshots, plausible-command dispatcher, additive-optics Compose UI (radial wheel, cinema deck, gaming HUD, dock, launcher) |
| `android/feature-openai/` | OAuth 2.0 PKCE (Subscription) + encrypted token vault, Responses API SSE client, 24-tool definitions, persona/privacy helpers |
| `android/core-ui/` | Compose design system shared by every screen |
| `android/feature-voice/` | Full-duplex voice orchestrator, 4-mic capture/VAD/barge-in, STT bridges, sentence streaming, voice orb + word-synced captions UI |
| `android/native-neutts/` | C++/JNI NeuTTS Mini 1 bridge (`neutts.h`), Q8_0 model manager, 24 kHz low-latency player, voice cloning, fallback synth |
| `android/native-bloodxr/` | JNI/OpenXR Blood XR host (`libbloodxr_host.so`), `bxr.abi` dlopen loader, Kotlin bridge, 9-world catalog, header-only C++20 perf/Vulkan engine headers |
| `android/app/` | Android XR entry point, Jetpack XR shell, runtime wiring, platform actions (launch apps, refresh, brightness, captures) |
| `xr-engine/` | Blood 0.0.28 root stage (`stage.blood`, `commands.blood`, `exports.blood`, `package.blood`) → `blood-aura.wasm` + ARM64 |
| `xr-engine/<world>/` | Self-contained Blood 0.0.28 mini-game worlds: `pulse/`, `cinema/`, `zen/`, `solar/`, `beats/`, `whiteboard/`, `tabletop/`, `cyberdeck/`, `earth/`, `synth/`, `studio3d/` |
| `vendor/blood-xr/` | Vendored Blood XR engine packages (`engine/*`), JS host (`host/*`), native build helpers (`native/*`) |
| `site/` | GitHub Pages showcase, PWA (`manifest.webmanifest`, `sw.js`), live spatial simulator, 18-lab Labs Hub, voice console, generated `site/xr/` |
| `scripts/` | `doctor.mjs`, `dev-bloodxr.mjs`, `release-preflight.mjs`, `setup-neutts.mjs`, `sideload-aura.mjs` |
| `tools/` | `build-all-xr.mjs`, `build-<world>.mjs`, `bench-all-xr.mjs`, `verify-site.mjs`, `lighthouse-budget.mjs`, `security-audit-cli.mjs`, `serve-site.mjs` |
| `tests/` | Node tests: protocol schema, site/labs/PWA, Blood XR WASM/ABI/commands, C++ header audit, R8 rules, Lighthouse budget, security audit, benchmarks |
| `docs/` | Hardware specs, architecture, voice/OpenAI setup, gestures/UX, cinema/gaming, Blood XR worlds & engine, web showcase/PWA, security & verification |

---

## 3. Protocol-First Changes

`shared/protocol/aura_commands.json` is the **single source of truth** for the 5 workspace modes and 24 spatial commands. Every layer mirrors it:

```
shared/protocol/aura_commands.json
        │
        ├── android/core-xr          AuraEnums.kt, AuraCommand.kt, AuraProtocolCodec.kt, AuraCommandBus.kt
        ├── android/feature-workspace AuraCommandDispatcher.kt (single writer of AuraWorkspaceState)
        ├── android/feature-openai    AuraToolDefinitions.kt (embedded verbatim; unit-tested against JSON)
        ├── site/js/protocol-data.js  browser mirror (modes, commands, apps, themes, layouts)
        ├── site/js/voice-parser.js   natural-language → tool calls
        ├── xr-engine/commands.blood  aura_command opcodes, text command parser, bxr_tool voice hooks
        └── docs/ + tests/            user/developer docs, protocol/site/dispatcher/tool tests
```

### Rules

1. **Edit the JSON first.** Any new command, mode, enum value, parameter, or description change starts in `shared/protocol/aura_commands.json`.
2. **Use the exact wire vocabulary.** Enum wire values are `snake_case` (`command_center`, `imax_cinema`, `world_6dof`, `laser_pointer`, `seek_forward`, …). Kotlin `@SerialName` values, `site/js/protocol-data.js`, and `xr-engine` text commands must match.
3. **Keep all mirrors in sync in the same PR:**
   - Kotlin: `AuraEnums.kt`, `AuraCommand.kt`, `AuraProtocolCodec.kt`, `AuraWorkspaceState.kt` (if state changes), `AuraCommandDispatcher.kt` (handle + summary + rollback semantics).
   - OpenAI tools: `AuraToolDefinitions.kt` embeds all commands **verbatim**; update it and let `AuraToolDefinitionsTest` verify exact equality with the JSON.
   - Web: `site/js/protocol-data.js` (modes/commands/catalogs), `site/js/voice-parser.js` (phrases), simulator/renderer if behavior changes.
   - Blood XR: `xr-engine/commands.blood` opcode/text/`tool_call` mapping if the stage should react; `xr-engine/stage.blood` defaults if modes change.
   - Docs: update [ARCHITECTURE.md](docs/ARCHITECTURE.md), [GESTURES_AND_UX.md](docs/GESTURES_AND_UX.md), [CINEMA_AND_GAMING.md](docs/CINEMA_AND_GAMING.md), [VOICE_AND_OPENAI.md](docs/VOICE_AND_OPENAI.md) as relevant.
4. **Tests are part of the protocol change.** Update `tests/protocol.test.mjs` (mode list, command count `24` and validity), `tests/site.test.mjs` (simulator/voice console expectations), `AuraToolDefinitionsTest`, `AuraCommandDispatcherTest`, `AuraHandGestureEngineTest` / `SpatialLayoutEngineTest` as needed, and `tests/xr-engine.test.mjs` for new stage opcodes/tools.
5. **Bump `schemaVersion` when the change is breaking.** Additive fields/commands can stay within `1.0.0` if all mirrors/tests are updated; removing/renaming/re-typing requires a version bump and a compatibility note.
6. **State & snapshots:** `AuraWorkspaceState` is serialized into `AuraCommandResult.stateJson`, OpenAI system-prompt summaries, and workspace snapshots. Add fields with defaults so older snapshots still load.
7. **Rollback contract:** `AuraCommandDispatcher` is the single writer. A failed command must roll the published state back to the last committed snapshot and return `AuraCommandResult(success = false, summary = …)`. New handlers must follow this pattern.

---

## 4. Authoring New Blood 0.0.28 XR Worlds

Each world exports `bxr.abi` v1 and has a matching builder. The main stage uses the root workspace. The other 11 worlds pin the same compiler in their own `workspace.blood` files.

| World | Source directory | Output | Role |
| :--- | :--- | :--- | :--- |
| Blood Aura stage | `xr-engine/` (`stage.blood`, `commands.blood`) | `site/xr/blood-aura.wasm` | Main 3D spatial OS stage |
| Aura Pulse | `xr-engine/pulse/` | `site/xr/aura-pulse.wasm` | Spatial reflex / rhythm arcade |
| Aura Cinema | `xr-engine/cinema/` | `site/xr/aura-cinema.wasm` | IMAX cinema environment |
| Aura Zen | `xr-engine/zen/` | `site/xr/aura-zen.wasm` | 90 Hz meditation garden |
| Aura Solar | `xr-engine/solar/` | `site/xr/aura-solar.wasm` | Orbital solar system |
| Aura Beats | `xr-engine/beats/` | `site/xr/aura-beats.wasm` | Spatial music sequencer |
| Aura Whiteboard | `xr-engine/whiteboard/` | `site/xr/aura-whiteboard.wasm` | Additive canvas / sketches |
| Aura Tabletop | `xr-engine/tabletop/` | `site/xr/aura-tabletop.wasm` | Spatial chess tabletop |
| Aura Cyberdeck | `xr-engine/cyberdeck/` | `site/xr/aura-cyberdeck.wasm` | Dev telemetry cockpit |
| Aura Earth | `xr-engine/earth/` | `site/xr/aura-earth.wasm` | Interactive globe |
| Aura Synth | `xr-engine/synth/` | `site/xr/aura-synth.wasm` | Modular synthesizer |
| Aura Studio 3D | `xr-engine/studio3d/` | `site/xr/aura-studio3d.wasm` | Voxel sculpting |

### Recipe: add a new world

1. **Create `xr-engine/<world>/`** with `package.blood`, `exports.blood`, `<world>.blood`, `workspace.blood`, `README.md`, and optional `<world>_tests.blood` (copy `xr-engine/solar/` or `xr-engine/beats/` as a template). Keep `caps: []`; declare your symbols in `ffi: Ffi { symbols: ["bxr_*", "<prefix>_*"] }`.
2. **Export `bxr.abi` v1.** Keep the required `bxr_*` exports; add `*_state(h, out)` plus focused setters (e.g. `name_set_x(h, val)`). Return the number of words written from `*_state`; write `out[OUT_BODIES] = 0`, `out[OUT_HOLDS] = 0` when the world does not use physics/holds.
3. **Follow the 120 Hz discipline.** Spawn all reusable entities hidden during `setup()`, use fixed arrays in `step`, zero sky/fog in `MODE_AR` / `BLEND_ADDITIVE`, freeze simulation when `f.dt == 0`, and never create meshes/materials per frame.
4. **Add `tools/build-<world>.mjs`** (copy `tools/build-solar.mjs`, update package/output paths). `tools/build-all-xr.mjs` auto-discovers every `tools/build-*.mjs` in sorted order, so no central list edit is needed; `npm run build:xr` builds them all.
5. **Register the world** in `BloodXrWorldCatalog.builtInWorlds` (`BloodXrWorldEntry` with id, title, tagline, wasm file name, category, target Hz, dimming, memory pages, aliases) and in `scripts/dev-bloodxr.mjs` (`WORLD_DEFINITIONS` / `WORLD_NAMES` / aliases) so hot reload and `npm run dev:xr -- --world <world>` resolve it.
6. **Voice launch (optional):** if the world launches via voice, verify `launch_blood_xr_world` in `shared/protocol/aura_commands.json` and `site/js/protocol-data.js` stay in sync — keep **24 commands** and **5 modes** unchanged.
7. **Add `tests/aura-<world>.test.mjs`** covering the boot contract, 120+ warm frames, zero draw/instance violations, custom exports, additive env zeroing, and zero page growth; add the binary to the PWA precache list and site expectations as needed.

### World commands

| Command | Purpose |
| :--- | :--- |
| `node tools/build-all-xr.mjs` (or `npm run build:xr`) | Build every world, validate WASM magic/version, copy to `site/xr/` |
| `node tools/build-all-xr.mjs --list` | List discovered world builders |
| `node tools/build-all-xr.mjs --only <world>` | Build only named world(s) |
| `node tools/build-all-xr.mjs --manifest-only --json` | Emit deterministic manifest (SHA-256, raw/gzip sizes, validity) |
| `node --test tests/aura-<world>.test.mjs` | Run a single world contract test |
| `npm run bench:xr` | Benchmark + zero-growth gate across all `site/xr/*.wasm` |
| `npm run dev:xr -- --world <world> --host <lan-ip> --port 7788` | Watch/rebuild/stream WASM over LAN HTTP+SSE hot reload |

### Compare a compiler or engine change

Save a copy of the last known good binaries **before** updating the compiler or engine. After the update, rebuild the modules and replay the same moving headset and hand inputs through both versions.

```sh
baseline=$(mktemp -d)
cp site/xr/*.wasm "$baseline/"
# Update the toolchain pin and package locks or the vendored engine here.
npm run build:xr
node tools/compare-xr-builds.mjs "$baseline"
node tools/android-worlds.mjs
node tools/android-worlds.mjs --check
npm run stats:generate
```

The comparison covers 1,200 frames per world, including the five stage modes and four cinema environments. It checks discrete fields exactly and allows a small absolute tolerance for floating-point fields. Run the [benchmarks](docs/PERFORMANCE_ENGINEERING.md#current-measurements-and-checks) separately and refresh the charts, download sizes and catalog if the binaries change.

### Zero warm-allocation gate

After warm-up, a world's steady-state frames must allocate **zero heap** and grow **zero WebAssembly memory pages**. This is a merge blocker, not advisory:

- Blood tests assert allocation-free warm frames (e.g. `std.perf.heap_allocs()` in `<world>_tests.blood`; Aura Pulse verifies zero allocations over 720 frames).
- `WasmExecutionGuard` in `PROD_STRICT` mode latches termination on any page growth after the warm-up baseline.
- `npm run bench:xr` (`tools/bench-all-xr.mjs`) boots every WASM with a moving 6DoF head and dual 26-joint hands, warms up 120 frames, then steps benchmark frames; it requires **zero page growth** and **p99 ≤ 50%** of the 120/90 Hz frame budget. `tests/bench-all-xr.test.mjs` and `tests/wasm-soak-stress.test.mjs` guard the gate itself.
- If you add an export or state word, update the world's `*_state` layout, its test, and any mirror in `BloodXrWorldCatalog` in the same PR.

---

## 5. Engineering Standards

### Hardware truth

- Hardware numbers live in `AuraHardwareProfile.kt` and [docs/SPECS_XREAL_AURA.md](docs/SPECS_XREAL_AURA.md): 70° diagonal FOV (61.4° × 40.7°), 54° × 34° comfort cone, 1920 × 1200/eye, 32 PPD, 72/90/120 Hz, 1050 nits, 5-level dimming, 3 ms X1S, 26 hand joints, 12/16 GB RAM, 48 TOPS NPU.
- Don't duplicate magic numbers across modules — read from `AuraHardwareProfile`, protocol enums, or contract constants.

### Additive-optics UI

- Pure black is transparent: **no opaque backdrops, no drop shadows**. Separate layers with luminous rims (`#FF3B5C` / `#38BDF8`) and soft halos.
- Keep primary work inside the **54° × 34° comfort cone**; peripheral panels curve at 18°–42°.
- New Compose components live in `android/feature-workspace/.../ui/`; keep glass surfaces in `AuraTheme.kt` (`AuraGlassSurface`, palette helpers) and readable typography at 32 PPD.
- Never encode state by color alone; pair with text/icon/motion and keep touch targets ≥ 25 mm in Blood XR (`bxr.ui.MIN_TARGET`).

### C++20 header standards

All engine headers under `android/native-bloodxr/src/main/cpp/` are **header-only C++20**, dependency-free, namespace-scoped (`bloodxr::perf`, `bloodxr::vulkan`, `bloodxr::xr`), and host-testable without an Android device. Audited headers:

| Header | Namespace | Contract |
| :--- | :--- | :--- |
| `perf/bxr_instance_culler.hpp` | `bloodxr::perf` | Dual-eye frustum instance culling with packed 64-bit visibility mask |
| `perf/bxr_mesh_batcher.hpp` | `bloodxr::perf` | Fixed-capacity 64-bit sort-key mesh batcher and batch coalescing |
| `perf/bxr_lod_selector.hpp` | `bloodxr::perf` | 32 PPD foveated/thermal LOD with hysteresis |
| `perf/bxr_abi_validator.hpp` | `bloodxr::perf` | `bxr.abi` v1 frame validation, bounds/NaN sanitizer, plugin quarantine |
| `vulkan/xr_multilayer_compositor.hpp` | `bloodxr::xr` | OpenXR additive multi-layer composition |
| `vulkan/xr_staging_ring.hpp` | `bloodxr::vulkan` | Triple-buffered staging ring allocator (`kFramesInFlight = 3`) |

Rules enforced by `tests/cpp-headers-audit.test.mjs`:

1. **Strict C++20 compile.** Every audited header must compile together and pass behavioral assertions under:
   `g++ -std=c++20 -Wall -Wextra -Werror -Wpedantic -O2 -I android/native-bloodxr/src/main/cpp`
   (CMake modules also set `CMAKE_CXX_STANDARD 20`.) Warnings are errors — fix them rather than suppressing.
2. **Zero hot-path heap allocations.** No `new`, `malloc`, `calloc`, `realloc`, or `free` anywhere in the headers; no `std::vector` on the hot path (only the diagnostic-only helper in `bxr_abi_validator.hpp` may use `std::vector`, and everything from `BootConfigValidation` onward must remain allocation-free). Use `std::array`, `std::span`, fixed-capacity templates, and caller-owned buffers.
3. **No owning strings.** Use `std::string_view`, never `std::string`.
4. **Header hygiene.** Every header carries a top comment documenting its C++20 contract, uses `#pragma once` or an include guard (`#ifndef NAME` / `#define NAME` … `#endif  // NAME`), opens/closes its namespace with matching comments (`namespace bloodxr::perf {` … `}  // namespace bloodxr::perf`), and uses `constexpr` / `noexcept` / defaulted comparisons where appropriate.
5. **Units & invariants.** Units are metres, seconds, radians. Comments explain *why* or state invariants a reader cannot see (e.g. clip-depth convention, alignment rules, FOV constants).
6. **Keep the audit complete.** If you add a new engine header, add it to the `HEADERS` list in `tests/cpp-headers-audit.test.mjs` with its namespace and `hotPathAllocationFree` expectation, and extend the host assertions. Run `node --test tests/cpp-headers-audit.test.mjs` (requires `g++` on `PATH`; prints `ALL_6_CPP20_HEADERS_PASS` on success).

### Zero-allocation 120 Hz runtime

- `xr-engine/` warm frames must allocate nothing: spawn pools hidden in `setup()`, cache visibility, use fixed arrays, pass arrays as params, reuse buffers. Test with `std.perf.heap_allocs()`.
- `BloodXrEngineBridge` keeps reusable frame buffers; don't allocate `FloatArray`/`IntArray` per frame in Kotlin/OpenXR hot paths.
- Request modest `CFG_*` budgets (instances/draws/events) and keep materials ≤ 128.
- Verify with `npm run bench:xr`; zero WASM page growth after warm-up and p99 ≤ 50% of the frame budget are required.

### Privacy & security by default

- **Never commit** OAuth tokens, API keys, Hugging Face tokens, `local.properties`, keystores, gated model weights, `neutts.aar`, or capture media. **Zero hardcoded secrets** anywhere in `android/*/src/main`, `site`, `scripts`, `tools`, `xr-engine`, or `shared` — enforced by `tests/security-static-audit.test.mjs` and `npm run verify:security` (`tools/security-audit-cli.mjs --strict`, must stay 100/100 Grade A+).
- OpenAI tokens/API keys persist only in `EncryptedSharedPreferences` backed by Android Keystore (`AES256_GCM` master key, `AES256_SIV` keys, `AES256_GCM` values). Never log or include tokens in crash/state/snapshot payloads. If Keystore is unavailable, fall back to **in-memory** storage, not plaintext disk.
- Hugging Face tokens are call-scoped: forwarded only to `huggingface.co`, never persisted or hardcoded. Verify downloads against `SHA256SUMS` where reachable plus GGUF magic/min-size checks.
- **RGB camera privacy LED:** `capture_spatial_moment` always sets `cameraPrivacyLed = true` and reports it in the summary/state; media capture paths must keep the hardware privacy LED enforced. Do not add background camera or audio capture.
- Microphone: request `RECORD_AUDIO` before capture; voice cloning requires explicit user action and consent. Local TTS/voice models stay in `filesDir/neutts/`.
- No analytics, crash upload, or ad SDKs. Any new network endpoint must be documented in [SECURITY.md](SECURITY.md) and justified in the PR.
- See [SECURITY.md](SECURITY.md) for the full threat model and disclosure process.

### Kotlin 2.1 / Android XR modules & R8

| Module | Type | Responsibility |
| :--- | :--- | :--- |
| `:app` | Android application | Entry point, Jetpack XR shell, runtime wiring, platform actions |
| `:core-xr` | Android library | Pure protocol/codec/bus, hardware profile, gesture math, dimming, audio router, Puck, DP-In |
| `:core-ui` | Android library | Compose design system: theme, type, icons, controls, voice orb and captions |
| `:feature-workspace` | Android library | Spatial window manager, layout solvers, dispatcher, additive Compose UI |
| `:feature-openai` | Android library | OAuth PKCE, encrypted token vault, Responses SSE client, 24 tool definitions |
| `:feature-voice` | Android library | Full-duplex voice orchestration, VAD/barge-in, STT/TTS streaming |
| `:native-neutts` | Android library + JNI | NeuTTS Mini 1 bridge, Q8_0 manager, fallback synth |
| `:native-bloodxr` | Android library + JNI | OpenXR/SceneCore host, `bxr.abi` loader, world catalog, hot reload, C++20 headers |

Toolchain (see `android/gradle/libs.versions.toml`): **Kotlin 2.1.20**, **AGP 8.10.1**, **Gradle 8.11.1**, **JDK 21** (modules compile to `jvmTarget = 17`), Android SDK **36** / build-tools **36.0.0**, Compose BOM `2025.04.01`, coroutines `1.10.2`, serialization `1.8.1`, Jetpack XR `1.0.0` / SceneCore `1.1.0-alpha03` / ARCore `1.1.0-alpha03` / Compose XR `1.1.0-alpha01` (Compose XR must be the release built against that SceneCore and runtime, or the app crashes on XR devices only).

**Kotlin / Android style**

- Pure logic (protocol, gesture math, layout, dimmer, audio router, Puck, DP-In) lives in `:core-xr` or feature modules with **no Android dependencies** so it runs in JVM unit tests. Compose/UI and Android services stay in the app/feature layers.
- Use `StateFlow` for observable state, `suspend` + `Mutex` for serialized dispatcher writes, immutable data classes, and kotlinx.serialization `@Serializable` models with explicit `@SerialName` wire values.
- Guard optional bindings with `runCatching` where the app must boot without gated libs/hardware (`BloodAuraRuntime` pattern).
- Follow Kotlin official format; keep functions cohesive, name things plainly, and comment *why*, not *what*.
- **Zero hardcoded secrets** in Kotlin, Gradle, resources, or tests (no API keys, tokens, passwords, private keys, or keystores). Use runtime configuration / Android Keystore / ignored local files, and keep the secret-scan gate green.
- **Zero `java.lang.management.*` in Android unit tests.** Android test runtimes do not support JDK-only `java.lang.management.*` (`ManagementFactory`, `ThreadMXBean`) or `com.sun.management.*`. Do not add hard imports or direct type references in tests; if allocation telemetry is truly needed, use an optional `runCatching { Class.forName(...) }` reflection probe that skips gracefully when unavailable, and never assert on it as a required pass condition. Prefer deterministic counters/timing for unit tests.
- Keep release builds free of debug logging; verify `android/util/Log.v`/`Log.d` stripping rules remain intact.

**Screens and controls**

- Build screens from `:core-ui` (`AuraButton`, `AuraToggle`, `AuraSlider`, `AuraSwitchRow`, `AuraPanel`…). Add to it before styling something by hand.
- Panels are opaque near-black. The glasses add light, so see-through panels stacked on each other become unreadable.
- Controls are at least 48 dp, text at least 13 sp, labels in sentence case, and every icon-only control has a spoken label. `UiHarness.auditControls` checks this on every screen in every test run.
- Show only what the app has measured. If a value isn't known yet, say so.
- UI tests draw the real screens on the JVM (Robolectric). Each run leaves screenshots in `<module>/build/ui-shots/`; look at them when you change a screen.

**R8 / ProGuard rules**

There are **8** rule files: `android/app/proguard-rules.pro` plus one `consumer-rules.pro` in each of the seven library modules (`core-ui`, `core-xr`, `feature-workspace`, `feature-openai`, `feature-voice`, `native-neutts`, `native-bloodxr`). Every library `build.gradle.kts` must declare `consumerProguardFiles("consumer-rules.pro")`. `tests/proguard-rules.test.mjs` validates all of them (8 cases):

| Rule area | Requirement |
| :--- | :--- |
| File set & syntax | All 8 `.pro` files exist, are non-empty, have balanced braces, and use only valid ProGuard/R8 directives |
| App manifest | Keep `MainActivity`, `BloodAuraApplication`, and `com.bloodaura.app.**` components extending Activity/Service/BroadcastReceiver/ContentProvider/etc. |
| Serialization | Keep `kotlinx.serialization` annotations, `@Serializable` models, `$$serializer` classes, `Companion`/`KSerializer serializer(...)`, enum `values()`/`valueOf`/`getEntries`, and `@SerialName` annotations/fields |
| JNI/native | Preserve JNI classes (`NeuTtsJni`, `BloodXrEngineBridge`) and `native <methods>` across `com.bloodaura.**` |
| Jetpack XR | Keep `androidx.xr.**`, `org.khronos.openxr.**`, `com.android.extensions.xr.**` entry points and `-dontwarn` optional TLS providers |
| Release hygiene | Keep `SourceFile`/`LineNumberTable` attributes; `-assumenosideeffects` strips `Log.v`/`Log.d` (do **not** add `-dontoptimize`) |
| Secrets | Never place tokens, keys, or credentials in `.pro` files or Gradle configs |

Release builds use R8 to optimize code and shrink resources. The release APK contains arm64-v8a. Debug also includes x86_64 for the emulator. Keep the matching `mapping.txt` from the release bundle for retracing crashes. Run `node --test tests/proguard-rules.test.mjs` and the full test and packaging checks above before shipping. The release APK remains unsigned.

### Blood XR style

- Read [vendor/blood-xr/AGENTS.md](vendor/blood-xr/AGENTS.md) and [BLOOD_XR_PLUGIN_GUIDE.md](docs/BLOOD_XR_PLUGIN_GUIDE.md) before touching `xr-engine/`; see [BLOOD_XR_WORLDS_AND_ENGINE.md](docs/BLOOD_XR_WORLDS_AND_ENGINE.md) for the 9-world runtime, C++20 engine, benchmark and hot-reload internals.
- Comments say why, or what a reader can't see; names are plain words; units are metres, seconds, radians.
- No operators on `math` vectors (`a.add(b.scale(t))`), no `as`, no global state, no closures stored, `for i in 0..n` needs `u64` or a suffix (`0..12u64`).
- Don't copy a helper into many call sites: `@inline(never)` large helpers, `@inline(always)` tiny ones; measure size with `node tools/build-all-xr.mjs` / upstream `--symbols`.
- Never claim performance you haven't measured; state the hardware/test conditions.
- Run `blood check xr-engine` and `blood test xr-engine`, then `npm run build:xr`, `npm run bench:xr`, and `npm test`.

### Zero-dependency WebXR lab & PWA conventions

- Plain ES modules, no build step, **zero runtime dependencies**; keep pure data/math helpers exported for Node tests. No `eval(`, `new Function(`, `document.write(`, or `javascript:` hrefs.
- `site/js/protocol-data.js` mirrors the protocol JSON; tests assert catalog, mode, command, theme and app behavior.
- `site/xr/host/` and `site/xr/*.wasm` are generated by `npm run build:xr`; changing the host means editing `vendor/blood-xr/host/` and rebuilding. Never hand-edit `site/xr/host/` or committed `.wasm` outputs.
- **Labs Hub (`site/js/labs-hub.js`)** organizes 18 labs across 7 categories (`XR Worlds`, `Audio & Cinema`, `Gaming`, `Voice & AI`, `Productivity`, `Ecosystem`, `Hardware`). Lab modules are **never statically imported**: `LAB_CATALOG` / `LAB_CATEGORIES` are deeply frozen and each module is resolved through the injectable loader (native dynamic `import()` by default) only when selected, deep-linked via `#lab=<id>`, or reached from the keyboard rail. Styles are injected once via `ensureLabsHubStyles(doc)`. Export `filterLabs`, `resolveLabById`, `parseLabHash`, and `mountLabsHub`; keep the hub's single active stage, async race token protection, and loader error recovery with Retry intact.
- **Mount contract:** every lab or overlay mount export uses `mount<Name>(containerEl, options)` and returns a controller with a `{ destroy }` method (controllers may expose extra methods). `destroy()` must be idempotent and release **everything**: DOM nodes, event listeners, `requestAnimationFrame`/timers, `ResizeObserver`/media listeners, canvases/WebGL contexts, injected styles, and in-flight async loads (a stale load must be discarded and destroyed if the token no longer matches). The hub calls the previous lab's `destroy()` on every swap and on hub `destroy()`. Overlay controllers (`command-palette`, `onboarding-tour`, `keyboard-shortcuts-overlay`) follow the same lifecycle and respect reduced motion.
- **PWA conventions:** `site/manifest.webmanifest` uses `name: "Blood Aura — Android XR Spatial OS"`, `short_name`, `start_url: "./index.html"`, `scope: "./"`, `display: "standalone"`, `background_color: "#04060b"`, `theme_color: "#dc2626"`, orientation `any`, ≥ 2 icons covering `any`/`maskable`, and shortcuts for Arcade, Remote, and Docs. `site/sw.js` precaches the shell URLs plus all 9 canonical `site/xr/*.wasm` binaries, serves WASM cache-first with revalidation, navigations network-first with cached fallback, assets stale-while-revalidate, and prunes old `blood-aura-*` caches on activate — bump `CACHE_VERSION` whenever shipped assets change. Keep `site/.nojekyll`, `robots.txt`, `sitemap.xml`, and PWA metadata links on each HTML page.
- **Lighthouse budget gate (100/100):** `npm run verify:lighthouse` (`node tools/lighthouse-budget.mjs --strict`) must report **100/100** across Performance (6 checks), Accessibility (8), and Best Practices (4) — 18/18 checks, 0 warnings, 0 failed, 0 skipped. Budgets: `index.html` ≤ 45 KB gzipped, every CSS file ≤ 25 KB, every client JS file ≤ 45 KB, total `site/xr/*.wasm` ≤ 800 KB gzipped across exactly 9 binaries, and 0 render-blocking external scripts. Markup must include `lang`, title, meta description, viewport, `img alt`, accessible SVGs (`role="img"`/`aria-label` or `aria-hidden`), `rel="noopener noreferrer"` on new-tab links, and a `prefers-reduced-motion` rule. `tests/lighthouse-budget.test.mjs` covers the gate; `tests/labs-hub.test.mjs`, `tests/web-labs-integration.test.mjs`, and `tests/pwa-offline.test.mjs` cover the hub and offline lifecycle. Keep accessibility intact: semantic controls, keyboard support, `aria-label`s, and no network requests beyond the page's own assets (the OpenAI console is a local simulator unless a user configures their own key).
- Run `npm run stats:generate` after changing `site/js`, `docs`, or `site/xr`, then re-run `npm test` and `npm run verify:all`.

---

## 6. Pull Request Workflow

1. **Branch** from `main`: `feat/…`, `fix/…`, `docs/…`, `chore/…`.
2. **Keep PRs focused.** One logical change per PR; protocol changes come with all mirrors/tests in the same PR.
3. **Write tests first where practical** (protocol changes, dispatcher handlers, gesture logic, layout math, Blood `test` blocks, Node tests). Existing tests should fail before the fix and pass after.
4. **Run the relevant suite locally:**

| Change area | Commands |
| :--- | :--- |
| Protocol JSON / site | `npm run test:protocol && npm run test:site` (or `npm test`) |
| Site / simulator UI / Labs Hub / PWA | `npm test && npm run build:site && npm run verify:lighthouse` ; preview with `npm run serve:site` |
| Blood XR `xr-engine/` | `blood check xr-engine && blood test xr-engine && npm run build:xr && npm run bench:xr && npm test` |
| C++20 engine headers | `node --test tests/cpp-headers-audit.test.mjs` |
| R8 / Kotlin / Android core | `node --test tests/proguard-rules.test.mjs` and `cd android && gradle :core-xr:testDebugUnitTest :feature-workspace:testDebugUnitTest` |
| Voice / OpenAI / NeuTTS | `cd android && gradle :feature-openai:testDebugUnitTest :feature-voice:testDebugUnitTest :native-neutts:testDebugUnitTest` |
| Native Blood XR host | `cd android && gradle :native-bloodxr:testDebugUnitTest :app:assembleDebug` (and `node tools/build-xr.mjs --android` if NDK available) |
| Full pre-flight | `npm run doctor -- --strict && npm run verify:all` (release readiness: `npm run preflight`) |
| Docs only | `npm test` (site/protocol tests verify docs links/facts they cover) and check links manually |

5. **Update docs & CHANGELOG.** Any user-visible behavior, command, setting, hardware assumption, or setup step updates the relevant doc and `CHANGELOG.md` (Unreleased section).
6. **Commit messages:** imperative subject (`feat(openai): …`, `fix(workspace): …`, `docs(gestures): …`), short body explaining *why* + test evidence. No generated artifacts, no weights/secrets.
7. **Open the PR** against `nearbycoder/blood-aura:main` with:
   - What changed and why
   - Which hardware/module was tested (desktop web, Android emulator, XREAL Aura, NDK build, unit tests)
   - Test commands + results (include `verify:all` / focused gates)
   - Screenshots/clips for UI changes (show additive-optics behavior if relevant)
   - Protocol/docs impact

### PR Checklist

- [ ] Branch is rebased on the latest `main`; no unrelated changes or generated files committed.
- [ ] `npm run verify:all` passes (site verification, 100/100 Lighthouse budget gate, 100/100 security audit, `bench:xr` zero-growth gate, all Node tests); `npm run build:site` passes when site/XR assets change.
- [ ] Android `gradle testDebugUnitTest assembleDebug` passes when Kotlin/native changes; relevant module tests pass; `node --test tests/proguard-rules.test.mjs` stays green.
- [ ] `blood check` + `blood test` pass when `xr-engine/` changes; new/changed worlds pass `npm run build:xr` and `npm run bench:xr` (zero warm allocations, zero page growth, p99 ≤ 50% budget).
- [ ] C++20 headers compile with `-std=c++20 -Wall -Wextra -Werror -Wpedantic -O2`; `node --test tests/cpp-headers-audit.test.mjs` passes with zero hot-path heap allocations.
- [ ] Protocol change: `shared/protocol/aura_commands.json` updated **first**, and Kotlin enum/codec/dispatcher, `AuraToolDefinitions.kt`, `site/js/protocol-data.js`, `voice-parser.js`, `xr-engine/commands.blood`, tests and docs all match; 24-tool parity test passes.
- [ ] New behavior has tests (JVM unit test, Node test, Blood `test "…"`); new Labs Hub mounts follow `mount*(containerEl, options) → { destroy }` and clean up every listener/timer/rAF/observer.
- [ ] Additive-optics rules respected (no opaque backdrops/shadows; comfort-cone layout; accessible contrast); web changes keep the site zero-dependency, PWA precache/service-worker tests green, and Lighthouse 100/100.
- [ ] Privacy/security: no tokens/keys/weights/keystores/logs; zero hardcoded secrets; no `java.lang.management.*` in Android unit tests; HF token stays call-scoped; camera privacy LED enforced; no new telemetry or undocumented endpoints.
- [ ] Docs updated ([GESTURES_AND_UX.md](docs/GESTURES_AND_UX.md), [CINEMA_AND_GAMING.md](docs/CINEMA_AND_GAMING.md), [BLOOD_XR_PLUGIN_GUIDE.md](docs/BLOOD_XR_PLUGIN_GUIDE.md), [BLOOD_XR_WORLDS_AND_ENGINE.md](docs/BLOOD_XR_WORLDS_AND_ENGINE.md), [WEB_SHOWCASE_AND_PWA.md](docs/WEB_SHOWCASE_AND_PWA.md), [VOICE_AND_OPENAI.md](docs/VOICE_AND_OPENAI.md), [ARCHITECTURE.md](docs/ARCHITECTURE.md) as applicable) and `CHANGELOG.md` entry added.
- [ ] Clean-checkout behavior verified: builds/tests still pass without gated NeuTTS weights (fallbacks intact).

---

## 7. Testing Notes & Debugging

- **Node tests** use `node --test`. The `npm run test:xr` suites (`xr-engine`, `aura-pulse`, `aura-cinema`) invoke their `tools/build-*.mjs` builders in `before` hooks, so the Blood 0.0.28 compiler plus Clang/wasm-ld are required for them; `tests/cpp-headers-audit.test.mjs` requires `g++` on `PATH` for its live C++20 compile. Protocol/site tests don't need the Blood compiler.
- **Site simulator tests** (`tests/site.test.mjs`, `tests/labs-hub.test.mjs`, `tests/web-labs-integration.test.mjs`) run without a browser using a lightweight mock DOM. Use `npm run serve:site` for manual testing at `http://localhost:4173`; click **Load Native Blood XR Engine** to validate the wasm/host link. Use DevTools → Application → Service Workers → Offline to verify the PWA.
- **Android tests** run on the JVM (`testDebugUnitTest`); `android/local.properties` is machine-specific and ignored. Native builds need the NDK/CMake versions listed above. Use `adb logcat` tags `AuraPlatform`, `BloodXrHost`, `AuraVoice` to debug on-device. If a test needs optional allocation probes, guard `java.lang.management.*` via `runCatching` reflection only; never hard-import JDK management APIs into Android unit tests.
- **Blood checks:** `blood check` catches ownership/type errors; `blood test -k <name> --show-output` shows `dbg` prints; `blood guide traps` explains common runtime traps. Remember `blood check` and `blood test` cannot run simultaneously.
- **XR dev loop:** `npm run doctor` diagnoses toolchain issues; `node tools/build-all-xr.mjs --only <world>` builds one world; `npm run dev:xr -- --world <world> --host <lan-ip> --port 7788` watches, rebuilds, and streams hot reload over LAN-only HTTP+SSE (`/health`, `/status`, `/latest.wasm`). `npm run bench:xr -- --json --frames 500` gives machine-readable benchmark metrics.
- **OpenAI OAuth debugging:** loopback callback is `http://127.0.0.1:1455/auth/callback` (port 1455 must be free) and custom scheme is `bloodaura://auth/callback`. Never paste real tokens into issues/logs; tests use `MockWebServer` and `InMemoryOpenAiTokenStore`.
- **NeuTTS model debugging** starts with the optional `neutts.aar` and Q8_0 weights in [Voice setup](docs/VOICE_AND_OPENAI.md). Test offline Android speech before installing the weights. Use `node scripts/setup-neutts.mjs --voices-only` for public files without a model token.
- **Static gates & budgets:** `npm run verify:site`, `npm run verify:lighthouse`, `npm run verify:security`, and `npm run stats:check` are fast static checks; run `npm run verify:all` before handoff. `tests/security-static-audit.test.mjs` and `tests/lighthouse-budget.test.mjs` document the exact pass conditions.

---

## 8. Reporting Issues & Getting Help

- **Bugs / feature requests:** open a GitHub issue with a clear title, affected module/version (`package.json` version / commit), reproduction steps, expected vs. actual, hardware/emulator details, and redacted logs. For UI issues, note whether it reproduces in the live web simulator or only on XREAL Aura.
- **Protocol/API questions:** reference the relevant entry in `shared/protocol/aura_commands.json` and [ARCHITECTURE.md](docs/ARCHITECTURE.md).
- **Security issues:** follow [SECURITY.md](SECURITY.md) — report privately via GitHub Security Advisories, not a public issue.
- **Licensing questions:** Blood Aura is MIT; Blood XR is MIT (`vendor/blood-xr/LICENSE`); NeuTTS Mini 1 is under the **NeuTTS Open License 1.1** and gated on Hugging Face — do not redistribute weights or `neutts.aar` in this repo.

Thank you for contributing to open, hands-first spatial computing on XREAL Aura.
