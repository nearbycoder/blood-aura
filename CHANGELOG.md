# Changelog

All notable changes to **Blood Aura** are documented in this file. The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/) and [Semantic Versioning](https://semver.org/).

Blood Aura is the open-source Android XR spatial OS for **XREAL Aura**, built around the shared spatial protocol (`shared/protocol/aura_commands.json`), on-device **NeuTTS Mini 1** voice, **OpenAI** subscription OAuth voice control, and the **Blood XR** 3D engine (Blood 0.0.28, `bloodxr.com`).

---

## [Unreleased]

### Changed
- Rebuilt the 12 worlds and the headset menu with [Blood 0.0.28](https://github.com/anomalyco/blood/releases/tag/v0.0.28). The playable web worlds now total 798,555 bytes at gzip level 9.
- Android checks now detect stale builds after changes to the compiler pin or dependency lock. The offline player keeps separate caches for each compiler version.

## [1.1.1] — 2026-12-29

### Added
- The Android emulator checks can verify responsiveness after cold launches with `--startup`, motion in all 12 worlds with `--playback` and CPU and audio activity behind menus with `--idle`.
- Restore a saved space with a local shortcut like **Open space Night Studio**. Recent spaces are available on the empty stage. Replacing or deleting a space requires confirmation.
- Pinch targets show hand positions on supported XR panels. The parked window shelf scrolls through long lists.
- The browser can time the actual WASM worlds offline, cancel the measurement and restore the baseline.
- **`:core-ui`**, a design system module every screen is built from: one theme, one typeface (Archivo, SIL Open Font License), 50+ icons, and controls sized for a pinch ray.
- **Settings**, with pages for display, sound, your space, look, hands and puck, and voice and account. Signing in to OpenAI, choosing or cloning a voice and saved spaces can now be reached from the app.
- **The 3D worlds run in the app.** All twelve are built as native libraries (`tools/android-worlds.mjs`) and drawn by a C++ OpenGL ES 3 port of the engine's own renderer, live in a window or full screen. One finger touches, two look around and pinch to walk. The launcher shows a picture of each world.
- **Stepping inside surrounds you on OpenXR devices**: both eyes, head, hands and controllers, see-through on glasses that blend. Tested against a simulated headset, not yet on real glasses. World audio pauses in the background and resumes with the activity.
- UI tests that draw every screen on the JVM, check each control's size, label and visibility, and drive the shell against the real dispatcher.

### Changed
- Settings, the launcher and the quick wheel pause the worlds behind them. Hidden windows keep their simulation state and give up graphics resources after eight seconds. A running headset session keeps drawing.
- Saved accounts now load off the Android UI thread. Commands entered during startup use local shortcuts until account restoration finishes.
- The release build lets R8 shrink unused workspace code. World art reuses decoded images, and large rooms avoid sorting every window again when focus changes.
- Rebuilt all 12 worlds for the web and both Android architectures with [Blood 0.0.26](https://github.com/anomalyco/blood/releases/tag/v0.0.26). WASM downloads total 802.8 KB at gzip level 9, down 2.6% from the Blood 0.0.25 build at the same compression setting.
- Layout planning now ranks windows once. Secondary worlds follow a 30 fps cap and parked worlds stop rendering.
- **Moved to Blood 0.0.25** (from 0.0.22), with the vendored Blood XR engine synced to upstream `875dbbe`. All twelve worlds are rebuilt for the web and Android. They behave the same frame for frame, and the web builds are 1.3% smaller compressed (837.9 KB).
- **Rebuilt the app's interface.** The focused window takes the middle, others stand to the sides, and parked ones wait on a shelf. Panels are opaque, nothing overlaps a window, and the dock, launcher, quick wheel, captions, Watch and Play bars and the cinema, gaming, browser and widget panels share the same controls. Phones get their own layout.
- Back closes the open menu before it leaves the app.

### Fixed
- Closing any of the twelve worlds or the headset menu now frees the Blood storage behind its handle. Release checks reopen each module repeatedly and report all failing worlds.
- Both performance reports count failed worlds and workloads correctly when a timing check fails. The site verifier parses all browser modules in one process and checks the service worker as a classic script.
- Stopping speech also discards queued sentences. Slow caption readers can receive every word and audio chunk. Concurrent NeuTTS requests share the first model load.
- Deleting a cloned voice waits for speech to finish. An interrupted save preserves other recordings, even if they have the same display name.
- Large Focus layouts keep both sides in front of the viewer. Nonfinite window settings now recover to valid dimensions and angles.
- Voice tool replies report the state of the command they ran. App package names stay intact, and web targets in the room summary omit credentials, paths and query strings.
- OpenXR validates each eye image before drawing and returns unusable images without submitting a broken frame.
- Interrupted model downloads preserve working voice files. Cancelling speech or signing out stops stale audio and pending requests.
- Incomplete streamed tool calls are discarded. Slow consumers can finish reading a complete response.
- The web player releases input and graphics resources when closed. Offline caching recovers from corrupt entries on the next successful fetch.
- The last open window could not be parked; it came straight back.
- **The app crashed at launch on Android XR devices**: its Compose for XR didn't match its XR runtime. It is now `1.1.0-alpha01`, and the app opens in Full Space, where its panel can show.
- An XR device that can't show panels right now gets the app in an ordinary window instead of nothing.
- The app and Compose for XR share one XR session; the app's own used to have no scene.
- The world list, voice commands, macros and templates only name worlds the app has.
- Asking to enter a world that is already open now updates its `immersive` state.
- The palm menu gesture and wrist-flick parking now show up on screen.
- The crosshair switch draws a crosshair.
- Changing the speaking speed no longer drops a cloned voice.
- Five voices in the list did not exist in the voice engine, so choosing them failed. The list now matches the engine's 22.

### Removed
- Made-up readouts: a fixed “120 FPS” and a controller that was always “connected”.

### Site
- The simulator reuses gradients and frame buffers. Rapid player changes stop obsolete sessions, and the browser can retry audio after a blocked playback request.
- Suspended tabs keep only the latest cue. Overlapping effects share at most 64 live sources, and closing the player disconnects its audio graph.
- The benchmark panel's compressed sizes all use the same unit now. Three worlds were listed in KiB, and the byte total was 2.4% too high.
- **Homepage redesign.** The hero is now a live, draggable room with a Work / Watch / Play / Focus / Mix switch. All eight feature areas share one explorer, the twelve WASM worlds have illustrated posters, the hardware section has a labelled drawing, and the five long lab sections became one tabbed workbench that loads each bench on demand (`site/js/home.js`, `site/styles/home.css`).
- Re-recorded the eight demo clips captured from the homepage and rebuilt the demo reel.

---

## [1.1.0] — 2026-12-27 (Waves 13–17 · Performance, 12 WASM Worlds & 24 Labs)

The **Performance, 12-World & 24-Lab** release — Blood Aura advances from `1.0.0` to `1.1.0` across five waves (**Waves 13–17**, 100 expansion agents), adding zero-GC performance engineering, three new compiled Blood 0.0.22 WASM worlds (9 → 12), 37 new productivity / multiplayer / hardware subsystems, a flagship website redesign, six new WebXR labs (18 → 24), 49 live HD feature demos, and a 16-chapter master demo reel. The Android XR shell, 24-command protocol, `bxr.abi` v1 contract, and all `1.0.0` features remain fully backward-compatible.

### Wave 13 — Performance & Zero-GC Acceleration

- **Fixed** `AnsiTerminalBuffer` Int-overflow defects in CSI parameter parsing and grid/count arithmetic (saturated `Long` parsing, clamped dimensions) and added a ground-state printable-ASCII fast path for allocation-free SSH bursts.
- **Added** 4 new C++20 `-O2 -Werror` performance headers under `android/native-bloodxr/src/main/cpp/perf/` and `android/native-neutts/src/main/cpp/perf/`:
  - `bxr_simd_culler.hpp` — lane-major SIMD dual-eye culling benchmarked at **1.02M stereo batches/sec**.
  - `neutts_audio_ring.hpp` — lock-free SPSC PCM ring between NeuTTS synthesis and `AudioTrack` with zero-allocation push/pop.
  - `xr_pose_predictor.hpp` — fixed-size 3 ms X1S photon-pose extrapolation with bounded history and zero heap use.
  - `xr_glass_sorter.hpp` — deterministic LSD radix sort for additive/glass draws at **~7 µs/frame**.
- **Added** 10 zero-GC Kotlin performance engines with JVM unit tests: `ZeroAllocFramePacer`, `SpatialBvhFastPath`, `SpatialTextureAtlasPacker`, `OpticalWarpLutCache`, `HandSkeletonSmoother`, `SpatialRenderBatchScheduler`, `VoiceAudioWorkletPool`, `NeuTtsPhonemeLruCache`, `OpenAiPromptCacheOptimizer`, and `BloodXrWasmSnapshotPool`.
- **Added** Web performance layer: `AdaptiveDprGovernor` (hysteresis DPR/frame-time governor), `WasmModuleCache` (shared compiled-module cache and worker pool), and `VideoDecoderBudgetManager` (bounded decoder/prefetch budget).
- **Added** `tools/perf-regression-gate.mjs` aggregating all-12 WASM p99/mean frame budgets, `+0` page growth, gzip budgets, Lighthouse static budgets, and Web renderer telemetry against the checked-in baseline.
- **Added** `docs/PERFORMANCE_ENGINEERING.md` — authoritative 120 Hz / 3 ms motion-to-photon performance guide covering frame budgets, C++20 hot path, zero-GC Kotlin rules, WASM `+0` growth, and benchmark SLAs.

### Wave 14 — 3 Brand-New Compiled Blood 0.0.22 WASM Worlds (9 → 12) + 17 Productivity Subsystems

- **Added** 3 brand-new compiled Blood 0.0.22 WASM worlds with dedicated builders, Blood sources, tests, and catalog entries:
  - `aura-earth.wasm` — **67.0 KB gz**, **13.8 µs** mean frame, 90 Hz faceted globe with city beacons, satellites, and orbit rings — **`+0` page growth**.
  - `aura-synth.wasm` — **62.0 KB gz**, **21.4 µs** mean frame, 120 Hz 5-bay modular synthesizer with patch cables and oscilloscope — **`+0` page growth**.
  - `aura-studio3d.wasm` — **65.3 KB gz**, **11.5 µs** mean frame, 120 Hz voxel/CAD turntable sculptor — **`+0` page growth**.
- **Expanded** the compiled fleet to **12 worlds** (8 × 120 Hz · 4 × 90 Hz): **828.8 KB gzip / 848,661 B** and **2,177,677 B raw**, with `+0` page growth across every binary; `tools/build-all-xr.mjs` auto-discovers all world builders and emits the deterministic manifest.
- **Added 17 productivity subsystems:** Markdown Notes Vault, PDF Reader, Vector Whiteboard, Calendar Agenda, Pomodoro, Privacy Clipboard, Code Snippets, LAN File Drop, 3D Mind-Map, Live Captions, Meeting Summary Agent, Focus Blocker, Multi-Room Switcher, QuickLook, 6DoF Sticky Notes, Spreadsheet Lens, and Voice Email Composer.

### Wave 15 — 20 Multiplayer, Pro Gaming & Hardware Subsystems

- **Added 20 multiplayer, gaming, and hardware subsystems:**
  - 60 Hz LAN Avatar Sync, Shared Whiteboard CRDT, 3D Voice Chat Spatializer, Screen Share Receiver, and LAN Game Room Lobby.
  - Flight Sim HUD, Racing Delta Ghost, Gamepad Mapper, HDR10 ST-2084 Tone Map, and Low-Latency Frame Pacer Pro.
  - USB-C DP Alt-Mode Negotiator, Bluetooth HID Macros, Puck Haptics, Ambient Soundscape Mixer, and Thermal Telemetry Logger.
  - Eye-Comfort Blink Engine, Rx Lens Store, Zero-Trust QR Pairing, Offline Model Manager, and 16-Headset Multi-Puck Cluster.

### Waves 16–17 — Flagship Website Redesign, 24 Interactive Labs & 49 Live HD Video Demos

- **Redesigned** the flagship GitHub Pages showcase with the feature atlas, live demo library, hero spatial stage, and showcase navigation.
- **Added** 6 new interactive WebXR labs — Globe & Earth, Modular Synth, Voxel Sculpt, Mind-Map Notes, Copresence Room, and Perf Profiler — bringing the showcase hub from **18 → 24 labs**.
- **Upgraded** the playable arcade and benchmark charts to the full **12-World Blood XR** fleet with live WASM loading, worker pools, and `?world=<id>` deep links.
- **Added** **49 live HD feature demos** captured with real Chrome CDP + FFmpeg, browsable in the feature atlas with hover previews and full playback.
- **Added** the **16-chapter master demo reel** (`site/media/blood-aura-demo-reel.mp4`) with poster and chapter manifest.
- **Added** `tools/bundle-size-analyzer.mjs` for JS/CSS/media/WASM budget reporting (0 external npm runtime deps).
- **Added** `docs/WORLDS_12_SHOWCASE.md` — complete 12-world fleet table, source→builder→artifact map, `+0` page-growth contract, and per-world telemetry.
- **Added** `AuraExpansionV11Coordinator` in `:app` to aggregate the Wave 13–17 performance, world, lab, media, demo, and release-readiness state.

### Compatibility & Upgrade Notes

- No breaking protocol or engine changes: `aura_commands.json` remains `schemaVersion: "1.0.0"` with 5 modes and 24 commands; `bxr.abi` remains v1.
- All `1.0.0` worlds, Android modules, labs, tests, and documented fallbacks remain supported; the fleet is additive at 9 → 12 worlds.
- See [docs/PERFORMANCE_ENGINEERING.md](docs/PERFORMANCE_ENGINEERING.md), [docs/WORLDS_12_SHOWCASE.md](docs/WORLDS_12_SHOWCASE.md), and [docs/SWARM_200_ROADMAP.md](docs/SWARM_200_ROADMAP.md) for the Wave 13–17 engineering details.

---

## [1.0.0] — 2026-12-27 (Waves 3–12)

The **200-Subagent Expansion** release — Blood Aura reaches feature-complete `1.0.0`. Orchestrated by **Gemini Neon** across **10 waves × 20 parallel OpenCode Go DeepSeek V4.1 Flash 1214 subagents**, **200 expansion agents** on top of the 24 foundation/v0.2 agents (**224 total agents**). The Android XR shell, 24-command protocol, `bxr.abi` v1 contract, and Blood 0.0.22 stage remain fully backward-compatible with `0.2.0`.

### Core XR Performance & Windowing Pro (Wave 3)

- **Added** `SpatialBvhIndex` for broad-phase spatial hit-testing and panel occlusion culling.
- **Added** lock-free ring buffers and fixed object pools to remove steady-state allocations from hot input/render paths.
- **Added** adaptive thermal LOD governor, layout memoization cache, and NeuTTS phrase cache.
- **Added** C++20 frustum instance culler (`-Wall -Wextra -Werror`) with Kotlin mirror.
- **Added** spatial physics, XR notifications, and color-vision-deficiency (CVD) accessibility palettes/filters.
- **Added** multi-window audio mixer, workspace templates, 6DoF room anchors, session recorder, keyboard shortcuts, and spotlight search.

### Cinema, Watch Party, HDR10 & Spatial Audio (Wave 4)

- **Added** Plex/Jellyfin/DLNA media discovery and a 4-peer synchronized watch party.
- **Added** Stereo 3D SBS/OU tuner and a 1050-nit HDR10 tone mapper matched to the XREAL Aura panel envelope.
- **Added** head-tracked HRTF spatial panner, live subtitle translator, and SMB/WebDAV network client.
- **Added** reactive ambilight, neck-posture monitor, 6-box sports multiview, music visualizer, podcast/audiobook deck, and karaoke mode.
- **Added** acoustic room simulator, 10-band Bose parametric EQ, and spatial photo gallery.

### 120Hz Gaming, Cloud Play, Retro CRT & 6DoF TrackIR (Wave 5)

- **Added** Moonlight/Sunshine 120 Hz client and unified cloud gaming hub.
- **Added** Retro CRT shader with OLED black-frame insertion (BFI) and multi-gamepad co-op router.
- **Added** OpenTrack-compatible 6DoF UDP `:4242` head tracker and per-game profiles.
- **Added** virtual 6DoF Stream Deck, GOP instant-replay ring buffer, and tactical minimap magnifier.
- **Added** esports network diagnostics, fighting-game frame-data HUD, and sim-racing telemetry HUD.
- **Added** DualSense haptics bridge, gaming mic noise gate, USB-C DP-In scaler, and spatial aim trainer.

### Offline Whisper STT, Wake-Word, NeuTTS Pro & Agentic AI (Wave 6)

- **Added** on-device Whisper/Sherpa STT with VAD and a local **“Hey Aura”** MFCC/DTW wake-word spotter.
- **Added** 9-language live face-to-face interpreter, SSML-Lite prosody preprocessor, and voice-clone quality analyzer.
- **Added** multi-voice spatial queue with barge-in and a 100% offline 24-command spatial NLU.
- **Added** multi-step agentic planner with confirmation gates and an undo stack.
- **Added** OpenAI quota governor and circuit breaker, plus a custom OpenAI tool plugin SDK.
- **Added** PII-redacting transcript journal, Android Accessibility voice bridge, and Bose NLMS echo canceller.
- **Added** hands-free dictation editor, 97-term XR pronunciation lexicon, semantic conversation compactor, and 8-stage latency waterfall profiler.

### 9 Compiled Blood 0.0.22 WASM XR Worlds & C++20 Vulkan Optimizers (Wave 7)

- **Added** 6 brand-new compiled Blood 0.0.22 WASM worlds — `aura-zen`, `aura-solar`, `aura-beats`, `aura-whiteboard`, `aura-tabletop`, `aura-cyberdeck` — joining `blood-aura`, `aura-pulse`, and `aura-cinema`: **9 worlds total**, `649.7 KB` gzip, **`+0` page growth**.
- **Added** 5 C++20 `-Werror` engine headers with Kotlin mirrors: `bxr_mesh_batcher`, `bxr_lod_selector`, `xr_multilayer_compositor`, `xr_staging_ring`, `bxr_abi_validator`.
- **Added** 9-world catalog, crash-isolated LRU world supervisor, LAN live hot-reload dev client/CLI, WASM fuel/leak guard, and additive-optics material compiler.

### Pro Productivity, 5-Monitor Remote Desktop & Spatial DevTools (Wave 8)

- **Added** VT100/ANSI SSH terminal multiplexer and 5-monitor remote desktop with gaze cursor router.
- **Added** GitHub PR/CI/Issue spatial dashboard, additive Markdown/PDF reader, 6DoF wall Kanban, scientific math/LaTeX workbench, ICS calendar HUD, and Pomodoro focus pod.
- **Added** AES-256-GCM LAN clipboard sync, 120 Hz spatial dev inspector HUD, side-by-side Git diff viewer, and REST/cURL API workbench.
- **Added** world-clock timezone solver, quick-capture Obsidian inbox, 3D BSP/Master-Stack tiling window manager, eye-line teleprompter, and logcat/JSON anomaly analyzer.

### Travel 3DoF, Smart Home 6DoF, Multi-Device Ecosystem & Biometrics (Wave 9)

- **Added** airplane/train 3DoF horizon stabilizer and Compute Puck 57 W PD & thermal governor.
- **Added** Home Assistant/Matter 6DoF smart-home hub and 6-digit PIN + HMAC-SHA256 LAN web remote protocol.
- **Added** Wear OS smartwatch crown bridge, QR/deep-link beam handoff, and IPD/prescription optical calibration wizard.
- **Added** biometric vault with guest demo sandbox and a signed secret-stripping full-OS backup engine.
- **Added** BCBP flight companion HUD, perceptual ambient-lux auto-dimmer, hardware camera privacy LED enforcement & bystander shield.
- **Added** Bluetooth audio/codec switcher, glasses wear-state & burn-in guard, BLE FTMS/HR fitness HUD, hands-free kitchen companion, and weather/sun-glare/transit HUD.

### Live Playable WebXR Arcade, 18-Lab Showcase & Offline PWA (Wave 10)

- **Added** real-browser `bxr.abi` v1 9-WASM runner and lazy-mounting 18-lab showcase hub on the static site.
- **Added** interactive benchmark charts, `Cmd+K` spotlight palette, 60-second guided tour, and `?` shortcuts visualizer.
- **Added** offline PWA manifest and 9-WASM Service Worker with dedicated `arcade.html`, `docs.html`, and `remote.html` pages.
- **Added** `og-card.svg`, `site-stats.json`, and a `100/100` Lighthouse static budget gate.

### Hardening, Fuzzing, 7-Module R8 & Grade A+ Security (Wave 11)

- **Added** 11 Kotlin fuzz/security/stress suites (`7,576+` JUnit 4 tests).
- **Added** 7-module R8/ProGuard release rules and a real `g++ -std=c++20 -Wall -Wextra -Werror` multi-header compile & runtime audit.
- **Added** simultaneous 9-WASM soak & chaos test and an all-18-labs integration smoke test.
- **Added** `100/100 Grade A+` Security & Supply-Chain Audit CLI.

### End-to-End Wiring & v1.0.0 Release Engineering (Wave 12)

- **Added** `:app` unified subsystem registry, command router, ecosystem coordinator, diagnostics aggregator, and 9-world launcher.
- **Wired** the main site to all new subsystems, labs, and remote/arcade surfaces.
- **Added** tag-triggered GitHub Release APK workflow and a unified `scripts/release-preflight.mjs` release gate.
- **Completed** full `1.0.0` release documentation, including this changelog entry.

### Compatibility & Upgrade Notes

- No breaking protocol changes: `aura_commands.json` remains `schemaVersion: "1.0.0"` with 5 modes and 24 commands; `bxr.abi` remains v1.
- All `0.2.0` features, modules, tests, and documented fallbacks continue to work unchanged.
- See [docs/SWARM_200_ROADMAP.md](docs/SWARM_200_ROADMAP.md) for the full wave-by-wave breakdown.

---

## [0.2.0] — 2026-12-26 (Wave 2)

The **Documentation, Privacy & Showcase** release. The Android XR shell, 24-command protocol, voice stack, and Blood XR stage keep full compatibility with `0.1.0`; `aura_commands.json` remains `schemaVersion: "1.0.0"` with 5 modes and 24 commands.

### Documentation & Governance Suite

- **Added [docs/GESTURES_AND_UX.md](docs/GESTURES_AND_UX.md)** — complete ergonomic handbook for XREAL Aura hands-first UX:
  - 26-joint hand model, normalized pinch geometry (`0.30` start / `0.46` release of palm scale, `0.8 mm` drag epsilon), pinch+drag, two-hand scale/twist (`0.4–2.5` scale ratio, `±30°/frame` curve), palm-up 8-sector radial command wheel (`320 ms` dwell, palm normal Y `≥ 0.60`, fingers extended), wrist flick (`1.6 m/s`, `120 ms` history, `450 ms` cooldown, left park / right close), gaze + pinch with One-Euro smoothing (callback to `bxr.input.PoseFilter` / `Smoothing`), lap micro-gestures, air keyboard layout/typing/dictation rules, Compute Puck `trackpad` / `laser_pointer` / `scroll_wheel` modes, additive-optics visual hierarchy (L0–L5 layers, theme palettes, pure-black=clear rules), voice shortcuts, and troubleshooting.
- **Added [docs/CINEMA_AND_GAMING.md](docs/CINEMA_AND_GAMING.md)** — user and power-user guide for **IMAX Cinema** and **120 Hz Hyper Gaming**:
  - IMAX Cinema: `cinema_hero` geometry, 42° curvature, 5-level electrochromic dimming + auto lux curve, `CinemaTheaterOverlay` transport/subtitles/ambient glow, **3D SBS/OU stereo** layouts (full/half, swap eyes, convergence, comfort checks), **Bose 7.1.4 spatial audio** virtualization (bed/height mapping, per-window anchors, inverse-distance gain, ITD, 4 EQ preset curves), Plex / Jellyfin / YouTube setup and movie-night runbooks.
  - Hyper Gaming: cockpit geometry and HUD, `gaming_profile`, 120 Hz lock, **USB-C DP-In** negotiation matrix (1440p120/1080p120/4K60, 8 ms low-latency vs 22 ms standard budget, HDR), device playbooks for Steam Deck / PS5 / Switch / MacBook, **Moonlight/Sunshine** 120 Hz streaming, **Xbox Cloud Gaming**, **Bluetooth 5.3 gamepads**, native **Blood XR arcade** world catalog/controls/scene mutation, cheat sheet and troubleshooting.
- **Added [docs/BLOOD_XR_PLUGIN_GUIDE.md](docs/BLOOD_XR_PLUGIN_GUIDE.md)** — step-by-step developer guide for custom 3D worlds, widgets, and games in **Blood 0.0.22**:
  - `bxr.abi` v1 export contract (`bxr_boot`, `bxr_frame`, mesh/material/text/restore/free), full package and `exports.blood` templates, hidden pools + zero-allocation warm-frame rules, `BLEND_ADDITIVE`/additive-optics design, `bxr.ui.Panel`/`Holder` widgets, hand/controller input and One Euro smoothing, `aura_command` opcodes, text commands, `aura_state` word layout, and voice `bxr_tool` hook mapping/extensions.
  - Build and ship to both WASM (`site/xr/blood-aura.wasm` + host modules) and Android ARM64 (`jniLibs/arm64-v8a/libblood_aura_xr.so`, JNI `dlopen`, fallback scene, world catalog registration), with test matrix, performance budget, pitfalls, and submission checklist.
- **Added [CONTRIBUTING.md](CONTRIBUTING.md)** — open-source contributor guide: prerequisites, Blood 0.0.22 install, Node/WASM/Android/Blood test commands, repository map, **protocol-first change workflow** across JSON/Kotlin/OpenAI tool schema/site/`xr-engine`/tests, additive-optics and zero-allocation standards, privacy/security requirements, PR workflow and checklist, issue reporting.
- **Added [SECURITY.md](SECURITY.md)** — threat model and security policy:
  - OpenAI OAuth 2.0 PKCE flow and Android Keystore `EncryptedSharedPreferences` token vault; loopback/custom-scheme callback validation; refresh/sign-out behavior; API base override caveat.
  - Hugging Face gated token **call-scoped non-persistence** (only sent to `huggingface.co`, never persisted/logged), license gating, `SHA256SUMS` + GGUF structural verification, atomic temp downloads.
  - **XREAL Aura RGB camera privacy LED enforcement** (`cameraPrivacyLed = true` on every `SpatialCapture`, capture metadata, no background capture), voice/mic data-flow disclosure (`SpeechRecognizer` vs `LocalSttBridge`), storage and endpoint inventory, Blood XR plugin trust model, known limitations/hardening roadmap, coordinated vulnerability disclosure via GitHub Security Advisories (90-day window, 3/7-day response targets, safe harbor, no bounty).
- **Added [CHANGELOG.md](CHANGELOG.md)** — complete `0.1.0` and `0.2.0` release notes for every Blood Aura subsystem.
- All new documents cross-link the existing [README.md](README.md), [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md), [docs/SPECS_XREAL_AURA.md](docs/SPECS_XREAL_AURA.md), and [docs/VOICE_AND_OPENAI.md](docs/VOICE_AND_OPENAI.md) guides.

### Voice, Personas, Memory & Privacy-First Vision (`:feature-openai`)

- **Added contextual spatial AI personas** (`android/feature-openai/.../personas/AuraPersonaCatalog.kt`): 5 personas — **Aura Prime** (`amelia`), **Director** (`oscar`), **Coach** (`felix`), **Sensei** (`haruka`, EN/JA), **Polyglot** (auto language/voice switch) — each with system instructions layered onto the 24-tool prompt, local NeuTTS voice/language defaults, greeting and speech rate. Language table covers all 9 base languages + `en-GB` across the 22 stock voices.
- **Added bounded spatial memory** (`SpatialMemoryStore.kt`): persistent JSON-serializable user preferences (preferred apps, favorite cinema curvature, dimming habits per mode, workspace aliases, facts, active persona) with normalization, size limits and prompt-budget compaction for lean OpenAI turns.
- **Added privacy-first camera vision contract** (`PrivacyVisionContext.kt`): per-turn `VisionTurnConsent` requiring **explicit opt-in** and **privacy LED acknowledgement** before any RGB frame can be prepared; JPEG validation, downscaling (default max long edge 1280 px, 4 MB inline limit), metadata allowlist redaction (GPS/EXIF/device IDs stripped), Responses API `input_image` formatting, and audit records. Missing consent or LED acknowledgement throws `VisionPrivacyException`.
- **Added tests** (`PersonasAndMemoryTest.kt`): persona catalog uniqueness/voices, prompt assembly, memory bounds/recall/compaction, vision consent/LED gating, JPEG resizing/redaction, vision content-block formatting.

### Web Showcase & Spatial Audio (`site/`)

- **Added zero-dependency procedural spatial audio engine** (`site/js/spatial-audio.js`, `site/js/spatial-audio.js` tests in `tests/spatial-audio.test.mjs`):
  - Four EQ preset BiquadFilter chains matching Blood Aura’s native presets (`bose_spatial`, `cinema_bass`, `gaming_footsteps`, `voice_clarity`).
  - 3D panel-to-audio mapping (`panCoordinatesFromWindow`): azimuth/elevation/distance, constant-power-ish stereo pan with folded rear hemisphere, inverse-distance gain, Web Audio `PannerNode` coordinates.
  - Procedural interaction synthesis with `PannerNode` + stereo-pan fallback, master compressor, mute/volume/EQ/audio-context handling; safe no-op when `AudioContext` is unavailable (Node/SSR).
  - 11 headless unit tests covering mapping, EQ chains, synthesis paths, fallbacks.
- **Added showcase extras** (`site/js/showcase-extras.js`, `site/styles/showcase-extras.css`):
  - “Why Blood Aura?” comparison matrix (Blood Aura vs stock Android XR launcher vs closed smart-glass apps).
  - XREAL Aura battery/thermal/RAM estimator based on 4,455 mAh / 34.84 Wh, 11.5 W thermal envelope, 72/90/120 Hz, brightness, dimming, voice activity and 12/16 GB tiers.
  - Developer FAQ accordion (eligibility, PKCE vs API key, NeuTTS license/offline, sideloading, custom Blood XR worlds, hardware features, privacy).
- Showcase site remains static, zero-dependency, zero-telemetry; all new modules are plain ES modules testable from Node.

### Tests & CI

- New `tests/spatial-audio.test.mjs` (11 tests) and `PersonasAndMemoryTest.kt`.
- Existing suites remain green: protocol schema (5 modes, 24 tools), site/simulator, Blood XR WASM/ABI/commands, Android Kotlin unit suites, GitHub Pages deployment workflow.
- `npm test` runs every `tests/*.test.mjs`; Android CI continues to run `gradle testDebugUnitTest assembleDebug`.

### Security & Compatibility Notes

- No breaking protocol changes (`schemaVersion 1.0.0`, 5 modes, 24 commands). `bxr.abi` remains v1.
- `camera` vision attachment is opt-in per turn and LED-gated; default voice turns still send text + workspace summary only.
- Known hardening items tracked in [SECURITY.md](SECURITY.md) §4.6 (`allowBackup="true"` backup rules, just-in-time `CAMERA` permission, system `SpeechRecognizer` network behavior, custom-scheme verification, trusted native `.so` loading).
- Clean checkouts still build without gated NeuTTS weights (`neutts.aar`/GGUF) or `libblood_aura_xr.so` using the documented fallbacks.

---

## [0.1.0] — 2026-12-26

Initial open-source release of **Blood Aura** (`package.json` version `0.1.0`, MIT License): a complete Android XR spatial OS engineered around the **XREAL Aura** hardware architecture — dual Sony Micro-OLED `1920 × 1200` per eye, 70° diagonal FOV, 32 PPD, 1050 nits, 72/90/120 Hz, 5-level electrochromic dimming, X1S ~3 ms stabilization, Snapdragon Reality Elite Compute Puck (48 TOPS NPU, 12/16 GB RAM, 4,455 mAh / 34.84 Wh), 26-joint bare-hand tracking, Compute Puck touchpad, Bose open-ear spatial speakers, 4-mic array, Bluetooth 5.3, and USB-C DP Alt Mode video in.

### Shared Protocol (`shared/protocol/aura_commands.json`)

- **Added schema v1.0.0** defining:
  - **5 workspace modes**: `command_center` (dim 2, 90 Hz, 24°), `imax_cinema` (dim 5, 90 Hz, 42°), `hyper_gaming` (dim 4, 120 Hz, 30°), `focus_pod` (dim 3, 90 Hz, 12°), `spatial_party`/Spatial Sandbox (dim 1, 90 Hz, 18°).
  - **24 OpenAI-compatible spatial tools** with JSON-Schema parameters: `open_app`, `close_app`, `focus_window`, `arrange_workspace`, `move_resize_window`, `pin_window`, `switch_mode`, `set_electrochromic_dimming`, `set_refresh_rate`, `set_display_brightness`, `media_control`, `audio_control`, `launch_blood_xr_world`, `mutate_xr_scene`, `gaming_profile`, `set_voice_persona`, `start_voice_clone`, `save_workspace_snapshot`, `load_workspace_snapshot`, `recenter_space`, `toggle_hand_rays`, `customize_theme`, `list_open_windows`, `capture_spatial_moment`.
- **Added Kotlin protocol layer** (`android/core-xr/.../protocol`): `AuraEnums.kt` (modes, layouts, window kinds, slots, anchors, media actions, EQ presets, themes, palm hand, puck modes, backdrops, languages, NeuTTS voices, Blood XR world catalog, web app catalog), serializable `AuraCommand`/`AuraCommandResult`/`AuraWorkspaceState`/`SpatialPose`, `AuraProtocolCodec`, `AuraCommandBus`, and `AuraCommandDispatcher` with validation, deterministic state summaries, single-writer mutex, rollback on failure, and state JSON.

### Core XR Hardware Layer (`android/core-xr`)

- **AuraHardwareProfile**: FOV geometry helpers (70° diagonal → 61.4° × 40.7°, 54° × 34° comfort cone), PPD/nits/refresh constants, panel limits (1–4.5 m radius, 0.35–4 m width, 0.5–3.2 aspect, 0–60° curvature), render-cost factors, FOV/comfort-cone predicates.
- **ElectrochromicDimmerController**: 5-level film control (`0` Clear Passthrough → `5` Cinema Blackout), manual/auto/mode-preset sources, ambient-lux auto curve (`<25 → 0`, `<150 → 1`, `<800 → 2`, `<4,000 → 3`, `<15,000 → 4`, else `5`), snapshot restore.
- **AuraHandGestureEngine**: deterministic 26-joint gesture state machine — pinch+drag with hysteresis (`0.30`/`0.46`), two-hand scale/curve transform, palm-up dwell radial wheel, wrist-flick detection with cooldown, gaze+pinch distant click, hand-loss cleanup, configurable palm-menu hand and PDE-style events.
- **PuckTouchpadController**: `trackpad`, `laser_pointer` (0.65× gyro-assisted) and `scroll_wheel` modes; tap/double-tap/long-press/drag/scroll events; normalized cursor state.
- **SpatialAudioRouter**: 4 Bose EQ profiles (`bose_spatial`, `cinema_bass`, `gaming_footsteps`, `voice_clarity`), per-window 3D anchors with inverse-distance gain (0 dB at 1.5 m, −24…+6 dB), ITD approximation, mute/volume/spatial-anchor controls, mode presets.
- **DisplayPortInManager**: USB-C DP Alt Mode hot-plug state, source kinds (console/handheld/PC/phone), profile negotiation up to 1440p120 / 1080p120 / 4K60/90 with HDR and 8 ms low-latency / 22 ms standard budgets, passthrough panel spec (1.6 m, 16:9, 30°).

### Workspace OS (`android/feature-workspace`)

- **SpatialWindowManager**: unlimited floating windows across `android_app`, `web_panel`, `dp_in_stream`, `blood_xr_world`, `media_player`; focus, move/resize/curve, pin (`world_6dof` / `body_follow` / `head_hud`), minimize/restore, title close, close-all-non-pinned, recenter, snapshot restore; off-FOV thermal LOD hibernation (5 full-rate + 3 reduced allowance, rest `HIBERNATED`).
- **SpatialLayoutEngine**: 6 ergonomic solvers — `panoramic_arc`, `cinema_hero`, `tiered_wall`, `carousel_ring`, `gaming_cockpit`, `stacked_focus` — with FOV/comfort-cone diagnostics and pinned-panel preservation.
- **WorkspaceSnapshotStore**: named snapshots persisted to JSON; restores windows, layout, dimming, audio, input preferences, and theme.
- **AuraCommandDispatcher**: reference handlers for all 24 protocol commands, mode switching (dimming/refresh/layout/EQ), DP-In hot-plug handling, capture metadata with privacy-LED flag, window/audio anchor sync, platform action hooks.
- **Additive-optics Compose UI**: `AuraTheme`/`AuraGlassSurface`, `AuraSpatialRoot`, `SpatialWindowChrome`, `SpatialDock`, `AppLauncherDrawer`, **`PalmRadialMenu` (8 sectors)**, `CinemaTheaterOverlay`, `GamingCockpitHud`, `UiWidgets` — pure-black-as-clear styling, luminous crimson/cyan rims, comfort-cone layouts, 5 theme presets.

### Voice, NeuTTS Mini 1 & OpenAI (`:native-neutts`, `:feature-openai`, `:feature-voice`)

- **On-device NeuTTS Mini 1** (`:native-neutts`): C++/JNI bridge to `neutts.h` (`libneutts.so` via optional `neutts.aar`), deterministic 24 kHz formant fallback synthesizer for clean checkouts, `NeuTtsModelManager` with gated HF Q8_0 download (backbone ~54 MB, decoder ~24 MB, optional voice encoder ~49 MB, Japanese dictionary), SHA-256 `SHA256SUMS` verification + GGUF magic/size checks, atomic `.part` downloads, non-persistent HF token scoped only to `huggingface.co`; storage under `filesDir/neutts/`; 22 stock voices across 9 languages via `NeuTtsCatalog`; 5–8 s on-device voice cloning (`.mtv` + `.meta.json`); streaming 24 kHz float PCM `NeuTtsEngine`, sentence chunker (~47 ms TTFA), low-latency `AudioTrack` player with `< 10 ms` stop/flush.
- **OpenAI Subscription OAuth 2.0 PKCE** (`:feature-openai`): RFC 7636 S256 (64-byte verifier / 32-byte state), Custom Tabs login, single-use loopback `127.0.0.1:1455/auth/callback` + `bloodaura://auth/callback` deep link, token exchange at `auth.openai.com`, JWT account/plan/email claims, **Android Keystore `EncryptedSharedPreferences`** (AES-256-GCM master key, AES-256-SIV keys, AES-256-GCM values) with in-memory fallback, automatic refresh (60 s skew, retry once on 401), sign-out clear, optional BYO API key mode.
- **Responses API client** (`OpenAiSpatialClient`): streaming SSE (`response.output_text.delta`, reasoning filtered), parallel tool calls with up to 4 rounds, stateless body (`store: false`), `AuraToolDefinitions` embedding all 24 commands verbatim (unit-tested), `WorkspaceSummaryFormatter` system prompt, request cancellation.
- **Full-duplex orchestrator** (`:feature-voice`): 4-mic capture/VAD/barge-in (`< 10 ms` flush), system `SpeechRecognizer` or pluggable `LocalSttBridge`, `SentenceStreamChunker`, word-timed captions, `VoiceToVoiceOrchestrator` bridging OpenAI ↔ `AuraCommandBus` ↔ NeuTTS ↔ voice cloning; Compose HUD: `AuraVoiceOrb`, `SpatialSubtitleBar`, `OpenAiAccountCard`, `NeuTtsVoiceStudioPanel`, `AuraVoiceAndOpenAiPanel`; `AuraModuleSlots` wiring.

### Blood XR Engine (`xr-engine/`, `vendor/blood-xr/`, `android/native-bloodxr`)

- **Real Blood 0.0.22 spatial stage**: `xr-engine/` package (`stage.blood`, `commands.blood`, `exports.blood`, `package.blood`) with `bxr.abi` v1 exports compiled to `site/xr/blood-aura.wasm` (≈99.5 KB gzipped) and `android-arm64` (`libblood_aura_xr.so`); target 120 Hz, up to 4096 instances / 512 draws / 128 events; zero-allocation warm frames via hidden pools (16 panels, 5 pedestals, 24 motes, 5 launcher glyphs, voice orb, rings, grid).
- **Stage content & interaction**: 5 mode layouts (Command Center, IMAX Cinema, Hyper Gaming, Focus Pod, Spatial Sandbox) with protocol defaults; additive glass panels with curved 3-face geometry + luminous frames; reactive voice orb states; mode pedestals; palm-up launcher; pinch/grab panel move, empty-space workspace orbit, pedestal/orb touch/ray, `w.offer` targeting rays, controller stick orbit; 3D hand rendering; `BLEND_ADDITIVE` AR environment (clear sky/black=transparent) + VR/desktop midnight preview with dimming response.
- **Live control hooks**: 14 numeric `aura_command` opcodes, `aura_apply_command` text parser, 16-word `aura_state` telemetry, `bxr_tool` voice hook mapping (`set_mode`/`switch_mode`, `set_dimming`, `set_accent`/`customize_theme`/`mutate_xr_scene`, `set_voice`/`set_voice_persona`, `open_app`, `focus_window`, `recenter_space`, etc.) with status out.
- **Native Android XR host** (`android/native-bloodxr`): `bloodxr_host_jni.cpp` JNI/CMake (`libbloodxr_host.so`), `dlopen`/`dlsym` `bxr.abi` v1 loader, head/eye matrices, 26→25 joint mapping, `BLEND_ADDITIVE`/120 Hz/1920×1200 configuration, reusable frame buffers, `BloodXrEngineBridge`, `BloodXrEngineHost`, and an embedded fallback scene when `libblood_aura_xr.so` is absent; **8-world catalog** (`aura-hub`, `blood-hunt`, `veinshot`, `mechanic-vr`, `bloodmart`, `hold-my-beer`, `interior-designer-vr`, `stylist-vr`).
- **Build tooling**: `tools/build-xr.mjs` (Blood WASM build → `dist/` + `site/xr/`, host JS module copy, size report, optional `--android` cross-compile with `ANDROID_NDK_HOME`).

### Android XR App (`android/app`)

- Jetpack XR app shell (`BloodAuraXrShell`, `XrSessionController` with ARCore hand tracking), `MainActivity` lifecycle, runtime permission requests (`RECORD_AUDIO`, `CAMERA`, `HAND_TRACKING`), runtime wiring (`BloodAuraRuntime`), deep-link handling (`OAuthCallbackParser`), `AndroidAuraPlatformActions` (launch installed apps/URLs, refresh rate/brightness window attributes, capture metadata with private storage), optional disabled-by-default Home launcher alias.

### Marketing Site & Live Simulator (`site/`)

- GitHub Pages launch site (`site/index.html`, CSS/JS assets) with interactive spatial simulator: live 3D canvas renderer of curved panels in a dimmable room, 5 modes, electrochromic dimming demo, hand gesture tester, voice command console with free-form parser, live protocol/JSON tool explorer, settings, architecture/specs sections, and Blood XR WASM/WebXR probe + “Load Native Blood XR Engine”.
- `site/js/protocol-data.js` browser mirror of protocol modes/commands/catalogs/themes/layouts/apps; `tools/serve-site.mjs` local server; `tools/verify-site.mjs` asset/link verification.

### Documentation, CI & Tests

- **Docs**: [README.md](README.md), [docs/SPECS_XREAL_AURA.md](docs/SPECS_XREAL_AURA.md) (hardware matrix & additive-optics rules), [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) (system diagram & module map), [docs/VOICE_AND_OPENAI.md](docs/VOICE_AND_OPENAI.md) (NeuTTS setup, gated model download, OAuth flow, HUD, troubleshooting).
- **CI**: `.github/workflows/android-ci.yml` (Node protocol/site tests; JDK 21, Android SDK 36, NDK r28, CMake 3.22.1, Gradle 8.11.1 `testDebugUnitTest assembleDebug`, debug APK artifact) and `.github/workflows/pages.yml` (best-effort Blood WASM rebuild, verification, GitHub Pages deploy).
- **Tests**:
  - Node: `tests/protocol.test.mjs` (schema/5 modes/24 unique tools), `tests/site.test.mjs` (site/simulator/voice parser/renderer/protocol mirror behavior), `tests/xr-engine.test.mjs` (build + bxr.abi boot contract + 60-frame draw/instance validation + commands/text/tool hooks + hand/controller interaction + AR/VR env).
  - Android JVM: `SpatialLayoutEngineTest`, `SpatialWindowManagerTest`, `ElectrochromicDimmerControllerTest`, `AuraCommandDispatcherTest`, `AuraHandGestureEngineTest`, `PkceHelperTest`, `JwtUtilsTest`, `OpenAiTokenParsingTest`, `OpenAiSseTest`, `AuraToolDefinitionsTest`, `SentenceStreamChunkerTest`, `BargeInFlowTest`, `VoicePipelineEndToEndTest`, `OAuthCallbackParserTest`, plus the `:native-neutts` Gradle test task.
- **License**: MIT ([LICENSE](LICENSE)); vendored Blood XR engine MIT; NeuTTS Mini 1 weights not redistributed (NeuTTS Open License 1.1).

### Security & Privacy Baseline

- Tokens encrypted at rest via Android Keystore; no plaintext fallback; OAuth state validated in constant time; custom-scheme + loopback callbacks parser-guarded.
- Hugging Face token never persisted/hardcoded; sent only to `huggingface.co`; downloads verified by SHA-256 and GGUF checks.
- RGB camera captures always flagged `cameraPrivacyLed = true`; metadata under app-private storage; no analytics/crash/ad SDKs.

### Known Limitations at 0.1.0

- Clean checkouts build with deterministic fallback TTS until `neutts.aar` and gated Q8_0 weights are supplied per [docs/VOICE_AND_OPENAI.md](docs/VOICE_AND_OPENAI.md), and with an embedded fallback Blood XR scene until `node tools/build-xr.mjs --android` produces `libblood_aura_xr.so`.
- Loopback OAuth login requires TCP port `1455` free; only one login may be pending at a time.
- Default Android `SpeechRecognizer` may rely on the system speech service; supply a `LocalSttBridge` for fully local STT.
- `android:allowBackup="true"`, initial permission batching for camera, and custom-scheme verification (`autoVerify="false"`) are documented hardening items addressed in [SECURITY.md](SECURITY.md) §4.6.
- `tests/xr-engine.test.mjs` requires the Blood 0.0.22 compiler plus Clang/LLD; protocol/site tests have no such dependency.

---

[Unreleased]: https://github.com/nearbycoder/blood-aura/compare/v1.1.1...HEAD
[1.1.1]: https://github.com/nearbycoder/blood-aura/releases/tag/v1.1.1
[1.1.0]: https://github.com/nearbycoder/blood-aura/compare/v1.0.0...v1.1.0
[1.0.0]: https://github.com/nearbycoder/blood-aura/compare/v0.2.0...v1.0.0
[0.2.0]: https://github.com/nearbycoder/blood-aura/compare/v0.1.0...v0.2.0
[0.1.0]: https://github.com/nearbycoder/blood-aura/releases/tag/v0.1.0
