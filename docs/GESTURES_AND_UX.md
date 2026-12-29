# Blood Aura — Gestures & Spatial UX Handbook

Blood Aura is designed **hands-first** for the **XREAL Aura**: two corner SLAM/hand cameras track 26 hand joints per hand, two world-facing RGB/LiDAR-class sensors anchor the room, and the optical see-through X Prism lenses add light over the real world. Every interaction in this handbook works with bare hands in one or two motions, with the Compute Puck touchpad, and with voice (see [VOICE_AND_OPENAI.md](VOICE_AND_OPENAI.md)) as equal alternatives.

The canonical hardware numbers live in [SPECS_XREAL_AURA.md](SPECS_XREAL_AURA.md) and `android/core-xr/.../AuraHardwareProfile.kt`. The gesture recognizer lives in `android/core-xr/.../AuraHandGestureEngine.kt`; the Compose radial wheel lives in `android/feature-workspace/.../ui/PalmRadialMenu.kt`; the 3D stage mirror lives in `xr-engine/` (`Blood XR`).

---

## Hand input in the Android workspace

Open **Settings → Hands and puck**. **Show hand rays** highlights the point where each Android XR hand ray hits the spatial panel. The left marker is cyan and the right marker is red. A tighter ring indicates a press. The marker clears when the hand leaves the panel, the action ends or the app pauses. The overlay observes hits without consuming taps.

This feedback depends on the XR runtime sending hand events. Phone touch, controllers and gaze input do not create hand markers. The palm menu and wrist gestures use the separate hand-tracking permission. In a Full Space world, the native OpenXR session handles input. The sections below describe the gesture design and engine capabilities. Use the [device checklist](ANDROID_DEVICE_VALIDATION.md) to check support on a specific headset.

## 1. Hardware & Ergonomic Foundations

| Parameter | Value | UX consequence |
| :--- | :--- | :--- |
| Diagonal FOV | **70°** (`61.4° H × 40.7° V` on 16:10 panels) | Keep active work in the central field; look with eyes, not neck. |
| Central comfort cone | **54° × 34°** | Headers, voice captions, focused panels and the radial wheel belong here. |
| Panels | Dual Sony Micro-OLED `1920 × 1200` per eye, **~32 PPD**, up to **1050 nits** | Text is razor sharp; never rely on drop shadows — use luminous rims. |
| Refresh | **72 / 90 / 120 Hz** | 90 Hz for Command Center and Cinema; 120 Hz for Hyper Gaming and Blood XR. |
| Motion-to-photon | **X1S co-processor ~3 ms** | Head-locked HUD stays rock solid; world-pinned panels stay put when you walk. |
| Electrochromic lenses | **5 levels** (`0` clear → `5` cinema blackout) + auto | Dimming controls how much of the real room shows through the additive display. |
| Hand tracking | **26 joints** per hand, 2 corner cameras | Pinch, palm-up, wrist-flick and gaze+pinch gestures below. |
| Compute Puck | Snapdragon Reality Elite, **capacitive touchpad**, 12/16 GB RAM | Precision cursor and 120 Hz scrolling when your hands rest at your sides. |
| Audio | Bose open-ear spatial speakers + **4-mic** beamforming array | Spatial cues confirm which panel received input; voice works hands-free. |
| Bluetooth 5.3 | Keyboard, mouse, gamepads | Unlocks desktop-class editing and Hyper Gaming. |

### Panel placement limits (enforced by `SpatialWindowManager` / `SpatialLayoutEngine`)

| Property | Allowed range | Default |
| :--- | :--- | :--- |
| Distance / radius | `1.0 – 4.5 m` | `2.1 m` |
| Panel width | `0.35 – 4.0 m` | `0.68 m` (app/web), `0.92 m` (media), `1.25 m` (Blood XR), `1.6 m` (DP-In) |
| Aspect ratio | `0.5 – 3.2` | `1.6` (16:10) / `16:9` for media, DP-In and Blood XR |
| Curvature | `0° – 60°` | `24°` Command Center, `42°` IMAX Cinema, `30°` Hyper Gaming, `12°` Focus Pod, `18°` Spatial Sandbox |

**Comfort rules**

1. Keep the **focused window header and active controls inside `54° × 34°`**. Peripheral panels curve at `18°–42°` so you glance rather than crane.
2. Hold hands in a relaxed “waiter’s tray” posture at chest/belly height or rest forearms on armrests. Avoid holding an arm unsupported for more than a few minutes.
3. Look 10–15° below eye line at `1.8–3.0 m`; do not spend long sessions looking steeply down at your lap.
4. Take a 5-minute break every 30–45 minutes; lower lenses to dimming level `0` or take the glasses off and look at a distant object.

---

