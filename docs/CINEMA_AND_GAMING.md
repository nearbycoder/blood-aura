# Blood Aura — IMAX Cinema & Hyper Gaming Guide

Blood Aura turns the **XREAL Aura** into two dedicated entertainment spaces:

- **IMAX Cinema** (`imax_cinema`) — a 42° curved hero screen at 4.9 m, lenses dimmed to level 5 blackout, 90 Hz, spatial Bose audio, and a floating transport deck for Plex, Jellyfin, YouTube and 3D stereoscopic titles.
- **Hyper Gaming** (`hyper_gaming`) — a 120 Hz cockpit with USB-C DisplayPort-In passthrough for Steam Deck / PS5 / Switch / laptops, Moonlight/Sunshine and Xbox Cloud streaming, Bluetooth 5.3 gamepads, and native Blood XR 3D arcade worlds.

Both modes are plain protocol presets (`shared/protocol/aura_commands.json`): switching modes re-arranges your windows, applies the mode's dimming, refresh rate, curvature, layout and Bose EQ preset, and keeps everything resettable with a workspace snapshot.

> **Hardware prerequisites:** XREAL Aura glasses + Snapdragon Reality Elite Compute Puck running Blood Aura on Android XR. The dual Sony Micro-OLED panels are `1920 × 1200` per eye at up to `120 Hz` with 5-level electrochromic dimming (`0` clear → `5` blackout) and 1050 nits peak. See [SPECS_XREAL_AURA.md](SPECS_XREAL_AURA.md).

---

## Mode Cheat Sheet

| | **IMAX Cinema** | **Hyper Gaming** |
| :--- | :--- | :--- |
| Protocol ID | `imax_cinema` | `hyper_gaming` |
| Default dimming | **5** — Cinema Blackout | **4** — Gaming |
| Default refresh | **90 Hz** | **120 Hz** |
| Curvature | **42°** (range 0–60°) | **30°** (range 0–60°) |
| Layout solver | `cinema_hero` (min radius 2.6 m, hero up to 4.0 m wide) | `gaming_cockpit` (min radius 1.8 m, main 16:9 feed + side HUDs) |
| Bose EQ preset | `cinema_bass` (max spatial width) | `gaming_footsteps` (2–5 kHz footstep lift) |
| 3D stage panels | 3 default (hero + two side panels) | 6 default (main feed, side panels, top HUD, chat corners) |
| Primary controls | `media_control`, curvature slider, dimming, audio EQ, subtitles, ambient glow | `gaming_profile`, DP-In status, `set_refresh_rate(120)`, gamepad/audio, `launch_blood_xr_world` |
| Best paired with | Curved hero web/Android panels, headphones or quiet room | Controller or gamepad, Wi-Fi 6E, USB-C DP-In source |

Switch with voice (“Switch to IMAX Cinema and dim the lenses to 5”), the palm radial wheel sectors 2 and 3, or a tool call:

```json
{ "name": "switch_mode", "arguments": { "mode": "imax_cinema" } }
{ "name": "switch_mode", "arguments": { "mode": "hyper_gaming" } }
```

---

# Part I — IMAX Cinema

## 1. Entering & Layout

`switch_mode(mode = "imax_cinema")` performs all of the following deterministically (`AuraCommandDispatcher.handleSwitchMode`):

1. Sets mode `IMAX_CINEMA` and re-solves the workspace with **`CINEMA_HERO`** layout, default radius `3.2 m`, curvature **`42°`**.
2. Applies electrochromic dimming **level 5** (manual preset; auto-dimming turns off).
3. Requests **90 Hz** on the Micro-OLED panels.
4. Applies the `cinema_bass` Bose EQ profile.
5. Marks gaming `lowLatencyMode = false` and keeps pinned world panels anchored.

### What `cinema_hero` does geometrically

- **Hero (focused) window:** centered at azimuth `0°`, elevation `-2°`, distance at least `2.6 m` (default `3.2 m`). Its width is `max(2 × requested width, 2.4 m)`, capped at `4.0 m` and at **86% of the horizontal FOV** at that distance (~`52.8°`, fitting inside the 61.4° horizontal FOV).
- **Auxiliary windows:** fanned below the hero at elevation `-13.5°`, at `0.9 ×` radius (at least `1.8 m`), yaw constrained to `±38°`, narrower (`≤ 45%` of hero width), curvature capped at `20°`. This keeps subtitles, chat, a browser or music controls just below the movie without occluding it.
- Pinned panels (`pin_window(anchorMode = "world_6dof")`) stay where you anchored them.

The native Blood XR 3D stage mirrors the same theatre: hero glass at `5.6 × 2.4 m`, `4.9 m` ahead and `1.42 m` high; side panels at `±52°`; rear panels in an arc at `3.9 m` (see `xr-engine/stage.blood`).

**Quick commands**

```text
open_app target="Plex" kind="media_player" slot="center" widthMeters=2.6 aspectRatio=1.78 curveDeg=42
arrange_workspace layout="cinema_hero" radiusMeters=3.2 curvatureDeg=42
move_resize_window windowId="win-…" curveDeg=36
pin_window windowId="win-…" anchorMode="world_6dof"
```

> **Tip:** When the hero is focused, `arrange_workspace(cinema_hero)` re-centers it in the same step, so you can use a single voice sentence: “Arrange Cinema Hero at 42 degrees.”

## 2. Theater Controls (`CinemaTheaterOverlay`)

The floating cinema control deck overlays the bottom of the theater and exposes:

| Control | Effect | Command |
| :--- | :--- | :--- |
| **Curvature slider** (`0°–60°`) | Re-solves the hero arc live; the screen bends around your eyes | `arrange_workspace(layout="cinema_hero", curvatureDeg=…)` |
| **Electrochromic dots 0–5** | Manual lens tint; exits auto mode | `set_electrochromic_dimming(level=0..5)` |
| **AUTO** | Ambient-lux-driven auto tint | `set_electrochromic_dimming(auto=true)` |
| **AMBIENT GLOW** | Reactive ambient light washing behind the hero screen | `media_control(action="toggle_ambient_glow")` |
| **SUBTITLES** | Spatial subtitles on/off (default **on**) | `media_control(action="toggle_subtitles")` |
| **Transport** | Previous · −10 s · Play/Pause · +10 s · Next; live clock and queue item | `media_control(action="previous" \| "seek_back" \| "toggle" \| "seek_forward" \| "next", seconds=10)` |
| **BOSE EQ pills** | Switch between the four spatial presets | `audio_control(eqPreset="bose_spatial" \| "cinema_bass" \| "gaming_footsteps" \| "voice_clarity")` |

