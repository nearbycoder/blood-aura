# Blood Aura — 12-World Blood 0.0.25 XR Showcase & Engineering Guide

> **Wave 14 fleet:** Blood Aura ships **12 compiled Blood 0.0.25 WebAssembly XR worlds** in
> `site/xr/`: the original **9** platform worlds plus the three new Wave 14 worlds
> **Aura Earth** (`aura-earth.wasm`), **Aura Synth** (`aura-synth.wasm`) and
> **Aura Studio 3D** (`aura-studio3d.wasm`). Every world speaks **`bxr.abi` v1**, boots through the
> same Android XR host and browser host, renders additively in a pure **`#000000`** transparent
> void, pre-spawns every pooled entity in `setup()`, and holds **`+0` linear-memory page growth**
> across all warm frames.

**Size convention in this document:** byte counts come from the deterministic
`node tools/build-all-xr.mjs --manifest-only --json` manifest (`rawBytes`, `gzipBytes` from Node
`zlib.gzipSync`, default level 6). KB values are **KiB** (`bytes / 1024`, rounded to one decimal).
The checked-in fleet measures **2,181,240 bytes raw (2,130.1 KB)** and **837,944 bytes gzip
(818.3 KB)** across **12** valid `\0asm` version-1 modules — **8 worlds at 120 Hz** and
**4 worlds at 90 Hz**.

---

## 1. Complete 12-World Fleet Table

Categories follow the native `BloodXrWorldCatalog` / live browser catalog for the 9 platform
worlds. The three Wave 14 worlds use the nearest catalog category and are marked with `†`.