## 2. The 26-Joint Hand Model

XREAL Aura exposes the OpenXR hand joint set, represented in Blood Aura by `HandJointType`:

```
WRIST, PALM
THUMB:  METACARPAL, PROXIMAL, DISTAL, TIP
INDEX:  METACARPAL, PROXIMAL, INTERMEDIATE, DISTAL, TIP
MIDDLE: METACARPAL, PROXIMAL, INTERMEDIATE, DISTAL, TIP
RING:   METACARPAL, PROXIMAL, INTERMEDIATE, DISTAL, TIP
LITTLE: METACARPAL, PROXIMAL, INTERMEDIATE, DISTAL, TIP
```

- Joint positions are **meters** in Aura’s head-relative frame (`+X` right, `+Y` up, `+Z` forward).
- A frame is `HandFrame(timestampMillis, hands)`. Each hand carries `side` (`LEFT` / `RIGHT`), `tracked`, and a `confidence` value.
- **Palm scale** is the distance from `WRIST` to `MIDDLE_PROXIMAL` (falling back to the middle metacarpal, index proximal or palm), clamped to at least `0.02 m`. Every pinch decision is a **ratio** of fingertip gap to palm scale, so small and large hands behave identically.
- If a hand drops out of tracking, the engine emits `HandLost`, ends any active pinch, and closes the palm menu. No gesture state survives a tracking loss.
- The Blood XR native/WebXR bridge carries the first **25 WebXR-order joints** in `bxr.abi` (`JOINT_COUNT = 25`, 8 floats per joint: pose + radius); XREAL Aura’s 26th joint is dropped at the host boundary. The Kotlin gesture engine and `BloodXrEngineBridge.setTrackedHand()` handle that mapping for you.

### Tracking hygiene

- Keep both hands within the camera’s view cone (roughly the glasses’ forward hemisphere) and avoid directly behind-the-head or sun-backlit hand poses.
- Roll sleeves above the wrist if possible; dark, matte clothing and steady indoor light track best.
- Fingers should be visible and not tightly occluded by the palm when opening the radial menu.
- Resting hands on a lap or armrest is fine: the sets below work with relaxed, low-amplitude motion.

---

## 3. Core Gestures Quick Reference

| Gesture | How to perform | Recognizer thresholds (`HandGestureConfig`) | Default action |
| :--- | :--- | :--- | :--- |
| **Pinch + Drag** | Touch thumb and index tips, hold, move hand | Engage `gap / palm ≤ 0.30`; release `≥ 0.46`; drag emitted above `0.8 mm` midpoint motion | Grab a panel / top bar and reposition it in 6DoF; grab objects in Blood XR |
| **Two-Hand Transform** | Pinch with both hands, pull apart/together, twist | Both pinches active and not distant; `scaleDelta = distance ratio` clamped `0.4–2.5`; `curveDeltaDeg = twist` clamped `±30°/frame` | Resize and bend the focused panel live |
| **Gaze + Pinch** | Look at a distant cinema/wall panel or the voice orb, then pinch | Gaze target window present + `distantPinchEnabled = true` | Click/select distant panels without reaching |
| **Left Palm-Up Glance** | Open left palm toward your face, fingers extended, hold | Palm normal Y `≥ 0.60`, fingers extended, dwell **`320 ms`** | Bloom the **Radial Command Wheel** |
| **Quick Wrist Flick** | Flick wrist sharply while hand is open and not gesturing | Velocity `≥ 1.6 m/s` over a `120 ms` history; dominant axis `≥ 55%`; `450 ms` cooldown | **Left:** park focused window · **Right:** close focused window |
| **Hover** | Hold an open hand near panels or blood XR objects | Hand tracked, no other gesture active | Show targeting ray/highlight; prepare a pinch |

### 3.1 Pinch + Drag (precision repositioning)

1. Point at or reach for the target panel. In `toggle_hand_rays` **Hand rays** must be visible (`raysVisible = true`, default) to see the ray.
2. Pinch thumb and index tips together. The engine emits `PinchStarted` with the pinch midpoint and, if known, `targetWindowId` (`nearTargetWindowId` in the engine; Blood XR `pick_panel` picks by proximity or aim ray).
3. Move your hand smoothly. The engine emits `PinchDrag` frames with a `delta` in meters plus `yawDeltaDeg` / `pitchDeltaDeg`. The window manager moves the panel; the Blood XR stage moves the grabbed panel (`held_panel`) or, if you grabbed empty space, **orbits the workspace** (`workspace_yaw += dx * 2.4`).
4. Open the pinch (gap ratio `≥ 0.46`) to drop. `PinchEnded` commits the new pose; a drop sound/haptic (`SND_DROP`) confirms it.

**Tips**

