# Aura Earth

A 90 Hz holographic 3D globe for XREAL Aura, written in Blood 0.0.22 on Blood XR (`bxr.abi` v1).
Everything floats additively in a pure `#000000` transparent void: a faceted Earth core, glowing
low-poly continents, ocean/continent latitude and meridian wireframe rings, tilted polar aurora
rings, six clickable global city beacons, four animated orbital satellites on great-circle flight
arcs, a prism city reticle and bare-hand markers.

## Layout

- The globe floats at centre `(0.0, 1.45, -1.5)` metres, radius `0.36 m` at `1.0x` zoom, with an
  axial tilt of `-23.4°` and a slow `0.085 rad/s` automatic spin.
- **Faceted Earth core** — a flat-shaded 320-triangle icosphere in deep additive ocean blue, with a
  subtle breathing pulse and glow parameter.
- **Continents** — 12 low-poly spherical landmass patches (North America, South America, Europe,
  Africa, Asia, India, Southeast Asia, Australia, Greenland, Antarctica, Japan, New Zealand) in
  alternating land-green and teal glow, attached to the spinning globe surface.
- **Ocean/continent wireframe rings** — 9 latitude rings (equator highlighted) and 12 meridian
  great circles (every third tinted teal-green as a land meridian), all following the globe's
  tilt, pitch and spin.
- **Tilted polar aurora rings** — 4 additive glow rings around the north and south poles (two per
  pole, inner and outer) in green, teal and violet, gently wobbling and breathing in brightness.
- **Six city beacons** — Tokyo, New York, London, San Francisco, Sydney and São Paulo. Each has a
  faceted golden beacon core, a soft additive halo and a billboarded ring marker.
- **Four orbital satellites on great-circle flight arcs** — four precessing great-circle ribbons in
  cyan, magenta, green and gold, each with a bright satellite core, halo and its own orbital
  phase and angular speed.
- **Focus reticle** — focusing a city shows a counter-rotating cyan/violet prism reticle with a
  soft glow at the selected beacon.

## Interaction

- **Pinch near a city beacon** (or click it on a desktop/touch page) to focus it, with a chime,
  hand pulse, haptic and prism reticle.
- **Single-hand pinch and drag** away from a city spins the globe horizontally and pitches it
  vertically (clamped to `±0.85 rad`).
- **Two-hand pinch** zooms the globe from `0.65x` to `1.65x`; the distance between pinch points maps
  linearly to zoom (`0.26 m = 0.65x`, `0.40 m = 1.0x`, `0.66 m = 1.65x`, clamped at both ends).
- **Desktop/touch**: drag to spin/pitch, use the wheel to zoom, click a city to focus it, or click
  and release empty space to cycle to the next city beacon.
- Opening the headset menu freezes the globe clock and auto-spin while tracking and drawing
  continue.

## Rendering and pooling

- Every pool entity (75 total) is spawned hidden once in `setup`:
  - Globe core (1), continents (12), latitude rings (9), meridian rings (12), aurora rings (4)
  - City core/halo/ring beacons (6 × 3 = 18)
  - Satellite core/halo (4 × 2 = 8) and flight arcs (4)
  - Focus reticle: outer, inner and glow (3)
  - Hand ring/halo markers (2 × 2 = 4)
- 7 meshes: flat-shaded globe icosphere, land patch, soft halo disc, thin ring, great-circle arc,
  prism reticle and faceted beacon icosphere.
- 5 additive materials: ocean core glow, continent glow, soft halo, unlit wireframe/arc lines and
  aurora glow.
- `MODE_AR`, `MODE_VR` and flat previews all write a pure black environment (`ENV_SKY_*`,
  `ENV_SUN_COLOR` and fog all zero).
- Warm frames allocate nothing: all per-frame updates only write transforms, tints, parameters,
  events and state words. `earth_tests.blood` asserts zero heap allocations over 720 frames and
  `tests/earth-wasm.test.mjs` asserts exact `+0` WASM memory page growth over 60 interactive frames.