| # | World (title) | Exact filename | Category | Target | Raw KB | Gzip KB | Entities · Meshes / Materials | Highlights | Interactive controls | Warm page growth |
| ---: | :--- | :--- | :--- | :---: | ---: | ---: | :--- | :--- | :--- | :---: |
| 1 | **Blood Aura Stage** (`blood-aura`) | `blood-aura.wasm` | `SPATIAL_OS` | **120 Hz** | 267.4 | 100.1 | 283 · 12 / 11 | Floating glass workspace, 16 panel slots, reactive voice orb, 5 pedestals, palm launcher, 24 motes, 2 bare-hand rigs | Pinch-drag/pinch-tap panels, grab voice orb to cycle `idle → listening → thinking → speaking`, palm-launcher chips, two-hand curvature, voice/text `aura_command` | **+0** |
| 2 | **Aura Pulse** (`aura-pulse`) | `aura-pulse.wasm` | `ARCADE_ACTION` | **120 Hz** | 158.5 | 60.8 | 334 · 5 / 4 | Hands-first reflex arcade: 32-orb pool, 192 burst particles, 8 burst rings, score ring, waves and up to 8× combo multiplier | Catch cyan orbs with the **left hand** and crimson orbs with the **right hand** inside the catch disc; desktop/touch click/tap to catch; `pulse_state`, `pulse_reset` | **+0** |
| 3 | **Aura Cinema** (`aura-cinema`) | `aura-cinema.wasm` | `CINEMA` | **90 Hz** | 257.1 | 95.8 | 297 · 13 / 8 | 9-panel curved IMAX screen (0°–50°), 100″–300″, 16:9 / 21:9 / 2.39:1, ambilight rim, 4 theater environs, 72 stars, 24 aurora ribbons | Three floating sliders (scrub / curve / ambilight), 4 environment orbs, `cinema_command` 0–10, `cinema_state` | **+0** |
| 4 | **Aura Zen Garden** (`aura-zen`) | `aura-zen.wasm` | `MEDITATION` | **90 Hz** | 175.0 | 69.3 | 174 · 9 / 6 | Raked sand tray with 9 glowing grooves, bonsai (9 trunk segments + 16 blossoms), 6 koi, stone lantern, 32 fireflies + 24 embers, moonlight | Pinch over sand/pond emits cyan ripples and attracts koi for 3.6 s; hover/pinch hand reticles; `zen_state`, `zen_ripple`, `zen_reset` | **+0** |
| 5 | **Aura Solar System Orrery** (`aura-solar`) | `aura-solar.wasm` | `EDUCATION` | **120 Hz** | 140.4 | 56.7 | 84 · 5 / 3 | Sun + coronas, 8 Keplerian planets, Moon, Saturn's 24 ring segments, 8 orbit markers, 24 starfield motes, prism reticle | Pinch a planet to select, two-hand pinch scales 0.5×–2.0×, pinch-slide warps time 0.0×–5.0×; `solar_state`, `solar_set_speed`, `solar_select` | **+0** |
| 6 | **Aura Beat Grid** (`aura-beats`) | `aura-beats.wasm` | `MUSIC` | **120 Hz** | 150.6 | 58.8 | 98 · 5 / 4 | Curved 8-step × 4-track step sequencer (Kick, Snare, Hi-Hat, Synth Lead), 32 pads, playhead, 4 spectrum pillars, 12 motes | Poke/click pads to toggle steps, `beats_toggle`, `beats_set_bpm` (60–180, default 124), `beats_set_playing`, `beats_state` | **+0** |
| 7 | **Aura Whiteboard 3D** (`aura-whiteboard`) | `aura-whiteboard.wasm` | `PRODUCTIVITY` | **120 Hz** | 150.0 | 58.2 | 234 · 5 / 4 | 192-node 3D air-stroke pool, 5 ink orbs (Crimson, Cyan, Amber, Emerald, White), Undo/Clear pedestals, pre-drawn 30-node Aura emblem | Right-hand pinch trail draws every 2.5 cm; left-hand pinch palette orb changes ink; pinch Undo/Clear; `wb_state`, `wb_set_color`, `wb_undo`, `wb_clear` | **+0** |
| 8 | **Aura Tabletop** (`aura-tabletop`) | `aura-tabletop.wasm` | `TABLETOP` | **90 Hz** | 152.8 | 60.0 | 147 · 12 / 5 | 8×8 holographic Chess & Checkers board, 32-piece pool, 64 tiles, 32 etch frames, capture trays, legal-move check/checkmate | Pinch-drag a piece to a legal square with 0.068 m magnetic snap, capture trays, `tabletop_state`, `tabletop_move`, `tabletop_set_mode`, `tabletop_reset` | **+0** |
| 9 | **Aura Cyberdeck** (`aura-cyberdeck`) | `aura-cyberdeck.wasm` | `TELEMETRY` | **120 Hz** | 185.1 | 67.6 | 129 · 7 / 5 | Spinning crystal core, 2 data rings, 16 telemetry bar prisms, 3 curved data slates, 16 orbit nodes, 24 slate pips, 3 themes (Crimson Ops, Prism Cyan, Emerald Matrix) | Pinch/tap a slate to inspect it, pinch theme chips; `cyber_state` (32 words), `cyber_set_theme`, `cyber_set_metric` (16 live percentages) | **+0** |
| 10 | **Aura Earth** (`aura-earth`) † | `aura-earth.wasm` | `EDUCATION` (globe) | **90 Hz** | 174.0 | 65.9 | 75 · 7 / 5 | Faceted 320-triangle Earth icosphere, 12 low-poly continents, 9 latitude + 12 meridian rings, 4 aurora rings, 6 city beacons, 4 satellites on 4 great-circle arcs, prism reticle | Pinch/click a city beacon to focus it (Tokyo, New York, London, San Francisco, Sydney, São Paulo); drag to spin/pitch; two-hand pinch zooms 0.65×–1.65×; click empty space cycles city; `earth_state`, `earth_select`, `earth_cycle_city`, `earth_set_zoom`, `earth_set_spin` | **+0** |
| 11 | **Aura Synth** (`aura-synth`) † | `aura-synth.wasm` | `MUSIC` (synth) | **120 Hz** | 155.3 | 60.8 | 122 · 5 / 5 | 5 curved rack bays (VCO, VCF, LFO, ADSR, Reverb), 12 rotary knobs, 6 sagging patch cables (36 segments + 12 plugs), 16-bar harmonic oscilloscope, 4 patches (Warm Bass, Glass Bell, Sub Drone, Arp Blade) | Pointer click or bare-hand pinch a bay to step patch + fire harmonic pulse; `synth_state` (8 words), `synth_trigger`, `synth_set_patch` | **+0** |
| 12 | **Aura Studio 3D** (`aura-studio3d`) † | `aura-studio3d.wasm` | `CREATIVE` (3D sculpt) | **120 Hz** | 163.9 | 64.3 | 108 · 9 / 4 | 64-slot voxel pool with 38-voxel seeded cyber-arch + spire, 4 neon swatches, symmetry-mirror toggle, lit blueprint turntable, 3D axis gizmo, 12 radial ticks | Click/pinch voxel to place/remove, select Crimson/Cyan/Gold/Violet swatch, toggle mirror, drag/click stage to orbit (15° step); `studio_state` (16 words), `studio_set_swatch`, `studio_toggle_mirror`, `studio_place`, `studio_reset` | **+0** |
| — | **Fleet total (12)** | `site/xr/*.wasm` | 9 catalog + 3 Wave 14 | **8 × 120 Hz · 4 × 90 Hz** | **2,130.1** | **818.3** | — | Exact totals: **2,181,240 B raw · 837,944 B gzip** | 12/12 valid `\0asm` v1 · ABI v1 | **+0** |

### 1.1 Source workspace ↔ builder ↔ artifact map