- Pinch *near the top bar* of a panel to move it; pinch inside the panel body to click a control or grab an object in a Blood XR world.
- Use the **ray** for distant panels: aim with your hand and pinch; the pinch midpoint then becomes the cursor tip for the Blood XR ray. For panels at cinema distance prefer **Gaze + Pinch** (§3.3).
- Keep the release gap generous: the `0.30 → 0.46` hysteresis prevents flicker at the boundary. If a pinch releases accidentally, keep thumb and index slightly closer together.

### 3.2 Two-Hand Transform (scale and curvature)

Pinch with **both** hands and hold both. When both pinches are active and neither is a distant click:

- **Pull apart / push together** changes the distance between pinch midpoints. The `scaleDelta` is the frame-over-frame distance ratio, clamped to `[0.4, 2.5]`, and is applied to the focused panel (scale range `0.4×–3.0×`, width `0.35–4.0 m`).
- **Twist** the wrists in opposite directions. The angle change is normalized to `(-180°, 180°]`, emitted as `twistDeg` and `curveDeltaDeg` (clamped `±30°` per frame), and edits the panel’s curvature within `0°–60°`.
- Single-hand drags are **suppressed** while a two-hand transform is active, so the panel does not jump.
- Release **either** hand (or lose tracking) → `TwoHandTransformEnded`. The new size/curve is kept. Use voice `arrange_workspace` or `move_resize_window` to reset to exact numbers.

### 3.3 Gaze + Pinch and One-Euro Smoothing

**What it is:** a distant, low-effort selection method for cinema screens, wall panels, the voice orb, and far Blood XR targets. Look at the target so the Aura gaze ray hits a window (`gazeTargetWindowId`), then pinch.

- When `distantPinchEnabled = true` (default) and a gaze target exists at the moment of pinch engagement, the engine emits **`DistantPinchClick`** (with `gazeOrigin`, `gazeDirection`, `targetWindowId`) instead of `PinchStarted`. A distant click is **not** followed by drag events; release ends the click silently.
- Without a gaze target, the same pinch falls back to a normal near pinch, so you can always grab whatever is in front of your hand.
- If your hand tracking is noisy or your head is moving, the displayed gaze cursor can shimmer. Blood Aura filters the gaze/pointer stream with a **One Euro filter** — the same adaptive low-pass used by Blood XR’s `bxr.input.PoseFilter` (`vendor/blood-xr/engine/input/steady.blood`).

**How the One Euro filter behaves**

The filter (Casiez, Roussel & Vogel, 2012) keeps the cursor stable when you are still and opens up when you move fast:

```
speed      = low-pass(distance between samples / dt, cutoff = 1 Hz)
f_cutoff   = min_cutoff + gain_pos · |velocity|      (Hz)
alpha      = w / (1 + w),  w = 2π · f_cutoff · dt
position'  = lerp(position, new_sample, alpha)
rotation'  = nlerp(rotation, new_sample, alpha)
```

In Blood XR’s implementation (`bxr.input.Smoothing { cutoff, gain_pos, gain_rot }` and `bxr.input.PoseFilter`):

- The **first sample is primed untouched**; after a tracking loss, reset the filter so the cursor does not fly across the scene.
- `dt ≤ 0` holds the previous output (for example while the system menu is open and no time passes).
- Position and rotation each have their own speed gain; the speed estimate itself is low-passed at `1 Hz` so sensor noise is not mistaken for motion.
- When the user teleports/recenters, carry the filter state with the rig (`PoseFilter.carry`) so the jump is not treated as velocity.
- Starting points for tuning a gaze+pinch cursor at 90–120 Hz: `cutoff ≈ 1.0–1.5 Hz`, `gain_pos ≈ 5–10 Hz per m/s`, `gain_rot ≈ 3–6 Hz per rad/s`. Increase `cutoff` for less lag, lower it for less jitter. Always test both a still head (aim at a small button) and a fast head turn (look across the cinema screen).

**Gaze hygiene:** look with your eyes/head slowly, not a quick glance; the gaze ray uses the head/eye pose. Keep the target inside the `54° × 34°` comfort cone. If a distant click hits the wrong panel, narrow the gaze target or hide other windows with `close_app` / `arrange_workspace`.

### 3.4 Palm-Up 8-Sector Radial Command Wheel

Glance at your **left palm** (configurable to right or both). Hold the open palm toward your face with fingers straight:

