# Aura Beat Grid

A 120 Hz 3D spatial step-sequencer and holographic hand-drum instrument for XREAL Aura, written in
Blood 0.0.28 on Blood XR (`bxr.abi` v1). It floats a curved 8-step x 4-track pad grid about 1 m
ahead of the player, runs additively over AR passthrough, and shows a glowing midnight grid in VR /
flat previews.

## Instrument

- **Tracks** (top to bottom):
  - **Kick** — crimson `#ff2e58`
  - **Snare** — cyan `#38bdf8`
  - **Hi-Hat** — gold `#facc15`
  - **Synth Lead** — violet `#a855f7`
- **Default groove** (8-bit step masks, LSB = step 0):
  - Kick `0x55` — steps 0, 2, 4, 6 (four-on-the-floor)
  - Snare `0x44` — steps 2, 6 (backbeat)
  - Hi-Hat `0xaa` — steps 1, 3, 5, 7 (offbeat)
  - Synth Lead `0xa9` — steps 0, 3, 5, 7 (rising motif)
- **Timing**: eight eighth-note steps make one 4/4 bar. Each step lasts `30 / BPM` seconds
  (0.2419 s at the default 124 BPM; 0.25 s at 120 BPM = 30 frames at 120 Hz). Tempo is clamped to
  `60..180 BPM`. The playhead column sweeps smoothly across the curved grid and wraps from step 7
  back to step 0.
- **Visual feedback**: note pads glow in their track colour and bloom when the playhead reaches
  them; toggles flash the pad and swell its halo; four spectrum pillars above the grid bounce
  whenever their track triggers; triggered steps emit synthesized `SND_*` notes.
- **Hand interaction**: point a bare hand (tracked hand or controller pinch point) into any of the
  32 pad volumes to toggle it. Entering a different pad fires immediately, holding does not repeat,
  and bouncing back onto the same pad waits out a 0.18 s debounce. Each toggle plays a click, buzzes
  the hand and pulses the pad. A desktop / phone pointer can click or tap a pad (hover does not
  toggle). Editing works even while the sequencer transport is stopped.
- **Pause**: the headset menu (`f.menu_open`) freezes time, playhead and triggers while tracking and
  rendering continue.

## Rendering

- Curved backing panel plus 32 rounded pad bodies, 32 additive bloom halos, a sweeping additive
  playhead column with halo, four spectrum pillars with halos, and hand / pointer reticles. All are
  additive glow / unlit holograms that read cleanly over additive AR passthrough.
- AR (`MODE_AR`) writes a pure black environment so black is clear air. VR and flat previews add a
  midnight sky, grid floor, horizon rings, far glows and drifting motes.
- Every entity (98 total) is spawned hidden or set up once in `setup`. Warm frames do no heap
  allocations and grow wasm memory by zero pages, including across step triggers, hand toggles,
  haptics and 180 BPM playback.

## Wasm exports (`bxr.abi` v1)

| Export | Purpose |
|---|---|
| `bxr_boot(cfg)` | Boots the instrument. Wants `WANT_VR \| WANT_AR \| WANT_HANDS`, target 120 Hz, max 1024 instances / 64 draws / 128 events. |
| `bxr_frame(h, in, out, inst, draws, events, env)` | Decodes input, advances/renders one frame, finishes the frame. |
| `bxr_mesh_info(h, id, out)` | Vertex/index counts and revision for the five meshes (rounded pad/body, soft glow disc, ring torus, curved panel, grid plane). |
| `bxr_copy_mesh(h, id, verts, indices)` | Copies mesh geometry for renderer sync. |
| `bxr_copy_materials(h, out)` | Copies the four materials (glow body, additive halo, additive unlit ring/panel, grid). |
| `bxr_free(h)` | Releases the state box. |
| `beats_state(h, out) -> u32` | Writes 8 live state words and returns the count written (up to 8). |
| `beats_toggle(h, track, step)` | Toggles one pad (`track` 0..3 = kick, snare, hi-hat, lead; `step` 0..7). Out-of-range values are ignored. |
| `beats_set_bpm(h, bpm)` | Sets tempo in BPM, clamped to 60..180, keeping phase continuous. |
| `beats_set_playing(h, playing)` | Starts (non-zero) or stops (zero) the sequencer clock. |

### `beats_state` words

| Index | Word | Meaning |
|---|---|---|
| 0 | `playing` | 1 while the sequencer clock is rolling, 0 while stopped. |
| 1 | `bpm` | Current tempo, 60..180 (default 124). |
| 2 | `current_step` | Playhead step 0..7. |
| 3 | `mask_kick` | 8-bit kick step bitmask (bit `s` = step `s`). |
| 4 | `mask_snare` | 8-bit snare step bitmask. |
| 5 | `mask_hat` | 8-bit hi-hat step bitmask. |
| 6 | `mask_lead` | 8-bit synth lead step bitmask. |
| 7 | `active_trigger_mask` | 4-bit mask of tracks firing on `current_step` (bit 0 kick, bit 1 snare, bit 2 hi-hat, bit 3 lead); 0 while stopped. |

## Build and test

```sh
node tools/build-beats.mjs                  # -> dist/aura-beats.wasm + site/xr/aura-beats.wasm
node --test tests/aura-beats.test.mjs       # Node integration tests, including zero memory growth
```

`xr-engine/beats` is a standalone Blood workspace (`workspace.blood` + `package.lock`) so the root
`workspace.blood` stays untouched. `tools/build-beats.mjs` refreshes the git-ignored `engine/`
copies of `abi`, `geo`, `input` and `world` from `vendor/blood-xr/engine` before building.