`media_control` details from the dispatcher:

- `seek_forward` / `seek_back` default to **10 seconds** when `seconds` is omitted; pass any positive number for chapter-sized jumps.
- `next` increments the queue index and resets position; `previous` decrements and clamps at item 0.
- `toggle_ambient_glow` and `toggle_subtitles` flip state immediately; subtitles default `true` and ambient glow default `true` in `AuraMediaState`.
- Playback state is stored in workspace snapshots, so a saved “movie night” restores the queue position, subtitles and glow preference.

### Electrochromic dimming levels

XREAL Aura’s 5-level electrochromic film is controlled by `ElectrochromicDimmerController`:

| Level | Label | Intended use |
| :-: | :--- | :--- |
| `0` | Clear Passthrough | Walking around, Mixed Reality Spatial Sandbox, bright room HUDs |
| `1` | Light Tint | Spatial Sandbox / social passthrough with mild contrast |
| `2` | Command Center | Default productivity arc |
| `3` | Focus | Single-window deep work |
| `4` | Gaming | Hyper Gaming cockpit |
| `5` | Cinema Blackout | IMAX Cinema full blackout, dark-room movies |

**Auto mode lux curve** (`ElectrochromicDimmerController.levelForLux`): `< 25 lx → 0`, `< 150 → 1`, `< 800 → 2`, `< 4,000 → 3`, `< 15,000 → 4`, otherwise `5`. Enable `set_electrochromic_dimming(auto = true)` for a living-room evening; switch back to manual (`level = 5`) for blackout. Recipe tip: in a dark room, pair level `5` with display brightness around 40–60% to avoid halation; in daylight, raise brightness toward 100% (~1050 nits) and use level 3–5.

### Curvature ergonomics

- `42°` is the tuned IMAX default for the `3.2 m` hero: it fills the 70° FOV edge-to-edge without requiring head turn.
- Reduce to `24°–30°` for subtitled foreign films or desktop-like browsing; increase to `50°–60°` for an enveloping arc when only one hero window is open.
- For very wide `2.39:1` films, widen the hero (`widthMeters ≈ 2.8–3.4`) and keep radius ≥ `3.2 m` so each eye’s image stays inside the FOV.
- Two-hand pinch + twist on the hero changes curvature live; the next `arrange_workspace` re-applies the solver value.

## 3. 3D Stereoscopic Playback (SBS & Over-Under)

XREAL Aura has **two independent 1920 × 1200 Micro-OLED panels** (`~64 mm` interpupillary baseline at the host boundary, `±0.032 m` per eye in the native OpenXR host). Blood Aura presents each eye its own view, so half/full **Side-by-Side (SBS)** and **Over-Under (OU)** 3D films play natively on the curved cinema screen.

### Supported stereo layouts

| Layout | How the source frame is packed | What Blood Aura does |
| :--- | :--- | :--- |
| **SBS (full)** | Left image left half, right image right half of a `32:9` / dual-wide frame | Splits the decoded frame; sends left half to the left eye, right half to the right eye, each at full per-eye sharpness |
| **SBS (half)** | Two squeezed `16:9` images laid out as `32:9`, each half-width | Stretches each half to `16:9` per eye; the panel's 1920 px width restores expected geometry |
| **OU (full)** | Left image top, right image bottom of a `16:18` stacked frame | Sends top half to the left eye, bottom half to the right eye |
| **OU (half)** | Two vertically squeezed images stacked in a `16:9` frame | Expands each half to full height per eye |
| **2D (off)** | Standard frame | Duplicates/reprojects the same image for both eyes (normal viewing) |

Stereo presentation is a **player / panel display setting**, not a wire protocol command: choose `3D → Off / Auto / SBS / OU` from the media panel’s display options (or the player’s 3D menu) while the film is paused. For local files served by Jellyfin or Plex, the container flag (`stereo_mode` / `3d`) normally triggers **Auto**; web players such as YouTube 3D uploads announce the layout in the title/description, so pick **SBS** or **OU** manually.

### Calibration & comfort

1. **Correct eyes first.** If depth looks inverted (backgrounds pop out, faces look sunken), toggle **Swap L/R eyes** once. This is the single most common misconfiguration.
2. **Convergence/depth:** start with the default screen-plane convergence at the hero’s distance (`3.2 m`). If you feel cross-eyed or see double edges at the screen edges, move convergence toward the screen plane (less pop-out) rather than sitting closer.
3. **Set the hero flat-ish for heavy 3D:** curvature `18°–30°` is more comfortable than `42°` for strong SBS parallax; the edges of a sharply curved screen can exaggerate divergent parallax. Use `arrange_workspace(cinema_hero, curvatureDeg=24)`.
4. **Keep the screen at ≥ `3.0 m`.** At default radius each eye is offset `32 mm`; the dual-eye view is aligned by the host’s per-eye matrices (`setStereoEyes` / `bxr_frame` views).
5. **Pause before switching modes/layouts.** Changing curvature, mode or window geometry mid-stereo can cause a brief eye mismatch; the player should resume stereo after the rearrange completes.
6. **Brightness & dimming:** level `5` blackout + brightness 50–70% gives best perceived contrast for 3D. Do not stack subtitles inside the 3D image if the subtitle overlay makes your eyes fight for focus — keep subtitles on the lower auxiliary panel or use `media_control(toggle_subtitles)`.
7. **Take a break every 20–30 minutes** of 3D and look at a distant object. If you feel eye strain, headache or nausea, switch to 2D, lower brightness, and stop playing.

### Stereo checklist