1. **Pose check:** palm normal’s Y component must be `≥ 0.60` (palm facing upward/toward you), and fingers must be extended — at least two of index/middle/ring/little must have their tip farther from the wrist than `1.28 ×` the distance to the knuckle.
2. **Dwell `320 ms`.** The engine emits `PalmMenuOpened` with the palm anchor and the wheel blooms centered on your palm.
3. **Point or pinch a sector.** The wheel is drawn in additive light with luminous arcs; the Compose wheel (`PalmRadialMenu`) has **8 sectors clockwise starting at 12 o’clock**. Selecting a sector applies its command and dismisses the wheel (in the Blood XR 3D stage a chime and haptic confirm the selection):

| # | Sector | Action (command) |
| :-: | :--- | :--- |
| 1 | **Command Center** | `switch_mode(command_center)` · 90 Hz · dim 2 |
| 2 | **IMAX Cinema** | `switch_mode(imax_cinema)` · 90 Hz · dim 5 · 42° curve |
| 3 | **Hyper Gaming** | `switch_mode(hyper_gaming)` · 120 Hz · dim 4 · 30° curve |
| 4 | **Focus Pod** | `switch_mode(focus_pod)` · 90 Hz · dim 3 · 12° curve |
| 5 | **Spatial Sandbox** | `switch_mode(spatial_party)` · 90 Hz · dim 1 · 18° curve |
| 6 | **Dimming N/5** | `set_electrochromic_dimming(level = (current + 1) mod 6)` — cycles 0→5→0 |
| 7 | **Voice <next>** | `set_voice_persona(voiceId = next in catalog)` — cycles NeuTTS voices |
| 8 | **Recenter** | `recenter_space(includePinned = false)` |

The **center hub** shows the active mode, dimming level, and refresh rate (`DIM 2/5 · 90Hz`). Tap/pinch the center disc **or anywhere outside** the ring to dismiss. `PalmMenuClosed` also fires if you pinch, lower your fingers, or lose hand tracking.

**3D Blood XR stage variant:** when you are inside the native 3D stage, the `xr-engine` palm launcher shows **5 mode petals** around your palm aimed by the ray angle (`launcher_sel`, 5 modes in order Command → Cinema → Gaming → Focus → Sandbox). Closing your hand/pinching drops the selected mode. The stage also shows five tactile mode pedestals at `1.72 m` radius, `0.72 m` height — pinch or touch one to switch modes directly.

**Configure the hand:** `toggle_hand_rays(palmMenuHand = "left" | "right" | "both")`. Left is the default so the right hand stays free for pointing. If your right hand is busy holding a drink or a controller, set `"both"` or `"right"`.

### 3.5 Quick Wrist Flick (park / close)

A flick is a short, sharp wrist movement **without** pinching, while the hand is open:

- The engine keeps a `120 ms` wrist-position history and measures speed. Velocity must be `≥ 1.6 m/s`; the dominant axis must carry `≥ 55%` of the speed. A `450 ms` cooldown per hand prevents double triggers.
- Directions: `LEFT`, `RIGHT`, `UP`, `DOWN`, `FORWARD`, `BACK` (in head-relative axes).
- **Runtime bindings:** `WristFlick(LEFT)` parks the focused window into the orbital dock (`minimizeWindow`); `WristFlick(RIGHT)` closes the focused window (`close_app(windowId = focused.id)`). Other directions are available for Blood XR scene gestures and future bindings.
- Flicks are suppressed while pinching, during a two-hand transform, and while the palm menu is open/eligible.

**How to perform it reliably:** keep the elbow still, flick from the wrist about `5–10 cm` in one direction with a relaxed hand. Avoid flicking while opening your palm (palm-up blocks flick detection). Restore a parked window from the orbital dock with a pinch, or focus it via voice (`focus_window` / `open_app`).

---

## 4. Lap Micro-Gestures (Relaxed, Low-Amplitude Hands First)

Many sessions — a film, a long document, a train ride — are most comfortable with **forearms supported and hands low**. Blood Aura’s gestures are **palm-relative** (pinch is a ratio, flick velocity is normalized to wrist motion), so the same five primitives work at the lap with tiny movements. Use these patterns:

| Lap micro-gesture | Motion (aim for ~1–3 cm) | Recognized as | Typical result |
| :--- | :--- | :--- | :--- |
| **Micro-pinch tap** | Bring thumb and index tips together briefly and release without moving | Pinch start + end with no drag motion (`< 0.8 mm` per frame) | Click / select the hovered control or distant gaze target |
| **Micro-pinch drag** | Pinch and slide fingertips 1–3 cm horizontally or vertically | `PinchDrag` deltas | Scroll lists, drag sliders, scrub the cinema timeline (10 s steps in the Cinema overlay), move a close panel |
| **Micro wrist flick** | A `5–10 cm` wrist tick at `≥ 1.6 m/s` with an open hand | `WristFlick` | Left: park focused panel; right: close focused panel |
| **Lap palm-up glance** | Roll the supported left forearm palm-up, fingers out, hold 320 ms | `PalmMenuOpened` | Radial wheel blooms just above your lap; point/pinch a sector |
| **Lap two-hand pinch-pull** | Pinch with both hands near your knees and open/close slightly | `TwoHandTransform` | Scale focused panel; twist for curvature |

