# Aura Zen Garden

A 90 Hz spatial meditation garden for XREAL Aura, written in Blood 0.0.26 on Blood XR (`bxr.abi` v1).
It floats over AR passthrough on additive optics (pure black = transparent) and shows a deep midnight
sky in VR / flat previews.

## The garden

A floating raked sand tray hangs about a metre ahead of the eye, gently bobbing:

- **Raked luminous sand** — a pale glowing sand bed with nine static concentric grooves whose warm
  gold brightness breathes slowly, plus automatic warm-gold sand pulses that expand every 1.7 s.
- **Bonsai** — a bent trunk of nine tapered additive-glow capsule segments, with sixteen floating
  crimson / pink / pale cherry-blossom clusters and their soft halos swaying at the branch tips.
- **Koi pond** — a shallow glowing teal pond with a cyan rim and two faint inner rings. Six koi swim
  continuously: three on circular/elliptical orbits and three on figure-eight (Gerono lemniscate)
  paths, each with a wagging additive tail fin and a coloured glow halo.
- **Stone lantern** — six stacked rounded stone blocks with a flickering warm light box, a soft halo
  and a small warm point lamp that falls on the sand and tray (`bxr.abi.MATF_LAMP`). Twenty-four
  embers rise from the lantern and fade in a loop.
- **Fireflies** — thirty-two twinkling gold / green additive motes drift around the garden.
- **Moonlight** — a soft cool-blue directional light (`ENV_SUN_COLOR`) shades the lit stone, sand and
  water; in AR the sky, horizon, ground and fog words are exactly `#000000`. Every material is
  additive with no depth write so the garden only adds light to the real room.

## Interaction

Bare hands, controllers, desktop mouse clicks and transient pointers all work:

- **Pinch near the garden** (tracked index-finger pinch, or controller trigger): spawns a pair of
  expanding cyan ripple rings with a soft glow at the pinch point, sends a gentle chime and haptic
  pulse, and attracts all six koi toward the hand. The gathering point is clamped inside the pond
  (`POND_R * 0.68` from the pond centre) so koi swim toward the nearest pond edge when you pinch over
  the sand. Attraction holds for 3.6 s and eases out over about a second.
- A cyan hover reticle and glow follow each tracked hand over the tray and brighten on a pinch.
- **Desktop / touch / gaze-and-pinch**: a click or tap whose cursor ray meets the garden surface
  triggers the same cyan ripples, chime and koi attraction. Hovering without a press does nothing.
- Opening the headset menu (`f.menu_open`) pauses the garden: time, automatic pulses, ripples,
  attraction and pinches freeze, while frames still tick for the host.

## Zero warm-frame allocations

All **174 entities** are spawned hidden once in `setup` and live in parallel pools (tray & dressing,
sand rings, 16 ripple rings + 16 ripple glows, hand markers, 9 trunk segments, 16 blossoms + 16
blossom halos, 6 koi bodies + 6 tails + 6 halos, 6 lantern stones + light + halo, 32 fireflies + 24
embers). Warm frames only borrow the world and write transforms, tints and instance parameters. A
calm frame is **10 draws**, **138 instances** and **6,904 triangles**; a pinch with ripples and hand
markers adds two more draws-worth of pooled instances. `zen_tests.blood` asserts
`std.perf.heap_allocs()` is unchanged over 360 warm frames spanning automatic sand pulses, ripple
expiry and koi attraction; `tests/aura-zen.test.mjs` also checks WASM memory pages stay flat across
320 frames with a moving head and hovering hands.

## Wasm exports (`bxr.abi` v1)

| Export | Purpose |
|---|---|
| `bxr_boot(cfg)` | Boots the garden. Wants `WANT_VR \| WANT_AR \| WANT_HANDS`, target 90 Hz, max 512 instances / 64 draws / 64 events. |
| `bxr_frame(h, in, out, inst, draws, events, env)` | Decodes input, samples hands/pointers, advances and draws one frame, finishes the frame. |
| `bxr_mesh_info(h, id, out)` | Vertex/index counts and revision for the 9 meshes (tray, sand, pond, ring, halo disc, stone box, trunk capsule, blossom icosphere, koi fin). |
| `bxr_copy_mesh(h, id, verts, indices)` | Copies mesh geometry for renderer sync. |
| `bxr_copy_materials(h, out)` | Copies the 6 additive materials (stone, sand, water, glow, halo, unlit ring/fin). |
| `bxr_free(h)` | Releases the state box. |
| `zen_state(h, out)` | Writes 16 live state words and returns the count written. |
| `zen_ripple(h, x, z)` | Triggers a cyan ripple pair and koi attraction at a **world-space** `x, z` in metres, clamped onto the tray and pond. No chime, haptic or pinch counter. |
| `zen_reset(h)` | Clears the ripple pool, attraction, timers and pinch/pulse counters, bumps `resets`, and keeps the frame counter. |

### `zen_state` words

| Index | Constant | Meaning |
|---|---|---|
| 0 | `STATE_TIME_MS` | Garden clock in milliseconds; frozen while the menu is open; reset by `zen_reset`. |
| 1 | `STATE_TARGET_HZ` | 90. |
| 2 | `STATE_FRAMES` | Frames stepped on this handle (kept across `zen_reset`). |
| 3 | `STATE_RIPPLES` | Live ripple rings, 0..16 (hand ripples + automatic sand pulses). |
| 4 | `STATE_RIPPLES_SPAWNED` | Ripple rings spawned since boot/reset (2 per pinch/`zen_ripple`, 1 per auto pulse). |
| 5 | `STATE_PINCHES` | Hand/pointer pinch triggers since boot/reset (not incremented by `zen_ripple`). |
| 6 | `STATE_HAND_MASK` | Bit 0 left hand, bit 1 right hand, bit 2 desktop cursor/pointer, set while pinching over the garden. |
| 7 | `STATE_KOI` | 6. |
| 8 | `STATE_KOI_ATTRACTED` | 6 while koi are gathered toward the hand/ripple, else 0. |
| 9 | `STATE_ATTRACT_MS` | Attraction seconds remaining, in milliseconds (0..3600). |
| 10 | `STATE_ATTRACT_X` | f32 bits of the gathering point's world X (clamped in the pond). |
| 11 | `STATE_ATTRACT_Z` | f32 bits of the gathering point's world Z (clamped in the pond). |
| 12 | `STATE_FIREFLIES` | 32. |
| 13 | `STATE_EMBERS` | 24. |
| 14 | `STATE_RESETS` | Times `zen_reset` has been called. |
| 15 | `STATE_BLOSSOMS` | 16. |

## Build and test

```sh
node tools/build-zen.mjs                     # -> dist/aura-zen.wasm + site/xr/aura-zen.wasm
node --test tests/aura-zen.test.mjs          # Node integration tests
(cd xr-engine/zen && ~/.blood/bin/blood test .)   # Blood tests, including zero-alloc check
```

`xr-engine/zen` is a standalone Blood workspace (`workspace.blood` + `package.lock`) so the root
`workspace.blood` stays untouched. `tools/build-zen.mjs` refreshes the git-ignored `engine/` copies
of `abi`, `geo`, `input` and `world` from `vendor/blood-xr/engine` before building.