- [ ] Hero window is a `media_player` or full-screen app at `16:9` per eye (not a portrait/ultrawide panel).
- [ ] Film is genuinely dual-view SBS/OU, not a 2D “3D” marketing video.
- [ ] Mode `Auto` (or manual `SBS`/`OU`) matches the frame layout.
- [ ] Swap L/R is off unless reversed; convergence is at default.
- [ ] Refresh is 90 Hz (Cinema default) and playback is direct-play (HEVC/AV1) to avoid frame drops.
- [ ] Wired/5–6 GHz Wi-Fi for 4K SBS; half-SBS/OU needs roughly half the bandwidth.

## 4. Bose 7.1.4 Spatial Audio

XREAL Aura’s **open-ear Bose EQ spatial speakers** are driven by Blood Aura’s `SpatialAudioRouter` (`android/core-xr/.../SpatialAudioRouter.kt`). “7.1.4” here is a **virtual spatial presentation** — a 7-bed + LFE + 4-height mix rendered binaurally/with wideners through the open-ear speakers, not twelve physical drivers.

### Bed & height mapping

| Element of 7.1.4 | In Blood Aura |
| :--- | :--- |
| Front L / C / R | Center cinema hero and nearby side panels; voice captions remain centered |
| Side L / R | Hero ±52° side panels / spatial anchors left & right of the user |
| Rear L / R | Peripheral panels behind the user in the 360° ring (rear ring at 3.9 m in the Blood XR stage) |
| LFE (.1) | `cinema_bass` low-shelf boost (+6 dB bass, +2.5 dB low-mid in the router; 82 Hz + 55 Hz shelves in the web showcase chain) |
| Height L/R front + rear (`.4`) | Per-window elevation anchors, plus height-channel content when the media app decodes Dolby Atmos / DTS:X / Auro-3D / multi-channel PCM into the Android audio bed |

Modern open-ear speakers cannot reproduce a physical subwoofer, so `cinema_bass` trades some sub-bass SPL for a deep, dialog-preserving theatre curve and a **0.70 spatial widener** for virtual width. Hats/ears remain open to the room — this is deliberate for comfort and safety; use a quiet room for the best dynamic range.

### Per-window spatial anchors

Every spatial panel has an audio anchor (`SpatialAudioAnchor`):

- `azimuthDeg`, `elevationDeg`, `distanceMeters` from the panel pose relative to your head.
- **Gain** uses inverse-distance attenuation normalized to **0 dB at 1.5 m**: `gainDb = 20·log10(1.5 / d)`, clamped to `−24 … +6 dB`. A cinema hero at 3.2 m sits around `−6.6 dB` relative; side panels at 3.8 m sit a little quieter still, so the film always dominates.
- **ITD** uses a Woodworth approximation (`sin(Δazimuth) · 0.0875 / 343 m/s`, in microseconds) for left/right instants; elevation feeds height cues and the spatially anchored soundstage.
- `spatialAnchorAudio = true` (default) makes sound follow the panel when you re-arrange the workspace, move your head or orbit the workspace; disable it for a fixed stereo mix.
- Default master volume is **70%**; `mute = true` silences all window audio; `effectiveGain` clamps the combined result to `0–1.5` so close panels can be louder without clipping.

### EQ presets

`SpatialAudioRouter.PROFILES` defines the native curves (dB relative to flat):

| Preset | Bass | Low-mid | Mid | Presence | Treble | Widener | Character |
| :--- | :-: | :-: | :-: | :-: | :-: | :-: | :--- |
| `bose_spatial` | +2.0 | +0.5 | 0 | +1.0 | +2.5 | 0.55 | Balanced open-ear stage |
| **`cinema_bass`** (Cinema default) | **+6.0** | **+2.5** | **0** | **−0.5** | **+1.0** | **0.70** | Deep LFE shelf + dialog-preserving IMAX curve |
| **`gaming_footsteps`** (Gaming default) | +1.0 | −2.5 | 0 | +4.0 | +3.5 | 0.85 | Low-mid scoop and 2–5 kHz pinpoint footsteps |
| `voice_clarity` (Focus / assistant) | −2.0 | −1.0 | +2.0 | +3.0 | +1.5 | 0.25 | Centered speech-forward curve |

The web showcase (`site/js/spatial-audio.js`) mirrors these ideas with zero-dependency Web Audio BiquadFilter chains (for example `cinema_bass`: 82 Hz +8 dB shelf, 55 Hz +4 dB peak, 260 Hz −2 dB cut, 9 kHz −1.5 dB shelf) and a `PannerNode`/stereo fallback driven by the same azimuth/elevation math.

### Audio controls

```json
{ "name": "audio_control", "arguments": { "eqPreset": "cinema_bass", "spatialAnchorAudio": true } }
{ "name": "audio_control", "arguments": { "volumePercent": 65, "mute": false } }
```

Voice examples: “Set the volume to 65 percent”, “Mute”, “Use cinema bass”, “Turn spatial audio anchoring off”, “Switch to voice clarity”. `switch_mode` automatically applies each mode's default EQ; changing EQ afterward overrides it until the next mode switch or snapshot load.

## 5. Movies, TV & Video Apps: Plex, Jellyfin, YouTube

Blood Aura runs media in three ways:

1. **Installed Android media apps** (`kind = "android_app"` or `open_app` resolves the app by package/name) — best for DRM streaming services and native playback with hardware decode.
2. **Web panels** (`kind = "web_panel"`) — Chromium/WebView panels for web players, including self-hosted Jellyfin and YouTube.
3. **Media player windows** (`kind = "media_player"`) — the default 16:9 panel sized for cinema (`0.92 m` default, hero-expanded in IMAX Cinema).

### Plex

1. Install the Plex Android app on the Aura Compute Puck (or open `https://app.plex.tv` in a web panel).
2. Say “Open Plex” (voice maps it to `open_app(target="plex", kind="media_player")`) or:
   ```json
   { "name": "open_app", "arguments": { "target": "plex", "kind": "media_player", "slot": "center", "aspectRatio": 1.78, "curveDeg": 42 } }
   ```