| World | Source workspace | Builder | Published artifact |
| :--- | :--- | :--- | :--- |
| Blood Aura Stage | `xr-engine/` (`stage.blood`, `commands.blood`, `exports.blood`) | `tools/build-xr.mjs` | `site/xr/blood-aura.wasm` |
| Aura Pulse | `xr-engine/pulse/` | `tools/build-pulse.mjs` | `site/xr/aura-pulse.wasm` |
| Aura Cinema | `xr-engine/cinema/` | `tools/build-cinema.mjs` | `site/xr/aura-cinema.wasm` |
| Aura Zen Garden | `xr-engine/zen/` | `tools/build-zen.mjs` | `site/xr/aura-zen.wasm` |
| Aura Solar | `xr-engine/solar/` | `tools/build-solar.mjs` | `site/xr/aura-solar.wasm` |
| Aura Beats | `xr-engine/beats/` | `tools/build-beats.mjs` | `site/xr/aura-beats.wasm` |
| Aura Whiteboard | `xr-engine/whiteboard/` | `tools/build-whiteboard.mjs` | `site/xr/aura-whiteboard.wasm` |
| Aura Tabletop | `xr-engine/tabletop/` | `tools/build-tabletop.mjs` | `site/xr/aura-tabletop.wasm` |
| Aura Cyberdeck | `xr-engine/cyberdeck/` | `tools/build-cyberdeck.mjs` | `site/xr/aura-cyberdeck.wasm` |
| **Aura Earth** | `xr-engine/earth/` (`earth.blood`, `exports.blood`, `earth_tests.blood`, standalone `workspace.blood`) | `tools/build-earth.mjs` | `site/xr/aura-earth.wasm` |
| **Aura Synth** | `xr-engine/synth/` (`synth.blood`, `exports.blood`, `synth_tests.blood`, standalone `workspace.blood`) | `tools/build-synth.mjs` | `site/xr/aura-synth.wasm` |
| **Aura Studio 3D** | `xr-engine/studio3d/` (`studio3d.blood`, `exports.blood`, `studio3d_tests.blood`, standalone `workspace.blood`) | `tools/build-studio3d.mjs` | `site/xr/aura-studio3d.wasm` |

`tools/build-all-xr.mjs` auto-discovers **every** `tools/build-<world>.mjs` (excluding itself and
`*.test.mjs`) in sorted name order, runs each builder, then re-scans `site/xr/*.wasm`, checks the
`\0asm` magic and version 1 header, computes raw/gzip bytes and SHA-256 digests, and emits the
deterministic manifest. No central world list needs to be edited when adding a world.

### 1.2 The `+0` linear-memory page-growth contract

All 12 worlds obey the same host-enforced memory contract:

- **1 WebAssembly page = 64 KiB (65,536 bytes).** The browser `BloodXrWasmSession` tracks
  `memory.buffer.byteLength / 65536`; the Android host tracks `memoryPages` per world handle.
- **After the boot/warm-up baseline, every warm `bxr_frame` must leave linear memory unchanged.**
  `frameGrowthPages == 0`, `memoryGrowthPages == 0`, `zeroGrowth == true`,
  `zeroMemoryGrowth == true`; the session's `maxMemoryPages` must equal the baseline page count.
  The verified fleet baseline is **`+0`** for every world.
- **How the worlds achieve it:** every pool entity, mesh, material and scratch buffer is created
  once in `setup()` (or the static `bxr.abi` state box); warm frames use fixed-size arrays and ring
  buffers, closed-form animation from clock scalars, sparse `set_shown` edges and instance/tint/
  parameter writes. No `Vec` growth, `reserve`, string formatting, closures or `memory.grow` run in
  a warm frame.
- **How the hosts enforce it:** the browser test suites assert exact byte-for-byte page stability
  over 60 interactive frames and 720-frame soak runs; `tools/bench-all-xr.mjs` warms up 120 frames
  and gates 500 measured frames on zero growth; Android's `WasmExecutionGuard` in
  `WasmMemoryStrictness.PROD_STRICT` latches a terminating `MEMORY_GROWTH_AFTER_WARMUP` violation on
  any post-warm-up page growth (development mode allows 120 warm-up frames and a 12-frame leak
  threshold). `BloodXrWorldSupervisor` budgets **256 pages (16 MiB)** across the active + 3-world
  warm LRU cache, so a leak cannot hide behind hot-swapping.

### 1.3 Fleet-wide `bxr.abi` v1 invariants

1. `bxr_boot(cfg)` writes `CFG_VERSION = 1`, caps (`CFG_MAX_INSTANCES`, `CFG_MAX_DRAWS`,
   `CFG_MAX_EVENTS`), `CFG_WANTS` including `WANT_AR`, and `CFG_TARGET_HZ` (90 or 120), then returns
   the `std.hot` box handle. `bxr_free` releases it.
2. `bxr_frame(h, in, out, inst, draws, events, env)` decodes input, runs exactly one
   `World.begin → step → World.finish`, and is the only frame entrypoint (Aura Earth also exports
   `bxr_step` as an alias).
