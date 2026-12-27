# Aura Whiteboard 3D

A 120 Hz spatial air-sculpting and glowing holographic drawing canvas for XREAL Aura, written in
Blood 0.0.22 on Blood XR (`bxr.abi` v1). It draws glowing 3D air-ribbon strokes in 6DoF with the
right bare hand and runs additively over AR passthrough; VR and flat previews get a midnight studio
floor and horizon glows.

## Using the canvas

- **Draw (right hand):** close a pinch in the air. Everyday pinch draws with the active ink; every
  time the pinch point moves more than **2.5 cm** (`BEAD_STEP`) from the last bead, another pooled
  3D stroke-node prism is placed along the trail, stretched and oriented along the stroke velocity.
  Release the pinch to finish the stroke.
- **Brush Palette Dock (left of view):** a floating additive-optics dock at `x = -0.44 m`,
  `0.62 m` ahead along the head's flattened corridor, with five 12 cm-spaced luminous ink orbs:
  - index 0 — **Blood Crimson** (`#ff2e58`)
  - index 1 — **Prism Cyan** (`#38bdf8`)
  - index 2 — **Solar Amber** (`#ffb020`)
  - index 3 — **Neon Emerald** (`#2dff86`)
  - index 4 — **Pure White** (`#ffffff`)

  Orb heights above eye level are `+0.22, +0.12, +0.02, -0.08, -0.18 m`. Pinch an orb (with either
  hand) to select it; it lights up with a larger halo and spinning ring.
- **Undo pedestal:** amber tile at `x = -0.50 m, y = -0.32 m, 0.60 m` ahead. Pinch it to remove the
  most recent stroke (the opening signature emblem counts as the first stroke).
- **Clear pedestal:** crimson tile at `x = -0.38 m, y = -0.32 m, 0.60 m` ahead. Pinch it to hide
  every stroke node and leave a clean canvas.
- **Opening emblem:** boot pre-draws a sleek prismatic Aura "A" inside a glowing diamond aura frame
  (30 pooled nodes, stroke 1), so frame 1 is already a complete holographic composition.

## Rendering and pooling

- A fixed pool of **192 glowing 3D stroke-node prisms** (hexagonal prisms rendered with an additive
  glow material) is spawned hidden once in `setup`. Drawing recycles the oldest node when the ring
  fills; warm frames perform **zero heap allocations**.
- The 234 total entities (192 stroke nodes, 5 palette orbs × core/halo/ring, Undo/Clear pedestals
  and prism icons, dock frame, hand cursors and VR dressing) are all pre-allocated hidden. Warm
  frames issue no allocations and stay within 4–5 draws.
- AR (`MODE_AR`) writes a pure black environment so black is clear passthrough. VR and flat modes
  add a midnight grid floor, far aura glows and drifting motes.
- The host menu (`f.menu_open`) pauses drawing, time and dock interaction while hand tracking and
  rendering continue.

## Wasm exports (`bxr.abi` v1)

| Export | Purpose |
|---|---|
| `bxr_boot(cfg)` | Boots the canvas. Wants `WANT_VR \| WANT_AR \| WANT_HANDS`, target 120 Hz, max 1024 instances / 64 draws / 128 events. |
| `bxr_frame(h, in, out, inst, draws, events, env)` | Decodes input, tracks hands, advances/draws one frame, finishes the frame. |
| `bxr_mesh_info(h, id, out)` | Vertex/index counts and revision for the five meshes (hex prism, orb sphere, soft halo disc, ring torus, grid plane). |
| `bxr_copy_mesh(h, id, verts, indices)` | Copies mesh geometry for renderer sync. |
| `bxr_copy_materials(h, out)` | Copies the four materials (additive glow ink, soft halo, additive unlit ring, grid). |
| `bxr_free(h)` | Releases the state box. |
| `wb_state(h, out)` | Writes 16 state words and returns the count written. |
| `wb_set_color(h, color_idx)` | Selects brush colour 0..4 programmatically; out-of-range values are ignored. |
| `wb_undo(h)` | Removes the most recently drawn stroke. |
| `wb_clear(h)` | Hides every stroke node. |

### `wb_state` words

| Index | Word | Meaning |
|---|---|---|
| 0 | `color` | Active brush index, 0..4. |
| 1 | `active_nodes` | Live stroke-node prisms out of 192. |
| 2 | `active_strokes` | Distinct stroke ids among live nodes. |
| 3 | `undos` | Successful undo operations. |
| 4 | `clears` | Clear operations. |
| 5 | `pool_size` | 192. |
| 6 | `target_hz` | 120. |
| 7 | `frames` | Frames stepped on this handle (not reset by clear/undo). |
| 8 | `drawing` | 1 while the right pinch is laying down a stroke. |
| 9 | `time_ms` | Simulated clock in milliseconds; frozen while paused. |
| 10 | `last_stroke` | Highest stroke id still present on the canvas (0 when empty). |
| 11 | `total_nodes` | Total node prisms placed since boot, including emblem and recycled ones. |
| 12 | `palette_hits` | Brush orbs selected by pinch. |
| 13 | `emblem_nodes` | Nodes in the opening signature emblem (30). |
| 14 | `strokes_issued` | Next stroke id to be issued (starts at 2 after the emblem). |
| 15 | `brushes` | 5. |

## Build and test

```sh
node tools/build-whiteboard.mjs                  # -> dist/aura-whiteboard.wasm + site/xr/aura-whiteboard.wasm
node --test tests/aura-whiteboard.test.mjs       # Node integration tests incl. zero page growth
```

`xr-engine/whiteboard` is a standalone Blood workspace (`workspace.blood` + `package.lock`) so the
root `workspace.blood` stays untouched. `tools/build-whiteboard.mjs` refreshes the git-ignored
`engine/` copies of `abi`, `geo`, `input` and `world` from `vendor/blood-xr/engine` before building.
