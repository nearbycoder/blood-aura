# Aura Solar System Orrery

A 120 Hz tabletop Solar System orrery for XREAL Aura, written in Blood 0.0.25 on Blood XR
(`bxr.abi` v1). It renders entirely with additive light in a pure black `#000000` AR passthrough
space, with a golden Sun, eight glowing planets, Earth's Moon, Saturn's segmented luminous rings,
thin orbital markers and 24 ambient starfield motes.

## Layout

- The whole orrery floats at tabletop height: centre `(0.0, 1.25, -1.6)` metres, 1.6 m ahead of a
  seated player.
- The **Sun** glows at the centre (`r = 0.085 m`) with two soft additive corona halos.
- Eight planets orbit in the XZ tabletop plane at Keplerian relative speeds:
  `omega = 0.060 / r^1.5`, so inner planets sweep faster and every orbit obeys `T^2 ~ r^3`.
  - Mercury, Venus, Earth, Mars, Jupiter, Saturn, Uranus, Neptune have distinct additive-friendly
    colours (peach, pale gold, azure, rust, amber, sand gold, cyan, cobalt).
  - Earth carries an orbiting Moon (`0.060 m` radius, `3.4 rad/s`).
  - Saturn carries two concentric rings of 12 luminous segments each (24 segments total), tilted in
    its local frame and slowly counter-spinning.
- Eight thin additive orbit-ring markers trace each planet's path; active selection brightens the
  matching orbit ring.
- 24 starfield motes drift and twinkle around the orrery in AR as well as VR/flat previews.

## Bare-hand interaction

- **Pinch near a planet** (thumb and index pinch within reach of a planet, roughly `0.065 m +
  planet radius`, scaled with the orrery) to select and latch it. Selection highlights the planet
  and orbit, shows a counter-rotating prism targeting reticle (cyan outer diamond, violet inner
  diamond, soft glow) and emits a chime and hand haptic pulse.
- **Two-hand pinch** scales the whole orrery from `0.5x` to `2.0x`: the distance between the two
  pinch points maps linearly to scale (`0.20 m = 0.5x`, `0.40 m = 1.0x`, `0.80 m = 2.0x`).
- **Single-hand pinch and slide** away from any planet adjusts time-warp speed from `0.0x` (pause)
  to `5.0x` (fast-forward). Speed changes by `1.0x` for every `0.10 m` of lateral hand movement
  from wherever the pinch began; releasing the pinch keeps the current speed.
- **Desktop/touch fallback**: clicking a planet under the cursor ray selects it.
- Opening the headset menu freezes both the orbital simulation clock and the round clock, while
  input tracking and rendering continue.

## Rendering and pooling

- Every pool entity (84 total) is spawned hidden once in `setup`:
  - Sun core (1) + corona halos (2)
  - Planet cores (8) + planet halos (8)
  - Moon core (1) + Moon halo (1)
  - Saturn ring segments (24)
  - Orbital ring markers (8)
  - Starfield motes (24)
  - Hand ring/halo markers (4)
  - Prism reticle: outer diamond, inner diamond and glow (3)
- Meshes: sphere, soft halo disc, orbit ring, Saturn ring segment and prism reticle diamond.
- Materials: additive glow core, additive soft halo and additive two-sided unlit ring material.
- AR mode writes a pure black environment (`ENV_SKY_*`, `ENV_SUN_COLOR` and fog all zero). VR and
  flat previews show a very dark deep-space sky.
- Warm frames allocate nothing: all per-frame updates only write transforms, tints, parameters,
  events and state words. `solar_tests.blood` asserts zero heap allocations over 720 frames and
  `tests/aura-solar.test.mjs` asserts zero WASM memory page growth over 480 interactive frames.

## Wasm exports (`bxr.abi` v1)

| Export | Purpose |
|---|---|
| `bxr_boot(cfg)` | Boots the orrery. Wants `WANT_VR \| WANT_AR \| WANT_HANDS`, target 120 Hz, max 1024 instances / 64 draws / 128 events. |
| `bxr_frame(h, in, out, inst, draws, events, env)` | Decodes input, advances/renders one frame, finishes the frame. |
| `bxr_mesh_info(h, id, out)` | Vertex/index counts and revision for the five shared meshes. |
| `bxr_copy_mesh(h, id, verts, indices)` | Copies mesh geometry for renderer sync. |
| `bxr_copy_materials(h, out)` | Copies the three additive materials. |
| `bxr_free(h)` | Releases the state box. |
| `solar_state(h, out)` | Writes 16 state words and returns the count written. |
| `solar_set_speed(h, speed_milli)` | Sets time-warp speed in thousandths of real time, clamped to `0..5000` (`0.0x..5.0x`). |
| `solar_select(h, planet_idx)` | Selects planet `0..7` (Mercury..Neptune); an index `>= 8` clears the selection. |

### `solar_state` words

| Index | Word | Meaning |
|---|---|---|
| 0 | `selected` | Selected planet index `0..7`, or `0xffffffff` (`NO_PLANET`) when none. |
| 1 | `speed_milli` | Time-warp speed in thousandths (`0..5000`, 1000 = 1.0x). |
| 2 | `scale_milli` | Orrery scale in thousandths (`500..2000`). |
| 3 | `sim_time_ms` | Accumulated orbital simulation time (scaled by speed), in milliseconds. |
| 4 | `time_ms` | Wall/round clock in milliseconds; frozen while the menu is open. |
| 5 | `frames` | Frames stepped on this handle. |
| 6 | `target_hz` | 120. |
| 7 | `planet_count` | 8. |
| 8 | `orbit_rings` | 8. |
| 9 | `saturn_segments` | 24. |
| 10 | `stars` | 24. |
| 11 | `entities` | Pre-allocated entity pool size (84). |
| 12 | `pinch_hands` | Number of hands currently held in a pinch (0..2). |
| 13 | `select_count` | Total selections made (hand, pointer or export). |
| 14 | `earth_angle_milli` | Earth's current orbital phase, thousandths of a revolution (`0..359999`). |
| 15 | `select_flash_milli` | Decaying selection highlight pulse, `0..1000`. |

## Build and test

```sh
node tools/build-solar.mjs                 # -> dist/aura-solar.wasm + site/xr/aura-solar.wasm
node --test tests/aura-solar.test.mjs      # Node integration tests
(cd xr-engine/solar && ~/.blood/bin/blood test .)   # Blood unit tests, including zero-alloc check
```

`xr-engine/solar` is a standalone Blood workspace (`workspace.blood` + `package.lock`) so the root
`workspace.blood` stays untouched. `tools/build-solar.mjs` refreshes the git-ignored `engine/`
copies of `abi`, `geo`, `input` and `world` from `vendor/blood-xr/engine` before building.