3. Every world exports `bxr_boot`, `bxr_frame`, `bxr_mesh_info`, `bxr_copy_mesh`,
   `bxr_copy_materials`, `bxr_free`; hosts also require `blood_alloc`, `blood_free` and `memory`.
4. Every reusable entity is spawned hidden in `setup()`; `out[OUT_BODIES] = 0` and
   `out[OUT_HOLDS] = 0` are written every frame.
5. Additive optics only: `MATF_ADDITIVE | MATF_TWO_SIDED | MATF_NO_DEPTH_WRITE`, pure `#000000`
   environment in AR (`ENV_SKY_*`, `ENV_SUN_COLOR` and fog all zero), black clear colour. Pure
   black adds zero light and is transparent through XREAL Aura's additive optics.
6. Opening the headset menu (`f.menu_open` / `f.dt == 0`) freezes simulation time while tracking
   and drawing continue.

---

## 2. Wave 14 Deep Dives — Blood 0.0.25 Worlds #10, #11, #12

| | **Aura Earth** | **Aura Synth** | **Aura Studio 3D** |
| :--- | :--- | :--- | :--- |
| Artifact | `site/xr/aura-earth.wasm` | `site/xr/aura-synth.wasm` | `site/xr/aura-studio3d.wasm` |
| Source workspace | `xr-engine/earth/` | `xr-engine/synth/` | `xr-engine/studio3d/` |
| Builder | `tools/build-earth.mjs` | `tools/build-synth.mjs` | `tools/build-studio3d.mjs` |
| Target | **90 Hz** | **120 Hz** | **120 Hz** |
| Category | Education / holographic globe | Music / spatial synthesizer | Creative / voxel & CAD sculpting |
| Raw · Gzip | 178,166 B (174.0 KB) · 67,494 B (65.9 KB) | 159,029 B (155.3 KB) · 62,257 B (60.8 KB) | 167,810 B (163.9 KB) · 65,840 B (64.3 KB) |
| Boot caps (instances / draws / events) | 1024 / 64 / 128 | 1024 / 64 / 128 | 1024 / 64 / 128 |
| `CFG_WANTS` | `WANT_VR \| WANT_AR \| WANT_HANDS` (`0x7`) | `0x7` | `0x7` |
| Meshes / materials | 7 / 5 | 5 / 5 | 9 / 4 |
| Pooled entities | 75 | 122 | 108 |
| Boot frame draw telemetry | 8 draws · 72 instances · 6,604 triangles | 5 draws · 120 instances · 10,556 triangles | 10 draws · 80 instances · 8,402 triangles |
| Export surface | `bxr_*` + `earth_state`, `earth_select`, `earth_cycle_city`, `earth_set_zoom`, `earth_set_spin`, `bxr_step` alias | `bxr_*` + `synth_state`, `synth_trigger`, `synth_set_patch` | `bxr_*` + `studio_state`, `studio_set_swatch`, `studio_toggle_mirror`, `studio_place`, `studio_reset` |
| Integration test | `tests/earth-wasm.test.mjs` | `tests/synth-wasm.test.mjs` | `tests/studio3d-wasm.test.mjs` |
| Build command | `node tools/build-earth.mjs` | `node tools/build-synth.mjs` | `node tools/build-studio3d.mjs` |

All three are standalone Blood 0.0.25 workspaces: each has its own `workspace.blood`
(`members: [".", "engine/*"]`, `toolchain: "0.0.25"`) and `package.lock`, so the root
`workspace.blood` is untouched. The builder refreshes the git-ignored `engine/` copies of
`abi`, `geo`, `input` and `world` from `vendor/blood-xr/engine` before compiling
`blood build . --target wasm32-unknown-unknown --emit cdylib -o dist/aura-<world>.wasm` and copying
the result to `site/xr/`.

### 2.1 Aura Earth — `aura-earth.wasm` · 90 Hz · additive holographic globe

**Scene.** A faceted Earth floats at `(0.0, 1.45, -1.5)` m, radius `0.36 m` at `1.0×` zoom, with
`-23.4°` axial tilt and a slow `0.085 rad/s` auto-spin in a pure `#000000` void.

- **75 pooled entities, 7 meshes, 5 additive materials:** flat-shaded 320-triangle Earth
  icosphere; 12 low-poly continents (North America, South America, Europe, Africa, Asia, India,
  Southeast Asia, Australia, Greenland, Antarctica, Japan, New Zealand); 9 latitude rings
  (equator highlighted); 12 meridian great circles; 4 tilted polar aurora rings; 6 city beacons
  (Tokyo, New York, London, San Francisco, Sydney, São Paulo) with core + halo + billboard ring;
  4 satellites with core + halo + 4 precessing great-circle flight-arc ribbons; 3-part
  counter-rotating prism focus reticle; 2 bare-hand ring + halo markers.