3. Switch to `imax_cinema` (or open Plex after switching; it becomes the hero focus). Sign in to your Plex account or point it at your local server on the same Wi-Fi 6E network.
4. Play a movie; pick **Direct Play** for 4K/HDR/3D titles to preserve quality and avoid transcoding. Use Plex’s own 3D setting for SBS/OU files, and Blood Aura’s display/player option to match the layout.
5. Use `media_control` / the cinema deck for transport, subtitles and ambient glow; the Plex app keeps its own queue and audio routing.

> **Tip:** For local 3D SBS/OU remuxes, Plex’s “Play as 3D” / file metadata plus Blood Aura’s SBS/OU presentation is the cleanest path; if the web client cannot play the codec, use the native Plex Android app or stream via Direct Play.

### Jellyfin

Jellyfin is self-hosted and works best as a web panel or the official Android app:

1. Ensure the Compute Puck and your Jellyfin server are on the same network (or VPN/funnel reachable) and the server URL answers in a browser.
2. Open it explicitly by URL:
   ```json
   { "name": "open_app", "arguments": { "target": "https://jellyfin.example.lan", "kind": "web_panel", "slot": "center", "aspectRatio": 1.78, "curveDeg": 42 } }
   ```
   or install the Jellyfin Android app and `open_app(target="org.jellyfin.androidtv")` / its package name.
3. Sign in, pick a film, and choose **Direct Play** where possible. Jellyfin’s web player supports subtitle tracks and audio track selection; toggle Blood Aura’s spatial subtitle overlay with `media_control(action="toggle_subtitles")` if you prefer the HUD captions.
4. For 3D files (SBS/OU), select the matching layout in the player and set the hero curvature to `24°–30°` for comfort.

### YouTube

- **YouTube** is in the built-in web app catalog (`https://www.youtube.com`) and the showcase’s “YouTube Cinema” entry (`media_player`).
- Open it via `open_app(target="https://www.youtube.com", kind="media_player")` or say “Open YouTube”.
- For 3D SBS/OU uploads, get the full-screen video into the hero window, pick the matching SBS/OU setting, and keep the browser panel in 16:9 (1440p/2160p when available).
- Use `media_control` for Blood Aura’s HUD transport when the player supports media session callbacks; otherwise use the YouTube controls with gaze + pinch or Puck.
- YouTube’s own subtitles/CC are independent of Blood Aura’s spatial captions; keep one set on to avoid double text.

### DRM, codecs & network notes

- Streaming services with widevine/PlayReady DRM (Netflix, Prime Video, Disney+, etc.) should run in their **Android apps** rather than embedded web views; the apps render into a Blood Aura media panel like any other Android app.
- Prefer **HEVC/H.265 or AV1** direct play for 4K and 3D; allow hardware decode on the Snapdragon Reality Elite.
- Use **Wi-Fi 6E (5/6 GHz)** within a few meters of the AP. Half-SBS/OU needs roughly the bandwidth of one 1080p stream; full 4K SBS/OU can exceed 40–80 Mbps.
- Audio stays synchronized to the locked 90 Hz panel via Android audio timestamps; if you see lip-sync drift after pausing, toggle play/pause once or reselect the audio track.

## 6. Movie-Night Runbook

1. **Set up:** “Save this workspace as movie night” after arranging Plex, a lower subtitles/chat panel, and music controls. Load later with `load_workspace_snapshot(name="movie night")`.
2. **Switch on Cinema:** `switch_mode(imax_cinema)` → 42° curve, 90 Hz, dim 5, `cinema_bass`.
3. **Adjust the room:** dimming `5` (blackout) for a dark room, or `auto=true` for a daytime living room. Set display brightness 40–70%.
4. **Open media:** Plex / Jellyfin / YouTube in the hero; pin extra panels to the wall or park them with a left wrist flick.
5. **Calibrate 3D:** if the film is SBS/OU, pause → choose layout → swap eyes if needed → set curvature `24°` → play.
6. **Tune audio:** `cinema_bass` (default), volume 60–70%; toggle `spatialAnchorAudio` off only if you want a fixed stereo field while moving panels.
7. **Voice shortcuts:** “Pause”, “Skip forward 30 seconds”, “Subtitles off”, “Dim the lenses to 5”, “Set the volume to 50” — barge in at any time; NeuTTS replies stop in `< 10 ms`.
8. **After the film:** left wrist flick to park or right flick to close the hero; `switch_mode(command_center)` restores 90 Hz / dim 2 / `bose_spatial`.

**Power-user battery/thermal tip:** long 4K playback at 90 Hz with brightness 100% heats the Puck; lower brightness to ~50% and use dimming 5 (or `set_refresh_rate(72)` for 24 fps film content) to extend runtime. The electrochromic film does the contrast work, so you rarely need peak nits indoors.

---

# Part II — Hyper Gaming

## 7. Entering Hyper Gaming

`switch_mode(mode = "hyper_gaming")` applies:

1. Mode `HYPER_GAMING`, `GAMING_COCKPIT` layout at default radius `1.8 m` and **`30°`** curvature.
2. Electrochromic dimming **level 4** (Gaming).
3. Refresh rate **120 Hz** on the Micro-OLED panels.
4. Bose EQ **`gaming_footsteps`**.
5. `gaming.lowLatencyMode = true` (X1S low-latency path armed) and keeps `dpInEnabled` as configured.

The **Gaming Cockpit HUD** (`GamingCockpitHud.kt`) is a compact floating panel showing:

- **120Hz LOCK** pill (tap to pin 120 Hz if the mode was changed manually).
- Telemetry: `FPS` (live), `X1S 3ms` motion-to-photon pill, `DIM 4/5`.
- **USB-C DP-IN** toggle with `LIVE <latency>ms` / `NO SIGNAL` pill and detected source name.
- Toggles: **LOW-LATENCY X1S**, **FPS OVERLAY** (`fpsOverlay`, default `true`), **CROSSHAIR** (`crosshairHud`, default `false`).
- Gamepad status pill (`BT 5.3`, shows connected controller name) and current EQ preset pill.

### Gaming profile command

```json
{
  "name": "gaming_profile",
  "arguments": {
    "dpInEnabled": true,
    "lowLatencyMode": true,
    "fpsOverlay": true,
    "crosshairHud": false
  }
}
```