**Making lap gestures feel effortless**

- Anchor your gaze slightly above your lap at the main panel, not down at your hands. Hand tracking stays in view at lap height when your hands are in front of your torso.
- Pinch thresholds (`0.30` start / `0.46` release of palm scale) are deliberately generous. A lazy, relaxed pinch still registers; a “claw” grip does not.
- A micro-pinch that drifts more than `0.8 mm` between frames is treated as a drag, not a tap. For a pure tap, pinch and let go with as little translation as possible.
- When you rest your hands completely still, no gestures fire. Hover/pointer rays follow the hands; use `toggle_hand_rays(raysVisible = false)` for a calmer display in cinema, or enable **gaze + pinch** so your lap hands only need to pinch.
- Lap gestures work with both hands; the palm wheel follows `palmMenuHand`. For media playback, pinch the on-screen transport controls (Cinema overlay) or use voice: “pause”, “skip forward 10 seconds”, “subtitles off”, “ambient glow off”.
- If tracking drops when your hands go below the glasses’ camera view, raise your elbows slightly until the pointer returns; the engine clears stale gesture state automatically.

**Ergonomic cadence:** keep shoulders relaxed, elbows near 90°, and use voice or the Puck for long stretches. Alternate hands for the radial menu to avoid repetitive wrist strain.

---

## 5. Air Keyboard & Text Entry

The air keyboard turns any focused text field into a floating additive-optics keyboard. It is designed for **short phrases and quick edits**; for long prose, voice dictation and a Bluetooth 5.3 keyboard are faster.

### Invocation and placement

- **Automatic:** pinch/activate a text field in an Android app or web panel; the keyboard floats in front of the focused panel, inside the `54° × 34°` comfort cone, tilted toward your eyes.
- **From the lap:** it can dock to your non-dominant forearm or a world anchor at `0.55–0.70 m` so your hands stay low.
- **From voice:** say “open keyboard” or focus a field and start dictating (the focused field receives the transcript). Dismiss by pinching **Done**, flicking the wrist down, or switching focus.

### Layout and visual design

- **10-column QWERTY** plus `Shift`, `123`, `Emoji`, `Space`, `Backspace`, `Return`, and a **mic** key for dictation. Word suggestions appear in a slim suggestion bar above the keys.
- Keys obey Blood XR’s touch-target rules (`bxr.ui.MIN_TARGET = 0.025 m`): keys are at least **25 mm** wide, with `8 mm` raised travel and a `5 mm` trip before a press registers (`RAISE` / `TRIP` in `bxr.ui`). That prevents accidental presses from hand-tracking jitter.
- **Additive styling:** keys are pure-black-masked with luminous crimson/cyan outlines and brighter pressed states. No opaque keyboard slab blocks the real world. The keyboard uses the active theme’s `borderGlow` and `panelOpacity`.
- **Focus cue:** the active key glows and plays a quiet click (`SND_CLICK`); a subtle haptic fires on press. The suggestion bar shows the current word and up to three completions.

### Typing mechanics

1. **Poke (near field):** extend the index fingertip and push the key (or pinch the key). Fingertip tracking is stabilized by the One Euro filter (§3.3), so slow approach does not overshoot.
2. **Gaze + pinch (far field):** look at a key so the gaze cursor highlights it, then micro-pinch. The key fires on pinch start; release does not repeat.
3. **Puck:** in Trackpad or Laser Pointer mode, move the cursor and tap; in Scroll Wheel mode, vertical drag scrolls candidate lists.
4. **Shift / caps:** pinch `Shift` to arm one-shot shift (highlighted amber); double-pinch to lock caps. `Backspace` repeats while held; `Space` inserts a space and accepts the highlighted suggestion with a pinch on the suggestion chip.
5. **Dictation:** pinch the mic key (or say “dictate”). Audio is captured from the 4-mic beamforming array with voice activity detection. If a `LocalSttBridge` is supplied, recognition stays on-device; otherwise Android’s system `SpeechRecognizer` service is used (and may process audio according to the OS speech service’s policy). `RECORD_AUDIO` permission is required and requested before first use. Punctuation marks can be spoken (“comma”, “period”, “new line”).
6. **Editing:** pinch a word on the suggestion bar to replace the current token; use the left/right arrow keys or voice “select all”, “delete word”. Bluetooth keyboard input bypasses the air keyboard entirely.

