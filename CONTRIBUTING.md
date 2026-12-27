# Contributing to Blood Aura

Thank you for helping build **Blood Aura** — the open-source Android XR spatial OS for **XREAL Aura**, powered by **Blood XR** (`bloodxr.com`, Blood 0.0.22), local **NeuTTS Mini 1**, and **OpenAI Subscription** voice control.

Blood Aura is MIT-licensed. By contributing, you agree your contributions are licensed under the same [MIT License](LICENSE). Be respectful, assume good faith, and keep discussion focused on the work. For security vulnerabilities, **do not open a public issue** — follow [SECURITY.md](SECURITY.md).

---

## 1. Quick Start

### Prerequisites

| Tool | Version | Used for |
| :--- | :--- | :--- |
| **Git** + GitHub account | any recent | Fork, clone, PRs |
| **Node.js** | **≥ 20** (CI uses 22) | Site, simulator, WASM build script, Node tests |
| **Blood compiler** | **0.0.22** (pinned in `workspace.blood`) | `xr-engine/` world/game packages → WASM + ARM64 |
| **Clang + LLD (`wasm-ld`)** | Clang 19+ | WebAssembly builds |
| **JDK** | **21** | Android/Kotlin builds |
| **Android SDK** | Platform **36**, build-tools **36.0.0** | Android XR app & modules |
| **Android NDK** | **r28+** (`28.0.13004108`) | `native-neutts`, `native-bloodxr`, `android-arm64` Blood builds |
| **CMake** | **3.22.1** | Native modules |
| **Gradle** | **8.11.1** (or your local Gradle wrapper) | Android builds/tests |
| **ADB** | Android platform-tools | Installing on the XREAL Aura Compute Puck |

Optional: a physical XREAL Aura (glasses + Compute Puck), a Hugging Face account with the NeuTTS Mini 1 license accepted (only for real on-device neural TTS, see [VOICE_AND_OPENAI.md](docs/VOICE_AND_OPENAI.md)), and Android Studio for Compose/XR previews.

### Fork and clone

```sh
gh repo fork nearbycoder/blood-aura --clone   # or fork on GitHub, then git clone your fork
cd blood-aura
git remote add upstream https://github.com/nearbycoder/blood-aura.git
git checkout -b feat/short-description
```

### Install the Blood compiler (0.0.22)

```sh
curl -fsSLO https://github.com/anomalyco/blood/raw/HEAD/tools/install/install.sh
sh install.sh
export PATH="$HOME/.blood/bin:$PATH"
blood --version
```

`workspace.blood` pins `toolchain: "0.0.22"`. Blood fetches the pinned version if you have another installed. The build script looks for `blood` on `PATH` or via `BLOOD_BIN=/path/to/blood`.

### Build the web showcase & Blood XR stage

```sh
npm run build:xr          # blood build xr-engine -> dist/blood-aura.wasm, publishes site/xr/
npm test                  # Node test suites (protocol, site, xr-engine, …)
npm run build:site        # build:xr + node tools/verify-site.mjs
npm run serve:site        # local preview at http://localhost:4173
```

There are **no npm runtime dependencies**; the site is plain ES modules. `tools/build-xr.mjs` prints raw and gzipped sizes for the wasm and copies the Blood XR host JS modules into `site/xr/host/`. Do not hand-edit `site/xr/host/`; edit `vendor/blood-xr/host/` if the host itself needs a change.

### Build and test the Android XR app

```sh
cd android

# Full unit tests + debug APK (matches CI)
gradle testDebugUnitTest assembleDebug --no-daemon

# Faster targeted runs while iterating
gradle :feature-workspace:testDebugUnitTest
gradle :feature-openai:testDebugUnitTest
gradle :feature-voice:testDebugUnitTest
gradle :native-neutts:testDebugUnitTest
```

Install on the Compute Puck (Developer options + USB debugging enabled):