- **Meshes:** globe icosphere, land patch, soft halo disc, thin ring, great-circle arc, prism
  reticle, faceted beacon icosphere. **Materials:** ocean core glow, continent glow, soft halo,
  unlit wireframe/arc lines, aurora glow.
- **Interaction:** pinch or click a city beacon to focus it (chime, hand pulse, haptic, prism
  reticle); single-hand pinch-drag spins/pitches the globe (`±0.85 rad`); two-hand pinch zooms
  `0.65×–1.65×` (linear in pinch distance `0.26 m → 0.65×`, `0.40 m → 1.0×`, `0.66 m → 1.65×`);
  desktop drag/wheel/click; clicking and releasing empty space cycles to the next city. The
  headset menu freezes the globe clock and auto-spin.
- **Exports:** `bxr_boot`, `bxr_frame`, `bxr_step` (alias), `bxr_mesh_info`, `bxr_copy_mesh`,
  `bxr_copy_materials`, `bxr_free`, `earth_state(h, out) -> u32` (20 words), `earth_select(h,
  city_idx)` (`0..5`, `>= 6` clears), `earth_cycle_city(h)`, `earth_set_zoom(h, zoom_milli)`
  (clamped `650..1650`), `earth_set_spin(h, spin_milli)` (wraps at 360°).
- **`earth_state` words (20):** `selected` (`0..5` or `0xffffffff`), `spin_milli`, `zoom_milli`,
  `time_ms`, `frames`, `target_hz` (`90`), `city_count` (6), `lat_rings` (9), `meridian_rings`
  (12), `aurora_rings` (4), `satellites` (4), `flight_arcs` (4), `continents` (12), `entities`
  (75), `pinch_hands`, `select_count`, `focus_flash_milli`, `focus_lat_milli`, `focus_lon_milli`,
  `orbit_phase_milli`.
- **Zero-alloc verification:** `xr-engine/earth/earth_tests.blood` asserts zero heap allocations
  over 720 frames; `tests/earth-wasm.test.mjs` boots through `BloodXrWasmSession`, validates 7
  meshes / 5 additive materials / pure-black AR void, and asserts exact `+0` page growth over 24
  warm + 60 interactive pointer/click frames.

### 2.2 Aura Synth — `aura-synth.wasm` · 120 Hz · modular patch-cable spatial synthesizer

**Scene.** Five curved modular rack bays float about 1.1 m ahead of the player in a pure `#000000`
additive void, with no sky, sun, fog or lamp in any mode.

- **122 pooled entities, 5 meshes, 5 additive materials:** 5 curved rack bays (VCO crimson
  `#ff2e58`, VCF cyan `#38bdf8`, LFO gold `#facc15`, ADSR violet `#a855f7`, Reverb emerald
  `#14dc6b`) each with trim + halo; 12 rotary knobs (`body + pointer tick + halo`); 6 glowing
  catenary patch cables of 6 sagging segments each (36 segments + 12 plug ends) linking
  VCO→VCF, VCF→Reverb, LFO→VCF, ADSR→Reverb, LFO→Reverb, ADSR→VCO; 16-bar harmonic oscilloscope
  ribbon + baseline rail; 2 bare-hand markers and a pointer cursor ring + halo.
- **Meshes:** curved bay panel, rounded glow/strip/cable/scope box, rotary knob cylinder, soft halo
  disc, torus ring. **Materials:** curved panel glow, body glow, knob glow, additive halo, additive
  unlit ring — all additive with depth write disabled.
- **Patches:** `0` Warm Bass, `1` Glass Bell, `2` Sub Drone, `3` Arp Blade — each with distinct
  12-knob base settings. Every bay interaction advances the patch, sets `active_bay`, blooms the
  rack/knobs/cables/oscilloscope, plays a bay voice and buzzes the hand. A patch clock steps every
  `0.25 s` (30 frames at 120 Hz) across 16 steps and plays a soft pentatonic chime. The headset
  menu freezes time, modulation, clock and triggers.
- **Interaction:** pointer/tap on a bay (or bare-hand/controller pinch into its `0.185 m × 0.42 m`
  footprint with `0.025 m` margin and `0.16 m` depth tolerance) steps the patch and fires a pulse;
  holding does not repeat (0.20 s re-entry debounce). Boot emits 120 visible instances in 5 draws.
- **Exports:** `bxr_boot`, `bxr_frame`, `bxr_mesh_info`, `bxr_copy_mesh`, `bxr_copy_materials`,
  `bxr_free`, `synth_state(h, out) -> u32` (8 words), `synth_trigger(h, bay)` (`0..4`, out-of-range
  ignored), `synth_set_patch(h, patch)` (clamped `0..3`).
- **`synth_state` words (8):** `patch` (`0..3`), `active_bay` (`0..4`), `pulses`, `step` (`0..15`),
  `touches`, `energy` (`0..100`), `knobs` (sum of 12 knob values × 100, `0..1200`), `harmonic`
  (`1..16`, `1 + (step + patch*3 + active_bay) % 16`).
