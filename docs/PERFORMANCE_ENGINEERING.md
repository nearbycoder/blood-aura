# Performance engineering

## Current measurements and checks

The [published world manifest](../site/assets/site-stats.json) records the 12 WASM artifacts. Run `npm run bench:xr` and `npm run perf:gate` on an otherwise idle machine to measure warm update cost and memory growth. The [Android build instructions](../README.md#android) describe the two packages. The release build enables R8 and resource shrinking and includes ARM64 native code. Debug also includes x86-64.

Local interactions read workspace state directly. Layout changes apply positional sound updates in a single batch. The Android renderer caps visible, unfocused worlds at 30 fps and suspends background or parked worlds. Measure display latency, sustained frame delivery and temperature on the target hardware.

### Blood 0.0.28 measurements

The 12 playable WASM modules total 2,049,775 bytes raw and 798,555 bytes at gzip level 9. Blood Aura v1.1.1 used Blood 0.0.26 and measured 2,116,317 bytes raw and 802,777 bytes compressed. These totals exclude the headset menu, JavaScript, site assets and Android libraries.

The [replay check](../tools/compare-xr-builds.mjs) ran the same 1,200 input frames per world on both builds. All 14,400 frame comparisons passed. To repeat the check, pass the previous build’s `site/xr` directory to `node tools/compare-xr-builds.mjs`.

Closing a world calls `std.hot.box_drop` to free the cell and retire the handle. A Linux LeakSanitizer run exercised 64 native boot and close cycles per world. The old exports leaked one allocation per cycle. The new exports completed all 768 cycles without a reported leak. Run `node --test tests/world-release.test.mjs` to check the published web binaries. The test retains one WebAssembly instance per world or menu, warms its allocator for 16 visits and checks for growth over the next 32 visits. All 13 modules failed before the change and passed afterward.

The [baseline chart](../site/js/wasm-bench-charts.js) reports download sizes and frame timings for the Blood 0.0.28 binaries. Timings are the median of seven independent Linux x86-64 runs with Node 26.10.0. Each run used `node tools/bench-all-xr.mjs --frames 3000 --json` and 120 warmup frames per world. The input simulates two eyes, a moving head and two tracked hands. The CLI times the WASM host update after writing input. It checks draws, instances and memory. All 252,000 measured updates completed with zero net page growth per world. This check cannot detect allocations inside existing pages.

In the [Arcade](https://nearbycoder.github.io/blood-aura/arcade.html#benchmarks), choose **Run WASM on this device** for a separate measurement. A worker boots each module, warms it up and records 100 batches. It starts with 32 updates per batch and increases the batch size if needed for the device clock. The browser reports the mean and p99 of **per-update batch averages**, including simulated input. The CLI reports individual frame costs. Neither includes GPU or display time.

### Reading the performance checks

Both checks measure 1,000 updates per world by default. The nearest-rank p99 is the 990th value in ascending order. With fewer than 100 samples p99 is always the maximum. A short run can help debug a specific interaction, but use the default sample count or more to compare builds.

| Command | Workload | Limits |
| --- | --- | --- |
| `npm run bench:xr` | The Blood XR host runs moving head and hand input after 120 warmups. | Each world's mean must fit its refresh interval and its p99 must fit half that interval. |
| `npm run perf:gate` | The browser session runner steps all 12 worlds after 10 warmups each. The command also measures 500 protocol commands, 500 voice prompts and 200 layouts. | World p99 must stay below 6 ms individually and across the full run. The command, voice and layout p99 limits are 4, 5 and 5 ms. |

Both checks require draw calls, visible instances and zero WASM memory growth during measurement. Each runs once. To investigate intermittent stalls, use `node tools/perf-regression-gate.mjs --json --strict`. The WASM case lists every update at or above the limit in each binary's `slowFrames`, with a one-based frame number and the duration in microseconds. The text report shows the count and maximum.

`npm run preflight` includes both checks. It compares the [published manifest](../site/assets/site-stats.json) with the source tree, including every world's filename, raw size and SHA-256. The compressed sizes can vary across zlib versions. The verifier allows a 5% difference per file and requires the published sizes to sum exactly to the published total. Rebuild changed worlds before running `npm run stats:generate`, then review the manifest diff.

`npm test` and `npm run test:ci` run the suites with elapsed-time limits one at a time before starting the parallel workers. This keeps native builds and graphics tests from competing with the five-second WASM soak check. Other applications on the host can still affect these timings.

### Android layout and commands

With 32 windows, rotating focus used 603 ns and allocated 1,056 bytes per change, down from 2,193 ns and 6,019 bytes at `0a27eb2`. This JDK 21 test rotated through every window in a panoramic arc. It compared the order, poses, level of detail, focus flags and timestamps across two complete rotations. Each build ran in three JVMs. The figures are medians of eleven batches per JVM after six warmups, then medians across the JVMs.

Solving all layouts in rotation with 32 windows took 7.05 µs per layout and allocated 5,432 bytes, down from 8.53 µs and 6,538 bytes at the same revision. The test used nine batches after five warmups. It compared placement checksums across the layouts and checked the corrected left limit of −80° separately for large stacked layouts.

A local JDK 21 comparison with commit `70dfba7` used a 1,232 × 620 Command Center stage and 32 windows at seeded yaw angles from −70° to 70°. The focus rotated through every window. The median layout cost fell from 13.95 to 1.15 µs and allocated bytes per layout fell from 12,397 to 2,335. The test took the median of nine batches after five warmups, then the median across three JVM launches per build. Placement and shelf checksums matched. This isolates the planner and excludes Compose, rendering and headset hardware.

For voice and Bluetooth macros, direct JSON envelopes reduced the median time per command from 865 to 189 ns and allocation from 4,208 to 902 bytes on the same JDK. The two paths produced identical envelopes for all 24 commands. Each of three JVM launches measured eleven alternating batches per path after six warmups. This covers serialization only.

### Rendering and idle work

Settings, the app launcher and the quick wheel pause the workspace views, including their audio and tilt input. Hidden views release their EGL context after eight seconds. This keeps brief interruptions cheap and preserves the simulation when a longer pause requires the renderer to upload meshes again. An active headset session drives its own frames.

The [emulator idle check](ANDROID_DEVICE_VALIDATION.md#run-the-emulator-check) opened Beats and Synth in the ARM64 release. Both render threads continued to use CPU and the app had active audio tracks behind all three overlays at `0a27eb2`. In the updated build, neither thread accumulated CPU ticks behind any overlay or on Android Home. All twelve background audio readings were silent. Both threads and playback resumed after every return. These counters measure the two world threads, so other work in the app can still consume CPU.

We also opened all 12 worlds offline, focused Solar and kept the same process alive through four stages. The table gives median total proportional set size (PSS) from three `dumpsys meminfo` readings per stage. We waited 12 seconds in Focus and on Home to include the eight-second graphics cleanup. Both releases ran on the same Android 15 x86-64 emulator with ARM64 translation. Memory use on physical glasses can differ.

| Stage | Visible worlds | `0a27eb2` PSS (KiB) | Updated PSS (KiB) | Reduction |
| --- | ---: | ---: | ---: | ---: |
| Work | 5 | 194,419 | 156,195 | 19.7% |
| Focus | 1 | 193,084 | 137,400 | 28.8% |
| Android Home | 0 | 192,820 | 132,731 | 31.2% |
| Back in Work | 5 | 194,279 | 156,013 | 19.7% |

The Android renderer caches vertex arrays for each instance buffer slot. Across 120 frames per world on the desktop GLES test host, the GLES 3.0 path made 8,268 instance attribute pointer calls, down from 40,036 at `0a27eb2`. It created 294 vertex arrays across the twelve runs, up from 106. The GLES 3.2 path made 2,067 instance buffer binding calls, down from 10,009. All 24 final captures matched the corresponding baseline images byte for byte. The OpenXR simulator also ran 600 frames per world with distinct eye images, no skipped draws and no GL errors.

### Android package size

Compared with `0a27eb2`, the unsigned ARM64 release shrank from 27,203,690 to 24,139,824 bytes. The total DEX size fell from 10,977,496 to 7,911,216 bytes after narrowing the workspace keep rules. The debug build includes both ARM64 and x86-64 and grew from 90,942,211 to 91,040,515 bytes. Compare freshly packaged APKs because the debug packager can leave space between entries during incremental builds.

### Browser frame cost

A Node 22.24.0 comparison with `0a27eb2` replayed 120 inputs per world in both players, alternating AR and VR, one and two views, and moving the pointer and camera. The 1,440 input buffers and corresponding scene outputs matched after excluding timing fields and comparing shared meshes and materials separately. Across eleven timed batches after three warmups, the sum of the twelve per-world median update times fell from 373 to 205 µs. This measures the JavaScript and WASM frame update before drawing.

In Chromium, the simulator created 2,029 gradients across 180 frames, down from 5,719. All 46,080,000 compared pixels matched. The simulator also limits concurrent sound effects to 64 sources and releases them when the player closes.

## Hardware targets and historical benchmarks

The following notes describe the earlier nine-world design, including previous size limits, proposed Vulkan work and hardware targets. Use the [current checks](#reading-the-performance-checks) for release verification and the [current engine summary](BLOOD_XR_WORLDS_AND_ENGINE.md#current-build) for the shipped Android renderer. Measuring a WASM update leaves motion-to-photon latency unmeasured.

---

## 0. Performance Contract at a Glance

| Invariant | Value | Enforcement |
| :--- | :--- | :--- |
| 120 Hz frame budget | **8.333 ms** (`8,333.33 µs`) | `xr_frame_pacing.hpp`, `WasmExecutionGuard`, `tools/bench-all-xr.mjs` |
| 90 Hz / 72 Hz budgets | **11.111 ms** / **13.889 ms** | Same ladder; watchdog steps **120 → 90 → 72 → terminate** |
| X1S co-processor warp | **3.0 ms** motion-to-photon | `kX1sMotionToPhotonMs`, `predict_x1s_photon_pose`, `X1sPredictorConfig` |
| Render path heap allocations after warm-up | **0** (`new`/`malloc`/`std::vector` in hot path) | Header contracts + code review + C++ tests |
| WASM linear-memory growth after warm-up | **+0 pages** (64 KiB/page) | `WasmMemoryStrictness.PROD_STRICT`, `WasmExecutionGuard`, `bench-all-xr` |
| WASM bench gate | p99 ≤ **50%** of refresh budget, mean ≤ budget, zero over-budget frames | `P99_BUDGET_LIMIT_RATIO = 0.5` |
| Additive optics floor | Pure black `#000000` transparent; additive blend only | `xr_multilayer_compositor.hpp`, `xr_swapchain_additive.hpp` |
| OpenXR hardware layers | **16** max, 64 registered, priority eviction + 3D fallback merge | `MultilayerCompositor`, `OpenXrLayerComposer` |
| Web static budget | `index.html` ≤ 45 KB gz, CSS/JS ≤ 25/45 KB gz each, 9 WASM ≤ 800 KB gz, 0 render-blocking external scripts | `tools/lighthouse-budget.mjs --strict` |
| Release preflight | Lighthouse score ≥ **95**, 9/9 WASM worlds pass | `scripts/release-preflight.mjs` |

**Golden rules**

1. **Budget from the panel backwards.** Every stage is sized against the 8.333 ms 120 Hz interval, not against desktop frame rates.
2. **Allocate at boot, reuse forever.** All per-frame storage is fixed-capacity and pre-allocated; frozen frames are bit-identical reusable buffers.
3. **Never block the warp stage.** The CPU keeps 3 frames in flight in the Vulkan staging ring so the X1S async reprojection/warp path is never starved.
4. **Black is free; light costs budget.** Additive optics sum light onto the real world — no opaque backdrops, no fake alpha blends, luminance clamped by dimming level.
5. **Degrade in tiers, never oscillate.** LOD uses ±12% hysteresis; adaptive web quality uses a 12–18.5 ms dead band plus cooldown; refresh steps down only after sustained overruns.

---

## 1. Hardware Frame Budgets on XREAL Aura

### 1.1 Hardware constants encoded by the engine

| Subsystem | XREAL Aura specification | Engineering consequence in this repo |
| :--- | :--- | :--- |
| **Displays** | Dual **Sony Micro-OLED**, **1920 × 1200 per eye** (4.61 Mpx total), 16:10 | Stereo frusta and viewports sized for `1920 × 1200`; additive scanout at native density. |
| **Sharpness** | **32 PPD** (`1920 / 60° = 32`, `1200 / 37.5° = 32`) | LOD boundaries expressed in angular degrees and pixels at 32 PPD; native quad/cylinder layers for UI text. |
| **Optics / FOV** | **70° diagonal**, X Prism optical see-through | `kAuraDefaultFovDeg = 70.0f`; dual-eye frustum union for culling. |
| **Refresh ladder** | **120 Hz** (Hyper Gaming, Stage, Pulse, Solar, Beats, Whiteboard, Cyberdeck) · **90 Hz** (Cinema, Zen, Tabletop) · **72 Hz** power-saver | `kSupportedRefreshRatesHz = {120, 90, 72}`; `normalize_refresh_rate`. |
| **X1S co-processor** | **~3 ms motion-to-photon**, 3DoF/6DoF stabilization + async warp | Pose prediction across the 3 ms window; 3 frames in flight in staging; pacer warns when predicted MTP > 3.5 ms. |
| **Compute puck** | **Snapdragon Reality Elite**, **48 TOPS NPU**, 12/16 GB RAM, active cooling | 12+ concurrent spatial apps + NeuTTS Mini 1 + Blood XR worlds; thermal-scaled fuel/LOD/draw budgets. |
| **Tracking** | 6DoF head + **26-joint** bare-hand tracking (2 SLAM/hand cameras + 1 RGB) | 26 hardware joints mapped to the ABI's **25 WebXR-order** joints per hand; both hands fed every frame to the world and smoother. |
| **Brightness / dimming** | Up to **1050 nits**, 100% sRGB; 5-level electrochromic dimming | Additive luminance budget `600 nits × {1.00, 0.90, 0.80, 0.70, 0.60, 0.50}`; `#000000` stays transparent at every level. |
| **Audio** | Open-ear Bose EQ spatial speakers + 4-mic beamforming array | 48 kHz spatial DSP, zero-allocation audio blocks, NeuTTS 24 kHz PCM stream. |

### 1.2 Refresh-rate frame budgets

| Refresh | Frame interval | p95 target (≤ 95%) | p99 bench gate (≤ 50%) | Watchdog behavior |
| :---: | ---: | ---: | ---: | :--- |
| **120 Hz** | **8.333 ms** (`8,333.33 µs`) | 7.917 ms | **4.167 ms** (`4,166.67 µs`) | Frame > 50% of budget flags a spike; **5 consecutive over-budget frames** step down to 90 Hz |
| **90 Hz** | **11.111 ms** (`11,111.11 µs`) | 10.556 ms | **5.556 ms** (`5,555.56 µs`) | Same rules; next tier is 72 Hz |
| **72 Hz** | **13.889 ms** (`13,888.89 µs`) | 13.194 ms | **6.944 ms** | Floor tier; sustained overrun with `terminateOnFloorSustainedOverrun` terminates the world |

**Why p99 ≤ 50% of budget?** Half the frame interval (~4.17 ms at 120 Hz) is reserved for compositor submission, the X1S 3 ms warp window, GC/Android scheduling jitter, and stereo eye sequencing. The WASM world itself must leave that headroom. Current measured worlds run at tens of microseconds per frame — roughly 2–3 orders of magnitude below the gate (see §6.3).

### 1.3 Motion-to-photon chain (3 ms X1S window)

```
IMU / SLAM sample ──► host pose @ t0
      │
      ├─ predict_x1s_photon_pose(state, x1s_latency_ms = 3.0 + additional_latency_ms)
      │     constant-velocity position + exact constant-angular-velocity quaternion integration
      │     clamped to max_extrapolation_ms = 10.0
      │
      ├─ world bxr_frame + C++ cull/LOD/batch/stage submit  (≤ 8.333 ms wall)
      │
      ├─ OpenXR xrEndFrame (≤ 16 additive layers) ──► X1S async warp (~3 ms) ──► OLED photons @ t0 + 3 ms
      │
      └─ FramePacer warning if predicted MTP > x1s_latency_budget_ms (3.5 ms)
```

- **Prediction horizon:** `X1sPredictorConfig.x1s_latency_ms = 3.0 ms` (plus optional scanout margin). Extrapolation is hard-capped at **10.0 ms** so a stalled tracker cannot produce runaway poses.
- **Timing contract:** the renderer submits the newest pose it can afford; the X1S performs late-stage reprojection/warp during the physical 3 ms panel delay. Staging buffers for pose/instance data are triple-buffered (`kFramesInFlight = 3`) so the warp stage never reads a buffer being rewritten.
- **Pacer telemetry:** `FramePacer::evaluate()` reports p95/p99 utilization, predicted MTP, thermal warnings, and sustained-overrun state.

### 1.4 Thermal and power governance

| Signal | Threshold / scale | Effect |
| :--- | :--- | :--- |
| Thermal warning | **42 °C** (`kAuraThermalWarningC`) | `kThermalWarning` flag in `FramePacingReport`; LOD thresholds tighten |
| Thermal throttle | **47 °C** (`kAuraThermalThrottleC`) | `kThermalThrottling`; recommend lower refresh tier / `THERMAL_SAFE` budget |
| LOD thermal scaling | `NOMINAL 1.0×`, `MODERATE 1.4×`, `ELEVATED 1.9×`, `CRITICAL 2.6×` | Scales angular/pixel LOD thresholds so geometry drops before frame rate collapses |
| WASM fuel pressure | `NOMINAL 1.0`, `WARM 0.85`, `HOT 0.65`, `CRITICAL 0.40` | Scales per-frame fuel allowance; worlds slow down gracefully instead of OOM-ing/overrunning |
| Render quality presets | `ULTRA_120` (280 draws / 900k tris) → `BALANCED_90` (180 / 520k) → `POWER_72` (110 / 280k) → `THERMAL_SAFE` (64 / 140k) | `BloodXrDrawBudgeter` picks the cap; thermal tier can override below the refresh preset |

---

## 2. End-to-End 120 Hz Pipeline

### 2.1 Input → photon pipeline diagram

```mermaid
flowchart LR
    subgraph SENSORS["Input · XREAL Aura sensors"]
        IMU["6DoF IMU + SLAM head pose<br/>t0 sample"]
        HANDS["2 cameras · 26-joint bare hands<br/>+ gaze + puck/voice"]
    end

    subgraph PREDICT["Prediction & smoothing"]
        POSE["xr_pose_predictor.hpp<br/>+ xr_frame_pacing.hpp<br/>3 ms X1S constant-velocity extrapolation"]
        SMOOTH["HandSkeletonSmoother.kt<br/>fixed 26-joint One-Euro · zero GC"]
    end

    subgraph WASM["Blood 0.0.25 WASM worlds ×9 (+0 pages)"]
        GUARD["WasmExecutionGuard.kt<br/>fuel · watchdog · no-growth"]
        WORLD["xr-engine/*.blood<br/>bxr_frame → out/inst/draws/events/env"]
        VALID["perf/bxr_abi_validator.hpp<br/>clamp · sanitize · #000000 clear"]
    end

    subgraph CPP["C++20 host hot path · zero malloc"]
        CULL["perf/bxr_simd_culler.hpp + bxr_instance_culler.hpp<br/>dual-eye frustum union · SIMD sphere test"]
        LOD["perf/bxr_lod_selector.hpp<br/>32 PPD angular tiers · ±12% hysteresis"]
        SORTER["xr_glass_sorter.hpp<br/>LSD radix sort of 64-bit keys · back-to-front glass"]
        BATCH["perf/bxr_mesh_batcher.hpp<br/>64-bit sort key → coalesced instanced batches"]
        RING["vulkan/xr_staging_ring.hpp<br/>3 frames in flight · bump alloc · 0 vkAllocateMemory"]
    end

    subgraph VK["Vulkan + OpenXR compositor"]
        COMP["vulkan/xr_multilayer_compositor.hpp<br/>≤16 additive layers · priority eviction<br/>luminance ≤ 600 × dimmingScale nits"]
        SCAN["Additive #000000 optics scanout<br/>2 × 1920×1200 @ 72/90/120 Hz"]
    end

    IMU --> POSE
    HANDS --> SMOOTH
    POSE --> GUARD
    SMOOTH --> WORLD
    GUARD --> WORLD
    WORLD --> VALID
    VALID --> CULL
    CULL --> LOD
    LOD --> BATCH
    LOD --> SORTER
    BATCH --> SORTER
    SORTER --> RING
    RING --> COMP
    COMP --> SCAN
```

### 2.2 Per-frame execution order

1. **Arm guard.** `WasmExecutionGuard` arms per-frame fuel (thermal-scaled, 10% headroom reserved), memory baseline, and frame watchdog.
2. **Predict pose.** `predict_x1s_photon_pose` extrapolates head pose over the 3 ms X1S window.
3. **Smooth hands.** `HandSkeletonSmoother` updates 26 joints per hand from pre-allocated arrays; host maps 26 → 25 ABI joints.
4. **Run world.** `bxr_frame(handle, input)` writes `out`, `inst`, `draws`, `events`, `env` into fixed host buffers. No allocation, no page growth.
5. **Validate trust boundary.** `validate_and_sanitize_frame` clamps counts, repairs NaN/inf transforms and rotation/scale, clamps draw ranges, rejects non-black AR clear color; `PluginQuarantine` latches after **3 consecutive corrupt frames**.
6. **Cull.** `bxr_simd_culler.hpp` / `bxr_instance_culler.hpp` tests world-space bounding spheres against the **union** of left/right eye frusta; culled instances consume **0 staging bytes**.
7. **Select LOD.** `evaluate_lod_batch` chooses `LOD0_HERO..CULLED_SUBPIXEL` from angular size at 32 PPD, ±12% hysteresis, +1 tier outside the 20° foveal cone, thermal threshold scaling.
8. **Sort and batch.** 64-bit sort keys separate opaque (front-to-back, early-Z) from transparent/additive (back-to-front via complemented depth); `xr_glass_sorter.hpp` radix-sorts glass/additive instances deterministically; `BxrMeshBatcher` coalesces equal `(renderPass, blendMode, materialId, meshId)` runs into `BxrDrawBatch` instances.
9. **Stage.** `StagingRing` bump-allocates instance/descriptor/material slices in the current of 3 frame slots; O(1) reset per frame; never `vkAllocateMemory` mid-frame after warm-up.
10. **Composite.** `MultilayerCompositor` validates additive invariants, applies luminance budget, priority-evicts to ≤16 hardware layers, depth-sorts quad/cylinder layers far-to-near (projection first), reports over-cap layers as 3D projection fallback merges.
11. **Scanout.** X1S async warp + additive OLED scanout; `#000000` is transparent — only emitted light survives.

### 2.3 Per-stage budget targets (120 Hz, 8.333 ms total)

These are engineering allocations used for profiling triage; the enforceable gate is the end-to-end p99 ≤ 50% budget.

| Stage | Target budget | Owner |
| :--- | ---: | :--- |
| Input ingestion + 26-joint mapping + smoothing + pose prediction | ≤ 0.35 ms | `xr_pose_predictor.hpp`, `HandSkeletonSmoother.kt` |
| WASM world frame (`bxr_frame`) | ≤ 1.50 ms | `WasmExecutionGuard.kt`, worlds |
| ABI validation + sanitize | ≤ 0.15 ms | `bxr_abi_validator.hpp` |
| SIMD cull + LOD + radix/glass sort + batch coalescing | ≤ 0.60 ms | `bxr_simd_culler.hpp`, `bxr_lod_selector.hpp`, `xr_glass_sorter.hpp`, `bxr_mesh_batcher.hpp` |
| Staging ring write + draw recording | ≤ 0.50 ms | `xr_staging_ring.hpp` |
| OpenXR multi-layer compositor + submission | ≤ 0.60 ms | `xr_multilayer_compositor.hpp`, `OpenXR` |
| Headroom for compositor/X1S warp/OS jitter | remainder (≥ 4.0 ms) | Reserved — never budgeted to app logic |

---

## 3. C++20 Zero-Allocation Hot-Path Headers

All C++20 performance headers live under `android/native-bloodxr/src/main/cpp/` as header-only units, testable on the host without an Android device.

**Hot-path coding rules**

- `noexcept` on every per-frame function; fixed-size `std::array` or caller-provided spans/scratch buffers only.
- **No** `new`, `delete`, `malloc`, `std::vector`, `std::string`, `std::function`, exceptions, or RTTI in per-frame code.
- Template capacities (`MaxInstances`, `MaxBatches`) are compile-time constants; overflow is counted and reported (`overflowed()`, `rejected_count`, `batchOverflowCount`), never silently reallocated.
- NaN/Inf inputs are sanitized or rejected at the ABI boundary; no world output can poison matrices or draws.
- Every header has a Kotlin/JVM mirror for parity tests where a JVM consumer exists.

### 3.1 Header inventory

| Header | Repo path | Namespace | Purpose | Zero-allocation contract |
| :--- | :--- | :--- | :--- | :--- |
| `bxr_instance_culler.hpp` | `android/native-bloodxr/src/main/cpp/perf/bxr_instance_culler.hpp` | `bloodxr::perf` | Dual-eye frustum extraction & sphere culling | Stack-only `Frustum` / `BoundingSphere`; packs up to 64 visibility bits into one `uint64_t` |
| `bxr_simd_culler.hpp` | `android/native-bloodxr/src/main/cpp/perf/bxr_simd_culler.hpp` | `bloodxr::perf` | SIMD lane-major cull test for large instance batches | Operates on SoA `float` arrays / fixed scratch; NEON on android-arm64, scalar fallback on host tests; zero heap |
| `bxr_mesh_batcher.hpp` | `android/native-bloodxr/src/main/cpp/perf/bxr_mesh_batcher.hpp` | `bloodxr::perf` | 64-bit sort-key instanced mesh batcher | Fixed `BxrMeshInstance[MaxInstances]` + `BxrDrawBatch[MaxBatches]`; in-place sort + coalesce, no heap |
| `bxr_lod_selector.hpp` | `android/native-bloodxr/src/main/cpp/perf/bxr_lod_selector.hpp` | `bloodxr::perf` | 32 PPD angular LOD + foveal bias + thermal scaling | Fixed `LodBatchSummary`; batch cap 256 objects; `evaluate_lod` is pure math |
| `bxr_abi_validator.hpp` | `android/native-bloodxr/src/main/cpp/perf/bxr_abi_validator.hpp` | `bloodxr::perf` | `bxr.abi` v1 boot config and per-frame trust boundary | Sanitizes spans **in place**; clean frames untouched; violation bitmask, no allocation |
| `xr_multilayer_compositor.hpp` | `android/native-bloodxr/src/main/cpp/vulkan/xr_multilayer_compositor.hpp` | `bloodxr::xr` | OpenXR 16-layer additive compositor | Fixed array of 64 registered layers; sort/evict in fixed scratch; returns counts/stats by value |
| `xr_staging_ring.hpp` | `android/native-bloodxr/src/main/cpp/vulkan/xr_staging_ring.hpp` | `bloodxr::vulkan` | Triple-buffered Vulkan staging bump allocator | Caller-owned `VkBuffer`; per-frame cursor reset O(1); no mid-frame `vkAllocateMemory` |
| `xr_pose_predictor.hpp` | `android/native-bloodxr/src/main/cpp/vulkan/xr_pose_predictor.hpp` | `bloodxr::xr` (or `bloodxr::vulkan`) | 3 ms X1S photon-pose extrapolation + history | Fixed `MotionState` inputs, value-returned `PredictedPhotonPose`, no heap; reuses `xr_frame_pacing.hpp` math |
| `xr_glass_sorter.hpp` | `android/native-bloodxr/src/main/cpp/vulkan/xr_glass_sorter.hpp` | `bloodxr::vulkan` | Deterministic radix sort for additive/glass draws | LSD radix passes over 64-bit keys with pre-allocated scratch arrays sized to max instances; no `std::sort` heap escapes, no allocation |
| `neutts_audio_ring.hpp` | `android/native-neutts/src/main/cpp/neutts_audio_ring.hpp` | `bloodaura::neutts` | Lock-free SPSC PCM ring for NeuTTS → `AudioTrack` streaming | Fixed `int16_t`/`float` ring storage, atomic head/tail, single producer (synthesis) / single consumer (audio sink); zero alloc in push/pop |

### 3.2 Implemented header details

#### `perf/bxr_abi_validator.hpp` — trust boundary

- Validates 16-word boot config (`CFG_WORDS = 16`), repairs version/counts/target Hz/wants bits; defaults `maxInstances 4096`, `maxDraws 512`, `maxEvents 128`, `targetHz 120`.
- Per-frame violations cover header/buffer sizes, count/range overflow, non-finite instance transforms, invalid rotations, non-finite environment, and non-black AR clear (`kViolationArClearNotBlack`).
- `FrameValidationResult` reports `violations`, counts, `sanitizedInstances`, `sanitizedEnvironmentValues`, `sanitizedClearColor`.

#### `perf/bxr_instance_culler.hpp` — dual-eye culling

- Constants: `kAuraDefaultFovDeg = 70`, `kAuraEyeWidth = 1920`, `kAuraEyeHeight = 1200`, `kMaxPackedSpheres = 64`.
- `make_perspective_vulkan(fov_y_deg, aspect, near, far)` produces Vulkan clip depth `[0,1]`; default near/far `0.05 m / 100.0 m`.
- `extract_frustum_planes` uses Gribb–Hartmann; plane order `left, right, bottom, top, near, far`.
- `sphere_visible_in_frustum`: conservative `dot(n, c) + d >= -radius`; invalid frustum returns `true` (fail-open, never hides the scene).
- `cull_dual_eye_spheres(left, right, spheres, count) -> uint64_t` visible in left **OR** right eye; `popcount_mask` has no intrinsic dependency.

#### `perf/bxr_simd_culler.hpp` — SIMD batch culling

- Consumes the same Aura dual-eye frustum planes in SoA form and evaluates 4–8 instances per vector iteration (`NEON` 4-lane `float32x4` on `android-arm64`, portable scalar fallback for host/CI).
- Writes only 1-bit-per-instance visibility masks into caller-provided `uint64_t` words; processes spheres in fixed blocks of 64 matching `kMaxPackedSpheres`.
- Non-finite sphere data is masked off (culled) before vector math; no per-instance branches in the lane loop; identical results to scalar `sphere_visible_in_frustum` within conservative epsilon.

#### `perf/bxr_lod_selector.hpp` — 32 PPD LOD

- Tiers: `LOD0_HERO` ≥12° (≥384 px, 100%), `LOD1_HIGH` ≥4° (≥128 px, 40%), `LOD2_MEDIUM` ≥1° (≥32 px, 15%), `LOD3_IMPOSTOR` ≥0.15° and ≥5 px (5%), else `CULLED_SUBPIXEL`.
- `kAuraLodHysteresisFraction = 0.12`; `LodHysteresisState` stores the raw pre-bias tier so foveal/thermal changes never corrupt deadband history.
- Foveal full cone 20° (10° half-angle) → outside objects get `+1` tier bias when foveation enabled.
- Batch helper limited to `kMaxLodBatchObjects = 256`; sets `truncated` if exceeded.

#### `perf/bxr_mesh_batcher.hpp` — 64-bit keys

| Bits | Field | Shift |
| :--- | :--- | ---: |
| 63–62 | `renderPass` | 62 |
| 61–60 | `blendMode` (`0` opaque, `1` alpha, `2` additive, `3` reserved) | 60 |
| 59–44 | `materialId` | 44 |
| 43–28 | `meshId` (includes LOD variant) | 28 |
| 27–12 | `depthQuantized` | 12 |
| 11–0 | `flags` | 0 |

- Transparent/additive keys store `0xFFFF - depth` so one ascending `uint64_t` sort yields opaque front-to-back then additive back-to-front.
- Group key is `key >> 28`; equal groups coalesce into one `BxrDrawBatch` → one `vkCmdDrawIndexed(..., instanceCount, ...)`.
- Default `BxrMeshBatcher<1024, 128>`; large worlds instantiate 4096.

#### `vulkan/xr_staging_ring.hpp` — triple-buffered uploads

- `kFramesInFlight = 3`, default UBO alignment 256 B, storage alignment 64 B.
- Default footprint: instances `1024 × 80 B = 81,920 B` + draw descriptors `512 × 32 B = 16,384 B` + material UBOs `64 × 256 B = 16,384 B` = **114,688 B/frame (112 KiB)**, **344,064 B total (336 KiB)** for 3 frames.
- 4096-instance footprint: **360,448 B/frame**, **1,081,344 B total (1.03 MiB)**.
- Overflow policy: wait on frame fence, `begin_frame(slot)`, bump-allocate; frames that do not fit are trimmed to whole draws and emit a budget warning rather than allocating.

#### `vulkan/xr_multilayer_compositor.hpp` — additive scanout

- `MAX_LAYERS = 16`, `kMaxRegisteredCompositorLayers = 64`, `kAuraPixelsPerDegree = 32`, `kAuraAdditiveLuminanceBudgetNits = 600`.
- Rejects non-additive blend modes, invalid premultiplied color (`0 ≤ rgb ≤ alpha ≤ 1`), non-black clear, non-finite poses, non-positive geometry.
- Priority eviction: `HUD_HEAD_LOCKED (3) > FOCUSED_PANEL (2) > PROJECTION_3D (1) > PERIPHERAL_PANELS (0)`; over-cap valid layers become `fallback_layer_ids` merged into the projection scene.
- Text is "crisp" when `texture_width / angular_width_deg ≥ 32 PPD − 0.01`; bandwidth telemetry reports scanout + sampled RGBA8 layer reads at 72/90/120 Hz.

#### Supporting pacing headers

- `vulkan/xr_frame_pacing.hpp`: `RollingFrameStats<240>`, `frame_budget_ms`, `FramePacer` (p95 ratio 0.95, p99 ratio 1.00, sustained overruns 5, X1S budget 3.5 ms, thermal 42/47 °C).
- `vulkan/xr_swapchain_additive.hpp`: additive swapchain format/clear validation and `#000000` ΔE < 3 checks used by the compositor.
- `vulkan/xr_pose_predictor.hpp`: value-type pose predictor wrapping the same 3 ms X1S extrapolation math for the per-frame hot path.
- `vulkan/xr_glass_sorter.hpp`: radix sort of the batcher's additive/glass key stream; stable, deterministic tie-break by original submission index, scratch storage owned by the renderer (never `std::vector` per frame).
- `neutts_audio_ring.hpp`: fixed-capacity SPSC ring between the NeuTTS synthesis callback and low-latency `AudioTrack`; no locks, no allocation, atomic acquire/release cursors, overflow returns `false` to the producer so barge-in can drop stale audio instead of blocking the audio thread.

---

## 4. Kotlin 2.1 Zero-GC Subsystems

### 4.1 Zero-GC rules for the Kotlin hot path

- Use **primitive arrays** (`FloatArray`, `IntArray`, `LongArray`, `ShortArray`) and `ArrayDeque` only where bounded; no `List<Float>`, `Map` boxing, `Pair`, `data class` copies, varargs, `forEach` lambdas, or string formatting in per-frame code.
- **Pre-allocate** rings/buffers/pools at construction; `reset()` clears cursors without reallocating.
- Keep objects **mutable and reused** (`MutableVec3`, `SpatialObjectPools`) on hot paths; immutable snapshots are only produced on demand (inspector export, diagnostics).
- **Visibility without locks:** SPSC rings use `@Volatile` sequence cursors on 64-bit Snapdragon Reality Elite; audio callbacks never allocate or block.
- **Cache-friendly iteration:** index loops over flat arrays; avoid iterators and autoboxing (`Int` ↔ `int`).
- `AnsiTerminalBuffer` and all text UI hot paths avoid per-frame `String` splits/formatting; dirty-row diffs are computed on reusable buffers.

### 4.2 Subsystem inventory

| Class | Kotlin module / path | Role | Zero-GC contract |
| :--- | :--- | :--- | :--- |
| `ZeroAllocFramePacer` | `android/core-xr/src/main/kotlin/com/bloodaura/core/perf/ZeroAllocFramePacer.kt` | Rolling frame-time budget gate + refresh step-down engine | Fixed `LongArray`/`FloatArray` sample ring (120 Hz = 8.333 ms, 90 Hz = 11.111 ms, 72 Hz = 13.889 ms); p95/p99 computed with pre-allocated scratch; records in **0 allocations**; 5 consecutive overruns step down 120→90→72; mirrors `xr_frame_pacing.hpp` |
| `SpatialBvhFastPath` | `android/core-xr/src/main/kotlin/com/bloodaura/core/perf/SpatialBvhFastPath.kt` | Flattened BVH for hand rays, gaze picks, and panel hit-tests | Primitive flat `FloatArray` AABB/index arrays + fixed traversal stack; iterative query, no node objects or recursion allocations; built once, refit in place |
| `SpatialTextureAtlasPacker` | `android/core-xr/src/main/kotlin/com/bloodaura/core/perf/SpatialTextureAtlasPacker.kt` | Deterministic atlas packing for glyph/panel/UI textures at 32 PPD | Pre-allocated free-rect/shelf arrays; O(n log n) or skyline pack into fixed atlas; returns placement indices into caller arrays; no per-frame work after layout |
| `OpticalWarpLutCache` | `android/core-xr/src/main/kotlin/com/bloodaura/core/perf/OpticalWarpLutCache.kt` | Cache of X1S/optical warp lookup tables keyed by dimming, refresh and lens calibration | Immutable LUT entries in a fixed-capacity LRU / direct-mapped slot array keyed by packed `Long`; `FloatArray` LUT payloads reused; lookup is allocation-free and lock-free on hit |
| `HandSkeletonSmoother` | `android/core-xr/src/main/kotlin/com/bloodaura/core/gestures/HandSkeletonSmoother.kt` | 26-joint bare-hand smoothing with sub-frame prediction compensation | Flat `FloatArray(26 * 6)` current/history ring per hand; One-Euro filter state as primitives; processes both hands with **0 allocations**, rejects non-finite joints, preserves pinch contact edges |
| `SpatialRenderBatchScheduler` | `android/native-bloodxr/src/main/kotlin/com/bloodaura/bloodxr/perf/SpatialRenderBatchScheduler.kt` | JVM-side batch/draw scheduling and per-frame budget enforcement | Reuses pre-allocated batch arrays; consistent with `MeshBatchScheduler.kt` 64-bit sort keys and `BloodXrDrawBudgeter` caps; no allocation in `scheduleFrame`; reports dropped/rejected counts |
| `VoiceAudioWorkletPool` | `android/core-xr/src/main/kotlin/com/bloodaura/core/audio/VoiceAudioWorkletPool.kt` | Fixed pool of audio processing blocks/callbacks for full-duplex voice + barge-in | Pre-allocated PCM scratch (`FloatArray`/`ShortArray`) and worklet slots; acquire/release is O(1) with no boxing; audio thread never allocates, locks, or grows queues |
| `NeuTtsPhonemeLruCache` | `android/native-neutts/src/main/kotlin/com/bloodaura/neutts/cache/NeuTtsPhonemeLruCache.kt` | Fixed-capacity LRU for phoneme → synthesized PCM chunks/phrase cache | Primitive hash map (open addressing on `IntArray`/`LongArray`) + doubly linked index arrays; entry payloads fixed-size slots; lookup p99 target **< 1 ms**, zero GC on hit/miss; complements `NeuTtsPhraseCache.kt` |
| `OpenAiPromptCacheOptimizer` | `android/feature-openai/src/main/kotlin/com/bloodaura/openai/perf/OpenAiPromptCacheOptimizer.kt` | Stable prompt prefix/tool-schema ordering for provider prompt-cache hits | Keeps system prompt + 24 tool schemas in canonical stable order; tracks token-prefix reuse; reuses pre-built serialized fragments instead of rebuilding JSON strings every turn; bounded LRU with no per-turn map churn on hot path |
| `BloodXrWasmSnapshotPool` | `android/native-bloodxr/src/main/kotlin/com/bloodaura/bloodxr/runtime/BloodXrWasmSnapshotPool.kt` | Pre-allocated world-state snapshot buffers for hot-swap / LRU / diagnostics | Fixed pool of `ByteArray`/word snapshots sized to ABI instance/draw/event caps; `acquire`/`release` reuses buffers; snapshots never grow WASM linear memory and never allocate during a frame; warm-cache hot-swap target **< 5 ms** |
| `AnsiTerminalBuffer` | `android/feature-workspace/src/main/kotlin/com/bloodaura/workspace/devtools/SpatialTerminalEmulator.kt` | 120 × 36 VT100 terminal cell grid for 32 PPD additive text | Fixed double-buffered cell grid; dirty-row diff renderer; zero allocation per frame; Int-overflow-safe CSI parsing and fast printable-ASCII path (see §4.3) |

### 4.3 `AnsiTerminalBuffer` Int-overflow fix and fast path

The 120 × 36 terminal maps 1:1 to the 1920 × 1200 panel (`16 × 33.33 px` cells) and must process SSH bursts without a single per-frame allocation or arithmetic overflow.

**Defects addressed**

1. **CSI parameter overflow.** `parseCsiParameters(raw)` currently calls `head.toIntOrNull()` on raw escape-sequence text. Values above `Int.MAX_VALUE` (malformed or hostile output such as `CSI 999999999999999999 m`) return `null` and silently fall back to default instead of saturating; duplicated/empty params and negative-like input need deterministic clamping. **Fix:** parse digits manually into a `Long` with saturation at `MAX_CSI_PARAM` (e.g. `Int.MAX_VALUE.toLong()`), then clamp at use sites. Parameters are stored in a reused `IntArray` — no `split()`, `substringBefore()`, or `map()` allocations per CSI sequence.
2. **Grid product overflow.** Repetition and full-screen operations compute `columns * rows` (and `count` from CSI) in `Int`. With large requested dimensions or hostile params, `columns * rows` can overflow negative and corrupt loops. **Fix:** compute products and cursor sums in `Long`, clamp counts to `(rows.toLong() * columns.toLong())`, and coerce to `Int` only after clamping (e.g. `ECH`/`REP`/`ED`/`EL` bounds).
3. **Ground-state fast path.** `feed(String)` iterates character-by-character through `consumeChar` and state dispatch even when the stream is plain printable ASCII. **Fix:** add a ground-state fast loop that scans consecutive `' '..'~'` characters (excluding ESC/C0) and writes them directly into the current row with deferred-wrap handling, only entering the full parser on control bytes (`0x1B`, `\r`, `\n`, `\b`, `\t`, etc.). This keeps common `git diff`/log output allocation-free and well under the 8.33 ms frame budget.
4. **Bounded scrollback and reused buffers.** Keep the `ArrayDeque` scrollback capped at `scrollbackLimit` (default constant in file), reuse blank-row cell arrays as immutable `TerminalCell` values, and avoid `String.split` in SGR parsing by using the same reused `IntArray` token buffer. Dirty-row flags drive the next 120 Hz frame upload instead of rebuilding the full snapshot every frame.

**Contract:** feeding 64 KiB of mixed ANSI/TrueColor output produces bounded allocations only for requested snapshot/export APIs — never in `feed`, `feedUtf8`, or per-frame row diff generation; all cursor/count math is overflow-safe.

---

## 5. Blood 0.0.25 WASM `+0` Page Growth & WebXR Performance Layer

### 5.1 Linear-memory `+0` contract

Blood XR worlds compile from `xr-engine/*.blood` to `wasm32-unknown-unknown` (`site/xr/*.wasm`) and `android-arm64` (`libblood_aura_xr.so`). WebAssembly linear memory grows in **64 KiB pages**. Blood Aura enforces a **zero-page-growth-after-warm-up** contract.

| Contract item | Value / behavior | Source |
| :--- | :--- | :--- |
| Page size | **65,536 B** (64 KiB) | `WasmExecutionGuard.PAGE_SIZE_BYTES` |
| Default per-world ceiling | **128 pages = 8 MB** | `WasmGuardConfig.maxPages` |
| Absolute Aura puck hard cap | **512 pages = 32 MB** | `WasmExecutionGuard.MAX_HARD_CAP_PAGES` |
| Production strictness | `PROD_STRICT`: **any** post-warm-up growth latches `MEMORY_GROWTH_AFTER_WARMUP` | `WasmGuardConfig.production()` |
| Development profile | `DEV_PERMISSIVE`: 120 warm-up frames, leak after **12** consecutive growth frames; ceiling still enforced | `WasmGuardConfig.development()` |
| Production warm-up baseline | **30 frames** default (`memoryWarmupFrames`); benchmark harness warms **120 frames** | `WasmGuardConfig`, `tools/bench-all-xr.mjs` |
| Warm-frame allocation rule | Zero heap allocations, zero `memory.grow`, stable page count | `docs/BLOOD_XR_WORLDS_AND_ENGINE.md` §3, world tests |
| Benchmark gate | `growthPages === 0` on all 9 binaries; `afterWarmupPages === finalPages` | `tools/bench-all-xr.mjs`, `tests/bench-all-xr.test.mjs` |
| Runtime memory alert | `WASM_PAGES_GROWTH` in `SpatialDevInspectorHud` after 120-frame warm-up | `android/feature-workspace/.../SpatialDevInspectorHud.kt` |

### 5.2 Fuel, watchdog, and sandbox budgets (`WasmExecutionGuard.kt`)

| Budget | 120 Hz | 90 Hz | 72 Hz | Notes |
| :--- | ---: | ---: | ---: | :--- |
| Base fuel per frame | **4,000,000** | **5,500,000** | **7,000,000** | Thermal-scaled by `WasmThermalPressure` |
| Effective fuel | `base × thermalScale × (1 − headroom)` | same | same | Default headroom `0.10` (reserves 10% for compositor/hand tracking) |
| Fuel exhaustion | `FUEL_EXHAUSTED` on single overrun; `FUEL_STARVATION` after 3 consecutive | same | same | Module is throttled/diagnosed, not allowed to starve host |
| Frame spike | > 50% of frame budget (`spikeFraction = 0.5`) | same | same | Flags `FRAME_SPIKE` |
| Sustained overrun | 5 consecutive over-budget frames | same | same | `REFRESH_STEP_DOWN_RECOMMENDED`; 120→90→72; floor terminates when configured |
| Rolling watchdog window | 120 frames | 120 | 120 | `WasmGuardConfig.rollingWindowFrames` |
| Capability sandbox | `CLOCK`, `HAND_TRACKING`, `AUDIO_EVENTS`, `PERSISTENT_KV` only | same | same | **Network imports are always denied** (`NETWORK_DENIED`) |

### 5.3 World-author obligations for `+0`

1. **Boot-time allocation only.** Hidden entity pools, string tables, mesh/material registries, and ring buffers are created in `bxr_boot` (or module init) before the warm-up window ends. All 9 shipped worlds use pooled entities and fixed arrays.
2. **No dynamic containers in `bxr_frame`.** No resizable arrays, maps, string concatenation/formatting, or per-frame closures. Counts and indices are fixed `[u32; N]`/`[f32; N]` slices.
3. **Events are bounded and edge-triggered.** Event buffers are fixed (`128` default); state changes emit one event, not continuous streams.
4. **No `memory.grow` after warm-up.** Any growth in production strict mode is a terminating violation; the supervisor quarantines the world and falls back to the warm slot.
5. **ABI validation is not optional.** Worlds must write valid `out`/`inst`/`draws`/`events`/`env`; the host sanitizer repairs violations, but repeated corrupt frames (3 consecutive) trip `PluginQuarantine`.
6. **Additive-only output.** `env` sky is zeroed in AR; materials compile to additive blend; pure `#000000` is transparent.

### 5.4 WebXR performance layer

The static site / live WASM arcade runs the same compiled Blood 0.0.25 binaries in the browser through `vendor/blood-xr/host/*` (see `site/xr/host/`). The WebXR performance layer keeps browser execution inside the same 120 Hz budget model.

| Module | Path | Responsibility & contract |
| :--- | :--- | :--- |
| `renderer-perf.js` | `site/js/renderer-perf.js` | Web renderer frame governor: fixed `Float64Array` frame ring (120 samples), zero-allocation `record(dtMs)`, rolling p50/p95/p99, FPS and jank ratio; adaptive DPR/quality governor with **p95 > 18.5 ms downgrade**, **p95 < 12 ms upgrade**, dead band 12–18.5 ms, frame-time cooldown; integrates with `site/js/perf-monitor.js` (`DEFAULT_RING_CAPACITY = 120`, `JANK_THRESHOLD_MS = 25`, `HIGH_P95_MS = 18.5`, `LOW_P95_MS = 12`, `QUALITY_LIMITS`) and `site/js/renderer.js` (`dprCap`, `quality` scaling for window count) |
| `wasm-worker-pool.js` | `site/js/wasm-worker-pool.js` | Fixed-size Web Worker pool for Blood XR WASM instances and off-main-thread decode/prefetch; workers are created once and reused, messages carry **transferable `ArrayBuffer`** payloads (no structured-clone copies of frame/audio/geometry buffers), back-pressure queues are bounded, and per-worker WASM memory is monitored for `+0` growth |
| `media-prefetch.js` | `site/js/media-prefetch.js` | Bounded-concurrency prefetch for demo reel clips, posters, and 9 WASM binaries: priority queue with fixed in-flight cap, `<link rel="prefetch">`/fetch integration, Cache Storage reuse with Service Worker (`site/sw.js`), range-aware media prefetch, abort on viewport exit; never competes with the initial WASM boot budget |
| `tools/lighthouse-budget.mjs` | `tools/lighthouse-budget.mjs` | Static, dependency-free Lighthouse-style gate: gzip budgets for HTML/CSS/JS/WASM, 9 expected WASM binaries, zero render-blocking external scripts, a11y + best-practice/secret checks; weighted score Performance 0.40 / Accessibility 0.35 / Best Practices 0.25; `--strict` fails on warnings, `--json` for CI |
| `tools/perf-regression-gate.mjs` | `tools/perf-regression-gate.mjs` | Unified regression gate that runs/aggregates the all-9 WASM benchmark, the static Lighthouse budget, and Web renderer budgets into one pass/fail report; enforces p99 ≤ 50% budget, mean ≤ budget, zero page growth, gzip budgets, and no regression against the checked-in baseline (`site/js/wasm-bench-charts.js` dataset) within tolerance |

**Web static budget constants (`DEFAULT_BUDGETS` in `tools/lighthouse-budget.mjs`)**

| Budget | Limit |
| :--- | ---: |
| `index.html` gzip | ≤ **45 KB** |
| Any CSS file gzip | ≤ **25 KB** |
| Any JS file gzip | ≤ **45 KB** |
| `site/xr/*.wasm` total gzip | ≤ **800 KB** across exactly **9** binaries |
| Render-blocking external scripts | **0** |

**Existing browser perf modules referenced by this layer**

- `site/js/perf-monitor.js` — zero-alloc `FrameTimeRing` + `AdaptiveQualityGovernor`; tested by `tests/perf-monitor.test.mjs`.
- `site/js/wasm-bench-charts.js` — frozen benchmark dataset and chart math; mirrors `tools/bench-all-xr.mjs` (`FRAME_BUDGET_US = {120: 8333.33, 90: 11111.11}`, `P99_BUDGET_LIMIT_RATIO = 0.5`); tested by `tests/wasm-bench-charts.test.mjs`.
- `site/xr/host/assets/worker.js` and `site/xr/host/gpu/*`, `gl/*` — worker-side asset decode and WebGL/WebGPU render paths used by the arcade runner.

---

## 6. Benchmark Commands & SLA

### 6.1 Commands

| Command | What it measures | Pass criteria |
| :--- | :--- | :--- |
| `node tools/bench-all-xr.mjs` | All 9 `site/xr/*.wasm`: 120 warm-up + 500 measured frames, moving 6DoF head, dual 26-joint hands, `MODE_AR`, `BLEND_ADDITIVE`, `DEVICE_ANDROID_XR` | 9/9 PASS: p99 ≤ 50% budget, mean ≤ budget, zero over-budget frames, `growthPages = 0`, positive draws/instances |
| `node tools/bench-all-xr.mjs --json --frames 500` | Machine-readable report for CI (`benchmark: "blood-aura-xr-unified-benchmark"`) | `pass: true`, exit 0 |
| `node tools/bench-all-xr.mjs --frames 120` | Fast regression run (matches `tests/bench-all-xr.test.mjs`) | Same gates |
| `npm run bench:xr` | Alias for `node tools/bench-all-xr.mjs` | Same gates |
| `node tools/bench-xr.mjs` / `npm run bench` | Single `dist/blood-aura.wasm` harness: 120 warm-up + 1,000 measured 120 Hz frames across all 5 spatial modes | Mean/p95/p99 vs 8,333.33 µs; memory pages reported; JSON with `--json` |
| `node tools/lighthouse-budget.mjs --strict` / `npm run verify:lighthouse` | Static site gzip budgets, WASM count/size, render-blocking scripts, a11y/best practices | `ok: true`, score ≥ 95 preflight (current checked-in site: 100/100, 18/18 checks) |
| `node tools/perf-regression-gate.mjs` | Aggregated WASM + web perf regression gate | Exit 0 only if all sub-gates pass |
| `node --test tests/bench-all-xr.test.mjs tests/perf-monitor.test.mjs tests/lighthouse-budget.test.mjs tests/wasm-bench-charts.test.mjs` | Node unit/integration tests for benchmark and perf modules | All tests pass |
| `node tools/generate-site-manifest.mjs --check` | Verifies `site/assets/site-stats.json` (doc counts, WASM sizes/hashes, perf constants) | No drift |
| `npm run preflight` | Release preflight: site budget ≥ 95, manifest stats, 9 WASM worlds, 30-frame all-9 bench | All gates green |
| `npm run test:ci` | Fast CI suite excluding heavy Blood-compiler world tests | Exit 0 |
| `npm test` | Full Node test suite (including 9-world tests and perf regressions) | Exit 0 |
| `cd android && ./gradlew :core-xr:testDebugUnitTest :native-bloodxr:testDebugUnitTest :feature-workspace:testDebugUnitTest` | Kotlin zero-GC/perf mirrors (pacer, culling, LOD, ABI validator, terminal, etc.) | All unit tests pass |

### 6.2 SLA table

| Layer | Metric | Target / SLA | Hard gate |
| :--- | :--- | :--- | :--- |
| **Display / pacing** | Refresh interval @ 120 / 90 / 72 Hz | 8.333 / 11.111 / 13.889 ms | Frame overrun > 50% budget flagged; 5 consecutive overruns step down; 72 Hz floor overrun terminates |
| **Motion-to-photon** | X1S warp + prediction | **3.0 ms** nominal; warn > **3.5 ms** | `X1sPredictorConfig.max_extrapolation_ms = 10.0 ms`; `kX1sLatencyExceeded` |
| **Thermal** | SoC temperature | Warning ≥ **42 °C**, throttle ≥ **47 °C** | LOD thresholds scale up to 2.6×; fuel scales down to 0.40× |
| **WASM world frame** | `bxr_frame` (Node host benchmark) | p99 **≤ 50%** budget: ≤ 4,166.67 µs @120, ≤ 5,555.56 µs @90, ≤ 6,944.45 µs @72; mean ≤ budget; **0** over-budget frames | `tools/bench-all-xr.mjs` exit non-zero on any failure |
| **WASM memory** | Post-warm-up linear-memory growth | **+0 pages** (64 KiB each); default ceiling 128 pages (8 MB), hard cap 512 pages (32 MB) | `PROD_STRICT` growth after 30-frame baseline terminates/quarantines; bench requires `growthPages === 0` |
| **WASM fuel** | Per-frame instruction fuel | 4.0M @120 / 5.5M @90 / 7.0M @72; minus thermal scale & 10% headroom | `FUEL_EXHAUSTED`; `FUEL_STARVATION` after 3 consecutive |
| **WASM size** | 9-world bundle | Total gzip **≤ 800 KB**; checked-in baseline 642,353 B gzip / 1,676,235 B raw | `lighthouse-budget.mjs --strict` |
| **ABI validation** | Corrupt frames | 0 clean-frame mutations; sanitize in place | 3 consecutive corrupt frames → quarantine |
| **Culling / LOD** | Packed sphere mask / batch | 64 spheres per `uint64_t`; LOD batch ≤ 256; ±12% hysteresis; cull only when outside both eyes | Unit parity tests C++ ↔ Kotlin |
| **Batching / glass sort** | Instances → batches | 1024 default / 4096 large worlds; 128 default batch cap; deterministic radix sort for additive glass | Overflow counters surfaced (`overflowed()`, `batchOverflowCount`) |
| **Staging / compositor** | Frames in flight / layers | **3 frames in flight**; **≤ 16** hardware layers, 64 registered; luminance ≤ 600 nits × dimming scale; crisp text ≥ 32 PPD − 0.01 | Reject alpha-blend layers, non-black clear, invalid geometry; fallback merge over cap |
| **Kotlin hot path** | GC allocations per frame | **0** in pacer/BVH/atlas/warp-LUT/hand smoother/batch scheduler/audio worklet/terminal feed/diff; snapshot/export only on demand | Unit tests + Android instrumentation/GC logs (e.g. `adb shell dumpsys meminfo`, `Perfetto` Java heap track) |
| **Terminal** | 120 × 36 feed & diff | Overflow-safe CSI params; fast printable-ASCII path; coalesced to next frame (≤ 8.33 ms) | 64 KiB mixed ANSI burst test; no `Int` overflow on large CSI counts |
| **Audio / voice** | Audio ring & cache | Audio callbacks zero-alloc/lock-free; NeuTTS TTFA ~47 ms CPU; phoneme/phrase cache lookup p99 **< 1 ms** | Barge-in drops stale PCM without blocking audio thread; voice latency profiler gates |
| **Web runtime** | Lighthouse budget & frame governor | Score ≥ 95 preflight (current 100/100); adaptive quality holds p95 ≤ 18.5 ms, upgrades < 12 ms with cooldown; jank > 25 ms counted | `lighthouse-budget.mjs --strict`, `perf-regression-gate.mjs`, `perf-monitor` tests |

### 6.3 Checked-in 9-world WASM benchmark baseline

Measured by `tools/bench-all-xr.mjs` (120 warm-up + 500 frames; moving 6DoF head + dual 26-joint hands). Values in µs; frozen in `site/js/wasm-bench-charts.js` as `WASM_BENCHMARK_DATASET` and guarded by `tests/wasm-bench-charts.test.mjs`.

| World | File | Target | Mean µs | p99 µs | p99 gate µs | Raw bytes | Gzip KB | Page growth |
| :--- | :--- | :---: | ---: | ---: | ---: | ---: | ---: | :---: |
| Blood Aura Stage | `blood-aura.wasm` | 120 Hz | 11.5 | 17.2 | 4,166.67 | 273,836 | 102.5 | +0 |
| Aura Pulse | `aura-pulse.wasm` | 120 Hz | 7.7 | 14.2 | 4,166.67 | 162,312 | 62.3 | +0 |
| Aura Cinema | `aura-cinema.wasm` | 90 Hz | 16.1 | 24.5 | 5,555.56 | 263,301 | 98.1 | +0 |
| Aura Zen Garden | `aura-zen.wasm` | 90 Hz | 13.8 | 19.5 | 5,555.56 | 179,163 | 70.9 | +0 |
| Aura Solar Orrery | `aura-solar.wasm` | 90 Hz | 7.6 | 15.0 | 5,555.56 | 143,776 | 58.1 | +0 |
| Aura Beat Grid | `aura-beats.wasm` | 120 Hz | 8.9 | 16.8 | 4,166.67 | 154,247 | 60.2 | +0 |
| Aura Whiteboard 3D | `aura-whiteboard.wasm` | 120 Hz | 7.2 | 11.5 | 4,166.67 | 153,629 | 59.6 | +0 |
| Aura Tabletop Chess | `aura-tabletop.wasm` | 90 Hz | 6.5 | 9.4 | 5,555.56 | 156,425 | 61.4 | +0 |
| Aura Cyber Deck | `aura-cyberdeck.wasm` | 120 Hz | 11.4 | 16.6 | 4,166.67 | 189,546 | 69.2 | +0 |
| **Fleet total** | **9 files** | **5 × 120 Hz · 4 × 90 Hz** | — | — | — | **1,676,235** | **642.4** | **+0** |

> These are **WASM host frame timings in Node** (world logic + ABI adaptation), not device GPU timings. They verify the world side of the 50% budget contract; the native C++20 pipeline, compositor and X1S warp are verified by the C++/Kotlin unit tests plus on-device perfetto/frame pacing telemetry described above.

### 6.4 Regression triage checklist

| Symptom | Likely cause | Where to look |
| :--- | :--- | :--- |
| `bench-all-xr` fails p99 gate | Per-frame allocation, unbounded loop, or host VM preemption spike (tests retry once for VM spikes) | Re-run with `--frames 1000 --json`; inspect world `bxr_frame` pools |
| `growthPages > 0` | World grows a dynamic array/string/map after warm-up | `WasmExecutionGuard` violation log; move allocation to `bxr_boot`; use hidden pools |
| p99 regression in browser only | Main-thread layout/GC or unbounded worker queue | `site/js/renderer-perf.js`/`perf-monitor.js` ring stats; check `wasm-worker-pool.js` back-pressure |
| Frame drops at 120 Hz on device | Thermal throttle, >16 hardware layers, or staging overrun | `SpatialDevInspectorHud` alerts, `FramePacer` report, compositor `fallback_merged_count` |
| Text smeared / double-sampled | Panel rendered through 3D projection instead of native layer, or `< 32 PPD` | Compositor crisp-text check (`texture_width / angular_width_deg`), layer priority/HUD retention |
| Grey slab in passthrough | Material not additive or AR clear/env not black | `AdditiveMaterialCompiler`, ABI validator `kViolationArClearNotBlack`, compositor `rejected_count` |
| Lighthouse gate fails | New JS/CSS/HTML over gzip budget, extra WASM, or render-blocking external script | `node tools/lighthouse-budget.mjs --json`; keep assets local/async |
| `generate-site-manifest --check` fails | `docs/`, `site/js`, or `site/xr` changed without regenerating stats | `node tools/generate-site-manifest.mjs`, review diff, rerun `--check` |

---

**Cross-references:** [SPECS_XREAL_AURA.md](SPECS_XREAL_AURA.md) · [BLOOD_XR_WORLDS_AND_ENGINE.md](BLOOD_XR_WORLDS_AND_ENGINE.md) · [ARCHITECTURE.md](ARCHITECTURE.md) · [SECURITY_AND_VERIFICATION.md](SECURITY_AND_VERIFICATION.md) · [WEB_SHOWCASE_AND_PWA.md](WEB_SHOWCASE_AND_PWA.md) · [VOICE_AI_AGENTIC_ENGINE.md](VOICE_AI_AGENTIC_ENGINE.md) · [PRODUCTIVITY_AND_DEVTOOLS.md](PRODUCTIVITY_AND_DEVTOOLS.md) · [SPATIAL_AUDIO_AND_MEDIA.md](SPATIAL_AUDIO_AND_MEDIA.md)