```sh
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb logcat -s BloodAura BloodXrHost AuraVoice NeuTts
```

> **Clean checkout behavior:** Gated NeuTTS Mini 1 weights and `neutts.aar` are **not** committed (NeuTTS Open License 1.1); the app compiles with a deterministic PCM fallback synthesizer. The Blood XR native library `libblood_aura_xr.so` is a build artifact; without it the Android host serves an embedded fallback scene with the same `bxr.abi` contract. **Never commit** `android/native-neutts/libs/neutts.aar`, `.gguf` model files, `cloned_voices/`, APKs, or `jniLibs/**/*.so` (see `.gitignore`).

Optionally bundle the real Blood XR stage for a device build:

```sh
export ANDROID_NDK_HOME="$ANDROID_SDK/ndk/28.0.13004108"
node tools/build-xr.mjs --android      # -> android/native-bloodxr/src/main/jniLibs/arm64-v8a/libblood_aura_xr.so
```

### Test the Blood packages directly

```sh
export PATH="$HOME/.blood/bin:$PATH"
blood pkg lock                 # after adding/changing a package dependency
blood check xr-engine          # typecheck + ownership
blood test xr-engine           # unit tests in the package
blood guide                    # offline language guide
blood guide traps
```

Do not run `blood check` and `blood test` concurrently — the workspace lock makes one refuse.

---

## 2. Repository Map

| Path | Responsibility |
| :--- | :--- |
| `shared/protocol/aura_commands.json` | **Canonical** spatial protocol: schemaVersion `1.0.0`, 5 modes, 24 AI/voice/hand commands |
| `android/core-xr/` | Shared protocol models/codec/bus, XREAL Aura hardware profile, dimming, hand-gesture engine, Puck touchpad, spatial audio router, DP-In manager, module slots |
| `android/feature-workspace/` | Unlimited spatial window manager, 6 layout solvers, LOD hibernation, snapshots, plausible-command dispatcher, additive-optics Compose UI (radial wheel, cinema deck, gaming HUD, dock, launcher) |
| `android/feature-openai/` | OAuth 2.0 PKCE (Subscription) + encrypted token vault, Responses API SSE client, 24-tool definitions, persona/privacy helpers |
| `android/feature-voice/` | Full-duplex voice orchestrator, 4-mic capture/VAD/barge-in, STT bridges, sentence streaming, voice orb + word-synced captions UI |
| `android/native-neutts/` | C++/JNI NeuTTS Mini 1 bridge (`neutts.h`), Q8_0 model manager, 24 kHz low-latency player, voice cloning, fallback synth |
| `android/native-bloodxr/` | JNI/OpenXR Blood XR host (`libbloodxr_host.so`), `bxr.abi` dlopen loader, Kotlin bridge, 8-world catalog |
| `android/app/` | Android XR entry point, Jetpack XR shell, runtime wiring, platform actions (launch apps, refresh, brightness, captures) |
| `xr-engine/` | Blood 0.0.22 3D spatial OS stage (`bxr.abi` v1 + `aura_*`/`bxr_tool` hooks) → WASM + ARM64 |
| `vendor/blood-xr/` | Vendored Blood XR engine packages (`engine/*`), JS host (`host/*`), native build helpers (`native/*`) |
| `site/` | GitHub Pages showcase, live spatial simulator, voice console, generated `site/xr/` |
| `tools/` | `build-xr.mjs`, `verify-site.mjs`, `serve-site.mjs` |
| `tests/` | Node tests: protocol schema, site/simulator behavior, Blood XR WASM/ABI/commands, spatial audio |
| `docs/` | Hardware specs, architecture, voice/OpenAI setup, gestures/UX, cinema/gaming, plugin guide |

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

## 4. Engineering Standards

### Hardware truth