- **Zero-alloc verification:** `xr-engine/synth/synth_tests.blood` asserts zero heap allocations
  over 720 frames; `tests/synth-wasm.test.mjs` boots at 120 Hz, validates 5 meshes / 5 additive
  materials / black void in AR, VR and flat, exercises pointer and bare-hand pinch interactions,
  and asserts exact `+0` page growth over 60 interactive frames, hand frames and a 720-frame soak.

### 2.3 Aura Studio 3D — `aura-studio3d.wasm` · 120 Hz · voxel & CAD turntable sculptor

**Scene.** An illuminated additive blueprint turntable floats in a pure `#000000` void, carrying a
deterministic seeded **38-voxel cyber-arch + spire** out of a fixed **64-slot** voxel pool (36
beveled voxel cubes plus spire/beacon and editing pools; 9 meshes, 4 materials, 108 entities
total). The spire crown carries a pulsing gold beacon halo.

- **Editing grid:** `gx ∈ [-4, 4]`, `gy ∈ [0, 9]`, `gz ∈ [-2, 2]`, `PITCH = 6.8 cm`, base at local
  `y = -0.118 m`; when all 64 slots are full the oldest non-seed voxel is recycled. Clicking or
  pinching an occupied cell removes it; clicking an empty cell places the active swatch material.
- **4 neon swatches:** Crimson `#ff2e58`, Cyan `#38bdf8`, Gold `#ffbf3a`, Violet `#b06bff`, each
  with core + halo + ring. **Symmetry mirror toggle:** twin-cube button mirrors placements at `-gx`
  and removes mirrored pairs together.
- **Turntable & gizmo:** click/pinch the empty stage rim or background to advance yaw by `15°`, or
  hold-drag horizontally to orbit smoothly; the sculpture, 12 radial ticks and 3D axis gizmo
  (X crimson, Y mint, Z cyan with cone tips) rotate together. Stage dressing: glowing turntable
  disc, `SHADE_GRID` blueprint plane, rim torus, inner ring, floor glow and 12 ticks.
- **Exports:** `bxr_boot`, `bxr_frame`, `bxr_mesh_info`, `bxr_copy_mesh`, `bxr_copy_materials`,
  `bxr_free`, `studio_state(h, out) -> u32` (16 words), `studio_set_swatch(h, idx)` (`0..3`,
  out-of-range ignored), `studio_toggle_mirror(h)`, `studio_place(h, gx, gy, gz)` (`1` place,
  `2` remove, `0` out of bounds), `studio_reset(h)` (restores seeded 38-voxel model and opening
  turntable angle, keeps swatch and mirror mode).
- **`studio_state` words (16):** `swatch`, `mirror`, `active_voxels`, `placements`, `removals`,
  `voxel_capacity` (64), `target_hz` (`120`), `frames`, `time_ms`, `turntable_deg` (`0..359`),
  `swatch_hits`, `mirror_toggles`, `orbit_clicks`, `seeded_voxels` (38), `swatch_count` (4),
  `last_action` (`0` none, `1` place, `2` remove, `3` swatch, `4` mirror, `5` orbit).
- **Zero-alloc verification:** `xr-engine/studio3d/studio3d_tests.blood` asserts zero heap
  allocations; `tests/studio3d-wasm.test.mjs` verifies the seeded model, swatches, mirror, reset,
  pointer voxel clicks, orbit, finite transforms and exact `+0` page growth over 60 stepped frames.

---

## 3. Architecture — Source → Build → Dual Execution