**Accessibility & fallbacks:** everything on the air keyboard is reachable by gaze + pinch, Puck, Bluetooth keyboard, or voice. Key labels use high-contrast luminous type at 32 PPD; no information is conveyed by color alone (pressed keys also scale/lift and play a cue).

---

## 6. Compute Puck Touchpad

The Snapdragon Reality Elite Compute Puck’s capacitive touchpad is the precision fallback when your arms are tired or you are at a desk. It reports `DOWN`, `MOVE`, `UP`, `TAP`, `DOUBLE_TAP`, `LONG_PRESS`, and `SCROLL`; `PuckTouchpadController` maps them into cursor moves, clicks, and scroll deltas.

| Mode | Wire value | Gain / behaviour | Best for |
| :--- | :--- | :--- | :--- |
| **Trackpad** (default) | `trackpad` | Relative cursor motion, gain `1.0×` (global sensitivity `0.1–4×`); cursor clamped to a normalized `[-1, 1]` field; cursor always visible | General browsing, form fields, precise clicks |
| **Laser Pointer** | `laser_pointer` | Gyro-assisted pointing with fine absolute nudges; movement gain `0.65×` | Distant cinema screens, small UI, Blood XR targets |
| **Scroll Wheel** | `scroll_wheel` | Vertical drag produces smooth scroll deltas `-dy × sensitivity`; cursor hidden unless touching | Long documents, timelines, playlists |

**Touch actions (all modes)**

| Action | Result |
| :--- | :--- |
| Tap | Click at current cursor position (`PuckEvent.Click(isDoubleClick = false)`) |
| Double tap | Double-click / select word (`isDoubleClick = true`) |
| Long press | Long-press / context menu (`isLongPress = true`) |
| Down + move | Move (Trackpad/Laser) or scroll (Scroll Wheel) |
| Up | Ends touch; stops scrolling |

**Switch modes** with voice or tool call: `toggle_hand_rays(puckTouchpadMode = "laser_pointer" | "trackpad" | "scroll_wheel")`. The current mode is stored in workspace state and restored by `load_workspace_snapshot`. Tune sensitivity in the input settings (controller clamps it to `0.1–4×`). When resting your hands at your sides, Trackpad mode plus quick taps is the lowest-effort way to drive the desktop; use Laser Pointer when you are looking across the room at a cinema or wall panel.

---

## 7. Additive-Optics Visual Hierarchy

XREAL Aura’s optical see-through lenses **add** light; pure black (`#000000`) is invisible. Blood Aura’s interface therefore obeys a strict “floating glass” system:

### 7.1 Non-negotiable rules

1. **Black is clear air.** Never paint opaque dark slabs behind windows, never add drop shadows. Surfaces are dark-glass tints with **luminous rim strokes** (1.5 dp neon crimson `#FF3B5C` or prism cyan `#38BDF8`) to separate overlapping panels.
2. **One focus, clear hierarchy.** Exactly one panel is focused (brightest rim, slight halo). Other panels are dimmer; off-FOV panels hibernate and stop consuming GPU.
3. **Typography is the interface.** Text is high-contrast on clear/additive glass; use size and weight before color. Keep body text within the comfort cone at `32 PPD`; prefer ≥ 14–16 dp equivalent labels and larger titles.
4. **Color is a status cue, never the only cue.** Primary crimson = brand/active; cyan = secondary/interactive; green = live/connected; amber = warning; violet = party/creative. Pair color with icon, label, weight, or motion.
5. **Motion confirms, never distracts.** 120 Hz panels plus 3 ms reprojection keep motion crisp; animate opacity/scale over 150–300 ms. Peripheral panels should not pulse continuously. In Blood XR, ambient motes and grid are hidden automatically in additive AR (`BLEND_ADDITIVE`) so black remains transparent.
6. **Dimming is part of the canvas.** Electrochromic level changes the real room behind the UI; do not change text brightness inversely. Levels: `0` Clear Passthrough, `1` Light Tint, `2` Command Center, `3` Focus, `4` Gaming, `5` Cinema Blackout. In additive AR the 3D glass tint scales down from `1.15` at level 0 to `0.55` at level 5 so geometry stays legible without washing out the room.

### 7.2 Layer stack (back → front)

| Layer | Contents | Examples |
| :--- | :--- | :--- |
| **L0 · Real world** | Passthrough of the room / physical desk | Always present through clear areas |
| **L1 · Ambient stage** | Non-interactive Blood XR dressing (horizon rings, motes, grid — AR hides these when additive) | Subtle depth cues only |
| **L2 · Peripheral panels** | Side windows, the dock, the shelf of parked windows | Quieter edges, content shown small |
| **L3 · Focused panel** | The main window with its title bar and controls, cursor/ray | Accent-colored edge |
| **L4 · Voice & captions** | Voice button and word-lit captions | Captions keep their own row and never cover a window |
| **L5 · System modal** | Palm radial wheel, air keyboard, login card, capture confirmation/LED | Dims or dismisses background input; modal focus |

