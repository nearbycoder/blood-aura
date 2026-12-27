# Aura Synth

A 120 Hz 3D modular patch-cable spatial synthesizer for XREAL Aura, written in Blood 0.0.22 on
Blood XR (`bxr.abi` v1). Five curved modular rack bays float about 1.1 m ahead of the player in a
pure `#000000` additive void — no sky, fog, sun or lamp in any mode, so black is clear air through
XREAL Aura's additive optics and a true black stage in VR / flat previews.

## Instrument

- **Five curved rack bays** arranged along a gentle arc, each a curved glowing panel with a bright
  header trim and soft additive halo:
  - **VCO** — crimson `#ff2e58`
  - **VCF** — cyan `#38bdf8`
  - **LFO** — gold `#facc15`
  - **ADSR** — violet `#a855f7`
  - **Reverb** — emerald `#14dc6b`
- **Twelve rotary knobs** (3 on VCO, 3 on VCF, 2 each on LFO, ADSR and Reverb). Each knob has a
  body, a pointer tick and a halo; every knob eases toward its patch base combined with a live LFO
  and pulse wobble, so all twelve visibly rotate with modulation and re-settle when the patch steps.
- **Six glowing catenary patch cables** made of 6 sagging segments each (36 segments plus 12 plug
  ends) link the bays: VCO→VCF, VCF→Reverb, LFO→VCF, ADSR→Reverb, LFO→Reverb and ADSR→VCO. Cables
  shimmer, follow the rack arc, bow toward the eye and brighten with the bays they connect.
- **16-bar harmonic oscilloscope ribbon** floating above the rack. The 16 glowing bars sweep
  spectrally through the five bay hues, follow the harmonic waveform, patch tone, knob values and
  pulse / clock envelopes, above a glowing baseline rail.
- **Four synth patches** with distinct 12-knob base settings:
  0. Warm Bass, 1. Glass Bell, 2. Sub Drone, 3. Arp Blade.

## Interaction

- **Pointer / touch**: in flat mode or with a desktop / phone device, the cursor ray selects a bay;
  clicking or tapping it steps to the next synth patch and fires a harmonic pulse. Hovering only
  highlights the bay; holding the press does not retrigger.
- **Bare hands / controllers**: pinch or point into a bay volume (`0.185 m × 0.42 m` panel footprint
  with a `0.025 m` margin and `0.16 m` depth tolerance) to step the patch, fire a pulse, play a bay
  voice and buzz the hand. Entering another bay fires at once; bouncing back to the same bay waits
  out a 0.20 s debounce; holding does not repeat.
- Every interaction advances `patch` (`0..3`), sets `active_bay`, raises the interaction pulse
  envelope (which blooms the rack, knobs, cables and oscilloscope), and counts a touch/pulse.
- **Patch clock**: one harmonic step every 0.25 s (30 frames at 120 Hz) wraps across 16 steps,
  lights a bay, pulses the oscilloscope and plays a soft pentatonic chime.
- **Pause**: the headset menu (`f.menu_open`) freezes time, modulation, clock and triggers while
  rendering continues.

## Rendering

- Five meshes: curved bay panel, rounded glow/strip/cable/scope box, rotary knob cylinder, soft
  halo disc and torus ring. Five materials: curved panel glow, body glow, knob glow, additive halo
  and additive unlit ring — all additive and depth-write-free.
- All 122 entities are spawned hidden or shown once in `setup` (5 bays + 5 trims + 5 bay halos,
  36 knob parts, 36 cable segments + 12 cable plugs, 16 scope bars + 1 rail, 2 hand rings + 2 hand
  halos + cursor ring + cursor halo). Boot emits 120 visible instances in 5 draws.
- Warm frames perform no heap allocations (`synth_tests.blood` asserts this over 720 frames) and
  grow wasm linear memory by exactly `+0` pages across interaction, modulation and clock pulses.

## Wasm exports (`bxr.abi` v1)

| Export | Purpose |
|---|---|
| `bxr_boot(cfg)` | Boots the synthesizer. Wants `WANT_VR \| WANT_AR \| WANT_HANDS`, target 120 Hz, max 1024 instances / 64 draws / 128 events. |
| `bxr_frame(h, in, out, inst, draws, events, env)` | Decodes input, advances modulation / clock / interactions, renders one frame, finishes it. |
| `bxr_mesh_info(h, id, out)` | Vertex/index counts and revision for the five meshes. |
| `bxr_copy_mesh(h, id, verts, indices)` | Copies mesh geometry for renderer sync. |
| `bxr_copy_materials(h, out)` | Copies the five additive materials. |
| `bxr_free(h)` | Releases the state box. |
| `synth_state(h, out) -> u32` | Writes 8 live state words and returns the count written (up to 8). |
| `synth_trigger(h, bay)` | Steps the patch and fires a harmonic pulse at `bay` `0..4`; out-of-range is ignored. |
| `synth_set_patch(h, patch)` | Selects a patch, clamped to `0..3`. |

### `synth_state` words

| Index | Word | Meaning |
|---|---|---|
| 0 | `patch` | Current synth patch, `0..3` (default 0). |
| 1 | `active_bay` | Last triggered bay, `0..4` (VCO, VCF, LFO, ADSR, Reverb; default 0). |
| 2 | `pulses` | Interaction harmonic pulses fired. |
| 3 | `step` | Clock step, `0..15`. |
| 4 | `touches` | Total bay interactions from pointer and hands. |
| 5 | `energy` | Interaction pulse envelope, `0..100`. |
| 6 | `knobs` | Sum of the 12 knob values × 100 (0..1200). |
| 7 | `harmonic` | Dominant harmonic index `1..16` (`1 + (step + patch*3 + active_bay) % 16`). |

## Build and test

```sh
node tools/build-synth.mjs                  # -> dist/aura-synth.wasm + site/xr/aura-synth.wasm
node --test tests/synth-wasm.test.mjs       # BloodXrWasmSession integration + zero page growth
(cd xr-engine/synth && blood test .)        # Blood unit tests (allocation-free warm frames)
```

`xr-engine/synth` is a standalone Blood workspace (`workspace.blood` + `package.lock`) so the root
`workspace.blood` stays untouched. `tools/build-synth.mjs` refreshes the git-ignored `engine/`
copies of `abi`, `geo`, `input` and `world` from `vendor/blood-xr/engine` before building.
