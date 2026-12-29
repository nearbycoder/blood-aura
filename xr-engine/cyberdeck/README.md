# Aura Cyber Deck

A 120 Hz 3D holographic telemetry and shader workstation for XREAL Aura, written in Blood 0.0.26 on
Blood XR (`bxr.abi` v1). It runs additively over AR passthrough and shows a themed midnight
war-room preview in VR / flat previews.

## Features

- **Curved additive-optics war-room deck** anchored around the user's head and yaw, with a floor
  deck ring and VR/flat dressing (grid, horizon rings, far glows and drifting motes).
- **Spinning network-topology core**: a pulsing crystal icosphere with a soft halo, two tilted
  counter-rotating dashed data rings, and 16 orbiting crystal nodes (8 per ring).
- **16 live telemetry bar-chart prisms** along a 76-degree lower arc (CPU / NPU / GPU / frame-time /
  network / battery / audio and more). Each pillar smoothly interpolates toward its live percentage
  with a pulsing glow cap and base tick. In `CRIMSON_OPS` the bar chart sweeps smoothly from crimson
  on the left to cyan on the right.
- **3 floating curved holographic data slates**:
  - `0` System Health (8 vertical mini-bars)
  - `1` 120Hz Pipeline (animated pipeline waveform)
  - `2` Active Swarm Nodes (8 pulsing diamond nodes)
  Pinch a slate with a bare hand (or tap it with the desktop pointer) to inspect it: it slides and
  tilts toward the viewer, scales up, shows a selection reticle and glows cyan. Slate selections
  emit a click event and a hand haptic.
- **3 visualization themes**: `0 = CRIMSON_OPS`, `1 = PRISM_CYAN`, `2 = EMERALD_MATRIX`. Themes
  recolour the crystal, rings, bars, slates, deck rings, VR sky and dressing.

## Rendering and allocation

- The core crystal and orbit nodes use glow shading; rings, slates, reticles and deck rings use
  additive unlit shading with no depth write; halos use `bxr.halo` soft additive cards.
- Every entity and material is spawned once in `setup` (hidden until needed). Warm frames only
  write transforms, tints and instance parameters; zero heap allocations and **zero wasm memory
  page growth** across warm frames spanning themes and live telemetry.
- AR (`MODE_AR`) writes a pure black environment so black is clear passthrough. VR and flat modes
  add a themed midnight sky, fog, lamp, floor grid, horizon rings, far glows and motes.

## Wasm exports (`bxr.abi` v1)

| Export | Purpose |
|---|---|
| `bxr_boot(cfg)` | Boots the deck. Wants `WANT_VR \| WANT_AR \| WANT_HANDS`, target 120 Hz, max 1024 instances / 64 draws / 128 events. |
| `bxr_frame(h, in, out, inst, draws, events, env)` | Decodes input, advances/renders one frame, finishes the frame. |
| `bxr_mesh_info(h, id, out)` | Vertex/index counts and revision for the seven meshes (icosphere, soft halo, prism cuboid, dashed data ring, torus, curved slate, grid plane). |
| `bxr_copy_mesh(h, id, verts, indices)` | Copies mesh geometry for renderer sync. |
| `bxr_copy_materials(h, out)` | Copies the five materials (crystal glow, bar glow, additive halo, additive holo, grid). |
| `bxr_free(h)` | Releases the state box. |
| `cyber_state(h, out) -> u32` | Writes up to 32 state words (16 summary + 16 telemetry percentages) and returns the count written. |
| `cyber_set_theme(h, theme: u32)` | Selects theme `0..2` (clamped). |
| `cyber_set_metric(h, idx: u32, pct: u32)` | Feeds telemetry percentage `0..100` (clamped) into pillar `idx` `0..15`. Out-of-range indices are ignored. |

### `cyber_state` words

| Index | Word | Meaning |
|---|---|---|
| 0 | `theme` | Active theme `0..2`. |
| 1 | `selected` | Selected slate `0..2`, or `3` (`SELECT_NONE`) at rest. |
| 2 | `selections` | Total slate pinch/tap selections. |
| 3 | `frames` | Frames stepped on this handle. |
| 4 | `time_ms` | Elapsed deck clock in milliseconds. |
| 5 | `target_hz` | `120`. |
| 6 | `theme_count` | `3`. |
| 7 | `slate_count` | `3`. |
| 8 | `bar_count` | `16`. |
| 9 | `version` | `bxr.abi.VERSION` (`1`). |
| 10 | `metric_sum` | Sum of all 16 telemetry targets. |
| 11 | `metric_avg` | Integer average telemetry percentage. |
| 12 | `metric_peak` | Highest telemetry target. |
| 13 | `focus` | Selected slate focus in permille (`0..1000`). |
| 14 | `swarm_nodes` | Derived active swarm node count (`8..24`). |
| 15 | `core_phase` | Core spin phase in degrees mod 360. |
| 16..31 | `metrics[0..15]` | Live telemetry target percentages `0..100`. |

Default telemetry is `[64, 52, 73, 41, 58, 84, 46, 69, 31, 77, 60, 88, 37, 66, 51, 72]`.

## Build and test

```sh
node tools/build-cyberdeck.mjs              # -> dist/aura-cyberdeck.wasm + site/xr/aura-cyberdeck.wasm
node --test tests/aura-cyberdeck.test.mjs   # Node integration tests, 100% pass, +0 wasm pages
```

`xr-engine/cyberdeck` is a standalone Blood workspace (`workspace.blood` + `package.lock`) so the
root `workspace.blood` stays untouched. `tools/build-cyberdeck.mjs` refreshes the git-ignored
`engine/` copies of `abi`, `geo`, `input` and `world` from `vendor/blood-xr/engine` before building.