The **voice orb** floats at `(0, 1.01, -1.12)` in the Blood XR stage, just below the comfort cone so it is glanceable without covering work. Its four states are visually distinct: **Idle** (slow warm pulse), **Listening** (cyan, rhythmic 5.5 Hz pulse), **Thinking** (violet-cyan blend, fast 8 Hz rings), **Speaking** (crimson/cyan shimmer at 9 Hz with larger halo). Word-timed captions appear in the caption bar beneath the focused panel.

### 7.3 Theme presets and tuning

| Preset | Primary | Accent | Character |
| :--- | :--- | :--- | :--- |
| `blood_crimson` (default) | `#FF3B5C` | `#38BDF8` | Signature Blood Aura neon crimson + prism cyan |
| `prism_cyan` | `#38BDF8` | `#A78BFA` | Cool, high-clarity work theme |
| `obsidian_gold` | `#F5B942` | `#FF7A45` | Warm cinema/creative accent |
| `pure_minimal` | `#FFFFFF` | `#9CA3AF` | Maximum legibility, minimal color |
| `neon_arcade` | `#FF2DAA` | `#22FFB5` | High-energy gaming |

Tune with `customize_theme(preset, borderGlow 0–1, panelOpacity 0.4–1.0)`; defaults are `borderGlow = 0.85`, `panelOpacity = 0.72`. In bright rooms raise brightness (up to 1050 nits) and dimming; in dark rooms lower brightness to avoid halation and use dimming level `0–1` unless watching a film or playing in a dark room. Never rely on the glass tint alone to make tiny text readable — increase type size instead.

### 7.4 Feedback vocabulary

| Event | Visual | Audio / haptic |
| :--- | :--- | :--- |
| Hover / ray target | Rim brightens, ray dot expands | Soft `SND_HOVER` (Blood XR) |
| Pinch / grab | Target compresses slightly, ring closes | `SND_GRAB`, light haptic (`0.30`, `12 ms`) |
| Drop | Ring settles | `SND_DROP` |
| Mode switch | Pedestal/petals flash; panel arc reflows | `SND_CHIME`, haptic (`0.30–0.35`) |
| Voice listening | Orb cyan pulse, mic glyph | Low confirm chime |
| Barge-in | Speech playback stops `< 10 ms`; orb returns to listening | Immediate waveform |
| Capture | Visible confirmation + **RGB privacy LED on** | System shutter cue |

---

## 8. Voice as a Parallel Input Channel

Bare hands are never required for any action. The 4-mic beamforming array feeds a full-duplex voice loop with `< 10 ms` barge-in and 24 spatial tool commands from `shared/protocol/aura_commands.json`. Speak naturally:

- “Switch to IMAX Cinema and dim the lenses to 5.”
- “Open Plex and YouTube in Cinema Hero, then pause.”
- “Recenter my workspace, keep pinned panels.”
- “Use the next NeuTTS voice and set captions on.”
- “Hide hand rays and switch the puck to laser pointer.”
- “Save this workspace as movie night.”
- “Take a spatial photo.” (RGB camera + privacy LED; see [SECURITY.md](../SECURITY.md).)

Voice is processed into text: by a `LocalSttBridge` if provided (on-device), otherwise by Android’s `SpeechRecognizer` service; spoken replies are synthesized locally by NeuTTS Mini 1. See [VOICE_AND_OPENAI.md](VOICE_AND_OPENAI.md) for sign-in, voice studio, and privacy details.

---

## 9. Input Settings & Command Reference

All input preferences are part of the shared workspace state and the 24-command protocol.

| Goal | Command / tool call | Notes |
| :--- | :--- | :--- |
| Show/hide targeting rays | `toggle_hand_rays(raysVisible = false)` | Rays hidden for a calmer cinema view; gestures still work near-field |
| Choose palm-menu hand | `toggle_hand_rays(palmMenuHand = "left" \| "right" \| "both")` | Default `left`; updates the gesture engine immediately |
| Change Puck mode | `toggle_hand_rays(puckTouchpadMode = "laser_pointer" \| "trackpad" \| "scroll_wheel")` | Restored across workspace snapshots |
| Recenter panels | `recenter_space(includePinned = false)` | Pinned world panels stay anchored unless `includePinned = true` |
| Restore a layout | `load_workspace_snapshot(name = "movie night")` | Restores windows, anchors, dimming, theme, input prefs, audio EQ |
| Tune chrome | `customize_theme(preset = "prism_cyan", borderGlow = 0.7, panelOpacity = 0.6)` | `borderGlow` 0–1; `panelOpacity` 0.4–1.0 |
| Park focused window | Left wrist flick | Or use the orbital dock / `close_app` is destructive — park is non-destructive |
| Close focused window | Right wrist flick | Closes the focused non-pinned panel |