```mermaid
flowchart LR
    subgraph SRC["Blood 0.0.25 source"]
        ROOT["xr-engine/ stage<br/>stage.blood · commands.blood · exports.blood"]
        W9["xr-engine/{pulse,cinema,zen,solar,beats,whiteboard,tabletop,cyberdeck}/<br/>&lt;world&gt;.blood · exports.blood"]
        W12["xr-engine/{earth,synth,studio3d}/<br/>&lt;world&gt;.blood · exports.blood · *_tests.blood<br/>standalone workspace.blood"]
        VENDOR["vendor/blood-xr/engine/<br/>abi · geo · input · world"]
    end

    subgraph BUILD["Build + deterministic manifest"]
        PER["tools/build-&lt;world&gt;.mjs<br/>refresh engine/ (Wave 14) · blood build . --target wasm32-unknown-unknown --emit cdylib"]
        ALL["tools/build-all-xr.mjs<br/>discover build-*.mjs · --only · --manifest-only"]
        MAN["JSON manifest<br/>0asm v1 check · SHA-256 · raw/gzip bytes"]
        DIST["dist/*.wasm"]
    end

    SITE["site/xr/*.wasm (12 worlds)<br/>+ site/xr/host/"]

    subgraph ANDROID["Android XR execution"]
        CAT["BloodXrWorldCatalog<br/>built-in worlds · caps · target Hz"]
        SUP["BloodXrWorldSupervisor<br/>3-world warm LRU · 5 ms hot swap · fault fallback"]
        GUARD["WasmExecutionGuard<br/>PROD_STRICT +0 pages · fuel · 120 Hz watchdog"]
        JNI["libbloodxr_host.so (JNI)<br/>bxr.abi v1 · bxr_boot / bxr_frame"]
        VK["C++20 Vulkan/OpenXR pipeline<br/>ABI validator · culling · LOD · batcher · multilayer compositor"]
        AURA["XREAL Aura<br/>2 x 1920x1200 · additive optics · #000000 = transparent"]
    end

    subgraph BROWSER["Browser execution"]
        RUN["mountLiveWasmRunner<br/>fetch ./xr/&lt;id&gt;.wasm"]
        CACHE["WasmModuleCache<br/>magic check · dedup · compiled-module LRU · prefetch"]
        SESS["BloodXrWasmSession<br/>bxr.abi v1 · bxr_boot / bxr_frame · +0 page tracking"]
        PROJ["projectBxrInstances<br/>≈70° FOV · additive #000000 Canvas 2D"]
    end

    ROOT --> PER
    W9 --> PER
    W12 --> PER
    VENDOR -. "refresh engine/ packages" .-> W12
    PER --> DIST
    PER --> ALL
    ALL --> SITE
    ALL --> MAN
    SITE --> CAT --> SUP --> GUARD --> JNI --> VK --> AURA
    SITE --> RUN --> CACHE --> SESS --> PROJ
```

**Execution notes**

- **Android XR path:** `BloodXrWorldCatalog` resolves the built-in world id, caps and target Hz;
  `BloodXrWorldSupervisor` keeps the active handle plus a 3-world warm LRU pool (parked worlds
  save/restore `WorldStateSnapshot`, fresh worlds boot through `libbloodxr_host.so` under
  `WasmExecutionGuard`), and the C++20 Vulkan/OpenXR pipeline validates each `bxr.abi` v1 frame,
  culls, LODs, batches and composites every layer additively at 120 Hz or 90 Hz. Any trap, ABI
  failure, watchdog overrun or post-warm-up page growth faults the world and falls back to
  `blood_aura_stage`.
- **Browser path:** `WasmModuleCache` validates `\0asm` + version 1 before compiling, deduplicates
  concurrent fetches/compiles per world id, caches compiled `WebAssembly.Module` objects in an LRU
  (default 12 modules, idle-prefetch batch 2), while `BloodXrWasmSession` instantiates the bytes,
  boots `bxr.abi` v1, allocates fixed ABI buffers, tracks exact page counts/growth per frame and
  extracts additive instances for `projectBxrInstances` into the Canvas 2D `#000000` stage. The
  older `site/xr/host/` WebGL2/WebXR host remains available for immersive browsers.

---

## 4. Authoring Checklist — Adding World #13

Use this checklist when adding `aura-<world>.wasm` as the 13th fleet member.

### 4.1 Source package (`xr-engine/<world>/`)

- [ ] Create a standalone Blood 0.0.25 workspace: `workspace.blood`
  (`members: [".", "engine/*"]`, `toolchain: "0.0.25"`), `package.blood` (package name, `math`,
  `bxr`, `bxr.abi`, `bxr.geo`, `bxr.input` deps, `caps: []`, `ffi.symbols: ["bxr_*", "<world>_*"]`),
  `package.lock`, `.gitignore` for `/engine/`, and `<world>.blood` + `exports.blood` +
  `<world>_tests.blood` + `README.md`.
- [ ] Do **not** edit root `workspace.blood`; the world must compile as its own workspace so it
  can be built alongside the other 12.
- [ ] Use `bxr.abi` v1 (`CFG_VERSION = 1`, `VERSION = 1`). Export at minimum:
  `bxr_boot`, `bxr_frame`, `bxr_mesh_info`, `bxr_copy_mesh`, `bxr_copy_materials`, `bxr_free`;
  declare `blood` memory + allocator exports (`blood_alloc`, `blood_free`, `memory`) through the
  standard build.
- [ ] `bxr_boot(cfg)` must write `CFG_VERSION`, `CFG_MAX_INSTANCES`, `CFG_MAX_DRAWS`,
  `CFG_MAX_EVENTS`, `CFG_WANTS = WANT_VR | WANT_AR | WANT_HANDS` (add `WANT_ANCHORS` only if
  anchored panels are truly used) and `CFG_TARGET_HZ` of **120 or 90**; return the `std.hot.box_new`
  handle and release with `std.hot.box_take` in `bxr_free`.
- [ ] Open/close state through a `std.hot.BoxKey` lease in every export; never keep mutable global
  state across handles.
