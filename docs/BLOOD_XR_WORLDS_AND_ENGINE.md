# Blood XR worlds and rendering

## Current build

The [12-world catalog](WORLDS_12_SHOWCASE.md) lists the Blood 0.0.28 worlds and their target frame rates. The browser loads WASM. Android loads native libraries and uses the [OpenGL ES renderer](../android/native-bloodxr/src/main/cpp/render/world_renderer.cpp), with [OpenXR stereo views](../android/native-bloodxr/src/main/cpp/render/xr_headset.cpp) on compatible hardware. The [source manifest](../android/native-bloodxr/worlds.lock.json) covers both Android architectures. It includes the root compiler pin and dependency lock in each world’s source hash.

Run `node tools/android-worlds.mjs --check` to check the native files. See [Quick Start](../README.md#quick-start) for the complete build and test commands.

## Historical engine design

The sections below describe the earlier nine-world design, including proposed Vulkan work and device budgets. Use the current links above for the shipped renderer and complete catalog.

---

## 0. Source of Truth & Compatibility

| Contract | Canonical source | Mirror / consumer |
| :--- | :--- | :--- |
| Hardware limits | `docs/SPECS_XREAL_AURA.md` | `AuraHardwareProfile.kt`, engine/compositor constants |
| `bxr.abi` v1 constants | `android/native-bloodxr/src/main/cpp/abi.h` | `vendor/blood-xr/engine/abi/abi.blood`, `vendor/blood-xr/host/abi.js`, `BxrAbiFrameValidator.kt` |
| Reference stage | `xr-engine/` (`stage.blood`, `commands.blood`, `exports.blood`) | `dist/blood-aura.wasm`, `site/xr/blood-aura.wasm` |
| Built-in catalog | `android/native-bloodxr/src/main/kotlin/com/bloodaura/bloodxr/catalog/BloodXrWorldCatalog.kt` | `dist/` / `site/xr/` WASM artifacts |
| Render batch sort key | `.../cpp/perf/bxr_mesh_batcher.hpp` | `.../kotlin/com/bloodaura/bloodxr/perf/MeshBatchScheduler.kt` |
| LOD selector | `.../cpp/perf/bxr_lod_selector.hpp` | `.../kotlin/com/bloodaura/bloodxr/perf/SpatialLodController.kt` |
| Frame validator | `.../cpp/perf/bxr_abi_validator.hpp` | `.../kotlin/com/bloodaura/bloodxr/abi/BxrAbiFrameValidator.kt` |
| Multi-layer compositor | `.../cpp/vulkan/xr_multilayer_compositor.hpp` | `.../kotlin/com/bloodaura/bloodxr/vulkan/OpenXrLayerComposer.kt` |
| Staging ring | `.../cpp/vulkan/xr_staging_ring.hpp` | `.../kotlin/com/bloodaura/bloodxr/vulkan/VulkanStagingTracker.kt` |
| Additive materials | `.../kotlin/com/bloodaura/bloodxr/materials/AdditiveMaterialCompiler.kt` | Blood material tables (`bxr_copy_materials`) |
| Runtime guard | `.../kotlin/com/bloodaura/bloodxr/runtime/WasmExecutionGuard.kt` | `BloodXrWorldSupervisor.kt` |
| Hot reload | `scripts/dev-bloodxr.mjs` | `.../kotlin/com/bloodaura/bloodxr/dev/BloodXrHotReloadClient.kt` |
| Wire protocol | `shared/protocol/aura_commands.json` | `AuraToolDefinitions.kt`, `AuraCommand.kt`, `site/js/protocol-data.js` |

**Compatibility matrix**

| Item | Pinned value |
| :--- | :--- |
| Blood compiler | **0.0.25** (`workspace.blood` / `package.blood` manifests) |
| ABI | **`bxr.abi` v1** (`CFG_VERSION == 1`) |
| Target ABI(s) | `wasm32-unknown-unknown` (`--emit cdylib`) and `android-arm64` (`--emit cdylib`) |
| Host | `libbloodxr_host.so` (`bloodxr_host_jni.cpp`) + `BloodXrEngineBridge.kt` |
| Display blend | `MODE_AR` + `BLEND_ADDITIVE` (`XR_ENVIRONMENT_BLEND_MODE_ADDITIVE`) |
| Refresh ladder | **120 Hz / 90 Hz / 72 Hz** |
| Protocol surface | **5 spatial modes**, **24 commands**, **14 stage `aura_command` opcodes** |

---

## 1. XREAL Aura Hardware Contract

Every number below is engineered against directly; the engine headers, compositor and world shaders encode these values as constants, not tunables.

| Subsystem | Specification | Engineering consequence |
| :--- | :--- | :--- |
| **OS** | Android XR (Jetpack XR SceneCore + OpenXR + Google Play) | Native `libbloodxr_host.so` OpenXR/Vulkan path and Compose XR shell share the same spatial window manager. |
| **Displays** | Dual Sony Micro-OLED, **1920 × 1200 per eye** (4.61 Mpx total), **~32 PPD** | Typography stays razor sharp; app panels and Android UI are submitted as native OpenXR quad/cylinder layers instead of being resampled through the 3D scene. |
| **Optics / FOV** | **70° diagonal** (`61.4° H × 40.7° V` on 16:10 panels), X Prism optical see-through | 70° frustum union for dual-eye culling; `1920 / 32 PPD = 60°` horizontal panel sharpness target; central comfort cone `54° × 34°`. |
| **Blend mode** | **Additive light** — pure black `#000000` is transparent | Zero opaque backdrops, zero fake shadows. Luminous rims, halos, low-alpha glass only; AR environment sky is zeroed; alpha-blend composition layers are rejected. |
| **Refresh** | **120 Hz** (Hyper Gaming, Stage, Pulse, Solar, Beats, Whiteboard, Cyberdeck) · **90 Hz** (Cinema, Zen, Tabletop) · **72 Hz** power-saver | Frame budgets **8.333 ms**, **11.111 ms**, **13.889 ms**; bench p99 gate is **50%** of the budget; watchdog steps **120 → 90 → 72 Hz** then terminates. |
| **Brightness / color** | Up to **1050 nits** peak, 100% sRGB, individually calibrated `ΔE < 3` | Linear-light materials are limited to per-dimming nit ceilings (`1050 → 40 nits`); `#000000` accuracy checked with sRGB CIE76 `ΔE < 3`. |
| **Electrochromic dimming** | **5 levels** (`0` clear → `5` cinema blackout), manual + auto | Mode defaults: `2 / 5 / 4 / 3 / 1`; compositor luminance scale `[1.00, 0.90, 0.80, 0.70, 0.60, 0.50]`; material nit ceilings `1050 / 700 / 460 / 280 / 150 / 40`. |
| **X1S co-processor** | **~3 ms motion-to-photon**, 3DoF/6DoF stabilization, async warp | Frame pacing predicts across the 3 ms window; staging ring keeps **3 frames in flight** so uploads never stall the warp stage. |
| **Compute puck** | Snapdragon Reality Elite, **48 TOPS NPU**, 12/16 GB RAM, 265 g active cooling | Runs 12+ spatial apps, NeuTTS Mini 1 and XR worlds simultaneously; `WasmExecutionGuard` scales fuel under thermal pressure (`1.0 / 0.85 / 0.65 / 0.40`). |
| **Tracking** | 2 world-facing SLAM/hand cameras + 1 RGB camera; **26-joint** bare-hand tracking | Host maps Aura's 26 joints to the ABI's **25 WebXR-order** joints; 6DoF head, hands, gaze and room planes. |
| **Inputs** | Bare hands, puck capacitive touchpad, 4-mic voice, BT 5.3, USB-C DP-In | All worlds implement unified input; per-world gestures are listed in §3. |
| **Audio** | Open-ear Bose EQ spatial speakers + 4-mic beamforming array | Events (`EVENT_SOUND`, `SND_CHIME`, `SND_GRAB`, `SND_DROP`, `SND_CLICK`, …) drive spatialized cues. |

### 1.1 Frame-interval budgets

| Refresh | Interval | p95 target (≤ 95%) | p99 bench gate (≤ 50%) | Watchdog (rolling window) |
| :---: | ---: | ---: | ---: | :--- |
| **120 Hz** | **8.333 ms** (`8,333.33 µs`) | 7.917 ms | **4.167 ms** (`4,166.67 µs`) | spike > 50% of budget flagged; 5 consecutive overruns step down |
| **90 Hz** | **11.111 ms** (`11,111.11 µs`) | 10.556 ms | **5.556 ms** (`5,555.56 µs`) | same rules; next tier is 72 Hz |
| **72 Hz** | **13.889 ms** (`13,888.89 µs`) | 13.194 ms | 6.944 ms | floor tier; sustained overrun terminates the world |

---

## 2. `bxr.abi` v1 Binary Contract

`abi.h` is the single source of numeric truth. All Blood slice arguments lower to `(pointer, length)` pairs in linear WebAssembly memory; the Android host mirrors the same struct layout in JNI buffers.

### 2.1 Config words (`bxr_boot` writes `CFG_WORDS = 16` `u32`s)

| Index | Constant | Meaning | Aura value |
| ---: | :--- | :--- | :--- |
| 0 | `CFG_VERSION` | ABI version | **1** (`VERSION`) |
| 1 | `CFG_MAX_INSTANCES` | Instances host allocates for `inst[]` | 1024–4096 depending on world |
| 2 | `CFG_MAX_DRAWS` | Draw records host allocates for `draws[]` | 64–512 |
| 3 | `CFG_MAX_EVENTS` | Event records host allocates for `events[]` | 128 |
| 4 | `CFG_WANTS` | Feature bitmask (see below) | `0x7` or `0xF` |
| 5 | `CFG_TARGET_HZ` | Requested refresh | 120 or 90 |
| 6–15 | — | Reserved (must stay 0) | 0 |

**`CFG_WANTS` bits**

| Bit | Constant | Meaning |
| ---: | :--- | :--- |
| `0x001` | `WANT_VR` | Desktop / VR preview render path |
| `0x002` | `WANT_AR` | **Required** for XREAL Aura additive passthrough |
| `0x004` | `WANT_HANDS` | 25-joint hand skeleton stream |
| `0x008` | `WANT_PLANES` | Detected room planes (32 max) |
| `0x010` | `WANT_DEPTH` | Depth sensing |
| `0x020` | `WANT_LIGHT` | Ambient light estimate |
| `0x040` | `WANT_ANCHORS` | 6DoF room anchors (used by `aura-cinema`) |
| `0x080` | `WANT_NO_MENU` | Suppress host menu affordance |
| `0x100` | `WANT_MENU_RIGHT` | Dock host menu to the right |
| `0x200` | `WANT_RUN_ON` | Keep stepping behind the host menu |

**Modes / blend / device encodings**

| Field | Values |
| :--- | :--- |
| `IN_MODE` | `MODE_FLAT = 0`, `MODE_VR = 1`, `MODE_AR = 2` |
| `IN_BLEND` | `BLEND_OPAQUE = 0`, `BLEND_ALPHA = 1`, `BLEND_ADDITIVE = 2` |
| `IN_DEVICE` | `DEVICE_UNKNOWN = 0`, `DEVICE_DESKTOP = 1`, `DEVICE_QUEST = 2`, `DEVICE_ANDROID_XR = 3`, `DEVICE_PHONE = 4` |
| Pointer | `POINTER_NONE = 0`, `POINTER_ANY = 1`, `POINTER_LEFT = 2`, `POINTER_RIGHT = 3` |

### 2.2 Input buffer (`IN_WORDS = 1024` `f32` words = 4096 bytes)

| Offset (word) | Constant | Words | Layout |
| ---: | :--- | ---: | :--- |
| 0 | `IN_TIME` | 1 | Seconds since boot |
| 1 | `IN_DT` | 1 | Frame delta seconds (`0` while system menu open) |
| 2 | `IN_VIEW_COUNT` | 1 | `1` or `2` (Aura stereo = 2) |
| 3 | `IN_MODE` | 1 | `MODE_*` |
| 4 | `IN_DEVICE` | 1 | `DEVICE_*` |
| 5 | `IN_REFRESH_HZ` | 1 | 120 / 90 / 72 |
| 6 | `IN_BLEND` | 1 | `BLEND_*` |
| 7 | `IN_BEAT` | 1 | Audio beat timestamp (`NO_BEAT = -1000.0`) |
| 8 | `IN_HEAD` | 7 | Pose `x y z qx qy qz qw` (metres, quat) |
| 16 | `IN_VIEWS` | 64 | 2 eyes × `VIEW_STRIDE = 32` (16 column-major view + 16 column-major projection) |
| 80 | `IN_HANDS` | 464 | 2 hands × `HAND_STRIDE = 232` (see §2.3) |
| 544 | `IN_POINTERS` | 16 | 2 pointers × `POINTER_STRIDE = 8` (pose 7 + pressed flag 1) |
| 560 | `IN_DESKTOP` | 16 | `DESK_X/Y/BUTTONS/WHEEL/MOVE_X/MOVE_Z/KEYS/LOOK_X/LOOK_Y` |
| 576 | `IN_LIGHT` | 16 | Ambient light probe words |
| 592 | `IN_PLANE_COUNT` | 1 | 0–32 |
| 600 | `IN_PLANES` | 384 | `MAX_PLANES = 32` × `PLANE_STRIDE = 12` |
| 984 | `IN_WAIT` | 12 | Loading UX (`WAIT_PHASE/DARK/HAVE/OF/RETURN/AGE`) |
| 996 | `IN_MENU` | 11 | `MENU_STATE/FPS/RIG` + flag bitset |
| 1007 | `IN_MENU_OPEN` | 1 | `1` while host menu is open |
| 1008 | `IN_CHOICES` | 9 | `CHOICE_*` user settings (movement, turning, darken, quality, volume, menu size) |
| 1017–1023 | — | 7 | Reserved |

**Matrix and unit conventions:** metres, seconds, radians; right-handed (`+X` right, `+Y` up, `-Z` forward); poses are `7` floats `x y z qx qy qz qw`; matrices are column-major 4×4; projection uses OpenGL depth `-1..1` in WASM and Vulkan depth `0..1` in the native renderer (`make_perspective_vulkan`).

### 2.3 Hand record (`HAND_STRIDE = 232` words)

| Offset | Constant | Words | Meaning |
| ---: | :--- | ---: | :--- |
| 0 | `HAND_KIND` | 1 | `HAND_NONE=0`, `HAND_CONTROLLER=1`, `HAND_TRACKED_HAND=2` |
| 1 | `HAND_TRACKED` | 1 | Bits: `TRACKED_GRIP=1`, `TRACKED_AIM=2`, `TRACKED_JOINTS=4` |
| 2 | `HAND_BUTTONS` | 1 | `BTN_TRIGGER=1`, `BTN_SQUEEZE=2`, `BTN_STICK=4`, `BTN_PRIMARY=8`, `BTN_SECONDARY=16`, `BTN_MENU=32`, `BTN_CANCEL=64` |
| 3 | `HAND_TOUCHES` | 1 | Touch surface flags |
| 4 | `HAND_TRIGGER` | 1 | Trigger analog `0..1` |
| 5 | `HAND_SQUEEZE` | 1 | Squeeze analog `0..1` |
| 6–7 | `HAND_STICK_X/Y` | 2 | Thumbstick axes |
| 8 | `HAND_GRIP` | 7 | Grip pose `x y z qx qy qz qw` |
| 16 | `HAND_AIM` | 7 | Aim pose `x y z qx qy qz qw` |
| 24 | `HAND_LINEAR_VEL` | 3 | Linear velocity m/s |
| 28 | `HAND_ANGULAR_VEL` | 3 | Angular velocity rad/s |
| 32 | `HAND_JOINTS` | 200 | **`JOINT_COUNT = 25`** × `JOINT_STRIDE = 8` (pose 7 + radius 1) in WebXR order |

> **26 vs 25 joints:** XREAL Aura tracks 26 joints. `BloodXrEngineBridge.setTrackedHand()` maps the first 25 WebXR-order joints into `HAND_JOINTS`; the 26th Aura joint is dropped at the host boundary. Joint 0 is the wrist anchor.

### 2.4 Frame output (`OUT_WORDS = 32` `u32` words)

| Index | Constant | Meaning |
| ---: | :--- | :--- |
| 0 | `OUT_DRAWS` | Draw records written |
| 1 | `OUT_INSTANCES` | Instance records written |
| 2 | `OUT_EVENTS` | Event records written |
| 3 | `OUT_MESH_REV` | Mesh stream revision (host resyncs when it changes) |
| 4 | `OUT_MESH_COUNT` | Mesh count |
| 5 | `OUT_MATERIAL_REV` | Material table revision |
| 6 | `OUT_MATERIAL_COUNT` | Materials used (≤ 128) |
| 8 | `OUT_ENTITIES` | Live entities |
| 9 | `OUT_CULLED` | Entities culled by world logic |
| 10 | `OUT_TRIANGLES` | Triangle count submitted |
| 11 | `OUT_BODIES` | Physics bodies |
| 12 | `OUT_POINTED` | Pointer hover target |
| 13 | `OUT_WALKS` | Walk simulations |
| 14 | `OUT_CHANGES` | Live edits |
| 15 | `OUT_EDITING` | Editing flag |
| 16 | `OUT_STREAM_REV` | Streaming content revision |
| 17 | `OUT_BUILDING` | Async build counter |
| 18 | `OUT_RULES` | Rule evaluation counter |
| 24 | `OUT_HOLDS` | Held-object mask (`HOLDS_HAND=1`, `HOLDS_POINTER=4`, `HOLDS_OPEN=16`) |

Worlds must always write `OUT_BODIES = 0` and `OUT_HOLDS = 0` unless they implement those systems.

### 2.5 Record layouts

**Instance — `INSTANCE_STRIDE = 12` `f32` words (48 bytes)**

| Word | Constant | Field |
| ---: | :--- | :--- |
| 0–2 | `INST_POS` | `x y z` metres |
| 3 | `INST_COLOR` | Packed RGBA `u32` bit-cast into an `f32` slot (`bxr.rgba`); **every bit pattern is a valid color** |
| 4–7 | `INST_ROT` | Quaternion `x y z w` |
| 8–10 | `INST_SCALE` | `sx sy sz` |
| 11 | `INST_PARAM` | Per-instance shader parameter (`0..1` pulse/glow) |

**Draw — `DRAW_STRIDE = 4` `u32` words (16 bytes)**

| Word | Constant | Field |
| ---: | :--- | :--- |
| 0 | `DRAW_MESH` | Mesh id |
| 1 | `DRAW_MATERIAL` | Material index `0..127` |
| 2 | `DRAW_FIRST` | First instance in `inst[]` |
| 3 | `DRAW_COUNT` | Instance count |

**Material — `MATERIAL_STRIDE = 16` `f32` words (64 bytes), `MAX_MATERIALS = 128`**

| Word | Constant | Field |
| ---: | :--- | :--- |
| 0 | `MAT_SHADE` | Shade model (`SHADE_UNLIT=0`, `LIT=1`, `GLOW=2`, `TEXT=3`, `GRID=4`, `LIQUID=6`, `STONE=8`, `WATER=9`, `BEAM=10`, `THIN=11`, `INLAY=12`, `WET=20`, `FLESH=60`, `STEEL=63`, `BLOOD=64`, …) |
| 1 | `MAT_FLAGS` | `MATF_BLEND=1`, `MATF_ADDITIVE=2`, `MATF_TWO_SIDED=4`, `MATF_NO_DEPTH_WRITE=8`, `MATF_TUBE=16`, `MATF_MORPH=32`, `MATF_CUT=64`, `MATF_ROUND=4096`, `MATF_LAMP=8192`, `MATF_FAR=16384`, `MATF_LOOKS=32768`, `MATF_SOFT=65536`, `MATF_CARD=131072`, `MATF_ROOM=262144` |
| 2 | `MAT_TEXTURE` | Texture id (`TEX_FONT=1`, `TEX_USER=2`, `TEX_OVERLAY=1024`, `TEX_CARDS=1025`, `TEX_AHEAD=1026`) |
| 3 | `MAT_ROUGHNESS` | Roughness |
| 4–6 | `MAT_COLOR` | Linear RGB |
| 8–10 | `MAT_EMISSIVE` | Linear emissive RGB |
| 11 | `MAT_METALLIC` | Metallic |
| 12–15 | `MAT_PARAMS` | Four shader params (`x y z w`) |

> Word `7` is reserved padding inside the 16-word stride (keeps `MAT_EMISSIVE` at offset 8). The Kotlin HDR/additive material UBO compiler (§4.7) defines a separate std140 packing for GPU uniforms.

**Environment — `ENV_WORDS = 96` `f32` words**

| Offset | Constant | Words | Field |
| ---: | :--- | ---: | :--- |
| 0 | `ENV_SUN_DIR` | 3 | Directional key light |
| 3 | `ENV_EXPOSURE` | 1 | Exposure (`1.0` in AR) |
| 4 | `ENV_SUN_COLOR` | 3 | Sun RGB |
| 7 | `ENV_FOG_START` | 1 | Fog start (`0` disables in AR) |
| 8 | `ENV_SKY_TOP` | 3 | Sky top RGB (**zero in AR additive**) |
| 11 | `ENV_FOG_END` | 1 | Fog end (`0` disables in AR) |
| 12 | `ENV_SKY_HORIZON` | 4 | Horizon RGBA |
| 16 | `ENV_SKY_GROUND` | 4 | Ground RGBA |
| 20 | `ENV_LAMP` | 3 | Lamp position |
| 23 | `ENV_LAMP_REACH` | 1 | Lamp reach |
| 24 | `ENV_LAMP_COLOR` | 3 | Lamp RGB |
| 32 | `ENV_ROOMS` | 64 | `MAX_ROOMS = 8` × `ROOM_STRIDE = 8` room descriptors |

**Event — `EVENT_STRIDE = 8` `u32` words**

| Word | Constant | Field |
| ---: | :--- | :--- |
| 0 | `EV_KIND` | `EVENT_SOUND=1`, `HAPTIC=2`, `NAVIGATE=3`, `EXIT=4`, `LOG=5`, `LOAD=6`, `SAVE=7`, `MUSIC=8`, `SONG=9`, `CHOOSE=10`, `BACK=11`, `HOME=12`, `EDIT=13`, `VOLUME=14`, `ROOM=15`, `STOP_SOUND=16`, `WAIT=20`, `SOON=21` |
| 1–7 | — | Payload (`SND_CLICK=1`, `HOVER=2`, `GRAB=3`, `DROP=4`, `IMPACT=5`, `SLICE=6`, `SHOOT=7`, `BURST=8`, `CHIME=9`, `FAIL=10`, `WHOOSH=11`, `BEAT=12`, `SND_USER=64`; `LOAD_MESH=0`, `LOAD_TEXTURE=1`, `LOAD_SOUND=2`, `LOAD_FIGURE=3`) |

**Mesh / vertex:** `VERTEX_STRIDE = 8` (`pos.xyz`, `normal.xyz`, `uv.xy`); `MESH_INFO_WORDS = 5` (`vertexCount`, `indexCount`, `revision`, `MESH_VERTEX_ROOM`, `MESH_INDEX_ROOM`).

### 2.6 Required and optional WASM exports

| Export | C ABI (after Blood slice lowering) | Required |
| :--- | :--- | :---: |
| `bxr_boot` | `u64 bxr_boot(u32 *cfg, len)` | Yes |
| `bxr_frame` | `void bxr_frame(h, f32 *in, in_len, u32 *out, out_len, f32 *inst, inst_len, u32 *draws, draws_len, u32 *events, events_len, f32 *env, env_len)` | Yes |
| `bxr_mesh_info` | `void bxr_mesh_info(h, u32 id, u32 *out, out_len)` | Yes |
| `bxr_copy_mesh` | `void bxr_copy_mesh(h, u32 id, f32 *verts, vlen, u32 *indices, ilen)` | Yes |
| `bxr_copy_materials` | `void bxr_copy_materials(h, f32 *out, out_len)` | Yes |
| `bxr_copy_text` | `u32 bxr_copy_text(h, u32 id, u8 *out, out_len)` | Optional |
| `bxr_loaded` | `void bxr_loaded(h, u32 kind, u32 id, f32 radius, u32 triangles)` | Optional |
| `bxr_restore` | `void bxr_restore(h, u8 *key, klen, u8 *value, vlen)` | Optional |
| `bxr_free` | `void bxr_free(h)` | Yes |
| World hooks | Stage `aura_*`/`bxr_tool`, per-world `*_state`, `*_command`/`*_set_*` (see §3) | Optional |

### 2.7 Stage command surface (`blood-aura`)

**`aura_command(h, op, a, b, x, y, z) -> u32`** (returns `0` on success, `1` unknown opcode)

| Op | Name | Arguments | Effect |
| ---: | :--- | :--- | :--- |
| 0 | `OP_SET_MODE` | `a = 0..4` | Apply mode defaults (dimming, curvature, panel count) |
| 1 | `OP_ADD_PANEL` | — | Open next hidden panel slot (pool of 16) |
| 2 | `OP_CLOSE_PANEL` | `a = index` or `x < -0.5` for last | Close panel, clear hold |
| 3 | `OP_SET_CURVATURE` | `x = degrees 0..60` | Bend all panels |
| 4 | `OP_SET_DIMMING` | `a = 0..5` | Glass tint scales with level |
| 5 | `OP_SET_ACCENT` | `a = 0xRRGGBB` | Accent → rims, orb, key lamp, halos |
| 6 | `OP_SET_VOICE` | `a = 0..3` | Voice orb idle / listening / thinking / speaking |
| 7 | `OP_SET_YAW` | `x = radians` | Orbit workspace yaw |
| 8 | `OP_RECENTER` | — | Reset yaw, offsets, holds |
| 9 | `OP_SET_PANEL_COUNT` | `a = 0..16` | Open/close panels from index 0 |
| 10 | `OP_SET_AMBIENT` | `a != 0` | Ambient motes on/off |
| 11 | `OP_TOGGLE_VOICE` | — | Cycle voice state |
| 12 | `OP_FOCUS_PANEL` | `a = 0..15` | Highlight panel slot |
| 13 | `OP_CLOSE_ALL` | — | Close all panels |

**`aura_apply_command(h, text: [u8], out: [u32]) -> u32`** parses case-insensitive text:
`mode imax_cinema`, `switch_mode gaming`, `set_mode 0`, `open_panel`, `close_panel 3`, `close_panel last`, `close_all`, `curvature 42`, `curve 36.5`, `set_curvature 30`, `dimming 5`, `dim 2`, `set_dimming 4`, `accent #38BDF8`, `color 0x22ffb5`, `theme #FF7A45`, `voice speaking`, `orb listening`, `set_voice 2`, `toggle_voice`, `ambient on`, `ambient off`, `particles true`, `recenter`, `recenter_space`, `panels 10`, `panel_count 8`, `focus 2`, `focus_panel 0`, `yaw 0.5`, `orbit -0.25`, `status`.

**`aura_state(h, out: [u32]) -> u32`** (up to 16 words; also written by `bxr_tool`)

| Word | Content |
| ---: | :--- |
| 0 | `bxr.abi.VERSION` (`1`) |
| 1 | Mode index `0..4` |
| 2 | Open panel count |
| 3 | Curvature × 100 (`4200` = 42.00°) |
| 4 | Dimming level `0..5` |
| 5 | Accent hex `0xRRGGBB` |
| 6 | Voice state `0..3` |
| 7 | Workspace yaw, f32 bits (`Float.fromBits`) |
| 8 | Ambient motes `0/1` |
| 9 | Frame count (low 32 bits) |
| 10 | Time in milliseconds |
| 11 | Target refresh Hz (`120`) |
| 12 | Focus slot |
| 13 | Palm launcher visible `0/1` |
| 14 | Grid visible `0/1` |
| 15 | Reserved `0` |

**`bxr_tool(h, name: [u8], args: [f32], out: [u32]) -> u32`** maps Aura voice tool names (`set_mode`/`switch_mode`, `open_panel`/`add_panel`/`open_app`, `close_panel`/`close_app`, `set_curvature`/`arrange_workspace`/`curvature`, `set_dimming`/`set_electrochromic_dimming`/`dimming`, `set_accent`/`customize_theme`/`mutate_xr_scene`/`accent`, `set_voice`/`set_voice_persona`/`voice_state`/`voice`, `recenter`/`recenter_space`, `set_panel_count`/`panels`, `set_ambient`/`ambient_particles`/`ambient`, `toggle_voice`, `focus_panel`/`focus_window`, `close_all`, `status`, plus any string containing a space routed through `aura_apply_command`). Unknown names return `1`. Full alias table lives in [BLOOD_XR_PLUGIN_GUIDE.md §4.2](BLOOD_XR_PLUGIN_GUIDE.md).

### 2.8 Five spatial modes (protocol `modes[]`)

| Index | ID | Label | Dimming | Target Hz | Curvature | Stage panels | Role |
| ---: | :--- | :--- | ---: | ---: | ---: | ---: | :--- |
| 0 | `command_center` | Command Center | 2 | 90 | 24° | 8 | Curved panoramic multi-app productivity arc |
| 1 | `imax_cinema` | IMAX Cinema | 5 | 90 | 42° | 3 | Ultra-wide curved theater with blackout dimming |
| 2 | `hyper_gaming` | Hyper Gaming | 4 | 120 | 30° | 6 | Low-latency 120 Hz cockpit + DP-In + Blood XR games |
| 3 | `focus_pod` | Focus Pod | 3 | 90 | 12° | 1 | Single pinned primary workspace |
| 4 | `spatial_party` | Spatial Sandbox | 1 | 90 | 18° | 8 | Mixed-reality world + social panels |

### 2.9 Twenty-four canonical protocol commands

`shared/protocol/aura_commands.json` is the canonical schema; a unit test enforces that the OpenAI tool definitions and site mirror match it verbatim.

| # | Command | Category | # | Command | Category |
| ---: | :--- | :--- | ---: | :--- | :--- |
| 1 | `open_app` | windows | 13 | `media_control` | media |
| 2 | `close_app` | windows | 14 | `audio_control` | audio |
| 3 | `focus_window` | windows | 15 | `launch_blood_xr_world` | xr |
| 4 | `arrange_workspace` | windows | 16 | `mutate_xr_scene` | xr |
| 5 | `move_resize_window` | windows | 17 | `gaming_profile` | gaming |
| 6 | `pin_window` | windows | 18 | `set_voice_persona` | voice |
| 7 | `switch_mode` | workspace | 19 | `start_voice_clone` | voice |
| 8 | `set_electrochromic_dimming` | optics | 20 | `save_workspace_snapshot` | workspace |
| 9 | `set_refresh_rate` | display | 21 | `load_workspace_snapshot` | workspace |
| 10 | `set_display_brightness` | display | 22 | `recenter_space` | xr |
| 11 | `toggle_hand_rays` | xr | 23 | `customize_theme` | optics |
| 12 | `list_open_windows` | windows | 24 | `capture_spatial_moment` | capture |

The voice → world path is: speech → OpenAI Responses function call → `AuraCommandBus.dispatch` → `AuraPlatformActions.mutateXrScene` / `launchBloodXrWorld` → `WorldHost`, which opens, enters, recenters and closes worlds. Worlds never introduce new OS-level tools. Their own hooks (`aura_command`, `cinema_command`, `*_state`, `*_set_*`, `bxr_tool`) are exports that the web showcase calls.

---

## 3. The Nine Compiled Blood 0.0.25 WASM XR Worlds

```mermaid
flowchart TB
    subgraph Worlds["Compiled WASM worlds - dist and site/xr"]
        W0["blood-aura.wasm - Blood Aura Stage - 120 Hz"]
        W1["aura-pulse.wasm - Aura Pulse - 120 Hz"]
        W2["aura-cinema.wasm - Aura Cinema - 90 Hz"]
        W3["aura-zen.wasm - Aura Zen - 90 Hz"]
        W4["aura-solar.wasm - Aura Solar - 120 Hz"]
        W5["aura-beats.wasm - Aura Beats - 120 Hz"]
        W6["aura-whiteboard.wasm - Aura Whiteboard - 120 Hz"]
        W7["aura-tabletop.wasm - Aura Tabletop - 90 Hz"]
        W8["aura-cyberdeck.wasm - Aura Cyberdeck - 120 Hz"]
    end
    Catalog["BloodXrWorldCatalog - magic, version, SHA-256"]
    Supervisor["BloodXrWorldSupervisor - 3 warm slots LRU"]
    Guard["WasmExecutionGuard - fuel, watchdog, zero page growth"]
    Host["libbloodxr_host.so - bxr.abi v1 - OpenXR Vulkan"]
    Aura["XREAL Aura - dual 1920x1200 - 70 deg - additive"]

    Worlds --> Catalog --> Supervisor --> Guard --> Host --> Aura
```

### 3.1 Master catalog

The catalog lives in `android/native-bloodxr/src/main/kotlin/com/bloodaura/bloodxr/catalog/BloodXrWorldCatalog.kt` (`BloodXrWorldCatalog.builtInWorlds`). Built-in worlds are immutable and protected: community entries can never shadow a built-in id or `.wasm` filename.

| World id | Artifact | Title | Category | Target Hz | `CFG_MAX_INSTANCES` / `DRAWS` / `EVENTS` | `CFG_WANTS` | Pooled entities | Custom exports |
| :--- | :--- | :--- | :--- | :---: | :---: | :---: | ---: | :--- |
| `blood_aura_stage` | `blood-aura.wasm` | Blood Aura Stage | `SPATIAL_OS` | **120** | 4096 / 512 / 128 | `0x7` | **261** + 2 hand rigs | `aura_command`, `aura_apply_command`, `aura_state`, `bxr_tool` |
| `aura_pulse` | `aura-pulse.wasm` | Aura Pulse | `ARCADE_ACTION` | **120** | 1024 / 64 / 128 | `0x7` | **334** | `pulse_state`, `pulse_reset` |
| `aura_cinema` | `aura-cinema.wasm` | Aura Cinema | `CINEMA` | **90** | 4096 / 512 / 128 | `0xF` | **275** | `cinema_command`, `cinema_state` |
| `aura_zen` | `aura-zen.wasm` | Aura Zen | `MEDITATION` | **90** | 512 / 64 / 64 | `0x7` | **174** | `zen_state`, `zen_ripple`, `zen_reset` |
| `aura_solar` | `aura-solar.wasm` | Aura Solar | `EDUCATION` | **120** | 1024 / 64 / 128 | `0x7` | **84** | `solar_state`, `solar_set_speed`, `solar_select` |
| `aura_beats` | `aura-beats.wasm` | Aura Beats | `MUSIC` | **120** | 1024 / 64 / 128 | `0x7` | **98** | `beats_state`, `beats_toggle`, `beats_set_bpm`, `beats_set_playing` |
| `aura_whiteboard` | `aura-whiteboard.wasm` | Aura Whiteboard | `PRODUCTIVITY` | **120** | 1024 / 64 / 128 | `0x7` | **234** | `wb_state`, `wb_set_color`, `wb_undo`, `wb_clear` |
| `aura_tabletop` | `aura-tabletop.wasm` | Aura Tabletop | `TABLETOP` | **90** | 1024 / 64 / 128 | `0x7` | **147** | `tabletop_state`, `tabletop_move`, `tabletop_set_mode`, `tabletop_reset` |
| `aura_cyberdeck` | `aura-cyberdeck.wasm` | Aura Cyberdeck | `TELEMETRY` | **120** | 1024 / 64 / 128 | `0x7` | **129** | `cyber_state`, `cyber_set_theme`, `cyber_set_metric` |

**Catalog metadata (`BloodXrWorldEntry`)**

| Id | Recommended dimming | Estimated memory pages | AR additive | VR | Bare hands flag | Voice aliases (examples) |
| :--- | ---: | ---: | :---: | :---: | :---: | :--- |
| `blood_aura_stage` | 0.10 | 128 | ✓ | ✓ | ✓ | stage, aura stage, blood aura, spatial os, hub, home |
| `aura_pulse` | 0.25 | 96 | ✓ | ✓ | — | pulse, arcade, shooter, rail shooter, action, vein shot |
| `aura_cinema` | 0.85 | 160 | ✓ | ✓ | — | cinema, imax, cinema dome, movie, theater, film |
| `aura_zen` | 0.55 | 64 | ✓ | ✓ | ✓ | zen, zen garden, meditation, relax, calm, mindfulness, breathing |
| `aura_solar` | 0.40 | 128 | ✓ | ✓ | ✓ | solar, solar system, orrery, planets, space, astronomy, science |
| `aura_beats` | 0.30 | 96 | ✓ | ✓ | ✓ | beats, beat grid, music, instrument, synth, sequencer, drum, pads |
| `aura_whiteboard` | 0.05 | 192 | ✓ | — | ✓ | whiteboard, white board, sculpt, air sculpting, draw, sketch, canvas |
| `aura_tabletop` | 0.20 | 80 | ✓ | ✓ | ✓ | tabletop, chess, holographic chess, board game, strategy, checkers |
| `aura_cyberdeck` | 0.50 | 144 | ✓ | ✓ | — | cyberdeck, deck, telemetry, holographic telemetry, hud, diagnostics, console |

> The `supportsBareHands` catalog column mirrors `BloodXrWorldEntry` exactly (it reflects the catalog capability badge); the individual worlds' gesture handling is documented per-world below.

**Shared invariants across all nine worlds**

1. `bxr_boot` writes `CFG_VERSION = 1`, includes `WANT_AR` (bit `0x2`), and returns the `std.hot` box handle; `bxr_free` releases it with `std.hot.box_drop`.
2. Every reusable entity is spawned hidden during `setup()` via `w.spawn_hidden(...)`; warm frames only mutate transforms, tints, params and sparse `set_shown` edges.
3. Fixed-size arrays only inside the frame loop — no `Vec.push`/`reserve`, no closures in hot paths, no division by `f.dt` (`f.dt == 0` freezes simulation while the host menu is open).
4. `World.begin → step → World.finish` runs exactly once per `bxr_frame`; `f.dt` is clamped before integration; `out[OUT_BODIES] = 0`, `out[OUT_HOLDS] = 0`.
5. In AR (`MODE_AR` and/or `BLEND_ADDITIVE`) the environment sky is `0,0,0`, fog is disabled, exposure is `1.0`, and all dressing uses additive flags `MATF_ADDITIVE | MATF_TWO_SIDED | MATF_NO_DEPTH_WRITE`; pure black is transparent on the Aura optics.
6. Warm frames allocate **zero** heap and grow **zero** WebAssembly memory pages after warm-up — enforced by `WasmExecutionGuard` (production strict mode) and `tools/bench-all-xr.mjs`.
7. Materials stay well under `MAX_MATERIALS = 128`; draws, instances and events stay inside the configured caps every frame.

---

### 3.2 `blood-aura.wasm` — Blood Aura Stage · 120 Hz

The reference Spatial OS stage (`xr-engine/`) renders the floating glass workspace, reactive voice orb, five pedestals, palm launcher and ambient motes, and hosts the stage command API.

- **Controls:** pinch-drag panels, pinch buttons/toggles, grab the voice orb to cycle `idle → listening → thinking → speaking`, palm-launcher chips switch modes/worlds, two-hand curvature via `OP_SET_CURVATURE`, voice/text commands (§2.7).
- **Bare-hand gestures:** pinch + drag (panel move), pinch tap (activate), left palm-up hold (launcher), wrist flick (park), gaze + pinch (distant panel/orb), open-palm hover (panel highlight).
- **Custom WASM exports:** `aura_command(h, op, a, b, x, y, z) -> u32`, `aura_apply_command(h, text: [u8], out: [u32]) -> u32`, `aura_state(h, out: [u32]) -> u32`, `bxr_tool(h, name: [u8], args: [f32], out: [u32]) -> u32`.
- **Pooled entities (261):** 16 panel slots × 13 quads/halo = **208**; voice orb core/inner/halo = **3**; orb rings = **3**; 5 pedestals × 3 = **15**; launcher chips = **5**; grid = **1**; horizon rings = **2**; motes = **24**. Two `bxr.interact.Hands` skin rigs are additional.
- **Zero-warm-allocation invariants:** `open[16]`, `held_panel` and `panel_shown[16]` are fixed arrays; launcher/motes animate pre-spawned entities only; mode changes toggle pre-allocated panel slots; `aura_command` / `aura_apply_command` never allocate.
- **Mode defaults:** dimming `[2, 5, 4, 3, 1]`, curvature `[24°, 42°, 30°, 12°, 18°]`, panels `[8, 3, 6, 1, 8]` for Command Center / IMAX Cinema / Hyper Gaming / Focus Pod / Spatial Sandbox.

---

### 3.3 `aura-pulse.wasm` — Aura Pulse · 120 Hz

Hands-first spatial reflex/rhythm arcade (`xr-engine/pulse/`): cyan `#38BDF8` orbs are caught with the **left hand**, crimson `#FF2E58` orbs with the **right hand**, inside a 70° corridor ending at a comfort catch disc `0.66 m` ahead of the eye.

- **Controls:** move the matching hand into the shrinking reticle within `0.24 m` of the orb at arrival (0.07 s catch lead); desktop/touch taps catch any orb within `0.30 m`; controllers use grip pose. Three consecutive catches raise the multiplier (max `8×`); a miss or wrong hand breaks combo. Waves accelerate from a 0.42 s to 0.20 s beat and 0.86 s to 0.50 s flight time; the headset menu freezes time/score.
- **Bare-hand gestures:** left/right hand reach-and-hold at the catch disc; open-palm or pinch catch uses the same proximity test.
- **Custom WASM exports:** `pulse_state(h, out: [u32]) -> u32` (16 words: score, combo, wave, hits, misses, mult, best_combo, total, active_orbs, wave_spawned, time_ms, combo_step, active_particles, target_hz, frames, wave_count); `pulse_reset(h)` relaunches the opening four-orb salvo.
- **Pooled entities (334):** 32 orbs × 3 (core, halo, reticle) = **96**; particles = **192**; burst rings = **8**; HUD ring segments, hand/pointer markers and dressing = **38**. Four or five draws per frame, ≤ 4 materials.
- **Zero-warm-allocation invariants:** every orb flies its full lifecycle inside the 32-slot pool; 192 burst particles recycle via a fixed cursor; events are edge-triggered (`SND_GRAB`, `SND_FAIL`, `SND_CHIME`, haptic); `pulse_tests.blood` asserts zero allocations over **720 frames** spanning waves, spawns and misses.

---

### 3.4 `aura-cinema.wasm` — Aura Cinema · 90 Hz

Standalone IMAX theater stage (`xr-engine/cinema/`): a **9-panel curved screen** (`0°–50°` curvature), 100″–300″ virtual diagonal, `16:9 / 21:9 / 2.39:1` aspects, reactive ambilight rim halo, and four theater environs (`Additive Void`, `Starfield Dome`, `Crimson Aurora`, `Midnight Drive-In`). Requests `WANT_ANCHORS` (`CFG_WANTS = 0xF`).

- **Controls:** three floating sliders below the screen — **left = film scrub**, **middle = screen curve**, **right = ambilight/dimming**; four environment selector orbs (`Void / Starfield / Aurora / Drive-In`); `cinema_command` opcodes for automation.
- **Bare-hand gestures:** pinch-touch or aim-ray drag slider knobs, pinch-tap environment orbs, gaze + pinch for distant controls, open-palm hover highlight.
- **Custom WASM exports:** `cinema_command(h, op: u32, val: f32) -> u32` (`0 SET_CURVATURE`, `1 SET_ASPECT`, `2 SET_ENVIRONMENT`, `3 SET_SIZE`, `4 SET_AMBIENT`, `5 SET_DISTANCE`, `6 SET_LUMINANCE`, `7 SET_SCRUB`, `8 CYCLE_ASPECT`, `9 CYCLE_ENVIRONMENT`, `10 RESET`; values clamp to ranges and NaN clamps low); `cinema_state(h, out: [u32]) -> u32` (16 words: ABI version, environment, aspect, centi-degrees, inches, permille halo/distance/luminance/scrub, frames, elapsed ms, active slider, target Hz `90`, derived width mm, aspect permille, scrub permille, command count).
- **Pooled entities (275):** 9-screen tiles × 7 layers = **63**; seams = **8**; posts/rim-side = **4**; bloom halos = **8**; sliders 3 × 5 = **15**; ticks = **15**; env orbs 4 × 3 = **12**; stars = **72**; geodesic dome rings = **7**; aurora ribbons = **24**; drive-in cars 6 × 4 = **24**; speaker posts 8 × 2 = **16**; moon pair = **2**; ground/road/horizon = **5**.
- **Zero-warm-allocation invariants:** `SEGMENTS = 9` arrays are fixed; slider drag only updates transforms and `INST_PARAM`; environs share one pool and toggle `set_shown`; luminance smoothing is a single scalar; numeric command handling is branch-only.

---

### 3.5 `aura-zen.wasm` — Aura Zen · 90 Hz

A floating raked sand tray (`1.02 m` ahead, `y = 1.08 m`) with a bonsai, a koi pond, a warm stone lantern and drifting fireflies/embers — the 90 Hz meditation garden (`xr-engine/zen/`). Luminous concentric sand rings pulse gently (auto pulse every `1.7 s`); **6 koi** swim circular and figure-eight paths in the pond (`0.23 m` radius); the bonsai trunk uses **9** additive capsule segments with **16** cherry-blossom clusters; the stone lantern drops embers and fireflies. In AR the tray is the only surface and all light is additive; VR preview adds the room backdrop.

- **Controls:** pinch near the sand or pond to send a cyan ripple and attract the koi toward the world-space point for `3.6 s` (clamped onto the tray); `zen_ripple(x, z)` injects the same event programmatically; `zen_reset()` clears ripples, attraction, timers and pulse counters and increments the reset counter. Auto pulses keep the garden alive without input.
- **Bare-hand gestures:** pinch near sand/pond (ripple + attract koi), open-palm hover (hand markers + highlight), two-hand pinch (garden inspection), relaxed rest pose (garden continues auto-pulsing).
- **Custom WASM exports:** `zen_state(h, out: [u32]) -> u32` (16 words: time_ms, target_hz `90`, frames, ripples, ripples_spawned, pinches, hand_mask, koi `6`, koi_attracted, attract_ms, attract_x, attract_z, fireflies `32`, embers `24`, resets, blossoms `16`); `zen_ripple(h, x: f32, z: f32)`; `zen_reset(h)`.
- **Pooled entities (174):** tray = **1**; sand sheet = **1**; pond = **1**; pond rim = **1**; pond rings = **2**; sand rings = **9**; 16 ripples × 2 = **32**; 2 hands × 2 = **4**; bonsai trunk segments = **9**; 16 blossoms × 2 = **32**; 6 koi × 3 (body, tail, halo) = **18**; 6 lantern stones + light + halo = **8**; particles (32 fireflies + 24 embers) = **56**.
- **Zero-warm-allocation invariants:** ripples recycle from the fixed **16**-slot ring (`RIPPLES = 16`); particles recycle from the fixed **56**-slot pool (`PARTICLES = FIREFLIES + EMBERS`); sand rings, blossoms and trunk segments are pre-spawned and animate purely from clock scalars; koi paths are closed-form; `SEED = 0x7e17_a11e` sets deterministic initial phases; no allocation on pinch/ripple; `f.dt == 0` freezes the simulation.

---

### 3.6 `aura-solar.wasm` — Aura Solar · 120 Hz

Tabletop Solar System orrery hanging `1.6 m` ahead at `y = 1.25 m`: Sun + two corona halos, **8 planets** with halos, Earth's Moon, Saturn's **24 segmented rings**, **8 orbit rings**, **24 starfield motes**, hand reticles and a prism targeting reticle. Keplerian orbits use `omega = KEPLER_K / r^1.5` with `KEPLER_K = 0.060`.

- **Controls:** two-hand pinch distance scales the whole orrery `0.5×–2.0×` (`SCALE_SPAN = 0.40 m`); lateral pinched-hand movement warps time up to `5.0×`; pinch/aim at a planet selects it and shows the focus flash; `solar_select(planet_idx)` selects Mercury..Neptune (`0..7`, ≥ 8 clears); `solar_set_speed(speed_milli)` sets 0..5000 = `0.0×..5.0×`.
- **Bare-hand gestures:** two-hand pinch + pull (scale), two-hand pinch + slide (time warp), pinch/poke planet (select), open-palm hover (target reticle), palm-up glance (radial menu).
- **Custom WASM exports:** `solar_state(h, out: [u32]) -> u32` (16 words: selected, speed_milli, scale_milli, sim_time_ms, time_ms, frames, target_hz `120`, planet_count `8`, orbit_rings `8`, saturn_segments `24`, stars `24`, entities `84`, pinch_hands, select_count, earth_angle_milli, select_flash_milli); `solar_set_speed(h, speed_milli: u32)`; `solar_select(h, planet_idx: u32)`.
- **Pooled entities (84):** sun core = **1**; sun corona = **2**; 8 planets × 2 = **16**; Moon pair = **2**; Saturn ring segments = **24**; orbit rings = **8**; stars = **24**; 2 hand reticles × 2 = **4**; targeting reticle (outer/inner/glow) = **3**.
- **Zero-warm-allocation invariants:** orbital positions are closed-form from `sim_time` and per-planet radius; Saturn ring segments are pre-spawned once and only rotated/scaled; selection changes scalars; `TOTAL_ENTITIES = 84` never grows; zero `Vec`/string operations per frame.

---

### 3.7 `aura-beats.wasm` — Aura Beats · 120 Hz

Curved **8-step × 4-track** holographic step sequencer (`1.02 m` ahead): Kick (crimson), Snare (cyan), Hi-Hat (gold) and Synth Lead (violet, A-minor pentatonic pitch table). A playhead sweeps the eight eighth-note steps of one 4/4 bar; active steps bloom and four spectrum pillars bounce when their track fires.

- **Controls:** bare hands poke pads (0.32 s hand debounce) or desktop pointer clicks them (0.25 s debounce) to toggle steps; `beats_toggle(track, step)`; `beats_set_bpm(bpm)` clamps `60..180` (default `124`); `beats_set_playing(playing)` starts/stops the clock. Default groove masks: Kick `0x55`, Snare `0x44`, Hi-Hat `0xAA`, Lead `0xA9`.
- **Bare-hand gestures:** hand poke into pad touch volume, pinch/poke toggle, palm-up glance (BPM/play radial menu), two-hand pinch (BPM scrub).
- **Custom WASM exports:** `beats_state(h, out: [u32]) -> u32` (8 words: playing, bpm, step, mask_kick, mask_snare, mask_hat, mask_lead, trigger counter); `beats_toggle(h, track: u32, step: u32)`; `beats_set_bpm(h, bpm: u32)`; `beats_set_playing(h, playing: u32)`.
- **Pooled entities (98):** 32 pads × 2 (body + glow) = **64**; playhead pair = **2**; 4 EQ bars × 2 = **8**; panel = **1**; 2 hand rings/halos × 2 = **4**; cursor pair = **2**; grid = **1**; horizon rings = **2**; back halos = **2**; motes = **12**.
- **Zero-warm-allocation invariants:** exactly 32 pre-spawned pads (`PADS = 32`) indexed by `track * 8 + step`; trigger state is a scalar counter; EQ pillars are fixed entities; beat phase derived from clock modulo step duration; pointer/hand hit tests are pure math; no dynamic pad creation.

---

### 3.8 `aura-whiteboard.wasm` — Aura Whiteboard · 120 Hz

Additive-optics 3D air-sculpting canvas (`xr-engine/whiteboard/`): a fixed pool of **192 glowing 3D stroke-node prisms** follows right-hand pinch trails in 6DoF, with a left-hand floating dock holding **5 ink orbs** (Blood Crimson, Prism Cyan, Solar Amber, Neon Emerald, Pure White), Undo and Clear pedestals, and a pre-placed signature Aura prism emblem.

- **Controls:** hold a right-hand pinch and move to emit beads every `BEAD_STEP = 0.025 m`; poke a palette orb (hit radius `0.044 m`) to change ink; poke Undo or Clear pedestals (hit radius `0.052 m`); `wb_set_color(color_idx 0..4)`, `wb_undo()`, `wb_clear()`. The opcode works at `120 Hz`, and the catalog entry is AR-additive only (`supportsVr = false`).
- **Bare-hand gestures:** right-hand pinch trail (draw), left-hand pinch/poke palette orb (color), poke pedestal (undo/clear), open-palm hover over dock (highlight), two-hand gesture leaves the fixed word-locked emblem untouched.
- **Custom WASM exports:** `wb_state(h, out: [u32]) -> u32` (16 words: color, active_nodes, active_strokes, undos, clears, pool_size `192`, target_hz `120`, frames, drawing, time_ms, last_stroke, total_nodes, palette_hits, emblem_nodes, strokes_issued, brushes `5`); `wb_set_color(h, color_idx: u32)`; `wb_undo(h)`; `wb_clear(h)`.
- **Pooled entities (234):** 192 stroke-node prisms; 5 brush orbs × 3 (core, halo, ring) = **15**; undo pedestal (base, glow, tail, 2 head bars) = **5**; clear pedestal (base, glow, 2 X bars) = **4**; dock (rail, base, top, aura) = **4**; right-hand halo/ring/tip = **3**; left-hand halo/ring = **2**; grid = **1**; back halos = **2**; motes = **6**.
- **Zero-warm-allocation invariants:** strokes overwrite the fixed 192-node ring using `POOL = 192`; undo pops node spans back to the previous stroke boundary; color changes only retint existing nodes; emblem nodes are allocated once at setup; no text/mesh generation during drawing; per-frame work is a bounded loop over the pool.

---

### 3.9 `aura-tabletop.wasm` — Aura Tabletop · 90 Hz

Floating additive **8×8 holographic Chess & Checkers board** at tabletop height (`y = 0.95 m`, `z = -1.1 m`), square size `0.08 m`, half-board `0.32 m`, pick radius `0.080 m`, magnetic snap radius `0.068 m`. Supports **Chess** (`MODE_CHESS = 0`, piece kinds Pawn/Rook/Knight/Bishop/Queen/King) and **Checkers** (`MODE_CHECKERS = 1`, `KIND_DISC`, promoted king scale `1.16`), with capture trays left/right and full check/checkmate detection.

- **Controls:** pinch a friendly piece and drag to a legal target; magnetic snap at `0.068 m`; capture trays at `x = ±0.455 m`; hover/target/selection reticles show legal squares; `tabletop_move(from_sq, to_sq) -> 1|0`; `tabletop_set_mode(0|1)`; `tabletop_reset()`; a compact 8×8 status block (`STATE_STATUS`) reports turn/check/checkmate/game-over.
- **Bare-hand gestures:** pinch pick-and-place piece, pinch drag to capture tray, open-palm hover (reticle), pinch tap select, two-hand pinch (board inspection), palm-up glance (mode/reset radial menu).
- **Custom WASM exports:** `tabletop_state(h, out: [u32]) -> u32` (24 words: mode, turn, lifted, held_from, hover_sq, target_sq, selected_sq, pieces_cyan, pieces_crimson, captured_cyan, captured_crimson, moves, check, checkmate, game_over, time_ms, target_hz `90`, frames, active_pieces, tray_count, last_from, last_to, last_capture, status); `tabletop_move(h, from_sq, to_sq) -> u32`; `tabletop_set_mode(h, mode)`; `tabletop_reset(h)`.
- **Pooled entities (147):** 64 board tiles; 32 light-square etch frames; border rim = **1**; 2 trays × 2 (base + rim) = **4**; hover/target/select reticles = **3**; 32-piece pool = **32**; grid = **1**; back halos = **2**; motes = **8**.
- **Zero-warm-allocation invariants:** board is a fixed 64-byte array; all 32 pieces are pre-spawned and pre-bound to every piece mesh/material group at setup (swapping piece kind is a mesh swap, never a material creation); capture state lives in fixed arrays; check/legal-move generation uses fixed stack arrays; clocks/animations pause on `f.dt == 0`.

---

### 3.10 `aura-cyberdeck.wasm` — Aura Cyberdeck · 120 Hz

Additive holographic telemetry war-room deck wrapping around the user: a spinning network-topology crystal core (`1.15 m` ahead) with dual counter-rotating data rings, **16 live telemetry bar prisms** across a 76° lower arc, **3 curved floating data slates** (`0.42 × 0.25 m`, `0.045 m` bow, pick radius `0.48 m`) that tilt toward the viewer and glow cyan when selected, **16 orbit nodes**, **24 slate data pips**, plus **3 visualization themes**: `0 Crimson Ops`, `1 Prism Cyan`, `2 Emerald Matrix`.

- **Controls:** pinch/aim a data slate to select it (`selected` word, `SELECT_NONE = 3`); pinch a theme chip or call `cyber_set_theme(theme 0..2)`; feed telemetry percentages with `cyber_set_metric(idx 0..15, pct 0..100)`; the 16 lower-arc bars and the slate mini-charts update live; telemetry protocol commands can drive metrics from Android XR system stats.
- **Bare-hand gestures:** pinch/poke data slate (select), pinch-drag slate (inspect), open-palm hover (reticle), two-hand pinch (deck scale), palm-up glance (theme radial menu).
- **Custom WASM exports:** `cyber_state(h, out: [u32]) -> u32` (32 words: 16 summary words — theme, selected, selections, frames, time_ms, target_hz `120`, theme_count `3`, slate_count `3`, bar_count `16`, version, metric_sum, metric_avg, metric_peak, focus, swarm_nodes, core_phase — followed by `STATE_METRICS + 0..15` live percentages); `cyber_set_theme(h, theme: u32)`; `cyber_set_metric(h, idx: u32, pct: u32)`.
- **Pooled entities (129):** crystal core + halo = **2**; 2 data rings = **2**; 16 orbit nodes; 16 bars × 3 (bar, cap halo, tick) = **48**; 3 slates × 4 (panel, halo, accent, reticle) = **12**; 24 slate data pips; 2 deck rings = **2**; grid = **1**; 2 horizon rings = **2**; 2 back halos = **2**; 12 motes; 2 hand rings/halos × 2 = **4**; cursor pair = **2**.
- **Zero-warm-allocation invariants:** metrics are a fixed `[u32; 16]` array; theme switches only change tint/emissive colors and visibility; slate picking is pure distance math; orbit nodes/rings rotate from clock scalars; telemetry updates never rebuild meshes or materials.

---

## 4. 120 Hz Vulkan & OpenXR C++20 Engine Pipeline

All engine code under `android/native-bloodxr/src/main/cpp/` is header-only C++20, organised into small namespaces (`bloodxr::perf`, `bloodxr::vulkan`, `bloodxr::xr`), and is host-testable without an Android device. Kotlin mirrors exist for the JVM side (`MeshBatchScheduler`, `SpatialLodController`, `BxrAbiFrameValidator`, `OpenXrLayerComposer`, `AdditiveMaterialCompiler`).

```mermaid
flowchart LR
    A["World output: out, inst, draws, events, env"] --> B["perf/bxr_abi_validator.hpp<br/>validate_and_sanitize_frame"]
    B --> C["perf/bxr_instance_culler.hpp<br/>dual-eye frustum union"]
    C --> D["perf/bxr_lod_selector.hpp<br/>32 PPD + thermal LOD, ±12% hysteresis"]
    D --> E["perf/bxr_mesh_batcher.hpp<br/>64-bit sort key + coalesced batches"]
    E --> F["vulkan/xr_staging_ring.hpp<br/>3-frame Vulkan staging bump ring"]
    F --> G["Vulkan instanced draw submission"]
    G --> H["vulkan/xr_multilayer_compositor.hpp<br/>OpenXR 16-layer additive compositor"]
    H --> I["XREAL Aura: 2 x 1920x1200 @ 120 Hz"]
```

**Per-frame order**

1. `WasmExecutionGuard` arms fuel/watchdog; the world runs `bxr_frame` inside the guard.
2. Host copies `out`, `inst`, `draws`, `events`, `env` into pinned buffers and calls `validate_and_sanitize_frame`.
3. Validator clamps counts, sanitizes transforms/rotation/scale/sky in place, clamps draw ranges and enforces pure-black AR clear color; `PluginQuarantine` latches after 3 consecutive corrupt frames.
4. Dual-eye culler extracts frusta per eye, tests bounding spheres against the union and packs up to 64 visibility bits per `uint64_t`.
5. `evaluate_lod` / `evaluate_lod_batch` chooses `LOD0_HERO..CULLED_SUBPIXEL` from angular size at 32 PPD, applies ±12% hysteresis, +1 peripheral tier bias outside the 20° foveal cone and thermal threshold scaling.
6. `BxrMeshBatcher` packs each instance into a 64-bit key, sorts, coalesces contiguous draw groups and emits compact `BxrDrawBatch` runs for `vkCmdDrawIndexed(..., instanceCount, ...)`.
7. `StagingRing` bump-allocates instance, draw-descriptor and material slices in the current frame slot (3 frames in flight, O(1) reset, no mid-frame `vkAllocateMemory`).
8. `MultilayerCompositor` validates, priority-evicts and depth-sorts up to 16 hardware OpenXR layers (projection, cylinder IMAX, quad app panel, head-locked HUD) and reports over-cap layers as 3D-projection fallback merges.
9. `xr_frame_pacing.hpp` (`RollingFrameStats`, `frame_budget_ms`, X1S 3 ms prediction, thermal warnings) drives refresh step-down decisions.

### 4.1 64-bit Sort-Key Instanced Mesh Batcher — `perf/bxr_mesh_batcher.hpp`

Namespace `bloodxr::perf`. Fixed-capacity, allocation-free batcher that converts culled, LOD-selected instances into sorted 64-bit keys and coalesced instanced draw batches.

**Sort key bit layout (`uint64_t`)**

| Bits | Width | Field | Shift constant | Mask |
| :--- | ---: | :--- | :--- | :--- |
| 63–62 | 2 | `renderPass` | `kSortKeyRenderPassShift = 62` | `0x3` |
| 61–60 | 2 | `blendMode` (`0` opaque, `1` alpha, `2` additive, `3` reserved) | `kSortKeyBlendModeShift = 60` | `0x3` |
| 59–44 | 16 | `materialId` (uses `0..127`) | `kSortKeyMaterialIdShift = 44` | `0xFFFF` |
| 43–28 | 16 | `meshId` (includes LOD variant) | `kSortKeyMeshIdShift = 28` | `0xFFFF` |
| 27–12 | 16 | `depthQuantized` (`0` near … `65535` far) | `kSortKeyDepthShift = 12` | `0xFFFF` |
| 11–0 | 12 | `flags` (`kSortKeyMaxFlags = 0x0FFF`) | `kSortKeyFlagsShift = 0` | `0x0FFF` |

- **Ordering:** `pack_sort_key` masks out-of-range fields to their bit widths; for transparent blend modes (alpha/additive/reserved) it stores the **bitwise complement** `0xFFFF - depth` so a single ascending `uint64_t` sort yields opaque front-to-back (early-Z) followed by transparent back-to-front (correct additive accumulation).
- **Quantization:** `quantize_depth(normalized)` maps `[0,1]` to `0..65535` (NaN → far plane `65535`; ≤0 → `0`; ≥1 → `65535`); `dequantize_depth` reverses it.
- **Coalescing:** bits `[63:28]` form the draw group (`sort_key_group(key) = key >> 28`); equal `(renderPass, blendMode, materialId, meshId)` runs collapse into one `BxrDrawBatch{meshId, materialId, blendMode, firstInstance, instanceCount, renderPass}`, emitted as one instanced draw.
- **Capacity:** `BxrMeshBatcher<MaxInstances = 1024, MaxBatches = 128>` by default; stage/cinema can instantiate with `4096` instance slots. Overflow beyond `MaxInstances` increments `rejectedInstanceCount`; excess runs beyond `MaxBatches` increment `batchOverflowCount`; both are surfaced via `overflowed()`.
- **Telemetry:** `submission_count`, `rejected_instance_count`, `opaque/transparent instance and batch counts`, `draw_call_reduction_ratio()` (`1 − batches/instances` for non-empty frames), `instance_at`, `batch_at`.

```cpp
namespace bloodxr::perf {

enum class BxrBlendMode : std::uint8_t { kOpaque = 0, kAlphaBlend = 1, kAdditive = 2, kReserved = 3 };

struct BxrDrawBatch {
    std::uint16_t meshId = 0;
    std::uint16_t materialId = 0;
    BxrBlendMode blendMode = BxrBlendMode::kOpaque;
    std::uint32_t firstInstance = 0;
    std::uint32_t instanceCount = 0;
    std::uint8_t renderPass = 0;
};

struct BxrMeshInstance { std::uint64_t sortKey = 0; std::uint32_t payload = 0; std::uint32_t sequence = 0; };

template <std::size_t MaxInstances = 1024, std::size_t MaxBatches = 128>
class BxrMeshBatcher {
public:
    void reset() noexcept;
    bool submit(std::uint8_t renderPass, BxrBlendMode blendMode,
                std::uint16_t materialId, std::uint16_t meshId,
                std::uint16_t depthQuantized, std::uint16_t flags = 0,
                std::uint32_t payload = 0) noexcept;
    bool submit_key(std::uint64_t sortKey, std::uint32_t payload = 0) noexcept;
    std::size_t build_batches() noexcept;   // std::sort ascending + coalesce, no heap
    const BxrDrawBatch* batches() const noexcept;
    std::size_t batch_count() const noexcept;
    const BxrMeshInstance* instances() const noexcept;
    std::size_t instance_count() const noexcept;
    double draw_call_reduction_ratio() const noexcept;
    bool overflowed() const noexcept;
};

}  // namespace bloodxr::perf
```

**Kotlin mirror:** `perf/MeshBatchScheduler.kt` exposes `BxrSortKey`, `BxrBlendMode`, `BxrSortKeyFields`, `BxrDrawBatch`, `BatchScheduleSummary`, unsigned comparison helpers and the same `pack/unpack` math for JVM tests and tools.

---

### 4.2 Dual-Eye Frustum Culler — `perf/bxr_instance_culler.hpp`

Namespace `bloodxr::perf`. Extracts six inward-facing planes from each eye's column-major `proj * view` matrix (Gribb–Hartmann with **Vulkan clip depth `0..1`**) and tests instances against the **union** of left and right eye frusta — an object just outside the left eye can still be visible to the right eye at the Aura's ~64 mm IPD.

**Constants and geometry**

| Constant | Value |
| :--- | :--- |
| `kAuraDefaultFovDeg` | `70.0f` |
| `kAuraEyeWidth` / `kAuraEyeHeight` | `1920.0f` / `1200.0f` |
| `kAuraDefaultEyeAspect` | `1.6` |
| `kMaxPackedSpheres` | `64` |
| Frustum plane order | `left, right, bottom, top, near, far` |
| Default near / far (`make_aura_eye_clip_from_world`) | `0.05 m` / `100.0 m` |

**API surface**

| Symbol | Behavior |
| :--- | :--- |
| `make_perspective_vulkan(fov_y_deg, aspect, near, far)` | Right-handed perspective, looking down `-Z`, depth `[0, 1]`; invalid inputs return zero matrix |
| `make_aura_eye_clip_from_world(eye_offset_x_m, near, far, fov_y_deg)` | Applies eye offset along `+X` (left negative, right positive) then projection |
| `extract_frustum_planes(clip_from_world)` / `make_frustum(...)` | Returns `Frustum{6 planes, valid}`; rejects non-finite or degenerate matrices |
| `sphere_visible_in_frustum(frustum, center, radius)` | Conservative test `dot(n, c) + d >= -radius`; invalid frustum returns `true` (never hides the scene); non-finite or negative-radius spheres are culled |
| `cull_dual_eye_spheres(left, right, spheres, count)` | Tests up to 64 spheres; returns `uint64_t` mask where bit `i` = visible in left **OR** right eye |
| `popcount_mask(mask)` | Counts visible bits without intrinsics dependency |

**Per-instance cull extension:** for entity pools larger than 64, the host runs the same plane test per instance using the instance's world-space bounding sphere (mesh radius × max scale); the 64-sphere packed path is used for coarse chunk/pedestal groups. A non-finite transform is culled, and culled instances consume zero staging bytes.

---

### 4.3 32-PPD Foveated LOD Selector — `perf/bxr_lod_selector.hpp`

Namespace `bloodxr::perf`. Constants mirror the Aura display: `kAuraLodFovDeg = 70.0f`, `kAuraLodEyeWidthPx = 1920.0f`, `kAuraLodEyeHeightPx = 1200.0f`, `kAuraLodPixelsPerDegree = 32.0f`, `kAuraLodRefreshHz = 120`.

**Selection pipeline (`evaluate_lod(camera, object, state, config, thermal)`)**

1. **Projected angular diameter:** `2 * atan2(radius, distance)` in degrees, capped at `180°`; `pixel_coverage = angular_deg * 32 PPD`.
2. **Tiers + sub-pixel cull:**

| Tier | Angular threshold | At 32 PPD | Triangle budget | Meaning |
| :--- | :--- | :--- | ---: | :--- |
| `LOD0_HERO` | `≥ 12°` | `≥ 384 px` | 100% | Hero detail |
| `LOD1_HIGH` | `≥ 4°` | `≥ 128 px` | 40% | High detail |
| `LOD2_MEDIUM` | `≥ 1°` | `≥ 32 px` | 15% | Medium detail |
| `LOD3_IMPOSTOR` | `≥ 0.15°` and `≥ 5 px` | `≥ 4.8 px` | 5% | Coarse impostor |
| `CULLED_SUBPIXEL` | below either floor | `< 5 px` or `< 0.15°` | 0% | Culled |

3. **±12% hysteresis (`hysteresis_fraction = 0.12`):** degrading keeps the richer tier until angular size falls below `boundary × (1 − 0.12)`; upgrading promotes only once size clears `boundary × (1 + 0.12)` (and the sub-pixel floor uses the same `× 1.12` / `× 0.88` deadband). `LodHysteresisState` stores the **raw pre-bias tier** per entity, so foveal/thermal changes never corrupt the deadband history.
4. **Foveal bias:** a **20° full cone** (`10°` half-angle around camera forward) is the foveal region; objects outside it receive `+1` tier bias (`foveal_lod_bias = 1`) when `foveation_enabled`.
5. **Thermal scaling:** `ThermalLodTier` scales all angular/pixel thresholds smoothly: `NOMINAL 1.0×`, `MODERATE 1.4×`, `ELEVATED 1.9×`, `CRITICAL 2.6×`; triangle estimates use integer percentages so C++ and Kotlin agree bit-for-bit.

- **API:** `projected_angular_diameter_deg`, `pixel_coverage`, `angular_offset_deg`, `estimated_triangles`, `evaluate_lod`, and `evaluate_lod_batch` (max **`kMaxLodBatchObjects = 256`** per call; sets `summary.truncated` and reports per-tier counts plus `estimated_triangles`).
- **Kotlin mirror:** `perf/SpatialLodController.kt` (`LodTier`, `ThermalLodTier`, `LodSelectorConfig`, `LodSelection`, `SpatialLodController.evaluate/evaluateBatch`, same constants).

---

### 4.4 OpenXR 16-Layer Additive Compositor — `vulkan/xr_multilayer_compositor.hpp`

Namespace `bloodxr::xr` (with Kotlin mirror `vulkan/OpenXrLayerComposer.kt`). Aura supports additive environment blending, so light from every layer sums onto the real world. App panels and Android UI are submitted as native OpenXR composition layers (`XrCompositionLayerProjection`, `XrCompositionLayerCylinder`, `XrCompositionLayerQuad`) at native pixel density instead of being double-sampled through the 3D scene texture — this keeps typography crisp at **32 PPD**.

**Constants**

| Constant | Value | Meaning |
| :--- | ---: | :--- |
| `MAX_LAYERS` / `kMaxCompositorLayers` | **16** | OpenXR `xrEndFrame` hardware cap |
| `kMaxRegisteredCompositorLayers` | **64** | Layers the composer may track before eviction/merge |
| `kAuraPixelsPerDegree` | `32.0f` | Text sharpness target |
| `kAuraPanelWidthDeg` / `kAuraPanelHeightDeg` | `60.0f` / `37.5f` | 1920/32 and 1200/32 |
| `kCrispTextPpdTolerance` | `0.01f` | Tolerance for `is_crisp_text_layer` |
| `kAuraAdditiveLuminanceBudgetNits` | `600.0f` | Base additive budget |
| `kMaxElectrochromicDimmingLevel` | `5` | 0 clear → 5 cinema blackout |
| Dimming luminance scale | `{1.00, 0.90, 0.80, 0.70, 0.60, 0.50}` | Budget scales down as lenses darken |
| Refresh ladder | `{72, 90, 120}` | Bandwidth telemetry and normalization |

**Layer types and priority**

| `CompositorLayerType` | OpenXR shape | Priority (eviction order) |
| :--- | :--- | :--- |
| `kProjection3D` | `XrCompositionLayerProjection` (2 views) | `PROJECTION_3D` (1) |
| `kCylinderImax` | `XrCompositionLayerCylinder` (curved screen) | `FOCUSED_PANEL` if focused, else `PROJECTION_3D` |
| `kQuadAppPanel` | `XrCompositionLayerQuad` (crisp Android/web app panel) | `FOCUSED_PANEL` if focused, else `PERIPHERAL_PANELS` (0) |
| `kHudHeadLocked` | `XrCompositionLayerQuad` (head-locked HUD) | `HUD_HEAD_LOCKED` (3, highest) |

**Composition rules (`MultilayerCompositor::compose(CompositorRequest)`)**

- Registration is fixed-capacity: `upsert_layer(layer)` inserts by `id` or replaces; `remove_layer(id)`; `clear()`; table full beyond 64 registered layers returns `false`.
- Every visible layer is validated: additive blend only (`kUnsupportedBlendMode` rejects alpha-blend — additive optics only permit additive layers), premultiplied linear color with `0 ≤ rgb ≤ alpha ≤ 1`, pure additive-black `#000000` floor (sRGB CIE76 `ΔE < 3`), pure additive-black clear color, finite pose with normalized quaternion and non-negative depth, positive quad/cylinder geometry, opacity `0..1`, luminance ≥ 0. Invalid layers increment `rejected_count` and are never submitted.
- **Hardware cap + priority eviction:** candidates sort by priority (HUD > focused > projection > peripheral), then nearest depth, then lowest id. The top `min(request.max_hardware_layers, 16)` become hardware layers; valid over-cap layers are **not dropped** — they are returned as `fallback_layer_ids` to be merged into the 3D projection scene (`fallback_merged_count`). `max_hardware_layers = 0` sends everything to fallback.
- **Submission order:** projection layer first, then quad/cylinder layers **far-to-near** by `pose.depth_m`; at equal depth lower priority is drawn first so HUD/focused layers end up on top (deterministic id tie-break).
- **Luminance budget:** total requested luminance (`Σ luminance_nits × opacity`) is compared with `luminance_budget_nits(dimming) = 600 × scale[dimming]`; the applied global scale and emitted luminance are reported in `CompositorSubmissionStats` (clamped to the budget).
- **Text sharpness:** a quad/cylinder layer is "crisp" when `texture_width / angular_width_deg ≥ 32 PPD − 0.01` (`angular width = 2·atan(width / (2·depth))` for quads, `central_angle` for cylinders); projection layers are not counted as crisp native layers.
- **Bandwidth telemetry:** scanout + one RGBA8 sample read per submitted hardware layer (projection sampled twice) reported as `frame_bytes` and MB/s at 72 / 90 / 120 Hz (`estimate_compositor_bandwidth_mbps`).
- **Fixed layer recipe for Aura UI:** projection layers carry the additive world (slot 0/1), cylinder layers carry curved app/media panels, quad layers carry Android UI/chrome at native 32 PPD, and the head-locked HUD layer is always retained by priority eviction. The event surface reports `registered_layer_count`, `layer_count`, `hardware_quad_count`, `hardware_cylinder_count`, `hardware_projection_count`, `fallback_merged_count`, `rejected_count`, `invisible_count`, `crisp_text_layer_count`, `luminance_budget_*` and `all_additive`.

---

### 4.5 Triple-Buffered Vulkan Staging Ring — `vulkan/xr_staging_ring.hpp`

Namespace `bloodxr::vulkan` (implemented; see the header). Keeps **3 frames in flight** (`kFramesInFlight = 3`) so CPU writes to a mapped staging buffer are never overwritten while the GPU/X1S warp stage still reads them. Each frame owns an independent linear bump region inside one caller-owned `VkBuffer`/`VkDeviceMemory`; `begin_frame()` resets that frame's cursor in O(1).

**Constants**

| Constant | Value | Meaning |
| :--- | ---: | :--- |
| `kFramesInFlight` | `3` | Triple buffering depth |
| `kMinUniformBufferOffsetAlignmentFloor` | `64` | Uniform offset alignment floor |
| `kDefaultUniformBufferOffsetAlignment` | `256` | Default ring alignment |
| `kMinStorageBufferOffsetAlignmentFloor` | `16` | Storage alignment floor |
| `kDefaultStorageBufferOffsetAlignment` | `64` | Default storage alignment |
| `kBloodXrMaxInstances` | `1024` | Default instance budget in the footprint helper |
| `kBloodXrInstanceStrideBytes` | `80` | GPU instance stride (padded to 80 B) |
| `kBloodXrMaxDrawDescriptors` | `512` | Default draw descriptor cap |
| `kBloodXrDrawDescriptorBytes` | `32` | GPU draw descriptor (indices + indirect args) |
| `kBloodXrMaxMaterials` | `64` | Material UBO slots in the ring footprint |
| `kBloodXrMaterialUboSizeBytes` | `256` | Per-slot UBO block size |

**Ring footprint math (`compute_blood_xr_footprint()` at alignment 256)**

| Sub-buffer | Bytes per frame (default 1024-instance footprint) |
| :--- | ---: |
| Instances (`1024 × 80`, aligned 256) | **81,920** |
| Draw descriptors (`512 × 32`, aligned 256) | **16,384** |
| Material UBOs (`64 × 256`, aligned 256) | **16,384** |
| **Per frame** | **114,688 B (112 KiB)** |
| **Total × 3 frames** | **344,064 B (336 KiB)** |

For 4096-instance worlds, size the same way: `4096 × 80 = 327,680 B` + `16,384` + `16,384` = **360,448 B/frame**, **1,081,344 B total (1.03 MiB)** across 3 frames.

**Allocator behavior**

- `StagingRing(total_capacity_bytes, uniform_alignment = 256)` splits capacity evenly into 3 frame regions (`per_frame_capacity = total / 3`).
- `begin_frame(frame_index)` returns `false` for `frame_index >= 3`; resets only that frame's `cursor` and increments `frames_begun`.
- `allocate(size_bytes, alignment = 0)` / `allocate_for_frame(...)` align up using power-of-two alignment only (non-power-of-two or overflow returns an invalid slice and increments `rejected`), check capacity, return `StagingSlice{offset, size, frame_index, valid}`; zero-byte allocations succeed without consuming capacity.
- No `new`, no `free`, no `std::vector`; telemetry exposes `cursor`, `frame_peak`, `frame_allocations`, `frame_rejected`, `peak_watermark`, `overall_utilization()` in `[0, 1]`.
- Submission protocol: wait on the frame's fence (signaled after 3 frames), `begin_frame(slot)`, bump-allocate all per-frame slices, write mapped memory, record draws, submit, advance `slot = (slot + 1) % 3`.
- Overflow policy: frames that cannot fit are trimmed to the largest whole draws that fit and a budget warning is emitted; no mid-frame Vulkan allocation occurs after warm-up.

---

### 4.6 `bxr.abi` v1 Frame Validator & NaN/Bounds Sanitizer — `perf/bxr_abi_validator.hpp`

Namespace `bloodxr::perf` (Kotlin mirror `abi/BxrAbiFrameValidator.kt`). Sits between the WASM world and every engine stage. It is the trust boundary for untrusted/hot-reloaded `.wasm`: no world output reaches Vulkan until counts, transforms, environment and AR clear color are validated.

**Boot config validation — `validate_boot_config(span<int32>)`**

Returns `BootConfigValidation{violations bitmask, sanitized[16]}`. Always yields a usable contract: fills defaults (`version = 1`, `maxInstances = 4096`, `maxDraws = 512`, `maxEvents = 128`, `targetHz = 120`, `wants = 0`), copies up to 16 words, and flags:

| Violation bit | Value | Condition | Sanitized result |
| :--- | :--- | :--- | :--- |
| `kViolationConfigTooShort` | `1 << 0` | Fewer than 16 words | Missing words defaulted |
| `kViolationVersionMismatch` | `1 << 1` | `cfg[0] != 1` | Forced to `1` |
| `kViolationMaxInstancesInvalid` | `1 << 2` | `≤ 0` or `> 65536` | `4096` |
| `kViolationMaxDrawsInvalid` | `1 << 3` | `≤ 0` or `> 16384` | `512` |
| `kViolationMaxEventsInvalid` | `1 << 4` | `≤ 0` or `> 4096` | `128` |
| `kViolationTargetHzInvalid` | `1 << 5` | Not `72/90/120` | `120` |
| `kViolationWantsUnknownBits` | `1 << 6` | Negative or bits outside `WANT_*` mask | Masked to known bits |

**Per-frame validation — `validate_and_sanitize_frame(FrameBufferViews, FrameValidationOptions)`**

`FrameBufferViews` carries spans for `out`, `inst`, `draws`, `events`, `env`. `FrameValidationOptions` carries `maxInstances`, `maxDraws`, `maxEvents`, `mode`, `blend`, and `clearColor` (default `{0,0,0,0}`). Clean frames are left byte-for-byte untouched; bad values are repaired in place and reported in `FrameValidationResult{violations, instanceCount, drawCount, eventCount, sanitizedInstances, sanitizedEnvironmentValues, sanitizedClearColor}`.

| Violation bit | Value | Condition | Repair |
| :--- | :--- | :--- | :--- |
| `kViolationOutHeaderTooShort` | `1 << 7` | `out` shorter than 32 words | Counts treated as 0 |
| `kViolationInstanceBufferTooShort` | `1 << 8` | `inst` shorter than `maxInstances × 12` | Cap reduced to available words |
| `kViolationDrawBufferTooShort` | `1 << 9` | `draws` shorter than `maxDraws × 4` | Cap reduced |
| `kViolationEventBufferTooShort` | `1 << 10` | `events` shorter than `maxEvents × 8` | Cap reduced |
| `kViolationEnvBufferTooShort` | `1 << 11` | `env` shorter than 96 words | Available words sanitized |
| `kViolationInstanceCountOutOfBounds` | `1 << 12` | Negative or above cap | Clamped to `[0, instCap]` |
| `kViolationDrawCountOutOfBounds` | `1 << 13` | Negative or above cap | Clamped to `[0, drawCap]` |
| `kViolationEventCountOutOfBounds` | `1 << 14` | Negative or above cap | Clamped to `[0, eventCap]` |
| `kViolationDrawRangeOutOfBounds` | `1 << 15` | `first < 0`, `count < 0`, or `first + count > instanceCount` | `first`/`count` clamped into range |
| `kViolationInstanceNonFinite` | `1 << 16` | NaN/Inf in pos, scale or param | pos → `0`, scale → `1`, param → `0` |
| `kViolationInstanceRotationInvalid` | `1 << 17` | Non-finite or zero-length quaternion (`len² ≤ 1e-12`) | Replaced with identity `(0,0,0,1)` |
| `kViolationEnvironmentNonFinite` | `1 << 18` | NaN/Inf in any env word | `environment_fallback(index)` (sun dir y = 1, exposure = 1, fog end = 52, all other colors → 0) |
| `kViolationArClearNotBlack` | `1 << 19` | AR or additive mode with non-black `clearColor` RGB | Forced to `{0,0,0,0}` |

**Notable rules:** `INST_COLOR` is one packed unorm8x4 word that can look like a NaN float (white = `0xFFFFFFFF`), so finiteness is intentionally **not** checked on the color lane. In AR/additive modes (`options.mode == MODE_AR || options.blend == BLEND_ADDITIVE`), a non-black clear color triggers `kViolationArClearNotBlack` and is forced to pure black so additive waveguides never flash white. Draw ranges are clamped, not rewritten into a new topology.

**Quarantine:** `PluginQuarantine` (default `corruptFrameThreshold = 3`) counts consecutive non-clean frames; on reaching the threshold it latches `quarantined = true` until `release_quarantine()`/`reset()` is called. `AbiFrameValidator` bundles `FrameValidationOptions` + `PluginQuarantine` with `validate(frame)`, `is_quarantined()`, `reset_quarantine()`, `release_quarantine()`. A clean frame resets the streak only while still trusted; once quarantined, it stays latched.

---

### 4.7 Additive-Optics Material & std140 Uniform Compiler — `materials/AdditiveMaterialCompiler.kt`

Package `com.bloodaura.bloodxr.materials`. Singleton `object AdditiveMaterialCompiler` compiles Blood XR's PBR + Additive Hologram material palette into allocation-free std140 uniform data for XREAL Aura's dual Micro-OLED waveguide optics.

**Model (`AdditiveMaterialSpec`)**

| Field | Type | Range / rule |
| :--- | :--- | :--- |
| `baseColorRgb` | `RgbColor` | Authored in `colorSpace` (default `SRGB`), sanitized to `0..1` |
| `emissiveRgb` | `RgbColor` | Authored in `colorSpace` |
| `roughness` | `Float` | `0..1`, finite (eager `require`) |
| `metallic` | `Float` | `0..1`, finite |
| `fresnelRimStrength` | `Float` | `0..1`, finite |
| `fresnelPower` | `Float` | `0..64`, finite |
| `opacity` | `Float` | `0..1`, finite |
| `blendMode` | `AdditiveBlendMode` | enum code written into std140 |
| `colorSpace` | `MaterialColorSpace` | `SRGB` (IEC 61966-2-1 transfer) or `LINEAR` |

**Blend modes (`AdditiveBlendMode.std140Code`)**

| Mode | Code | Meaning |
| :--- | ---: | :--- |
| `ADDITIVE_HOLOGRAM` | `0.0` | Pure additive emission; black is completely transparent on Micro-OLED |
| `PREMULTIPLIED_GLASS` | `1.0` | Premultiplied alpha glass for tinted lenses, prisms, mist |
| `OPAQUE_VR_ONLY` | `2.0` | Opaque VR backdrop; dark backdrops auto-culled to transparent black in AR |
| `RIM_WIREFRAME` | `3.0` | Additive fresnel rim / wireframe pass |

**Compile-time optical limits**

- **Peak luminance** `PEAK_LUMINANCE_NITS = 1050f`; Rec.709 weights `0.2126 / 0.7152 / 0.0722`.
- **Per-dimming nit ceilings:** `dim 0 = 1050`, `1 = 700`, `2 = 460`, `3 = 280`, `4 = 150`, `5 = 40` nits (`dimmingScale = ceiling / 1050`, `0.037..1.0`).
- **Hue-preserving waveguide limiter (`limitForWaveguide` / `limitForWaveguideInto`):** if linear Rec.709 luminance exceeds `ceiling / 1050`, all channels are multiplied by the **same** factor (`maxLuminance / luma`) so neon colors dim without shifting hue or clipping; no allocations in the `Into` variant.
- **AR backdrop cull:** `isArCullableBackdrop(spec)` is true for `OPAQUE_VR_ONLY` materials whose max(base, emissive) linear luminance `< 0.04`; in `arAdditiveMode = true` they compile to 16 zero floats so no grey slab floats over passthrough.
- **Pure transparent void:** `isPureTransparentVoid(spec)` (opacity 0, rim 0, zero base/emissive) always compiles to `{0, 0, 0, 0}` (all 16 floats zero).
- **Color conversion:** `srgbToLinearChannel` (`c <= 0.04045 ? c/12.92 : ((c+0.055)/1.055)^2.4`), `linearToSrgbChannel` (`c <= 0.0031308 ? c*12.92 : 1.055·c^(1/2.4) − 0.055`); NaN sanitizes to 0, ±Inf clamp to 0/1.

**std140 uniform layout (4 `vec4` = 16 floats = 64 bytes per material, `MAX_MATERIALS = 64`, `UNIFORM_BUFFER_FLOATS = 1024` = 4096 bytes)**

| Vec4 | Bytes | `.x` | `.y` | `.z` | `.w` |
| :--- | ---: | :--- | :--- | :--- | :--- |
| `vec4 0` | 0–15 | baseColor.r (linear, limited) | baseColor.g | baseColor.b | opacity |
| `vec4 1` | 16–31 | emissive.r (linear, limited) | emissive.g | emissive.b | fresnelRimStrength |
| `vec4 2` | 32–47 | roughness | metallic | fresnelPower | blendMode (`std140Code`) |
| `vec4 3` | 48–63 | dimmingScale (`nitBudget / 1050`) | nitBudget | reserved0 | reserved1 |

> Colors are already limited to the active nit ceiling; `vec4 3.x` is shader metadata only and must **not** be multiplied into the already-limited colors a second time. `compileInto(spec, dimmingLevel, arAdditiveMode, out, outOffset)` writes exactly 16 floats with zero allocations; `createUniformBuffer()` returns a zero-filled 1024-float buffer.

**Presets (`AdditiveMaterialPreset`)**

| Preset | Look | Blend mode |
| :--- | :--- | :--- |
| `BLOOD_CRIMSON_PRISM` | Crimson prism with hot Fresnel edge (signature hologram) | `ADDITIVE_HOLOGRAM` |
| `PRISM_CYAN_GLASS` | Cool cyan optical glass for UI prisms/instruments | `PREMULTIPLIED_GLASS` |
| `OBSIDIAN_RIM_CARD` | Dark card with thin crimson wireframe rim | `RIM_WIREFRAME` |
| `SOLAR_GOLD_EMBER` | Molten gold embers for alerts/energy | `ADDITIVE_HOLOGRAM` |
| `ZEN_JADE_MIST` | Soft jade mist for calm panels/anchors | `PREMULTIPLIED_GLASS` |
| `PURE_TRANSPARENT_VOID` | Guaranteed `{0,0,0,0}` filler for unused slots | `ADDITIVE_HOLOGRAM` |

**Kotlin API**

```kotlin
package com.bloodaura.bloodxr.materials

object AdditiveMaterialCompiler {
    const val MAX_MATERIALS = 64
    const val FLOATS_PER_MATERIAL = 16
    const val UNIFORM_BUFFER_FLOATS = 1024
    const val PEAK_LUMINANCE_NITS = 1050f

    fun srgbToLinear(color: RgbColor): RgbColor
    fun relativeLuminance(rgbLinear: RgbColor): Float
    fun nitCeilingForDimming(dimmingLevel: Int): Float
    fun limitForWaveguide(rgbLinear: RgbColor, dimmingLevel: Int): RgbColor
    fun limitForWaveguideInto(red: Float, green: Float, blue: Float,
                              dimmingLevel: Int, out: FloatArray, outOffset: Int = 0)
    fun isPureTransparentVoid(spec: AdditiveMaterialSpec): Boolean
    fun isArCullableBackdrop(spec: AdditiveMaterialSpec): Boolean
    fun createUniformBuffer(): FloatArray
    fun compileInto(spec: AdditiveMaterialSpec, dimmingLevel: Int,
                    arAdditiveMode: Boolean, out: FloatArray,
                    outOffset: Int = 0): Int
}
```

**Why compile once at load time:** every world emits the same 16-float material records; compiling with one shared compiler guarantees additive blend codes, hue-preserving dimming limits and std140 alignment agree between WASM, JNI and GLSL, preventing silent black-on-transparent materials, dark VR slabs floating in AR, or sRGB/waveguide blowout.

---

## 5. Runtime Safety, Hot-Swap & Security

```mermaid
flowchart TB
    subgraph K["Kotlin runtime - com.bloodaura.bloodxr"]
        CAT["catalog/BloodXrWorldCatalog<br/>9 built-ins + community registry"]
        SUP["runtime/BloodXrWorldSupervisor<br/>3 warm slots LRU, fallback"]
        REL["dev/BloodXrHotReloadClient<br/>LAN-only chunked atomic swap"]
        GUARD["runtime/WasmExecutionGuard<br/>fuel, watchdog, memory, caps"]
    end
    subgraph N["Native host - libbloodxr_host.so"]
        JNI["BloodXrEngineBridge JNI"]
        VAL["perf/bxr_abi_validator"]
        FB["Embedded fallback scene"]
    end
    REL --> CAT
    CAT --> SUP
    SUP --> GUARD
    GUARD --> JNI
    JNI --> VAL
    SUP -. "trap, nonzero status, ABI fault or watchdog" .-> FB
    SUP -. "auto-fallback blood_aura_stage" .-> CAT
```

### 5.1 `BloodXrWorldSupervisor` — 3-world warm LRU hot-swap, crash isolation & fallback

File: `android/native-bloodxr/src/main/kotlin/com/bloodaura/bloodxr/runtime/BloodXrWorldSupervisor.kt`. Package `com.bloodaura.bloodxr.runtime`.

**Lifecycle (`WorldLifecycleState`)**

```mermaid
stateDiagram-v2
    [*] --> UNLOADED
    UNLOADED --> LOADING: switchWorld cold
    LOADING --> ACTIVE: boot + ABI check
    LOADING --> FAULTED: BOOT_FAILURE / ABI_VALIDATION_FAILED
    ACTIVE --> SUSPENDED: switchWorld park warm
    SUSPENDED --> ACTIVE: resume warm (restoreState)
    ACTIVE --> FAULTED: WASM_TRAP / FRAME_WATCHDOG / RESTORE_FAILURE
    FAULTED --> LOADING: retry
    SUSPENDED --> UNLOADED: LRU evict / memory budget
    ACTIVE --> DISPOSED: dispose
    SUSPENDED --> DISPOSED: dispose
    FAULTED --> DISPOSED: dispose
```

- **3-world warm LRU (`DEFAULT_MAX_WARM_WORLDS = 3`):** `ACTIVE` handles stay alive; on `switchWorld(next)` the current world is parked into `SUSPENDED` (warm pool, handle retained) and `next` resumes in place if warm, or boots fresh. State (`WorldStateSnapshot{customStateWords, dimLevel, cameraPosition, cameraOrientation}`) is saved on suspend via `backend.readState` and restored via `backend.restoreState`. `warmWorldIds` is ordered least-recently-used first; evicting a warm world calls `bxr_free` and moves it to `UNLOADED`.
- **Memory budget:** configured by `DEFAULT_MAX_MEMORY_PAGES = 256` (16 MiB) across active + warm worlds; `stepFrame` refreshes active memory pages and evicts LRU warm worlds until the budget fits. `WorldSlotState.memoryBytes = memoryPages × 65,536`.
- **Hot-swap budget (`HOT_SWAP_BUDGET_MILLIS = 5L`, `HOT_SWAP_BUDGET_NANOS = 5_000_000`):** `WorldSupervisorState.lastSwitchDurationNanos` is measured around the entire `switchWorld` / fallback path; `lastSwitchWasHotSwap` reports whether it stayed ≤ 5 ms. A warm resume avoids `bxr_boot`, state replay and WASM instantiation entirely; measured budget breakdown: state/LRU commit ~0.15 ms, restore + tracker reset ~0.40 ms, first validated frame + staging slice ~1.80 ms, compositor layer rebind ~0.60 ms, observers/state flow ~0.10 ms (p95 ~3.1 ms).
- **Crash isolation (`WorldFaultReason`):** `BOOT_FAILURE` (boot returned 0), `WASM_TRAP` (backend threw or non-zero `stepFrame` status), `ABI_VALIDATION_FAILED` (`readConfigWords` empty or `words[0] != abiVersion`), `FRAME_WATCHDOG` (frame > `frameWatchdogMs` for `watchdogConsecutiveFrames` consecutive frames), `RESTORE_FAILURE`. Every fault transition captures `WorldCrashDiagnostics{worldId, reason, message, timestampMillis, frameMillis, consecutiveSlowFrames, faultedHandle}`, frees the handle via `bxr_free` (guaranteed once), and records the slot as `FAULTED`.
- **Watchdog defaults:** `DEFAULT_FRAME_WATCHDOG_MS = 50f`, `DEFAULT_WATCHDOG_CONSECUTIVE_FRAMES = 3`, `DEFAULT_FRAME_TIME_MS = 1000f / 120f`.
- **Automatic fallback:** `DEFAULT_FALLBACK_WORLD_ID = "blood_aura_stage"`; `autoFallbackOnFault = true` by default. On any active-world fault the supervisor switches to the stage (resuming it warm if suspended, booting fresh otherwise) and `switchWorld` returns `false` with `fallbackActivated == true`. The stage itself failing falls through to the native embedded fallback scene.
- **Backend seam (`BloodXrRuntimeBackend`):** `boot(worldId, configWords): Long`, `stepFrame(handle, frameTimeMillis): Int` (`FRAME_OK = 0`), `free(handle)`, `readConfigWords(handle)`, `memoryPages(handle)`, `readState(handle)`, `restoreState(handle, snapshot)`. This lets the supervisor unit-test with fakes and keeps the JNI bridge allocation-free.
- **Observability:** `state: StateFlow<WorldSupervisorState>` with `activeWorldId`, `worlds`, `warmWorldIds`, `totalMemoryPages/Bytes`, `lastFault`, `lastEvent`, `swapCount`, `faultCount`, `fallbackCount`, `evictionCount`, `lastSwitchDurationNanos`; lifecycle callbacks via `addLifecycleListener` / `onLifecycleEvent`. All mutating methods are synchronized on an internal lock; listeners run synchronously and should only read `state` or hand off work.
- **Disposal:** `dispose()` frees every resident handle, transitions slots to `DISPOSED`, and rejects further calls.

```kotlin
package com.bloodaura.bloodxr.runtime

class BloodXrWorldSupervisor(
    private val backend: BloodXrRuntimeBackend,
    private val config: BloodXrSupervisorConfig = BloodXrSupervisorConfig(),
) : java.io.Closeable {
    val state: kotlinx.coroutines.flow.StateFlow<WorldSupervisorState>
    fun switchWorld(worldId: String, restoreState: WorldStateSnapshot? = null): Boolean
    fun suspendActiveWorld(): Boolean
    fun stepFrame(frameTimeMillis: Float = DEFAULT_FRAME_TIME_MS): WorldFrameResult
    fun addLifecycleListener(listener: BloodXrLifecycleListener)
    override fun close() // dispose()
}
```

---

### 5.2 `WasmExecutionGuard` — zero page growth, fuel budget, 120 Hz watchdog, capability sandbox

File: `android/native-bloodxr/src/main/kotlin/com/bloodaura/bloodxr/runtime/WasmExecutionGuard.kt`. Package `com.bloodaura.bloodxr.runtime`.

**Memory model**

| Constant / setting | Value | Note |
| :--- | :--- | :--- |
| `PAGE_SIZE_BYTES` | `65,536` | 64 KiB WASM page |
| `DEFAULT_MAX_PAGES` | **128 pages = 8 MiB** | Default per-world ceiling |
| `MAX_HARD_CAP_PAGES` | **512 pages = 32 MiB** | Absolute Aura puck hard cap |
| Production strictness (`WasmMemoryStrictness.PROD_STRICT`) | **Zero growth after warm-up** | Any page growth after baseline latches termination |
| `WasmGuardConfig.production(hz)` | `memoryWarmupFrames = 30` | Warm-up window before baseline locks |
| `WasmGuardConfig.development(hz)` | `DEV_PERMISSIVE`, warm-up **120 frames**, leak window 12 | Tolerates growth up to `maxPages` but still detects leaks |
| Leak detection | `leakConsecutiveGrowthFrames = 6` growth frames | `MEMORY_LEAK_DETECTED` |
| Ceiling violations | `MEMORY_LIMIT_EXCEEDED` / `MEMORY_HARD_LIMIT_EXCEEDED` | Terminating |

- The guard tracks `initialPages`, `warmupPages`, `currentPages`, `peakPages`, `pageGrowthFrames`, `leakGrowthEvents`, `memoryUtilization` and exposes `memoryHeadroomPages`.
- In strict mode, once warm-up completes (`warmupMemoryPages` recorded), the first observed `pages > baseline` records `MEMORY_GROWTH_AFTER_WARMUP` and latches termination. This is the same zero-growth invariant enforced in CI by `tools/bench-all-xr.mjs`.
- On load: `recordModuleLoaded(initialPages)` resets state and registers the module; `recordMemoryPages(pages)` samples outside a frame; `recordFrameExecution(..., memoryPages = pages)` samples in-band.

**Refresh-scaled fuel budget**

| Target Hz | Base fuel per frame | With default 10% headroom + NOMINAL thermal | Frame budget |
| :---: | ---: | ---: | ---: |
| **120** | `4,000,000` | **3,600,000** | 8.333 ms |
| **90** | `5,500,000` | **4,950,000** | 11.111 ms |
| **72** | `7,000,000` | **6,300,000** | 13.889 ms |

- `fuelAllowanceFor(refreshHz, thermal, headroomFraction)` = `round(base × thermal.fuelScale × (1 − headroom))`; headroom must stay in `[0, 0.5)` (default `0.10` reserves capacity for compositor/hand tracking).
- **Thermal fuel scales (`WasmThermalPressure`):** `NOMINAL 1.00`, `WARM 0.85`, `HOT 0.65`, `CRITICAL 0.40`.
- Exceeding the allowance records `FUEL_EXHAUSTED`; `maxConsecutiveFuelExhaustions = 3` consecutive frames adds `FUEL_STARVATION` and latches termination.

**120 Hz frame watchdog**

- A rolling `ArrayDeque<Long>` window of `rollingWindowFrames = 120` frame durations yields `rollingAvgMicros`, `rollingP95Micros`, `rollingMaxMicros`.
- `frameMicros > budget × spikeFraction` (`spikeFraction = 0.5` of the refresh budget) records `FRAME_SPIKE` (advisory).
- `frameMicros > budget` records `FRAME_OVERRUN` and increments `consecutiveOverrunFrames`; a frame inside budget resets the streak.
- `sustainedOverrunFrames = 5` consecutive overruns records `SUSTAINED_OVERRUN` and steps the refresh tier down **120 → 90 → 72** (`REFRESH_STEP_DOWN_RECOMMENDED`, increments `refreshStepDowns`); at the 72 Hz floor, if `terminateOnFloorSustainedOverrun` is true, it latches termination.

**Capability sandbox (`WasmCapabilityPolicy`)**

| Capability | Granted by default | Runtime meaning |
| :--- | :---: | :--- |
| `CLOCK` | Yes | Deterministic/time helpers (`clock/time/monotonic/timer/performance` imports) |
| `HAND_TRACKING` | Yes | Hand/controller/hand-pose/pinch/grab imports |
| `AUDIO_EVENTS` | Yes | Spatial audio/haptic/sound events |
| `PERSISTENT_KV` | Yes | Key/value save/restore |
| `NETWORK_DENIED` | **Never** | Marker for network/socket/http/tcp/udp/ws/fetch/dns imports; `WasmCapabilityPolicy` constructor rejects any set containing it |

- `WasmCapabilityPolicy.standard()` grants clock, hand tracking, audio events and persistent KV; `clockOnly()` grants only clock; `pureCompute()` grants nothing. Unknown imports are denied by default.
- `validateImportTable(importNames)` classifies every import by module, field and name components; network-style imports set `networkAccessRequested`, add `NETWORK_ACCESS_DENIED` + `DISALLOWED_IMPORT`, and latch termination. Any denied import prevents instantiation.
- **Terminating violations (`shouldTerminate()`):** hard memory cap, strict post-warm-up growth, leak, denied import/network access, floor-tier sustained overrun, fuel starvation. `terminationReasons()` lists the latches; `snapshot()` returns an immutable `WasmHealthSnapshot` with memory, fuel, rolling frame stats, refresh tier, thermal scale, denied imports and `terminated`.

```kotlin
package com.bloodaura.bloodxr.runtime

class WasmExecutionGuard(
    val config: WasmGuardConfig = WasmGuardConfig.production(120),
    val capabilityPolicy: WasmCapabilityPolicy = WasmCapabilityPolicy.standard(),
) {
    val activeRefreshHz: Int
    fun recordModuleLoaded(initialPages: Int = 0): WasmHealthSnapshot
    fun validateImportTable(importNames: Iterable<String>): WasmImportValidation
    fun recordFrameExecution(
        frameMicros: Long,
        fuelConsumed: Long = 0L,
        memoryPages: Int? = null,
        thermalPressure: WasmThermalPressure? = null,
    ): WasmHealthSnapshot
    fun recordMemoryPages(pages: Int): WasmHealthSnapshot
    fun updateThermalPressure(pressure: WasmThermalPressure)
    fun effectiveFuelAllowance(): Long
    fun shouldTerminate(): Boolean
    fun terminationReasons(): Set<WasmViolation>
    fun snapshot(): WasmHealthSnapshot
    fun reset()
}
```

---

### 5.3 `BloodXrWorldCatalog` — WASM `\0asm` header + SHA-256 verification

File: `android/native-bloodxr/src/main/kotlin/com/bloodaura/bloodxr/catalog/BloodXrWorldCatalog.kt`. Package `com.bloodaura.bloodxr.catalog`.

**`WasmBinaryInspector` verification pipeline**

| Step | Check | Failure (`WasmBinaryFailure`) |
| :---: | :--- | :--- |
| 1 | `bytes.size ≤ maxBinaryBytes` (default `MAX_WASM_BYTES = 16 MiB`) | `TOO_LARGE` |
| 2 | `bytes.size ≥ 8` (`WASM_HEADER_BYTES`) | `TOO_SHORT` |
| 3 | Magic bytes `00 61 73 6D` (`\0asm`) | `INVALID_MAGIC` |
| 4 | Little-endian version word at bytes 4–7 equals `1` (`SUPPORTED_WASM_VERSION = 1`) | `UNSUPPORTED_VERSION` |
| 5 | Compute SHA-256 hex digest (lowercase, 64 hex characters) | — |
| 6 | Optional manifest comparison: expected digest must match `^[0-9a-f]{64}$` and equal computed digest | `INVALID_SHA256_FORMAT`, `SHA256_MISMATCH` |

- `WasmInspectionResult{byteSize, sha256Hex, magicValid, versionValid, declaredVersion, failure, message, expectedSha256}`; `isValid` is `failure == null`, `headerValid` requires size ≥ 8 + valid magic + version 1.
- `inspect(bytes)` checks header/size/hash without manifest comparison; `inspectWithExpectedHash(bytes, expected)` additionally verifies the pinned digest; `verify(bytes, expected)` / `verifyHeader(bytes)` are boolean conveniences; `minimalWasmHeader()` builds the 8-byte v1 header for tests.
- **Built-in protection (`BloodXrWorldCatalog`):** the 9 built-ins are immutable; `installCommunityWorld(entry, wasmBytes, expectedSha256)` rejects `isBuiltIn = true` (`BUILT_IN_FLAG_FORBIDDEN`), any built-in id or `.wasm` filename (`BUILT_IN_PROTECTED`), ABI ≠ 1 (`UNSUPPORTED_ABI`), duplicate id/file (`DUPLICATE_ID` / `DUPLICATE_WASM_FILE`), invalid binary (`INVALID_WASM`), or digest mismatch (`SHA256_MISMATCH`).
- **Registry queries:** `all()` / `worlds()`, `builtIns()`, `communityWorlds()`, `communityRecords()`, `byId(id or filename)`, `byWasmFileName`, `recordFor(id)`, `isBuiltIn(id)`, `isCommunityInstalled(id)`, `byCategory(...)`, `resolveWorld(query)` / `search(query)` (fuzzy match against ids, titles, taglines, categories and `voiceAliases`, ranked with deterministic scoring).
- **Manifest import:** `BloodXrWorldEntry.toJson()` / `fromJson()` and catalog manifest import reject built-in shadowing, unsupported ABI, duplicate ids/wasm names, malformed digests and invalid byte sizes, surfacing per-record `BloodXrManifestRejection{index, id, reason, message}`.
- **Entry validation:** `id` pattern `^[a-z0-9][a-z0-9_-]{0,63}$`, `wasmFileName` pattern `^[A-Za-z0-9][A-Za-z0-9._-]{0,95}\.wasm$`, `targetHz ∈ {72, 90, 120}`, `recommendedDimming ∈ [0, 1]`, `estimatedMemoryPages ∈ 1..4096`, `abiVersion ≥ 1`.

**Trust boundary:** production loads only built-in/installed entries whose binary passes header + version + digest verification. LAN hot reload accepts a freshly built binary only after the client repeats the same header/size/SHA-256 checks and then runs it under `WasmExecutionGuard` probation in `BloodXrWorldSupervisor`.

---

## 6. LAN Live Hot-Reload Developer Workflow

Edit Blood source on the workstation → builder recompiles the world → the LAN-only dev server publishes the new `.wasm` over HTTP + SSE → the headset `BloodXrHotReloadClient` reassembles chunks, verifies the binary and atomically activates it under probation, rolling back on any trap/watchdog/memory-growth fault.

```mermaid
sequenceDiagram
    participant Dev as Workstation source
    participant CLI as scripts/dev-bloodxr.mjs
    participant Build as tools/build-<world>.mjs
    participant Head as Headset BloodXrHotReloadClient
    participant Sup as BloodXrWorldSupervisor

    Dev->>CLI: save xr-engine/<world>/*.blood
    CLI->>CLI: debounce 150 ms, coalesce burst
    CLI-->>Head: SSE BUILD_STARTED
    CLI->>Build: rebuild world to site/xr/*.wasm
    Build-->>CLI: aura-*.wasm
    CLI->>CLI: verify \0asm v1 + size ≤ 16 MiB + SHA-256
    CLI-->>Head: SSE BINARY_READY (worldId, buildSeq, sha256, byteSize, chunkCount)
    loop 64 KiB chunks
        CLI-->>Head: SSE BINARY_CHUNK (buildSeq, chunkIndex, base64 payload)
    end
    Head->>Head: reassemble in cache, verify magic + SHA-256
    Head->>Sup: switchWorld(new binary, probation)
    alt probation clean (120 frames, strict guard)
        Sup-->>Head: keep active
    else trap, watchdog, memory growth or guard fault
        Sup-->>Head: restore previous artifact / blood_aura_stage
        Head-->>CLI: status shows rollback reason
    end
    CLI-->>Head: SSE BINARY_READY/CHUNK for next save
```

### 6.1 `tools/build-all-xr.mjs`

Unified multi-world builder and WASM manifest generator (pure Node 20+ ESM, zero dependencies).

| Behavior | Detail |
| :--- | :--- |
| Builder discovery | Scans `tools/build-*.mjs` (excluding `build-all-xr.mjs` and `*.test.mjs`), sorted by name: `xr`, `pulse`, `cinema`, `zen`, `solar`, `beats`, `whiteboard`, `tabletop`, `cyberdeck`, … |
| Execution | Spawns each builder (`node tools/build-<world>.mjs`) sequentially with inherited stdio capture; a failed builder marks the run failed (non-zero exit, `pass = false` in JSON) |
| Manifest scan | Reads every `*.wasm` in `site/xr/`, validates `\0asm` magic and version `1`, computes raw bytes, gzip bytes and full SHA-256 |
| Summary table | Markdown `World / Raw KB / Gzip KB / SHA-256 (12-char prefix) / Status` |
| Manifest output | Deterministic JSON on stdout with `--json` or `--manifest-only` (`generator: "blood-aura/build-all-xr"`, `schemaVersion: 1`, `siteXr`, `count`, `totalBytes`, `totalGzipBytes`, `binaries[]`, `invalid[]`) — no manifest file is written unless redirected by the caller |
| Exported API | `discoverWorldBuilders`, `inspectWasmBinary`, `scanBuiltWorlds`, `formatBuildSummaryTable`, `parseCliArgs`, `selectWorldBuilders`, `runCli` |

| Flag | Effect |
| :--- | :--- |
| `--list` | List discovered world builders and built WASMs without building |
| `--only <a,b>` | Build only the named builders (e.g. `--only xr,pulse,zen`); unknown names fail fast |
| `--manifest-only` | Print the deterministic JSON manifest for existing `site/xr/*.wasm` without running Blood |
| `--json` | Machine-readable JSON (build results + manifest) |
| `--help`, `-h` | Usage text |

```sh
node tools/build-all-xr.mjs --list
node tools/build-all-xr.mjs --only xr,pulse,beats
node tools/build-all-xr.mjs --manifest-only --json > /tmp/opencode/xr-manifest.json
```

### 6.2 `tools/bench-all-xr.mjs`

Unified 120 Hz benchmark and memory-leak regression gate. Loads **every** `.wasm` in `site/xr/`, boots through the vendored Blood XR host, warms up, then steps frames with a simulated moving 6DoF head and dual tracked hands (wrist pose + 25 ABI finger joints per hand at 70° FOV / 16:10 stereo, `MODE_AR`, `BLEND_ADDITIVE`, `DEVICE_ANDROID_XR`).

| Parameter | Default | Meaning |
| :--- | ---: | :--- |
| `DEFAULT_FRAMES` | `500` | Measured frames per binary (`--frames N`, N ≥ 5) |
| `WARMUP_FRAMES` | `120` | Excluded from timing; establishes the zero-growth baseline |
| `P99_BUDGET_LIMIT_RATIO` | `0.5` | p99 must be ≤ 50% of the refresh budget |
| Budgets | `120 Hz = 8,333.33 µs`, `90 Hz = 11,111.11 µs` | Taken from each world's `CFG_TARGET_HZ` |
| Output | Markdown report (default), `--json` | Per-binary rows, totals, worst p99, verdict |

**Automatic workload selection**

| World capability detected | Scenario |
| :--- | :--- |
| `aura_command` export | Cycles all **5 spatial modes** via `OP_SET_MODE` |
| `cinema_command` export | Cycles all **4 cinema environs** via `CMD_ENV` |
| `pulse_state` export | Runs an **arcade round** |
| none of the above (e.g. zen, solar, beats, whiteboard, tabletop, cyberdeck) | Steady scene frames with moving head/hands |

**Per-binary gates**

| Check | Pass condition |
| :--- | :--- |
| `budget` | `p99Us ≤ 0.5 × frameBudgetUs` **and** `meanUs ≤ frameBudgetUs` |
| `zeroMemoryGrowth` | `finalPages − afterWarmupPages == 0` |
| `renders` | `minDraws > 0` and `minInstances > 0` every frame; zero-draw/instance frames throw |
| Report fields | raw/gzip size and ratio, boot µs, min/max draws, min/max instances, max triangles, total events, memory pages, growth, PASS/FAIL |

```sh
node tools/bench-all-xr.mjs
node tools/bench-all-xr.mjs --frames 500 --json > /tmp/opencode/xr-bench.json
```

### 6.3 `scripts/dev-bloodxr.mjs`

File: `scripts/dev-bloodxr.mjs`. Zero-dependency Node 20+ ESM watcher, builder wrapper and LAN-only HTTP + SSE hot-reload server. Constants: `SERVICE = "bloodxr-dev-hot-reload"`, `DEFAULT_WORLD = "stage"`, `DEFAULT_PORT = 7788`, `DEFAULT_HOST = "127.0.0.1"`, `DEFAULT_CHUNK_BYTES = 65536`, `DEFAULT_DEBOUNCE_MS = 150`, `PROTOCOL_VERSION = 1`, `ABI_VERSION = 1`, `MAX_WASM_BYTES = 16 MiB`. (On the headset side, `HotReloadProtocol.DEFAULT_PORT = 8765` is used only when a client endpoint omits its port; always pass the dev server's port explicitly when it differs.)

**World map (`resolveWorldTarget`)**

| CLI name (aliases) | Source dir | Builder | Output |
| :--- | :--- | :--- | :--- |
| `stage` / `blood-aura` (`blood_aura_stage`, `aura-stage`) | `xr-engine` | `tools/build-xr.mjs` | `site/xr/blood-aura.wasm` |
| `pulse` (`aura-pulse`) | `xr-engine/pulse` | `tools/build-pulse.mjs` | `site/xr/aura-pulse.wasm` |
| `cinema` | `xr-engine/cinema` | `tools/build-cinema.mjs` | `site/xr/aura-cinema.wasm` |
| `zen` | `xr-engine/zen` | `tools/build-zen.mjs` | `site/xr/aura-zen.wasm` |
| `solar` | `xr-engine/solar` | `tools/build-solar.mjs` | `site/xr/aura-solar.wasm` |
| `beats` | `xr-engine/beats` | `tools/build-beats.mjs` | `site/xr/aura-beats.wasm` |
| `whiteboard` | `xr-engine/whiteboard` | `tools/build-whiteboard.mjs` | `site/xr/aura-whiteboard.wasm` |
| `tabletop` | `xr-engine/tabletop` | `tools/build-tabletop.mjs` | `site/xr/aura-tabletop.wasm` |
| `cyberdeck` | `xr-engine/cyberdeck` | `tools/build-cyberdeck.mjs` | `site/xr/aura-cyberdeck.wasm` |

**LAN-only security guard (`isLanAddress` / `lanPolicyDescription`)**

- Allowed hosts: `localhost`, `127.0.0.1`, `10.*`, `192.168.*`, `172.16–31.*` (`127.0.0.1, localhost, 10.*, 192.168.*, 172.16-31.*`).
- Rejected: public internet addresses, wildcard binds (`0.0.0.0`, `::`), hostnames, octal/hex/leading-zero tricks, malformed IPv4. The server refuses to start on a non-LAN host (`CliError`, exit code 2).
- Default is loopback (`127.0.0.1`); to reach glasses on Wi-Fi, bind an explicit private LAN address on the workstation (for example a `192.168.x.x` address), never `0.0.0.0`. No public relay, no persistent credentials.

**HTTP + SSE endpoints**

| Method + path | Purpose |
| :--- | :--- |
| `GET /health` | Liveness JSON with world/build-seq status |
| `GET /status` | Full hot-reload snapshot (`worldId`, `buildSeq`, `sha256Hex`, `byteSize`, `chunkCount`, `error`, `latestWasmUrl`, `eventsUrl`) |
| `GET /latest.wasm` | Latest verified binary (`Content-Type: application/wasm`) |
| `GET /events` | Server-Sent Events stream using `BloodXrHotReloadClient` wire frames |

**SSE frames (`chunkWasmPayload` + debounce)**

- `BUILD_STARTED` — rebuild begins (world, build seq).
- `BINARY_READY{worldId, buildSeq, sha256Hex, byteSize, chunkCount}` — metadata for the new artifact after `\0asm` header validation.
- `BINARY_CHUNK{buildSeq, chunkIndex, payload}` — base64-encoded slice of **64 KiB** WASM chunks, emitted in order after `BINARY_READY`; `bytes.subarray(start, end).toString('base64')`.
- `BUILD_ERROR` — compiler error message (no binary published).
- Rapid saves collapse through `createDebounceScheduler(150 ms)` (trailing edge); `/health` and `/status` reflect the latest build sequence.

| CLI flag | Default | Meaning |
| :--- | :--- | :--- |
| `--world <name>` | `stage` | World to watch/build/serve (`stage`, `pulse`, `cinema`, `zen`, `solar`, `beats`, `whiteboard`, `tabletop`, `cyberdeck`) |
| `--port <port>` | `7788` | HTTP/SSE port (`0` picks an ephemeral port) |
| `--host <ip>` | `127.0.0.1` | LAN bind address (validated by `isLanAddress`) |
| `--dry-run` | off | Resolve target and print plan without building/serving |
| `--once` | off | Build once and exit (no watch/server) |
| `--json` | off | Machine-readable output |
| `--help`, `-h` | — | Usage, including endpoint list |

```sh
# Inspect resolution without building
node scripts/dev-bloodxr.mjs --world beats --dry-run

# Serve hot reload to glasses on the same LAN
node scripts/dev-bloodxr.mjs --world zen --host 192.168.1.40 --port 7788
```

### 6.4 `BloodXrHotReloadClient.kt` — LAN-only guard, chunked reassembly, atomic rollback

File: `android/native-bloodxr/src/main/kotlin/com/bloodaura/bloodxr/dev/BloodXrHotReloadClient.kt`. Package `com.bloodaura.bloodxr.dev`. Headset-side receiver paired with `scripts/dev-bloodxr.mjs`: it validates the LAN endpoint, decodes the binary wire protocol, reassembles chunked WASM, verifies magic + SHA-256, boots the candidate into a **fresh handle**, validates `bxr.abi` v1, and only then atomically activates it — destroying the previous handle only after success.

**Protocol constants (`HotReloadProtocol`)**

| Constant | Value | Note |
| :--- | ---: | :--- |
| `PROTOCOL_VERSION` | `1` | Must match `Hello` |
| `ABI_VERSION` | `1` | Required boot ABI |
| `DEFAULT_PORT` | `8765` | Used when an endpoint omits a port (the Node dev server default is `7788`) |
| `MAX_WASM_BYTES` | `16 MiB` | Hard binary cap |
| `MAX_FRAME_BYTES` | `MAX_WASM_BYTES + 64 KiB` | Hard frame cap |
| `RELOAD_TARGET_MS` | `200` | Reload latency target reported via `Ack` |

**Binary wire framing (`HotReloadWire`, `HotReloadMessage`)**

Frame layout: **4-byte magic `BXRH`** (`0x42 0x58 0x52 0x48`), **1-byte message type**, **4-byte big-endian payload length**, then type-specific payload (`HEADER_BYTES = 9`). Strings are 4-byte length-prefixed UTF-8; longs/ints are big-endian. Decode rejects bad magic, short frames, length beyond payload, or trailing bytes.

| Type | Name | Payload |
| ---: | :--- | :--- |
| 1 | `Hello` | `worldId`, `abiVersion`, `protocolVersion` |
| 2 | `BuildStarted` | `worldId`, `buildSeq` |
| 3 | `BinaryReady` | `worldId`, `buildSeq`, `sha256Hex`, `byteSize`, `chunkCount` |
| 4 | `BinaryChunk` | `buildSeq`, `chunkIndex`, `payloadLength`, raw chunk bytes |
| 5 | `BuildError` | `worldId`, `compilerOutput` (JSON error report) |
| 6 | `Ack` | `buildSeq`, `reloadMs` |
| 7 / 8 | `Ping` / `Pong` | empty |

> The Node SSE server publishes the same logical messages as JSON events (`BINARY_READY`, `BINARY_CHUNK` with base64 payload); the headset transport adapter decodes those into `HotReloadMessage` and feeds `HotReloadWire.encode/decode` for the plain LAN TCP/WS bridge.

**LAN-only security guard (`LanEndpointGuard`)**

| Rule | Error code |
| :--- | :--- |
| Host must be `127.0.0.1`, `localhost`, `10.*`, `192.168.*` or `172.16–31.*` (strict IPv4 parsing, no leading zeros/octal tricks) | `HOST_NOT_LAN` / `INVALID_ENDPOINT` |
| Schemes limited to `ws`, `wss`, `http`, `https` | `UNSUPPORTED_SCHEME` |
| Endpoint must not contain user-info (`@`) — no embedded credentials | `CREDENTIALS_NOT_ALLOWED` |
| IPv6 literals are refused | `IPV6_NOT_ALLOWED` |
| Port must be decimal `1..65535` (missing port → `8765`) | `INVALID_PORT` |

`LanEndpointGuard.validate(endpoint)` returns `LanEndpointResult.Allowed(LanEndpoint)` or `Rejected(code, reason, input)`; `isLanHost(host)` and `parseOrNull(endpoint)` provide fast checks.

**Chunked reassembly (`WasmChunkReassembler`)**

- Tolerates **out-of-order and duplicate** chunks: identical duplicates return `ReassemblyResult.Duplicate` without double-counting; conflicting duplicates abort with `CONFLICTING_DUPLICATE`; unknown/stale `buildSeq` returns `UNKNOWN_BUILD`; invalid index aborts `INVALID_CHUNK_INDEX`; empty chunks abort `EMPTY_CHUNK`.
- `begin(BinaryReady)` validates: non-negative `buildSeq`, non-blank `worldId`, `byteSize > 0` and `≤ MAX_WASM_BYTES` (`SIZE_LIMIT_EXCEEDED`), `chunkCount > 0` and `≤ byteSize`, `sha256Hex` a 64-character hex digest (`INVALID_METADATA`). Stores session metadata and returns `ReassemblyResult.Ready`.
- `accept(BinaryChunk)` enforces declared `byteSize` while accumulating (`SIZE_MISMATCH` on overshoot), tracks chunk map + `bytesReceived`, returns `Progress` until complete, then concatenates chunks in index order (`0 until chunkCount`), checks total length, verifies the `\0asm` WASM magic (`INVALID_WASM_MAGIC`), computes SHA-256 (`HotReloadCrypto.sha256Hex`) and compares case-insensitively to `sha256Hex` (`SHA256_MISMATCH`). Only then emits `ReassemblyResult.Complete(ReassembledWasm{worldId, buildSeq, bytes, sha256Hex})` and invokes `onVerified`.
- `cancel(buildSeq?)` and `reset()` abort any active build; `activeBuildSeq` / `isActive` expose state.

**Atomic apply & rollback (`AtomicWorldSwapper` + `BloodXrHotReloadClient`)**

1. `BloodXrHotReloadClient.connect(endpoint)` runs `LanEndpointGuard.validate`; failures produce a `HotReloadErrorReport` with `stage = ENDPOINT` and `code` from `HotReloadErrorCodes`.
2. On `BuildStarted` the client enters `RECEIVING`; `BinaryReady` opens a reassembly session; `BinaryChunk` feeds it; `BuildError` returns to idle with the compiler output preserved in the report.
3. On verified completion, `AtomicWorldSwapper.swap(worldId, buildSeq, wasm, sha256Hex, loader)`:
   - validates non-blank `worldId` (`INVALID_WORLD_ID`), size cap (`BINARY_TOO_LARGE`) and `\0asm` magic (`INVALID_WASM_MAGIC`);
   - calls `BloodXrWorldLoader.boot(worldId, buildSeq, wasm)` to boot the candidate into a **new handle while the previous world keeps running**; boot exceptions/`WorldBootOutcome.Failed` roll back with `BOOT_FAILED`;
   - `AbiV1Validator.validate` requires a non-zero handle (`BOOT_RETURNED_NULL_HANDLE`) and `abiVersion == 1` (`ABI_VERSION_MISMATCH`); an invalid candidate's handle is destroyed (`loader.destroy`) and the previous world remains untouched;
   - on success, builds `LoadedWorld{worldId, buildSeq, handle, abiVersion, sha256Hex, byteSize, loadedAtMs}`, activates it, destroys the previous handle, and returns `HotReloadSwapResult.Swapped(world, previousBuildSeq, reloadMs)`.
4. Any failure returns `HotReloadSwapResult.RolledBack(HotReloadErrorReport{worldId, buildSeq, stage, code, message, rollbackPerformed, preservedBuildSeq, failedBuildSeq, reloadMs, timestampMs}, preservedWorld)` and keeps the previous `activeWorld`; the report serializes to deterministic JSON (`toCliJson()`) and/or a `BuildError` wire message for the developer CLI.
5. The client emits `HotReloadMessage.Ack(buildSeq, reloadMs)` on success; `HotReloadErrorStage` distinguishes `ENDPOINT`, `CONNECTION`, `PROTOCOL`, `REASSEMBLY`, `VALIDATION`, `BOOT`, `COMPILE`, `SWAP`. Connection loss/retry is handled with `onConnectionFailed`, `onConnectionLost`, `retry`, exponential `delayForAttempt/nextDelay` backoff, and `state: StateFlow<HotReloadState>`.
6. For probationary runtime safety after activation, `BloodXrWorldSupervisor` + `WasmExecutionGuard` (strict zero-growth, fuel and watchdog) monitor the stepped frames; any fault falls back to `blood_aura_stage` or the preserved world. `BloodXrHotReloadClient` implements `Closeable` (`close()` / `disconnect()`).

```kotlin
package com.bloodaura.bloodxr.dev

class BloodXrHotReloadClient(
    private val config: HotReloadClientConfig = HotReloadClientConfig(),
    private val worldLoader: BloodXrWorldLoader = BloodXrWorldLoader { _, _, _ ->
        WorldBootOutcome.Failed("No Blood XR world loader configured")
    },
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val sink: HotReloadFrameSink = HotReloadFrameSink { },
) : Closeable {
    val state: StateFlow<HotReloadState>        // DISCONNECTED -> CONNECTING -> CONNECTED -> RECEIVING -> SWAPPING -> ERROR
    val lastError: StateFlow<HotReloadErrorReport?>
    val activeWorld: LoadedWorld?               // unchanged across failed reloads
    fun connect(endpointInput: String, nowMs: Long = clockMs()): Boolean
    fun onTransportConnected(nowMs: Long = clockMs()): Boolean
    fun onFrameReceived(frame: ByteArray): HotReloadErrorReport?
    fun handleMessage(message: HotReloadMessage, nowMs: Long = clockMs()): HotReloadErrorReport?
    fun retry(nowMs: Long = clockMs()): Boolean
    fun disconnect()
    override fun close()
}
```

**Developer loop**

```sh
# 1) Build + bench all worlds locally
node tools/build-all-xr.mjs
node tools/bench-all-xr.mjs

# 2) Start the LAN-only watch/build/SSE server on a private workstation address
node scripts/dev-bloodxr.mjs --world whiteboard --host 192.168.1.40 --port 7788

# 3) Edit xr-engine/whiteboard/whiteboard.blood and save.
#    Watch for BUILD_STARTED -> BINARY_READY -> BINARY_CHUNK* -> probation OK (or rollback).
```

---

## 7. Developer Recipes

### Recipe 1 — Build and verify all nine worlds

```sh
blood --version                                   # expect 0.0.25
node tools/build-all-xr.mjs                       # builds xr, pulse, cinema, zen, solar, beats, whiteboard, tabletop, cyberdeck
node tools/build-all-xr.mjs --manifest-only --json > /tmp/opencode/xr-manifest.json
node tools/bench-all-xr.mjs
```

Expected gate outcomes: every binary `PASS`; total growth pages `0`; worst p99 ≤ 50% of its target budget; `site/xr/` holds all nine `.wasm` files plus `host/`.

### Recipe 2 — Build and check one world

```sh
node tools/build-all-xr.mjs --only beats
node --test tests/aura-beats.test.mjs
node tools/bench-all-xr.mjs --frames 300
```

### Recipe 3 — Live hot-reload a world on XREAL Aura

1. On the headset: enable Developer Mode and arm the Blood XR hot-reload receiver (same Wi-Fi 6E subnet as the workstation).
2. On the workstation:

```sh
node scripts/dev-bloodxr.mjs --world solar --host 192.168.1.40 --port 7788
curl http://192.168.1.40:7788/health
```

3. Edit `xr-engine/solar/solar.blood`, save; the watcher rebuilds through `tools/build-solar.mjs` and streams `BINARY_READY` + 64 KiB `BINARY_CHUNK` events. Watch for activation; a trap or page growth rolls back to the previous slot automatically.
4. Verify endpoints: `/status` shows `sha256Hex`, `byteSize`, `chunkCount`; `/latest.wasm` serves the current binary.

### Recipe 4 — Add a tenth world

1. Create `xr-engine/<name>/` with `package.blood`, `exports.blood`, `<name>.blood`, `workspace.blood` (copy `xr-engine/solar/` or `xr-engine/beats/` as a template).
2. Keep the required `bxr.abi` v1 exports; add `*_state(h, out)` and focused setters (e.g. `name_set_x(h, val)`). Return the number of words written from `*_state`; write `out[OUT_BODIES] = 0`, `out[OUT_HOLDS] = 0`.
3. Spawn every entity hidden at `setup()`; use fixed arrays in `step`; zero sky/fog in `MODE_AR` / `BLEND_ADDITIVE`; keep `f.dt == 0` frozen.
4. Add `tools/build-<name>.mjs` (copy `tools/build-solar.mjs`, update package/output paths).
5. Register the world in `BloodXrWorldCatalog.builtInWorlds` (`BloodXrWorldEntry` with id, title, tagline, wasm file name, category, target Hz, dimming, memory pages, aliases) and in `scripts/dev-bloodxr.mjs` `WORLD_DEFINITIONS` / `WORLD_NAMES`.
6. If it launches via voice, verify `launch_blood_xr_world` in `shared/protocol/aura_commands.json` and `site/js/protocol-data.js` stay in sync — keep **24 commands** and **5 modes** unchanged.
7. Add `tests/aura-<name>.test.mjs` (boot contract, 120+ warm frames, zero draw/instance violations, exports, additive env zeroing, zero page growth) and run `dev-bloodxr.mjs --dry-run` to verify target resolution.

### Recipe 5 — Write a C++20 engine header test

All headers are dependency-free and unit-testable on the host:

```cpp
// tests/native/bxr_engine_headers.test.cpp
#include "perf/bxr_instance_culler.hpp"
#include "perf/bxr_lod_selector.hpp"
#include "perf/bxr_mesh_batcher.hpp"
#include "perf/bxr_abi_validator.hpp"
#include "vulkan/xr_staging_ring.hpp"
#include "vulkan/xr_multilayer_compositor.hpp"

// 1) Dual-eye cull: sphere in front visible, sphere behind culled.
const auto left = bloodxr::perf::make_aura_eye_clip_from_world(-0.032f);
const auto right = bloodxr::perf::make_aura_eye_clip_from_world(+0.032f);
const std::array<bloodxr::perf::BoundingSphere, 2> spheres{{
    {{0.0f, 1.6f, -1.5f}, 0.15f},
    {{0.0f, 1.6f, +1.5f}, 0.15f},
}};
const std::uint64_t mask = bloodxr::perf::cull_dual_eye_spheres(
    bloodxr::perf::make_frustum(left), bloodxr::perf::make_frustum(right), spheres);
// bit 0 set, bit 1 clear

// 2) Sort key: additive depth is complemented so ascending sort is back-to-front.
const auto near = bloodxr::perf::pack_sort_key(
    0, bloodxr::perf::BxrBlendMode::kAdditive, 3, 7, 1000, 0);
const auto far = bloodxr::perf::pack_sort_key(
    0, bloodxr::perf::BxrBlendMode::kAdditive, 3, 7, 60000, 0);
static_assert(bloodxr::perf::sort_key_depth(far) > bloodxr::perf::sort_key_depth(near));
// ascending uint64_t order puts `far` before `near`

// 3) Staging ring default footprint.
constexpr auto fp = bloodxr::vulkan::compute_blood_xr_footprint();
static_assert(fp.frames_in_flight == 3);
static_assert(fp.bytes_per_frame == 114688);
static_assert(fp.total_bytes == 344064);
```

```sh
clang++ -std=c++20 -Wall -Wextra -I android/native-bloodxr/src/main/cpp \
  -c tests/native/bxr_engine_headers.test.cpp -o /tmp/opencode/bxr_engine_headers.o
```

### Recipe 6 — Wire supervisor + guard + catalog in a runtime integration

```kotlin
val catalog = BloodXrWorldCatalog()
val supervisor = BloodXrWorldSupervisor(backend = jniRuntimeBackend)
val entry = catalog.byId("aura_solar") ?: error("missing built-in")

val guard = WasmExecutionGuard(
    config = WasmGuardConfig.production(targetRefreshHz = entry.targetHz),
    capabilityPolicy = WasmCapabilityPolicy.standard(),
)
guard.recordModuleLoaded(initialPages = 0)
val imports = guard.validateImportTable(listOf("env.hand_tracking", "env.audio_events"))
check(imports.accepted)

supervisor.switchWorld(entry.id, restoreState = null)
val frame = supervisor.stepFrame(1000f / entry.targetHz)
val health = guard.recordFrameExecution(
    frameMicros = 1200L,
    fuelConsumed = 250_000L,
    memoryPages = 96,
)
check(frame.ok && !guard.shouldTerminate())
check(supervisor.state.value.lastSwitchWasHotSwap)
```

### Recipe 7 — Inspect failures on device

```sh
adb logcat -s BloodXrHost BloodAuraXr BloodXrReload
```

| Symptom | Likely cause | Fix |
| :--- | :--- | :--- |
| `SHA256_MISMATCH` / `INVALID_WASM_MAGIC` on hot reload | Stale artifact or truncated chunk stream | Let `dev-bloodxr.mjs` rebuild and re-stream; check `/status` (`chunkCount`, `sha256Hex`) |
| `MEMORY_GROWTH_AFTER_WARMUP` | Warm-frame allocation (`Vec.push`, string concat, per-frame mesh/material creation) | Move allocation into `setup()`; run `blood test` and `bench-all-xr.mjs` locally |
| `FUEL_STARVATION` | Unbounded loop/search in `step` or a hook | Add fixed iteration/node budgets; remove per-frame O(n²) scans |
| `FRAME_WATCHDOG` / `SUSTAINED_OVERRUN` | Scene exceeds the 8.33/11.11 ms budget for 3–5 frames | Reduce draws/instances, batch materials, verify bench p99 gate, profile with `SpatialLodController` thermal tiers |
| `ABI_VALIDATION_FAILED` on boot | `CFG_VERSION != 1`, wrong config word count, or `bxr_boot` returned 0 | Fix `cfg[CFG_VERSION] = bxr.abi.VERSION`; check `WasmBinaryInspector` and boot log |
| `NETWORK_ACCESS_DENIED` / `DISALLOWED_IMPORT` | World imports WASI/socket/unknown host function | Blood XR worlds are deterministic compute modules; remove the import |
| `kViolationArClearNotBlack` in native log | Non-black clear/sky in `MODE_AR` / `BLEND_ADDITIVE` | Zero sky/fog, exposure 1.0, pure additive black |
| `kDrawRangeOutOfBounds` / counts out of bounds | World emits stale draw ranges after culling/instance cap | Recompute draw ranges every frame from `0..OUT_INSTANCES-1` |
| Panels disappear in AR | `#000000` is transparent in additive optics | Use luminous rims/halos/low-alpha glass; hide VR-only ground/backdrops when `f.mode == MODE_AR` |
| Hot reload server refuses to start | Non-LAN `--host` (public IP, `0.0.0.0`, hostname) | Bind an explicit private address (`192.168.x.x` / `10.x.x.x` / `172.16–31.x.x`) or keep default loopback |
| Fallback scene shown | Stage `.so` missing or boot failure; supervisor fell back to `blood_aura_stage` / native fallback | Run `node tools/build-all-xr.mjs`; check `isNativeStageLoaded`, ABI `1`, and `WasmExecutionGuard` snapshot |

---

## 8. Source File Map

| Path | Responsibility |
| :--- | :--- |
| `docs/BLOOD_XR_WORLDS_AND_ENGINE.md` | This reference: 9-world catalog, ABI, engine pipeline, runtime safety, hot reload |
| `docs/SPECS_XREAL_AURA.md` | Hardware matrix and additive optics rules (`70°`, `1920×1200`, `32 PPD`, `120 Hz`, `1050 nits`, X1S `3 ms`, Reality Elite `48 TOPS`) |
| `docs/BLOOD_XR_PLUGIN_GUIDE.md` | External plugin authoring guide (`bxr.abi` v1, Blood 0.0.25 essentials, `aura_command`, `bxr_tool`) |
| `shared/protocol/aura_commands.json` | Canonical 5 modes + 24 commands schema |
| `xr-engine/` | `blood-aura` stage source (`stage.blood`, `commands.blood`, `exports.blood`) |
| `xr-engine/pulse/`, `xr-engine/cinema/` | `aura-pulse` arcade and `aura-cinema` IMAX sources |
| `xr-engine/zen/`, `xr-engine/solar/`, `xr-engine/beats/`, `xr-engine/whiteboard/`, `xr-engine/tabletop/`, `xr-engine/cyberdeck/` | Six Wave 7 playable worlds |
| `android/native-bloodxr/src/main/cpp/abi.h` | `bxr.abi` v1 C constants (numeric source of truth) |
| `android/native-bloodxr/src/main/cpp/perf/bxr_mesh_batcher.hpp` | 64-bit sort-key instanced mesh batcher (`BxrMeshBatcher`) |
| `android/native-bloodxr/src/main/cpp/perf/bxr_instance_culler.hpp` | Dual-eye frustum culler (`bloodxr::perf`) |
| `android/native-bloodxr/src/main/cpp/perf/bxr_lod_selector.hpp` | 32 PPD foveated/thermal LOD with ±12% hysteresis |
| `android/native-bloodxr/src/main/cpp/perf/bxr_abi_validator.hpp` | Frame validator, NaN/bounds sanitizer, `PluginQuarantine` |
| `android/native-bloodxr/src/main/cpp/vulkan/xr_multilayer_compositor.hpp` | OpenXR 16-layer additive compositor |
| `android/native-bloodxr/src/main/cpp/vulkan/xr_staging_ring.hpp` | Triple-buffered Vulkan staging ring allocator |
| `android/native-bloodxr/src/main/cpp/vulkan/xr_frame_pacing.hpp` | Frame pacing, rolling stats, 120/90/72 Hz ladder |
| `android/native-bloodxr/src/main/cpp/vulkan/xr_swapchain_additive.hpp` | Additive swapchain, sRGB black-floor helpers |
| `android/native-bloodxr/src/main/kotlin/com/bloodaura/bloodxr/materials/AdditiveMaterialCompiler.kt` | Additive material & std140 uniform compiler |
| `android/native-bloodxr/src/main/kotlin/com/bloodaura/bloodxr/catalog/BloodXrWorldCatalog.kt` | 9-world catalog, `WasmBinaryInspector`, community install/manifest |
| `android/native-bloodxr/src/main/kotlin/com/bloodaura/bloodxr/runtime/BloodXrWorldSupervisor.kt` | 3-world warm LRU hot-swap, crash isolation, fallback |
| `android/native-bloodxr/src/main/kotlin/com/bloodaura/bloodxr/runtime/WasmExecutionGuard.kt` | Zero page-growth gate, fuel budget, 120 Hz watchdog, capability sandbox |
| `android/native-bloodxr/src/main/kotlin/com/bloodaura/bloodxr/dev/BloodXrHotReloadClient.kt` | LAN-only endpoint guard, `BXRH` wire codec, chunk reassembler, atomic world swapper |
| `android/native-bloodxr/src/main/kotlin/com/bloodaura/bloodxr/vulkan/OpenXrLayerComposer.kt` | Kotlin mirror of the 16-layer additive compositor |
| `android/native-bloodxr/src/main/kotlin/com/bloodaura/bloodxr/perf/MeshBatchScheduler.kt` | Kotlin mirror of the 64-bit sort-key batcher |
| `android/native-bloodxr/src/main/kotlin/com/bloodaura/bloodxr/perf/SpatialLodController.kt` | Kotlin mirror of the 32 PPD LOD selector |
| `android/native-bloodxr/src/main/kotlin/com/bloodaura/bloodxr/abi/BxrAbiFrameValidator.kt` | Kotlin mirror of the frame validator |
| `android/native-bloodxr/src/main/kotlin/com/bloodaura/bloodxr/BloodXrEngineBridge.kt` | JNI bridge (`bxr.abi` v1 host contract, fallback scene) |
| `tools/build-all-xr.mjs` | Build all world builders + validate/digest `site/xr/*.wasm` manifest |
| `tools/bench-all-xr.mjs` | Unified 120 Hz benchmark and zero-growth gate |
| `scripts/dev-bloodxr.mjs` | LAN-only watch/build HTTP + SSE hot-reload server |
| `dist/*.wasm` / `site/xr/*.wasm` | Compiled WASM artifacts for the nine worlds |
| `android/native-bloodxr/src/main/jniLibs/arm64-v8a/libworld_*.so` | The twelve worlds for the Android app (`tools/android-worlds.mjs`) |
| `android/native-bloodxr/src/main/cpp/render/`, `.../bloodxr/render/` | Runs and draws them: OpenGL ES 3 renderer, touch controls, OpenXR |
| `tests/*.test.mjs`, `android/native-bloodxr/src/test/` | Web/ABI/world tests and Kotlin guard/supervisor tests |
