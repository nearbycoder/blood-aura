# Blood Aura — Blood XR Plugin Developer Guide

Build custom 3D spatial worlds, floating widgets, and games for **Blood Aura** using **[Blood XR](https://bloodxr.com/) / Blood 0.0.22**. One Blood codebase compiles to both targets Blood Aura ships:

| Target | Compiler invocation | Output | Runs in |
| :--- | :--- | :--- | :--- |
| **WebAssembly** (`wasm32-unknown-unknown`) | `blood build <pkg> --target wasm32-unknown-unknown --emit cdylib -o …wasm` | `dist/blood-aura.wasm` → `site/xr/blood-aura.wasm` | Web showcase, desktop/WebXR browser, live simulator |
| **Android ARM64** (`android-arm64`) | `blood build <pkg> --target android-arm64 --emit cdylib -o …so` | `dist/libblood_aura_xr.so` → `android/native-bloodxr/src/main/jniLibs/arm64-v8a/` | XREAL Aura via `libbloodxr_host.so` (JNI → OpenXR/SceneCore) |

Both targets speak **`bxr.abi` version 1** (the host contract defined in `vendor/blood-xr/engine/abi/abi.blood` and mirrored in `vendor/blood-xr/host/abi.js` and `android/native-bloodxr/src/main/cpp/abi.h`). Blood Aura adds a thin layer of `aura_*` scene hooks and `bxr_tool` voice hooks on top.

> **Reference implementation:** [xr-engine/](../xr-engine) is Blood Aura’s own 3D spatial OS stage — a complete, working Blood 0.0.22 package (`package.blood`, `exports.blood`, `commands.blood`, `stage.blood`). Read it alongside this guide. The engine packages live under [vendor/blood-xr/engine](../vendor/blood-xr/engine) (`bxr` world, `bxr.abi`, `bxr.geo`, `bxr.input`, `bxr.interact`, `bxr.anim`, `bxr.ui`, `bxr.play`, …).

---

## 1. How Blood Aura Hosts a World

```
                    xr-engine/ (or your package)
                   Blood source: stage.blood, commands.blood, exports.blood
                              │
             ┌────────────────┴────────────────┐
             ▼                                 ▼
   Site / Web showcase                  Android XR (XREAL Aura)
   site/xr/blood-aura.wasm              libblood_aura_xr.so (arm64-v8a)
   site/xr/host/ (Blood XR host JS)      │ dlopen/dlsym, bxr.abi v1
   WebGL2 / WebXR / desktop fallback     ▼
                                   libbloodxr_host.so  (bloodxr_host_jni.cpp)
                                   JNI bridge: BloodXrEngineBridge
                                   OpenXR / Jetpack XR SceneCore / Vulkan
```

- **Web host:** `vendor/blood-xr/host/core.js` (`Experience`) owns shared wasm buffers and calls `bxr_boot` + `bxr_frame`; `host/run.js` renders via WebGL2 and optionally enters WebXR. `tools/build-xr.mjs` copies `dist/blood-aura.wasm` and the host JS modules into `site/xr/`.
- **Android host:** `BloodXrEngineBridge` loads `libbloodxr_host.so`, which `dlopen`s `libblood_aura_xr.so` (or a `libraryPath` you pass), resolves the ABI symbols via `dlsym`, validates `CFG_VERSION == 1`, and steps frames with real XREAL Aura head/eye matrices, 26-joint hands, `MODE_AR` + `BLEND_ADDITIVE` and 120 Hz telemetry. If the `.so` is absent on a clean/CI checkout, the host serves a deterministic embedded fallback scene with the same draw/instance/material contract (`BloodXrEngineBridge.isNativeStageLoaded == false`).
- **Window manager:** a Blood XR world is a `WindowKind.BLOOD_XR_WORLD` spatial window (`launch_blood_xr_world`, `open_app(kind="blood_xr_world")`). `immersive = true` requests Full Space; `false` bounds it in a floating spatial container.

### Required `bxr_*` exports (bxr.abi v1)

| Export | C ABI (after Blood lowers slices) | Purpose |
| :--- | :--- | :--- |
| `bxr_boot` | `uint64_t bxr_boot(uint32_t *cfg, size_t cfg_len)` | Fill 16 config words, build hidden pools, return non-zero 64-bit handle |
| `bxr_frame` | `void bxr_frame(h, float *input, in_len, uint32_t *out, out_len, float *inst, inst_len, uint32_t *draws, draws_len, uint32_t *events, events_len, float *env, env_len)` | Step one frame, write instances / draws / events / env |
| `bxr_mesh_info` | `void bxr_mesh_info(h, id, uint32_t *out, out_len)` | Vertex count, index count, revision, stream room |
| `bxr_copy_mesh` | `void bxr_copy_mesh(h, id, float *verts, vlen, uint32_t *indices, ilen)` | Copy vertex (8 floats: pos, normal, uv) + index buffers |
| `bxr_copy_materials` | `void bxr_copy_materials(h, float *out, out_len)` | Copy `128 × 16` material table |
| `bxr_copy_text` | `uint32_t bxr_copy_text(h, id, uint8_t *out, out_len)` | Copy event/save text |
| `bxr_loaded` | `void bxr_loaded(h, kind, id, radius, triangles)` | Host finished a `LOAD_*` request |
| `bxr_restore` | `void bxr_restore(h, uint8_t *key, klen, uint8_t *value, vlen)` | Restore saved key/value pairs before first frame |
| `bxr_free` | `void bxr_free(h)` | Release the boxed state |

Blood Aura’s stage additionally exports `aura_command`, `aura_apply_command`, `aura_state`, and `bxr_tool` for live scene/voice control (§4). The native host resolves those optionally.

---

## 2. Prerequisites & Workspace Setup

| Tool | Version | Needed for |
| :--- | :--- | :--- |
| **Blood compiler** | **0.0.22** (pinned in `workspace.blood`) | All builds, `blood check`, `blood test` |
| Node.js | ≥ 20 (CI uses 22) | `npm run build:xr`, host tests |
| Clang + `wasm-ld` (LLD) | Clang 19+ | WebAssembly builds |
| Android NDK | r28+ (`28.0.13004108`) | `android-arm64` builds (`android-arm64` host lib) |
| JDK 21 + Android SDK 36 + CMake 3.22.1 | see CI | Android app / native host |

Install Blood:

```sh
curl -fsSLO https://github.com/anomalyco/blood/raw/HEAD/tools/install/install.sh
sh install.sh
export PATH="$HOME/.blood/bin:$PATH"
blood --version
```

Blood Aura’s workspace root contains:

```blood
// workspace.blood
Workspace {
    members: ["vendor/blood-xr/engine/*", "xr-engine"]
    toolchain: "0.0.22"
}
```

Useful offline references:

```sh
blood guide                 # language tour
blood guide std             # standard library
blood guide traps           # common traps and errors
blood map --sig 'bxr.*'     # print package signatures
blood check xr-engine       # typecheck + ownership
blood test xr-engine        # run package tests
```

After adding/changing a package or dependency, run `blood pkg lock` at the workspace root (the root `package.lock` pins `math`). Do not run `blood check` and `blood test` at the same time — one refuses while the other holds the workspace.

### Blood essentials for plugin authors

- No vector operators: write `a.add(b.scale(t))` (SMIL `simd<f32, 4>` values do have operators).
- **No global state.** State lives in a `std.hot` box held by a 64-bit handle from `bxr_boot`; never truncate the handle.
- `for i in 0..n` needs `n: u64` or a suffix: `0..16u64`. No `as`; use `x.to_f32()`, `x.to_u32()`.
- Closures can’t be stored in locals/fields; pass them inline or use `fn`.
- Bounds/overflow/shifts trap. Array lengths must be literals: `[bxr.Entity; 16]`; suffix the first element in a literal (`[0u32, 1]`).
- `move` is a keyword. `priv` hides an item in its file; mark public API `pub` with a `///` doc comment.
- `World.finish` is what empties the event queue; two `finish` calls after one `begin` repeat sounds.
- `f.dt == 0` on frames while the host menu is open; never divide by it.
- A package can only depend on members of its own workspace, so an external experiment needs its own `workspace.blood` with the engine packages or must live inside this workspace.

---

## 3. Step-by-Step: Build a Custom World

### Step 1 — Package manifest

Create a package (inside this repo, add it as a workspace member; or create a separate workspace with a copy of `vendor/blood-xr/engine`):

```text
xr-engine/my-world/
├── package.blood
├── exports.blood     # bxr.abi v1 boundary + aura hooks
└── world.blood       # your scene/game logic
```

`package.blood`:

```blood
/// My Blood Aura world — runs on XREAL Aura ARM64 and the web showcase.
Package {
    name: "my_world"
    deps: [
        Dep { name: "math", source: .Blood }
        Dep { name: "bxr", source: .Path { path: "../../vendor/blood-xr/engine/world" } }
        Dep { name: "bxr.abi", source: .Path { path: "../../vendor/blood-xr/engine/abi" } }
        Dep { name: "bxr.geo", source: .Path { path: "../../vendor/blood-xr/engine/geo" } }
        Dep { name: "bxr.input", source: .Path { path: "../../vendor/blood-xr/engine/input" } }
        Dep { name: "bxr.interact", source: .Path { path: "../../vendor/blood-xr/engine/interact" } }
        Dep { name: "bxr.ui", source: .Path { path: "../../vendor/blood-xr/engine/ui" } }
    ]
    caps: []
    ffi: Ffi { symbols: ["bxr_*", "myworld_*"] }
}
```

Paths are relative to the **package file’s directory** (as in `xr-engine/pulse/package.blood`, which uses `../../vendor/blood-xr/...`). If your package replaces the top-level stage at `xr-engine/`, use `../vendor/blood-xr/...` as in `xr-engine/package.blood`. Add optional packages only when needed: `bxr.anim` (strides/easing), `bxr.play` (play-kit: pools, pause, scores, sparks), `bxr.phys` (physics), `bxr.model` (JSON models). `caps: []` keeps the package dependency-free and sandboxed; `ffi` lists the symbols the host/host-loader needs.

### Step 2 — Define your scene (`world.blood`)

Every reusable object is a pooled entity spawned **hidden** at setup, then shown/moved/tinted per frame. Here is a complete minimal additive-optics world:

```blood
/// Minimal Blood Aura plugin world: a glowing, slowly spinning additive cube with a soft halo.
namespace my_world

/// Additive light on clear lenses: no depth write so glass and rims layer like holograms.
const ADD_FLAGS: u32 = bxr.abi.MATF_ADDITIVE | bxr.abi.MATF_TWO_SIDED | bxr.abi.MATF_NO_DEPTH_WRITE

/// All state is plain data owned by one `std.hot` box for the whole session.
pub struct MyWorld {
    time: f32
    cube: bxr.Entity
    halo: bxr.Entity
    tint: u32
}

/// Builds the world once at `bxr_boot`; every pool member is spawned hidden here.
pub fn setup() -> (bxr.World, MyWorld) {
    let w = bxr.World.new()

    let cube_mesh = w.mesh(bxr.geo.cuboid(math.Vec3.splat(0.18)))
    let halo_mesh = w.mesh(bxr.geo.soft_disc(0.5, 12))

    let crimson = bxr.light_of(0xFF3B5C)
    let cube_mat = w.material(bxr.Material {
        shade: bxr.abi.SHADE_GLOW,
        flags: ADD_FLAGS,
        color: math.Vec3.ONE,
        emissive: crimson,
        params: math.Vec4.new(1.4, 2.4, 0.0, 0.0),
    })
    let halo_mat = w.material(bxr.halo(crimson.scale(0.55), 2.6))

    let cube = w.spawn_hidden(cube_mesh, cube_mat)
    let halo = w.spawn_hidden(halo_mesh, halo_mat)
    w.set_shown(cube, true)
    w.set_shown(halo, true)

    (w, MyWorld { time: 0.0, cube, halo, tint: 0xffff_ffff })
}

/// Called once per frame from `bxr_frame` between `World.begin` and `World.finish`.
pub fn MyWorld.step(mut s: MyWorld, mut w: bxr.World, f: bxr.input.Frame) {
    let dt = if f.dt > 0.1 { 0.1 } else { f.dt }
    s.time += dt
    let t = s.time
    let pos = math.Vec3.new(
        std.f32.sin(t * 1.2) * 0.24,
        1.35 + std.f32.sin(t * 2.0) * 0.03,
        -1.65,
    )
    let pulse = 0.5 + 0.5 * std.f32.sin(t * 3.0)

    w.set_pos(s.cube, pos)
    w.set_rot(s.cube, math.Quat.from_rotation_y(t * 0.8))
    w.set_scale(s.cube, math.Vec3.splat(1.0))
    w.set_color(s.cube, s.tint)
    w.set_param(s.cube, 0.5 + 0.5 * pulse)

    w.set_pos(s.halo, pos)
    w.set_rot(s.halo, math.Quat.IDENTITY)
    w.set_scale(s.halo, math.Vec3.splat(0.62 + 0.06 * pulse))
    w.set_color(s.halo, bxr.rgba(0.35, 0.45, 0.65, 1.0))
    w.set_param(s.halo, 0.25 + 0.25 * pulse)
}
```

Key points:

- `w.mesh(...)`, `w.material(...)` are called **once** at setup. Changing a material later needs `w.update_material(id, material)`; entity transforms/colors/params are cheap per frame (`set_pos`, `set_rot`, `set_scale`, `set_color`, `set_param`).
- `bxr.abi.SHADE_UNLIT`, `SHADE_GLOW` and `bxr.halo(...)` are the building blocks of additive optics. `bxr.rgba(r,g,b,a)` packs linear RGBA into the instance tint expected by `set_color`.
- `BX` additive flags matter: `MATF_ADDITIVE` means the pixel adds to the real world, `MATF_NO_DEPTH_WRITE` stops glass hiding what is behind it, `MATF_TWO_SIDED` keeps quads visible from both sides.
- For panels/widgets use `bxr.ui.Panel` and `bxr.ui.Holder` instead of hand-laying quads (§4.3).

### Step 3 — Wire the `bxr.abi` v1 boundary (`exports.blood`)

Copy the exact structure from [xr-engine/exports.blood](../xr-engine/exports.blood) (state box + hot lease). This template exports your world with 120 Hz target, additive AR/VR/desktop support, and optional `aura_*` / `bxr_tool` hooks:

```blood
/// bxr.abi v1 boundary for My World + Aura scene hooks.
namespace my_world

struct State {
    world: bxr.World
    player: MyWorld
}

const KEY: std.hot.BoxKey<State> = std.hot.box_key<State>()

priv fn open(h: u64) -> (std.hot.BoxLease<State>, State) {
    match std.hot.try_box_ticket<State>(h, KEY) {
        .Claimed(ticket) => std.hot.box_open<State>(move ticket)
        .Invalid | .Busy => {
            assert false
            open(h)
        }
    }
}

priv fn close(move lease: std.hot.BoxLease<State>, move s: State) {
    std.hot.box_restore<State>(move lease, move s)
}

@export("bxr_boot")
pub fn bxr_boot(mut cfg: [u32]) -> u64 {
    cfg[bxr.abi.CFG_VERSION] = bxr.abi.VERSION
    cfg[bxr.abi.CFG_MAX_INSTANCES] = 512
    cfg[bxr.abi.CFG_MAX_DRAWS] = 64
    cfg[bxr.abi.CFG_MAX_EVENTS] = 32
    // WANT_AR is required for XREAL Aura additive passthrough; include VR for desktop preview.
    cfg[bxr.abi.CFG_WANTS] = bxr.abi.WANT_VR | bxr.abi.WANT_AR | bxr.abi.WANT_HANDS
    cfg[bxr.abi.CFG_TARGET_HZ] = 120
    let (world, player) = setup()
    std.hot.box_new<State>(State { world, player })
}

@export("bxr_frame")
pub fn bxr_frame(
    h: u64, mut input: [f32],
    mut out: [u32], mut inst: [f32], mut draws: [u32], mut events: [u32], mut env: [f32],
) {
    let (lease, s) = open(h)
    let f = bxr.input.Frame.decode(input)
    s.world.rig.apply(mut f)
    bxr.input.write_views(f, mut input)
    s.world.begin()
    s.player.step(mut s.world, f)
    s.world.finish(f, mut out, mut inst, mut draws, mut events, mut env)
    out[bxr.abi.OUT_BODIES] = 0
    out[bxr.abi.OUT_HOLDS] = 0
    close(move lease, move s)
}

@export("bxr_mesh_info")
pub fn bxr_mesh_info(h: u64, id: u32, mut out: [u32]) {
    let (lease, s) = open(h)
    s.world.mesh_info(id, mut out)
    close(move lease, move s)
}

@export("bxr_copy_mesh")
pub fn bxr_copy_mesh(h: u64, id: u32, mut verts: [f32], mut indices: [u32]) {
    let (lease, s) = open(h)
    s.world.copy_mesh(id, mut verts, mut indices)
    close(move lease, move s)
}

@export("bxr_copy_materials")
pub fn bxr_copy_materials(h: u64, mut out: [f32]) {
    let (lease, s) = open(h)
    s.world.copy_materials(mut out)
    close(move lease, move s)
}

@export("bxr_copy_text")
pub fn bxr_copy_text(h: u64, id: u32, mut out: [u8]) -> u32 {
    let (lease, s) = open(h)
    let n = s.world.copy_text(id, mut out)
    close(move lease, move s)
    n
}

@export("bxr_loaded")
pub fn bxr_loaded(h: u64, kind: u32, id: u32, radius: f32, triangles: u32) {
    let (lease, s) = open(h)
    s.world.loaded(kind, id, radius, triangles)
    close(move lease, move s)
}

@export("bxr_restore")
pub fn bxr_restore(h: u64, key: [u8], value: [u8]) {
    let (lease, s) = open(h)
    s.world.restore(key, value)
    close(move lease, move s)
}

@export("bxr_free")
pub fn bxr_free(h: u64) { let _ = std.hot.box_take<State>(h) }
```

**Config words (`CFG_*`) checklist**

- `CFG_VERSION = 1` — the host rejects any other version (`ExperienceError('version')` on web; boot failure on Android).
- `CFG_MAX_INSTANCES` / `CFG_MAX_DRAWS` / `CFG_MAX_EVENTS` — the host allocates its shared buffers to these sizes **once**. Request only what you need; Blood Aura’s stage asks for `4096 / 512 / 128`.
- `CFG_WANTS` — bitset: `WANT_VR` (1), `WANT_AR` (2), `WANT_HANDS` (4), `WANT_PLANES` (8), `WANT_DEPTH` (16), `WANT_LIGHT` (32), `WANT_ANCHORS` (64), plus optional menu bits (`WANT_NO_MENU`, `WANT_MENU_RIGHT`, `WANT_RUN_ON`). Include **`WANT_AR`** so the same build boots on XREAL Aura; include `WANT_VR` for desktop/emulator preview.
- `CFG_TARGET_HZ = 120` on XREAL Aura (72 / 90 / 120 supported; `0` lets the host choose).

**Conventions:** metres, seconds, radians; right-handed `+X` right, `+Y` up, `-Z` forward; poses are 7 floats (`x y z qx qy qz qw`); matrices are column-major; projection uses OpenGL depth (`-1..1`). Blood lowers slice parameters to **pointer + length** pairs, which is why the C ABI and the JS host pass linear-memory buffers.

### Step 4 — Build with zero-allocation pools

Blood Aura targets **120 Hz (8.33 ms/frame)** while running Android apps, voice, and several windows. The Blood XR speed rule is: **allocate during `setup`, never during warm frames.**

1. **Spawn hidden in setup, toggle only on change.** `w.spawn_hidden(mesh, material)` creates a slot in the world’s parallel arrays; hidden entities cost almost nothing. Cache the boolean shown state and call `w.set_shown` only when it flips (see `panel_shown` in `xr-engine/stage.blood`).
2. **Use fixed-size arrays and the pool pattern.** `[bxr.Entity; 16]`, `[math.Vec3; 16]`, `[bool; 16]`. Do not `Vec.push` / `reserve` inside a frame.
3. **Write hot helpers well.**
   - Use `@inline(always)` for tiny helpers and `@inline(never)` for large helpers that would otherwise be copied into every call site.
   - Pass arrays read in a hot loop as function parameters (reaching them through a struct reloads on every iteration).
   - Use `simd<f32, 4>` for hot loops; `math.Vec3` maths does not auto-vectorize, and `Quat.mul_vec3` normalizes every time — cache a `Mat3` when transforming many points.
   - In hot loops write `if a > b { a } else { b }` rather than `std.f32.max/min` (which branch for NaN).
4. **Never open/edit `World.finish` twice.** Call `begin → step → finish` exactly once per `bxr_frame`.
5. **Test it.** Wrap a warm-frame test in `std.perf.heap_allocs()` and assert zero allocations after setup. `blood test` runs unit tests; `tests/xr-engine.test.mjs` shows an end-to-end host test pattern (boot, step 60+ frames, validate buffers, commands).
6. **Check `f.dt == 0`.** While the headset menu is open the world gets frames with zero `dt`; don’t divide by it and don’t mutate simulation state when `dt == 0`.
7. **Reuse events sparingly.** Sounds/haptics are emitted via `w.sound(...)` / `w.haptic(...)` and are drained by `World.finish`; don’t fire every frame for the same state change.

### Step 5 — Additive optics (`BLEND_ADDITIVE`) & XREAL Aura look

The host passes `f.mode` (`MODE_FLAT`, `MODE_VR`, `MODE_AR`) and `f.blend` (`BLEND_OPAQUE`, `BLEND_ALPHA`, `BLEND_ADDITIVE`) every frame. On XREAL Aura the native host configures `MODE_AR` + `BLEND_ADDITIVE` (1920×1200 per eye, 120 Hz); the web showcase uses `BLEND_ADDITIVE` in its XREAL Aura preview.

```blood
let additive = f.mode == bxr.abi.MODE_AR || f.blend == bxr.abi.BLEND_ADDITIVE
```

Rules for additive worlds (mirrors `xr-engine/stage.blood`):

- **Pure black (`#000000`, zero tint) is transparent.** Never draw dark opaque slabs or fake shadows; they simply vanish. Use thin luminous rims, `bxr.halo` soft glows, and low-alpha glass tints (`0.045` additive vs `0.085` in VR).
- **Clear the environment for AR.** Set `w.env.sky_top = ZERO`, `sky_horizon = ZERO`, `sky_ground = ZERO`, `fog_start = 0`, `fog_end = 0` in AR; hide grid, horizon rings and motes that only make sense in a VR/desktop preview. Keep `w.env.exposure = 1.0`.
- **Layering:** `ADD_FLAGS = bxr.abi.MATF_ADDITIVE | bxr.abi.MATF_TWO_SIDED | bxr.abi.MATF_NO_DEPTH_WRITE`. For translucent (non-additive) surfaces use `Material.see_through()`; set `Material.layer` (higher draws later) for a button on a translucent panel.
- **Color is linear light.** Material colors are linear before tone mapping, so `1.0` shows as mid-grey. Use `bxr.light_of(0xRRGGBB)` for approximate sRGB colors, `bxr.ui.light(hex, exposure)` for exact screen colors, and `bxr.rgba(...)` for instance tints.
- **Design within the comfort cone:** the XREAL Aura FOV is 70° diagonal (`61.4° × 40.7°`); keep UI in the central `54° × 34°` (default Blood XR panel width `0.28 m` at `0.6 m` ≈ 26° — see `bxr.ui.Panel`). Remember the panel faces the eye via `bxr.ui.facing(base, eye)`.
- **Glass panel recipe** from `stage.blood`: 3 curved quads (center + left/right at `±curve/2`), thin top/bottom/side frame bars (`bar = clamp(width * 0.012, 0.006, 0.020)`), a title pill, and a soft halo behind it. Every panel reads as floating glass rather than a card.
- **Voice orb / feedback:** use `bxr.anim.ease(.InOutSine, …)`, `SND_CHIME`, `SND_GRAB`, `SND_DROP`, `SND_CLICK` and `w.haptic(hand, strength, ms)`.

### Step 6 — Input: hands, controllers, gaze, One Euro smoothing

Read input through the Blood XR helpers, not raw buffers:

```blood
let tracker = bxr.input.Tracker.new()      // in setup / state
tracker.update(f)                          // each frame
let actors = bxr.interact.actors(tracker, f)
```

- `bxr.input.Tracker` gives `hands[0]`/`hands[1]` with `aim`, `grip`, `palm_to_face`, `pinch`/`select`/`grab` states (`down`/`held` edge + level), and joint access when `WANT_HANDS` is granted.
- `bxr.interact.Hands.new(mut w, skin, look)` draws hands in VR/desktop and lets you set `hands.tool[i] = true` when a hand holds a tool.
- `bxr.input.HandShape.measure(f, hand)` returns normalized `curl`, `pinch`, `grasp`, `palm_normal`, `pinch_point`, and a `Gesture` (`Point`, `OpenPalm`, `Fist`, `ThumbsUp`). Use it for palm-out menus and thumb-index taps.
- **One Euro smoothing:** use `bxr.input.PoseFilter` with `bxr.input.Smoothing { cutoff, gain_pos, gain_rot }` (source: `vendor/blood-xr/engine/input/steady.blood`). It filters position with lerp and rotation with nlerp, speeds the cutoff up with speed (low-passed at 1 Hz), primes the first sample, holds on `dt <= 0`, and `carry()` handles teleports. `bxr.input.History` gives a least-squares velocity from a 0.1 s window (useful for throws/flicks).
- **Offering rays:** call `w.offer(hand, metres)` when your aim ray is over something interactive so the host draws the targeting ray and haptics feel connected.
- **Voice orb pattern:** in `stage.blood`, pinch/touch the orb (`ray_sphere` + proximity < `0.22 m`) cycles `idle → listening → thinking → speaking`; replace that with real voice state from `aura_command(OP_SET_VOICE, …)` when integrated.

### Step 7 — Floating widgets & panels (`bxr.ui`)

Blood XR has a full spatial UI kit, so build widgets with `Panel` rather than hand-rolling text geometry:

```blood
let kit = bxr.ui.Kit.new(mut w, bxr.ui.Theme.additive())
let panel = bxr.ui.Panel.new(kit, bxr.ui.PanelStyle { width: 0.28 })
let _ = panel.title("My Widget")
let toggle = panel.toggle("Glow", true)
let volume = panel.slider(0.0, 1.0, 0.8)
let _ = panel.button("Close")
```

- Build once (`p.build(mut w, bxr.input.Pose { pos: …, rot: … })`), then each frame feed pointers: `Panel.pointer_from` / `Panel.poke_from`, act on returned events, and `panel.update(mut w, f.dt, f.blend)`.
- Use `bxr.ui.Holder.new(mut w, kit, bxr.ui.HolderStyle { width: 0.28, rise: 0.10 })` to give a panel a movable bar, a world pin button, and a resize corner. `holder.step(mut w, f, tracker, [true; 2])`, `holder.bring(f.head)`, `holder.stand(mut panel)` — the holder reports `.Close`/`.Fold`/`.Pinned` and keeps pinned places between visits.
- **Minimum hit target is 25 mm** (`bxr.ui.MIN_TARGET`); buttons raise `8 mm` and trip at `5 mm` (`RAISE`/`TRIP`). Do not lay out smaller controls.
- Panels can save state via `World.save(key, value)` and read it in the first frame via `World.saved` after `bxr_restore`; keys starting `bxr.` are shared across the site.

### Step 8 — Hands & controllers unified

`bxr.interact.actors(tracker, f)` returns two `Actor`s (`pinch`, `aim`, `activate/squeeze/select` edges) regardless of whether the input is a tracked hand, controller, mouse, touch or keyboard. Write your interaction once against `Actor`; `f.device == bxr.abi.DEVICE_PHONE` can change hints (“tap” vs “pinch”). Never branch gameplay on device type.

---

## 4. Aura Integration Hooks: Commands, State & Voice (`bxr_tool`)

`xr-engine/exports.blood` exports four extra Aura entrypoints used by `BloodXrEngineBridge` (JNI) and the web simulator. You can implement the same hooks in your world.

### 4.1 Numeric opcodes: `aura_command(h, op, a, b, x, y, z) -> u32`

Returns `0` on success, `1` for an unknown opcode. Constants in `xr-engine/commands.blood`:

| Opcode | Name | Arguments | Effect |
| :--- | :--- | :--- | :--- |
| `0` | `OP_SET_MODE` | `a = 0..4` | Command Center, IMAX Cinema, Hyper Gaming, Focus Pod, Spatial Sandbox (defaults for dimming/curve/panel count) |
| `1` | `OP_ADD_PANEL` | — | Open next hidden panel slot (pool of 16) |
| `2` | `OP_CLOSE_PANEL` | `a = index` or `x < -0.5` for last | Close a panel; clears any held panel reference |
| `3` | `OP_SET_CURVATURE` | `x = degrees 0..60` | Curvature of all panels |
| `4` | `OP_SET_DIMMING` | `a = 0..5` | Store dimming level (glass tint scales with it) |
| `5` | `OP_SET_ACCENT` | `a = 0xRRGGBB` | Accent color → rims, orb, key lamp, halos |
| `6` | `OP_SET_VOICE` | `a = 0..3` | Voice orb state idle/listening/thinking/speaking |
| `7` | `OP_SET_YAW` | `x = radians` | Orbit workspace yaw |
| `8` | `OP_RECENTER` | — | Reset yaw, custom panel offsets, held state |
| `9` | `OP_SET_PANEL_COUNT` | `a = 0..16` | Open/close panels from index 0 |
| `10` | `OP_SET_AMBIENT` | `a != 0` | Ambient motes on/off |
| `11` | `OP_TOGGLE_VOICE` | — | Cycle idle→listening→thinking→speaking |
| `12` | `OP_FOCUS_PANEL` | `a = 0..15` | Highlight/focus panel slot |
| `13` | `OP_CLOSE_ALL` | — | Close all panels |

`aura_apply_command(h, text: [u8], out: [u32]) -> u32` parses simple text commands (case-insensitive):

```text
mode imax_cinema | switch_mode gaming | set_mode 0
open_panel | add_panel | open_app
close_panel 3 | close_panel last | close_all
curvature 42 | curve 36.5 | set_curvature 30
dimming 5 | dim 2 | set_dimming 4
accent #38BDF8 | color 0x22ffb5 | theme #FF7A45
voice speaking | orb listening | set_voice 2
toggle_voice
ambient on | ambient off | particles true
recenter | recenter_space
panels 10 | panel_count 8
focus 2 | focus_panel 0
yaw 0.5 | orbit -0.25
status
```

`aura_state(h, out: [u32]) -> u32` writes up to **16** status words and returns the count written. Layout (`BloodXrEngineBridge` constants):

| Word | Content |
| :-: | :--- |
| `0` | `bxr.abi.VERSION` (`1`) |
| `1` | mode index (`0..4`) |
| `2` | open panel count |
| `3` | curvature × 100 (`4200` = 42.00°) |
| `4` | dimming level (`0..5`) |
| `5` | accent hex `0xRRGGBB` |
| `6` | voice state (`0..3`) |
| `7` | workspace yaw, **f32 bits** (`Float.fromBits`) |
| `8` | ambient particles (`0/1`) |
| `9` | frame count (low 32 bits) |
| `10` | time in milliseconds |
| `11` | target refresh Hz (`120`) |
| `12` | focus slot |
| `13` | palm launcher visible (`0/1`) |
| `14` | grid visible (`0/1`) |
| `15` | reserved (`0`) |

### 4.2 Voice tool hook: `bxr_tool(h, name: [u8], args: [f32], out: [u32]) -> u32`

`bxr_tool` is the bridge between Aura’s voice/OpenAI tool loop and the running 3D world. The native host forwards `BloodXrEngineBridge.toolCall(name, *args)` to `bxr_tool`; the web showcase/console can call the same wasm export. `out` is the same 16-word status buffer as `aura_state`; the return is `0` success / `1` unknown.

The reference implementation (`xr-engine/commands.blood:tool_call`) supports:

| Tool / alias | Float args | Maps to |
| :--- | :--- | :--- |
| `set_mode` / `switch_mode` | `args[0]` mode index 0..4 | `OP_SET_MODE` |
| `open_panel` / `add_panel` / `open_app` | — | `OP_ADD_PANEL` |
| `close_panel` / `close_app` | `args[0]` index or negative = last | `OP_CLOSE_PANEL` |
| `set_curvature` / `arrange_workspace` / `curvature` | `args[0]` degrees | `OP_SET_CURVATURE` |
| `set_dimming` / `set_electrochromic_dimming` / `dimming` | `args[0]` level 0..5 | `OP_SET_DIMMING` |
| `set_accent` / `customize_theme` / `mutate_xr_scene` / `accent` | `args[0]` integer RGB hex (or `args[1]` if `args[0] < 0`) | `OP_SET_ACCENT` |
| `set_voice` / `set_voice_persona` / `voice_state` / `voice` | `args[0]` 0..3 | `OP_SET_VOICE` |
| `recenter` / `recenter_space` | — | `OP_RECENTER` |
| `set_panel_count` / `panels` | `args[0]` 0..16 | `OP_SET_PANEL_COUNT` |
| `set_ambient` / `ambient_particles` / `ambient` | `args[0] > 0.5` | `OP_SET_AMBIENT` |
| `toggle_voice` | — | `OP_TOGGLE_VOICE` |
| `focus_panel` / `focus_window` | `args[0]` slot | `OP_FOCUS_PANEL` |
| `close_all` | — | `OP_CLOSE_ALL` |
| `status` | — | returns current status |
| **any string containing a space** (e.g. `"mode imax_cinema"`, `"curvature 36"`, `"voice speaking"`) | — | parsed with `command_text` |

**Add your own world-specific hook.** In your `tool_call(mut w, mut state, name, args, mut out)` trim the name and match your own branch before returning the status:

```blood
// Inside your package's tool_call, after the name is trimmed:
if eq_span(name, s0, tok_end, "my_pulse") {
    // args[0] = strength 0..1, args[1] = hue index
    my_world.trigger_pulse(mut state, args)
    code = 0
}
```

Rules and integration notes:

- The float-argument channel is intentionally tiny and zero-allocation: **bools are `0.0`/`1.0`, enums are ordinals, colors are integer RGB values in a float, strings go in the tool name or a text command.** Anything richer should be a dedicated Kotlin tool branch that parses JSON and calls your `bxr_tool` with encoded floats.
- **System-level tools vs. world hooks:** the 24 commands in `shared/protocol/aura_commands.json` are executed by the Kotlin `AuraCommandBus` (`AuraCommandDispatcher`) — that is what the OpenAI model sees. Only the subset relevant to the 3D stage (`set_mode`/`switch_mode`, `set_dimming`, `set_accent`/`customize_theme`/`mutate_xr_scene`, `set_voice`/`set_voice_persona`, `recenter_space`, `open_app`/`close_app`, etc.) is forwarded to `bxr_tool`. If you add a **new OS-level tool**, update the canonical JSON first, then `AuraCommand.kt`/`AuraToolDefinitions.kt` (a unit test enforces that the tool schema matches all 24 commands verbatim), the dispatcher, the site mirror `site/js/protocol-data.js`, and the tests (`tests/protocol.test.mjs`, `tests/site.test.mjs`, `AuraToolDefinitionsTest`). For a **world-only hook**, keep it inside your `tool_call` and expose it through `BloodXrEngineBridge.toolCall()` from your host integration, or reuse `mutate_xr_scene` fields.
- **Voice → world path:** user speech → OpenAI Responses `function_call` → Kotlin `AuraCommandBus.dispatch(AuraCommand)` → `AuraPlatformActions.mutateXrScene / launchBloodXrWorld` → `BloodXrEngineHost` → `BloodXrEngineBridge` (`aura_command` / `command` / `setAccentHex` / `toolCall`) → your world. See [VOICE_AND_OPENAI.md](VOICE_AND_OPENAI.md) and [ARCHITECTURE.md](ARCHITECTURE.md).
- **Don’t call `tool` from code visitors reach** in Blood XR (the AGENTS note): it embeds 84–121 KB of agent tooling in the wasm download. Keep `bxr_tool` as a small exported function instead.
- Always fill `out` (the status buffer) before returning so Aura’s UI and voice summary reflect the new state.

### 4.3 Live scene mutation example (voice → accent / mode / ambient)

```blood
// In your state.step wrapper or tool_call:
if eq_span(name, s0, tok_end, "set_accent") {
    let hex = if args.len() > 0 && args[0] >= 0.0 { args[0].to_u32() } else { 0xFF3B5C }
    state.set_accent(mut w, hex)          // updates materials / instance tints
    w.sound(bxr.abi.SND_CHIME, orb_pos, 0.25, 1.0, 3.0)
    code = 0
}
```

For registered Aura worlds, `BloodXrEngineHost.launchWorld()` resolves the catalog entry, configures `MODE_AR`/`BLEND_ADDITIVE`, sets the stage mode from `world.modeIndex`, and `mutateScene()` pushes `accentColorHex` + `ambientParticles` into the running scene. `recenter()` resets the origin; `closeWorld()` releases it.

---

## 5. Shipping to Both Hosts

### 5.1 WebAssembly (web showcase & desktop/WebXR)

```sh
# Builds xr-engine -> dist/blood-aura.wasm, prints size, publishes to site/xr/
node tools/build-xr.mjs

# Equivalent direct compiler call for your own package:
blood pkg lock
blood build xr-engine --target wasm32-unknown-unknown --emit cdylib -o dist/blood-aura.wasm
```

`tools/build-xr.mjs`:
1. ensures `package.lock` exists (`blood pkg lock` if missing);
2. compiles `xr-engine` to `dist/blood-aura.wasm`;
3. copies it to `site/xr/blood-aura.wasm`;
4. copies `vendor/blood-xr/host` → `site/xr/host` (excluding `*.test.mjs`).

**Do not hand-edit `site/xr/host`** — it is regenerated from `vendor/blood-xr/host`. To embed your own wasm in a page, use the host modules:

```js
import { Experience } from './site/xr/host/core.js';
// WebGL2/WebXR/DOM host:
import './site/xr/host/run.js';
```

`Experience.load(bytes)` compiles and boots (`bxr_boot`), allocates input/output/instance/draw/event/env/material buffers once, exposes `x.input` (Float32Array), `x.out`, `x.inst`, `x.draws`, `x.events`, `x.env`, and `x.frame()`. `sync(renderer)`/`syncSome(renderer, until)` feed meshes/materials to a renderer. See `tests/xr-engine.test.mjs` for a complete headless test (it boots the wasm, fills input views/hands, steps frames, validates draw buffers, and calls `aura_command` / `aura_apply_command` / `bxr_tool`).

The live site (`site/`) loads `./xr/blood-aura.wasm` and detects `./xr/host/run.js`, upgrades to WebXR when available, and drives the scene through the simulator/voice console (`site/js/simulator.js`, `site/js/world.js`). For standalone Blood XR development (create/publish a world on bloodxr.com), the same host supports `node tools/new.mjs <name>`, `node tools/dev.mjs`, `node tools/build.mjs <name> --publish` from the upstream Blood XR repository.

### 5.2 Android ARM64 (XREAL Aura native host)

```sh
export ANDROID_NDK_HOME="$ANDROID_SDK/ndk/28.0.13004108"
node tools/build-xr.mjs --android
```

This compiles `xr-engine` with `--target android-arm64 --emit cdylib` using `BLOOD_CC=vendor/blood-xr/native/cc-android.sh` and `BXR_NDK_CLANG=<ndk clang>`, prints raw/gzip sizes, and copies the result to:

```text
android/native-bloodxr/src/main/jniLibs/arm64-v8a/libblood_aura_xr.so
```

For your own package, run the equivalent Blood build and place the resulting `.so` in `jniLibs/arm64-v8a/` (or pass its path to `BloodXrEngineBridge(libraryPath)`).

**How the Android host loads it:**

- `libbloodxr_host.so` (`bloodxr_host_jni.cpp`) is built by CMake; it exposes JNI `nativeCreate/nativeConfigure/nativeStep/...` to `BloodXrEngineBridge`.
- On creation, the host `dlopen`s `libblood_aura_xr.so` (RTLD_NOW | RTLD_LOCAL) and resolves the required `bxr_*` symbols plus optional `aura_command`, `aura_apply_command`, `aura_state`, `bxr_tool`, `blood_cdylib_last_trap`, `blood_last_trap_msg`, `blood_thread_enter/leave`.
- It calls `bxr_boot`, checks `cfg[CFG_VERSION] == 1` and non-zero handle; allocates host buffers from `CFG_MAX_INSTANCES/DRAWS/EVENTS`; then each `step()` copies XREAL Aura head/eye/hand state into the `IN_*` buffer, calls `bxr_frame`, and returns instances/draws/events/env/material tables to Kotlin.
- If any required symbol is missing or boot fails, the host logs the reason and uses its **embedded fallback scene** (`isNativeStageLoaded == false`). Verify your library loaded:

```kotlin
val bridge = BloodXrEngineBridge()            // or BloodXrEngineBridge("/path/to/lib.so")
check(bridge.isAvailable)
check(bridge.isNativeStageLoaded)
check(bridge.abiVersion == 1)
val state = bridge.state()                    // xr_stage telemetry via aura_state
```

**Registering a world in Blood Aura**

Add an entry to `BloodXrWorldCatalog` in `android/native-bloodxr/src/main/kotlin/com/bloodaura/bloodxr/BloodXrEngineBridge.kt` (and, for the protocol-visible catalog, `BloodXrCatalog` in `core-xr` / `site/js/protocol-data.js` and a validator in `shared/protocol/aura_commands.json` description):

```kotlin
BloodXrWorld(
    id = "my-world",
    title = "My World",
    url = "https://bloodxr.com/worlds/my-world",
    nativeLibSlug = "my-world",       // offline bundle name: libbloodxr_my_world.so
    modeIndex = 2,                    // default Blood Aura stage mode 0..4
    immersiveDefault = true,
    tagline = "My custom additive-optics world.",
)
```

`launch_blood_xr_world(worldId = "my-world", immersive = true)` then opens a `BLOOD_XR_WORLD` window, calls `BloodXrEngineHost.launchWorld()` (sets stage mode from `modeIndex`, configures `MODE_AR` + `BLEND_ADDITIVE` + 120 Hz), and voice tools (`open_app`, `launch_blood_xr_world`, `mutate_xr_scene`) control it. If you ship each world as its own `.so` named `libbloodxr_<slug>.so`, wire your factory/`BloodXrEngineBridge(libraryPath)` to load that file for the mounted world; the default Aura host loads the single `libblood_aura_xr.so` stage that renders all catalog worlds.

**Android packaging notes**

- `android/native-bloodxr/build.gradle.kts` enables `arm64-v8a` only (Snapdragon Reality Elite is 64-bit ARM) and `pickFirsts` for `libblood_aura_xr.so`.
- Native `.so` artifacts are build outputs (see `.gitignore`); build them in CI/local with the NDK. Clean checkouts still assemble and run with the embedded fallback scene.
- The Android host uses `BLEND_ADDITIVE` and 1920×1200 per-eye defaults; pass `bridge.configure(refreshHz, mode, blend, eyeWidthPx, eyeHeightPx)` if you adapt the host for another display profile.

---

## 6. Testing, Performance & Pitfalls

### Test matrix

```sh
# Blood-side
blood check xr-engine
blood test xr-engine
blood test my-package

# Web / ABI / protocol / site
node tools/build-xr.mjs
npm test                              # all node tests: protocol, site, xr-engine, spatial-audio
node --test tests/xr-engine.test.mjs  # boot contract, 60-frame step, commands, tool calls
npm run build:site                    # build:xr + node tools/verify-site.mjs (if you added site assets)

# Android
cd android
gradle testDebugUnitTest              # Kotlin unit tests
gradle :app:assembleDebug             # APK (with fallback if libblood_aura_xr.so absent)
```

Write tests for your world:

1. **Boot contract:** `bxr_boot` returns non-zero, `CFG_VERSION == 1`, `wants` includes `WANT_AR`, `targetHz == 120`, budgets are sane.
2. **Warm frames:** step 120 frames with a simulated head/hand input; assert `draws <= maxDraws`, `instances <= maxInstances`, every draw range covers instances exactly once, materials `<= 128`, and `std.perf.heap_allocs()` stays flat after setup.
3. **Input:** pinch/grab a panel or object → expect move/sound/haptic events; release → state resets.
4. **Aura hooks:** `aura_command` opcodes return `0`, `aura_state` words reflect mode/panels/curvature/dimming/accent/voice, text commands parse, `bxr_tool` dispatch works and unknown returns `1`.
5. **Additive path:** in `MODE_AR` + `BLEND_ADDITIVE`, env sky is zero and exposure is 1; in VR preview, dimming changes the sky mood.
6. **Android bridge:** run on XREAL Aura/emulator and check `BloodXrEngineBridge.isNativeStageLoaded`, `abiVersion == 1`, `step()` returns non-trapped frames, and `command/toolCall` mutate `state()`.

### Performance budget (XREAL Aura, 120 Hz)

| Resource | Budget / limit |
| :--- | :--- |
| Frame | **8.33 ms** (120 Hz); keep warm frames allocation-free |
| Motion-to-photon | ~3 ms X1S stabilization + render |
| Instance buffer | Request only what you draw (`CFG_MAX_INSTANCES`); stage uses 4096 |
| Draws | `CFG_MAX_DRAWS`; stage uses 512 (keep under ~300 for room for Android XR overlays) |
| Events | `CFG_MAX_EVENTS`; stage uses 128 |
| Materials | Hard limit `128` (`bxr.abi.MAX_MATERIALS`) |
| Meshes | Prefer procedural lean primitives (`quad` 2 tris, `plane`, `cuboid` 12, `soft_disc`, `torus`, `sphere` 528); join many static pieces with `World.join`, use `Mesh.coarse`/`World.set_far` for distance LOD |
| Wasm size | Blood Aura stage is **~99.5 KB gzipped**; watch bundle growth with `build-xr.mjs` size output; avoid pulling `sort_unstable`/`str.split` into hot paths if unneeded |

### Common pitfalls

| Symptom | Cause | Fix |
| :--- | :--- | :--- |
| Host reports version error / boot failure | `CFG_VERSION` not `1`, `bxr_boot` returns 0, or `bxr_boot` missing | Set `cfg[CFG_VERSION] = bxr.abi.VERSION`; return `std.hot.box_new` handle; export all required symbols |
| Nothing renders | Mesh/material not synced or all entities hidden | Make sure `World.finish` writes draws/instances; keep `set_shown(true)` for initial entities; check `out[OUT_MESH_COUNT] > 0` |
| Frame traps in Blood | Overflow/bounds/index; bad `dt` division; failed `Vec.pop`/`swap_remove` | Use `clamp` on `dt`; use `truncate` instead of pop when unsure; test `blood test` and `blood check traps` |
| `dd`/gibberish in host | Memory grew and detached typed array views | Host re-views after `bxr_frame`; on native/your own host call `#view()`/recreate views if wasm memory grew — avoid growing memory in warm frames |
| Panels disappear in AR | Additive mode hides black/dark surfaces and grid/motes | Use luminous rims, `bxr.halo`, low-alpha tints; branch on `f.blend == BLEND_ADDITIVE` to hide VR-only dressing |
| Hand gestures lag | `Quat.mul_vec3` per entity/frame, allocations, closures | Cache `Mat3`, use SIMD, pre-allocate, pass arrays as params, `@inline(never)` large helpers |
| 26 vs 25 joints mismatch | `bxr.abi` carries 25 WebXR-order joints | Index 0..24 in Blood (`bxr.input.HAND_JOINT_*`); host maps Aura’s 26 to 25 |
| Joints look empty | `WANT_HANDS` not requested or hands not tracked | Include `WANT_HANDS` in `CFG_WANTS`, set `TRACKED_JOINTS`; use `HandShape.measure` |
| Camera/menu stalls simulation | `f.dt == 0` while host menu open | Guard against zero `dt`; use `WANT_RUN_ON` only if you intentionally run behind the menu |
| Tool call returns 1 | Name not in `tool_call` or args length 0 | Add a branch or use text command with spaces; ensure `out` has room for 16 words |
| Wasm much larger than expected | `tool`/reflection/string helpers pulled in | Keep live editing/tooling out of visitor builds; measure with `--symbols` upstream / build size script |
| Android shows fallback scene | `libblood_aura_xr.so` not built/copied or missing symbol | Run `ANDROID_NDK_HOME=… node tools/build-xr.mjs --android`; check `adb logcat -s BloodXrHost`; verify all `bxr_*` exports |
| Texture/model loads fail | URL relative path or loader mismatch | Use `w.load_mesh(url)` / `w.load_texture(url)`, wait for `w.mesh_ready` / `texture_ready`; host calls `bxr_loaded` with radius/triangles |

### World submission checklist

- [ ] `blood check` + `blood test` clean; warm frames allocate 0 (`std.perf.heap_allocs()`).
- [ ] `bxr_boot` reports `VERSION = 1`, `WANT_AR | WANT_VR | WANT_HANDS`, target 120 Hz, sensible instance/draw/event budgets.
- [ ] Pure-black additive design verified in `MODE_AR` + `BLEND_ADDITIVE` (no shadows/opaque slabs); VR/desktop preview still looks good.
- [ ] Hands, controllers, mouse/touch and keyboard all work through `bxr.interact.actors` / `Tracker`.
- [ ] Aura hooks (`aura_command`, `aura_apply_command`, `aura_state`, `bxr_tool`) tested; unknown tool returns 1; `out` status is updated.
- [ ] `node tools/build-xr.mjs` succeeds and `npm test` passes; Android ARM64 build loads on device (`isNativeStageLoaded == true`).
- [ ] Catalog entry added (`BloodXrWorldCatalog` + shared catalog/site mirror if voice-launchable); no protocol drift (24 commands still mirrored in `AuraToolDefinitions` and `site/js/protocol-data.js`).
- [ ] No gated model weights, tokens, or private data committed; third-party assets carry compatible licenses (MIT for Blood XR).

---

## 7. Quick Reference: File Map

| Path | What it is |
| :--- | :--- |
| `xr-engine/package.blood` | Blood Aura stage package + engine deps + `ffi` symbols |
| `xr-engine/exports.blood` | `bxr.abi` v1 exports + `aura_command` / `aura_apply_command` / `aura_state` / `bxr_tool` |
| `xr-engine/stage.blood` | Reference stage: additive panels, voice orb, pedestals, palm launcher, hand interaction, zero-alloc pools |
| `xr-engine/commands.blood` | Opcode constants, text command parser, `tool_call` voice hook |
| `vendor/blood-xr/engine/abi/abi.blood` | Canonical `bxr.abi` v1 contract, all constants and units |
| `vendor/blood-xr/engine/abi/abi.js` (host) | JS mirror of the contract (generated) |
| `vendor/blood-xr/host/core.js` | `Experience` loader / frame loop / sync |
| `vendor/blood-xr/host/run.js` | WebGL2 + WebXR host page runtime |
| `vendor/blood-xr/engine/input/steady.blood` | One Euro `PoseFilter` + `History` velocity |
| `vendor/blood-xr/engine/ui/panel.blood`, `holder.blood` | Spatial panels & movable/pinnable widgets |
| `android/native-bloodxr/src/main/cpp/bloodxr_host_jni.cpp` | Android JNI host, dlopen loader, fallback scene |
| `android/native-bloodxr/src/main/cpp/abi.h` | C mirror of `bxr.abi` v1 |
| `android/native-bloodxr/.../BloodXrEngineBridge.kt` | Kotlin bridge + `BloodXrWorldCatalog` + `BloodXrEngineHost` |
| `tools/build-xr.mjs` | WASM + Android build/publish script |
| `tests/xr-engine.test.mjs` | End-to-end contract/ABI/command tests |

**Further reading:** [Architecture](ARCHITECTURE.md) · [Gestures & UX](GESTURES_AND_UX.md) · [Cinema & Gaming](CINEMA_AND_GAMING.md) · [Voice & OpenAI](VOICE_AND_OPENAI.md) · [Contributing](../CONTRIBUTING.md) · [bloodxr.com](https://bloodxr.com/)