- All four fields are optional, but at least one is required.
- `lowLatencyMode` forwards to `DisplayPortInManager.setLowLatency()` and switches negotiated DP-In latency between **8 ms** (low) and **22 ms** (standard).
- `dpInEnabled = true` opens or focuses the DP-In panel immediately; if no source is plugged in, the panel opens and waits (“awaiting signal”). `dpInEnabled = false` closes all DP-In windows.
- `crosshairHud = true` overlays a luminous crosshair at the center of the cockpit for FPS titles without one; `fpsOverlay` shows the live frame counter.

### Cockpit geometry (`gaming_cockpit` solver)

- **Main feed:** centered, elevation `+1°`, radius ≥ `1.8 m`, forced to `16:9`, width `max(1.6 × requested, 1.45 m)`, capped at **84% of the horizontal FOV** at that distance.
- **Aux panels:** alternate rows at `−12.5°` (dash) and `+10.5°` (upper HUD), yaw `±18°`, `±33°`, `±48°` at `0.85 ×` radius; width ≤ `55%` of main. Ideal for Discord, a walkthrough, chat, or a music panel while gaming.
- Main panel curve defaults to `30°`; aux panels cap at `18°`.
- In the native Blood XR stage, Hyper Gaming places the main panel at `(0, 1.48, −1.98)`, side panels at `±36°`, a wide top HUD bar, and corner panels — six open panels by default.

Use `focus_window` / `arrange_workspace(layout="gaming_cockpit")` to re-center the main feed at any time.

## 8. 120 Hz & USB-C DisplayPort-In Passthrough

### Refresh rate and latency budget

| Refresh mode | Command | Intended use |
| :--- | :--- | :--- |
| 72 Hz | `set_refresh_rate(72)` | Battery saver, 24 fps film content, reading |
| 90 Hz | `set_refresh_rate(90)` | Command Center, IMAX Cinema, focus |
| **120 Hz** | `set_refresh_rate(120)` | **Hyper Gaming**, DP-In, native Blood XR, 120 fps streaming |

- Frame interval at 120 Hz is **8.33 ms**; the X1S co-processor adds ~3 ms motion-to-photon for head/panel stabilization, so the end-to-end DP-In budget is **[8 ms low-latency / 22 ms standard]** inside Blood Aura.
- `DisplayPortInManager.negotiateProfile()` picks the best stream at or below the source's capability and the requested max 120 Hz:

| Source max refresh | Source max resolution | Negotiated profile (low-latency) | HDR | Latency budget |
| :--- | :--- | :--- | :--- | :--- |
| ≥ 120 Hz | ≥ 2560 × 1440 | **2560 × 1440 @ 120 Hz** | HDR if source has it | 8 ms (22 ms standard) |
| ≥ 120 Hz | 1920 × 1080 | **1920 × 1080 @ 120 Hz** | HDR if source has it | 8 ms (22 ms standard) |
| ≥ 90 Hz (not 120) | any ≤ 4K | **3840 × 2160 @ 90 Hz** or source max | HDR if source has it | 8 ms (22 ms standard) |
| 60 Hz source | ≥ 3840 × 2160 | **3840 × 2160 @ 60 Hz** | HDR if source has it | 8 ms (22 ms standard) |
| 60 Hz source | ≥ 2560 × 1440 | **2560 × 1440 @ 60 Hz** | HDR if source has it | 8 ms (22 ms standard) |
| 60 Hz source | lower | **1920 × 1080 @ 60 Hz** | HDR if source has it | 8 ms (22 ms standard) |

Defaults for an unknown source: `3840 × 2160`, `120 Hz`, HDR capable. `DisplayPortInManager.createPassthroughWindowSpec()` builds the floating panel with width **1.6 m**, aspect ratio matching the stream, curvature **30°**, and latency budget from the profile. Titles are `DP-In · <source name>`.

### Connecting a USB-C DP Alt Mode source

The XREAL Aura Compute Puck exposes **USB-C DP Alt Mode video in** (57 W PD pass-through for charging the Puck). Any device that outputs DisplayPort Alt Mode over USB-C works; HDMI/DisplayPort consoles need an active USB-C DP adapter/capture dock that supports the required resolution.

1. Switch to **Hyper Gaming** (`switch_mode(hyper_gaming)`).
2. Plug the source's USB-C cable (or adapter) into the Puck's USB-C port. Use a cable rated for 4K120/1440p120 DP Alt Mode — many charge-only cables silently fall back to 60 Hz or 1080p, or display nothing.
3. Blood Aura hot-plugs the source (`onDisplayPortSourceConnected`), negotiates the profile, updates hardware telemetry (`dpInConnected`, `dpInSourceName`, `dpInLatencyMs`), and automatically opens/focuses the DP-In window when Hyper Gaming is active or `gaming.dpInEnabled = true`.
4. If the panel does not open automatically, say “Turn on USB-C passthrough” / `gaming_profile(dpInEnabled=true)`, or `open_app(target="dp_in", kind="dp_in_stream")`.
5. Adjust with `move_resize_window` (position, scale, `curveDeg`), `focus_window`, or `pin_window`; save the layout in a snapshot (“save workspace as desk gaming”).
6. Unplugging the source closes the stream state (`onDisplayPortSourceDisconnected`); the window may remain with “No USB-C DP-In signal” until you toggle `dpInEnabled=false` or close it via `close_app`.

### Device playbooks

| Source | Connection | Recommended settings |
| :--- | :--- | :--- |
| **Steam Deck** | USB-C cable to Puck (Deck in Desktop or Game Mode) | Deck display settings: 2560×1440 @ 120 Hz or 1920×1080 @ 120 Hz, HDR auto; enable “External display safe mode” only if the source drops; keep Deck charger connected if low. Use Steam Link/Moonlight instead when untethered. |
| **PlayStation 5** | PS5 HDMI → active HDMI-to-USB-C DP adapter (one supporting 1440p120 or 4K60) → Puck | PS5 video output: 1440p/120 Hz for competitive shooters (negotiates 2560×1440@120), or 4K/60 for cinematic titles. Enable HDR if the adapter supports it. |
| **Nintendo Switch / Switch 2** | Switch dock HDMI → HDMI-to-USB-C DP adapter → Puck (or USB-C DP adapter for handheld capable models) | 1080p/60 output (Switch) → negotiates 1920×1080 @ 60 Hz unless source advertises higher. Set console RGB range to Auto/Limited as appropriate; a 16:9 panel at 1.6 m keeps the image comfortable. |
| **MacBook / PC laptop** | USB-C (Thunderbolt/USB4) cable → Puck; or HDMI → DP adapter | Mirror or extend at 2560×1440@120 (if the laptop supports DP 1.4/HBR3) or 4K60; in Windows/macOS enable HDR only if the adapter and cable support it. Great for a portable curved monitor with mouse/keyboard over Bluetooth. |
| **Android phone / other handheld** | USB-C DP Alt Mode cable | Same automated negotiation; use `gaming_profile(lowLatencyMode=true)`. |