All 24 commands, their parameters and enums are defined in [shared/protocol/aura_commands.json](../shared/protocol/aura_commands.json) and mirrored in Kotlin (`AuraCommand`), the OpenAI tool schema, the Blood XR stage (`xr-engine/commands.blood`) and the live web simulator (`site/js/protocol-data.js`). See [ARCHITECTURE.md](ARCHITECTURE.md) for module boundaries.

---

## 10. Ergonomics & Troubleshooting

### Session checklist

- [ ] Fit the glasses comfortably; the nose bridge should not carry most of the weight.
- [ ] Set brightness/dimming for the room (auto dimming is available via `set_electrochromic_dimming(auto = true)`).
- [ ] Put frequently used apps in the central comfort cone (`arrange_workspace` or `focus_window`).
- [ ] Use `gaze + pinch` for far cinema panels; save arm reach for near work.
- [ ] Keep water nearby; blink regularly (additive displays do not dim the room, so dry eyes are the most common fatigue cause).
- [ ] Every 30–45 minutes, look at something 6 m away for 20 seconds.

### Common issues

| Symptom | Likely cause | Fix |
| :--- | :--- | :--- |
| Pinch triggers while resting hand | Fingers naturally close together | Keep thumb and index slightly apart; pinch is ratio `≤ 0.30` of palm scale. Use Puck/gaze+pinch for passive browsing. |
| Pinch releases mid-drag | Gap rose above `0.46 ×` palm scale | Keep thumb/index closer; reduce fast hand motion; avoid moving wrist through a pinch transition. |
| Two-hand resize jumps | One hand briefly lost pinch | Keep both pinches closed with small motion; release both deliberately. The engine suppresses single-hand drags during a two-hand transform. |
| Palm wheel does not open | Palm tilted away (`normal.y < 0.60`), fingers curled, or using the wrong hand | Face open palm toward your face, extend at least two fingers, hold 320 ms; check `palmMenuHand`. |
| Palm wheel opens accidentally | Glancing with open palm for >320 ms | Curl fingers or use `palmMenuHand = "right"` if left hand rests palm-up; lower dwell only via configuration. |
| Wrist flick triggers accidentally | Fast reach motion at open hand | Slow down reaches (`< 1.6 m/s`) or make a fist/pinch first; flicks are suppressed while pinching. |
| Gaze + pinch selects wrong panel | Multiple panels overlap gaze ray, or cursor jitter | Space panels with `arrange_workspace`; lower One Euro `cutoff`/`gain_pos` for less jitter or raise for less lag; keep target in comfort cone. |
| Distant click does nothing | No gaze target (`gazeTargetWindowId` null) | Look directly at the panel so gaze ray hits it; ensure `distantPinchEnabled = true`; use near pinch or Puck laser as fallback. |
| Puck cursor drifts too fast | Sensitivity too high | Lower sensitivity in input settings (`0.1–4×`); use Laser Pointer mode (0.65× gain) for distant targets. |
| Puck scroll scrolls wrong direction | Vertical drag maps `-dy` | Drag down on touchpad to scroll up (natural scrolling); use the opposite motion if preferred. |
| Hand tracking drops at lap | Hands below camera view cone | Raise forearms slightly; sit with hands in front of torso; ensure even lighting. |
| Air keyboard keys misfire | Fingertip near two keys / jitter | Approach keys perpendicularly; use pinch instead of poke; use gaze+pinch; keys obey 25 mm minimum target. |
| Eye strain / neck ache | Panels too close, high, or at edge of FOV | Use `recenter_space`; `focus_window`; keep panels 1.8–3.0 m away; lower brightness; take breaks. |
| Text unreadable in bright sun | Lens additive contrast washes out | Raise display brightness (`set_display_brightness`) and electrochromic level (up to 4–5) or move to shade; use `pure_minimal` theme. |

### Related guides

- Hardware specs: [SPECS_XREAL_AURA.md](SPECS_XREAL_AURA.md)
- System architecture & module map: [ARCHITECTURE.md](ARCHITECTURE.md)
- Voice, OpenAI sign-in, NeuTTS Mini 1, captions: [VOICE_AND_OPENAI.md](VOICE_AND_OPENAI.md)
- Cinema & gaming setups: [CINEMA_AND_GAMING.md](CINEMA_AND_GAMING.md)
- Building Blood XR worlds, widgets and games: [BLOOD_XR_PLUGIN_GUIDE.md](BLOOD_XR_PLUGIN_GUIDE.md)
