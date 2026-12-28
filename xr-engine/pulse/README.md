# Aura Pulse

A hands-first 120 Hz spatial reflex and rhythm arcade mini-game for XREAL Aura, written in Blood
0.0.25 on Blood XR (`bxr.abi` v1). It runs additively over AR passthrough and shows a glowing
midnight grid in VR / flat previews.

## Play

- **Cyan** (`#38bdf8`) orbs are caught with the **left hand**.
- **Crimson** (`#ff2e58`) orbs are caught with the **right hand**.
- Orbs accelerate from the far aura gate down the 70-degree corridor to a comfort catch disc
  0.66 m ahead of the eye. Put the matching hand into the orb's shrinking reticle; a matching hand
  within 0.24 m as the orb arrives catches it. Controllers work the same way through the grip pose.
- Three consecutive catches raise the multiplier one step: `1x -> 2x -> ... -> 8x`. Each catch
  scores `100 x multiplier`. The eight arcs of the score ring light with the multiplier.
- A missed or wrong-hand orb breaks the combo and flashes the ring amber. Nothing else is lost.
- Waves accelerate: the beat tightens from 0.42 s to 0.20 s and flight time from 0.86 s to 0.50 s.
- On a desktop or touch page, point at the reticle and **click / tap** to catch any orb within
  0.30 m. Hovering without a tap does not catch.
- The round opens with a four-orb salvo already in flight (arrivals at 0.18, 0.36, 0.54 and 0.72 s)
  so there is no dead air at boot or after a reset.
- The headset menu pauses the round (`f.menu_open`): time, orbs, score and misses freeze while
  tracking and drawing continue.

## Rendering

- Orb cores, halos and particle bursts use additive glow materials; ring arcs, reticles and HUD use
  additive two-sided unlit depth-less arcs. AR (`MODE_AR`) writes a pure black environment so black
  is clear passthrough. VR and flat modes add a midnight sky, grid floor, horizon rings, far glows
  and drifting motes.
- All 334 entities (32 orbs x 3, 192 particles, 8 burst rings, hand/pointer markers, HUD, dressing)
  are spawned hidden once in `setup`. Warm frames do no heap allocations (`pulse_tests.blood`
  asserts this over 720 frames spanning waves, spawns and misses) and stay in four or five draws.

## Wasm exports (`bxr.abi` v1)

| Export | Purpose |
|---|---|
| `bxr_boot(cfg)` | Boots the round. Wants `WANT_VR \| WANT_AR \| WANT_HANDS`, target 120 Hz, max 1024 instances / 64 draws / 128 events. |
| `bxr_frame(h, in, out, inst, draws, events, env)` | Decodes input, advances/renders one frame, finishes the frame. |
| `bxr_mesh_info(h, id, out)` | Vertex/index counts and revision for the five meshes (orb sphere, soft halo disc, ring torus, HUD arc, grid plane). |
| `bxr_copy_mesh(h, id, verts, indices)` | Copies mesh geometry for renderer sync. |
| `bxr_copy_materials(h, out)` | Copies the four materials (glow core, additive halo, additive unlit ring, grid). |
| `bxr_free(h)` | Releases the state box. |
| `pulse_state(h, out)` | Writes 16 state words and returns the count written. |
| `pulse_reset(h)` | Clears score, combo, pools and relaunches the opening salvo. |

### `pulse_state` words

| Index | Word | Meaning |
|---|---|---|
| 0 | `score` | Points scored this round. |
| 1 | `combo` | Consecutive catches; resets to 0 on a miss. |
| 2 | `wave` | Current wave, starting at 1. |
| 3 | `hits` | Orbs caught this round. |
| 4 | `misses` | Orbs dropped this round. |
| 5 | `mult` | Current multiplier, 1..8 (`min(8, 1 + combo / 3)`). |
| 6 | `best_combo` | Highest combo reached this round. |
| 7 | `total` | `hits + misses`. |
| 8 | `active_orbs` | Orbs currently flying. |
| 9 | `wave_spawned` | Orbs launched in the current wave (including opening preseed). |
| 10 | `time_ms` | Round clock in milliseconds; frozen while paused. |
| 11 | `combo_step` | `combo % 3`, progress toward the next multiplier. |
| 12 | `active_particles` | Live burst particles out of 192. |
| 13 | `target_hz` | 120. |
| 14 | `frames` | Frames stepped on this handle (not reset by `pulse_reset`). |
| 15 | `wave_count` | Orbs in the current wave. |

## Build and test

```sh
node tools/build-pulse.mjs                  # -> dist/aura-pulse.wasm + site/xr/aura-pulse.wasm
node --test tests/aura-pulse.test.mjs       # Node integration tests
(cd xr-engine/pulse && ~/.blood/bin/blood test .)   # Blood unit tests, including zero-alloc check
```

`xr-engine/pulse` is a standalone Blood workspace (`workspace.blood` + `package.lock`) so the root
`workspace.blood` stays untouched. `tools/build-pulse.mjs` refreshes the git-ignored `engine/`
copies of `abi`, `geo`, `input` and `world` from `vendor/blood-xr/engine` before building.