### DP-In troubleshooting

| Symptom | Fix |
| :--- | :--- |
| “NO SIGNAL” / no window appears | Use a USB-C cable/adapter certified for DP Alt Mode video (not charge-only); plug directly into the Puck; check `gaming_profile(dpInEnabled=true)`; on consoles set the adapter to the matching HDMI input. |
| Only 1080p60 or 4K60 | The source, cable or adapter reports a lower max; switch to a 40 Gbps USB-C / DP 1.4 cable and a 1440p120/4K120-capable adapter. Negotiation never exceeds source `maxWidth`/`maxHeight`/`maxRefreshHz`. |
| No HDR | Enable HDR on the source; HDR requires a source/HDR-capable profile and is advertised only when the source reports `hdrCapable = true`. If the adapter strips HDR metadata, disable HDR. |
| Black frame flashes | Cable bandwidth limit; drop to 1440p120 or enable low-latency mode; avoid daisy-chaining hubs. |
| Latency feels high | Confirm `gaming_profile(lowLatencyMode=true)` (8 ms budget) and `set_refresh_rate(120)`; turn on game mode on the console/TV; use a controller over Bluetooth 5.3 or wired USB. |
| Image is slightly curved/too big | Reduce curvature with `move_resize_window(curveDeg=0..30)` or scale `0.4–3.0`; keep main feed at radius `1.8–2.5 m`. |
| Panel opens in the wrong place after mode switch | `focus_window(titleMatch="DP-In")`; save a snapshot after arranging. |

## 9. Moonlight / Sunshine Game Streaming (120 Hz)

Stream your PC library over Wi-Fi 6E into the Hyper Gaming cockpit without a cable.

### On the gaming PC (host)

1. Install **Sunshine** (open-source game-stream host) from its official releases and launch it. (NVIDIA GameStream is retired; Sunshine works with NVIDIA, AMD and Intel GPUs.)
2. Open the Sunshine web UI (`https://localhost:47990`), set credentials, and configure **Audio/Video**: H.265 (HEVC) preferred, HDR if your GPU/display supports it, resolution 2560×1440 or 1920×1080, 120 fps.
3. In **Applications**, add your launcher (Steam Big Picture, Playnite, desktop) and a **PIN** pairing. Make sure Windows/GPU drivers are current and the PC is wired to the router when possible.
4. Optional: enable virtual display / 120 Hz mode in Sunshine so the host renders at the stream's resolution and refresh.

### On XREAL Aura (client)

1. Install the **Moonlight Android** app on the Compute Puck (sideload the Android APK or install from your app store) and open it inside Hyper Gaming, or `open_app(target="Moonlight", kind="android_app", slot="center", aspectRatio=1.78, curveDeg=30)`.
2. Enter the PC's IP address and the 4-digit PIN shown by Moonlight into Sunshine's web UI.
3. Set the stream to **1920×1080 or 2560×1440 @ 120 fps**, **HEVC**, HDR if desired, bitrate **50–100 Mbps** on Wi-Fi 6E (start at 60 Mbps; raise until stable).
4. Enable the on-screen controls or pair a Bluetooth gamepad (§11). Set the stream's audio to stereo or 5.1; Blood Aura's `gaming_footsteps` EQ handles the open-ear spatial presentation.
5. Keep the Moonlight window as the cockpit main feed (`focus_window`), arrange Discord/chat as an auxiliary panel, and save a snapshot.

**Latency checklist**

- Wi-Fi 6E at 5/6 GHz, line of sight to the AP, PC on Ethernet, no overlapping stream/download.
- 120 Hz refresh locked (`set_refresh_rate(120)`), `gaming_profile(lowLatencyMode=true)`.
- **Steam Link** is also in the app catalog if you prefer Valve's client: same approach, 120 Hz target, hardware decode on.

## 10. Xbox Cloud Gaming & Other Cloud Streams

- **Xbox Cloud Gaming (Game Pass Ultimate):** open `https://www.xbox.com/play` in a web panel (`open_app(target="https://www.xbox.com/play", kind="web_panel", aspectRatio=1.78, curveDeg=30)`) or install the Xbox app where available on Android XR. Sign in with your Microsoft account, connect a Bluetooth controller, and pick a title.
- The browser/cloud player uses its own stream quality (typically 1080p60; 120 Hz on supported titles/devices). Keep `set_refresh_rate(120)` so UI and supported streams render smoothly, and keep the panel 16:9 in the cockpit.
- **GeForce NOW / Luna / Steam Link / PS Remote Play** follow the same pattern: install the Android app or open the web player, pair a controller, make it the main cockpit panel, and use `gaming_footsteps` EQ.
- **Network:** use Wi-Fi 6E; cloud gaming is sensitive to jitter more than raw bandwidth. Close large downloads and use a 5/6 GHz AP. A USB-C Ethernet adapter through a supported hub is the most stable option if your dock supports it.

## 11. Bluetooth 5.3 Gamepads

XREAL Aura supports Bluetooth 5.3 controllers alongside bare hands and the Puck.

### Pairing

1. Put the controller in pairing mode (Xbox Wireless Controller: hold **Pair** on top until the Xbox button flashes rapidly; DualSense: hold **PS + Share** until light bar double-flashes; 8BitDo/Switch Pro: manufacturer pairing combo).
2. On the Compute Puck: **Settings → Bluetooth → Pair new device** (or say “Open Settings” and navigate with gaze + pinch / Puck). Select the controller.
3. Back in Blood Aura's Hyper Gaming HUD, the gamepad pill changes from `○ NO GAMEPAD · BT 5.3` to `⬤ <Controller Name>`.

