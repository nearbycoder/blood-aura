# GitHub Pages showcase and offline arcade

## Current build

The [showcase](https://nearbycoder.github.io/blood-aura/) loads optional labs on demand. Use [the arcade](https://nearbycoder.github.io/blood-aura/arcade.html?world=aura-solar) to open one of 12 worlds directly. Selecting another world updates the share link. A first visit needs a network connection so [the service worker](../site/sw.js) can install the shell and world files.

The service worker separates caches by registration scope, app release and Blood compiler version. On GitHub Pages the keys start with `blood-aura@/blood-aura/:v1.1.1-blood-0.0.28`. A root deployment uses `blood-aura-v1.1.1-blood-0.0.28`. Both append `-shell` or `-wasm`. Activation only cleans older caches for that project. Run `npm run test:browser` to exercise online and offline launches, project paths, deep links and cache isolation in Chromium.

The service worker checks status, origin, scope and content type before reusing an asset. If the cache contains an HTML page under a script or WASM URL, the first online request can replace it. Redirects, error pages and responses marked `no-store` stay out of the cache. The browser test also corrupts a cached asset, checks offline world switching and cancels and reruns the [live WASM benchmark](PERFORMANCE_ENGINEERING.md#blood-0028-measurements).

## Earlier showcase design

The following reference records the original nine-world showcase. Its cache keys, lab counts and bundle measurements apply to that earlier build.

---

## Table of Contents

1. [Hardware, Protocol & Site Anchors](#0-hardware-protocol--site-anchors)
2. [Live GitHub Pages Architecture](#1-live-github-pages-architecture)
3. [Playable 9-World Blood XR WASM Arcade](#2-playable-9-world-blood-xr-wasm-arcade)
4. [18-Lab Interactive Showcase Hub & Power-User Navigation](#3-18-lab-interactive-showcase-hub--power-user-navigation)
5. [Offline-First PWA & Compute Puck LAN Companion Remote](#4-offline-first-pwa--compute-puck-lan-companion-remote)
6. [Automated Static Quality & Budget Gates](#5-automated-static-quality--budget-gates)
7. [Testing, Acceptance & Operations](#6-testing-acceptance--operations)

---

## 0. Hardware, Protocol & Site Anchors

These values are authoritative for both the Android XR app and every showcase/PWA surface below.

| Anchor | Exact value | Showcase & PWA consequence |
| :--- | :--- | :--- |
| **Platform** | **XREAL Aura** running **Android XR** on the **Snapdragon Reality Elite** Compute Puck | The puck hosts the native LAN companion endpoint; the browser pages act as the showcase and optional phone remote |
| **Display** | Dual **Sony Micro-OLED**, **1920 × 1200** per eye (4.61M px total) | WASM runner projects at **70° FOV** into a 16:10 stage; 32 PPD angular math |
| **Sharpness** | **32 PPD** | HUD numerals and labels stay legible; demos use compact data-dense panels |
| **Optics & FOV** | **70° diagonal FOV**, X Prism optical see-through, **additive light** | `#000000` renders transparent; the WASM runner clears to `#000000` and draws only luminous instances |
| **Refresh rate** | **120 Hz** max (72 / 90 / 120 Hz selectable; 8.33 ms / 11.11 ms / 13.89 ms frame budgets) | Arcade worlds target **120 Hz** or **90 Hz**; 9-WASM p99 must stay ≤ 50% of the frame budget |
| **Brightness** | Up to **1050 nits** peak, 100% sRGB, ΔE < 3 | Night/day theme tokens and high-contrast overlays |
| **Electrochromic dimming** | **5-level** tinting, `0` Clear Passthrough → `5` Cinema Blackout | 0–5 dimmer in the remote, WASM stage LUT `[1, 0.9, 0.8, 0.7, 0.6, 0.5]`, five spatial modes |
| **Glasses co-processor** | **XREAL X1S**, ~**3 ms** motion-to-photon | Fixed 3 ms term in latency copy and HUDs |
| **Compute Puck** | Snapdragon Reality Elite, **48 TOPS** NPU, 12/16 GB RAM, 256/512 GB UFS 4.0, 265 g, active cooling | 9 WASM modules total only **~650 KB gzipped**, safe for offline precache |
| **Battery & power** | **4,455 mAh / 34.84 Wh**, **57W USB-C PD** | Battery estimator and remote quick controls |
| **Cameras & tracking** | 2 SLAM/hand cameras + 1 RGB camera with privacy LED; **26-joint** hand tracking | Benchmarks drive a moving 6DoF head and dual 26-joint hands; gesture shortcuts and overlays |
| **Input & audio** | Bare hands, Puck capacitive touchpad, 4-mic array, **Bose** open-ear spatial speakers, BT 5.3, Wi-Fi 6E, USB-C DP Alt Mode | Remote touchpad/keyboard simulation, shortcut overlay, spatial audio lab, LAN-only phone companion |
| **On-device voice** | **NeuTTS Mini 1** (~80 MB Q8_0 GGUF, ~**47 ms** TTFA CPU, 24 kHz PCM) | Voice console, voice studio lab, 60-second tour copy |
| **Voice matrix** | **22** built-in voices across **9** languages (10 protocol locales) | Enforced by `verify-site.mjs` and mirrored in `site/js/protocol-data.js` |
| **Protocol surface** | **24** commands, **5** spatial modes, schemaVersion **1.0.0** | Mirrored in `shared/protocol/aura_commands.json`, `site/assets/aura_commands.json`, `site/js/protocol-data.js`, palette, and docs explorer |
| **WASM compiler** | **Blood 0.0.25**, **`bxr.abi` v1** | 9 compiled `.wasm` worlds under `site/xr/` |

### 0.1 Five spatial modes (protocol verbatim)

| Mode ID | Label | Default dimming | Target refresh | Curvature |
| :--- | :--- | :---: | :---: | :---: |
| `command_center` | Command Center | 2 | 90 Hz | 24° |
| `imax_cinema` | IMAX Cinema | 5 | 90 Hz | 42° |
| `hyper_gaming` | Hyper Gaming | 4 | 120 Hz | 30° |
| `focus_pod` | Focus Pod | 3 | 90 Hz | 12° |
| `spatial_party` | Spatial Sandbox | 1 | 90 Hz | 18° |

### 0.2 24 spatial commands (protocol verbatim)

`open_app`, `close_app`, `focus_window`, `arrange_workspace`, `move_resize_window`, `pin_window`, `switch_mode`, `set_electrochromic_dimming`, `set_refresh_rate`, `set_display_brightness`, `media_control`, `audio_control`, `launch_blood_xr_world`, `mutate_xr_scene`, `gaming_profile`, `set_voice_persona`, `start_voice_clone`, `save_workspace_snapshot`, `load_workspace_snapshot`, `recenter_space`, `toggle_hand_rays`, `customize_theme`, `list_open_windows`, `capture_spatial_moment`.

---

## 1. Live GitHub Pages Architecture

### 1.1 Zero-build static multi-page site

The published site lives in `site/` and is served directly by GitHub Pages with **no bundler and no build output**. Every script is a native ES module loaded from `./js/`; `.nojekyll` disables Jekyll processing so underscore-prefixed and otherwise raw paths publish untouched.

| File / route | Role |
| :--- | :--- |
| `site/.nojekyll` | Empty Jekyll bypass marker; required by `verify-site.mjs` and the Lighthouse gate |
| `site/index.html` | Main showcase: spatial simulator, 5 modes, 24-tool voice console, 22-voice × 9-language matrix, hardware, OSS, interactive labs, architecture explorer |
| `site/arcade.html` | Playable 9-world Blood XR WASM arcade (`?world=<id>` deep links), live WASM runner, catalog, and benchmark charts |
| `site/docs.html` | Searchable/filterable documentation hub with copyable CLI commands, guide cards linked to GitHub `docs/*.md`, and embedded 24-command Architecture Explorer |
| `site/remote.html` | Mobile-first installable Compute Puck LAN Companion Remote with Demo Loopback mode, pairing/security explainer, and `bloodaura://` beam cheatsheet |
| `site/manifest.webmanifest` | PWA metadata, standalone display, icons, and shortcuts to `arcade.html`, `remote.html`, and `docs.html` |
| `site/sw.js` | Offline-first Service Worker with shell and WASM cache tiers |
| `site/robots.txt` | `User-agent: *`, `Allow: /`, canonical `Sitemap:` URL |
| `site/sitemap.xml` | Four canonical HTTPS URLs: `/`, `arcade.html`, `docs.html`, `remote.html` |
| `site/assets/og-card.svg` | Self-contained **1200 × 630** OpenGraph/Twitter card (`BLOOD AURA`, `Open-Source Android XR Spatial OS for XREAL Aura`, `70° FOV · 120Hz Micro-OLED`, `NeuTTS Mini 1 · 47ms Voice`, `9 Blood 0.0.25 WASM Worlds`, `MIT License`) |
| `site/assets/site-stats.json` | Deterministic repository stats snapshot generated by `tools/generate-site-manifest.mjs` |
| `site/assets/icon.svg` | Canonical brand mark; byte-identical to `assets/icon.svg` |
| `site/assets/aura_commands.json` | Exact bundled copy of `shared/protocol/aura_commands.json` |
| `site/xr/*.wasm` | Nine compiled Blood 0.0.25 `bxr.abi` v1 worlds (see §2.2) |
| `site/xr/host/` | Copied Blood XR host ES modules (do not hand-edit; generated by `tools/build-xr.mjs`) |
| `site/js/*.js` | Zero-dependency ES modules for simulator, arcade, runner, charts, labs hub, power-user overlays, PWA companion, and labs |
| `site/styles/*.css` | Token-driven stylesheets; `labs-hub.css` scopes Arcade/Docs/Remote/Labs/Palette/Tour/Shortcut/PWA shells |

All relative references stay inside `site/`: links and imports use `./…`, never root-absolute paths, so the site works both at `https://nearbycoder.github.io/blood-aura/` and under `npm run serve:site` (`http://localhost:4173`).

### 1.2 GitHub Actions Pages workflow (`.github/workflows/pages.yml`)

```text
push to main / workflow_dispatch
  └─ job: build (ubuntu-latest, Node.js 22)
       1. actions/checkout@v4
       2. actions/setup-node@v4 (node-version: "22")
       3. Best-effort Blood compiler install (continue-on-error: true)
       4. Best-effort WASM rebuild via tools/build-xr.mjs if `blood` is on PATH
          (otherwise use the checked-in prebuilt site/xr artifacts)
       5. npm run test:ci && node tools/verify-site.mjs
       6. actions/configure-pages@v5
       7. actions/upload-pages-artifact@v3 with path: "site"
  └─ job: deploy (needs: build, environment: github-pages)
       actions/deploy-pages@v4
```

Permissions are least-privilege (`contents: read`, `pages: write`, `id-token: write`); concurrency is grouped on `pages` with `cancel-in-progress: false`. Because the compiler step is best-effort, the published site never depends on a network binary install succeeding: prebuilt `site/xr/*.wasm` are committed and verified by the test suite.

### 1.3 End-to-end architecture

```mermaid
flowchart TD
  PUSH["git push to main / workflow_dispatch"] --> CI["GitHub Actions · pages.yml<br/>Node 22 · optional Blood 0.0.25 build-xr<br/>npm run test:ci && node tools/verify-site.mjs"]
  CI --> ART["upload-pages-artifact@v3<br/>path: site/ (zero-build ES modules + .nojekyll)"]
  ART --> PAGES["deploy-pages@v4<br/>https://nearbycoder.github.io/blood-aura/"]

  PAGES --> SHELL["Static shell pages<br/>index.html · arcade.html · docs.html · remote.html"]
  PAGES --> META["Discovery & PWA assets<br/>robots.txt · sitemap.xml · og-card.svg · manifest.webmanifest"]
  PAGES --> SW["sw.js Service Worker<br/>blood-aura-v1.0.0"]
  PAGES --> STATS["assets/site-stats.json<br/>generated by tools/generate-site-manifest.mjs"]

  SW --> SHELLC["Cache tier 1 · Shell Cache<br/>blood-aura-v1.0.0-shell<br/>Stale-While-Revalidate assets<br/>Network-First navigation"]
  SW --> WASMC["Cache tier 2 · WASM Cache<br/>blood-aura-v1.0.0-wasm<br/>Cache-First + background revalidate<br/>9 worlds precached offline"]

  SHELL --> ARCADE["arcade.html<br/>live-wasm-runner.js + bloodxr-arcade.js<br/>wasm-bench-charts.js"]
  SHELL --> LABSHUB["labs-hub.js<br/>18 lazy dynamic imports · 7 categories<br/>single active stage · destroy() on swap"]
  SHELL --> POWER["Power-user overlays<br/>command-palette.js (Cmd/Ctrl+K)<br/>onboarding-tour.js (60 s)<br/>keyboard-shortcuts-overlay.js (?)"]
  SHELL --> REMOTE["remote.html<br/>puck-companion-web.js"]
  SHELL --> DOCS["docs.html<br/>architecture-explorer.js + 24-command protocol"]

  WASMC --> WASM["site/xr/*.wasm<br/>9 Blood 0.0.25 binaries<br/>1,676,235 raw / 642,353 gzip bytes (642.4 KB)"]
  WASM --> ABI["bxr.abi v1 runtime<br/>bxr_boot · bxr_frame · bxr_mesh_info<br/>bxr_copy_mesh · bxr_copy_materials · bxr_free"]
  ABI --> RUNNER["BloodXrWasmSession<br/>WebAssembly.instantiate in browser<br/>projectBxrInstances → additive #000000 Canvas 2D"]

  ARCADE --> RUNNER
  ARCADE --> CHARTS["wasm-bench-charts.js<br/>p99 / mean / gzip / headroom"]
  ARCADE -. optional dynamic import .-> PALETTE["command-palette.js"]
  LABSHUB -. lazy import on select .-> RUNNER
  LABSHUB -. lazy import on select .-> LABMODULES["17 other lab modules<br/>watch party · audio · TrackIR · CRT · interpreter<br/>planner · plugins · desk · dev · templates<br/>travel · smarthome · fitness · optics · puck remote"]
  REMOTE -. LAN session .-> LAN["Compute Puck LAN endpoint<br/>6-digit 90 s PIN · RFC-1918 guard<br/>HMAC-SHA256 envelopes · zero cloud relay"]

  SHELLC -. offline fallback .-> SHELL
  WASMC -. offline replay .-> RUNNER
```

### 1.4 Discovery, social card & generated stats

- **OpenGraph card (`site/assets/og-card.svg`):** standalone SVG with a `0 0 1200 630` viewBox, obsidian `#04060b` gradient backdrop, no script, no external URLs/fonts/images, balanced XML. `index.html`, `arcade.html`, `docs.html`, and `remote.html` all point `og:image` / `twitter:image` at `https://nearbycoder.github.io/blood-aura/assets/og-card.svg`; each page carries its own canonical `og:url`.
- **`robots.txt`:** allows crawling and points at `https://nearbycoder.github.io/blood-aura/sitemap.xml`.
- **`sitemap.xml`:** exactly four `<url>` entries with valid `changefreq` and priorities: `/` (`weekly`, `1.0`), `arcade.html` (`weekly`, `0.8`), `docs.html` (`weekly`, `0.8`), `remote.html` (`weekly`, `0.7`).
- **`site/assets/site-stats.json`:** deterministic, pretty-printed JSON (`schemaVersion: "1.0.0"`) with sorted arrays and no timestamp by default. It records:
  - protocol: `project: "Blood Aura"`, `protocolVersion: "1.0.0"`, `commandsCount: 24`, `modesCount: 5`
  - WASM: `wasmWorldsCount: 9`, per-world `{ id, file, rawBytes, gzipBytes, sha256 }`, totals (`1,676,235` raw bytes / `631,549` gzip bytes at zlib level 9 in the checked-in snapshot)
  - repository metrics: Android module/Kotlin/C++ file counts, site JS module count/bytes, sorted docs list and count
  - canonical constants: `fovDeg: 70`, `resolutionPerEye: "1920x1200"`, `ppd: 32`, `maxRefreshHz: 120`, `peakNits: 1050`, `voicesCount: 22`, `languagesCount: 9`, `ttfaMedianMs: 47`

  > **Gzip convention:** `site-stats.json` and the Lighthouse gate use `zlib.gzipSync` **level 9** (`631,549` bytes ≈ 616.7 KiB). `tools/bench-all-xr.mjs` and `wasm-bench-charts.js` use default gzip level and decimal KB (`642,353` bytes = **642.4 KB**). Both are real measurements of the same 9 binaries; cite the matching convention when comparing numbers. Regenerate `site/assets/site-stats.json` whenever files under `site/js`, `docs`, or `site/xr` change, or `--check` fails.

---

## 2. Playable 9-World Blood XR WASM Arcade

### 2.1 Entrypoints and page wiring

- **`site/arcade.html`** mounts three independent widgets and orchestrates deep links:
  - `#live-wasm-stage` → `mountLiveWasmRunner(stageEl, { world, worldId, worlds: WORLD_IDS, urlParam: 'world' })` from `site/js/live-wasm-runner.js`
  - `#arcade-catalog-mount` → `mountBloodXrArcade(catalogEl, { world: initialWorld })` from `site/js/bloodxr-arcade.js`
  - `#bench-charts-mount` → `mountWasmBenchCharts(benchEl, { worlds, world, liveRunner, catalog })` from `site/js/wasm-bench-charts.js`
  - optional progressive-enhancement dynamic `import('./js/command-palette.js')` and `navigator.serviceWorker.register('./sw.js')`
- **URL contract:** `arcade.html?world=<id>` selects the initial world; the inline `WORLD_IDS` list is frozen in launch order. Unknown/missing values fall back to `blood-aura`. Direct links appear on all nine roster cards (`./arcade.html?world=<id>`) and update `aria-current`/`aria-pressed` on the active card.
- **World order (`WORLD_IDS`):** `blood-aura`, `aura-pulse`, `aura-cinema`, `aura-zen`, `aura-solar`, `aura-beats`, `aura-whiteboard`, `aura-tabletop`, `aura-cyberdeck`.
- **Safe hydration:** `BloodXrWasmSession` and the arcade catalog validate the Wasm header (`\0asm`, version `1`), and `mountLiveWasmRunner` fetches the selected `./xr/<id>.wasm` only when its stage mounts.

### 2.2 The 9 real compiled Blood 0.0.25 WASM binaries

Totals from `tools/bench-all-xr.mjs`: **9 binaries · 1,676,235 bytes raw · 642,353 bytes gzip (642.4 KB) · +0 WASM memory page growth**. Timings below are the verified baseline in `site/js/wasm-bench-charts.js` (`WASM_BENCHMARK_DATASET`, 500 measured frames after 120 warmup frames with a moving 6DoF head and dual 26-joint tracked hands). Per-world gzip KB values are decimal KB rounded to one decimal and sum to 642.3 KB through display rounding; the exact total is 642,353 bytes = 642.4 KB.

| World (id) | WASM file | Target | Mean (µs) | p99 (µs) | p99 budget (µs, ≤50%) | Gzip (KB) | Raw (bytes) | Page growth | Bench scenario |
| :--- | :--- | :---: | ---: | ---: | ---: | ---: | ---: | :---: | :--- |
| Blood Aura Stage (`blood-aura`) | `blood-aura.wasm` | **120 Hz** | 11.5 | 17.2 | 4,166.67 | 102.5 | 273,836 | **+0** | all 5 spatial modes |
| Aura Pulse (`aura-pulse`) | `aura-pulse.wasm` | **120 Hz** | 7.7 | 14.2 | 4,166.67 | 62.3 | 162,312 | **+0** | arcade round |
| Aura Cinema (`aura-cinema`) | `aura-cinema.wasm` | **90 Hz** | 16.1 | 24.5 | 5,555.56 | 98.1 | 263,301 | **+0** | all 4 cinema environs |
| Aura Zen (`aura-zen`) | `aura-zen.wasm` | **90 Hz** | 13.8 | 19.5 | 5,555.56 | 70.9 | 179,163 | **+0** | steady scene |
| Aura Solar (`aura-solar`) | `aura-solar.wasm` | **90 Hz** | 7.6 | 15.0 | 5,555.56 | 58.1 | 143,776 | **+0** | steady scene |
| Aura Beats (`aura-beats`) | `aura-beats.wasm` | **120 Hz** | 8.9 | 16.8 | 4,166.67 | 60.2 | 154,247 | **+0** | steady scene |
| Aura Whiteboard (`aura-whiteboard`) | `aura-whiteboard.wasm` | **120 Hz** | 7.2 | 11.5 | 4,166.67 | 59.6 | 153,629 | **+0** | steady scene |
| Aura Tabletop (`aura-tabletop`) | `aura-tabletop.wasm` | **90 Hz** | 6.5 | 9.4 | 5,555.56 | 61.4 | 156,425 | **+0** | steady scene |
| Aura Cyber Deck (`aura-cyberdeck`) | `aura-cyberdeck.wasm` | **120 Hz** | 11.4 | 16.6 | 4,166.67 | 69.2 | 189,546 | **+0** | steady scene |
| **Fleet total** | **9 files** | **5 × 120 Hz · 4 × 90 Hz** | — | — | — | **642.3 (exact 642.4)** | **1,676,235** | **+0** | 9/9 PASS |

Frame budgets are `8,333.33 µs` at 120 Hz and `11,111.11 µs` at 90 Hz. `tools/bench-all-xr.mjs` gates p99 at ≤50% of the target budget and requires zero memory growth after warmup; the CI benchmark test samples 120 frames and checks all nine binaries. Every binary is a real Blood 0.0.25 output with a valid `\0asm` + version 1 header and a SHA-256 recorded in `site/assets/site-stats.json`.

### 2.3 How `BloodXrWasmSession` boots real browser WebAssembly

`site/js/live-wasm-runner.js` contains no top-level DOM access, so `BloodXrWasmSession`, `projectBxrInstances`, and the world catalog import cleanly in Node tests and browsers. The class implements the host side of **`bxr.abi` v1** directly — no imports from `site/xr/host` are required:

1. **Fetch & validate:** `mountLiveWasmRunner` fetches `./xr/<world>.wasm`, then `BloodXrWasmSession.loadFromBytes(bytes, { mode: 'ar', blend: 'additive', device: 'android_xr', targetHz })` instantiates the module with `WebAssembly.instantiate` (or `new WebAssembly.Instance` for a precompiled `WebAssembly.Module`).
2. **Required exports:** `bxr_boot`, `bxr_frame`, `bxr_mesh_info`, `bxr_copy_mesh`, `bxr_copy_materials`, `bxr_free`, `blood_alloc`, `blood_free`, and `memory`. Missing any export fails with a clear `BloodXrWasmSession: …` error.
3. **Boot contract:** allocates the 16-word config block and calls `bxr_boot(cfgPtr, 16)`. The returned words provide ABI version, `wants`, `targetHz`, `maxInstances`, `maxDraws`, and `maxEvents`. The host rejects any ABI version ≠ **1**, rejects invalid instance/draw counts, and verifies the module's wants/refresh target.
4. **ABI buffers:** allocates fixed blocks through `blood_alloc`: 1024-word frame input (`IN_TIME`, `IN_DT`, `IN_VIEW_COUNT`, `IN_MODE`, `IN_DEVICE`, `IN_REFRESH_HZ`, `IN_BLEND`, `IN_BEAT`, head pose, two eye views, pointer records, and desktop input), 32-word output (`OUT_DRAWS`, `OUT_INSTANCES`, `OUT_EVENTS`, mesh/material revisions, counts, triangles, pointed entity), mesh headers, material table, draw table, and instance array.
5. **Boot frame & scene extraction:** runs one boot frame, reads `bxr_mesh_info` / `bxr_copy_mesh` / `bxr_copy_materials`, parses vertices/indices into typed arrays (sampling unique triangle edges for wireframe rendering), and caches bounds, center, and radius per mesh.
6. **Per-frame execution:** every animation frame calls `bxr_frame` with real elapsed time (`performance.now()`), `mode: MODE_AR`, `blend: BLEND_ADDITIVE`, and `device: DEVICE_ANDROID_XR`. The host records exact elapsed microseconds (`lastFrameUs`, `maxFrameUs`, `meanFrameUs`), counts draws/instances/events/triangles, tracks `memory.buffer.byteLength / 65536` as pages, and computes `memoryGrowthPages` relative to the post-boot baseline (`zeroMemoryGrowth`).
7. **Disposal:** `dispose()` calls `bxr_free` on host allocations, drops references, and marks the session disposed; the mounted runner calls it on world swap and on `destroy()`. All listeners, RAF handles, ResizeObservers, and timers registered by `mountLiveWasmRunner` are torn down by `destroy()`.

### 2.4 Additive `#000000` holographic projection

Blood XR scenes are not rasterized by a GPU in the browser. `BloodXrWasmSession` parses the ABI's draw records and instance records (position, color, rotation, scale, parameter) and hands them to **`projectBxrInstances(instances, camera)`**:

- Camera sits at the origin looking down **−Z**, with `yaw`/`pitch` orbit, optional translation, near plane, and default **70° FOV** matching XREAL Aura; default aspect is 16:10.
- Each instance is projected to screen space, depth-sorted farthest-first for additive painter's order, and tagged with `visible` bounds, radius, color, and world position.
- `mountLiveWasmRunner` clears the Canvas 2D stage to **`#000000`** and draws luminous wireframe edges, prism faces, and glow with additive `lighter` compositing. There are no opaque backdrops or drop shadows; pure black over optical see-through adds zero light and reads as transparent air.
- Additive materials (`MATF_ADDITIVE` or shade `2`) and `MODE_AR`/`BLEND_ADDITIVE` configs receive additive rendering; the electrochromic dimming slider applies the dimming LUT `[1, 0.9, 0.8, 0.7, 0.6, 0.5]` for levels 0–5.
- **Controls & HUD:** drag to orbit, click to interact/pointer-press, scroll to zoom, `Space` to pause, `W` to toggle wireframe; HUD exposes FPS, frame µs, draws/instances, mesh/material counts, memory pages and growth, and world refresh target. The stage reports loading/error overlays with explicit messages and an accessible `role="alert"` error region.
- **Sharing state:** the mount returns `{ loadWorld, setPlaying, resetCamera, getTelemetry, destroy, … }`; `arcade.html` passes the live runner and catalog into `mountWasmBenchCharts` so benchmark rows can focus/select the matching 3D world.

> **WebXR note:** the arcade is intentionally playable on any browser without a headset: the real Blood WASM runs through `bxr.abi` v1 and is projected into a 70° additive Canvas 2D stage. `site/xr/host/` continues to provide the WebXR/WebGL2 host for immersive-capable browsers; the arcade page adds a zero-dependency playable surface that works on GitHub Pages and in Node tests.

### 2.5 Benchmark charts (`wasm-bench-charts.js`)

- `WASM_BENCHMARK_DATASET` freezes the exact 9-world metrics above plus frame budgets, `workload: "moving 6DoF head + dual 26-joint tracked hands"`, and `engine: "Blood XR 0.0.25"`.
- `BENCH_METRICS`: **p99 frame time**, **mean frame time**, **gzip footprint**, **120Hz headroom**. `BENCH_FILTERS`: **All 9**, **120Hz**, **90Hz**.
- Pure builders emit accessible SVG bar charts (`buildFrameTimeBarSvg`) and raw-vs-gzip size comparison (`buildSizeComparisonSvg`), plus a budget-headroom table (`buildBudgetHeadroomTable`) where every row shows p99 as a share of its target budget and all nine worlds sit under 0.3% of budget.
- `runLiveTimingProbe` re-times worlds with an injectable monotonic clock (falling back to deterministic synthetic timings when the clock does not advance) so a visitor can run a live probe from the page.

---

## 3. 18-Lab Interactive Showcase Hub & Power-User Navigation

### 3.1 Labs Hub contract (`site/js/labs-hub.js`)

`mountLabsHub(containerEl, options)` renders an obsidian-glass showcase shell with:

- **7 categories** (`LAB_CATEGORIES`): `XR Worlds`, `Audio & Cinema`, `Gaming`, `Voice & AI`, `Productivity`, `Ecosystem`, `Hardware`, plus the `all` filter (`LAB_CATEGORY_ALL`).
- Category pills, instant free-text search (`filterLabs(catalog, { category, query })`), a left lab rail, and a single right-hand stage.
- **No static lab imports:** every lab module is resolved at selection time via an injectable `loader` (default `(spec) => import(spec)`). The module cache is per hub instance, and only the selected module is loaded.
- **Deep linking:** `#lab=<id>` selects a lab on mount and on `hashchange`; selection writes `#lab=<id>` via `history.replaceState` (fallback `location.hash`). Invalid ids fall back safely to `initialLabId` or the first visible lab (`autoSelect` default true).
- **Keyboard rail:** `ArrowLeft` / `ArrowRight` cycle visible labs when focus is not in a typing target; filters are ignored/modifier-guarded.
- **Returned controller:** `{ selectLab(id), setCategory(category), setQuery(query), getActiveLab(), getState(), destroy() }`. State reports `{ category, query, activeLabId, activeLab, status, error, visibleLabIds, loadedIds, labCount, destroyed }` with status `idle | loading | ready | error`.

#### Zero-leak lifecycle (`destroy()` on every swap)

```text
selectLab(next):
  1. token = ++mountToken
  2. teardownActive():
       - calls activeController.destroy() (guarded try/catch so a broken lab
         can never block the next one)
       - clears the stable stage host
  3. renders loading skeleton (shimmer) for the next lab
  4. awaits loader(entry.modulePath)
  5. if destroyed || token !== mountToken → discard result (and destroy any
     late controller returned by a stale async mount)
  6. stage.innerHTML = ''; result = mountFn(stage, { lab, hub, ... })
  7. if promise, await it; re-check token; store controller in activeController
  8. errors render a stage error + rail badge with a Retry action

destroy():
  - sets destroyed, invalidates mountToken and activePromise
  - calls teardownActive() (active lab destroy + stage clear)
  - runs all stored event disposer functions (search input, root keys,
    window hashchange, stage controls)
  - clears rail/pill maps, removes root DOM, resets state; idempotent
```

Every mounted lab controller returned by a `mount*` export in `LAB_CATALOG` is expected to expose its own `destroy()` (stopping RAF/timers/listeners and clearing its DOM); the hub invokes it on tab swap and on hub `destroy()`. Async race protection guarantees a slow earlier lab can never mount over a newer selection.

### 3.2 All 18 lazy-mounted interactive labs (Waves 4–10)

| # | Lab ID | Category | Module (relative to `site/js/`) | Mount export | Description |
| ---: | :--- | :--- | :--- | :--- | :--- |
| 1 | `bloodxr-arcade` | XR Worlds | `bloodxr-arcade.js` | `mountBloodXrArcade` | Playable WebXR micro-arcade with live WASM probes, world filtering and 120Hz pointer input. |
| 2 | `live-wasm-runner` | XR Worlds | `live-wasm-runner.js` | `mountLiveWasmRunner` | Edit, compile and execute Blood WASM sandboxes live with fuel metering and instant output. |
| 3 | `wasm-bench-charts` | XR Worlds | `wasm-bench-charts.js` | `mountWasmBenchCharts` | Benchmark Blood WASM kernels with frame-time, FPS and memory charts rendered in real time. |
| 4 | `watch-party` | Audio & Cinema | `watch-party-demo.js` | `mountWatchPartyDemo` | Frame-synced co-watching with reactive emoji bursts, host controls and playback drift repair. |
| 5 | `audio-visualizer` | Audio & Cinema | `audio-visualizer.js` | `mountAudioVisualizer` | Inspect spatial audio buses with live FFT spectra, EQ curves and a 3D sound-field stage. |
| 6 | `trackir-cockpit` | Gaming | `trackir-cockpit-demo.js` | `mountTrackIrCockpitDemo` | 6DoF head-tracked flight cockpit with deadzones, smoothing filters and a live instrument HUD. |
| 7 | `retro-crt` | Gaming | `retro-crt-demo.js` | `mountRetroCrtDemo` | Tune CRT scanlines, aperture grille, bloom and curvature while playing retro arcade systems. |
| 8 | `interpreter` | Voice & AI | `interpreter-demo.js` | `mountInterpreterDemo` | On-device voice-to-voice translation with a latency waterfall, barge-in and language routing. |
| 9 | `agent-planner` | Voice & AI | `agent-planner-demo.js` | `mountAgentPlannerDemo` | Plan multi-step voice agent workflows with dry-run previews, risk gates, rollback and undo. |
| 10 | `plugin-marketplace` | Voice & AI | `plugin-marketplace.js` | `mountPluginMarketplace` | Browse, review and install sandboxed Blood Aura skills and plugins with permission prompts. |
| 11 | `multimonitor-desk` | Productivity | `multimonitor-desk-demo.js` | `mountMultiMonitorDeskDemo` | Arrange five floating remote displays with layout presets, focus routing and SSH terminals. |
| 12 | `dev-cockpit` | Productivity | `dev-cockpit-demo.js` | `mountDevCockpitDemo` | Diffs, terminals, GitHub cards and build telemetry float around you in a 6DoF developer cockpit. |
| 13 | `template-gallery` | Productivity | `template-gallery.js` | `mountTemplateGallery` | Preview launch-ready spatial workspace templates and scaffold a layout with one tap. |
| 14 | `travel-mode` | Ecosystem | `travel-mode-demo.js` | `mountTravelModeDemo` | Damp in-flight turbulence with 3DoF stabilization and ambient-lux OLED auto-dimming. |
| 15 | `smarthome-calibration` | Ecosystem | `smarthome-calibration-demo.js` | `mountSmartHomeCalibrationDemo` | Calibrate lights, locks and scenes with spatial anchors, gestures and room-aware controls. |
| 16 | `fitness-lifestyle` | Ecosystem | `fitness-lifestyle-demo.js` | `mountFitnessLifestyleDemo` | Spatial workout coaching, recipe guidance and weather-transit glances for everyday wear. |
| 17 | `optics-accessibility` | Hardware | `optics-accessibility-lab.js` | `mountOpticsAccessibilityLab` | Run optical calibration, lux dimming and accessible HUD contrast checks on Aura hardware. |
| 18 | `puck-companion` | Hardware | `puck-companion-web.js` | `mountPuckCompanionWeb` | Monitor Compute Puck battery, thermals and PD budgets from a companion control surface. |

### 3.3 Spatial Spotlight Command Palette (`site/js/command-palette.js`)

- **Open:** `Cmd+K` (macOS) or `Ctrl+K` (Windows/Linux), or `/` when focus is not in a typing target. **Close:** `Esc`, backdrop click, or after executing an item.
- **Catalog:** `buildDefaultPaletteItems()` returns **68 fresh items** across exactly **5 ordered groups**:
  - `Spatial Modes` — 5
  - `Blood XR 9 Worlds` — 9
  - `Voice Commands` — 24 protocol commands with runnable examples
  - `Interactive Labs` — 20 curated lab/workspace jump entries
  - `Pages & Docs` — 10 destinations (simulator, arcade, remote, docs, GitHub, protocol JSON, issues, Blood XR, hardware, voice)
- **Search & ranking:** case/diacritic/whitespace-normalized fuzzy recall over title, subtitle, keywords, ids and hrefs; exact > prefix > word-boundary acronyms (`IMAX`, `TrackIR`) > subsequence matches, plus a recency boost. Empty query defaults to 12 items with recent actions first; recents are capped at **6** and persisted under `blood-aura:command-palette:recent` with guarded `localStorage`.
- **Accessibility:** rendered as an ARIA dialog with combobox/listbox semantics, `aria-activedescendant`, grouped options with counts, and focus restoration.
- **Action dispatch:** types include `mode`, `world`, `voice`, `lab`, `simulator`, `page`, `link`; the default handlers click simulator mode buttons, submit voice commands into the live console, navigate pages/worlds, or open external links with `noopener,noreferrer`. Host pages can override behavior with `onAction`, `onMode`, `onWorld`, `onVoiceCommand`, `onLab`, `onNavigate`.
- **Controller:** `{ open, close, toggle, isOpen, setQuery, selectIndex, executeActive, getState, destroy, element, input, list }`. `arcade.html` imports it lazily as progressive enhancement.
- **Related labs Hub navigation:** palette `Interactive Labs` links jump to `index.html?tab=<lab>#labs` / `#gestures` / `#architecture` / `#voice-studio` / `#compare`; the Labs Hub itself is the 18-module lazy-mounted experience described in §3.1.

### 3.4 60-Second Guided Tour (`site/js/onboarding-tour.js`)

A zero-dependency overlay with a spotlight ring, step card, theme-aware styling, first-run persistence (`TOUR_STORAGE_KEY = 'blood-aura-tour-completed'`), and `TOUR_TOTAL_SECONDS = 60` across **seven ordered steps** (durations sum to exactly 60 s):

| Step | Title | Target | Duration | Metric |
| ---: | :--- | :--- | ---: | :--- |
| 1 | XREAL Aura Optics & 70° FOV | `#playground` | 8 s | `70° FOV · 1920×1200 ×2` |
| 2 | IMAX 200" Private Cinema | `#sim-shell` | 9 s | `200" screen · dim 5/5` |
| 3 | 120Hz Hyper Gaming Cockpit | `#gaming-hud` | 9 s | `120 Hz · 3 ms X1S` |
| 4 | NeuTTS Mini 1 On-Device Voice | `#voice-console` | 8 s | `47 ms TTFA · 22 voices` |
| 5 | Additive Optics & Electrochromic Dimming | `#optics-demo` | 9 s | `#000000 transparent · dim 0–5` |
| 6 | 9 Compiled Blood 0.0.25 WASM Worlds | `#blood-xr` | 9 s | 9 worlds / 642.4 KB |
| 7 | 18 Interactive Spatial Labs & Open Source MIT | `#open-source` | 8 s | 18 labs · MIT |

- Each step carries a `demoAction` that can drive the simulator/voice console (e.g. “Switch to IMAX Cinema and dim lenses to 5”), plus final-step CTA links to Arcade, Remote, and Docs.
- **Controller:** `createTourController(steps, options)` is pure and SSR-safe: `start`, `next`, `prev`, `goTo`, `skip`, `reset`, `toggleAutoPlay`, `destroy`, `getState`. `mountOnboardingTour(options)` returns `{ start, next, prev, goTo, stop, getState, destroy }`, handles `ArrowLeft`/`ArrowRight`/`Escape`, respects reduced motion, scrolls out-of-view targets into view, falls back to a centered modal card when a target is missing or zero-sized, and announces changes through an ARIA live region.
- **First run:** `autoStart` just reveals the tour; persistence is guarded so unavailable/throwing storage never breaks the page, and `respectCompleted` prevents replay unless explicitly requested.

### 3.5 `?` Shortcuts Cheat Sheet & Live Input Visualizer (`site/js/keyboard-shortcuts-overlay.js`)

- **Toggle:** press `?` outside editable fields; `Esc` or backdrop click closes; the filter field's `Esc` closes while ignoring shortcut hotkeys.
- **Catalogue:** **20 spatial shortcuts** in **5 frozen categories**:
  1. Navigation & Search (`Cmd/Ctrl+K`, `?`, `Esc`, `1–5` modes)
  2. Spatial Workspace (`R`, `0–5` dimming, `F`, `P`, `M`)
  3. Voice & NeuTTS (`V` / `Space`, browser audio, voice studio jump)
  4. 26-Joint Bare-Hand Gestures (pinch, two-hand scale/curve, palm radial, wrist flick, gaze+pinch)
  5. Gamepad & Watch Crown (`LB`, `RB`, `Guide+D-Pad`, watch crown detent)
- **Platform-aware keycaps:** toggle between **macOS** (`⌘`) and **Windows & Linux** (`Ctrl`); `formatKeyCombo` / `displayShortcutCombo` adapt labels.
- **Search:** `filterShortcuts` performs case-insensitive multi-token AND matching against labels, combos, keys, descriptions and group titles.
- **Live tester:** recent keyboard events render telemetry and highlight matching rows; gamepad/watch chips (`LB`, `RB`, `Guide+DPad`, `WatchCrown`) trigger `matchShortcutsByPadInput` highlighting.
- **Controller:** `mountShortcutsOverlay({ document, container, groups, platform, filter, initialOpen, open, onOpen, onClose, onInput })` returns `{ open, close, toggle, isOpen, setFilter, setPlatform, getState, destroy, triggerGamepadInput }`; editing focus guards keep shortcuts from firing while typing; injected styles are removed on `destroy()` unless pre-existing.

---

## 4. Offline-First PWA & Compute Puck LAN Companion Remote

### 4.1 Web App Manifest (`site/manifest.webmanifest`)

| Field | Value |
| :--- | :--- |
| `name` | `Blood Aura — Android XR Spatial OS` |
| `short_name` | `Blood Aura` |
| `start_url` / `scope` | `./index.html` / `./` |
| `display` | `standalone` |
| `background_color` / `theme_color` | `#04060b` / `#dc2626` |
| `orientation` | `any` |
| `categories` | `["productivity", "games", "entertainment", "utilities"]` |
| Icons | `./assets/icon.svg` (`image/svg+xml`, `sizes: any`) with `purpose: any` and `purpose: maskable` |
| Shortcuts | **Playable 9-World XR Arcade** → `./arcade.html`; **Compute Puck LAN Remote** → `./remote.html`; **Architecture Docs** → `./docs.html` |

`arcade.html`, `docs.html`, and `remote.html` link the manifest (`rel="manifest" href="./manifest.webmanifest"`), and `arcade.html` / `remote.html` register `./sw.js` with scope `./`; `remote.html` adds mobile install metadata (`mobile-web-app-capable`, `apple-mobile-web-app-capable`, `black-translucent` status bar, `Aura Remote` title, `viewport-fit=cover`, safe-area padding). The Service Worker scope is origin-wide once registered, so returning to `index.html` is also covered offline; add the same manifest link and registration to `index.html` if wiring PWA installability directly from the landing page.

### 4.2 Service Worker cache tiers (`site/sw.js`)

`sw.js` is zero-dependency and safe to evaluate in Node with mocked `globals` (`self.__BLOOD_AURA_SW__` export for tests).

```text
CACHE_VERSION = 'blood-aura-v1.0.0'
SHELL_CACHE   = 'blood-aura-v1.0.0-shell'
WASM_CACHE    = 'blood-aura-v1.0.0-wasm'
```

**Install precache (25 URLs at install time):**

- **Shell tier (16 URLs):** `./`, `index.html`, `arcade.html`, `docs.html`, `remote.html`, `manifest.webmanifest`, `assets/icon.svg`, `assets/aura_commands.json`, `styles/tokens.css`, `styles/base.css`, `styles/site.css`, `js/protocol-data.js`, `js/voice-parser.js`, `js/world.js`, `js/renderer.js`, `js/site.js`.
- **WASM tier (9 URLs):** `./xr/blood-aura.wasm`, `./xr/aura-pulse.wasm`, `./xr/aura-cinema.wasm`, `./xr/aura-zen.wasm`, `./xr/aura-solar.wasm`, `./xr/aura-beats.wasm`, `./xr/aura-whiteboard.wasm`, `./xr/aura-tabletop.wasm`, `./xr/aura-cyberdeck.wasm`.

| Tier / request class | Strategy | Behavior |
| :--- | :--- | :--- |
| **WASM** (`/\.wasm(?:$|[?#])/i`, same-origin) | **Cache-First + background revalidate** | Serves cached binary immediately and revalidates in background with `fetch(request, { cache: 'no-cache' })`, updating cache when fresh; on miss fetches and caches; falls back to shell cache or a 503 text response when fully offline. |
| **Navigation** (`request.mode === 'navigate'`) | **Network-First** | Tries network, caches any `ok` response in the shell cache via `event.waitUntil`; on failure checks exact cache match (`ignoreSearch: true`), then `./index.html`, then `/`, then 503 `Offline`. |
| **Static assets** (css, js, mjs, svg, json, png/jpg/webp/gif, fonts, ico, txt, md; also `/` root) | **Stale-While-Revalidate** | Returns cached copy immediately and refreshes in background; on miss fetches, caches `ok` responses, or returns 503. |
| **Cross-origin requests** | Pass-through | Not intercepted or cached (no third-party runtime dependency caching). |
| **Non-GET requests** | Pass-through | Ignored by `handleFetch`. |

- **Activate:** keeps only `SHELL_CACHE` and `WASM_CACHE`, deletes older `blood-aura-*` caches, and calls `clients.claim()`.
- **Install:** precaches both tiers then `skipWaiting()`, so a new SW takes control immediately.
- **Messages:** `SKIP_WAITING`, `PRECACHE_ALL_WASMS` (re-fetches all 9 with `cache: 'reload'` and reports per-URL `{ ok }`), and `GET_CACHE_STATUS` (returns version, cache names, per-cache key counts, WASM URLs, precache URL list).
- **Offline acceptance:** all four HTML entrypoints work offline, all 9 worlds (`642.4 KB` gzip / `1,676,235` raw bytes) are already cached after install, and navigation to any page falls back to cached HTML or `index.html`.

### 4.3 Compute Puck LAN Companion Remote (`remote.html` + `puck-companion-web.js`)

`remote.html` is a **mobile-first, 520 px-max installable PWA** with safe-area padding, sticky compact header, connection badge (default **Demo Loopback**, switches to **LAN Paired**), back links to Home/Arcade/Docs, a `#puck-remote-mount` host, a LAN security explainer, a QR/deep-link beam cheatsheet, and a toast region. It imports:

```js
import { mountPuckCompanionWeb } from './js/puck-companion-web.js';

mountPuckCompanionWeb(mountEl, {
  demoLoopback: true,
  page: 'remote',
  onConnectionChange: (state) => setConnection(state), // 'lan' | 'demo'
  onBeam: (uri) => showToast(`Beam → ${uri}`),
});
// exposed as window.__puckRemoteHandle for debugging / integration
```

#### Pairing & security model

The companion has no accounts, cloud relay, or broker. Phone and Compute Puck speak directly over local Wi-Fi. The native Android XR endpoint enforces the full security model; the browser module mirrors the same host/PIN validation, state machine, canonical wire envelopes, and an offline simulator.

| Control | Implementation |
| :--- | :--- |
| **Pairing PIN** | **6-digit numeric PIN** (`PAIRING_PIN_LENGTH = 6`, validated as exactly 6 ASCII digits `0`–`9` with no whitespace/Unicode). On the puck/security model the PIN is shown on the Aura display, expires after **90 seconds**, and attempts are rate-limited; the web simulator clears the PIN from session state after pairing completes. |
| **LAN-only guard** | `validateLanHost(host)` accepts only **RFC-1918 private IPv4** — `10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16` — plus loopback (`127.0.0.1`, `localhost`) and mDNS `.local` hostnames (e.g. `aura.local`). It rejects public IPs, `0.0.0.0`, schemes, ports, credentials, paths, query/fragments, IPv6, leading-zero octets, and path traversal/URL-encoded traversal. |
| **Signed envelopes** | Native `LanRemoteControlProtocol.kt` wraps every command in an **HMAC-SHA256 authenticated envelope** with a per-session key derived during pairing, monotonic `seq`, and `timestampMs` for replay protection. The web module models the exact canonical wire JSON — key order `type, sessionId, seq, timestampMs, payload` — and ships the six message types: `trackpad_delta`, `keyboard_text`, `execute_aura_command`, `beam_url`, `quick_control`, `ping`. Quick controls cover five dimensions: `dimming`, `volume`, `refresh_rate`, `mode`, `voice`. |
| **Zero cloud relay** | No telemetry, no accounts, no cloud broker; GitHub Pages runs only the offline **Demo Loopback** simulation, which emits the same canonical envelopes through an in-memory loopback transport with session id `demo-loopback` and host `localhost`. |
| **Beam URL safety** | `validateBeamUrl` allows only `http://`, `https://`, and `bloodaura://` with a non-empty host, blocking `javascript:`, `data:`, `file:`, and other schemes. `remote.html` shows copyable `bloodaura://mode/imax` and `bloodaura://world/aura-solar` deep links; `validateBeamUrl` also enforces the 2048-char limit. |

#### Session state machine & controls (`puck-companion-web.js`)

```text
DISCONNECTED ──beginPairing(host, pin)──▶ PAIRING ──completePairingLan()──▶ PAIRED_LAN
      │                                      │
      │                                      └──pairDemo()──────────────▶ PAIRED_DEMO
      └──────────────── disconnect() ◀───────┴─────────────────────────────┘
```

- **States (`SESSION_STATES`):** `DISCONNECTED`, `PAIRING`, `PAIRED_DEMO`, `PAIRED_LAN`.
- **Validation errors:** `invalid_host`, `invalid_pin`, `not_pairing` are returned as `{ ok: false, error }` without mutating state.
- **Exposed pure helpers:** `validateLanHost`, `validatePairingPin`, `validateBeamUrl`, `buildRemoteEnvelope`, `canonicalizeRemotePayload`, `createCompanionSessionController`, `clampTrackpadDelta`, `stepTrackpadInertia`, `createInertiaState`, `buildPuckCompanionMarkup`, `drawPuckTouchpad`, `ensurePuckCompanionStyles`, `mountPuckCompanionWeb`.
- **Bounds:** quick dimming `0–5` (default `2`), Bose volume `0–100` (default `70`), refresh rate `72 | 90 | 120` Hz (default `90`), text payload up to `4096` chars, command JSON up to `16384` chars, beam URL up to `2048` chars, trackpad delta/scroll limits `512` per axis, packet log keeps the latest `40` envelopes.
- **Touchpad & input simulation:** trackpad deltas with inertia (`τ = 180 ms`, start speed 90, max velocity 4000), taps (`tap`, `double_tap`, `long_press`, `right_click`, `two_finger_tap`; double-tap window 320 ms, long-press 500 ms, tap move threshold 10), keyboard text with modifiers (`shift`, `ctrl`, `alt`, `meta`, `fn`) and key codes up to `0xffff`.
- **Controls surfaced in the UI:** 5 spatial mode pills, dimming 0–5, Bose volume, refresh 72/90/120 Hz, voice orb, beam-URL input, virtual touchpad canvas, packet log with live JSON envelope inspector, pair-LAN form (host + 6-digit PIN), **⚡ Demo Loopback Mode**, Disconnect, and mobile install/offline handling via the registered Service Worker.
- **Offline behavior on Pages:** `demoLoopback: true` is passed by `remote.html`, so the page is fully interactive on GitHub Pages with zero remote transport calls; entering an RFC-1918 host and 6-digit PIN exercises the LAN pairing path visually and emits `lan-…` session envelopes through the simulated transport until a real Android transport is attached.

---

## 5. Automated Static Quality & Budget Gates

All four gates are zero-dependency Node scripts (Node ≥ 20) and are safe to run locally, in CI, and in tests.

| Tool | Command | What it enforces | Exit / output |
| :--- | :--- | :--- | :--- |
| **`tools/verify-site.mjs`** | `node tools/verify-site.mjs` | Static site integrity and protocol parity | Exit 0 only when every check passes; prints per-check ✓/✗ and summary |
| **`tools/generate-site-manifest.mjs`** | `node tools/generate-site-manifest.mjs [--check]` | Deterministic `site/assets/site-stats.json` snapshot | `--check` exits 1 on drift; `--json` prints parseable stats; `--out <path>` writes elsewhere; `--include-timestamp` adds `generatedAt` (off by default) |
| **`tools/lighthouse-budget.mjs`** | `node tools/lighthouse-budget.mjs [--strict] [--json]` | Static Lighthouse-style performance, accessibility, best-practices and secret budgets | Exit 0 = pass; 1 = budget failure (or warnings with `--strict`); 2 = invalid args; score 0–100 |
| **`tools/bench-all-xr.mjs`** | `node tools/bench-all-xr.mjs [--json] [--frames N]` | 9-World WASM benchmark, frame-time budget, leak regression gate, size digest | Exit 0 only if all 9 pass; Markdown table by default, JSON with `--json`; `--frames` integer ≥ 5 (default 500, warmup 120) |

### 5.1 `tools/verify-site.mjs`

`verifySite()` (also exported for tests, with `REQUIRED_FILES`, `REQUIRED_IDS`, `KEY_MARKERS`, `REQUIRED_WORLDS`) checks:

1. **Required files:** `index.html`, `.nojekyll` (must be empty), `assets/icon.svg`, `assets/aura_commands.json`, `styles/tokens.css`, `styles/base.css`, `styles/site.css`, `styles/simulator.css`, `js/protocol-data.js`, `js/world.js`, `js/voice-parser.js`, `js/renderer.js`, `js/simulator.js`, `js/voice-console.js`, `js/site.js`; brand icon parity with root `assets/icon.svg`.
2. **Protocol bundle:** `site/assets/aura_commands.json` must be an exact serialized copy of `shared/protocol/aura_commands.json`; project `Blood Aura`, schemaVersion `1.0.0`, **24 unique commands**, **5 spatial modes**.
3. **Client mirror (`site/js/protocol-data.js`):** all 5 modes match id/label/defaultDimming/targetRefreshHz/curvatureDeg; all 24 command names and categories match protocol order; the `customize_theme` preset enum has 5 themes and each theme is implemented; **22 unique built-in voices**, **9 languages**, all 10 locales covered and mapped; all **7** legacy Blood XR worlds wired to apps; ≥16 unique spawnable apps; ≥4 demo voice prompts.
4. **HTML integrity:** unique ids, all required simulator/voice/nav DOM hooks, in-page anchor resolution, local href/src resolution on disk, favicon/brand image usage, every DOM id requested by any client script exists in `index.html`, all spec/protocol content markers (including `70° FOV`, `1920×1200`, `1050 nits`, `120 Hz`, `X1S`, `48 TOPS`, `4,455 mAh`, `26-joint`, `Bose`, `USB-C DP Alt Mode`, `NeuTTS Mini 1`, `47 ms`, `24 spatial tools`, `OpenAI Subscription`, `Blood XR`, `5-level electrochromic`, `22 built-in`, `9 languages`, `5–8 seconds`, `MIT`, `blood-aura.wasm`, `additive`), and valid JSON-LD `SoftwareApplication`.
5. **CSS and JS** checks cover nonempty stylesheets, local `url()` references and relative imports. One Node process parses each file in `site/js/` as a separate ES module without linking or executing it. The verifier parses `sw.js` as a classic script to match how the site registers it.
6. **Protocol coverage & handshake:** all 24 commands appear in `protocol-data.js`, implemented as `_cmd_<name>` in `world.js`, and referenced by `voice-parser.js`; all 5 modes wired in data/world/HTML; `./xr/blood-aura.wasm` referenced; worker probes `immersive-vr`, calls `WebAssembly.validate`, and uses browser `speechSynthesis` for optional audio preview.

Current checked-in run reports **62 checks passed** (`24 commands · 5 modes · 22 voices · 9 languages · 7/7 Blood XR worlds`).

### 5.2 `tools/generate-site-manifest.mjs`

- **Exports:** `REPO_ROOT`, `DEFAULT_OUT_PATH` (`site/assets/site-stats.json`), `SCHEMA_VERSION`, `CANONICAL_CONSTANTS`, `collectSiteStats({ root, includeTimestamp })`, `writeSiteStats({ root, outPath, includeTimestamp })`, `checkSiteStats({ root, outPath })`, `serializeSiteStats(stats)`.
- **Collection:** reads `shared/protocol/aura_commands.json` (command/mode counts, protocol version); scans/sorts `site/xr/*.wasm` computing raw bytes, **zlib level-9 gzip bytes**, and SHA-256; walks Android modules/Kotlin/C++ file counts (ignoring `.git`, `.gradle`, `.kotlin`, `build`, `node_modules`); counts/measures `site/js/*.js`; lists sorted `docs/*.md`; attaches canonical hardware/voice constants (`fovDeg 70`, `resolutionPerEye "1920x1200"`, `ppd 32`, `maxRefreshHz 120`, `peakNits 1050`, `voicesCount 22`, `languagesCount 9`, `ttfaMedianMs 47`).
- **Determinism:** stable key order, sorted arrays, pretty 2-space JSON with trailing newline, no timestamp unless `--include-timestamp`; `--check` deep-compares on-disk JSON to fresh output and fails with exit 1 on drift or missing file. `tests/generate-site-manifest.test.mjs` enforces exact invariants including the checked-in snapshot.

### 5.3 `tools/lighthouse-budget.mjs`

Static, dependency-free Lighthouse-style gate (no headless Chrome) that scans every HTML file and text asset in `site/`:

- **Budgets (`DEFAULT_BUDGETS`):**
  - `indexHtmlGzipBytes`: **45 KB** gzip (`index.html`)
  - `cssFileGzipBytes`: **25 KB** gzip per CSS file
  - `jsFileGzipBytes`: **45 KB** gzip per JS file
  - `wasmTotalGzipBytes`: **800 KB** gzip total across `site/xr/*.wasm`
  - `wasmExpectedCount`: **9**
  - `maxRenderBlockingExternalScripts`: **0**
- **Scoring:** `Performance 0.40`, `Accessibility 0.35`, `Best Practices 0.25`; each category starts at 100 and subtracts penalties for failed checks; overall is the weighted rounded score. Current real-site run passes **18/18 checks**, **100/100** (Performance 6/6, Accessibility 8/8, Best Practices 4/4).
- **Performance checks:** HTML/CSS/JS/WASM gzip budgets, zero render-blocking external `<script>` tags (async allowed), 9 expected WASM binaries.
- **Accessibility checks:** `<html lang="en">`, viewport meta, document title, meta description, `<img alt>`, accessible SVG names (`<title>`/`aria-label` or `aria-hidden`), `<main>` landmark, `prefers-reduced-motion` CSS coverage.
- **Best-practices checks:** no `javascript:` hrefs, no hardcoded secret/API tokens (OpenAI keys, Google API keys, GitHub tokens, AWS keys, Stripe keys, Slack tokens, private keys, JWTs, generic key/secret/password assignments with placeholder allowlist and redaction), safe `target="_blank"` with `rel="noopener"`, and presence of `site/.nojekyll`.
- **CLI:** `--json` emits full `{ ok, score, categories, checks, warnings, errors, metrics }`; `--strict` makes warnings fail; `--site <dir>` audits another directory; `-h/--help` prints budgets and checks. `tests/lighthouse-budget.test.mjs` exercises the real site plus synthetic fixtures for every failure mode.

### 5.4 `tools/bench-all-xr.mjs`

- Discovers every `.wasm` in `site/xr/` (all 9), loads each through the vendored Blood XR host (`vendor/blood-xr/host/abi.js` + `core.js`), runs 120 warmup frames and `--frames` measured frames (default **500**) with a moving 6DoF head and dual 26-joint tracked hands at 70° FOV, 16:10 stereo, `MODE_AR`, `BLEND_ADDITIVE`, `DEVICE_ANDROID_XR`.
- **Gates:** zero WASM memory page growth after warmup (`growthPages === 0`), p99 ≤ **50%** of the target refresh budget (`8,333.33 µs` @120 Hz → `4,166.67 µs`; `11,111.11 µs` @90 Hz → `5,555.56 µs`), mean under budget, zero over-budget frames, and positive draw/instance counts.
- **Output:** per-binary raw bytes, gzip bytes, mean/p50/p95/p99/max µs, memory pages before/after and growth, draw/instance/triangle counts, wants bits, boot µs, scenario, and verdict; a Markdown table with totals (`1,676,235` raw / `642,353` gzip / `0` growth) or JSON via `--json` containing `benchmark: "blood-aura-xr-unified-benchmark"`, budgets, per-binary stats, checks, and summary. `tests/bench-all-xr.test.mjs` verifies all nine binaries at 120 frames plus CLI JSON/human modes.

### 5.5 GitHub Pages CI and local gate sequence

The Pages workflow runs `npm run test:ci && node tools/verify-site.mjs` before upload. For a full pre-push check, run:

```bash
npm test
node tools/verify-site.mjs
node tools/generate-site-manifest.mjs            # refresh stats after site/docs/xr changes
node tools/generate-site-manifest.mjs --check
node tools/lighthouse-budget.mjs --strict
node tools/bench-all-xr.mjs
```

Relevant test suites added with these surfaces: `tests/seo-assets.test.mjs`, `tests/pwa-offline.test.mjs`, `tests/arcade-page.test.mjs`, `tests/docs-page.test.mjs`, `tests/remote-page.test.mjs`, `tests/live-wasm-runner.test.mjs`, `tests/wasm-bench-charts.test.mjs`, `tests/labs-hub.test.mjs`, `tests/labs-hub-css.test.mjs`, `tests/command-palette.test.mjs`, `tests/onboarding-tour.test.mjs`, `tests/keyboard-shortcuts-overlay.test.mjs`, `tests/puck-companion-web.test.mjs`, `tests/plugin-marketplace.test.mjs`, `tests/template-gallery.test.mjs`, `tests/fitness-lifestyle-demo.test.mjs`, `tests/optics-accessibility-lab.test.mjs`, `tests/generate-site-manifest.test.mjs`, and `tests/lighthouse-budget.test.mjs`.

---

## 6. Testing, Acceptance & Operations

### 6.1 Local preview

```bash
npm run serve:site
# http://localhost:4173/            → index.html showcase
# http://localhost:4173/arcade.html → live WASM arcade (?world=blood-aura etc.)
# http://localhost:4173/docs.html   → developer docs hub + protocol explorer
# http://localhost:4173/remote.html → Compute Puck LAN Companion (Demo Loopback)
```

`tools/serve-site.mjs` serves `site/` with relative-path safety and correct MIME types for `.wasm`, `.js` (ES modules), `.json`, `.webmanifest`, `.svg`, and HTML. Serve over `http://localhost` (a secure context) so the Service Worker registers and can be tested offline in DevTools → Application → Service Workers (“Offline” then reload).

### 6.2 Acceptance checklist

- [ ] `site/.nojekyll` exists and is empty; all four entrypoints (`index.html`, `arcade.html`, `docs.html`, `remote.html`) load over both `/blood-aura/` and local preview.
- [ ] `site/robots.txt` points to `https://nearbycoder.github.io/blood-aura/sitemap.xml`; `sitemap.xml` lists exactly the four HTTPS URLs.
- [ ] `site/assets/og-card.svg` is a valid 1200×630 self-contained SVG with brand/spec text and zero external URLs or scripts.
- [ ] `site/assets/site-stats.json` matches `node tools/generate-site-manifest.mjs --check`; its constants are 70° FOV, 1920x1200, 32 PPD, 120 Hz, 1050 nits, 22 voices, 9 languages, 47 ms TTFA, 24 commands, 5 modes, 9 WASM worlds.
- [ ] `arcade.html?world=<id>` boots each of the 9 real WASM worlds via `BloodXrWasmSession`; `bxr.abi` version 1 is validated; HUD memory growth stays `+0`; drag/click/scroll/Space/W work.
- [ ] `wasm-bench-charts.js` shows 9 worlds, correct targets (5×120 Hz, 4×90 Hz), exact gzip/raw totals, p99/mean values, all within budget, and the live timing probe works.
- [ ] `mountLabsHub` lists all 18 labs across 7 categories, loads only the selected module, supports `#lab=<id>`, calls `destroy()` on every swap, and recovers from loader errors with Retry.
- [ ] `Cmd+K`/`Ctrl+K` (and `/`) opens the 68-item palette across 5 groups; arrows/Enter/Esc/recents/search work; recents cap at 6.
- [ ] 60-second tour shows 7 steps totaling 60 s, persists `blood-aura-tour-completed`, supports keyboard navigation and reduced motion, and cleans up on `destroy()`.
- [ ] `?` opens the 20-shortcut cheat sheet across 5 groups with platform keycap toggle, filter, live key tester, and gamepad/watch chips; ignored in editable inputs; `Esc` closes.
- [ ] Service Worker precaches 16 shell URLs + 9 WASM URLs, serves WASM cache-first with revalidation, navigation network-first with cached/index fallback, assets SWR, and cleans old `blood-aura-*` caches on activate.
- [ ] `remote.html` renders in Demo Loopback with zero network calls; LAN Pair requires RFC-1918/loopback/`.local` host + exactly 6 ASCII digits; secret/unsafe beam URLs are rejected; canonical envelopes use key order `type, sessionId, seq, timestampMs, payload`; disconnect returns to `DISCONNECTED`.
- [ ] `node tools/verify-site.mjs` (62 checks), `node tools/generate-site-manifest.mjs --check`, `node tools/lighthouse-budget.mjs --strict` (100/100, 18 checks), and `node tools/bench-all-xr.mjs` (9/9 PASS, 0 growth) are green.
- [ ] `npm test` / `npm run test:ci` pass, including all Wave 10 page, PWA, SEO, runner, charts, labs, palette, tour, shortcut, remote, manifest, and Lighthouse tests.

### 6.3 Common failure modes & fixes

| Symptom | Likely cause | Fix |
| :--- | :--- | :--- |
| `generate-site-manifest --check` fails | `site/js`, `docs/`, or `site/xr` changed after stats were generated (adding this guide also increments `docsCount`) | Run `node tools/generate-site-manifest.mjs`, review the diff, rerun `--check` |
| `verify-site.mjs` reports missing local refs/imports | A new page references a file not yet created, or a root-absolute `/js/...` path | Keep all references relative `./…` inside `site/` and ensure owned files exist |
| Lighthouse WASM budget fails | More than 9 `.wasm` files under `site/xr/` or total level-9 gzip exceeds 800 KB | Keep only the nine compiled worlds; rebuild with `node tools/build-all-xr.mjs` and check sizes |
| Arcade stage shows module/ABI error | `site/xr/<id>.wasm` missing, corrupt, or built with a different ABI | Rebuild with `npm run build:xr` / `tools/build-xr.mjs`; verify `\0asm` + ABI v1; check `__BLOOD_AURA_SW__` cache status |
| Service Worker serves stale shell | `CACHE_VERSION` unchanged after a breaking asset change | Bump `CACHE_VERSION` (e.g. `blood-aura-v1.0.1`); old `blood-aura-*` caches are pruned on activate |
| Remote shows “Start pairing with a valid host and PIN first” | Host is public/malformed or PIN is not exactly 6 ASCII digits | Use an RFC-1918 host (`192.168.x.x`, `10.x.x.x`, `172.16–31.x.x`), `localhost`/`127.0.0.1`, or `*.local`; enter 6 digits; or tap **⚡ Demo Loopback Mode** |
| Labs Hub sticks on skeleton after rapid switching | Expected only if a module import rejects | Check browser console/network for the lab module; hub discards stale async results by token and shows Retry on rejection |

---

**Cross-references:** [ARCHITECTURE.md](ARCHITECTURE.md) · [SPECS_XREAL_AURA.md](SPECS_XREAL_AURA.md) · [BLOOD_XR_WORLDS_AND_ENGINE.md](BLOOD_XR_WORLDS_AND_ENGINE.md) · [BLOOD_XR_PLUGIN_GUIDE.md](BLOOD_XR_PLUGIN_GUIDE.md) · [PRODUCTIVITY_AND_DEVTOOLS.md](PRODUCTIVITY_AND_DEVTOOLS.md) · [ECOSYSTEM_TRAVEL_AND_PRIVACY.md](ECOSYSTEM_TRAVEL_AND_PRIVACY.md) · [VOICE_AND_OPENAI.md](VOICE_AND_OPENAI.md) · [SWARM_200_ROADMAP.md](SWARM_200_ROADMAP.md)
