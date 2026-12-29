# Aura Studio 3D

A 120 Hz additive-optics **3D Spatial Voxel & CAD Turntable Sculptor** for XREAL Aura, written in
Blood 0.0.26 on Blood XR (`bxr.abi` v1). The whole studio floats in a pure `#000000` transparent
void: an illuminated blueprint turntable stage carries a seeded 38-voxel **cyber-arch + spire**
sculpture, a rotating 3D axis gizmo, four neon material swatches and a symmetry-mirror toggle.

## Sculpting and controls

- **Voxel sculpture:** a deterministic seed places a floating cyber-arch (legs at `x = ±3`, stepped
  shoulders and crown) around a central spire (rising to `gy = 9`), with depth feet, shoulder
  braces, spire fins and a crown cross. 38 voxels are visible at boot out of a fixed **64-slot**
  voxel pool; the top spire voxel carries a pulsing gold beacon halo.
- **Voxel editing (pointer / bare hand):** click or pinch a voxel cell on the sculpture's working
  plane (`z = 0`) to remove it. Clicking an empty grid cell places the active swatch material there.
  The grid spans `gx ∈ [-4, 4]`, `gy ∈ [0, 9]`, `gz ∈ [-2, 2]` with `6.8 cm` pitch (`PITCH`),
  base at local `y = -0.118 m`. When all 64 slots are full the oldest editable (non-seed) voxel is
  recycled. A hovering reticle frames the target cell.
- **Four neon material swatches:** a floating palette below the stage shows **Crimson** (`#ff2e58`),
  **Cyan** (`#38bdf8`), **Gold** (`#ffbf3a`) and **Violet** (`#b06bff`) cubes. Click/pinch a swatch
  to make it active; the active swatch grows brighter with a spinning ring and larger halo.
- **Symmetry-mirror toggle:** the twin-cube button to the right of the palette mirrors each
  placement at `-gx` (for `gx ≠ 0`) and removes both partners when toggling a mirrored pair off.
- **Turntable orbit:** click/pinch the empty stage rim or background to advance the turntable by
  `15°` (`ORBIT_STEP`); hold and drag horizontally with the pointer to turn it smoothly. The
  sculpture, axis gizmo coordinates and stage tick marks all rotate together.
- **3D axis gizmo:** a floating triad at the lower-left of the stage, rotating with the turntable
  frame — **X crimson**, **Y mint**, **Z cyan**, with arrow cone tips.
- **Illuminated blueprint stage:** a glowing additive turntable disc, `SHADE_GRID` blueprint plane,
  cyan-blue rim torus, inner sketched ring, soft floor glow and 12 radial tick marks.
- The headset menu (`f.menu_open`) pauses time and interaction while rendering and hover tracking
  continue.

## Rendering and pooling

- All **108 entities** and **9 meshes / 4 materials** are created once in `setup()`:
  64 pooled beveled voxel cubes, 4 swatch cores/halos/rings, twin mirror cubes + halo + ring,
  stage disc/grid/rim/inner ring/glow + 12 ticks, gizmo origin + 3 rods + 3 cones, spire beacon
  core/halo and the hover reticle ring/halo.
- Additive optics everywhere (`MATF_ADDITIVE | MATF_TWO_SIDED | MATF_NO_DEPTH_WRITE`); the
  environment is pure `#000000` in AR, VR and flat modes (zero sun/sky/fog/lamp, exposure 1.0),
  and the clear colour is `[0, 0, 0, 1]`.
- Warm frames perform **zero heap allocations** and **exact `+0` WASM linear-memory page growth**,
  including pointer clicks, swatch changes, mirror toggles, voxel edits and turntable orbiting.

## Wasm exports (`bxr.abi` v1)

| Export | Purpose |
|---|---|
| `bxr_boot(cfg)` | Boots the studio. Wants `WANT_VR \| WANT_AR \| WANT_HANDS`, target **120 Hz**, max 1024 instances / 64 draws / 128 events. |
| `bxr_frame(h, in, out, inst, draws, events, env)` | Decodes input, steps interactions, writes instances/draws/events/environment. |
| `bxr_mesh_info(h, id, out)` | Vertex/index counts and revision for the 9 meshes. |
| `bxr_copy_mesh(h, id, verts, indices)` | Copies mesh geometry for renderer sync. |
| `bxr_copy_materials(h, out)` | Copies the 4 materials (voxel glow, additive line, blueprint grid, soft halo). |
| `bxr_free(h)` | Releases the state box. |
| `studio_state(h, out)` | Writes 16 state words and returns the count written. |
| `studio_set_swatch(h, idx)` | Selects swatch `0..3` (Crimson, Cyan, Gold, Violet); out-of-range ignored. |
| `studio_toggle_mirror(h)` | Flips symmetry-mirror mode and counts the toggle. |
| `studio_place(h, gx, gy, gz)` | Toggles the voxel at a grid cell using the active swatch/mirror; returns `1` place, `2` remove, `0` out of bounds. |
| `studio_reset(h)` | Restores the seeded 38-voxel model and opening turntable angle; keeps the selected swatch and mirror mode. |

### `studio_state` words

| Index | Word | Meaning |
|---|---|---|
| 0 | `swatch` | Active material swatch, `0..3`. |
| 1 | `mirror` | `1` when symmetry mirror mode is on. |
| 2 | `active_voxels` | Live voxel cubes out of 64. |
| 3 | `placements` | Voxels placed since boot/reset (seeded model excluded). |
| 4 | `removals` | Voxels removed since boot/reset. |
| 5 | `voxel_capacity` | 64. |
| 6 | `target_hz` | 120. |
| 7 | `frames` | Frames stepped on this handle (includes the boot frame). |
| 8 | `time_ms` | Simulated clock in milliseconds; frozen while paused. |
| 9 | `turntable_deg` | Turntable yaw in degrees, `0..359`. |
| 10 | `swatch_hits` | Swatches selected by pointer/hand click. |
| 11 | `mirror_toggles` | Mirror-mode toggles. |
| 12 | `orbit_clicks` | Orbit press events (clicks/drags on empty stage space). |
| 13 | `seeded_voxels` | Seeded cyber-arch + spire voxel count (38). |
| 14 | `swatch_count` | 4. |
| 15 | `last_action` | `0` none, `1` place, `2` remove, `3` swatch, `4` mirror, `5` orbit. |

## Build and test

```sh
node tools/build-studio3d.mjs                    # -> dist/aura-studio3d.wasm + site/xr/aura-studio3d.wasm
node --test tests/studio3d-wasm.test.mjs         # Node integration tests via BloodXrWasmSession
(cd xr-engine/studio3d && ~/.blood/bin/blood test .)   # Blood unit tests incl. zero-alloc check
```

`xr-engine/studio3d` is a standalone Blood workspace (`workspace.blood` + `package.lock`) so the
root `workspace.blood` stays untouched. `tools/build-studio3d.mjs` refreshes the git-ignored
`engine/` copies of `abi`, `geo`, `input` and `world` from `vendor/blood-xr/engine` before building.