- Hardware numbers live in `AuraHardwareProfile.kt` and [docs/SPECS_XREAL_AURA.md](docs/SPECS_XREAL_AURA.md): 70° diagonal FOV (61.4° × 40.7°), 54° × 34° comfort cone, 1920 × 1200/eye, 32 PPD, 72/90/120 Hz, 1050 nits, 5-level dimming, 3 ms X1S, 26 hand joints, 12/16 GB RAM, 48 TOPS NPU.
- Don't duplicate magic numbers across modules — read from `AuraHardwareProfile`, protocol enums, or contract constants.

### Additive-optics UI

- Pure black is transparent: **no opaque backdrops, no drop shadows**. Separate layers with luminous rims (`#FF3B5C` / `#38BDF8`) and soft halos.
- Keep primary work inside the **54° × 34° comfort cone**; peripheral panels curve at 18°–42°.
- New Compose components live in `android/feature-workspace/.../ui/`; keep glass surfaces in `AuraTheme.kt` (`AuraGlassSurface`, palette helpers) and readable typography at 32 PPD.
- Never encode state by color alone; pair with text/icon/motion and keep touch targets ≥ 25 mm in Blood XR (`bxr.ui.MIN_TARGET`).

### Zero-allocation 120 Hz runtime

- `xr-engine/` warm frames must allocate nothing: spawn pools hidden in `setup()`, cache visibility, use fixed arrays, pass arrays as params, reuse buffers. Test with `std.perf.heap_allocs()`.
- `BloodXrEngineBridge` keeps reusable frame buffers; don't allocate `FloatArray`/`IntArray` per frame in Kotlin/OpenXR hot paths.
- Request modest `CFG_*` budgets (instances/draws/events) and keep materials ≤ 128.

### Privacy & security by default

- **Never commit** OAuth tokens, API keys, Hugging Face tokens, `local.properties`, keystores, gated model weights, `neutts.aar`, or capture media.
- OpenAI tokens/API keys persist only in `EncryptedSharedPreferences` backed by Android Keystore (`AES256_GCM` master key, `AES256_SIV` keys, `AES256_GCM` values). Never log or include tokens in crash/state/snapshot payloads. If Keystore is unavailable, fall back to **in-memory** storage, not plaintext disk.
- Hugging Face tokens are call-scoped: forwarded only to `huggingface.co`, never persisted or hardcoded. Verify downloads against `SHA256SUMS` where reachable plus GGUF magic/min-size checks.
- **RGB camera privacy LED:** `capture_spatial_moment` always sets `cameraPrivacyLed = true` and reports it in the summary/state; media capture paths must keep the hardware privacy LED enforced. Do not add background camera or audio capture.
- Microphone: request `RECORD_AUDIO` before capture; voice cloning requires explicit user action and consent. Local TTS/voice models stay in `filesDir/neutts/`.
- No analytics, crash upload, or ad SDKs. Any new network endpoint must be documented in [SECURITY.md](SECURITY.md) and justified in the PR.
- See [SECURITY.md](SECURITY.md) for the full threat model and disclosure process.

### Kotlin / Android style

- Pure logic (protocol, gesture math, layout, dimmer, audio router, Puck, DP-In) lives in `:core-xr` or feature modules with **no Android dependencies** so it runs in JVM unit tests. Compose/UI and Android services stay in the app/feature layers.
- Use `StateFlow` for observable state, `suspend` + `Mutex` for serialized dispatcher writes, immutable data classes, and kotlinx.serialization `@Serializable` models with explicit `@SerialName` wire values.
- Guard optional bindings with `runCatching` where the app must boot without gated libs/hardware (`BloodAuraRuntime` pattern).
- Follow Kotlin official format; keep functions cohesive, name things plainly, and comment *why*, not *what*.

### Blood XR style

