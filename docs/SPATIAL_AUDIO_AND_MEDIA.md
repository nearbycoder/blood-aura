# Blood Aura — Spatial Audio & Media Technical Reference (Wave 4)

This document is the engineering reference for **Wave 4** of Blood Aura on **XREAL Aura**: the cinema, picture, 3D stereo, spatial audio, watch-party, multiview, streaming, karaoke and podcast layers delivered on top of the existing Android XR workspace.

- **Hardware constants and additive-optics rules:** [SPECS_XREAL_AURA.md](SPECS_XREAL_AURA.md)
- **IMAX Cinema / Hyper Gaming operator guide & runbooks:** [CINEMA_AND_GAMING.md](CINEMA_AND_GAMING.md)
- **Gestures, radial menu, Puck, additive UI ergonomics:** [GESTURES_AND_UX.md](GESTURES_AND_UX.md)
- **Voice, OpenAI subscription tools, NeuTTS captions:** [VOICE_AND_OPENAI.md](VOICE_AND_OPENAI.md)
- **Blood XR world/game authoring:** [BLOOD_XR_PLUGIN_GUIDE.md](BLOOD_XR_PLUGIN_GUIDE.md)
- **Canonical protocol schema:** [shared/protocol/aura_commands.json](../shared/protocol/aura_commands.json)

> **Conventions.** Angles use Blood Aura's stage convention: azimuth `0°` = ahead, `+90°` = right, `−90°` = left, `±180°` = behind; elevation `+90°` = straight up; `+Z` = forward toward the panel (the native OpenXR host converts to its −Z-forward convention at the boundary). Distances are meters, times are milliseconds unless noted. Items in the tables marked **≈** are illustrative calculations, not hard-coded constants. Wave 4 engines expose Kotlin APIs under `android/core-xr` and `android/feature-workspace`; the web counterparts live under `site/js` and are covered by Node tests.

---

## Contents