## Wasm exports (`bxr.abi` v1)

| Export | Purpose |
|---|---|
| `bxr_boot(cfg)` | Boots the globe. Wants `WANT_VR \| WANT_AR \| WANT_HANDS`, target **90 Hz**, max 1024 instances / 64 draws / 128 events. |
| `bxr_frame(h, in, out, inst, draws, events, env)` | Canonical bxr.abi v1 frame: decodes input, steps and draws the globe, finishes the frame. |
| `bxr_step(h, in, out, inst, draws, events, env)` | Alias of `bxr_frame` for hosts that call the frame export `bxr_step`. |
| `bxr_mesh_info(h, id, out)` | Vertex/index counts and revision for the 7 shared meshes. |
| `bxr_copy_mesh(h, id, verts, indices)` | Copies mesh geometry for renderer sync. |
| `bxr_copy_materials(h, out)` | Copies the 5 additive materials. |
| `bxr_free(h)` | Releases the state box. |
| `earth_state(h, out)` | Writes 20 state words and returns the count written. |
| `earth_select(h, city_idx)` | Focuses city `0..5` (Tokyo, New York, London, San Francisco, Sydney, São Paulo); an index `>= 6` clears focus. |
| `earth_cycle_city(h)` | Cycles the focused city beacon to the next one (`0..5`). |
| `earth_set_zoom(h, zoom_milli)` | Sets zoom in thousandths, clamped to `650..1650` (`0.65x..1.65x`). |
| `earth_set_spin(h, spin_milli)` | Sets globe spin in millidegrees, wrapping at 360 degrees. |

### `earth_state` words

| Index | Word | Meaning |
|---|---|---|
| 0 | `selected` | Focused city index `0..5`, or `0xffffffff` (`NO_CITY`) when none. |
| 1 | `spin_milli` | Globe spin angle, millidegrees (`0..359999`). |
| 2 | `zoom_milli` | Globe zoom in thousandths (`650..1650`). |
| 3 | `time_ms` | Accumulated globe clock in milliseconds (frozen while menu is open). |
| 4 | `frames` | Frames stepped on this handle. |
| 5 | `target_hz` | 90. |
| 6 | `city_count` | 6. |
| 7 | `lat_rings` | 9. |
| 8 | `meridian_rings` | 12. |
| 9 | `aurora_rings` | 4. |
| 10 | `satellites` | 4. |
| 11 | `flight_arcs` | 4. |
| 12 | `continents` | 12. |
| 13 | `entities` | Pre-allocated entity pool size (75). |
| 14 | `pinch_hands` | Number of hands currently held in a pinch (0..2). |
| 15 | `select_count` | Total city focuses (hand, pointer, cycle or export). |
| 16 | `focus_flash_milli` | Decaying selection highlight pulse, `0..1000`. |
| 17 | `focus_lat_milli` | Focused city latitude encoded as `(lat + 90) * 1000`, or `0`. |
| 18 | `focus_lon_milli` | Focused city longitude encoded as `(lon + 180) * 1000`, or `0`. |
| 19 | `orbit_phase_milli` | First satellite orbital phase, millidegrees (`0..359999`). |

## Build and test

```sh
node tools/build-earth.mjs                 # -> dist/aura-earth.wasm + site/xr/aura-earth.wasm
node --test tests/earth-wasm.test.mjs      # Node integration tests
(cd xr-engine/earth && ~/.blood/bin/blood test .)   # Blood unit tests, including zero-alloc check
```

`xr-engine/earth` is a standalone Blood workspace (`workspace.blood` + `package.lock`) so the root
`workspace.blood` stays untouched. `tools/build-earth.mjs` refreshes the git-ignored `engine/`
copies of `abi`, `geo`, `input` and `world` from `vendor/blood-xr/engine` before building.