- Read [vendor/blood-xr/AGENTS.md](vendor/blood-xr/AGENTS.md) and [BLOOD_XR_PLUGIN_GUIDE.md](docs/BLOOD_XR_PLUGIN_GUIDE.md) before touching `xr-engine/`.
- Comments say why, or what a reader can't see; names are plain words; units are metres, seconds, radians.
- No operators on `math` vectors (`a.add(b.scale(t))`), no `as`, no global state, no closures stored, `for i in 0..n` needs `u64` or a suffix (`0..12u64`).
- Don't copy a helper into many call sites: `@inline(never)` large helpers, `@inline(always)` tiny ones; measure size with `node tools/build-xr.mjs` / upstream `--symbols`.
- Never claim performance you haven't measured; state the hardware/test conditions.
- Run `blood check xr-engine` and `blood test xr-engine`, then `npm test`.

### Web / site style

- Plain ES modules, no build step, no runtime dependencies; keep pure data/math helpers exported for Node tests.
- `site/js/protocol-data.js` mirrors the protocol JSON; tests assert catalog, mode, command, theme and app behavior.
- `site/xr/host/` and `site/xr/blood-aura.wasm` are generated by `node tools/build-xr.mjs`; changing the host means editing `vendor/blood-xr/host/` and rebuilding.
- Keep the showcase accessible: semantic controls, keyboard support, `aria-label`s, and no network requests beyond the page's own assets (the OpenAI console is a local simulator unless a user configures their own key).

---

## 5. Pull Request Workflow

1. **Branch** from `main`: `feat/…`, `fix/…`, `docs/…`, `chore/…`.
2. **Keep PRs focused.** One logical change per PR; protocol changes come with all mirrors/tests in the same PR.
3. **Write tests first where practical** (protocol changes, dispatcher handlers, gesture logic, layout math, Blood `test` blocks, node tests). Existing tests should fail before the fix and pass after.
4. **Run the relevant suite locally:**

| Change area | Commands |
| :--- | :--- |
| Protocol JSON / site | `npm run test:protocol && npm run test:site` (or `npm test`) |
| Site / simulator UI | `npm test && npm run build:site` ; preview with `npm run serve:site` |
| Blood XR `xr-engine/` | `blood check xr-engine && blood test xr-engine && npm test` |
| Android core / workspace | `cd android && gradle :core-xr:testDebugUnitTest :feature-workspace:testDebugUnitTest` |
| Voice / OpenAI / NeuTTS | `cd android && gradle :feature-openai:testDebugUnitTest :feature-voice:testDebugUnitTest :native-neutts:testDebugUnitTest` |
| Native Blood XR host | `cd android && gradle :native-bloodxr:testDebugUnitTest :app:assembleDebug` (and `node tools/build-xr.mjs --android` if ndk available) |
| Full pre-flight | `npm test && npm run build:site && (cd android && gradle testDebugUnitTest assembleDebug --no-daemon)` |
| Docs only | `npm test` (site/protocol tests verify docs links/facts they cover) and check links manually |

5. **Update docs & CHANGELOG.** Any user-visible behavior, command, setting, hardware assumption, or setup step updates the relevant doc and `CHANGELOG.md` (Unreleased section).
6. **Commit messages:** imperative subject (`feat(openai): …`, `fix(workspace): …`, `docs(gestures): …`), short body explaining *why* + test evidence. No generated artifacts, no weights/secrets.
7. **Open the PR** against `nearbycoder/blood-aura:main` with:
   - What changed and why
   - Which hardware/module was tested (desktop web, Android emulator, XREAL Aura, NDK build, unit tests)
   - Test commands + results
   - Screenshots/clips for UI changes (show additive-optics behavior if relevant)
   - Protocol/docs impact

### PR Checklist