### Supported controllers & mapping

- **Xbox Wireless Controller**, **DualSense / DualShock 4**, **8BitDo** controllers, **Switch Pro Controller** and standard Android HID gamepads work with Android's standard gamepad mapping (`AXIS_X/Y`, `BRAKE/GAS`, `HAT_X/Y`, ABXY, shoulders, triggers, Start/Select).
- Inside **Blood XR worlds**, controllers map to `bxr.abi` hand/controller inputs: trigger = select/pinch, squeeze = grab, sticks = move/turn (and workspace orbit in the Blood Aura stage), A/X = primary, B/Y = secondary. In Android apps, Android's gamepad mapping applies (varies by app; most games have a controller layout setting).
- In **Blood Aura itself**, the left stick orbits the workspace in the Blood XR stage; controller trigger/squeeze pinch-grabs panels and presses UI.
- Some controllers (e.g., Switch Pro) may report swapped A/B depending on firmware; use the game's/controller's remap feature. Keep controller firmware current.

### Latency & reliability tips

- Keep the controller within ~2–3 m of the Puck and avoid USB 3 hubs / 2.4 GHz Wi-Fi congestion near the Puck. Bluetooth 5.3 LE Audio/Classic shares the 2.4 GHz band; Wi-Fi 6E (6 GHz) keeps them apart.
- A wired USB-C controller (or 2.4 GHz dongle through a supported hub) is the lowest-latency option for competitive play. For classic Bluetooth, expect roughly 5–15 ms depending on controller.
- Pair only one active controller for cockpit play; multiple controllers can be paired in Android settings for party games but may report as separate input devices.
- If the controller disconnects, open Bluetooth settings and reconnect, then re-enter Hyper Gaming; the HUD reflects connection state through the gamepad status parameter.
- Battery: charge controllers between sessions; low battery can cause input dropouts.

## 12. Native Blood XR Arcade

Blood Aura ships with a **Blood 0.0.22** 3D engine (`xr-engine/`) compiled from one codebase to a `99.5 KB` gzipped WebAssembly stage (for the web showcase) and an ARM64 OpenXR/JNI library (`libblood_aura_xr.so`) for XREAL Aura. The native host (`android/native-bloodxr`) speaks the `bxr.abi` v1 contract and falls back to an embedded descriptor if the shared library is not bundled.

### Built-in worlds

Launch with `launch_blood_xr_world(worldId, immersive)` or `open_app(target="<id>", kind="blood_xr_world")`:

| World ID | Title | Vibe | Default stage mode index |
| :--- | :--- | :--- | :-: |
| `aura-hub` | **Aura Hub** | Central portal lobby; jump to every spatial world | 0 (Command Center) |
| `blood-hunt` | **Blood Hunt** | Visceral 3D hunting arena | 2 (Hyper Gaming) |
| `veinshot` | **VeinShot** | 120 Hz arterial rail shooter through living vessels | 2 (Hyper Gaming) |
| `mechanic-vr` | **Mechanic VR** | Bare-hand engine teardown & repair bay, zero-alloc parts | 3 (Focus) |
| `bloodmart` | **BloodMart** | Surreal mixed-reality convenience store sandbox | 4 (Spatial Sandbox) |
| `hold-my-beer` | **Hold My Beer** | Physics bar-room party game for hands and controllers | 4 (Spatial Sandbox) |
| `interior-designer-vr` | **Interior Designer VR** | Room-scale interior & lighting studio | 3 (Focus) |
| `stylist-vr` | **Stylist VR** | Hair, wardrobe and colour styling studio | 3 (Focus) |

- `immersive = true` requests **Full Space** immersion; `immersive = false` (default for `open_app`) binds the world into a **bounded spatial container** panel you can move and resize like any window.
- Launching a world that is already open focuses its existing window instead of duplicating it.
- Worlds are stored as `WindowKind.BLOOD_XR_WORLD` windows; `close_app` closes the world and calls the host's `closeWorld`.

### Controls inside the Blood XR stage

| Action | Bare hands / controller |
| :--- | :--- |
| Switch stage mode | Touch/pinch one of 5 **mode pedestals**, or open palm and point at a launcher petal, or pinch the voice orb to cycle voice state |
| Grab & move a floating panel | Pinch/grab near it, or aim + squeeze/trigger; drag moves it in 6D space |
| Orbit the workspace | Grab empty space with squeeze/trigger and swipe sideways, or push the left stick left/right |
| Voice orb | Pinch/touch it to cycle `Idle → Listening → Thinking → Speaking`; voice drives the real orchestrator |
| Recenter | `recenter_space` resets workspace yaw and panel offsets |
| Add / close panels | `open_app(...)` / `close_app(...)` from voice; up to 16 panels in the 3D stage (`PANEL_POOL = 16`) |

### Live scene mutation & themes

`mutate_xr_scene` edits the running 3D environment immediately:

```json
{
  "name": "mutate_xr_scene",
  "arguments": {
    "accentColorHex": "#38BDF8",
    "gridIntensity": 0.45,
    "ambientParticles": true,
    "backdrop": "crimson_nebula"
  }
}
```

Backdrops: `passthrough_clear`, `crimson_nebula`, `cyber_deck`, `midnight_cinema`, `orbital_ring`. The active accent also feeds panel rims, pedestals, voice orb, key light (`ENV_LAMP`) and halo glows. Use `customize_theme` to switch UI presets and glow/opacity, and `set_voice_persona` / `audio_control` to complete the scene.

### Performance inside Blood XR

- Target **120 Hz** (`TARGET_HZ = 120`) with a 3 ms X1S stabilization budget. The stage configures `bxr.abi` v1 with up to **4096 instances**, **512 draws**, **128 events** per frame.
- All panel, orb, pedestal, launcher and mote entities are **spawned hidden in `setup()`** and pooled; warm frames allocate nothing. Hidden entities cost almost nothing.
- In `BLEND_ADDITIVE` (XREAL Aura AR), pure black is clear air; the stage hides grid/horizon/motes and keeps glass tint subtle so it never dims the room. In VR/desktop preview it paints a midnight horizon with dimming-responsive mood.
- `World.finish` flushes the event queue each frame; sounds and haptics are emitted as `bxr.abi` events and played by the host (`SND_CHIME`, `SND_GRAB`, `SND_DROP`, `SND_CLICK`).