- [ ] Use `World.begin → step → World.finish` exactly once per `bxr_frame`; write
  `out[OUT_BODIES] = 0`, `out[OUT_HOLDS] = 0`; honor `f.menu_open` / `f.dt == 0` by freezing time.
- [ ] Export optional custom hooks as `@export("<world>_state")` (fixed count written, bounded
  words) and setters that clamp or ignore out-of-range input (e.g. `earth_select`,
  `synth_set_patch`, `studio_place`).

### 4.2 Pure `#000000` additive void

- [ ] Every material uses additive optics: `MATF_ADDITIVE | MATF_TWO_SIDED | MATF_NO_DEPTH_WRITE`,
  `SHADE_GLOW` / `SHADE_UNLIT` as appropriate; no opaque or alpha-blended surfaces, no fake
  shadows, no dark slabs (they vanish or block additive passthrough).
- [ ] In AR (`MODE_AR` / additive blend) write a pure `#000000` environment: `ENV_SKY_TOP`,
  `ENV_SKY_HORIZON`, `ENV_SKY_GROUND` and `ENV_SUN_COLOR` all zero, fog disabled, exposure `1.0`,
  and clear colour `[0, 0, 0, 1]`. Prefer zero environment in VR/flat too; if adding preview
  dressing, never leak it into AR.
- [ ] All geometry is luminous in nature: thin rims, halos (`bxr.halo`), low-alpha glass tints,
  wireframe/arc lines and glowing cores. Keep materials `< MAX_MATERIALS` (128); pooled counts stay
  within configured instance/draw/event caps every frame.

### 4.3 Zero warm allocations & `+0` pages

- [ ] Spawn every reusable entity **hidden in `setup()`** (`w.spawn_hidden(...)`); warm frames only
  mutate transforms, tints, instance params, sparse visibility edges, events and state words.
- [ ] Use fixed arrays (`[T; N]`), fixed-capacity ring buffers and closed-form motion/clock math.
  No `Vec.push` / `reserve`, no string formatting, no closures or map iteration in hot paths, no
  `memory.grow` after boot.
- [ ] Recycle expired particles/ripples/strokes/voxels from pre-allocated pools; never create
  entities, meshes or materials in `bxr_frame` or setters.
- [ ] Seed any pseudo-random behavior deterministically (e.g. `SEED` constant) so tests and
  benchmark frames are reproducible.
- [ ] Confirm `std.perf.heap_allocs()` is unchanged in `<world>_tests.blood` over at least 720 warm
  frames and that `memory.buffer.byteLength / 65536` never changes after the post-boot baseline.

### 4.4 Builder, tests, and registration

- [ ] Add `tools/build-<world>.mjs` modelled on `tools/build-earth.mjs`: refresh `engine/` copies of
  `abi`, `geo`, `input`, `world` from `vendor/blood-xr/engine`, ensure `package.lock` offline if
  missing, build with `blood build . --target wasm32-unknown-unknown --emit cdylib -o
  dist/aura-<world>.wasm`, print raw/gzip size, copy to `site/xr/aura-<world>.wasm`.
- [ ] Verify auto-discovery without editing any list:
  `node tools/build-all-xr.mjs --only <world>` then `node tools/build-all-xr.mjs --manifest-only
  --json` (must report `count: 13`, valid `\0asm` v1, SHA-256 and sizes for all 13).
- [ ] Add `tests/<world>-wasm.test.mjs` using `BloodXrWasmSession.loadFromBytes`: build succeeds,
  `bxr.abi` version 1, target Hz/caps/wants correct, mesh + additive material geometry finite,
  AR/VR/flat environment black, 60 interactive frames + 720 warm/soak frames with
  `frameGrowthPages === 0`, `memoryGrowthPages === 0`, `zeroMemoryGrowth === true`, finite
  transforms, draw ranges cover instances once, and custom exports behave.
- [ ] Run `blood check` + `blood test` in `xr-engine/<world>/`, `node --test
  tests/<world>-wasm.test.mjs`, `node tools/bench-all-xr.mjs` (p99 ≤ 50% of refresh budget, zero
  growth) and `npm test`.
- [ ] Register the world where catalogs are enumerated: Android `BloodXrWorldCatalog.kt` /
  `BloodXrWorldEntry`, browser `LIVE_WASM_WORLDS` + `WORLD_IDS` / arcade cards, docs and
  `CHANGELOG.md`. Add `xr-engine/<world>/` to `xr-engine/README` references if applicable.
- [ ] Regenerate site metadata and budget gates: `npm run stats:generate` (updates
  `site/assets/site-stats.json`), update the Lighthouse WASM expected count and gzip ceiling
  (currently authored for the earlier 9-world set), then run `npm run verify:site`,
  `npm run verify:lighthouse` and the security audit.
- [ ] Keep the fleet within the documented size envelope: report raw/gzip using the
  `build-all-xr` manifest convention and update this guide's 12-world table and totals to **13**.