1. [Hardware Envelope & Wave 4 Module Map](#1-hardware-envelope--wave-4-module-map)
2. [IMAX Cinema Foundations & Wave 4 Additions](#2-imax-cinema-foundations--wave-4-additions)
3. [HDR10 / HLG → 1050-nit Additive Tone Mapping](#3-hdr10--hlg--1050-nit-additive-tone-mapping)
4. [3D Stereo SBS/OU & IPD / Convergence Calibration](#4-3d-stereo-sbsou--ipd--convergence-calibration)
5. [Bose 10-Band Parametric EQ](#5-bose-10-band-parametric-eq)
6. [6DoF Head-Tracked HRTF](#6-6dof-head-tracked-hrtf)
7. [Early-Reflection Acoustic Rooms](#7-early-reflection-acoustic-rooms)
8. [Watch Party Sync Engine](#8-watch-party-sync-engine)
9. [Lie-Flat Ceiling Cinema Mode](#9-lie-flat-ceiling-cinema-mode)
10. [Sports 4-Box / 6-Box Multiview](#10-sports-4-box--6-box-multiview)
11. [Streaming: Plex, Jellyfin, SMB, WebDAV & Local Queue](#11-streaming-plex-jellyfin-smb-webdav--local-queue)
12. [Karaoke Engine](#12-karaoke-engine)
13. [Podcast & Audiobook Deck](#13-podcast--audiobook-deck)
14. [Integration, Protocol & Voice Surface](#14-integration-protocol--voice-surface)
15. [Performance & Thermal Budgets](#15-performance--thermal-budgets)
16. [Verification & Conformance Tests](#16-verification--conformance-tests)
17. [Troubleshooting Matrix](#17-troubleshooting-matrix)
18. [Related Documents](#18-related-documents)

---

## 1. Hardware Envelope & Wave 4 Module Map

Every constant derives from `AuraHardwareProfile` (`android/core-xr/src/main/kotlin/com/bloodaura/core/hardware/AuraHardwareProfile.kt`), which mirrors [SPECS_XREAL_AURA.md](SPECS_XREAL_AURA.md).

| Subsystem | Hardware limit | Wave 4 consequence |
| :--- | :--- | :--- |
| **Panels** | Dual Sony Micro-OLED, `1920 × 1200`/eye, 16:10, 32 PPD, 4.61M px total | Per-eye viewports are 1920 × 1200; 32 PPD drives overlay sizing and stereo pixel/degree conversions (`Stereo3DTuner.HORIZONTAL_PPD ≈ 31.3`). |
| **Optics** | `70°` diagonal FOV (`61.4° H × 40.7° V`), comfort cone `54° × 34°`, additive `BLEND_ADDITIVE` | `#000000` is transparent; no drop shadows; pure black must stay pure black through HDR tone mapping and LUT grades; all layouts fit the FOV via `CurvedScreenCalculator` / `MultiviewGeometry`. |
| **Luminance & color** | Up to `1050 nits`, 100% sRGB, `ΔE < 3` per device | `AdditiveHdrToneMapper` targets 1050 nits; `CinemaLutPreset` grades preserve zero; output is packed sRGB for panel calibration LUT. |
| **Refresh** | `72 / 90 / 120 Hz` | Cinema / Ceiling / Watch Party at 90 Hz; Sports / Gaming up to 120 Hz; 72 Hz for 24 fps film & battery. |
| **Electrochromic dimming** | 5 levels (`0` clear → `5` blackout) | Drives cinema blackout (5), ambient floor in tone mapping (18 → 0 nits veil), room/scene presets and sleep-timer fade. |
| **Tracking** | X1S (~3 ms motion-to-photon), 6DoF head pose, 26-joint hands | 6DoF HRTF listener pose, neck-posture/ceiling detection, hand/pinch multiview focus & ceiling controls. |
| **Audio out** | Bose open-ear EQ spatial speakers | 10-band parametric EQ + limiter + BS.1770 loudness; 6DoF HRTF panner; first-order early-reflection rooms. |
| **Audio in** | 4-microphone beamforming array | Voice/OpenAI barge-in, sleep/voice-note workflows, karaoke vocal capture (host path). |
| **Compute / I/O** | Snapdragon Reality Elite (48 TOPS NPU), Wi-Fi 6E, BT 5.3, USB-C DP Alt Mode | Real-time DSP in < 3% CPU, multi-stream decode, local network media, DP-In source support. |

### Wave 4 code map

| Domain | Primary module(s) | Platform | Test suite |
| :--- | :--- | :--- | :--- |
| HDR / LUT / ambient floor | `com.bloodaura.core.optics.AdditiveHdrToneMapper.kt` (`HdrColorScience`, `CinemaLutPreset`, `ToneMapSettings`) | `:core-xr` | `AdditiveHdrToneMapperTest` |
| 10-band EQ | `com.bloodaura.core.audio.ParametricEqEngine.kt` (`BiquadCalculator`, `SoftKneeLimiter`, `LoudnessNormalizer`) | `:core-xr` | `ParametricEqEngineTest` + `tests/audio-visualizer.test.mjs` |
| 6DoF HRTF | `com.bloodaura.core.audio.HeadTrackedHrtfPanner.kt` (`HrtfPannerConfig`, `HrtfSpatialFrame`, `PinnaCue`) | `:core-xr` | `HeadTrackedHrtfPannerTest` |
| Acoustic rooms | `com.bloodaura.core.audio.AcousticRoomSimulator.kt` (`RoomPreset`, `EarlyReflectionTapDelayProcessor`) | `:core-xr` | `AcousticRoomSimulatorTest` |
| Neck / ceiling posture | `com.bloodaura.core.ergonomics.NeckPostureMonitor.kt` (`PostureMode`, `CeilingCinemaDetector`, `ScreenReorientationCalculator`, `NeckStrainEstimator`) | `:core-xr` | `NeckPostureMonitorTest` |
| 3D stereo & IPD | `com.bloodaura.workspace.cinema.Stereo3DTuner.kt` (`StereoPackingFormat`, `StereoCalibration`, `Stereo3DTuner`) | `:feature-workspace` | `Stereo3DTunerTest` |
| Reactive ambilight | `.../cinema/ReactiveAmbilightEngine.kt` | `:feature-workspace` | `ReactiveAmbilightEngineTest` |
| Watch Party | `.../media/WatchPartySyncEngine.kt` + `site/js/watch-party-demo.js` | workspace + site | `WatchPartySyncEngineTest`, `tests/watch-party-demo.test.mjs` |
| Sports multiview | `.../media/SportsMultiviewEngine.kt` (`MultiviewLayout`, `MultiviewGeometry`) | `:feature-workspace` | `SportsMultiviewEngineTest` |
| Network / local media | `.../media/MediaServerDiscovery.kt`, `LocalNetworkMediaClient.kt`, `UniversalMediaQueue.kt` | `:feature-workspace` | `MediaServerDiscoveryTest`, `LocalNetworkMediaClientTest`, `UniversalMediaQueueTest` |
| Karaoke | `.../media/SpatialKaraokeEngine.kt` (`LrcParser`, `VocalCancellationFilter`, `RibbonSpatialStyle`) | `:feature-workspace` | `SpatialKaraokeEngine` tests |
| Podcast & audiobook | `.../media/SpatialPodcastAudiobookDeck.kt` (`RssAtomFeedParser`, `RmsSilenceTrimmer`, `GentleSleepTimer`) | `:feature-workspace` | `SpatialPodcastAudiobookDeckTest` |
| Subtitles (adjacent) | `.../voice/subtitles/LiveSubtitleTranslator.kt` | `:feature-voice` | `LiveSubtitleTranslatorTest` |

Existing cinema/audio foundations remain in force: `SpatialCinemaEngine`, `CurvedScreenCalculator`, `CinemaModels`, `SpatialLayoutEngine`, `SpatialAudioRouter`, `MultiWindowAudioMixer` and `xr-engine/cinema/`. See [CINEMA_AND_GAMING.md](CINEMA_AND_GAMING.md).

---

## 2. IMAX Cinema Foundations & Wave 4 Additions

### 2.1 Existing engines and geometry (baseline)

| Component | Path | Responsibility |
| :--- | :--- | :--- |
| `SpatialCinemaEngine` | `android/feature-workspace/.../cinema/SpatialCinemaEngine.kt` | Playback transport (play/pause/seek/chapters), aspect & 3D switching, curvature/seat/screen-size solving, auto dimming (always level 5), ambient backlight, 7.1.4 `BoseSpeakerMatrix`. |
| `CurvedScreenCalculator` | `.../cinema/CurvedScreenCalculator.kt` | Virtual diagonal ↔ physical meters, cylindrical mesh, FOV fit, stereo convergence offset, subtitle placement. |
| `CinemaModels` | `.../cinema/CinemaModels.kt` | Serializable `CinemaSessionState`, `CinemaScreenGeometry`, `Stereo3DLayout` (`NONE`, `SIDE_BY_SIDE`, `OVER_UNDER`), `CinemaAspectRatio` (`16:9`, `21:9`, `2.39:1`, `1.43:1`, `STEREO_3D_SBS` 32:9, `STEREO_3D_OU` 8:9), `TheaterEnvironment`, `CinemaSourcePreset`, `SpatialSpeakerChannel`. |
| `SpatialLayoutEngine` | `.../SpatialLayoutEngine.kt` | `cinema_hero` (hero at azimuth 0°, elevation −2°, radius ≥ 2.6 m; aux panels at −13.5°, yaw ±38°, width ≤ 45% hero, curvature ≤ 20°), `gaming_cockpit`. |
| `CinemaTheaterOverlay` | `.../ui/CinemaTheaterOverlay.kt` | Floating deck: curvature slider, dimming 0–5 + AUTO, ambient glow, subtitles, transport, Bose EQ pills. |
| `SpatialAudioRouter` / `MultiWindowAudioMixer` | `android/core-xr/.../hardware/SpatialAudioRouter.kt`, `.../audio/MultiWindowAudioMixer.kt` | Global volume/EQ/spatial anchors; per-window gain, distance law, gaze bias (+3 dB focused / −4 dB peripheral), voice ducking (−14 dB, 60/320 ms), constant-power pan. |
| Blood XR Cinema stage | `xr-engine/cinema/` | Standalone Blood 0.0.22 stage (`90 Hz`, 9-panel curved screen, 4 environments, hand sliders, `cinema_command`/`cinema_state`). Build: `node tools/build-cinema.mjs`; tested by `tests/aura-cinema.test.mjs`. |

**Geometry constants (`CurvedScreenCalculator`):** virtual diagonal `100–320 in` (IMAX preset `140 in`); curvature `0–55°` (solver accepts up to `60°`, default `42°`); seat distance `1.5–4.5 m` (default `3.2 m`); cylinder segments auto `16 + curve/55 × 32` rounded even, clamped `16–48` (default 32); nominal `EYE_SEPARATION_METERS = 0.064 m`; `COMFORT_FOV_FRACTION = 0.92`; `STEREO_CONVERGENCE_RATIO = 0.92`; subtitle height `1.6°`, elevation limit `15°`, depth pop `0.30 m`.

**Core equations:**

- Arc radius `R = W / θ` (θ in radians; for SBS each eye sees half the sweep via `perEyeCurvatureDeg = curve / horizontalPacking`).
- Stereo convergence offset: `offset = (IPD / 2) · (1 − seat / convergenceDistance)`, clamped `±0.02 m`; negative converges in front of the screen plane.
- `CinemaScreenGeometry` exposes actual angular spans, per-eye dims, convergence offset, FOV fill and edge wrap depth (see `computeGeometry`).

**Mode presets (`switch_mode(mode = "imax_cinema")`):** sets mode `IMAX_CINEMA`, solves `CINEMA_HERO` at radius `3.2 m` / curvature `42°`, lens level `5` (auto dimming off), `90 Hz`, `cinema_bass` EQ, gaming `lowLatencyMode = false`; pinned world panels keep anchors. `switch_mode("hyper_gaming")` uses `gaming_cockpit`, radius `1.8 m`, curvature `30°`, dimming `4`, `120 Hz`, `gaming_footsteps`, `lowLatencyMode = true`. Full preset and DP-In tables live in [CINEMA_AND_GAMING.md](CINEMA_AND_GAMING.md).

### 2.2 `ReactiveAmbilightEngine` (Wave 4)

`.../cinema/ReactiveAmbilightEngine.kt` replaces simple average-color ambient glow with a **32-zone reactive rim** sampled from the active video frame:

- Zone layout: `10` top + `10` bottom + `6` left + `6` right (`ZONE_COUNT = 32`), indexed via `TOP_ZONE_START`, `BOTTOM_ZONE_START`, `LEFT_ZONE_START`, `RIGHT_ZONE_START`.
- Accepts ARGB frame sampling with **black-bar detection** so letterboxed 2.39:1 film does not bleed black into the glow (`DEFAULT_BLACK_BAR_THRESHOLD = 0.05`, `COVERAGE = 0.98`, `MAX_BAR_FRACTION = 0.45`).
- Per-zone smoothing: attack time constant `0.18 s`, release `0.08 s`; brightness capped (`DEFAULT_MAX_LUMINANCE = 0.72`), saturation capped (`0.85`), and **dimming-level attenuation** `0.10` per electrochromic level (`dimmingScaleFor(level)`), default level `5`.
- Outputs packed ARGB zones (`writeZonesArgb` / `zoneArgb`) or float RGB/luma/saturation for additive rendering. It is black-preserving and never introduces opaque fills. The intended cinema hook is `CinemaSessionState.ambientGlowEnabled` / `AmbientBacklightFrame` from `SpatialCinemaEngine` (wired by the integration layer).

### 2.3 Subtitle & accessibility extras

`android/feature-voice/.../subtitles/LiveSubtitleTranslator.kt` adds SRT/WebVTT parsing (`SubtitleParser`), cue sync offset (`clampSyncOffsetMs`), optional `SubtitleTextTranslator` translation, and `NeuTtsAudioDescriptionEmitter` for audio-description cues (`AudioDescriptionMode` / `SubtitleFormat`). It complements `CinemaTheaterOverlay` subtitles and `SIGHTLINE`/voice captions; subtitles remain lower-band, comfort-cone, additive.

---

## 3. HDR10 / HLG → 1050-nit Additive Tone Mapping

### 3.1 Module and pipeline

`AdditiveHdrToneMapper` + `HdrColorScience` (`android/core-xr/src/main/kotlin/com/bloodaura/core/optics/AdditiveHdrToneMapper.kt`) map encoded HDR pixels onto XREAL Aura's 1050-nit additive Micro-OLEDs.

```
encoded HdrColor (BT.2020, PQ or HLG)
  → EOTF decode to absolute BT.2020 linear light (nits):
       PQ_ST2084   : ST 2084 EOTF, 0..10,000 nits
       HLG_ARIB_B67: inverse OETF + BT.2100 OOTF (system gamma 1.2, nominal peak 1000 nits)
  → BT.2020 → linear sRGB matrix + luminance-preserving gamut compression
  → per-channel tone map: ACES/Rainhard curve → exponential soft shoulder at knee (default 0.90)
  → 5-preset cinema LUT grade in linear light (preserves (0,0,0))
  → additive electrochromic ambient-floor shadow lift (level 0..5)
  → sRGB OETF → 8-bit quantize (+0.5 rounding) → opaque ARGB 0xFFRRGGBB
```

Pure black input (`HdrColor(0,0,0)`) always returns `DisplayColor.BLACK` (`0xFF000000`, `#000000`) for every transfer, curve, dimming level and LUT. No dithering or shadow lift is allowed to touch exact zero.

### 3.2 Transfer functions

**PQ (SMPTE ST 2084)** constants in `HdrColorScience`:

```
PQ_M1 = 2610/16384 = 0.1593017578125
PQ_M2 = 2523/4096 × 128 = 78.84375
PQ_C1 = 3424/4096 = 0.8359375
PQ_C2 = 2413/4096 × 32 = 18.8515625
PQ_C3 = 2392/4096 × 32 = 18.6875
```

Decode (`pqEotfNormalized`, `pqEotfNits`):

```
E = E'^(1/m2)
Y = (max(E − c1, 0) / (c2 − c3·E))^(1/m1)      // 0..1 normalized
L_nits = 10000 · Y
```

Anchors: `0.0 → 0 nits`, `0.5 → 92.25 nits`, `0.5081 → 100 nits`, `0.7518 → 1000 nits`, `1.0 → 10,000 nits`. Inverse `pqOetfFromNits` is provided for test and metadata round-trips.

**HLG (ARIB STD-B67 / BT.2100)** constants `HLG_A = 0.17883277`, `HLG_B = 0.28466892`, `HLG_C = 0.55991073`, `HLG_SYSTEM_GAMMA = 1.2`, `HLG_NOMINAL_PEAK_NITS = 1000.0`:

```
hlgInverseOetf(s) = s²/3                                for s ≤ 0.5
                  = (exp((s − C)/A) + B)/12             for s > 0.5
Y_s = 0.2627·R_s + 0.6780·G_s + 0.0593·B_s              // BT.2020 luma
scale = peakNits · Y_s^(systemGamma − 1)
display RGB nits = scene RGB · scale
```

`hlgEotfNits(r,g,b,peakNits = settings.hlgPeakNits)` returns absolute nits. `hlgOetf` / `hlgSignalFromNits` provide the inverse path. `peakNits` for HLG defaults to `1000`, separate from the display `peakNits` (1050).

### 3.3 BT.2020 → sRGB and gamut compression

BT.2020 → linear sRGB (D65) matrix used in `bt2020ToSrgbLinear`:

```
[ 1.6604910  −0.5876411  −0.0728499 ]
[ −0.1245505  1.1328999  −0.0083494 ]
[ −0.0181508  −0.1005789  1.1187297 ]
```

`gamutMapToSrgbLinear` preserves luminance for out-of-gamut colours. If the minimum mapped channel is negative:

```
luma = 0.2126·r + 0.7152·g + 0.0722·b        // Rec.709 luminance
t    = clamp(luma / (luma − minChannel), 0, 1)
out  = luma + t · (mapped − luma)            // non-negative, same luminance
```

If luminance is `≤ 0`, it returns black. Out-of-gamut colours desaturate toward neutral instead of hue-shifting or clipping hard.

### 3.4 Tone curves and exponential soft shoulder

`ToneMapSettings` defaults: `transfer = PQ_ST2084`, `curve = ACES_FILMIC`, `dimmingLevel = 2`, `preset = REFERENCE_D65`, `peakNits = 1050.0` (clamped `100..4000`), `kneeStart = 0.90` (clamped `0.5..0.98`), `hlgPeakNits = 1000.0`.

For linear nits `L`, `x = min(L / peakNits, 1e6)`:

```
ACES_FILMIC:  aces(x) = x·(2.51x + 0.03) / (x·(2.43x + 0.59) + 0.14)
              curved  = aces(x) / aces(1.0)             // aces(1) = 0.8037975…
REINHARD:     curved  = 2x / (1 + x)                   // toe-extended Reinhard
```

Then the `C¹` exponential shoulder with `k = kneeStart` (default `0.90`):

```
f(v) = v                                              , v ≤ k
f(v) = k + (1 − k)·(1 − exp(−(v − k)/(1 − k)))        , v > k
L_out = f(curved) · peakNits                          // ∈ [0, peakNits]
```

Reference mapping at full brightness (peak = 1050 nits, knee = 0.90; computed from the actual curves):

| Content (nits) | ACES Filmic out | Reinhard out |
|---:|---:|---:|
| 0 | 0 | 0 |
| 50 | 53.6 | 95.5 |
| 100 | 153.4 | 182.6 |
| 203 | 377.3 | 340.2 |
| 500 | 784.1 | 677.4 |
| 756 | 947.1 | 879.1 |
| 1000 | 1006.0 | 1000.7 |
| 2000 | 1039.6 | 1048.3 |
| 4000 | 1045.1 | 1049.9 |
| 10000 | 1047.0 | 1050.0 |

The normalized filmic curves lift the low/mid tones (ACES more strongly than Reinhard) and the shoulder rolls highs toward 1050 nits asymptotically, so 1000-nit HDR speculars do not clip flat. `peakNits` is under caller control (e.g. coupled to `set_display_brightness` or mode); lowering it compresses the whole curve proportionally.

### 3.5 Cinema LUT presets (black-preserving linear grades)

`CinemaLutPreset(displayName, description, exposureStops, contrast, saturation, redGain, greenGain, blueGain)` grades the already-tone-mapped normalized RGB. All operations are multiplicative or zero-fixing (`x + amount·x·(1−x)·(2x−1)` contrast, luminance-preserving saturation, soft-clipped exposure with `SOFT_CLIP_KNEE = 0.85`), so zero maps to zero.

| Preset | Exposure stops | Contrast | Saturation | R / G / B gain | Character |
| :--- | :---: | :---: | :---: | :---: | :--- |
| `REFERENCE_D65` | 0.00 | 0.00 | 1.00 | 1.00 / 1.00 / 1.00 | Exact identity; matches the tone mapper (default). |
| `IMAX_VIVID` | +0.15 | 0.32 | 1.22 | 1.02 / 1.00 / 0.98 | Larger-format punch, deeper contrast, rich saturation. |
| `WARM_NIGHT` | −0.35 | 0.12 | 0.90 | 1.08 / 1.00 / 0.80 | Low-blue evening grade for dim rooms. |
| `DAYLIGHT_PUNCH` | +0.40 | 0.30 | 1.14 | 0.97 / 1.00 / 1.06 | High-key cool grade for bright ambient spaces. |
| `MONOCHROME_NOIR` | −0.05 | 0.55 | 0.00 | 1.00 / 1.00 / 1.04 | High-contrast cool silver monochrome. |

`grade()` returns `REFERENCE_D65` inputs unchanged (`isNeutral` fast path); everything else is clamped to `0..1`.

### 3.6 Additive ambient-floor model (electrochromic dimming)

Because open visor levels leave ambient veiling light in the background, near-black shadows can vanish on clear passthrough levels. `HdrColorScience.ambientFloorNits(dimmingLevel)` returns a monotonic non-increasing floor:

| Dimming level | Mode | Ambient floor (nits) |
| :---: | :--- | :---: |
| 0 | Clear Passthrough | 18.0 |
| 1 | Light Tint | 9.5 |
| 2 | Command Center (default) | 4.5 |
| 3 | Focus | 2.0 |
| 4 | Gaming | 0.8 |
| 5 | Cinema Blackout | 0.0 |

`applyAmbientFloor(nits, floor, shadowKnee = 32.0)` lifts only near-black content while preserving exact zero and leaving highlights unchanged:

```
t = 1 − nits / 32.0                       // 0..1
out = nits + floor · t²                   // for 0 < nits < 32
out = nits                                // for nits ≥ 32
out = 0                                   // for nits ≤ 0 (NaN-safe)
```

At level 5 the floor is zero, so Cinema Blackout is untouched and pure black stays transparent. Use lower dimming levels only for HUDs/bright-room content; for HDR film prefer level 5 with peak 70–100%.

### 3.7 Output packing, settings and API

`AdditiveHdrToneMapper` API: `settings` (`ToneMapSettings`), `update { }`, `setPreset(CinemaLutPreset)`, `setDimmingLevel(0..5)`, `setTransfer(HdrTransferFunction)`, `setToneCurve(ToneMappingCurve)`, `map(HdrColor, transfer?) → DisplayColor`, `map(r,g,b,transfer?)`, `mapToArgb(...)`. `DisplayColor.toArgb()` returns `0xFFRRGGBB`; `toHex()` returns `#RRGGBB` (black = `#000000`). Non-finite/blank inputs are sanitized to 0; NaN never propagates.

**Integration notes.** The mapper consumes absolute-nits linear light after EOTF, so the host media adapter is responsible for HDR signaling: PQ/HLG transfer flag, BT.2020 primaries, and (for HDR10/HDR10+ masters) using `MaxCLL`/mastering-display max to choose a sensible `peakNits` and, if desired, scaling content relative to a 1000- or 4000-nit reference before `map()`. Never double-tone-map provider-rendered DRM `SurfaceView` layers. The mapper's static curve + LUT + ambient floor is deterministic and unit-tested (PQ anchors, HLG, gamut compression, LUT zero preservation, ambient floors, monotonicity, clamping).

**Web/showcase:** `site/js/audio-visualizer.js` visualizes the 10-band EQ and 32-band spectrum (Section 5); HDR mapping is native-Kotlin only.

---

## 4. 3D Stereo SBS/OU & IPD / Convergence Calibration

### 4.1 Formats and detection

`Stereo3DTuner.kt` (`com.bloodaura.workspace.cinema`) generalizes the baseline `Stereo3DLayout` into `StereoPackingFormat`:

| Format | Packing | Half-res? | Multi-view? | Per-eye UV crop |
| :--- | :---: | :---: | :---: | :--- |
| `MONO` | 1×1 | no | no | full frame |
| `FULL_SBS` | 2×1 horizontal (`3840×1200` native) | no | no | L: `u 0..0.5`; R: `u 0.5..1` |
| `HALF_SBS` | 2×1 packed into single-width raster (each eye 960×1200 at 1920 canvas → stretched to 16:9) | yes | no | same UV halves |
| `FULL_OU` | 1×2 vertical (`1920×2400` native) | no | no | L: `v 0..0.5` (top); R: `v 0.5..1` |
| `HALF_OU` | 1×2 squeezed into single-height raster | yes | no | same UV halves |
| `MV_HEVC_DUAL` | two independent multi-view HEVC layers, no spatial packing | no | yes | full frame per stream (two streams) |

Helpers: `uvCrop(format, eye, swapEyes)` (swap exchanges which half/stream each eye receives), `uvCropPair(format, swapEyes)`, `streamIndexFor`, `pixelCrop(format, eye, swapEyes, frameW, frameH)`.

**Automatic detection** (`detectFormat(fileName, width, height, multiViewHevc)` / `detectFormatFromText(text)`):

- Explicit filename tokens win: `HSBS`/`HALFSBS`/`HALF SBS` → `HALF_SBS`; `FSBS`/`FULLSBS`/`FULL SBS` → `FULL_SBS`; `HOU`/`HALFOU` → `HALF_OU`; `FOU`/`FULLOU` → `FULL_OU`; `MVHEVC`/`MULTIVIEW`/`MVC`/`MV HEVC` → `MV_HEVC_DUAL`; `MONO`/`MONOSCOPIC`/`2D` → `MONO`. Confidence `0.97` (multi-view `1.0`).
- Generic `SBS`/`SIDEBYSIDE` or `OU`/`OVERUNDER`/`TOPBOTTOM`: disambiguated with the parsed resolution (`WIDTHxHEIGHT`, also `×`) — full-SBS if `W/H ≥ 2.4`; full-OU if `width < height`; otherwise half. Confidence `0.9` (explicit full match), `0.85` (half), `0.6` (no resolution).
- Resolution-only heuristics: double-width → `FULL_SBS` (`0.8`); double-height/tall → `FULL_OU` (`0.8`); single-view → `MONO` (`0.7`); no metadata → `MONO` (`0.4`).

Other metadata sources (`Plex`/`Jellyfin` 3D flags, Matroska `StereoMode`, filenames) are normalized by the workspace into a `StereoPackingFormat` before presentation. Unsupported packings (checkerboard, anaglyph, row-interleaved) must not be sampled as SBS/OU; fall back to 2D with a visible "unsupported 3D packing" notice. See `MediaServerDiscovery.Stereo3dLayout` (`NONE/SBS/OU/MVC/OTHER`) for library metadata.

### 4.2 Calibration model

`StereoCalibration` fields with defaults and sanitizer (`Stereo3DTuner.sanitizeCalibration`):

| Field | Default | Legal range |
| :--- | :---: | :--- |
| `ipdMm` | `63.0` | `52 .. 78` (NaN → default) |
| `convergenceMeters` | `3.2` | `0.3 .. 20.0` |
| `depthGain` | `1.0` | `0.0 .. 2.0` |
| `swapEyes` | `false` | boolean |
| `subtitlePopoutMeters` | `0.35` | `0.0 .. 2.5` |

Other limits: screen distance `0.5 .. 12.0 m` (default 3.2); target depth `0.25 .. 500 m`; comfort disparity limit `MAX_COMFORT_DISPARITY_DEG = 1.2°`; `HORIZONTAL_PPD = 1920 / 61.4 ≈ 31.27 px/°` (`maxComfortParallaxPixels ≈ 37.5 px` at ±1.2°).

**Vergence and disparity equations**:

```
θ(d)        = 2 · atan(IPD / (2d))                                         // degrees
apparent    = θ(convergence) + signedGain · (θ(targetDepth) − θ(convergence))
signedGain  = swapEyes ? −depthGain : depthGain
disparity   = apparent − θ(screenDistance)
```

Positive disparity = **crossed** (target appears nearer than the screen plane); negative = **uncrossed** (behind the screen plane); zero = target lies on the convergence plane as seen on the screen. Set `depthGain = 0` to flatten 3D, `swapEyes` to invert depth if L/R is reversed.

**Comfort functions:**

- `validateComfort(calibration, targetDepthMeters, screenDistance)` returns `StereoComfortValidation`: accommodation angle `θ(screen)`, vergence, signed/absolute disparity, limit, excess, `isComfortable = |disparity| ≤ 1.2°`, direction (`CROSSED`/`UNCROSSED`/`ZERO`), and a safe `suggestedDepthGain`.
- `comfortZone(calibration, screenDistance)` returns the apparent depth window inside ±1.2° of the screen vergence; `sourceComfortRange` maps that back through convergence and depth gain to the **source-content** depth range that stays comfortable (or `StereoDepthRange.Empty`).
- `clampDepthGainToComfort` lowers only `depthGain` until a specific target depth lands in budget; `enforceComfort` clamps convergence into the comfort zone (with `CONVERGENCE_SAFETY_MARGIN_DEG = 0.02°`), clamps depth gain for a target if supplied, and clamps subtitle pop-out to `safeSubtitlePopoutMeters`.
- Subtitle depth: `subtitleDepthMeters = max(screen − subtitlePopout, 0.25 m)`; `validateSubtitleComfort` checks the pop-out against the same ±1.2° budget; `maxComfortableSubtitlePopoutMeters` and `safeSubtitlePopoutMeters` bound it.

Default calibration (`63 mm`, convergence = screen = 3.2 m) yields zero structural disparity at the screen and 1.128° vergence at 3.2 m. The baseline `CurvedScreenCalculator` uses a 64 mm nominal eye separation for geometry; `Stereo3DTuner` owns the user-adjustable IPD (52–78 mm) for disparity math, while `CurvedScreenCalculator.stereoConvergenceOffsetMeters` supplies the baseline screen UV shift.

### 4.3 Calibration workflow & comfort guidance

1. **Pick the format.** Auto-detect first (filename/container). If the picture is stacked/split incorrectly, set `FULL_SBS`, `HALF_SBS`, `FULL_OU`, `HALF_OU`, or `MV_HEVC_DUAL` manually in the player's **3D** display options while paused. Auto-detect never overrides an explicit user choice.
2. **Fix L/R inversion.** If backgrounds pop out and faces look sunken, toggle `swapEyes`. This flips both the UV crop mapping and the sign of `depthGain`, so depth inverts cleanly.
3. **Set IPD.** Use `63 mm` default, or your optician/measured IPD in `52–78 mm`. Mis-set IPD changes depth scale subtly (not gross double vision) and shifts the comfort window.
4. **Set convergence.** Start with convergence equal to the screen distance (default 3.2 m = screen plane) for zero structural disparity. Move convergence closer only if you want the action biased toward pop-out; `enforceComfort` pulls it back into the ±1.2° zone if needed.
5. **Tune depth gain & subtitle pop-out.** `depthGain` scales content depth around the convergence plane (`0–2`). Floating subtitles default to `0.35 m` in front of the screen; `safeSubtitlePopoutMeters` reduces this if it would exceed the comfort budget.
6. **Keep curvature modest for heavy 3D.** `18°–30°` is generally more comfortable than `42°` for strong SBS/OU parallax; call `arrange_workspace("cinema_hero", curvatureDeg = 24)` or use `Stereo3DTuner`'s comfort validation before a long session.
7. **Keep the hero ≥ 3.0 m**, at 90 Hz, Direct Play (HEVC/AV1) to avoid frame drops; pause before switching layout/curvature/mode so both eyes never show mismatched frames.
8. **Take breaks** every 20–30 minutes of 3D; stop if eye strain, headache or nausea occurs (switch to 2D, lower brightness, flatten curvature). Do not stack floating subtitles inside strong 3D if edges fight for focus; prefer the lower aux panel.

### 4.4 Integration notes

- `SpatialCinemaEngine.setStereo3dEnabled(enabled, layout)` / `setStereoLayout` / `setAspectRatio` remain the player-facing aspect/stereo switches; the expansion pass maps each per-eye UV pair through the active `StereoCalibration` (`ipdMm`, `convergenceMeters`, `depthGain`, `swapEyes`, `subtitlePopoutMeters`) and renders per-eye view matrices at `±IPD/2` in the host (`setStereoEyes` / `bxr_frame` views).
- The surface layer should consume `StereoUvPair` / `StereoPixelRect`, use the luminance-aware scaling for half-resolution formats, and leave 16:9 window-boxing inside the 16:10 panel pure black (transparent additive).
- Store per-title calibration profiles (`ipdMm`, `convergenceMeters`, `depthGain`, `swapEyes`, `subtitlePopoutMeters`, format) alongside media resume data; keep local preferences local in Watch Party.

---

## 5. Bose 10-Band Parametric EQ

### 5.1 Engine contract (`ParametricEqEngine`)

`com.bloodaura.core.audio.ParametricEqEngine` replaces the coarse 5-region `EqProfile` shape with a true **10-band RBJ biquad cascade**, soft-knee limiter and ITU-R BS.1770 loudness normalization for the open-ear Bose speakers.

| Band | Frequency | Filter shape | Q |
| :---: | :---: | :--- | :---: |
| 0 | 31 Hz | low shelf | 0.707 |
| 1 | 62 Hz | peaking | 1.0 |
| 2 | 125 Hz | peaking | 1.0 |
| 3 | 250 Hz | peaking | 1.0 |
| 4 | 500 Hz | peaking | 1.0 |
| 5 | 1 kHz | peaking | 1.1 |
| 6 | 2 kHz | peaking | 1.2 |
| 7 | 4 kHz | peaking | 1.2 |
| 8 | 8 kHz | peaking | 1.1 |
| 9 | 16 kHz | high shelf | 0.707 |

- Sample rate: `48 kHz` default; clamped `8000 .. 192000 Hz`; changing it redesigns all coefficients and resets filter state.
- Manual band gain range: `−12 .. +12 dB` (non-finite → 0 dB). Design layer (`BiquadCalculator`) accepts gain `±24 dB`, Q `0.1 .. 20.0`, frequency `10 Hz .. 0.45·fs`, shelf slope `0.1 .. 1.5` (default 1.0).
- Preset changes, band edits and sample-rate changes redesign coefficients and **reset affected filter state**, so no stale transient leaks into the new curve. Manual gains matching a built-in curve re-select that preset; otherwise `presetName == "CUSTOM"`.
- Threading: non-thread-safe by design; configure on control thread before handing blocks to the audio thread. `processBlock` is zero-allocation; non-finite inputs and states are sanitized to finite zeros.
- Signal path per block: 10 biquads (Direct Form II Transposed, `Double` state) → (optional) loudness makeup → soft-knee limiter (`limiterEnabled = true`).

### 5.2 Filter design (RBJ Audio EQ Cookbook)

`A = 10^(dBgain/40)`, `ω0 = 2π·f0/fs`, `α = sin(ω0)/(2Q)` for peaking; shelves use shelf slope `S` in `α = sin(ω0)/2 · sqrt((A + 1/A)(1/S − 1) + 2)`.

**Peaking:**

```
b0 = 1 + αA        b1 = −2cos ω0        b2 = 1 − αA
a0 = 1 + α/A       a1 = −2cos ω0        a2 = 1 − α/A
```

**Low shelf:**

```
b0 =   A[(A+1) − (A−1)cos ω0 + 2√A α]
b1 = 2 A[(A−1) − (A+1)cos ω0]
b2 =   A[(A+1) − (A−1)cos ω0 − 2√A α]
a0 =     (A+1) + (A−1)cos ω0 + 2√A α
a1 = −2[(A−1) + (A+1)cos ω0]
a2 =     (A+1) + (A−1)cos ω0 − 2√A α
```

**High shelf:**

```
b0 =   A[(A+1) + (A−1)cos ω0 + 2√A α]
b1 = −2A[(A−1) + (A+1)cos ω0]
b2 =   A[(A+1) + (A−1)cos ω0 − 2√A α]
a0 =     (A+1) − (A−1)cos ω0 + 2√A α
a1 = 2[(A−1) − (A+1)cos ω0]
a2 =     (A+1) − (A−1)cos ω0 − 2√A α
```

Coefficients are normalized by `a0` and stored in `BiquadCoefficients` (`b0,b1,b2,a1,a2`). `coefficients(band)` returns the normalized set; `responseDbAt(hz)` sums the exact digital transfer-function magnitude of all 10 bands at a frequency in Hz (above Nyquist evaluated at Nyquist), giving the composite EQ curve.

Per-sample DF2T:

```
y   = b0·x + s1
s1  = b1·x − a1·y + s2
s2  = b2·x − a2·y
```

### 5.3 Curated 10-band presets (gain in dB)

`ParametricEqPreset` gains for bands 0..9 (31, 62, 125, 250, 500, 1k, 2k, 4k, 8k, 16k Hz):

| Band (Hz) | `BOSE_OPEN_EAR_COMP` | `IMAX_SUB_PUNCH` | `GAMING_FOOTSTEPS` | `VOICE_PRESENCE` | `FLAT_REFERENCE` |
| :---: | :---: | :---: | :---: | :---: | :---: |
| 31 | +4.0 | **+6.0** | +1.0 | −2.0 | 0 |
| 62 | +3.0 | **+5.0** | +1.0 | −2.0 | 0 |
| 125 | +1.5 | **+2.5** | −1.0 | −1.0 | 0 |
| 250 | 0.0 | −2.0 | **−2.5** | −0.5 | 0 |
| 500 | −0.5 | −1.0 | −2.0 | 0.0 | 0 |
| 1k | −0.5 | 0.0 | 0.0 | **+2.0** | 0 |
| 2k | −1.5 | 0.0 | **+2.0** | **+3.0** | 0 |
| 4k | −1.0 | +0.5 | **+4.0** | **+2.5** | 0 |
| 8k | +1.0 | +1.0 | +3.0 | +1.5 | 0 |
| 16k | +2.5 | +1.5 | +1.5 | +0.5 | 0 |

Default preset is `BOSE_OPEN_EAR_COMP` (display "Bose Open-Ear Comp"): restores unsealed sub-bass, softens the 2–4 kHz nasal region and lifts air. `IMAX_SUB_PUNCH` is the cinema curve (deep LFE shelf + 62 Hz punch, −2 dB mud cut at 250 Hz). `GAMING_FOOTSTEPS` scoops low-mids and lifts 2–5 kHz. `VOICE_PRESENCE` is speech-forward. `FLAT_REFERENCE` is all zeros, bit-transparent.

**Legacy protocol names.** `SpatialAudioRouter.PROFILES` and `site/js/spatial-audio.js` retain the existing four protocol/EQ IDs (`bose_spatial`, `cinema_bass`, `gaming_footsteps`, `voice_clarity`) for `audio_control` and mode presets; the intended integration mapping is `bose_spatial → BOSE_OPEN_EAR_COMP`, `cinema_bass → IMAX_SUB_PUNCH`, `gaming_footsteps → GAMING_FOOTSTEPS`, `voice_clarity → VOICE_PRESENCE`. The legacy `EqProfile` also carries `widenerMix` (0.55, 0.70, 0.85, 0.25) used by spatial widening/mixing; the parametric engine itself is a pure 10-band EQ + limiter + loudness stage.

### 5.4 Limiter and loudness normalization

- **`SoftKneeLimiter`:** default threshold `−1.0 dBFS` (range −24..0), knee `4.0 dB` (range 0..24), ceiling `10^(threshold/20)`. Below `threshold − knee/2` it is transparent; across the knee it blends smoothly, and above threshold it clamps to the ceiling; NaN input → 0. `applyInPlace(buffer, offset, length)` is zero-allocation.
- **`LoudnessNormalizer`:** ITU-R BS.1770-4 integrated loudness with K-weighting (48 kHz prototype re-derived for each sample rate): +4 dB high shelf (~1681 Hz) + RLB high-pass (~38 Hz), 400 ms blocks with 100 ms hop (`BLOCK_SECONDS = 0.4`, `HOP_SECONDS = 0.1`), `−0.691` LUFS offset, absolute gate `−70 LUFS`, relative gate `−10 LU`. Output clamped; default target `−16 LUFS`, configurable `−40..−5`; makeup gain limited to max boost `+12 dB` (range 0..24) and max cut `−12 dB` (range 0..24).
- **`processBlockNormalized`:** runs EQ → measures integrated LUFS → applies `gainForTarget` tied to `targetLufs`/`maxLoudnessBoostDb`/`maxLoudnessCutDb` → resets state → limiter; returns the applied linear gain (`1` for empty/silent blocks). Use it for podcast/voice/karaoke buses targeting −16 LUFS; raw media uses `processBlock`.

### 5.5 Web visualizer & EQ lab

`site/js/audio-visualizer.js` (tested by `tests/audio-visualizer.test.mjs`) mirrors the EQ model for the GitHub Pages showcase:

- 10 bands `[32, 64, 125, 250, 500, 1k, 2k, 4k, 8k, 16k] Hz`, `Q = 1.41`, sample rate 48 kHz, gain range `−12 .. +12 dB`; `evaluateEqCurveDb` / `sampleEqCurveDb` compute the exact RBJ peaking composite magnitude response.
- 32-band additive spectrum from 20 Hz to 20 kHz (`SPECTRUM_BANDS = 32`, deterministic `generateSyntheticSpectrum(timeSec, { seed, energy })`); bars and the draggable EQ curve share a 20 Hz–20 kHz log-frequency axis (`frequencyToX`, `xToFrequency`, `dbToY`, `yToDb`).
- `BOSE_EQ_PRESETS` provides `flat`, `bose_spatial`, `cinema_bass`, `gaming_footsteps`, `voice_clarity`, and `custom` with aliases (`bass`, `gaming`, `voice`, …). Selecting a preset pushes it into `spatialAudio.setEqPreset()` and the Audition button calls `spatialAudio.playModeShift(mode)`. Palette: additive crimson/cyan glow, no opaque background fills; `mountAudioVisualizer(containerEl, { spatialAudio })` returns a cleanup/destroy handle.

---

## 6. 6DoF Head-Tracked HRTF

### 6.1 Model and API

`com.bloodaura.core.audio.HeadTrackedHrtfPanner` implements a **parametric 6DoF spherical-head HRTF** tuned for the Bose open-ear speakers at 48 kHz. It is not a measured convolution dataset; it computes ITD, frequency-dependent ILD, pinna elevation/front-back cues, inverse-distance attenuation and air absorption per source using pure math (zero allocation beyond `HrtfSpatialFrame` outputs; exact bounded values).

Inputs:

- `HrtfListener(positionMeters: Vec3, orientation: HeadQuaternion)` — head pose in world space; identity default.
- `HrtfSoundSource(id, positionMeters, gain = 1f, muted = false)` — world-anchored mono source; `gain` clamped `[0, 4]`, muted zeroes output gains while still reporting spatial fields.
- `HrtfPannerConfig` defaults:

| Parameter | Default | Role |
| :--- | :---: | :--- |
| `sampleRateHz` | `48000` | ITD sample conversion |
| `headRadiusMeters` | `0.0875` | Woodworth-Schlosberg ITD |
| `speedOfSoundMetersPerSecond` | `343` | ITD & path timing |
| `referenceDistanceMeters` | `1.0` | 0 dB distance reference |
| `minDistanceMeters` / `maxDistanceMeters` | `0.25` / `100` | Effective distance clamp |
| `maxIldDb` | `14.0` | Max high-frequency head-shadow ILD at 90° |
| `ildCornerHz` | `2400` | ILD shadow corner (`(f/fc)²/(1+(f/fc)²)`) |
| `frontHighShelfDb` / `rearHighShelfDb` | `+1.0` / `−4.5` | Front/back high shelf |
| `elevationHighShelfDb` | `+4.0` | Elevation-driven high shelf |
| `rearLowShelfDb` | `+1.8` | Rear warmth low shelf |
| `pinnaNotchMinHz` / `pinnaNotchMaxHz` | `4500` / `10500` | Elevation-dependent pinna notch range |
| `pinnaNotchDepthDb` | `6.0` | Notch depth |
| `airAbsorptionLow/Mid/HighDbPerMeter` | `0.01 / 0.06 / 0.30` | Excess air absorption beyond reference distance |

Frequency bands (`HrtfFrequencyBand`): `LOW = 500 Hz`, `MID = 2000 Hz`, `HIGH = 8000 Hz`.

Methods: `toHeadLocal(listener, worldPosition)` → ear-local offset `q⁻¹·(p_source − p_listener)`; `computeItdMicroseconds(localDirection)`; `computeIldDb(frequencyHz, localDirection)`; `pan(listener, source) → HrtfSpatialFrame`; `panAll(listener, sources)`.

### 6.2 Geometry and cues

1. **Head-local direction:** rotate world offset by inverse head quaternion → `(dx, dy, dz)` with +X right, +Y up, +Z forward. `azimuth = atan2(dx, dz)` (normalized `[-180, 180]`, `-180 → 180`), `elevation = atan2(dy, sqrt(dx²+dz²))`, lateral angle `θ = asin(dx)` (`[-90°, +90°]`).
2. **ITD (Woodworth-Schlosberg):** with `a = 0.0875 m`, `c = 343 m/s`:
   `ITD = (a/c)·(|θ| + sin|θ|)`; positive when the source is to the right (right ear leads, **left ear delayed**). `leftDelaySamples = ITD·fs` when positive; `rightDelaySamples = |ITD|·fs` when negative. Max `≈ ±255 µs` at ±90°. `computeItdMicroseconds` accepts a head-local direction and derives `θ = asin(x̂)`.
3. **ILD (frequency-dependent head shadow):** right-minus-left level in dB, positive for right-side sources:
   `ILD(f) = maxIldDb · [ (f/fc)² / (1 + (f/fc)²) ] · x_hat`, `fc = 2400 Hz`.
   Evaluated at 500 Hz, 2 kHz, 8 kHz: near-zero bass ILD, up to 14 dB high-frequency shadow at lateral ±90°. Left/right band gains split symmetrically `common ± ILD/2`.
4. **Pinna spectral cues** (`PinnaCue` in each frame):
   - `lowShelfGainDb = rearLowShelfDb · max(0, −dz)` (warmth behind)
   - `elevationHighShelfDb = elevationHighShelfDb · dy`
   - `frontBackHighShelfDb = dz ≥ 0 ? frontHighShelfDb·dz : rearHighShelfDb·(−dz)`
   - `notchFrequencyHz = 4500 + (10500 − 4500)·(dy + 1)/2` (rises with elevation)
   - `notchDepthDb = −pinnaNotchDepthDb`
   Low shelf is folded into the low-band gain; high shelves into the high-band gain; the pinna notch is returned as metadata for the renderer/EQ to apply at `notchFrequencyHz` with `notchDepthDb`.
5. **Distance & air absorption:** effective distance clamps `[min, max]`; inverse-distance `20·log10(1.0 / d_eff)` dB; excess air absorption beyond the 1.0 m reference: `−airDbPerMeter·max(0, d_eff − 1.0)` for each of LOW/MID/HIGH (`0.01/0.06/0.30 dB/m` at defaults).
6. **Combined band gains:** `lowGainDb = invDist + airLow + lowShelf`; `midGainDb = invDist + airMid`; `highGainDb = invDist + airHigh + highShelf`; each ear = `common ± ILD/2`; converted `10^(dB/20) × sourceGain`, clamped to `[−120, +48] dB` before conversion. Invalid/zero listener or non-finite source returns a silent invalid frame (`isValid = false`); zero-length direction defaults to forward.

Each `HrtfSpatialFrame` reports: validity, local direction, azimuth/elevation/lateral angle, raw & effective distance, ITD µs & samples, left/right delay samples, `ildLowDb/ildMidDb/ildHighDb`, `pinna`, `inverseDistanceGainDb`, `airAbsorptionLow/Mid/HighDb`, and six linear band gains (`lowLeftGain…highRightGain`) with helpers `leftGain(band)`, `rightGain(band)`, `ildDb(band)`, `airAbsorptionDb(band)`, `isSilent`.

### 6.3 Pipeline integration and tuning

- **Anchor world-space sources** at window/speaker poses (`SpatialAudioAnchor`, `SpatialSpeakerChannel.position`, or multiview tile poses). Each audio callback updates the listener from the latest X1S/OpenXR head pose (stabilized with `OneEuroFilter3D`), calls `pan` / `panAll`, then applies the returned per-band gains and delay taps (fractional delay) in the host mixer before the 10-band master EQ/limiter (Section 5). Spatialized reflections from Section 7 use the same listener pose.
- **Open-ear reality:** because the Bose speakers are unsealed, the listener hears both HRTF cues and real-room crosstalk. Keep `maxIldDb` moderate (`14 dB` default) and rely on head tracking, ITD and early reflections for externalization; do not add aggressive ILD > 20 dB or artificial "sealed" bass boost. For the `stereo_broad` fallback, reduce ILD/ITD scaling in the host mixer.
- **Latency:** head-pose update → audio block ≤ 10 ms target (X1S ~3 ms + 128-sample block 2.67 ms + output). Predictor/lookahead (8–12 ms) belongs to the host pose supplier; on tracking loss freeze the last valid pose/fade rather than snapping to origin.
- **6DoF behavior:** because sources are world-anchored, moving/rotating the head changes `d` and HRTF continuously (natural parallax). `spatialAnchorAudio = false` in `SpatialAudioRouter` head-locks audio. `recenter_space` resets world yaw.
- **Tests (`HeadTrackedHrtfPannerTest`):** ITD formula & sign at left/right, Woodworth anchors, ILD monotonicity/shadow formula, elevation/front-back pinna cues, head quaternion transform & listener translation, distance/air-absorption law, source gain clamp/mute, invalid-input silence, panAll ordering.

---

## 7. Early-Reflection Acoustic Rooms

### 7.1 Image-source simulator (`AcousticRoomSimulator`)

`com.bloodaura.core.audio.AcousticRoomSimulator` solves **first-order early reflections** in a rectangular shoebox room for Bose open-ear theater immersion.

- Room coordinates: `x ∈ [0, width]` (left → right), `y ∈ [0, height]` (floor → ceiling), `z ∈ [0, depth]` (front → back). Listener default = centered at `(W/2, min(1.5, 0.45·H), D/2)`; default source = centered at `z = 0.3·D`, same ear height. Invalid/outside positions throw `IllegalArgumentException`.
- Six walls (`RoomWall`): `FLOOR`, `CEILING`, `LEFT`, `RIGHT`, `FRONT`, `BACK`. For each wall the source is mirrored across the plane; exact path = straight line from image source to listener; delay `τ = path / c` (absolute from source emission, **not** relative to direct sound); reflection point = ray/plane intersection; azimuth relative to listener with 0° ahead, +90° right, ±180° behind; equal-power pan `pan ∈ [−1, 1]` derived from azimuth.
- **Reflection gain:** `attenuationGain = sqrt(1 − absorption) / pathLengthMeters` (pressure reflection coefficient × `1/r` spreading); `airAbsorptionGain = 10^(−airAbsorptionDbPerMeter·pathLengthMeters / 20)`; `totalGain = attenuationGain × airAbsorptionGain`. (Note: amplitude spreading uses `1/path`, not `1/(1+path)`.)
- **Sabine RT60:** `RT60 = (24·ln 10 / c) · V / (S·α) ≈ 0.1612·V/(S·α)` at 343 m/s; `V = W·H·D`; `S = 2(WH + WD + HD)`. Exposed as `preset.rt60Seconds` and `AcousticRoomSimulator.rt60Seconds` / `estimateRt60Seconds()`. No air-absorption term in the Sabine formula (air loss is applied per reflection path instead).
- **API:** `solveFirstOrderReflections(sourcePosition, listenerPosition)`, `solveDefault()`, `solve(...)`, `createTapDelayProcessor(reflections, sampleRateHz, channels, dryGain, wetGain)`, companion `solvePreset(...)`, `sabineRt60Seconds(...)`.

### 7.2 Room presets

| Preset | Display | W × H × D (m) | Volume / area | Absorption α | Air absorption (dB/m) | Sabine RT60 |
| :--- | :--- | :---: | :---: | :---: | :---: | :---: |
| `IMAX_HALL` | IMAX Hall | `25 × 12 × 18` | 5400 m³ / 1932 m² | 0.25 | 0.006 | **1.801 s** |
| `INTIMATE_LOUNGE` | Intimate Lounge (default) | `6 × 3 × 5` | 90 m³ / 126 m² | 0.30 | 0.012 | **0.384 s** |
| `CONCERT_DOME` | Concert Dome | `45 × 22 × 40` | 39,600 m³ / 7340 m² | 0.22 | 0.004 | **3.951 s** |
| `DRY_STUDIO` | Dry Studio | `4 × 2.7 × 3.5` | 37.8 m³ / 68.5 m² | 0.55 | 0.020 | **0.162 s** |

Reflection pressure coefficients: `sqrt(1 − α)` → IMAX 0.866, Lounge 0.837, Dome 0.883, Dry Studio 0.671. Approximate default first-order arrival delays (floor, ceiling, left, right, front, back) at 343 m/s: IMAX `13.7, 62.1, 73.6, 73.6, 42.0, 63.0 ms`; Lounge `8.4, 10.1, 17.7, 17.7, 11.7, 17.5 ms`; Dome `24.9, 121.8, 133.3, 133.3, 93.3, 139.9 ms`; Dry Studio `7.4, 8.9, 11.8, 11.8, 8.2, 12.2 ms`. Note the absolute (not direct-relative) timing; the host can subtract direct delay if it wants relative offsets or gate late arrivals.

Wave 4 implements **first-order early reflections only**; there is no late-reverb FDN in the Android simulator. For music/dome content, layer a host reverb send if needed; for film/dialogue, first-order ER is intentionally dry enough to preserve intelligibility.

### 7.3 `EarlyReflectionTapDelayProcessor`

- Mono or stereo (`channels == 1` or `2`); one preallocated `FloatArray` ring buffer sized `max(4, floor(maxDelaySamples) + 2)`; **no allocations while processing**, including across block boundaries.
- Each reflection tap stores fractional delay in samples (`delayMs · sampleRateHz / 1000`), linear gain `totalGain`, and equal-power pan `(cos φ, sin φ)` with `φ = (pan + 1)·π/4`.
- Fractional reads use linear interpolation; `dryGain` scales the dry input; `wetGain` scales the summed wet reflections.
- **Stereo:** dry keeps its original stereo image; wet reflections are derived from mono mid `0.5·(L + R)` and panned per tap into L/R (cross-channel reflections). Methods: `processMono(input, output, frameCount)`, `process` (alias), `processStereo(leftIn, rightIn, leftOut, rightOut, frameCount)`, `processInterleavedStereo(...)`, `reset()`. Buffer/frame validation throws `IllegalArgumentException`; ring state is cleared on reset for click-free seeks.

### 7.4 Integration guidance

- Choose room by mode/scene: `IMAX_HALL` for IMAX Cinema / Blackout Void; `INTIMATE_LOUNGE` for Ceiling Cinema and bedroom Watch Party; `DRY_STUDIO` for podcast, voice chat and karaoke speech; `CONCERT_DOME` only for music/ambient content (wet clamped low for dialogue).
- Room send ordering: source channels → per-window gain/ducking → room simulator ER taps → HRTF panner (using the same, current listener pose) → master 10-band EQ → limiter → speakers. Because the room listener/source positions are world-space, head turns naturally rotate the reflection directions when the simulator is re-solved/update-rate driven from pose.
- Keep wet mix modest for open-ear speakers (`wetGain` 0.15–0.4 typical for film, ≤ 0.2 for voice). Wet `0`/`wetGain = 0` must be bit-identical to dry bypass.
- Recompute reflections only when source/listener moves beyond a threshold (hysteresis; e.g., 5 cm or 2°) and crossfade tap gains over ~50–120 ms while reusing the delay ring; tap delay changes themselves can be smoothed or updated on seek only.

---

## 8. Watch Party Sync Engine

### 8.1 Scope and topology

`com.bloodaura.workspace.media.WatchPartySyncEngine` provides host-authoritative synchronised playback for multiple XREAL Aura viewers, including NTP-style clock estimation, sub-40 ms drift correction, pause/resume majority consensus, explicit & automatic host handoff, heartbeat ping/pong, spatial reaction bursts and a typed JSON wire codec.

```
Host Aura (HOST)                               Guests (GUEST)
WatchPartyRoom { positionMs, anchorHostMillis,  ┌──────────────────────────────────────────┐
 isPlaying, playbackRate, revision, proposal }  │ WatchPartySyncEngine                     │
        │  SyncHeartbeat (ping / pong)           │  NtpClockOffsetEstimator (window 11)     │
        ├───────────────────────────────────────►│  DriftController.correct()               │
        │                                         │  LocalPlaybackState { pos, anchor, rate }│
        │  playback_command / room_state /        │  activeReactions (TTL 2.4 s)             │
        │  consensus_proposal / consensus_vote /  └──────────────────────────────────────────┘
        │  host_handoff / reaction / heartbeat
        ▼
 Host clock: hostPositionAt(hostNow) = positionMs + (hostNow − anchorHostMillis) · playbackRate
```

Transport is supplied by the host/caller (LAN WebSocket, TLS/QUIC, or a self-hosted relay/VPN); the engine owns session state, wire messages and timing logic. **DRM surfaces** (Netflix/Disney+/Prime) are out of scope for third-party sync; Watch Party targets Direct Play sources (local, Plex, Jellyfin, SMB, WebDAV, controllable web players). Each guest keeps local calibration (IPD, convergence, curvature, brightness, HDR peak, EQ, HRTF, room, volume) untouched.

### 8.2 Room and membership model

`WatchPartyRoom`: `roomId`, auto-generated 6-character uppercase hex `roomCode` (derived from `roomId` hash), `title`, `mediaId`, `hostPeerId`, `peers: List<WatchPartyPeer>`, `isPlaying`, `positionMs`, `anchorHostMillis`, `playbackRate` (sanitized `0.25..4.0`), optional `proposal: PauseConsensusProposal?`, `revision`, timestamps.
Derived: `host`, `onlinePeers`, `guestCount`, `majorityQuorum = max(1, onlinePeers.size / 2 + 1)`, `hostPositionAt(now)`.

`WatchPartyPeer`: `peerId`, `displayName`, `role` (`HOST`/`GUEST`), `deviceLabel` (default "XREAL Aura"), `isOnline`, `isReady`, `joinedAtMillis`, `lastSeenAtMillis`, `clockOffsetMs`, `roundTripMs`, `driftMs`. Heartbeat calls maintain `lastSeenAtMillis`; host-only operations validate `current.hostPeerId == hostPeerId` (return `null` otherwise).

API surface: `createRoom(roomId, title, hostPeerId, hostDisplayName, mediaId, nowMillis)`, `joinPeer`, `setPeerReady`, `setLocalPeerId`, `setActiveRoom`, `hostUpdatePlayback(roomId, hostPeerId, isPlaying, positionMs, playbackRate)`, `hostSeek`, `hostSetPlaying`, `proposePlaybackChange`, `castVote`, `expireProposal`, `handoffHost`, `disconnectPeer`, `createPing`, `respondToPing`, `applyHeartbeatPong`, `setLocalPlayback`, `localPositionAt`, `resetClockEstimator`, `sendReaction`, `ingestReaction`, `activeReactions`, state flow `state: StateFlow<WatchPartySyncState>`.

### 8.3 Clock synchronization (NTP-style)

Wire heartbeat timestamps: `t0 = clientSentAtMillis`, `t1 = hostReceivedAtMillis`, `t2 = hostSentAtMillis`, `t3 = clientReceivedAtMillis` (`respondToPing` optionally simulates a host `processingDelayMs`, setting `t2 = t1 + processingDelayMs`).

```
RTT_i    = (t3 − t0) − (t2 − t1)                 // total network + host processing
offset_i = ((t1 − t0) + (t2 − t3)) / 2           // hostClock − localClock
```

`SyncHeartbeat.toClockSample(t3)` rejects invalid ordering / negative RTT. `NtpClockOffsetEstimator(windowSize = 11)`:

1. Keep the most recent 11 valid samples.
2. Compute median RTT of the window; discard samples above median RTT (spikes).
3. `estimatedOffsetMs` = median offset over surviving low-latency samples; `estimatedRoundTripMs` = median RTT of survivors.
4. `reset()` clears the window.

`applyHeartbeatPong(roomId, localPeerId, pong, localReceivedAtMillis, localPositionOverrideMs?)` feeds the sample, computes `hostNow = t3_local + offset`, derives `hostTarget`:

```
elapsedSinceHostSend = hostNow − t2_host
hostTarget = playing ? playbackPositionMs + elapsedSinceHostSend · playbackRate : playbackPositionMs
```

reads local position (`override ?: localPlayback.positionAt(localReceived) ?: current.hostPositionAt(hostNow)`), computes signed `driftMs = localPosition − hostTarget`, calls `DriftController.correct(driftMs, hostTarget, playing)`, applies the correction to `localPlayback`, updates the peer's `clockOffsetMs`/`roundTripMs`/`driftMs` and the room (if `pong.revision ≥ current.revision`), and returns `HeartbeatSyncResult` (offset, RTT, estimatedHostTime, hostTarget, localPosition, drift, correction, updated room).

### 8.4 Drift controller

`DriftController.correct(driftMs, targetPositionMs, isPlaying)` — signed drift = local − host, tolerance `40 ms`, hard-seek threshold `500 ms`, rate limits `0.97..1.03`, convergence window `4000 ms`:

| `abs(drift)` / state | Mode | Output |
| :--- | :--- | :--- |
| `abs(drift) < 40 ms` or paused | `LOCKED` | `targetPlaybackRate = 1.0` (no seek while paused within 500 ms). |
| `40 ms ≤ abs(drift) < 500 ms` while playing | `RATE_NUDGE` | `rate = clamp(1 − drift/4000, 0.97, 1.03)` — local ahead (`drift > 0`) → slower; behind → faster, converging within ~4 s. |
| `abs(drift) ≥ 500 ms` | `HARD_SEEK` | `seekToPositionMs = hostTarget`, rate 1.0. |
| NaN/infinite drift | `LOCKED` | drift 0, target clamped ≥ 0. |

`LocalPlaybackState(isPlaying, positionMs, anchorLocalMillis, playbackRate).positionAt(localNow)` advances `positionMs + elapsed·rate` only while playing. Playback rate changes also need local AudioTrack/player rate application (pitch correction or resample); on hard seek fade audio 60–100 ms to avoid clicks.

### 8.5 Pause/resume consensus and host handoff

- **Consensus:** any peer can call `proposePlaybackChange(roomId, proposerId, targetPlaying, nowMillis, ttlMs = 15_000)`. Proposer auto-approves; quorum = `majorityQuorum` (simple majority of online peers, min 1). If the proposer alone satisfies quorum (e.g. two-person room), the state flips immediately. Votes come via `castVote(roomId, voterId, proposalId, approve)`: one vote per online peer, first side to reach quorum wins; expired ballots (TTL 15 s) become `EXPIRED` and a new ballot can replace them. On `APPROVED`: target resume keeps `positionMs`; target pause freezes `hostPositionAt(now)` into `positionMs`; all reset `playbackRate = 1.0`, `anchorHostMillis = now`, bump `revision`. `expireProposal` sweeps expired ballots.
- **Host handoff:** explicit `handoffHost(roomId, fromPeerId, toPeerId)` requires current host and an online target; transfers `HOST`/`GUEST` roles, freezes current host position, sets `hostPeerId`, bumps revision. **Disconnect:** `disconnectPeer(roomId, peerId)` marks offline; if the peer was host, the next host is elected deterministically as the **earliest-joined online peer**, tie-broken by `peerId`; if no one is online, `hostPeerId = ""` and all roles become `GUEST`. The successor's `hostPositionAt` continues from the last frozen anchor; guests should re-run clock sync against the new host (`resetClockEstimator` + fresh ping burst).

### 8.6 Spatial reactions

`ReactionKind` wire ids: `heart` ❤️, `laugh` 😂, `fire` 🔥, `shock` 😱, `popcorn` 🍿, `sparkle` ✨. `sendReaction(roomId, senderId, kind, nowHostMillis, ttlMs = 2_400, count 1..99, yawDeg −70..70, pitchDeg −45..45, distanceMeters 1.2..4.0, intensity 0.1..1)` creates `SpatialReactionBurst` with id `"{roomId}-rx-{sequence}"`, deduped by id and auto-expiring after `DEFAULT_REACTION_TTL_MS = 2400 ms` via `isActiveAtHostMillis`. `ingestReaction(burst, localNow)` converts local time to host time using the clock offset, prunes expired bursts and ignores duplicates; `activeReactions(roomId?, localNow)` returns live bursts. Bursts are additive emoji/glyph particles anchored around the viewer's theater (never opaque cards).

### 8.7 Wire protocol

`WatchPartyMessageCodec` encodes/decodes `WatchPartyMessage` sealed class as JSON with `classDiscriminator = "kind"`, `encodeDefaults = true`, `ignoreUnknownKeys = true`, `explicitNulls = false`, `isLenient = false`. Envelope fields: `kind`, `roomId`, `senderId`.

| `kind` | Type | Key payload |
| :--- | :--- | :--- |
| `heartbeat` | `HeartbeatMessage` | `heartbeat: SyncHeartbeat` (ping/pong fields, playback snapshot, revision) |
| `room_state` | `RoomStateMessage` | `room: WatchPartyRoom`, `sentAtHostMillis` |
| `playback_command` | `PlaybackCommandMessage` | `isPlaying`, `positionMs`, `playbackRate`, `sentAtHostMillis`, `revision` |
| `consensus_proposal` | `ConsensusProposalMessage` | `proposal: PauseConsensusProposal` |
| `consensus_vote` | `ConsensusVoteMessage` | `proposalId`, `approve`, `sentAtHostMillis` |
| `host_handoff` | `HostHandoffMessage` | `fromHostId`, `toHostId`, `effectiveAtHostMillis`, `revision` |
| `reaction` | `ReactionMessage` | `reaction: SpatialReactionBurst` |

`toClockSample` validates ordering; `decodeOrNull` returns null on malformed input. Transport security and authentication (pairing/room code approval, TLS, token exchange) are host responsibilities; never log raw payloads containing private room info; do not port-forward the Puck directly — use LAN or a user-hosted relay/VPN.

### 8.8 Web showcase simulator (`site/js/watch-party-demo.js`)

`mountWatchPartyDemo(containerEl)` (tests: `tests/watch-party-demo.test.mjs`) is a zero-dependency interactive simulation of four Aura viewers (`Maya`, `Dev`, `Rin`, `Cole`) and a 4-box Sports Multiview with four live feeds (football, basketball, motorsport, tennis). It demonstrates nudge pills, drift meters, reactions and solo-audio switching:

- Constants: `RATE_MIN 0.97`, `RATE_MAX 1.03`, `RATE_STEP 0.01`, `RATE_PILLS [0.97…1.03]`, `SYNC_DEADBAND_MS 15`, `SYNC_FULL_DRIFT_MS 600`, `RESYNC_SNAP_MS 1500`, `REACTION_TTL_MS 2200`, `MAX_ACTIVE_REACTIONS 24`, reaction emojis `🔥 👏 😱 🎉 ⚡ 💯 🙌 💥`, `MULTIVIEW_MUTE_DB −60`, `DEVICE_NAME 'XREAL Aura'`.
- `computeSyncNudge(driftMs, options)` maps drift to ±0.03 rate (or snap request beyond `RESYNC_SNAP_MS`); `createWatchPartySim` runs a deterministic viewer drift/clock simulation; `multiviewAudioGains(audioSoloId)` returns 0 dB for solo feed, `−60 dB` for others; `buildWatchPartyMarkup`, `ensureWatchPartyStyles`, `WATCH_PARTY_CSS` provide the additive crimson/cyan UI. Demo constants are intentionally looser than the native engine's 40/500 ms thresholds — the native engines are the source of truth.

**Troubleshooting:** see [§17](#17-troubleshooting-matrix).

---

## 9. Lie-Flat Ceiling Cinema Mode

### 9.1 Concept and posture model

Ceiling Cinema flips the virtual IMAX screen overhead for users lying in bed or on a lounge chair. In Wave 4 it is driven by **automatic posture detection** and **smoothed screen re-orientation** in `com.bloodaura.core.ergonomics.NeckPostureMonitor`:

- `PostureMode` with neutral head pitch: `SEATED_UPRIGHT(0°)`, `RECLINED_LOUNGE(−35°)`, `LIE_FLAT_CEILING(−90°)`, `STANDING(0°)`. Pitch convention: `0°` level forward, positive = flexion (chin down), negative = extension/chin up; lying on your back looking at the ceiling ≈ `−90°`.
- `CeilingCinemaDetector`: hysteresis state machine producing `PostureZone { UPRIGHT, RECLINED, LIE_FLAT }`. Defaults (`NeckPostureConfig`):
  - Enter `LIE_FLAT` at pitch ≤ `−72°`, with `|roll| ≤ 30°`; stay until pitch rises above `−55°`.
  - Enter `RECLINED` at pitch ≤ `−30°`; stay until above `−18°`.
  - Hold times before switching: `LIE_FLAT 1500 ms`, `RECLINED 2000 ms`, `UPRIGHT 800 ms`.
  - Sample gaps > `60 s` (`inactivityResetMs`) mean the headset was doffed: detector, strain, timers and nudges reset without penalty.
- When `autoModeEnabled` (default true), confirmed `LIE_FLAT` sets `PostureMode.LIE_FLAT_CEILING`; `RECLINED` sets `RECLINED_LOUNGE`; `UPRIGHT` sets `SEATED_UPRIGHT`. The resulting `PostureSnapshot.ceilingCinemaActive` signals the cinema layer to switch to Ceiling mode (the screen “glides directly overhead with zero neck strain”; the Wave 4 posture module is designed around the 200-inch IMAX ceiling screen concept). When the user sits up, `ceilingCinemaActive` clears and the screen returns to the seated orientation.

### 9.2 Screen re-orientation calculator

`ScreenReorientationCalculator` smoothly gimbals the virtual screen toward the comfortable gaze direction:

- First-order exponential smoothing with `reorientTimeConstantMs = 220 ms`; angular slew capped at `240°/s` (vector step clamp for pitch+roll). Pitch clamped `±90°`, roll `±180°`. Settles when pitch/roll error `< 0.25°` and angular velocity `< 5°/s`.
- In `NeckPostureMonitor.process`, the target screen orientation follows the head only within `MAX_SCREEN_FOLLOW_PITCH = 10°` and `MAX_SCREEN_FOLLOW_ROLL = 30°` of the active posture's neutral plus user calibration offsets (`calibrationPitchOffsetDeg`, `calibrationRollOffsetDeg`), so the screen stays near overhead while sofa/bed movement isn't nauseating.
- Methods: `reset(mode)`, `snapTo(targetPitchDeg, targetRollDeg)`, `update(targetPitchDeg, targetRollDeg, timestampMs) → ScreenReorientation { pitchDeg, rollDeg, targetPitchDeg, targetRollDeg, angularVelocityDegPerSec, settled }`.

### 9.3 Strain estimator, nudges and safety

`NeckStrainEstimator` tracks cervical load relative to the active posture's neutral (so lying flat watching a ceiling screen reads near-zero):

- Strain thresholds: flexion `> 20°`, extension `> 25°`, lateral tilt `> 20°`; sustained strain triggers a `StrainAlert` only after `20 s` grace (`strainGraceMs`), so brief glances don't alert.
- Fatigue model: normalized `[0,1]`; `+` excess-degree-seconds gain `1/1800` per s, recovery `1/300` per s while neutral; retains cumulative degree-seconds and episode time. NaN/out-of-range sample angles sanitize to finite neutral values.
- Nudges: scheduled break every `20 min` (`breakIntervalMs`) with `5 min` snooze (`snoozeMs`) and `BREAK_NUDGE_MESSAGE` ("Time for a 20-second eye and neck break — look into the distance and roll your shoulders."); prolonged strain fires `STRAIN_NUDGE_MESSAGE` ("Neck strain detected — ease your head back to neutral or recline to relax your neck."). Both are `BreakNudge(kind, message, triggeredAtMs)` with `NudgeKind.SCHEDULED_BREAK` / `NECK_STRAIN`.
- `NeckPostureMonitor` exposes `start(nowMs)`, `process(sample) → PostureSnapshot` (mode, detectedZone, relative pitch/roll, strain, screen, continuousUseMs, nextBreakInMs, nudge, ceilingCinemaActive), ack/snooze methods, and a `StateFlow`. `PostureMode`/strain/screen/nudge fields are additive-optics HUD-friendly (short text, no heavy backdrops).

### 9.4 Cinema integration and operating guidance

- On `ceilingCinemaActive = true`: apply `arrange_workspace(layout = "ceiling_cinema")`-equivalent solver (Wave 4 cinema layer maps the 200″ hero overhead), dimming level `5` (blackout), refresh `90 Hz` (72 Hz for 24 fps film/battery), EQ `cinema_bass`/`IMAX_SUB_PUNCH`, and rotate the audio anchors upward (HRTF panner handles elevation; the room simulator uses `INTIMATE_LOUNGE` for bedroom bounce). Subtitles float between the user and the overhead screen.
- **Geometry target:** screen plane horizontal overhead (~`+90°` elevation from a lying user), 2.0–3.2 m eye-to-screen distance, `100–220 in` auto-fit inside 70° FOV, curvature `0–20°` (flat/slight wrap), `16:9` default (21:9/2.39:1 also fine overhead). These solver parameters are the ceiling preset's recommended constraints; posture detection supplies the trigger, `SpatialCinemaEngine` supplies the screen solve.
- **Controls:** voice ("Pause", "Skip forward 30 seconds", "Exit ceiling cinema"), Puck play/pause, bare-hand pinch on overhead transport, sleep timer. Because a lying user's arms rest, hands-free voice and Puck are primary; pinch gestures should use generous target sizes on the overhead transport.
- **Safety:** entry is automatic only after 1.5 s of confirmed face-up pose with |roll| ≤ 30°, so rolling onto one's side exits to reclined/upright; sitting up exits back to seated. The ceiling mode does not prevent you from walking while active, so it should be entered only while lying down. Take breaks every 20–30 minutes (the monitor nudges at 20 min); lower brightness to 30–50% because the screen is close and overhead; stop if neck strain, eye strain or nausea occurs. A sleep timer fades audio/brightness and restores dimming.

---

## 10. Sports 4-Box / 6-Box Multiview

### 10.1 Engine and layouts

`com.bloodaura.workspace.media.SportsMultiviewEngine` manages a curved sports wall of live feeds for XREAL Aura. `MultiviewLayout` has four wire-selectable compositions:

| Layout | Wire aliases | Slots | Description |
| :--- | :--- | :---: | :--- |
| **`QUAD_2X2`** (4-Box) | `quad`, `2x2`, `quad2x2`, `quad_2x2`, `4way`, `4_up` | 4 | Equal 2 × 2 grid, row-major from top-left. |
| **`HERO_PLUS_3`** | `hero_plus_3`, `hero_3`, `hero3`, `hero_plus_three` | 4 | Large hero left + 3-tile rail right. |
| **`HERO_PLUS_5`** (6-Box) | `hero_plus_5`, `hero_5`, `hero5`, `hero_plus_five` | 6 | Large hero left + 5-tile rail right; max feeds = 6. |
| **`SIDE_BY_SIDE_2`** | `side_by_side`, `side_by_side_2`, `sidebyside`, `sbs`, `two_up` | 2 | Two equal tiles left/right. |

`MAX_FEEDS = 6`; feeds beyond the active layout capacity are **benched** (`slotIndex = -1`, `LiveFeedTile.isBenched`), retained and returned automatically when a larger layout is selected. `LiveFeedTile` fields: `id`, `title`, `league`, `streamUrl`, `scoreline`, `isLive`, `audioSolo`, `muted`, `slotIndex`. `MultiviewState` exposes active `tiles`, `benchedTiles`, computed `tilePoses`, `heroFeedId`, `audioSoloFeedId`, `gazeFocusedFeedId`, `scoreTicker`, `viewingDistanceMeters`, `revision`, and derived `heroTile`, `audioSoloTile`, `allTilesFullyInFov`, `allTilesInComfortCone`.

### 10.2 Curved-canvas geometry (`MultiviewGeometry`)

All tiles lie on a cylindrical canvas centered on the viewer (`+X` right, `+Y` up, `+Z` forward) constrained inside Aura's FOV with a `1°` edge margin (`EDGE_MARGIN_DEG = 1.0`), a `1.2°` angular gap (`TILE_GAP_DEG`) between tiles and `16:9` tiles whose curvature equals their angular width. Viewing distance is `1.2 .. 4.0 m` (default `2.4 m`; NaN falls back to default).

```
CANVAS_HALF_WIDTH  = 61.4/2 − 1 = 29.7°
CANVAS_HALF_HEIGHT = 40.7/2 − 1 = 19.35°
tile angular widths/heights: see table; physical width = radius · radians(widthDeg)
physical height = width / (16/9); elevation/yaw = slot centers
```

Computed slot grids (yaw°, elevation°; width° × height°):

| Layout | Slot 0 (hero) | Slot 1 | Slot 2 | Slot 3 | Slot 4 | Slot 5 |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| `QUAD_2X2` | (−15.15, +8.78) `29.10 × 16.37` | (+15.15, +8.78) `29.10 × 16.37` | (−15.15, −8.78) `29.10 × 16.37` | (+15.15, −8.78) `29.10 × 16.37` | — | — |
| `SIDE_BY_SIDE_2` | (−15.15, 0) `29.10 × 16.37` | (+15.15, 0) `29.10 × 16.37` | — | — | — | — |
| `HERO_PLUS_3` | (−11.36, 0) `36.69 × 20.64` | (+18.95, +13.30) `21.51 × 12.10` | (+18.95, 0) `21.51 × 12.10` | (+18.95, −13.30) `21.51 × 12.10` | — | — |
| `HERO_PLUS_5` | (−6.63, 0) `46.15 × 25.96` | (+23.67, +15.96) `12.05 × 6.78` | (+23.67, +7.98) `12.05 × 6.78` | (+23.67, 0) `12.05 × 6.78` | (+23.67, −7.98) `12.05 × 6.78` | (+23.67, −15.96) `12.05 × 6.78` |

Human labels: Quad slots "Hero (Top Left)", "Top Right", "Bottom Left", "Bottom Right"; Hero+3/5 slot 0 "Hero", rails "Rail n". `computePoses(layout, tiles, viewingDistanceMeters)` emits `MultiviewTilePose` with pose, angular/physical size, curvature, FOV/comfort flags (`inFov`, `fullyInFov`, `inComfortCone`, `fullyInComfortCone`). Poses recompute on every state change; all tile math is zero-allocation on the update path (state copies only).

At default 2.4 m the Quad tile is ≈ `1.22 × 0.69 m`; the Hero+5 hero is ≈ `1.93 × 1.09 m` and rail tiles ≈ `0.50 × 0.28 m`; users can move the wall between 1.2–4.0 m for readability vs. immersion. On 32 PPD panels, 6-Box rail scorelines need compact fonts; the hero carries the primary readable action.

### 10.3 Audio, focus and hero promotion

- **Exactly one audible feed:** `audioSolo` / `muted` are normalized so at most one active tile is audible: the unique tile with `audioSolo == true && !muted` (`audioSoloTile`). Every other active and benched feed is muted. `gazeSoloAudio(feedId)` / `onGazeTarget` makes gaze focus an instant O(1) solo-audio switch; `soloAudio` / `switchAudioSolo`; `toggleAudioSolo`; `setTileMuted(feedId, true)` clears solo when muting the solo feed, unmuting solos that feed; `clearAudioSolo` mutes everything. This satisfies "what you look at is what you hear" and eliminates six-feed audio crosstalk.
- **Promote/swap:** `promoteToHero(feedId)`/`swapToHero` swaps the target into slot 0 with the existing hero (benched target swaps with hero and benches the old hero); `promoteSlotToHero(slotIndex)` convenience. Hero audio is not forced by promotion — solo is a separate explicit/gaze action.
- **Live score ticker:** `ScoreTickerState { isPinned, pinnedFeedIds, entries, rotationIndex }` built from `LiveFeedTile` scorelines. `pinScoreTicker(feedId)` pins that game to the front **and** opens the ticker HUD; `unpinScoreTicker`, `toggleScoreTickerPin`; `setScoreTickerPinned`/`toggleScoreTickerPinned`; `advanceScoreTicker` rotates unpinned entries while pinned entries always stay first (`activeEntry`). Ticker only visible when pinned open and non-empty. `updateScore`, `setFeedLive`, `removeFeed`, `setFeeds`, `addFeed` keep derived state normalized and recompute poses.
- **Voice commands:** `handleVoiceCommand(phrase)` / `applyVoiceCommand` understands layout switches ("quad view", "side by side", "hero plus three/five", "switch to 6 box"), "promote X to hero"/"make X the hero", "solo audio on X"/"mute all"/"mute X", ticker controls ("pin score ticker", "pin X score", "unpin ticker", "next ticker"), and gaze focus ("gaze X", "look at X"). Feed resolution matches id/title/league tokens with stop-word filtering; unrecognized phrases are no-ops.
- **Integration:** feeds are supplied by the host's media layer (Section 11): each `LiveFeedTile.streamUrl` resolves through `MediaSource` / Plex / Jellyfin / SMB / WebDAV / DP-In adapters. For HDR feeds route each decoded frame through `AdditiveHdrToneMapper`; for shared presentation, align feed PTS in the host decoder using a common clock (Wave 4 engine does not itself synchronize streams). Use `setViewingDistance` for wall distance and save layout/feed order in snapshots.

---

## 11. Streaming: Plex, Jellyfin, SMB, WebDAV & Local Queue

Wave 4's media stack is split into three cooperating, zero-network-I/O unit libraries in `android/feature-workspace/src/main/kotlin/com/bloodaura/workspace/media/`:

1. **`MediaServerDiscovery.kt`** — Plex / Jellyfin / Emby / DLNA LAN discovery, auth headers, library & shelf models, search/continue-watching.
2. **`LocalNetworkMediaClient.kt`** — SMB / WebDAV / local-storage share config & URIs, WebDAV PROPFIND parser, movie+subtitle sidecar indexing, Snapdragon Reality Elite codec scoring, HTTP byte-range prefetch planning, persistent resume positions, `LocalPlaybackPlan`.
3. **`UniversalMediaQueue.kt`** — persistent cross-app queue spanning Plex, Jellyfin, YouTube, Spotify and local video.

The libraries **produce protocol request specs/URIs and parse responses; they do not open sockets**. The Android host executes HTTP/HTTPS/WebDAV calls (OkHttp/Android HTTP stack, credentials from Keystore) and SMB access via the platform/SAF or a bundled SMB2/3 stack, then feeds responses back into these parsers. This separation keeps the protocol logic deterministic and unit-testable.

### 11.1 Plex, Jellyfin, Emby & DLNA discovery

`MediaServerKind`: `PLEX` (default port 32400), `JELLYFIN` (8096), `EMBY` (8096), `DLNA` (0). `DiscoveryProtocol`: `SSDP`, `GDM`, `MANUAL`. `DiscoveredMediaServer(id, name, kind, host, port, scheme="http", path, location, modelName, manufacturer, udn, discoveryProtocol, lastSeenAtMillis, metadata)` derives `isPlex/isJellyfin/isEmby/isDlna`, `isSecure`, `authority` (IPv6 bracketed; default port elision), `baseUrl`.

- **SSDP (UPnP M-SEARCH):** `SsdpParser.parse(raw)` → `SsdpResponse { statusLine, headers }` with case-insensitive `header(name)`; `SsdpParser.parseSingle`, `.toMediaServer(response)` (inspects `ST`/`USN`/`SERVER`/`LOCATION` to classify Plex/Emby/Jellyfin/DLNA, extracts host/port/path, UDN; requires valid HTTP `LOCATION`; strips IPv6 brackets; dedupes), and `.parseServers(raw)`.
- **Plex GDM (Good Day Mate):** `GdmParser.parse(raw, fallbackPort = 32400)` parses Plex GDM XML (`MediaContainer` + `Device` attributes such as `name`, `host`, `address`, `port`, `product`, `model`, `manufacturer`, `version`, `protocol`, `machineIdentifier`); `X-Plex-*` response headers are accepted as fallback; produces `DiscoveredMediaServer` with `DiscoveryProtocol.GDM`, sanitized host/port, and metadata.
- **`MediaServerDiscoveryStore`:** holds discovered/manual servers, `upsert(discovered)` merges by server identity preferring newer `lastSeenAt`/non-blank metadata, `remove(id)`, `clear()`, lookup by name/host.
- **`MediaServerAuthHeaders.build(kind, token, clientId = "blood-aura-xr", deviceName = "XREAL Aura")` / `.forServer(server, token)`:**
  - **Plex:** `Accept: application/json`, `X-Plex-Product: Blood Aura`, `X-Plex-Version: 1.0.0`, `X-Plex-Client-Identifier`, `X-Plex-Platform: Android`, optional `X-Plex-Token`.
  - **Jellyfin / Emby:** `Accept: application/json`, `Authorization: MediaBrowser Client="Blood Aura", Device="XREAL Aura", DeviceId="…", Version="1.0.0", Token="…"` **and** `X-Emby-Authorization` with the same value, optional `X-Emby-Token`, `X-Emby-Client` for Jellyfin.
  - **DLNA:** `Accept: text/xml, application/xml;q=0.9, */*;q=0.8`, `User-Agent: Blood Aura/1.0.0 UPnP/1.0 DLNADOC/1.50`.
  - Tokens are caller-supplied (secure storage); CRLF injection is rejected; no token is embedded in logs or URLs generated by the library.
- **Library model:** `MediaLibraryItem(id, title, mediaType, serverId, serverKind, genres, year, durationMillis, playbackPositionMillis, lastPlayedAtMillis, addedAtMillis, is4k, is3d, isHdr, stereoLayout: Stereo3dLayout { NONE, SBS, OU, MVC, OTHER }, …)`; `MediaShelfKind` (`CONTINUE_WATCHING`, `RECENTLY_ADDED`, `MOVIES`, `SHOWS`, `GENRE`, `FAVORITES`, `SEARCH`), `MediaShelf`, `ContinueWatchingMerger` (merges progress across servers, blending `0.01..0.98` progress, dedupes by provider ids/title, caps 20), `MediaLibraryFilter`/`MediaSortOrder`/`MediaLibrarySearch` (facet + token scoring, genre normalization via `MediaTraits.normalizeGenre`, HDR detection via `isHdrText`).

**Host REST/WebSocket adapter reference (use the auth headers above):**

| Provider | Key endpoints / behavior |
| :--- | :--- |
| **Plex** | Sign-in via `POST https://plex.tv/api/v2/pins` (PIN flow) → poll; `GET /library/sections`, `/library/sections/{key}/all`, `/library/metadata/{ratingKey}` (Media/Part/Stream, `Video3DFormat`/`stereo_mode`, HDR `colorTrc`), Direct Play `{part.key}?download=0`, HLS transcode fallback `/video/transcode/universal/start.m3u8`, progress `/:/timeline` + `/:/scrobble`. `server.isPlex` / `baseUrl` supply host/port. |
| **Jellyfin / Emby** | `GET /System/Info/Public`, `POST /Users/AuthenticateByName` (returns AccessToken + UserId), `GET /Users/{userId}/Items` with `fields=MediaSources,Path,Overview,ProviderIds`, `POST /Items/{itemId}/PlaybackInfo?userId=…` with a `DeviceProfile` (Direct Play MKV/MP4/TS, HEVC/AV1/H.264, EAC3/AC3/AAC/Opus/FLAC, HDR10/HLG) → `MediaSources`/`TranscodingUrl`, direct `GET /Videos/{itemId}/stream?Static=true&MediaSourceId=…`, HLS `/master.m3u8`, session reporting `/Sessions/Playing` & `/Sessions/Playing/Progress` (`PositionTicks` = ms × 10,000). |
| **Emby** | Same MediaBrowser auth header family and item/playback endpoints as Jellyfin (`server.isEmby`). |
| **DLNA** | SSDP discovery → device description XML (`LOCATION`) → ContentDirectory Browse/Search SOAP actions; `MediaServerKind.DLNA`; direct HTTP media resources. |

For DRM services (Netflix, Prime Video, Disney+) use their native Android apps; do not proxy or tone-map protected Surfaces.

### 11.2 SMB, WebDAV and local storage

`NetworkShareConfig(id, displayName, protocol, host, port, shareName, basePath, baseUrl, username, password, domain, encrypted = true, readOnly = true)`:

- `NetworkShareProtocol`: `SMB` (`family = "smb"`), `WEBDAV` (`"webdav"`), `LOCAL_STORAGE` (`"local"`).
- Validation (`validate()`/`isValid()`): non-blank id/name; explicit port `1..65535`; SMB requires `host` + `shareName`; WebDAV requires `baseUrl` or `host`, and a `baseUrl` must start with `http://`/`https://`; local storage requires `basePath`.
- Effective ports: SMB 445; WebDAV 443 when `encrypted = true` else 80; local none. `uriFor(relativePath)` percent-encodes each path segment and builds:
  - `smb://host[:port]/shareName[/basePath][/relative]` (IPv6 bracketed, default port omitted),
  - WebDAV `http(s)://…[/basePath][/relative]`,
  - local filesystem path without double slashes.
  `webDavBaseUrl()`, `webDavUrl(relativePath)`, `localRootPath()` return typed helpers; `toString()` redacts the password. Keep `encrypted = true` and `readOnly = true` defaults; credentials belong in Android Keystore, never in persisted JSON/snapshots.

**WebDAV — request builders and parser:**

- `LocalNetworkMediaClient.propfindRequest(share, relativePath, depth)` builds `PROPFIND` with `Depth: 0|1`, `Content-Type: application/xml; charset=utf-8`, `Accept: application/xml, text/xml`, optional Basic `Authorization` header (username non-blank), and `PROPFIND_BODY` requesting `displayname`, `resourcetype`, `getcontentlength`, `getcontenttype`, `getlastmodified`, `getetag`.
- `WebDavPropfindParser.parse(xml, baseUrl)` / `parseChildren(xml, requestUrl)` parses `207 Multi-Status` `d:response` entries into `WebDavEntry(href, name, isCollection, contentLength, contentType, lastModifiedEpochMillis via RFC 1123 HTTP date, etag)`; namespace-aware DOM, prefers successful `propstat`, resolves relative/absolute hrefs, percent-decodes names, drops the collection itself for child listings. **XXE hardening:** disallows DOCTYPE declarations, disables external general/parameter entities & DTD loading, no entity expansion; malformed XML returns an empty list rather than throwing.
- `rangeRequest(url, HttpByteRange(startInclusive, endInclusive), ifRangeEtag)` builds a `GET` with `Range: bytes=start-end`, `Accept: */*`, `Accept-Encoding: identity`, optional `If-Range: <etag>` (only send when ETag is strong/known). `HttpByteRange.headerValue()` / `contentRangeHeader(totalSize)` helpers produce headers.
- Typical connects: Nextcloud/ownCloud `https://host/remote.php/dav/files/<user>/…`, generic nginx WebDAV collection URL, or LAN `http://host:port/dav/` with explicit insecure opt-in (`encrypted=false`). **No `PROPFIND` or `Range` = no reliable seek/list** — host should surface 401/403/404/405/507 clearly, re-authenticate on 401, and re-PROPFIND after 301/302 same-host redirects (max 5).
- **SMB:** the client resolves `smb://host/share/...` URIs and supports SMB 2/3 shares (host executes SMB2/3 via an Android SMB data source, e.g. SAF/SMB library; do not enable SMBv1; use NTLMv2 credentials from Keystore, read-only default). `buildPlaybackPlan` accepts direct `smb://`, `http(s)://`, `file://` paths or share-relative paths.

**Local storage:** `LOCAL_STORAGE` points at mounted paths (USB-C flash drive under `/storage/...` or app files dir); same sidecar indexing/codec/resume pipeline without network.

### 11.3 Media sidecars & indexing (`MediaSidecarMatcher`)

`MediaSidecarMatcher.index(files)` scans a directory listing and returns `MediaLibraryIndex { bundles, audioFiles, unmatchedSubtitles, otherFiles }`; `match(files)` returns `List<MediaBundle>`; `subtitlesFor(video, files)` finds sidecars.

- `MediaFile(name, path, sizeBytes, lastModifiedEpochMillis, isDirectory, extension, baseName, kind)`; kinds `DIRECTORY, VIDEO, AUDIO, SUBTITLE, OTHER`.
- Subtitle sidecar patterns: exact basename `.srt/.vtt/.ass/.ssa` (`EXACT`), language variants (`movie.en.srt`, `movie.forced.en.vtt`, `movie.en.forced.srt`, ISO-639 tags, `sdh`/`cc`/`hi` flags → hearing-impaired, `forced`, `default`), and flags in language-tag positions (e.g. `film.en.forced.srt`). `SubtitleFormat` (`SRT`, `VTT`, `ASS`, `SSA`, `UNKNOWN`), `SubtitleMatchType` (`EXACT`, `LANGUAGE_VARIANT`, `FLAG_VARIANT`). `MediaBundle.preferredSubtitle` / `subtitlesForLanguage(tag)` (English-first `en`) feed the subtitle translator/cinema overlay.
- External audio sidecars are grouped by base name; unmatched subtitles are reported separately so the UI can still expose them.

### 11.4 Codec scoring for Snapdragon Reality Elite (`SnapdragonRealityEliteCodecScorer`)

`MediaProbe(video: VideoStreamInfo?, audioTracks: List<AudioStreamInfo>, container = "matroska", durationMs)`; `VideoStreamInfo(codec, profile, width, height, frameRate, bitDepth, bitrateKbps, colorProfile)`; `AudioStreamInfo(codec, channels, sampleRateHz, bitrateKbps, objectAudio, isDefault)`. `ColorProfile`: `SDR, HDR10, HDR10_PLUS, HLG, DOLBY_VISION`. `PlaybackSupport`: `HARDWARE, HARDWARE_LIMITED, SOFTWARE_FALLBACK, UNSUPPORTED`.

Capability table (Wave 4):

| Codec | Max res | Max fps | Depth | Max bitrate | HW | Color profiles | Base score |
| :--- | :---: | :---: | :---: | :---: | :---: | :--- | :---: |
| AV1 | 7680×4320 | 60 | 10 | 120 Mbps | yes | SDR, HDR10, HDR10+, HLG | 100 |
| HEVC | 7680×4320 | 60 | 10 | 120 Mbps | yes | SDR, HDR10, HDR10+, HLG, Dolby Vision | 95 |
| VP9 | 7680×4320 | 60 | 10 | 100 Mbps | yes | SDR, HDR10, HLG | 88 |
| H.264 | 4096×2160 | 60 | 8 | 60 Mbps | yes | SDR | 76 |
| Opus | 8 ch | 48 kHz | — | 512 kbps | yes | — | 98 |
| AAC | 8 ch | 48 kHz | — | 320 kbps | yes | — | 95 |
| EAC3 | 8 ch | 48 kHz | — | 768 kbps | yes (object audio) | — | 93 |
| AC3 | 6 ch | 48 kHz | — | 640 kbps | yes | — | 90 |
| FLAC | 8 ch | 192 kHz | — | 6 Mbps | yes | — | 88 |
| Vorbis | 8 ch | 48 kHz | — | 512 kbps | yes | — | 84 |
| MP3 | 2 ch | 48 kHz | — | 320 kbps | yes | — | 82 |
| Dolby TrueHD | 8 ch | 192 kHz | — | 18 Mbps | **no** (object audio metadata yes) | — | 68 |

`scoreVideo` / `scoreAudio` penalize unsupported profiles, depth, resolution, fps, bitrate or color profile; `score(probe)` returns `CodecCapabilityReport { videoScore, audioScore, audioScores, overallScore, support, hardwareDecode, recommendedRefreshHz, notes }`; `recommendedRefreshHzFor(frameRate)` picks 120/90/72 Hz targets based on frame rate. `bestVideoStream(streams)` selects the highest-scoring stream. Use this to decide Direct Play vs. transcode, and to surface codec warnings before playback (e.g. TrueHD software fallback). MHD/HDR bitstreams decode through hardware and then pass through the HDR tone mapper stage.

### 11.5 Byte-range prefetch, resume positions & playback plan

- **`PrefetchConfig`:** `chunkSizeBytes = 1,048,576` (1 MiB), `readAheadChunks = 4`, `maxPrefetchBytes = 16 MiB`. `HttpByteRangePrefetchPlanner.planAtTime(fileSize, positionMs, durationMs, config)` maps time→byte offset proportionally (`timeToByteOffset`, `byteOffsetToTimeMs`), then `planFromOffset` emits a list of inclusive `HttpByteRange` requests of up to chunk size, capped by read-ahead/max bytes/file size. `mergeRanges` coalesces adjacent/overlapping ranges (gap tolerance) for HTTP/2 connection reuse; `parseContentRange("bytes start-end/total")` validates `206` responses (rejects invalid ordering / end ≥ total; supports unknown total `*`).
- `LocalNetworkMediaClient.buildPlaybackPlan(share, media, probe, positionMs, durationMs, etag)` produces `LocalPlaybackPlan { mediaKey, streamUrl, resumePositionMs, codecReport, prefetchPlan, rangeRequests }`; if `positionMs > 0` uses that, otherwise reads `ResumePositionStore`. `rangeRequests` are ready `HttpRequestSpec`s with `Range`/`If-Range`.
- **`ResumePositionStore`:** JSON-backed via `ResumePositionStorage` (`InMemoryResumePositionStorage`, `FileResumePositionStorage`); schema version 1; `savePosition(mediaKey, positionMs, durationMs, completed?)`, `positionFor`, `resumePositionMs` (0 for completed/unknown), `markCompleted`, `markInProgress`, `remove`, `clear`, `allPositions`. Completion is automatic when remaining `≤ 15 s` (`DEFAULT_COMPLETION_REMAINING_MS = 15_000`) or progress `≥ 0.98` (`DEFAULT_COMPLETION_PROGRESS = 0.98`); positions clamp to `[0, duration]`; canonical keys trim/normalize; invalid stored entries are ignored. `LocalNetworkMediaClient.rememberPosition` / `resumePositionMs` wrap the store.
- **Host execution guidance:** send the planned range requests concurrently (bounded by 2–4 in flight), request `Accept-Encoding: identity`, verify `206`/`Content-Range`; on `200` ignore range planning (sequential fallback) and warn; pass the stream URL with auth headers directly to the media data source, never logging tokens. Cache directory listings/subtitle metadata for ~30 s, artwork/thumbnails on disk, not full media unless "download for offline".

### 11.6 Universal cross-app queue (`UniversalMediaQueue`)

`MediaSource`: `PLEX`, `JELLYFIN`, `YOUTUBE`, `SPOTIFY`, `LOCAL_VIDEO` (audio-only: Spotify). `QueuedMediaItem(id, title, source, mediaId, durationMillis, streamUrl?, artworkUrl?, subtitle?, addedAtMillis, isLive, tags)` with `identity = "SOURCE:id"`, `sanitized()` (trim titles/tags, live durations 0). `RepeatMode { OFF, ONE, ALL }`. `UniversalMediaQueueState(schemaVersion = 1, items, currentIndex, repeatMode, shuffleEnabled, history, positionMillis, updatedAtMillis)`.

`UniversalMediaQueue` API: `enqueue` (single/list; dedupes by id/identity), `playNext`, `moveItem`, `removeItem`, `removeAt`, `clear`, `setRepeatMode`/`cycleRepeatMode`, `setShuffleEnabled` + seeded `shuffle(seed)` (deterministic across devices for Watch Party), `advance`, `previous`, `playAt`, `playItem`, `upNext(limit = 5)`, `seekTo`, `snapshot`, `toJson()` / `fromJsonOrNull()` (schema-checked), history capped at 100, state flow. This unifies Plex/Jellyfin/YouTube/Spotify/local entries across cinema, music and podcast sessions; queue adapters resolve playable streams per item.

---

## 12. Karaoke Engine

### 12.1 Scope

`com.bloodaura.workspace.media.SpatialKaraokeEngine` (in `SpatialKaraokeEngine.kt`) delivers the Wave 4 **spatial karaoke lyric ribbon + vocal-reduction engine**: LRC / Enhanced-LRC parsing, a three-row 3D lyric ribbon with per-word fills, an optional pitch-guide target bar, key transposition and a bass-preserving stereo vocal cancellation filter. It does **not** include microphone pitch scoring or stem separation; those are host-side extensions (pitch-guide notes can come from a MIDI/melody chart and a scoring layer can compare captured vocal pitch against them).

### 12.2 LRC / Enhanced-LRC parser

`LrcParser.parse(text, fallbackEndMillis, defaultLastLineDurationMillis = 5000 ms)` → `LrcDocument(metadata, lines)`:

- Handles BOM, CRLF/CR/LF; ignores blank lines.
- Timestamps `[mm:ss]`, `[mm:ss.xx]`, `[mm:ss.xxx]`, `[mm:ss:xx]`; multiple leading timestamps on one line (`[00:10.00][01:20.00]Chorus`) create separate timed lines.
- Metadata tags: `[ti:title]`, `[ar:artist]`, `[al:album]`, `[au:author]`, `[by:lyricist]`, `[offset:+/-ms]` (positive delays lyrics; applied to timing), `[length:mm:ss]`; unknown tags preserved in `metadata.extra`. `durationMillis = max(metadata.lengthMillis, last line end)`.
- **Enhanced LRC** inline word tags `<mm:ss.xx>` produce exact `LyricWord`s; trailing end tag or next line boundary determines line end. Plain LRC lines without word tags synthesize proportional/estimated word timings (`LyricWord.estimated = true`) so the ribbon still fills per word.
- `LyricLine(index, startMillis, endMillis, text, words, enhanced)`; helpers `isActiveAt(pos)`, `progressAt(pos)`, `hasWordTimings`. `LrcDocument.lineIndexAt(pos)` / `lineAt(pos)` / `previousLineIndexAt(pos)` / `nextLineIndexAt(pos)` are binary-search safe (return `-1` in gaps/before/after); `LrcMetadata` carries title/artist/album/author/lyricist/offset/length/extra.

### 12.3 Three-row spatial lyric ribbon

`RibbonSpatialStyle` defaults place the ribbon in front of the viewer (viewer-local anchor convention `+X right, +Y up, −Z forward`):

| Slot | Anchor (x, y, z) | Scale | Opacity | Curvature |
| :--- | :--- | :---: | :---: | :---: |
| `CURRENT` | `(0, 0, −2.0 m)` | 1.0 | 1.0 | `16°` |
| `PREVIOUS` | `(0, +0.26 m, −(2.0 + 0.18) m)` | 0.84 | 0.48 | `10°` |
| `NEXT` | `(0, −0.26 m, −(2.0 + 0.18) m)` | 0.84 | 0.48 | `10°` |

Configurable fields: `distanceMeters` (default 2.0), `rowSpacingMeters` (0.26), `contextDepthStepMeters` (0.18), `currentCurvatureDeg` (16), `contextCurvatureDeg` (10), `contextScale` (0.84), `contextOpacity` (0.48). `anchorFor(slot)`, `scaleFor`, `opacityFor`, `curvatureDegFor` return slot styling; missing edges are null; `KaraokeRibbonWindow` exposes `previous/current/next`, `activeWordIndex`, `wordProgress`, `lineProgress`, `visibleLines`, `isEmpty`.

`RibbonLyric` / `RibbonWord`: text, start/end, fill progress (`0..1`), active flag, estimated flag; `activeWordIndex` is the sounding word in the current line. Rendering uses the additive palette (crimson `#FF3B5C` / cyan `#38BDF8`; fill sweeps per word, unsung portion dimmer). No opaque backgrounds; keep rows inside the comfort cone at distance ≥ 2 m.

### 12.4 Pitch guide and key transposition

- `PitchGuideNote(startMillis, endMillis, midiNote, …)` — sorted/clamped guide notes (MIDI `0..127`, invalid durations dropped). `PitchGuideTargetBar` renders a target bar over the lyric ribbon; when no guide is set, the engine can fall back to line-based targets. `PitchGuideNote.frequencyHzForMidi` uses `440·2^((m−69)/12)`, `noteNameForMidi`, `normalizedPitchForMidi`, bar range default MIDI `36..84`, concert A = MIDI 69 / 440 Hz.
- **Key transpose:** `setKeyTranspose(semitones)` / `transposeBy(delta)` / `resetKeyTranspose()`, clamped `−12 .. +12` semitones (`MIN/MAX_TRANSPOSE_SEMITONES`). Transposition applies to the target pitch bars/guide so displayed targets match a transposed backing track. The host applies matching pitch-shift/key change to the backing audio (preserving tempo) and updates the melody guide.
- **Transport:** `play`, `pause`, `togglePlayback`, `seekTo(ms)`, `seekToSeconds`, `seekBy`, `advanceBy(ms)` / `advanceBySeconds` (while playing), `restart`. State fields include document, position, duration, isPlaying, ribbon, vocalCut, keyTransposeSemitones, pitchGuide, pitchGuideBar, revision, timestamps; aliases `targetPitchBar`, `keyTranspose`.

### 12.5 Bass-preserving vocal cancellation filter

`VocalCancellationFilter(sampleRateHz = 48_000, bassCrossoverHz = 180f)` is a stateful streaming DSP filter. It splits L/R at 180 Hz into low/high bands with 2nd-order Butterworth low-pass (Q = 0.7071), passes the low band (bass/kick) untouched, and in the high band blends classic side cancellation by `vocalCut ∈ [0, 1]` (`0` = exact bypass; `1` = full center-high cancellation):

```
lowL = LP(L)             lowR = LP(R)
highL = L − lowL         highR = R − lowR
side  = (highL − highR) · vocalCut
outL  = lowL + highL·(1 − vocalCut) + side
outR  = lowR + highR·(1 − vocalCut) − side
```

Properties: at `vocalCut = 1`, high band becomes `(highL − highR)` / negated, cancelling center-panned vocals above 180 Hz while preserving bass; at `0`, `low + high == input` (transparent). `vocalCut` clamps to `0..1`, NaN → 0. Methods: `processSample(left, right, vocalCut) → StereoFrame`, `process(left, right, vocalCut) → StereoBuffer` (non-mutating), `processInPlace(left, right, vocalCut)` (alloc-free), `reset()` (clear filter history on seek/track change). Thread-safe via synchronization; `SpatialKaraokeEngine.setVocalCut`, `toggleVocalReduction`, `processStereo`, `processStereoFrame`, `resetVocalFilter` wrap the filter and state.

Limitations: center channel extraction only cancels equal-level, phase-coherent center content; true stereo vocals/instruments partially survive. A host neural 4-stem separator (optional, NPU/CPU) can replace or blend with this DSP path; keep the DSP fallback for offline/low-power.

### 12.6 Host integration

Decorations: lyric document + ribbon → Compose additive overlay (three-row lyric cards with per-word progress fills, target pitch bar, current/next words), audio path = backing track → `VocalCancellationFilter` → backing EQ/gain + optional host vocal capture (4-mic beamforming) → `karaoke_vocal`/`VOCAL` EQ → `INTIMATE_LOUNGE`/dry room → mix → master 10-band EQ. Keep mic monitoring latency low and calibrate delay if scoring is added. Voice examples: "Start karaoke", "Load lyrics", "Key up one", "Reduce vocals", "Restart lyrics".

---

## 13. Podcast & Audiobook Deck

### 13.1 Scope and modules

`com.bloodaura.workspace.media.SpatialPodcastAudiobookDeck` (in `SpatialPodcastAudiobookDeck.kt`) covers podcast and audiobook playback control: RSS 2.0 / Atom feed parsing, item selection, chapter timelines, variable speed, RMS silence analysis/skipping/trimming, gentle sleep timer with audio/brightness/electrochromic dimming, and timestamped voice-note bookmarks with JSON persistence. Network fetching of feeds/audio and speech-to-text for voice notes are host responsibilities.

### 13.2 RSS / Atom feed parsing (`RssAtomFeedParser`)

- Detects RSS vs Atom from root tags/items; parses CDATA titles/descriptions, XML and numeric entities, HTML-stripped summaries, whitespace normalization.
- `FeedItem(id, title, description, audioUrl?, link?, author?, imageUrl?, publishedAtMs?, durationMs, explicit)`.
- Audio URLs: RSS `<enclosure url type>` (audio MIME), `<media:content>`, Atom `<link rel="enclosure">`; fallback to item `<link>` only when no enclosure audio exists.
- `itunes:duration` accepts `HH:MM:SS`, `MM:SS`, or seconds; dates parse RFC 822 / ISO-8601; authors from `<author>`/`<itunes:author>`/Atom author; images from `<itunes:image href>`, `<media:thumbnail>`, `<image><url>`.
- `PodcastFeed(format, title, subtitle, link, items)`; `parse(xml)`, `parseItems(xml)`, `parseDurationMs(raw)`, `parseDateMs(raw)`. The parser is regex/token based and dependency-free; cap input size and treat feed content as untrusted (host URL/MIME allowlist; reject non-audio enclosures; HTTPS preferred; limit redirects). RSS enclosures commonly cover both podcasts and audiobook chapters.

### 13.3 Chapters, speed, silence trimmer and sleep timer

- **Chapters:** `ChapterMarker(title, startMs)` → `ChapterTimeline.normalize(markers, durationMs)` sorts, dedupes by start, drops out-of-range markers, fills missing titles ("Chapter N"), computes `endMs` from next marker or duration (`UNKNOWN_END_MS` sentinel), contiguous indices. `indexAt(chapters, positionMs)` returns chapter index or `-1` before the first marker. Deck API: `setChapters`, `clearChapters`, `seekToChapter(index)`, `nextChapter()`, `previousChapter(restartThresholdMs = 3000 ms)`, `currentChapterIndex`.
- **Speed (`PlaybackSpeed`):** `MIN 0.75f`, `MAX 3.0f`, `DEFAULT 1.0f`, presets `[0.75, 1.0, 1.25, 1.5, 1.75, 2.0, 2.5, 3.0]`; `clamp`, `nextPreset`, `previousPreset`; deck `setSpeed`, `speedUp`, `speedDown`; playback clock `tick`/`advancePlayback` advances media position scaled by speed (host applies pitch-preserving time-stretch to audio; subtitle/transcript timing follows media time).
- **RMS silence trimmer (`RmsSilenceTrimmer`):** sample rate `16 kHz` default, window `20 ms`, RMS threshold `0.02` normalized amplitude (`[-1, 1]`; Short PCM divided by 32768), minimum silence `250 ms`, padding `60 ms` around speech. `analyze(samples) → SilenceAnalysis { sampleRateHz, thresholdRms, totalSamples, totalDurationMs, skippedRegions, keptSegments, skippedDurationMs, keptDurationMs, trimmedFraction, hasSkippableSilence, isSilentAt(pos), skipFrom(pos) }`; `trim(samples)` returns compacted samples. `SilenceRegion(startSample, endSample, startMs, endMs, rms)`; `KeptSegment`. `SilenceAnalysis.skipFrom(position)` snaps out of a skipped region to its end. Deck `analyzeSilence`, `setSilenceSkipEnabled` (default true), `clearSilenceAnalysis`, `silenceSavedMs`; `tick`/`advancePlayback` skip detected silence while enabled.
- **Gentle sleep timer (`GentleSleepTimer`):** phases `IDLE, RUNNING, FADING, COMPLETED`; remains at full volume/brightness until the final `fadeWindowMs = 60_000 ms`, then eases audio volume toward 0, lowers display brightness toward `minDisplayBrightness = 0.15` (from `baseDisplayBrightness = 1`), and ramps the electrochromic dimmer from its base level (default 2) up to level `5` (cinema blackout) using smoothstep curves; on completion the state rests at `audioVolumeScale = 0`, minimum brightness and dimmer level 5. `cancel()` restores base brightness, volume and dimmer level.
- **Voice-note bookmarks (`VoiceNoteBookmark`):** `id`, `itemId`, `itemTitle`, `positionMs`, `chapterIndex?`, `chapterTitle?`, `note`, `createdAtMs`, `durationMs`. Deck `addVoiceNote(...)`, `deleteBookmark(id)`, `currentItemBookmarks`, `seekToBookmark(id)`, `exportBookmarksJson(prettyPrint)`, `importBookmarksJson(json)`; codec encodes raw array or `VoiceNoteArchive` envelope (`version = 1`), tolerates unknown keys, returns empty on invalid. Works well with voice capture: "Bookmark this at 12:30 — great point about sleep" creates a timestamped note tied to the episode/chapter.

### 13.4 Deck state and API

`DeckState { feed, itemIndex, isPlaying, positionMs, durationMs, speed, volume, chapters, currentChapterIndex, silenceAnalysis, silenceSkipEnabled, silenceSavedMs, sleepTimer, bookmarks }`; derived `currentItem`, `currentChapter`, `remainingMs`, `effectiveVolume`, `effectiveDisplayBrightness`, `effectiveElectrochromicLevel`, `currentItemBookmarks`.

Controller: `loadFeed(xml)`/`setFeed(feed)` (auto-selects item 0), `selectItem(index)`/`selectItemById`, `nextItem`/`previousItem`, `setDuration`, `setChapters`/`clearChapters`, `seekToChapter`/`nextChapter`/`previousChapter`, `play`/`pause`/`togglePlay`/`seekTo`/`skipBy`, `tick(nowMs)`, `advancePlayback(deltaRealMs)`, `setSpeed`/`speedUp`/`speedDown`, `setVolume(0..1)`, `analyzeSilence`/`trimSilence`/`setSilenceSkipEnabled`/`clearSilenceAnalysis`, `startSleepTimer`/`cancelSleepTimer`, `addVoiceNote`/`deleteBookmark`/`exportBookmarksJson`/`importBookmarksJson`/`seekToBookmark`. State is published through `StateFlow<DeckState>` protected by an internal lock; `tick` is idempotent per timestamp and handles sleep fade + silence saving.

### 13.5 Spatial presentation & host integration

- Audio route: feed audio → host decoder → **10-band `VOICE_PRESENCE`** (or `BOSE_OPEN_EAR_COMP` for audiobooks) → `SoftKneeLimiter` / loudness normalization (−16 LUFS target) → **`DRY_STUDIO`** early-reflection room (wet ≤ 0.2) → 6DoF HRTF panner → master limiter → Bose open-ear speakers.
- Keep the podcast panel in the Command Center peripheral arc (or promote to hero with artwork + transcript). `spatialAnchorAudio` pins voice to the panel; when NeuTTS speaks or the user talks, `MultiWindowAudioMixer` ducks the podcast by −14 dB (60 ms attack / 320 ms release) and restores smoothly. Sleep timer dimming is coordinated with `ElectrochromicDimmerController` and `set_display_brightness`.
- **Transcripts & transcripts-as-captions:** the Wave 4 deck parses feed items but not Podcasting 2.0 transcript files; host can attach SRT/VTT via `LiveSubtitleTranslator` or future transcript loader and render translated/cued captions through the same word-timed overlay geometry (`VoiceTelemetry`/`WordTiming`). Refresh feeds with conditional GET (ETag/Last-Modified), background retry with backoff, Wi-Fi-only downloads, and private-network SSRF guards in the host fetcher.
- Voice integration examples: "Open my podcasts", "Play episode 42", "Speed 1.5", "Skip forward 30 seconds", "Skip silences", "Start a 45-minute sleep timer", "Bookmark this".

---

## 14. Integration, Protocol & Voice Surface

### 14.1 Existing commands unchanged

`shared/protocol/aura_commands.json` remains the canonical schema for the existing 24 commands (`switch_mode`, `media_control`, `audio_control`, `set_display_brightness`, `set_refresh_rate`, `set_electrochromic_dimming`, `open_app`, `arrange_workspace`, `pin_window`, `gaze`, etc.) dispatched by `AuraCommandDispatcher` and exposed through `AuraToolDefinitions` / OpenAI subscription tools. Wave 4 engines are additive libraries consumed by the workspace/voice layer; where the dispatcher already routes `audio_control`/`media_control`/`switch_mode`, the Wave 4 implementations plug in behind those handlers without breaking existing wire contracts.

### 14.2 Recommended Wave 4 wire/voice extensions (integration checklist)

The Wave 4 feature agents landed engine/unit modules; wiring the following command names into `aura_commands.json` and `AuraCommandDispatcher` is the integration step (Wave 12 "End-to-End Wiring"). These names are the recommended, collision-free mapping of each module to existing voice patterns:

| Suggested command | Maps to engine API | Example voice utterance |
| :--- | :--- | :--- |
| `hdr_tone_map` | `AdditiveHdrToneMapper`: `setPreset`, `setDimmingLevel`, `setTransfer`, `setToneCurve`, `update { peakNits/kneeStart }` | "Use IMAX Vivid HDR", "Set film knee to 0.9", "Warm night LUT" |
| `stereo_calibration` | `Stereo3DTuner`: `detectFormat`, `sanitizeCalibration`, `validateComfort`, `enforceComfort` | "Detect 3D layout", "Set my IPD to 63", "Swap left and right eyes", "Check 3D comfort" |
| `parametric_eq` | `ParametricEqEngine`: `setPreset`, `setBandGainDb`, `setBandGainsDb`, `snapshotGainsDb`, `reset`, `processBlockNormalized` | "Use IMAX Sub Punch", "Boost 62 hertz by three", "Flat EQ", "Reset EQ" |
| `spatial_room` | `AcousticRoomSimulator` + `EarlyReflectionTapDelayProcessor`: preset, tap wet/dry | "Set the room to IMAX Hall", "Dry studio mode" |
| `watch_party` | `WatchPartySyncEngine`: `createRoom`, `joinPeer`, `proposePlaybackChange`, `castVote`, `handoffHost`, `disconnectPeer`, `sendReaction`; wire via `WatchPartyMessageCodec` | "Start a watch party", "Vote to pause", "Hand off hosting", "Send a heart" |
| `ceiling_posture` | `NeckPostureMonitor`: `process(sample)`, `state`, `autoModeEnabled`, calibration offsets | "Use ceiling cinema", "Recenter ceiling screen", "Start a 20-minute break" |
| `sports_multiview` | `SportsMultiviewEngine`: `setLayout`, `setFeeds`, `soloAudio`, `promoteToHero`, `pinScoreTicker`, `handleVoiceCommand` | "Switch to 4-box", "Switch to hero plus five", "Solo audio on Lakers", "Promote Chiefs to hero" |
| `media_discovery` / `media_share` | `MediaServerDiscoveryStore.upsert`, `MediaServerAuthHeaders`, `NetworkShareConfig.validate`, `LocalNetworkMediaClient.propfindRequest/buildPlaybackPlan`, `ResumePositionStore` | "Scan for Plex servers", "Add SMB share", "Resume where I left off" |
| `media_queue` | `UniversalMediaQueue`: `enqueue`, `playNext`, `shuffle(seed)`, `setRepeatMode`, `advance` | "Add to queue", "Play next", "Repeat all" |
| `karaoke` | `SpatialKaraokeEngine`: `loadLyrics`, `play/pause/seek`, `setKeyTranspose`, `setVocalCut`, `setPitchGuide`, `processStereo` | "Start karaoke", "Load lyrics", "Key up one", "Reduce vocals" |
| `podcast_deck` | `SpatialPodcastAudiobookDeck`: `loadFeed`, `selectItemById`, `play/pause/tick`, `setSpeed`, `setChapters`, `analyzeSilence`, `startSleepTimer`, `addVoiceNote` | "Play my podcast", "Speed 1.25", "Skip silences", "Sleep in 30 minutes", "Bookmark this" |

When adding these to `aura_commands.json`: keep `schemaVersion` bumping policy (additive only within v1 if consumers ignore unknown properties), add matching tool definitions in `AuraToolDefinitions`, voice parser patterns in `site/js/voice-parser.js`/`AuraVoiceCapture`, and conformance tests in `tests/conformance.test.mjs`.

### 14.3 Cross-feature session recipe

A complete movie night uses: `open_app`/media adapter → Direct Play → `AdditiveHdrToneMapper` (`IMAX_VIVID`, dimming 5, peak from `set_display_brightness`) → `Stereo3DTuner` (auto-detect, enforce comfort) → `ParametricEqEngine` (`IMAX_SUB_PUNCH` + `processBlockNormalized`) → `AcousticRoomSimulator` (`IMAX_HALL` ER taps) → `HeadTrackedHrtfPanner` (6DoF anchors) → `WatchPartySyncEngine` (if shared) → `ReactiveAmbilightEngine` (32-zone rim) → `NeckPostureMonitor` (auto `LIE_FLAT_CEILING` when reclining; strain nudges). Store settings in `WorkspaceSnapshotStore` (except credentials and live party state).

---

## 15. Performance & Thermal Budgets

| Path | Wave 4 implementation | Estimated cost | Notes |
| :--- | :--- | :---: | :--- |
| HDR tone map + LUT + ambient floor (1920×1200) | `AdditiveHdrToneMapper` (float math per pixel; shader/NEON port recommended for 4K) | < 1.8 ms / frame CPU target; LUT/display LUT near-zero | 90 Hz budget 11.1 ms; could run per-pixel on CPU for 1080p, move to Adreno shader/RenderEffect for 4K. |
| 10-band EQ + limiter | `ParametricEqEngine` (10 biquads + limiter, DF2T, zero alloc) | < 0.15 ms per 128-sample block | 48 kHz, stereo; BS.1770 loudness analysis heavier (`processBlockNormalized`), use on voice/podcast/karaoke buses. |
| 6DoF HRTF | `HeadTrackedHrtfPanner` per source (trig + logs, ~18 gain ops) | < 0.05 ms per source per 128-block | 8–12 sources < 0.6 ms; panAll allocation is one frame per source. |
| Acoustic rooms | `AcousticRoomSimulator` solve (6 images) + `EarlyReflectionTapDelayProcessor` | Solve negligible; taps ≈ taps × samples ops | Re-solve on pose change, not every block; 6 taps stereo < 0.3 ms/block. |
| Watch Party engine | state maps + JSON codec + timer | negligible CPU; network < 20 kbps | Ping ~1 Hz; 11-sample clock window; use 5/6 GHz Wi-Fi. |
| Multiview | `SportsMultiviewEngine` geometry for ≤ 6 tiles | negligible geometry; decode-bound | 4–6 hardware decoders; thermal governor should drop feeds to 720p60 or bench feeds when warm; 4-Box is lighter than Hero+5. |
| Network media | PROPFIND/range GET planning + sidecar index | negligible CPU; network 18–90 Mbps | Prefetch 4 × 1 MiB = 4 MiB in flight, 16 MiB cap; 5–6 GHz Wi-Fi/Ethernet. |
| Karaoke engine | LRC parse + 2 biquads (vocal filter) + ribbon state | very low CPU | Optional NPU stem separation is host-side; offline DSP works everywhere. |
| Podcast deck | feed regex parse (cap size), RMS scan (O(n) samples), timer ticks | < 1–2% CPU typical | RMS scan at 16 kHz mono; run on background dispatcher for large files. |
| Reactive ambilight | 32-zone frame sampling + smoothing | < 0.5 ms/frame if downsampled | Sample active video downscaled; skip when ambient glow disabled or dimming 5. |

**Thermal playbooks:** For long 4K HDR/3D sessions, lower `peakNits` via `set_display_brightness` to 50–70% and use dimming 5; 72 Hz refresh for 24 fps films reduces display power. In multiview, bench feeds or drop rail tiles to 720p rather than throttling the whole session. Run karaoke neural stems only when `THERMAL_STATUS_MODERATE` or better; otherwise use the DSP `VocalCancellationFilter`. Keep vents clear; park unused panels via left-flick; off-FOV panels hibernate via existing power management. Network prefetch buffers 4 MiB × in-flight requests; on memory pressure drop prefetch to 1–2 chunks rather than stalling playback.

---

## 16. Verification & Conformance Tests

### 16.1 Commands

```sh
# Fast Node suite (includes Wave 4 web + cinema stage tests)
npm test
# Subsets
node --test tests/aura-cinema.test.mjs tests/spatial-audio.test.mjs
node --test tests/watch-party-demo.test.mjs tests/audio-visualizer.test.mjs
node --test tests/protocol.test.mjs tests/conformance.test.mjs tests/site.test.mjs

# Android JVM unit tests
cd android && gradle :core-xr:testDebugUnitTest :feature-workspace:testDebugUnitTest
# Full Android build/test gate (per CONTRIBUTING.md)
cd android && gradle testDebugUnitTest assembleDebug --no-daemon
```

### 16.2 Coverage map

| Module | Test class / file | Key checks |
| :--- | :--- | :--- |
| `AdditiveHdrToneMapper` | `android/core-xr/src/test/.../optics/AdditiveHdrToneMapperTest.kt` | Defaults, PQ/HLG anchors & round-trips, BT.2020→sRGB gamut compression, ACES/Reinhard curves, soft shoulder monotonic/no-clamp, LUT presets zero-preservation, ambient floor levels 0..5 & exact black, ARGB/hex packing, clamping/sanitization. |
| `ParametricEqEngine` | `.../audio/ParametricEqEngineTest.kt` + `tests/audio-visualizer.test.mjs` | Biquad math/stability, preset recall & custom fallback, band clamping, zero-alloc processing, limiter ceiling/knee, BS.1770 LUFS/gain, normalized processing; web preset catalog, exact composite curve, 32-band synthetic spectrum, layout mapping, DOM mount lifecycle. |
| `HeadTrackedHrtfPanner` | `.../audio/HeadTrackedHrtfPannerTest.kt` | ITD Woodworth-Schlosberg & sign, ILD shadow formula & bands, pinna elevation/rear/front cues & notch, quaternion listener orientation & translation, distance/air absorption, gain clamp/mute, invalid listener silence, panAll ordering. |
| `AcousticRoomSimulator` | `.../audio/AcousticRoomSimulatorTest.kt` | Preset dimensions/areas/absorption/RT60 ordering, Sabine formula & speed-of-sound scaling, image-source solve per wall, delay/path/gain/azimuth/pan assertions, ring-buffer tap-delay mono/stereo/interleaved, block boundaries, reset. |
| `NeckPostureMonitor` | `.../ergonomics/NeckPostureMonitorTest.kt` | Hysteresis thresholds/hold times per zone, auto mode switch, ceiling active flag, strain axis/excess/grace/fatigue, break & strain nudges, snooze/ack, doff reset, screen reorientation smoothing/slew/settle. |
| `Stereo3DTuner` | `.../cinema/Stereo3DTunerTest.kt` | Format detection tokens/resolutions/confidence, UV/pixel crops, swap eyes, vergence/disparity math, comfort validation/zones/source range, depth gain/calibration sanitization, subtitle pop-out safety. |
| `ReactiveAmbilightEngine` | `.../cinema/ReactiveAmbilightEngineTest.kt` | 32-zone layout, black-bar detection, attack/release smoothing, dimming attenuation, saturation/luma caps, ARGB packing. |
| `WatchPartySyncEngine` | `.../media/WatchPartySyncEngineTest.kt` + `tests/watch-party-demo.test.mjs` | Room create/join/ready, host-only enforcement, NTP median filter/RTT rejection, drift deadband/rate nudge/hard seek bounds, consensus quorum/TTL/voting, explicit + disconnect handoff election, reactions TTL/dedupe, message codec round-trip, web sim nudge math/markup/mount. |
| `SportsMultiviewEngine` | `.../media/SportsMultiviewEngineTest.kt` | Layout switching & bench, slot poses within FOV/comfort, audio solo invariant, gaze solo, mute/unmute, promote-to-hero, score ticker pin/rotation, voice commands, state normalization/no-op revisions. |
| `LocalNetworkMediaClient` & discovery | `.../media/LocalNetworkMediaClientTest.kt`, `MediaServerDiscoveryTest.kt`, `UniversalMediaQueueTest.kt` | Share URI building/validation/password redaction, PROPFIND request/XML parsing/XXE guards, sidecar matching, codec scoring boundaries, range planning/Content-Range parsing/merging, resume store completion/persistence, SSDP/GDM parsing, auth headers, queue lifecycle/shuffle/repeat/JSON round-trip. |
| `SpatialKaraokeEngine` | `.../media/SpatialKaraokeEngineTest.kt` | LRC metadata/timestamps/Enhanced-LRC words/offset, line index helpers, ribbon slots/anchors/progress, transpose clamp, pitch guide sorting/target bars, vocal filter bypass/cancel/bass preservation/reset, state/transport. |
| `SpatialPodcastAudiobookDeck` | `.../media/SpatialPodcastAudiobookDeckTest.kt` | RSS/Atom parser fields/durations/dates/enclosures, chapter normalization/navigation, speed clamps/presets, RMS silence analyze/trim/skip, sleep timer phases/fade/dimmer restore, voice-note bookmark JSON round-trip, deck state/transport. |
| `LiveSubtitleTranslator` | `.../voice/subtitles/LiveSubtitleTranslatorTest.kt` | SRT/VTT parsing, offsets, translation substitution, audio-description cue emission. |
| Protocol / existing | `tests/protocol.test.mjs`, `tests/conformance.test.mjs`, `tests/site.test.mjs`, Android dispatcher/cinema tests | Existing 24-command schema unchanged; Wave 4 integrations must not regress existing command behaviors, mode presets, or site checks. |

**On-device smoke:** load a Plex/Jellyfin/WebDAV HDR film (verify tone map + LUT + black transparency), play an SBS 3D title (verify UV crops + comfort warnings), run a two-peer Watch Party (verify drift HUD, pause consensus, host handoff), run 4-Box and Hero+5 multiview (verify solo audio and FOV fit), recline into Ceiling Cinema (verify auto mode, break nudge), and play a karaoke LRC + podcast with sleep timer.

---

## 17. Troubleshooting Matrix

| Symptom | Likely cause | Fix / check |
| :--- | :--- | :--- |
| HDR whites look grey/flat or too harsh | Curve/peak/knee mismatched to content or room | Check `ToneMapSettings`: default ACES + peak 1050 + knee 0.90; for HDR10 uses PQ; for HLG use `HLG_ARIB_B67`; lower peak for dark rooms/brightness; try `IMAX_VIVID` vs `REFERENCE_D65`. |
| Pure black regions glow or lose transparency | Wrong path adding lift/blur | Ensure `AdditiveHdrToneMapper` returns `DisplayColor.BLACK` for zero; don't add drop shadows or non-zero ambient floor at dimming 5; check LUT grade & compositing (no gamma-lift). |
| Shadows disappear on clear passthrough | Ambient floor intentionally 0 at dimming 5 only | At levels 0–4 ambient floor lifts shadows (18 → 0.8 nits); use dimming 5 for film; don't stack extra black lift. |
| HDR film dim in daylight | 1050-nit peak vs. ambient veiling | Use dimming 4–5, brightness 80–100%, or watch indoors; at dimming 0–2 the tone mapper assumes a high ambient floor. |
| 3D depth inverted | Eye swap / wrong half mapping | Set `swapEyes = true`; verify `StereoPackingFormat` detection (full vs half, SBS vs OU); `FULL_SBS` vs `HALF_SBS` mismatch reverses geometry. |
| 3D looks flat / squeezed | Wrong layout detected or half not scaled | Check `detectFormat` result/confidence; force `FULL_SBS`/`HALF_SBS`/`FULL_OU`/`HALF_OU`/`MV_HEVC_DUAL`; half formats need per-eye 16:9 stretch, full formats crop halves. |
| Eye strain / double edges / cross-eyed | Convergence/IPD/depth gain out of comfort | Run `validateComfort`; use `enforceComfort`; set convergence near screen distance, reduce `depthGain`, clamp subtitle pop-out, flatten curvature to 18–24°, keep hero ≥ 3 m. |
| EQ sounds distorted or clipping | Too much positive gain / limiter insufficient | Keep preset curves (they are designed within ±12 dB manual range); lower band boosts; ensure limiter enabled (threshold −1 dBFS default); use `processBlockNormalized` target −16 LUFS on voice buses. |
| EQ preset sounds like nothing changed | Preset not applied or legacy mapping gap | Call `ParametricEqEngine.setPreset(...)` and route audio through `processBlock`; once wired, confirm the workspace maps legacy IDs (`cinema_bass` → `IMAX_SUB_PUNCH`, `bose_spatial` → `BOSE_OPEN_EAR_COMP`, `gaming_footsteps` → `GAMING_FOOTSTEPS`, `voice_clarity` → `VOICE_PRESENCE`); in the web visualizer check `audio-visualizer.js` hooks `spatialAudio.setEqPreset`. |
| Audio centered / flat, no spatialization | Source mono, `spatialAnchorAudio=false`, or listener pose stale | Call `HeadTrackedHrtfPanner.pan` with current listener pose; check 6DoF head pose updates; verify source positions/world anchors; use stereo/5.1 track; for open-ear keep sources 0.5–4 m and enabled HRTF path. |
| Audio lags or swims when turning head | Pose update slow / no smoothing / wide stacking | Feed X1S poses at frame rate, filter with OneEuro, limit lookahead to 8–12 ms, keep sources ≤ 12; check output latency; avoid huge block sizes. |
| Reverb sounds muddy / echoey | Wrong room preset or too much wet | Use `DRY_STUDIO` for voice/podcast/karaoke, `INTIMATE_LOUNGE` for ceiling, `IMAX_HALL` for cinema; reduce `wetGain` (< 0.4); `CONCERT_DOME` only for music; set `wetGain = 0` to verify bypass. |
| First reflections too loud/late | `totalGain` = sqrt(1−α)/path; long paths in big rooms | Scale `wetGain` down; gate late taps; for dialogue use Dry Studio/Lounge; crossfade taps when moving sources. |
| Watch Party guests drift/seek constantly | Clock jitter, high RTT, or wrong `sync` role handling | Check `WatchPartySyncState.clockOffsetMs`/`roundTripMs`; stay on Wi-Fi 6E; let NTP window fill (11 samples); hard seek triggers ≥ 500 ms — if RTT spikes, reduce load; ensure only host calls `hostUpdatePlayback`/`hostSeek`. |
| Pause/propose does nothing | Consensus not reached or proposal expired | Check `majorityQuorum` (online peers/2+1); call `castVote` from online peers before 15 s TTL; proposer auto-approves; expire stale proposals. |
| Host left and room stalled | No online successor or guests not resynced | On `disconnectPeer` of host, earliest-joined online peer becomes host; guests call `resetClockEstimator` and ping the new host; if no online peers, recreate the room. |
| Pointer/gaze shows nothing on reactions | Clock offset wrong or TTL expired | Reactions live 2.4 s (native) / 2.2 s (web demo); `ingestReaction` converts local→host time via clock offset; verify dedupe ids. |
| Ceiling mode won't activate | Not lying flat long enough / roll too high | Pitch ≤ −72°, `abs(roll) ≤ 30°`, held ≥ 1.5 s; or `autoModeEnabled=false`. Check `PostureSnapshot.detectedZone`/`ceilingCinemaActive`. |
| Ceiling screen drifts or feels laggy | Reorientation follow limits & smoothing | Screen follows pitch only ±10°, roll ±30° around neutral with 220 ms time constant and 240°/s slew; use `snapTo`/calibration offsets (`calibrationPitchOffsetDeg`/roll) or `reset`. |
| Neck strain nudge fires too early/late | Grace period / thresholds / doff gap | Strain uses flexion >20°, extension >25°, lateral >20° sustained >20 s; breaks every 20 min; gaps >60 s reset state. Adjust `NeckPostureConfig` only for medical/comfort needs. |
| Multiview shows black tile or stalls | Too many decoders / network / slot benched | Max 6 feeds; layouts have 4/6/2 slots; benched tiles (`slotIndex=-1`) are not visible by design. Check host decoder limits/bitrate; switch to Quad or fewer feeds. |
| Multiview audio plays from wrong game | Solo state not updated | Only one tile can be audible (`audioSolo && !muted`); call `soloAudio`/`gazeSoloAudio`/`toggleAudioSolo`; setting unmuted via `setTileMuted(id,false)` solos that tile; `clearAudioSolo` mutes all. |
| Multiview tiles outside FOV | Distance/geometry/custom host pose | Engine tiles are constrained to 29.7°×19.35° half-canvas; check `tilePoses.fullyInFov`; increase viewing distance (1.2–4.0 m) or use `computePoses` output directly. |
| WebDAV listing empty / seek fails | 401/403, wrong base URL, or server ignores Range | Verify `PROPFIND` Depth 1 with XML body; base URL must point to collection; check ETag & 206 `Content-Range`; if server returns 200 to Range request, sequential fallback; HTTPS + Basic header with username. |
| SMB play fails / slow | Host SMB stack not wired, SMBv1, credentials/throughput | Ensure host SMB2/3 data source handles `smb://host/share/...`; validate `NetworkShareConfig` (`host`, `shareName`, port 445); use NTLMv2/read-only; prefer 6 GHz/Ethernet for 4K remux. |
| Plex/Jellyfin 401 or discovery misses server | Missing/expired token, no SSDP/GDM on network, wrong port | Check `MediaServerAuthHeaders` for exact provider headers (`X-Plex-Token`, `MediaBrowser ... Token`); use `GdmParser`/`SsdpParser` or manual server (`baseUrl`); verify port 32400/8096 and firewall/AP isolation. |
| Codec report says unsupported / transcode needed | Profile/depth/bitrate exceeds scorer capability or TrueHD software | Inspect `CodecCapabilityReport.notes`; use HEVC Main10/AV1 direct play; transcode exotic profiles; TrueHD falls back (object audio only, base score 68). |
| Resume starts at 0 unexpectedly | Marked completed (≤15 s remaining or ≥98%) or key mismatch | Check `ResumePositionStore.positionFor(key)`; `completed=true` returns 0; canonicalize media key (stream URL); use `markInProgress` to force. |
| Karaoke lyric ribbon missing lines | LRC timing gaps/unsupported offsets | Verify `[offset:]` sign (positive delays lyrics), Enhanced-LRC `<mm:ss.xx>` format, contiguous timestamps; ribbons show `-1` index gaps by design; check `LrcDocument.durationMillis`. |
| Karaoke vocals barely reduced / bass muddied | Center extraction limits / vocalCut too low/high | Use stereo track with centered vocal; set `vocalCut = 1`, keep bass crossover 180 Hz (bass preserved); for wide/echoed vocals use host neural stems; reset filter on seek. |
| Pitch bar wrong after key change | Guide notes not transposed / no guide | Call `setKeyTranspose` (updates pitch bar) and `setPitchGuide(notes)`; without guide engine falls back to lyric-line targets; keys clamp ±12 semitones. |
| Podcast silence skip cuts speech | Threshold/padding too aggressive or noisy audio | Lower `thresholdRms` (default 0.02 marks windows below RMS 0.02 as silence), raise `minSilenceMs` (default 250 ms) / `paddingMs` (60 ms), or disable silence skip for dense speech/music. |
| Podcast playback clock/timer jumps | `tick` called with non-monotonic time or speed change | `tick` uses monotonic timestamps; speed changes `setSpeed` clamp 0.75–3.0; `advancePlayback` scales by speed; sleep timer phases depend on monotonic clock. |
| Sleep timer doesn't restore dimming/brightness | Cancel path not called / external dimmer writes | `cancelSleepTimer()` restores base brightness & dimmer; `GentleSleepTimer` tracks base level; don't overwrite dimmer while timer is FADING. |
| Feed fails to parse | Atom vs RSS edge, malformed XML, huge payload | `RssAtomFeedParser` is tolerant but caps size/DOCTYPE? Host should cap response size; check enclosure/Atom link `rel="enclosure"`; verify `itunes:duration` format; use `parseItems` if channel metadata is odd. |

---

## 18. Related Documents

- [SPECS_XREAL_AURA.md](SPECS_XREAL_AURA.md) — XREAL Aura hardware matrix and additive optics rules.
- [CINEMA_AND_GAMING.md](CINEMA_AND_GAMING.md) — IMAX Cinema / Hyper Gaming operator guide, DP-In, gamepads, movie-night runbook.
- [GESTURES_AND_UX.md](GESTURES_AND_UX.md) — hand gestures, radial wheel, air keyboard, Puck, additive UI hierarchy.
- [VOICE_AND_OPENAI.md](VOICE_AND_OPENAI.md) — OpenAI subscription OAuth PKCE, NeuTTS Mini 1, word-timed captions, barge-in, voice cloning.
- [BLOOD_XR_PLUGIN_GUIDE.md](BLOOD_XR_PLUGIN_GUIDE.md) — Blood XR world/game authoring with `bxr.abi` v1 and the cinema stage.
- [ARCHITECTURE.md](ARCHITECTURE.md) — module map and system overview.
- [CONTRIBUTING.md](../CONTRIBUTING.md) — build/test commands and CI gates.
- [shared/protocol/aura_commands.json](../shared/protocol/aura_commands.json) — canonical existing protocol schema; see §14 for recommended Wave 4 extensions.