- [ ] Branch is rebased on the latest `main`; no unrelated changes or generated files committed.
- [ ] `npm test` passes; `npm run build:site` passes when site/XR assets change.
- [ ] Android `gradle testDebugUnitTest assembleDebug` passes when Kotlin/native changes; relevant module tests pass.
- [ ] `blood check` + `blood test` pass when `xr-engine/` changes; warm frames stay allocation-free.
- [ ] Protocol change: `shared/protocol/aura_commands.json` updated **first**, and Kotlin enum/codec/dispatcher, `AuraToolDefinitions.kt`, `site/js/protocol-data.js`, `voice-parser.js`, `xr-engine/commands.blood`, tests and docs all match; 24-tool parity test passes.
- [ ] New behavior has tests (JVM unit test, Node test, Blood `test "…"`).
- [ ] Additive-optics rules respected (no opaque backdrops/shadows; comfort-cone layout; accessible contrast).
- [ ] Privacy/security: no tokens/keys/weights/keystores/logs; HF token stays call-scoped; camera privacy LED enforced; no new telemetry or undocumented endpoints.
- [ ] Docs updated ([GESTURES_AND_UX.md](docs/GESTURES_AND_UX.md), [CINEMA_AND_GAMING.md](docs/CINEMA_AND_GAMING.md), [BLOOD_XR_PLUGIN_GUIDE.md](docs/BLOOD_XR_PLUGIN_GUIDE.md), [VOICE_AND_OPENAI.md](docs/VOICE_AND_OPENAI.md), [ARCHITECTURE.md](docs/ARCHITECTURE.md) as applicable) and `CHANGELOG.md` entry added.
- [ ] Clean-checkout behavior verified: builds/tests still pass without gated NeuTTS weights or `libblood_aura_xr.so` (fallbacks intact).

---

## 6. Testing Notes & Debugging

- **Node tests** use `node --test`; the xr-engine suite invokes `tools/build-xr.mjs` in a `before` hook, so Blood + Clang/wasm-ld are required for `npm run test:xr`. Protocol/site tests don't need the Blood compiler.
- **Site simulator tests** (`tests/site.test.mjs`) run the simulator without a browser. Use `npm run serve:site` for manual testing at `http://localhost:4173`; click **Load Native Blood XR Engine** to validate the wasm/host link.
- **Android tests** run on the JVM (`testDebugUnitTest`); `android/local.properties` is machine-specific and ignored. Native builds need the NDK/CMake versions listed above. Use `adb logcat` tags `AuraPlatform`, `BloodXrHost`, `AuraVoice` to debug on-device.
- **Blood checks:** `blood check` catches ownership/type errors; `blood test -k <name> --show-output` shows `dbg` prints; `blood guide traps` explains common runtime traps. Remember `blood check` and `blood test` cannot run simultaneously.
- **OpenAI OAuth debugging:** loopback callback is `http://127.0.0.1:1455/auth/callback` (port 1455 must be free) and custom scheme is `bloodaura://auth/callback`. Never paste real tokens into issues/logs; tests use `MockWebServer` and `InMemoryOpenAiTokenStore`.
- **NeuTTS model debugging:** clean builds use the deterministic fallback synthesizer. To test the real neural engine locally, build `neutts.aar` and download Q8_0 weights per [VOICE_AND_OPENAI.md](docs/VOICE_AND_OPENAI.md); keep all artifacts out of git.

---

## 7. Reporting Issues & Getting Help

- **Bugs / feature requests:** open a GitHub issue with a clear title, affected module/version (`package.json` version / commit), reproduction steps, expected vs. actual, hardware/emulator details, and redacted logs. For UI issues, note whether it reproduces in the live web simulator or only on XREAL Aura.
- **Protocol/API questions:** reference the relevant entry in `shared/protocol/aura_commands.json` and [ARCHITECTURE.md](docs/ARCHITECTURE.md).
- **Security issues:** follow [SECURITY.md](SECURITY.md) — report privately via GitHub Security Advisories, not a public issue.
- **Licensing questions:** Blood Aura is MIT; Blood XR is MIT (`vendor/blood-xr/LICENSE`); NeuTTS Mini 1 is under the **NeuTTS Open License 1.1** and gated on Hugging Face — do not redistribute weights or `neutts.aar` in this repo.

Thank you for contributing to open, hands-first spatial computing on XREAL Aura.