### Web showcase Blood XR

`npm run build:xr` compiles `xr-engine/` to `dist/blood-aura.wasm` and publishes it with the Blood XR host JS modules to `site/xr/`. The live simulator's **Load Native Blood XR Engine** button probes `site/xr/blood-aura.wasm`, validates it, detects the host modules and launches Blood Hunt; the same `aura_command` / `aura_apply_command` / `bxr_tool` hooks in `xr-engine/exports.blood` drive the stage from the voice console. See [BLOOD_XR_PLUGIN_GUIDE.md](BLOOD_XR_PLUGIN_GUIDE.md) to build your own worlds.

## 13. Voice Cheat Sheet (Cinema & Gaming)

| Say… | Tool call |
| :--- | :--- |
| “Switch to IMAX Cinema” | `switch_mode(mode="imax_cinema")` |
| “Dim the lenses to 5” / “Enable auto dimming” | `set_electrochromic_dimming(level=5)` / `set_electrochromic_dimming(auto=true)` |
| “Curve the screen to 30 degrees” | `arrange_workspace(layout="cinema_hero", curvatureDeg=30)` |
| “Pause” / “Skip forward 30 seconds” | `media_control(action="pause")` / `media_control(action="seek_forward", seconds=30)` |
| “Subtitles off” / “Ambient glow off” | `media_control(action="toggle_subtitles")` / `toggle_ambient_glow` |
| “Use cinema bass” / “Volume 65” / “Mute” | `audio_control(eqPreset="cinema_bass")` / `volumePercent=65` / `mute=true` |
| “Switch to Hyper Gaming” | `switch_mode(mode="hyper_gaming")` |
| “Turn on USB-C passthrough” | `gaming_profile(dpInEnabled=true)` |
| “Low-latency mode on, crosshair on” | `gaming_profile(lowLatencyMode=true, crosshairHud=true)` |
| “Lock 120 hertz” | `set_refresh_rate(hz=120)` |
| “Launch Blood Hunt” / “Launch VeinShot full immersion” | `launch_blood_xr_world(worldId="blood-hunt", immersive=true)` |
| “Make the scene cyber deck with cyan accents” | `mutate_xr_scene(backdrop="cyber_deck", accentColorHex="#38BDF8")` |
| “Save this workspace as desk gaming” | `save_workspace_snapshot(name="desk gaming")` |

## 14. Troubleshooting Matrix

| Symptom | Likely cause | Fix |
| :--- | :--- | :--- |
| Cinema looks like flat 2D | Player is in 2D mode or title is not SBS/OU | Enable 3D in the player; choose the matching SBS/OU layout; verify the file is dual-view. |
| 3D depth looks inverted | Left/right eye swapped | Toggle **Swap L/R** in the 3D display setting. |
| 3D causes eye strain | High curvature / strong pop-out / wrong convergence | Set curvature 18°–30°, move convergence closer to the screen plane, take breaks, lower brightness. |
| Movie dim/too dark in daylight | Dimming 5 blocks ambient light and brightness too low | Raise display brightness; use dimming auto or level 3–4 in bright rooms; close blinds. |
| Audio sounds centered/not spatial | `spatialAnchorAudio=false` or mono/stereo source | Enable `audio_control(spatialAnchorAudio=true)`; use `bose_spatial`/`cinema_bass`; check the source audio track (5.1/Atmos). |
| Lip sync drifts | Bluetooth audio path or app decode hiccup | Use on-device/direct audio, toggle play/pause, reselect audio track, stay on Wi-Fi 6E. |
| 4K movie stutters | Transcode / weak Wi-Fi / full-SBS bandwidth | Enable Direct Play, use 5/6 GHz Wi-Fi, drop to half-SBS/1080p, or use wired Ethernet dock. |
| DP-In says NO SIGNAL | Charge-only cable, wrong port/adapter, console asleep | Use USB-C DP Alt Mode cable/direct port; wake source; toggle `gaming_profile(dpInEnabled=true)`; check adapter HDCP/DP support. |
| DP-In stuck at 60 Hz | Source/adapter limit or HDMI 1.4 path | Use 1440p120/4K120-capable adapter & cable; set console/PC to 120 Hz; verify with HUD `LIVE` pill. |
| Gamepad not detected | Not in pairing mode / battery low | Re-pair in Android Bluetooth settings; replace/charge batteries; reconnect Bluetooth. |
| Blood XR world black screen | Native library missing in debug build or fallback | Check `BloodXrEngineBridge.isNativeStageLoaded`; CI/clean builds use embedded fallback — run `node tools/build-xr.mjs --android` with `ANDROID_NDK_HOME` to bundle the real stage. |
| 120 Hz not locked | Mode changed or panel dropped | Tap **120Hz LOCK** / `set_refresh_rate(120)`; confirm HUD pill is green. |
| Puck overheats / throttles | 120 Hz + max brightness + 12+ live apps | Park unused windows (left flick), lower brightness, set 90 Hz for menus, ensure active cooling vents are unobstructed. |

### Related guides

- Hardware specs: [SPECS_XREAL_AURA.md](SPECS_XREAL_AURA.md)
- Gestures, radial wheel, air keyboard, Puck, additive optics hierarchy: [GESTURES_AND_UX.md](GESTURES_AND_UX.md)
- Voice, OpenAI sign-in, NeuTTS voices/captions: [VOICE_AND_OPENAI.md](VOICE_AND_OPENAI.md)
- Build Blood XR worlds/games: [BLOOD_XR_PLUGIN_GUIDE.md](BLOOD_XR_PLUGIN_GUIDE.md)
- System architecture & protocol: [ARCHITECTURE.md](ARCHITECTURE.md), [shared/protocol/aura_commands.json](../shared/protocol/aura_commands.json)
