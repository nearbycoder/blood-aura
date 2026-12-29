# Blood Aura IMAX Cinema Stage

Standalone Blood 0.0.26 spatial stage for XREAL Aura, built with Blood XR (`bxr.abi` v1).
It lives apart from the root `xr-engine/` stage and keeps its own `workspace.blood`.

## Build

```sh
node tools/build-cinema.mjs
node --test tests/aura-cinema.test.mjs
```

Outputs:

- `dist/aura-cinema.wasm`
- `site/xr/aura-cinema.wasm`

Blood only admits workspace members inside a workspace's own root, and the shared repo
`workspace.blood` is intentionally left untouched. `tools/build-cinema.mjs` therefore stages a
throwaway workspace under the system temp directory whose root is the common ancestor of
`xr-engine/cinema` and `vendor/blood-xr/engine/*`, keeping the package's
`../../vendor/blood-xr/engine/*` dependency paths verbatim.

## Frame contract

- `bxr_boot` / `bxr_frame` / `bxr_mesh_info` / `bxr_copy_mesh` / `bxr_copy_materials` /
  `bxr_copy_text` / `bxr_loaded` / `bxr_restore` / `bxr_free`: standard `bxr.abi` v1.
- `CFG_TARGET_HZ = 90`, `CFG_WANTS = WANT_VR | WANT_AR | WANT_HANDS | WANT_ANCHORS`,
  `CFG_MAX_INSTANCES = 4096`, `CFG_MAX_DRAWS = 512`, `CFG_MAX_EVENTS = 128`.

## Live commands

`cinema_command(handle: u64, op: u32, val: f32) -> u32` returns `0` on success, `1` for an unknown
opcode.

| Op | Name | `val` |
| --- | --- | --- |
| 0 | `CMD_SET_CURVATURE` | degrees `0..50` |
| 1 | `CMD_SET_ASPECT` | index `0 = 16:9`, `1 = 21:9`, `2 = 2.39:1` |
| 2 | `CMD_SET_ENVIRONMENT` | index `0 = Additive Void`, `1 = Starfield Dome`, `2 = Crimson Aurora`, `3 = Midnight Drive-In` |
| 3 | `CMD_SET_SIZE` | diagonal inches `100..300` |
| 4 | `CMD_SET_AMBIENT` | rim halo intensity `0..1` |
| 5 | `CMD_SET_DISTANCE` | screen centre distance `2..8` metres |
| 6 | `CMD_SET_LUMINANCE` | simulated cinema luminance `0..1` |
| 7 | `CMD_SET_SCRUB` | film timeline `0..1` |
| 8 | `CMD_CYCLE_ASPECT` | cycles 16:9 -> 21:9 -> 2.39:1 |
| 9 | `CMD_CYCLE_ENVIRONMENT` | cycles environ 0 -> 1 -> 2 -> 3 -> 0 |
| 10 | `CMD_RESET` | restores defaults |

Values are clamped to their ranges; NaN clamps to the low end.

## Status words

`cinema_state(handle: u64, out: [u32]) -> u32` writes up to 16 words and returns the count:

| Word | Meaning |
| --- | --- |
| 0 | ABI version (`1`) |
| 1 | environment index `0..3` |
| 2 | aspect index `0..2` |
| 3 | curvature in centi-degrees (`0..5000`) |
| 4 | diagonal size in inches (`100..300`) |
| 5 | ambient halo intensity permille (`0..1000`) |
| 6 | screen distance in millimetres (`2000..8000`) |
| 7 | smoothed simulated luminance permille |
| 8 | frames stepped |
| 9 | elapsed seconds * 1000 |
| 10 | active slider (`0` scrub, `1` curve, `2` dim, else `0xffffffff`) |
| 11 | target refresh Hz (`90`) |
| 12 | derived screen width in millimetres |
| 13 | aspect ratio permille (`1778`, `2333`, `2390`) |
| 14 | film scrub position permille |
| 15 | successful command count |

## Features

- **9-panel curved theater screen**: flat `0°` through deep `50°` IMAX curve, `100"` to `300"`
  virtual diagonal, `16:9` / `21:9` / `2.39:1` aspect ratios. Five smooth cinematic scene palettes
  (golden dunes, ocean, crimson nebula, emerald canopy, violet night) auto-advance along the film
  timeline, with layered picture bands and seam/bezel geometry.
- **Reactive Ambilight Rim Halo**: top, bottom and side optical strips plus eight bloom cards whose
  brightness follows the smoothed simulated cinema luminance (plus a gentle pulse).
- **Four theater environs**:
  - `0 Additive Void`: pure black environment for transparent passthrough / XREAL Aura Level-5
    dimming.
  - `1 Starfield Dome`: 72 dome stars and 7 curved geodesic constellation rings.
  - `2 Crimson Aurora`: 24 layered crimson/magenta/amber ribbon curtains.
  - `3 Midnight Drive-In`: moon and halo, 36 stars, horizon glows, lane markers, 8 glowing speaker
    posts, 6 parked car silhouettes with pulsing red tail lights (car bodies and ground are VR-only;
    additive lights persist over AR passthrough).
- **Floating hand-reachable theater controls** below the screen:
  - left slider = film **scrub**
  - middle slider = screen **curve**
  - right slider = halo **dimming / ambient glow**
  - four environment selector orbs below the sliders (Void / Starfield / Aurora / Drive-In)
  - pinch-touch or controller/aim-ray drag; knobs, fills, ticks and halos react live.
