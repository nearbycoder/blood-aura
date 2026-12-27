# Blood Aura — Travel, Smart Home, Multi-Device Ecosystem & Biometric Privacy Suite

> **Wave 9 · Agent W9-20 · Spec `ECOSYSTEM_TRAVEL_AND_PRIVACY.md`**
> Authoritative technical architecture and user guide for Blood Aura's Travel Mode, Smart Home 6DoF, Multi-Device Ecosystem, Optical Calibration and Biometric Privacy Suite. Every hardware constant is anchored to [SPECS_XREAL_AURA.md](SPECS_XREAL_AURA.md), the module boundaries in [ARCHITECTURE.md](ARCHITECTURE.md), and the **24-command / 5-mode** protocol in [aura_commands.json](../shared/protocol/aura_commands.json).

---

## Table of Contents

1. [Hardware, Protocol & Optics Anchors](#0-hardware-protocol--optics-anchors)
2. [Travel, Airplane & Train Stabilization + Flight Companion](#1-travel-airplane--train-horizon-stabilization)
3. [Compute Puck Power, Thermal Governor & Wear-State Guard](#2-compute-puck-power-thermal-governor--wear-state-guard)
4. [Optical Calibration & Auto Ambient Lux Dimmer](#3-optical-calibration--auto-ambient-lux-dimmer)
5. [Biometric Multi-User Vault, Guest Demo & Privacy Shield](#4-biometric-multi-user-vault-guest-demo--privacy-shield)
6. [6DoF Smart Home & Multi-Device Ecosystem](#5-6dof-smart-home--multi-device-ecosystem)
7. [Everyday Lifestyle Companions](#6-everyday-lifestyle-companions)
8. [End-to-End Workflows & Failure Runbooks](#7-end-to-end-workflows--failure-runbooks)
9. [Developer Reference, Test Matrix & Acceptance Checklist](#8-developer-reference-test-matrix--acceptance-checklist)

---

## 0. Hardware, Protocol & Optics Anchors

These constants are shared by every Wave 9 subsystem. If a design choice conflicts with this table, the table wins.

| Anchor | Exact value | Engineering consequence for Wave 9 |
| :--- | :--- | :--- |
| **Platform** | XREAL Aura running **Android XR** on the **Snapdragon Reality Elite** Compute Puck | Jetpack XR/OpenXR host, local BLE/GNSS/Wi-Fi 6E, foreground services for timers and transit alerts |
| **Displays** | Dual Sony Micro-OLED, **1920 × 1200 per eye** (4.61M px total) | Two independent burn-in maps and calibration profiles; per-eye sub-pixel compensation |
| **Sharpness** | **32 PPD** | HUD numerals ≥ 32 px, minimum pinch target ≥ 58 px; Vernier calibration uses sub-pixel line placement |
| **FOV** | **70° diagonal**, X Prism optical see-through | ≈ 59.4° × 37.1° per eye; active chrome stays in the central **54° × 34°** comfort cone |
| **Optical blend** | **Additive light** (`BLEND_ADDITIVE`) — `#000000` renders transparent | No opaque HUD backgrounds; every overlay is luminous glyphs and 1.5 dp rims |
| **Refresh** | **120 / 90 / 72 Hz** (8.33 / 11.11 / 13.89 ms frame budgets) | 120 Hz gaming/DP-In; 90 Hz default; 72 Hz power saving and exact 3 × 24 fps cinema cadence |
| **Brightness & color** | Up to **1050 nits** peak, 100% sRGB, individually calibrated (**ΔE < 3**) | Ambient dimmer spans 0.1–100,000 lux with 1050-nit ceiling; night floor preserves dark adaptation |
| **Electrochromic dimming** | **5-level electrochromic dimming** (0–5, manual and auto) | Shared actuator for `AmbientLuxDimmerEngine`, Flight Companion presets and sun-glare advisory |
| **Glasses co-processor** | **XREAL X1S**, **~3 ms** motion-to-photon | Fixed 3 ms term in stabilizer, beam and HUD latency budgets; anchor reprojection |
| **Cameras** | 2 corner SLAM/hand cameras + 1 high-res **RGB AI camera with privacy LED** | 26-joint hand tracking and 6DoF room anchors; RGB camera hardware-interlocked to LED; QR scan only with LED |
| **Input** | Bare hands, **Puck capacitive touchpad**, 4-mic beamforming array, **BT 5.3**, **fingerprint power button** | Biometric unlock on the power button; companion LAN trackpad/keyboard; Wear OS crown; voice-only kitchen mode |
| **Audio** | Open-ear **Bose EQ spatial speakers** + 4-mic array | Open-ear privacy cap in public transit; LE Audio LC3 private route; Find-My chime and timer alarms |
| **Connectivity** | **Wi-Fi 6E**, **BT 5.3**, **GNSS**, **USB-C DP Alt Mode** | Local-LAN companions, offline flight mode, on-device solar/transit math, DP-In video |
| **Compute Puck** | Snapdragon Reality Elite, **48 TOPS** NPU, 12/16 GB RAM, 256/512 GB UFS 4.0, 265 g, active cooling | On-device QR/phishing analysis, BLE decoding, local inference; never cloud-dependent for safety controls |
| **Battery & charging** | **4,455 mAh / 34.84 Wh** pack, **57W USB-C PD** | Endurance planner, CC/CV taper, travel charge limit, thermal-aware charge throttling |
| **On-device voice** | NeuTTS Mini 1 (~80 MB Q8_0, ~47 ms TTFA CPU, 24 kHz PCM) | Travel prompts, kitchen timers, transit announcements — offline and private |
| **Protocol surface** | **24 commands**, **5 spatial modes** | All Wave 9 features ride existing commands or signed companion transports; no sixth mode, no 25th built-in command |

### 0.1 The five spatial modes

| Mode ID | Label | Default dimming | Target refresh | Wave 9 role |
| :--- | :--- | :---: | :---: | :--- |
| `command_center` | Command Center | `2` | 90 Hz | Smarthome room-pinned control wall, transit board, recipe next to calendar |
| `imax_cinema` | IMAX Cinema | `5` | 90 Hz | In-flight cinema preset, hotel movie night with LE Audio private routing |
| `hyper_gaming` | Hyper Gaming | `4` | 120 Hz | USB-C DP-In handheld travel gaming, fitness power HUD (120 Hz not required) |
| `focus_pod` | Focus Pod | `3` | 90 Hz | Work-from-train reading, flight sleep pacer, workout HUD core |
| `spatial_party` | Spatial Sandbox | `1` | 90 Hz | Boarding pass, passport/PNR-friendly view, guest demo, public passthrough |

**Travel Mode is an overlay, not a mode.** `TravelHorizonStabilizer`, `FlightCompanionHud`, `AuraWearStateManager` and the travel privacy policies run on top of the existing five modes: `spatial_party` while boarding, `focus_pod` for reading or sleep, `imax_cinema` for movies, `command_center` for work. Switching spatial mode preserves the travel overlay and its horizon lock state.

### 0.2 Per-eye angular geometry (32 PPD)

The 16:10 displays span approximately **59.4° horizontally × 37.1° vertically**, matching the 70° diagonal rating:

```text
h ≈ 59.4° / v ≈ 37.1°  (70° diagonal, 16:10, linear-angle convention)
px/deg horizontal = 1920 / 59.4 = 32.3
px/deg vertical   = 1200 / 37.1 = 32.3   →  32 PPD

Comfort cone: 54° × 34° = 90.9% of horizontal FOV and 91.6% of vertical FOV.
Comfort-cone area at 2 m: 2 · 2 · tan(27°) ≈ 2.04 m wide, tan-folded arc constrained by layout solver.
```

Practical consequences:

- **Safe HUD padding:** with prescription inserts, the usable cone shrinks (see §3.1); critical controls never sit in the outer 5% of pixels.
- **Dimmable world, not just pixels:** electrochromic dimming reduces transmitted real-world luminance, which is as important as pixel emission in additive optics.
- **No opaque scrims:** flight cards, recipe steps, departure boards and smarthome panels are borderless luminous text over the real world. Contrast comes from glyph luminance, rim strokes and electrochromic tint.

### 0.3 Latency budgets shared across Wave 9

| Path | Budget | Notes |
| :--- | ---: | :--- |
| X1S stabilization / reprojection | **3.0 ms** fixed | Include in every motion-to-photon budget |
| Displays @ 120 / 90 / 72 Hz | **8.33 / 11.11 / 13.89 ms** | Frame time; 72 Hz suits 24 fps video and sleep/low-power reading |
| `TravelHorizonStabilizer` filter compute | ≤ **0.4 ms** per frame | Adaptive 1.5–15 Hz band-stop + banked-turn compensation |
| `AmbientLuxDimmerEngine` sample → new target | τ = 250 ms brighten, 1.5 s dim, 1.2 s level dwell | Exponential pupil-matched ramp; intentionally slower than frame rate to avoid oscillation |
| Glasses-off → display dark | ≤ **2.0 s** debounce + 1 frame | Then standby rail; wake to usable frame ≤ 400 ms |
| Tether detach → atomic checkpoint | ≤ **250 ms** (target 20 ms event detect) | Two-slot A/B journal survives power cut mid-write |
| Companion LAN pointer move → Aura cursor | p95 < **25 ms** | Coalesced up to 120 Hz, HMAC-SHA256 per frame |
| Watch crown detent → Aura dimming update | ≤ **300 ms** typical | Authoritative Aura state echoed back; no unsynced UI |
| QR beam preview → first paint | ≤ **150 ms** after decode | On-device phishing guard runs before any navigation |
| Recipe voice intent → local TTS ack | ~ **50–200 ms** | NeuTTS Mini 1 ~47 ms TTFA CPU; local intent parse first |

### 0.4 Additive-optics contract for every Wave 9 surface

1. **Black is clear.** Every card body is `#000000`; persistent tints are forbidden. `#000000` also means zero OLED stress, which is the first line of burn-in defense.
2. **Rim, don't shadow.** Separate overlapping cards with 1.5 dp luminous rims (`#FF3B5C` crimson, `#38BDF8` cyan, `#34D399` mint, `#F5B942` amber, `#A78BFA` violet) and readable glyphs.
3. **Glyph-first text.** Use large, thin-weight-friendly numerals at 32–48 px for glanceable HUDs. Additive output cannot fake dark text on a white card; emit light text on transparency.
4. **Center-weighted.** Stabilized horizon marks, focus rings, timer readouts and voice captions stay inside the 54° × 34° comfort cone; peripheral boards live at 18°–42° yaw.
5. **Additive contrast physics.** A lit white surface under direct sun has scene luminance `L_world = E·ρ/π`. At 10,000 lux and `ρ = 0.8`, `L_world ≈ 2,546 cd/m²`; peak 1050-nit emission alone gives only `1 + 1050/2546 ≈ 1.41:1` contrast. Outdoor HUDs therefore cap electrochromic tint at walking-safe level 3 (levels 4–5 only when stationary or in cinema), minimize glyph area, boost OLED nits to peak where the mode allows, and advise moving out of direct glare.
6. **Privacy by emission.** Micro-OLED emission goes toward the wearer's eye only. Bystanders cannot read a boarding pass, PNR or message on the lens — which lets Blood Aura mask *audio* and *backup exports* while keeping the visual HUD private.

---

## 1. Travel, Airplane & Train Horizon Stabilization

Travel Mode combines two cooperating services:

- **`TravelHorizonStabilizer`** — 3DoF attitude stabilization that keeps virtual content readable through turbulence, rail joints, bus vibration and banked turns.
- **`FlightCompanionHud`** — boarding-pass parsing, flight-phase dimming and audio presets, 34.84 Wh endurance planning, and a circadian sleep pacer.

### 1.1 `TravelHorizonStabilizer` architecture

```mermaid
flowchart LR
    subgraph SENS["Inputs"]
        IMU["IMU gyro + accel<br/>high-rate sampling"]
        GNSS["GNSS ground speed<br/>optional, airplane/train"]
        ENV["Wear-state + mode<br/>cabin / horizon / off"]
    end

    subgraph FILTER["TravelHorizonStabilizer"]
        AHRS["Quaternion AHRS<br/>gyro integration + gated accel correction"]
        BANK["Banked-turn estimator<br/>phi = atan2(v * yawRate, g)"]
        SPLIT["Band split<br/>HP 1.5 Hz · LP 15 Hz"]
        ADAPT["Adaptive turbulence gate<br/>energy -> alpha, 50 ms attack / 1.5 s release"]
        REM["Band subtract<br/>theta_out = theta - (1-alpha) * BP(theta)"]
        CLAMP["Safety clamps<br/>bank <= 35 deg, slew <= 8 deg/s"]
    end

    subgraph OUT["Output"]
        SCENE["Reprojected window root<br/>3DoF · yaw/pitch/roll only"]
        HUD["Horizon marker + HUD chrome<br/>X1S 3 ms MTP"]
    end

    IMU --> AHRS
    GNSS --> BANK
    AHRS --> BANK --> SPLIT
    AHRS --> SPLIT
    SPLIT --> ADAPT --> REM --> CLAMP
    AHRS --> REM
    ENV --> CLAMP
    CLAMP --> SCENE
    CLAMP --> HUD
```

#### Reference frames

| Frame | Definition | Use |
| :--- | :--- | :--- |
| **Earth-horizontal** | Gravity-down, local ENU | True horizon line, banked-turn roll target |
| **Cabin / vehicle** | Rigid with seat/vehicle floor | Default parent frame for windows (no translation parallax) |
| **Head** | XR head pose from X1S tracking | Yaw/pitch/roll viewing direction; never double-applied to stabilized HUD |
| **Virtual horizon** | Earth-horizontal plane rendered at fixed infinity direction | Roll/pitch reference compensated for vehicle bank |

#### Why 3DoF, not 6DoF, inside a moving vehicle

Inside an aircraft or train, SLAM against a moving cabin produces apparent world motion or drift when other passengers move. More importantly, translational parallax in a moving vehicle is a strong vection trigger for motion sickness. Travel Mode therefore locks virtual content to **3DoF** (rotation only) and disables translational reprojection unless the user explicitly parks a panel on a stable wall in a stationary train. Hand tracking stays active; window placement is at a fixed virtual radius (1.6–3.2 m) in the cabin frame.

#### Turbulence filter (1.5–15 Hz)

Voluntary head motion and vehicle turns live mostly below **1.5 Hz**; airframe buffet, rail joints, engine harmonics and road vibration dominate **1.5–15 Hz**. The filter removes energy only in that band, preserving normal head tracking without adding low-band latency:

```text
omega_l = 2*pi*1.5  = 9.425 rad/s
omega_h = 2*pi*15   = 94.248 rad/s

H_HP(s) = s^2 / (s^2 + sqrt(2)*omega_l*s + omega_l^2)      // 2nd-order Butterworth high-pass
H_LP(s) = omega_h^2 / (s^2 + sqrt(2)*omega_h*s + omega_h^2) // 2nd-order Butterworth low-pass
H_BP(s) = H_HP(s) * H_LP(s)

theta_BP[n] = H_BP(z) * theta[n]                             // roll & pitch band components
e[n] = sqrt( mean_{k=n-24..n} ||theta_BP[k]||^2 )           // 250 ms RMS energy

alpha = clamp( 1 / (1 + (e / e_turn)^2), alpha_min, 1 )      // e_turn ≈ 0.35 deg, alpha_min = 0.08
theta_out[n] = theta[n] - (1 - alpha) * theta_BP[n]
```

- **Quiet flight (`e << e_turn`):** `alpha → 1`, so `theta_out ≈ theta`; no unnecessary smoothing of intentional head movement.
- **Turbulence (`e >> e_turn`):** `alpha → 0.08`, so the 1.5–15 Hz band is attenuated by up to ~22 dB while slow intentional turns and very fast gyro motion pass.
- **Asymmetric envelope:** attack 50 ms (suppress immediately on a buffet), release 1.5 s (avoid pumping as turbulence subsides).
- **Narrowband notches:** up to four adaptive biquad notches track sustained propeller/engine tones detected in 15–120 Hz below 15% energy; notches are disabled in quiet conditions.
- **Safety clamp:** final correction is clamped to **±35° roll** and **±8°/s slew**; never hides loss of tracking. If IMU health degrades, the stabilizer cross-fades to cabin lock and shows a small amber `STAB` warning.

#### Banked-turn compensation

A coordinated turn tilts the apparent vertical and rotates the real horizon inside the cabin. Using yaw rate from the gyro and forward speed `v` (GNSS ground speed when available; otherwise a conservative IMU/vehicle estimate), the coordinated-turn relation is:

```text
tan(phi_turn) = v * omega_yaw / g
phi_turn      = atan2(v * omega_yaw, g)
omega_yaw     = g * tan(phi_turn) / v

Example — airliner: v = 230 m/s, bank = 25 deg
  omega_yaw = 9.81 * tan(25 deg) / 230 = 0.0199 rad/s = 1.14 deg/s
  turn radius = v / omega_yaw = 11.6 km
Example — train: v = 30 m/s, cant = 6 deg
  omega_yaw = 9.81 * tan(6 deg) / 30 = 0.0344 rad/s = 1.97 deg/s
  turn radius = v / omega_yaw = 873 m
```

Compensation rules:

1. The virtual horizon and the stabilized HUD root receive the **opposite** roll of the estimated bank so the rendered horizon remains parallel to the real horizon seen through the prism.
2. Only sustained bank (0.8 s hysteresis, `|omega_yaw| > 0.01 rad/s`, speed valid) activates compensation; transient lateral jerks stay in the 1.5–15 Hz rejection band rather than rolling the UI.
3. At taken-off level flight, a gentle 2-second blend prevents a visible snap. Pitch compensation is second-order and capped at **±6°**; roll is capped at **±35°**.
4. In a **train**, GNSS may be intermittent (tunnels), so the estimator holds the last valid speed with decay to zero over 10 s, and cant compensation is capped at **±10°**. On a stationary platform the stabilizer reverts to a plain gravity-aligned 3DoF HUD.
5. Accelerometer correction of the AHRS is gated when `| ||a|| − g | > 0.15 g` or during sustained turns, preventing centripetal acceleration from tilting the gravity estimate.

#### Stabilizer modes

| Mode | Window panels | Horizon marker | Best for |
| :--- | :--- | :--- | :--- |
| `stabilize_hud` (default) | Follow cabin/head yaw; roll follows head | Earth-horizon compensated for bank and turbulence | Boarding pass, flight HUD, reading |
| `cabin_lock` | Rigid to cabin; turbulence band heavily attenuated | Cabin-level only | Motion-sensitive users; taxi/takeoff |
| `horizon_lock` | Entire workspace counter-rolls with horizon | Earth-horizon locked | Movies/reading during gentle turns; can be tiring in severe turbulence |
| `off` | Plain 3DoF head-locked | None | Stationary use; saves battery |

User workflow (voice, or radial wheel → Travel):

```text
"Travel mode, stabilize the horizon."          → overlay on, stabilize_hud, 90 Hz, auto dim
"Lock the screen to the cabin."                → cabin_lock, turbulence attenuation up
"Show the horizon line."                       → toggle minimal 0.5 deg horizon tick
"Switch to IMAX and dim to 5."                 → imax_cinema + level 5; stabilizer stays active
```

Motion-comfort tips: keep panels in the **54° × 34°** comfort cone, prefer `focus_pod` with 12° curvature during turbulence, reduce peripheral content, and let the ambient dimmer apply electrochromic tint level 1–2 in rough air to lower peripheral visual flow.

### 1.2 `FlightCompanionHud`

`FlightCompanionHud` turns the glasses into an offline-capable flight companion: boarding pass, gate/seat/time, phase-aware dimming, battery endurance and a jet-lag schedule.

```mermaid
flowchart LR
    subgraph INPUT["Boarding pass inputs"]
        QR["Phone screen QR<br/>PDF417 / Aztec"]
        CAM["RGB AI camera scan<br/>privacy LED ON, frames discarded"]
        DEEP["Companion deep link<br/>or manual fallback"]
    end

    PARSE["IATA BCBP parser<br/>Resolution 792 M1 validation"]
    VAULT["Profile-encrypted flight card<br/>TTL 24 h after arrival"]
    PHASE["Flight phase engine<br/>schedule + GNSS/clock + user state"]
    DIMMER["Dimming / refresh presets<br/>Electrochromic + brightness"]
    PLAN["34.84 Wh endurance planner<br/>live power budget"]
    SLEEP["Jet-lag sleep pacer<br/>phase-shift plan + light cues"]

    QR --> PARSE
    CAM --> PARSE
    DEEP --> PARSE
    PARSE --> VAULT --> PHASE
    PHASE --> DIMMER
    PHASE --> PLAN
    PHASE --> SLEEP
```

#### IATA BCBP boarding-pass parsing

`FlightCompanionHud` decodes **IATA Resolution 792 Bar Coded Boarding Pass (BCBP)** payloads (PDF417 or Aztec, format code `M`, mandatory 60-character block followed by optional variable-length data groups):

| Logical field | Width | Validation / handling |
| :--- | :---: | :--- |
| Format code | 1 | Must be `M`; reject anything else |
| Number of legs | 1 | `1–9`; multi-leg stored as ordered array |
| Passenger name | 20 | Printable ASCII uppercase/padding; never spoken aloud in public transit; masked on lock screen |
| Electronic ticket indicator | 1 | Expect `E`; warn on legacy paper ticket |
| Operating carrier PNR | 7 | Alphanumeric; **Tier-S secret**: masked as `•••••••` unless user taps-and-holds with biometric unlock |
| Origin airport | 3 | Validate against offline IATA airport table |
| Destination airport | 3 | Validate; reject same origin/destination |
| Operating carrier | 2 | Uppercase IATA airline code; resolve display name offline |
| Flight number | 4–5 | Space-padded numeric; join with carrier |
| Julian date of flight | 3 | `001–366`; resolve against departure year; reject date > 48 h in past unless explicitly archived |
| Cabin / compartment | 1 | Map known codes to Economy / Premium / Business / First; unknown shown raw |
| Seat number | 4 | Alphanumeric; trim padding |
| Check-in sequence | 4 | Numeric; optional for gate display |
| Passenger status | 1 | Decoded per IATA code table; shown only in details |
| Variable data groups | variable | Each group has a 2-digit length prefix; total payload cap **4 KiB**; reject truncated groups and unknown prefixes gracefully |

Parser invariants:

1. Decode bytes strictly as printable ASCII; reject control characters and non-ASCII payloads.
2. Run every offset read through a bounds-checked cursor (no unchecked slicing). Malformed input returns a typed parse error, never a crash.
3. Parse `M1` on-device; no boarding pass, PNR, name or seat is logged, sent to analytics or uploaded. The stored flight card lives in the profile vault, TTL 24 h after scheduled arrival, then auto-purges.
4. **Scanning path:** the companion phone may display the PDF417/Aztec QR; Aura scans it with the **RGB AI camera**, which forces the **hardware privacy LED on**, decodes a single frame on-device, discards the frame, and never stores the image. A pasted deep link or manual entry is always available when camera use is declined.
5. Multi-leg itineraries show the current leg plus an "Onward flight" pill within the comfort cone; PNR is shared only across legs of the same booking.

#### Flight-phase presets

Dimming level is the electrochromic tint (0 clear → 5 blackout); brightness is Micro-OLED emission (up to **1050 nits**). Both are selected per phase with ambient-dimmer override allowed in `AUTO`:

| Flight phase | Trigger | Dimming | Brightness target | Refresh | Audio route | HUD content |
| :--- | :--- | :---: | :---: | :---: | :--- | :--- |
| **Boarding** | Before departure −45 min | Auto `0–1` | 50–65% | 90 Hz | Bose, announcements ducked | Gate, seat, boarding countdown; PNR masked |
| **Taxi / gate hold** | Doors closed to takeoff roll | `2` | 70–80% | 90 Hz | Bose, alert chime low | Route progress, delay banner, "flight mode" checklist |
| **Takeoff** | Ground speed > 40 kt | `2–3` | 75–85% | 90 Hz | Alerts only | Decluttered; `cabin_lock` offered; stabilizer armed |
| **Cruise day** | En route, sunlight/ALS high | `3` (auto `2–4`) | Ambient curve → up to 1050 nits | 90 Hz | Bose or LE Audio | Reading/web, flight progress, endurance, arrival clock |
| **Turbulence** | Turbulence RMS gate active | `1–2` | 65–75% | 90 Hz → `72 Hz` if thermal | Alerts | `stabilize_hud`, minimal chrome, comfort prompt |
| **Cinema** | User selects `imax_cinema` | `5` | 25–40% (dark cabin) | 90 Hz | Bose `cinema_bass` or private LC3 | Curved 42° hero, subtitles, dimmed cabin |
| **Night / sleep** | Sleep pacer schedule | `0` | 40–80 nits, amber palette | 72 Hz | Volume capped, voice off | Clock/first light, landing wake; notifications silenced |
| **Landing** | Descent started | `2` | 70–80% | 90 Hz | Alerts + arrival | Arrival gate/baggage, connection time, wake 30 min prior |

Rules:

- **Night preservation:** below 10 lux ambient, `AmbientLuxDimmerEngine` uses its 40-nit floor, walking-safe mode (level 0–2) and an amber palette to protect dark adaptation and blue OLED life.
- **No white slabs:** long-form reading uses glyph-only transparency; the 32 PPD text is emitted inside the comfort cone.
- **Announcement ducking:** cabin crew announcements (if the airline app exposes them) duck media to 25% and show a non-blocking caption rim; no recording.
- **Airplane mode:** when the user enables Airplane Mode, Wi-Fi/BT/cellular radios are off; boarding pass, schedule, sleep pacer, downloaded media, local timers and stabilizer continue fully offline. GNSS is only re-enabled by the user when local regulations and airline policy allow.

#### 34.84 Wh endurance planning

The Compute Puck pack is **4,455 mAh / 34.84 Wh** at nominal (2S Li-ion, ~7.82 V nominal). The planner reserves depth-of-discharge headroom and a landing reserve:

```text
Usable energy         = 34.84 Wh * 0.90 DoD            = 31.36 Wh
Landing reserve       = 3.00 Wh (also triggers warning at 20% and 10% pack SOC)
Flight-usable budget  = 31.36 - 3.00                    = 28.36 Wh

t_total  = 31.36 Wh / P_avg          (hours, on battery)
t_flight = 28.36 Wh / P_avg          (hours, before landing reserve)

Power drawn from USB-C PD (charging):
E_batt = integral(P_pd * eta_charger dt), eta_charger ≈ 0.90–0.93
```

Scenario budgets (system draw including tethered glasses, measured-class targets):

| Scenario | Typical draw `P_avg` | Runtime on 31.36 Wh | Flight budget 28.36 Wh | Planner advice |
| :--- | ---: | ---: | ---: | :--- |
| Sleep / audio-only, 72 Hz, screen mostly off | 4.4 W | 7.13 h | 6.45 h | Longest endurance; disable Wi-Fi downloads |
| Flight reading, 72 Hz, offline, auto dim | 5.2 W | 6.03 h | 5.45 h | Default long-haul mode |
| Boarding / ground standby, 90 Hz, 2 apps | 6.2 W | 5.06 h | 4.57 h | Charge during layover |
| In-flight cinema, 90 Hz, dim 5, Bose | 7.2 W | 4.36 h | 3.94 h | One feature film + shorts per 8 Wh |
| Balanced work, 90 Hz, Wi-Fi 6E, 5 apps | 9.0 W | 3.48 h | 3.15 h | Recommend seat power for >3 h work |
| Travel gaming / NPU-heavy, 120 Hz | 15.5 W | 2.02 h | 1.83 h | Short sessions only; usually DP-In/seat power |
| Recharge from 57W PD | — | 0→80% ideal ≈ 32 min (with CV taper ~42–48 min) | — | 0→100% ideal ≈ 40 min (with taper ~70–85 min) |

Long-haul example: a 14-hour flight at 5.2 W needs about 72.8 Wh. Starting full leaves 28.36 Wh of flight budget (≈5.5 h), so the planner tells the user to plan for **seat 57W PD** or a carry-on USB-C PD power bank sized above `(72.8 − 31.36) ≈ 41.4 Wh` plus reserve — clearly labelled "assuming airline allows power banks; check carrier rules".

The planner reacts to actual power draw from `ComputePuckPowerGovernor`: if a 15-hour itinerary drifts below landing reserve, it suggests stepping 120→90→72 Hz, pausing Wi-Fi streaming, disconnecting the LED/display-heavy apps, or charging at the next gate. It warns at **20%**, **10%** and **5%**, and when remaining energy drops below 3.00 Wh the HUD displays a persistent "Landing reserve — charge now" chip.

#### 34.84 Wh charge planning

At **57W USB-C PD**, the pack accepts up to about **1.5C** (4,455 mAh pack → ~6.8 A at 8.4 V). Charging is current-limited in constant-current (CC) phase and voltage-limited in constant-voltage (CV) phase; details and taper equations are in §2.1. A 30-minute gate stop at 57W recovers roughly 50% SOC (ideal CC + partial CV), enough for ~3–5 hours of travel use. The planner shows a simple rules-of-thumb bar: **20 min ≈ 30%**, **30 min ≈ 50%**, **45 min ≈ 75–80%**, **70–85 min ≈ 100%**.

#### Jet-lag sleep pacer

The sleep pacer is a **local, schedule-only circadian planner** — not a medical device or treatment. Inputs: origin/destination time zones, departure/arrival times, optional usual sleep/wake window, optional chronotype; all health/sleep data stays on-device.

```text
Phase target:      advance (east) or delay (west) the body clock to destination local time.
Eastward travel:   advance ≤ 0.5–1.0 h/day; pre-shift sleep/wake 30–60 min earlier for 2–3 days.
Westward travel:   delay  ≤ 1.0–1.5 h/day; pre-shift sleep/wake 30–60 min later for 2–3 days.
Cabin light policy: dim to level 0, 72 Hz, notifications off during the destination-night sleep block.
Wake cue:          30 min before landing (or 60 min for a long sleep block) with gentle ramp + audio.
Daylight cue:      outdoor daylight (≈10,000+ lux) is the primary circadian signal.
                   Aura's 1050-nit display is far weaker than daylight; the pacer prompts real light exposure,
                   never claims display light therapy.
```

| Direction | Daily shift | Seek bright light | Avoid bright light | Pre-flight adjustment | Nap guidance |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **East** (e.g., +5 h) | 0.5–1.0 h/day advance | Local morning outdoors, 30–60 min | Late afternoon/evening | Sleep/wake 30–60 min earlier for 2–3 days | Optional 20–30 min early afternoon |
| **West** (e.g., −5 h) | 1.0–1.5 h/day delay | Late afternoon/evening outdoors | Early morning | Sleep/wake 30–60 min later for 2–3 days | Optional 20–30 min late afternoon |
| **Same zone** | keep local rhythm | Morning light | Late-night screens | Normal | Keep schedule; prioritize sleep opportunity |

Cabin workflow: the pacer shows a destination-time clock in the comfort cone, suggests a sleep block matched to destination night, dims the lens to level 0 with 72 Hz while the glasses are worn, and pauses notifications except pre-set alarms. Caffeine cutoff is suggested 6–8 h before the target sleep window; hydration prompts are low-volume and visual. If the user has a sleep disorder, shift-work schedule or medical condition, the UI links to "consult a clinician" rather than issuing clinical advice.

---

## 2. Compute Puck Power, Thermal Governor & Wear-State Guard

### 2.1 `ComputePuckPowerGovernor`

`ComputePuckPowerGovernor` keeps the 34.84 Wh pack, 57W USB-C PD charging, the 48 TOPS Reality Elite SoC and the fan inside thermal and battery-safety limits while protecting the experience (120 Hz gaming, 90 Hz default, 72 Hz power saving).

```mermaid
flowchart LR
    PD["USB-C PD controller<br/>PDO negotiation <= 60W PDO"] --> CHG["Charge controller<br/>CC -> CV -> terminate"]
    CHG --> PACK["2S Li-ion pack<br/>4,455 mAh / 34.84 Wh"]
    PACK --> RAIL["System rails<br/>SoC + NPU + UFS + radio"]
    RAIL --> LOAD["Display / X1S / Bose / BT / Wi-Fi 6E"]

    TEMP["Thermal sensors<br/>skin, battery, SoC/PMIC, charger"] --> GOV["Thermal governor<br/>4 Hz predictive loop"]
    GAUGE["Fuel gauge<br/>coulomb count + OCV"] --> GOV
    GOV -->|"Hz cap 120 -> 90 -> 72"| DISP["Refresh + render governor"]
    GOV -->|"W cap"| CHG
    GOV -->|"brightness cap"| DISP
    GOV -->|"fan PWM"| FAN["Active cooling fan"]
    GOV -->|"charge pause"| CHG
    GAUGE --> USER["Endurance UI + travel planner"]
```

#### Battery and PD negotiation model

The pack is 2S Li-ion (two series cells): nominal ~7.82 V, charge ceiling **8.4 V** (4.2 V/cell), capacity **4,455 mAh / 34.84 Wh**.

| USB-C PD input | Advertised PDO | Puck policy |
| :--- | :--- | :--- |
| 20 V / 3 A (60 W) | 60 W | Negotiate/fold back to **57W max** battery+system input |
| 15 V / 3 A (45 W) | 45 W | Cap charging at 45 W; system can run and charge |
| 9 V / 3 A (27 W) | 27 W | Slow charge; prefer lower load profile |
| 5 V / 3 A (15 W) | 15 W | Maintain/slow charge; gaming reduces charge to zero first |
| No PD / data-only | — | Battery only; no input boost |

**Power path priority:** system demand → minimum safe battery charge → fast charge. If a USB-C DP-In source shares the connector budget, display power and X1S take priority and battery charge current is reduced. PD partner identity is not trusted for anything beyond voltage/current capability.

#### CC/CV 57W taper

```text
V_pack = 2 * V_cell        V_cell ∈ [2.5 V .. 4.2 V] (charge enable above 0 °C)
I_pack_max = 1.5C * 4.455 Ah = 6.68 A   (≈ 6.8 A)
I_cc = min( I_pd_limit,  6.8 A,  P_charge_max / V_pack )

Phase 1 — precharge:  V_cell < 3.0 V, I ≈ 0.15C–0.3C until safe
Phase 2 — CC:         I = I_cc (current-limited ≈ 1.5C, reaching ~57W near 8.4 V)
Phase 3 — CV:         hold V_pack = 8.4 V (4.2 V/cell);
                      I(t) ≈ I_term + (I_cc - I_term) * exp(-(t - t_cv) / tau), tau ≈ 15–25 min
Phase 4 — terminate:  I <= 0.05C (~0.22 A) or 30 min CV timer; top-off disabled unless SOC < 98%
```

Because the pack is current-limited to about 1.5C, the charger reaches the full **57W** only near the top of CC (around 8.4 V); at low pack voltage the same current draws ~40–45 W. This is intentional: it keeps heat and cell stress down and is why "0→80%" takes roughly 42–48 minutes including CV taper rather than a naive `34.84 Wh / 57 W` calculation.

Charge thermal guards:

| Condition | Charging behavior |
| :--- | :--- |
| Battery < 0 °C | **Charging disabled**; discharge allowed; charger faults flagged |
| 0–10 °C | 0.2–0.3C only; user-visible "Cold battery — slow charge" |
| 10–45 °C | Normal CC/CV; thermal governor can lower cap |
| Battery ≥ 45 °C | Fast charge paused until ≤ 41 °C; hysteresis 4 °C |
| Charge limit 80% enabled (travel/battery care) | CV stops at 80% SOC; "Charge to 100%" one-shot override resets |
| Thermal Level S2/S3 | Charge capped 20W / paused (see below) |

`Battery Care` (80% limit) is on by default for daily use and can be toggled in the power card; the travel planner temporarily switches to 100% only when the user schedules a flight and confirms. Fuel gauge uses coulomb counting corrected by open-circuit voltage during rest; full-cycle recalibration is suggested every ~30 cycles. Reported SOC accuracy target ±3%.

#### 120 → 90 → 72 Hz thermal hysteresis

Thermal control runs at 4 Hz on skin temperature (Puck surface), battery temperature, SoC/PMIC and charger sensors. A 10 s slope predictor `T_pred = T + tau * dT/dt` with `tau = 8 s` lets the governor step down **before** a hard limit. Step-up requires the state to stay cool for a dwell time, giving **3 °C hysteresis** and preventing refresh oscillation:

| State | Enter condition | Refresh cap | Charge cap | Brightness cap | Fan PWM | Other |
| :--- | :--- | :---: | :---: | :---: | :---: | :--- |
| **S0 Nominal** | skin < 40.0 °C **and** SoC < 46 °C | **120 Hz** allowed (90 Hz default; 120 only when requested by Hyper Gaming/DP-In or Pass-Through Charging) | 57W | 100% | 0–25% | Full NPU |
| **S1 Warm** | skin ≥ 40.0 °C **or** SoC ≥ 46 °C **or** predicted | **90 Hz** | ≤ 40W | ≤ 85% | 35–55% | NPU burst budget trim |
| **S2 Hot** | skin ≥ 44.0 °C **or** SoC ≥ 54 °C | **72 Hz** | ≤ 20W | ≤ 70% | 70–85% | Pause 4K/120 DP-In transcode if needed |
| **S3 Critical** | skin ≥ 47.5 °C **or** SoC ≥ 61 °C | **72 Hz** | **Paused** | ≤ 50% | 100% | Notify user; checkpoint every 30 s; emergency shutdown if temperature keeps rising after checkpoint |

Step-up rules (anti-oscillation, **3–3.5 °C skin hysteresis**; SoC exit thresholds are also lower than entry):

- S1 → S0: skin ≤ **37.0 °C** and SoC ≤ **42 °C** for **180 s**.
- S2 → S1: skin ≤ **40.5 °C** and SoC ≤ **50 °C** for **180 s**.
- S3 → S2: skin ≤ **44.0 °C** and SoC ≤ **57 °C** for **300 s**; user confirmation to resume charging.
- 120 Hz is re-enabled only after **300 s continuous in S0** and no thermal event in the last 5 minutes.
- Manual override: user can force 90 Hz or 72 Hz at any time; **cannot** force 120 Hz or charge rates above the thermal cap.

Refresh selection policy when below the thermal cap:

| Condition | Refresh | Rationale |
| :--- | :---: | :--- |
| Hyper Gaming, DP-In 120 Hz source, user-selected 120 | 120 Hz | 8.33 ms budget; only with active cooling and S0 |
| Command Center, Travel HUD, recipe, smarthome | 90 Hz | Default smoothness; 11.11 ms budget |
| Focus Pod reading, sleep pacer, ambient-only, battery saver | 72 Hz | 13.89 ms budget; exact 3 × 24 fps cadence; lower panel power |
| Glasses off-head | Panels off | `AuraWearStateManager` powers down measurement rails |

Thermal UX: the lens shows a small amber thermometer pill only on the first step-down ("Warm — switching to 90 Hz"); subsequent silent steps are reflected in the battery/thermal detail card. Voice can ask "Why is it 72 Hz?" and the governor answers with the active state and temperature.

#### Watt-hour budgeting API

```text
remainingWh()        = coulombCountedWh * healthFactor(cycleCount, temperature)
runtimeEstimate(P)   = max(0, (remainingWh - reserveWh)) / max(P, 0.5 W)
chargeTimeTo(target) = integrate over SOC: dE / (P_in(SOC, temp) * eta)
stepDownFor(itinerary) → { hzCap, brightnessCap, appSuspends } when predicted SOC at arrival < 10%
```

The travel planner subscribes to `runtimeEstimate()` per phase; `SpatialFitnessHud` and `FlightCompanionHud` show remaining time at the current draw. When the user streams over Wi-Fi 6E, the planner attributes radio power separately so toggling offline downloads gives visible savings (typically 0.6–1.4 W).

### 2.2 `AuraWearStateManager`

`AuraWearStateManager` fuses wear cues to turn displays off when the glasses are not being worn, guard OLED health, recover cleanly from tether detach, and support Find-My.

```mermaid
stateDiagram-v2
    [*] --> WORN_ACTIVE
    WORN_ACTIVE --> WORN_AUDIO_ONLY: off-head 2 s with media audio
    WORN_ACTIVE --> OFF_HEAD_SUSPEND: off-head 2 s
    WORN_AUDIO_ONLY --> OFF_HEAD_SUSPEND: audio ends / 5 min
    WORN_AUDIO_ONLY --> WORN_ACTIVE: put on glasses
    OFF_HEAD_SUSPEND --> WORN_ACTIVE: wear cue / Puck tap / audio alarm
    WORN_ACTIVE --> TETHER_DETACHED: glasses cable unplug / link loss
    OFF_HEAD_SUSPEND --> TETHER_DETACHED: glasses unplug
    TETHER_DETACHED --> WORN_ACTIVE: reconnect + valid checkpoint + unlock
    OFF_HEAD_SUSPEND --> DOCKED_CHARGING: PD attach + off-head
    DOCKED_CHARGING --> WORN_ACTIVE: wear + PD detach / unlock
    WORN_ACTIVE --> LOCKED: idle auto-lock timeout (60 s default) / manual lock
    LOCKED --> WORN_ACTIVE: fingerprint / PIN unlock
```

#### Wear detection and glasses-off standby

Wear cues are fused on-device:

- **Proximity / wear sensor** on the glasses temple or bridge (primary).
- **IMU stillness + orientation** (secondary): glasses folded or resting produce a steady gravity vector with no micro-motion.
- **Tether / power state** and active display use as tertiary hints.
- **Never** use the RGB AI camera to detect faces or wear state. Gaze is not required to wake; a deliberate wear cue is always needed.

Debounce is 1.5–2.0 s so taking glasses off briefly to rub an eye does not kill a call. Actions escalate with time off-head:

| Time off-head | Action | Power/privacy effect |
| :--- | :--- | :--- |
| 0–2 s | Nothing (debounce) | Avoid flicker |
| 2 s | Displays off, X1S standby, stop 6DoF hand tracking | Panel rail off; audio-only apps may continue in `WORN_AUDIO_ONLY` |
| 10 s | Pause video, GPU render suspend, fan ramp down, save layout checkpoint | Releases UFS reads; all camera rails off |
| 60 s (default) | **Vault auto-lock** at the profile idle timeout, notifications visual-only | Zeroize DEKs from RAM; re-auth with fingerprint/PIN to resume secrets |
| 5 min | Deep-sleep lock, Wi-Fi coalescing, stop background downloads, pause indexing | Keeps BLE notice/beacon alive; standby target < 0.8 W system |
| Docked + charging | Burn-in compensation pass, backup eligibility (explicit), thermal soak check | Never runs camera or mic; display off |

Waking requires a wear cue plus explicit input when locked. First usable frame target is **≤ 400 ms** from pickup; X1S motion-to-photon stays **3 ms**. Because the panels are off while not worn, OLED stress and eyes don't see unnecessary chrome.

#### OLED sub-pixel drift & burn-in guard

The dual 1920 × 1200 Micro-OLED panels are additive: `#000000` pixels emit nothing and age negligibly, while persistent white HUD elements (clock, battery, nav ticks, departure countdown, recipe step title) are the risk. The guard tracks a **per-eye age map** separated into R/G/B sub-pixels:

```text
Per-subpixel cumulative stress (updated at ≤ 2 Hz, charged to panel-on time only):
  S_c(x, y, t) = integral_0^t ( L_c(x, y, u) / L_max )^p du        p ≈ 2.0, c ∈ {R, G, B}

Age model:
  delta_L_c / L0_c = -k_c * S_c(x, y, t)        (k_B > k_G > k_R; blue sub-pixels age fastest)

Compensation:
  gain_c(x, y) = clamp( 1 / (1 - k_c * S_c(x,y)), 1.0, 1.15 )
  L_out_c(x, y) = L_cmd_c(x, y) * gain_c(x, y) * ABL(frame)

Guardrails:
  - if required gain > 1.15 anywhere → trigger UI reflow instead of overdriving
  - if full-frame luminance > ABL limit → global brightness cap (protects peak 1050-nit HUD areas)
  - static chrome (clock/battery/status) auto-dim after 30–60 s and enters pixel-shift orbit
```

Concrete mitigations:

1. **Black-transparent design:** every panel body is `#000000`; only glyphs and 1.5 dp rims emit. No full-white pages or opaque tiles.
2. **Pixel-shift orbit:** persistent static chrome moves on a slow ±2 px Lissajous path (≈ 0.06° at 32 PPD), stepping every 60 s so 32 PPD text stays crisp. Active input focus never moves; only static chrome orbits inside the safe cone.
3. **Per-eye, per-subpixel compensation:** LUTs in display gamma blend R/G/B gains independently per eye; factory ΔE < 3 calibration is the baseline, and profile data is encrypted with the owner vault.
4. **Static-element discipline:** HUD clock and battery hide after idle; flight, fitness and transit HUDs pulse or reflow digits; recipe captions never park a single word in the same place.
5. **Palette scheduling:** night/cinema/low-power modes favor amber/crimson glyphs (lower blue stress). A full-field white flash is forbidden; ambient dimmer caps night brightness so pixels spend most time at low luminance.
6. **Docked maintenance:** when docked and off-head, a low-duty compensation slide can run to refresh the model without bothering the user; it is opt-in if it requires display-on time. The model never assumes an optical feedback sensor that the hardware does not have.
7. **Guest isolation:** Guest Demo never writes to the owner's age map, compensation LUT or calibration profile.

If a user reports a faint ghost of a static element, the guard raises its compensation gain, shifts static chrome to a new orbit seed and suggests a 10-minute full-screen dim "panel rest" during a charging break.

#### Tether detach checkpoint recovery

The glasses are tethered to the Compute Puck over USB-C. A quick tug, pocket snag or seat-back catch must not corrupt sessions or leave secrets on screen. `AuraWearStateManager` uses a **two-slot A/B checkpoint journal**:

```text
Checkpoint slot format (per profile; encrypted with profile DEK; header authenticated):
  magic "AURA-CKP1" | schemaVer | generation(u64) | createdAt | payloadLen
  | CRC32C | AES-256-GCM ciphertext of:
      window graph + layout mode + curvature + anchor frames
      open app restore tokens (non-secret handles)
      media position / document cursor / scroll offsets
      encrypted unsaved drafts (only if persistence is allowed by the app)
      timer + navigation + flight card references
  A/B slots alternate; each commit = write inactive slot → fsync → monotonic pointer swap.
```

Detach sequence:

1. **Detect** link loss or VBUS drop within ~20 ms (target < 50 ms). Freeze input and present the last frame for one frame if display power remains.
2. **Freeze** audio/media and persistence writers; stop camera/mic immediately.
3. **Commit** an A/B checkpoint within **250 ms**. If power fails mid-write, the previous slot remains valid; CRC32C + GCM reject torn writes.
4. **Resume window:** the session checkpoint stays restorable for **15 min** by default. Reconnect within the window restores the session if the vault is still unlocked; if the idle auto-lock timeout elapsed or the user switched profiles, fingerprint re-auth is required before restoring. A longer disconnect settles in `DOFFED_STANDBY` with the checkpoint retained until expiry.
5. **Reconnect / reboot recovery:** choose the valid slot with the highest generation, verify GCM and CRC, restore window geometry and focus, relaunch dead apps, resume media position. Replay only idempotent state; never auto-replay destructive commands (lock/unlock, send-message, delete, purchase, backup restore).
6. **Restore target:** ≤ 1.5 s to restored workspace after unlock; UI shows a brief cyan "Resumed" rim rather than a full-screen toast.

#### Find-My chime

Find-My helps locate the glasses or puck around the seat, couch or hotel room without cloud location tracking:

- **Triggers:** authenticated paired companion phone app, paired Wear OS tile, or an on-device voice action once unlocked. Works over BLE when nearby; Wi-Fi LAN can relay when in range.
- **Output:** a rising three-tone chime plays through the **Bose open-ear speakers**, capped at **≤ 75 dBA at 0.5 m**, 3 bursts then 10 s pause, 2 minutes max, rate-limited to 2 triggers per minute. If the glasses are off-head/locked, only the audio rail wakes; no display, camera or mic.
- **Proximity guidance:** the companion app shows a coarse "near / medium / far" meter from rotating BLE RSSI (never a stored breadcrumb map) and a last-seen timestamp; the watch can provide haptic ticks as the phone gets closer.
- **Anti-abuse:** randomized rotating BLE addresses, pairing required, no unauthenticated chime, no cloud "find all devices" service, automatic stop after 2 min or when picked up/reconnected. Audit event stored locally for 7 days.
- **Battery guard:** chime is refused if available energy is below the landing/travel reserve, or while thermal state S3 is active (except one burst at reduced volume).

---

## 3. Optical Calibration & Auto Ambient Lux Dimmer

### 3.1 `OpticalCalibrationWizard`

`OpticalCalibrationWizard` personalizes the additive optics to the wearer's eyes and any prescription inserts. It runs once per user profile, after a hardware service event, and whenever the user changes inserts.

```mermaid
flowchart TD
    START["Start calibration<br/>profile + hardware snapshot"] --> IPD["IPD Vernier test<br/>52–78 mm range"]
    IPD --> VERGE["Vergence comfort check<br/>virtual 0.5 m / 2 m / infinity targets"]
    VERGE --> ALIGN["Per-eye center + roll alignment<br/>monocular horizontal/vertical bars"]
    ALIGN --> INSERT{"Prescription insert?"}
    INSERT -- "No" --> CONE["Comfort cone = 54° × 34°<br/>default safe padding"]
    INSERT -- "Yes" --> RELIEF["Insert profile + eye-relief check<br/>edge-clipping scan at 0/±15/±25°"]
    RELIEF --> PAD["Compute safe HUD cone<br/>apply angular padding"]
    CONE --> STORE["Encrypted calibration profile<br/>IPD, centers, roll, cone, lux offset"]
    PAD --> STORE
    STORE --> VERIFY["5-minute verification HUD<br/>confirm comfort + legibility"]
    VERIFY --> DONE["Calibration active"]
```

#### IPD Vernier calibration (52–78 mm)

Hardware-supported IPD range is **52–78 mm**. The wizard renders a vertical Vernier line pair through each eye with continuous sub-pixel offset; the user moves the slider (or pinches/tilts the puck) until the lines merge at the chosen virtual distance. The mapping from pixel offset to millimetres uses the per-unit optical model and calibrated angular scale (`≈ 32.3 px/deg`), not a generic constant:

```text
Vergence demand for interpupillary distance IPD at fixation distance D:
  theta_conv(D) = 2 * atan( IPD / (2*D) )  ≈  IPD / D  radians (for D >> IPD)

IPD error sensitivity:
  delta_theta ≈ delta_IPD / D
  At D = 2 m, delta_IPD = 1 mm  →  delta_theta = 0.5 mrad = 0.0286°  ≈ 0.92 px at 32.3 PPD
  At D = 0.5 m, delta_IPD = 1 mm →  delta_theta = 2.0 mrad = 0.1146° ≈ 3.70 px
  Target calibration repeatability: ±0.5 mm (median of 3 trials)

Vernier rendering: anti-aliased sub-pixel line placement allows half-pixel steps, so a 2 m virtual
target resolves < 1 mm of IPD change; a near 0.5 m convergence check catches residual mismatch.
```

Rules:

- **Range validation:** the slider clamps to **52–78 mm**. If the user reports no comfortable setting, show the "outside calibrated range" screen and suggest an optical professional; never extrapolate beyond hardware range.
- **Three trials:** the median of three alignments is saved; trials differing by > 2 mm trigger a repeat with a different line pattern.
- **Vergence check:** the user views a near target (0.5 m), a mid target (2 m) and infinity; if near fusion feels strained after 20 s, the wizard subtracts up to 1.5 mm of convergence bias within range and asks the user to re-check.
- **Per-eye center + roll:** separate monocular cross/bar alignment sets each eye's principal point and any head-roll offset; the result is saved per profile and per headset (a repaired or replaced unit gets a new calibration ID).
- **Horizon confirmation:** at the end, the virtual horizon line must appear level against a real horizontal reference; this seeds `TravelHorizonStabilizer`'s roll reference.
- **Accessibility:** Vernier patterns use shape + luminance contrast (not red/green alone), have voice guidance and a 0.5° high-contrast mode for low vision.
- **Guest mode cannot overwrite owner calibration**; guest calibration is ephemeral and wiped on exit.

#### Prescription inserts and eye-relief-safe HUD padding

Prescription inserts sit between the prism and the eye, adding thickness/vertex distance and usually reducing eye relief and effective eye-box. Rather than assuming a fixed FOV loss, the wizard measures it with edge targets:

1. Enter insert metadata: sphere, cylinder, axis, prism (if any), insert thickness class or model (optional), and which eye(s). The data is stored encrypted in the user's health-adjacent profile; it is never uploaded.
2. Render high-contrast corner/edge markers at **0°, ±15°, ±25°** yaw and **0°, ±12°** pitch per eye. User confirms each marker is visible and single (no ghosting/clipping).
3. Compute the measured clipped angular margin per side `m_h, m_v` and add a **6° / 4° safety buffer** so chrome is never placed on the lens edge.
4. Shrink the **safe HUD cone** (all critical chrome, focus rings and text) accordingly; peripheral context may still extend into the base cone but never into the clipped zone.

| Insert / eye-relief case | Nominal clip margin | Safe HUD cone (W × H) | Padding rule |
| :--- | :---: | :---: | :--- |
| **No insert** | 0° | **54° × 34°** | Default 6° horizontal / 4° vertical edge avoidance |
| **Thin insert ≤ 1.5 mm** | 1.5° H / 1.0° V | **51° × 32°** | Critical chrome inset 3° from new boundary |
| **Medium insert 1.5–3 mm** | 3.0° H / 2.0° V | **48° × 30°** | Reduce multi-window arc; keep focus ring ≥ 58 px |
| **Thick / high prescription > 3 mm** | 5.0° H / 3.5° V | **44° × 27°** | Single-window focus layout recommended; test near text |
| **Measured clipping > 8° at any edge** | — | **Fail wizard** | Show fitting warning; suggest thinner insert/optician; do not ship clipped UI |

Additional insert rules:

- **Color/brightness:** tinted or photochromic inserts reduce displayed luminance; the wizard offers a bounded gain boost (≤ +15%) and re-checks white-point balance, never exceeding **1050 nits** peak or factory ΔE guardrails.
- **Double image / ghosting:** if any target shows ghosting, stop and flag "prism/insert alignment issue"; do not compensate with blur.
- **Layout engine integration:** `arrange_workspace` and all Wave 9 HUDs read `safeCone` and `edgePadding` from the profile; smart home, recipe and flight cards reflow rather than clipping controls.
- **Re-check prompt:** after a drop or lens service event, accelerometer shock detection triggers a "Verify fit" notification within 24 h.

Saved calibration record (encrypted per profile): IPD mm, per-eye center/roll, near convergence bias, measured clip margins, safe cone, insert prescription reference, ambient lux calibration offset, test distance, timestamp, hardware serial binding. Export to `AuraProfileBackupEngine` is permitted because it is non-secret comfort data; the user can opt out.

### 3.2 `AmbientLuxDimmerEngine`

`AmbientLuxDimmerEngine` drives **both** the 5-level electrochromic tint and Micro-OLED brightness from the ambient light sensor, keeping legibility and comfort from a dark cabin (0.1 lux) to direct sun or snow (100,000 lux). It never uses the RGB AI camera to estimate lighting; only the ALS and on-device schedule/weather math are inputs.

```mermaid
stateDiagram-v2
    [*] --> LEVEL
    LEVEL --> LEVEL: E inside ±25% window (hold)
    LEVEL --> STEP_PENDING: E crosses U = entry*1.25 or D = boundary*0.75
    STEP_PENDING --> LEVEL: E returns inside window (cancel)
    STEP_PENDING --> NEXT_LEVEL: stable for 1.2 s dwell (commit ±1)
    NEXT_LEVEL --> LEVEL: clamp to mode min..max
```

#### Log-lux normalization & mode curves (0.1–100,000 lux)

The engine supports three usage profiles over the same six-decade perceptual domain; each trades scene visibility against immersion or reading contrast:

| Mode | Electrochromic range | OLED range | Log-fraction thresholds | Intent |
| :--- | :---: | :---: | :--- | :--- |
| `AR_WALKING_SAFE` | **0–2** | **40–1050 nits** | 0.30, 0.60 → **6.3 lx, 398 lx** | Walking/transit: never dims scene past level 2; HUD stays legible in midday sun with peak nits |
| `WORK_CONTRAST` | **1–4** | **180–750 nits** | 0.25, 0.50, 0.75 → **3.2 lx, 100 lx, 3,162 lx** | Reading/work: tuned for ≥ **10:1** contrast on 32 PPD text |
| `CINEMA_IMMERSION` | **2–5** | **40–550 nits** | absolute 0.5, 2, 5 lx | Cinema/blackout bias in lit rooms, gently lower nits in dark bedrooms |

```text
E_clamped = clamp(E_lux, 0.1, 100000)
x = ln(E_clamped / 0.1) / ln(1e6) = (log10(E_clamped) + 1) / 6     // 0..1 over six decades
luxAtLogFraction(f) = 0.1 * (1e6)^f
   At x = 0.5 (100 lx);  x = 0.833 (10,000 lx);  x = 1.0 (100,000 lx)

OLED brightness target (exponential in log-lux, clamped 40..1050 nits):
   L(E) = mode.minNits * (mode.maxNits / mode.minNits)^x
   AR_WALKING_SAFE:   40  * 26.25^x   nits     (40 nits at 0.1 lx → 1050 nits at 100,000 lx)
   WORK_CONTRAST:    180  * 4.1667^x  nits     (180 → 750 nits)
   CINEMA_IMMERSION:  40  * 13.75^x   nits     (40 → 550 nits)
```

#### ±25% Schmitt hysteresis & dwell

Every level boundary is a two-threshold Schmitt gate with a **±25%** linear lux margin. Stepping up requires the lux to exceed `threshold × 1.25`; stepping down requires the lux to fall below `threshold × 0.75`; the round-trip gap is `threshold × 0.50` in linear lux (≈ 0.097 decade above plus 0.125 decade below in log space). A **1.2 s continuous dwell** is also required before committing a step, so a passing cloud, head shadow or ceiling light cannot ripple the lens.

| Boundary | Mode | Threshold | Enter higher level | Return to lower level |
| :--- | :--- | ---: | ---: | ---: |
| 0 ↔ 1 | AR walking | 6.31 lx | 7.9 lx | 4.7 lx |
| 1 ↔ 2 | AR walking | 398 lx | 498 lx | 299 lx |
| 1 ↔ 2 | Work | 3.16 lx | 4.0 lx | 2.4 lx |
| 2 ↔ 3 | Work | 100 lx | 125 lx | 75 lx |
| 3 ↔ 4 | Work | 3,162 lx | 3,953 lx | 2,372 lx |
| 2 ↔ 3 | Cinema | 0.5 lx | 0.63 lx | 0.38 lx |
| 3 ↔ 4 | Cinema | 2 lx | 2.5 lx | 1.5 lx |
| 4 ↔ 5 | Cinema | 5 lx | 6.25 lx | 3.75 lx |

Electrochromic transmission used by the contrast model: level 0 = 1.00, 1 = 0.62, 2 = 0.36, 3 = 0.18, 4 = 0.08, 5 = 0.03 of transmitted ambient light.

```text
Contrast estimate (nits vs reflected ambient through the tinted optic):
  reflected(E, level) = E * 0.005 * transmission[level]      cd/m²  (visor reflectance ≈ 0.5%)
  C(E, level, nits)   = nits / (reflected + 0.02)            (0.02 nit OLED black floor)
  Acceptance guard: WORK_CONTRAST must keep C ≥ 10.0 (reading text legible at 32 PPD).
```

#### Pupil-matched ramp and additive contrast

The pupil adapts across roughly a 10× area range over six decades of ambient light. The engine models pupil area to frame comfort and contrast — and why brightness must track log lux, not linear lux:

```text
d_pupil(E) = clamp( 2.0 + 6.0 / (1 + (E / 200)^0.4), 2.0, 8.0 ) mm
A_pupil(E) = pi * d_pupil^2 / 4                                  mm²
  At 0.1 lx:  d ≈ 7.7 mm,  A ≈ 46.9 mm²
  At 100 lx:  d ≈ 5.4 mm,  A ≈ 23.0 mm²
  At 100,000 lx: d ≈ 2.5 mm, A ≈ 4.8 mm²

Display retinal illuminance: T_disp = L_panel * A_pupil   (trolands)
Additive total pixel luminance: L_total = L_world + L_emit,  L_world = E * rho / pi
Additive contrast:             C = L_total / L_world = 1 + L_emit / L_world

Pupil-matched temporal ramp (exponential, asymmetric):
  brighten: tau = 250 ms   (fast recovery when stepping into brighter light)
  dim:      tau = 1,500 ms (slow, comfortable adaptation; never a sudden flash-dim)
  level steps: 1.2 s dwell + ±25% hysteresis; brightening and dimming are rate-limited
```

Consequences:

- **Dark room:** the 40-nit floor and amber night palette keep `T_disp` low, avoiding glare and preserving dark adaptation; 0.1-lux input never requests 1050 nits.
- **Bright daylight:** real white surfaces have huge `L_world`; 1050 nits cannot always beat sunlight additively, so the engine raises tint (per mode, up to level 4 or 5 where the mode permits) to cut transmitted `L_world`, and `SpatialWeatherTransitHud` warns the user to face away from the sun or find shade.
- **Walking safety:** `AR_WALKING_SAFE` caps the lens at level **2** so obstacles remain visible; the glare advisor caps walking-time advice at level 3. Full level 4–5 tint is reserved for stationary/cinema/reading contexts.
- **Smoothness:** fast-on/slow-off brightness ramps with 1.2 s level dwell prevent visible flashes and pupillary ping-pong through doorways or tunnels.
- **Auto/manual contract:** voice or radial-wheel manual dimming (`set_electrochromic_dimming(level=N)` or `auto=false`) exits auto mode; a manual override is held until the user resumes auto or switches mode. Auto never fights the Flight Companion phase preset: phase selects the active `AmbientLuxMode`/default and user override wins.

Sensor requirements: ALS sample 10 Hz, range **0.1–100,000 lux**; NaN/negative values are sanitized to 0.1 lux, saturation clamps to 100,000 lux, and implausible jumps hold the last stable target and flag "sensor unavailable — manual hold". A small calibration offset from `OpticalCalibrationWizard` aligns the ALS with a reference light meter if desired. The engine runs entirely on-device; lighting data is never uploaded.

---

## 4. Biometric Multi-User Vault, Guest Demo & Privacy Shield

Wave 9 treats the Compute Puck as the trust root, the glasses as a private emissive display, and every companion as untrusted until paired.

### 4.1 `MultiUserBiometricVault`

`MultiUserBiometricVault` isolates multiple local profiles (owner plus family/household members) behind the Puck's **fingerprint power button**, hardware-backed keys and per-profile encryption.

```mermaid
flowchart TD
    WAKE["Power button press<br/>power-on or wake"] --> BP["Android BiometricPrompt<br/>CryptoObject bound to Keystore key"]
    BP -- "Match" --> UNWRAP["Unwrap profile DEK<br/>AES-256-GCM via auth-bound key"]
    BP -- "No match" --> LOCKOUT["Rate limit + lockout escalation<br/>TEE-backed persistent counter"]
    UNWRAP --> MOUNT["Mount encrypted profile<br/>SQLCipher/EncryptedFile + E2EE drafts"]
    MOUNT --> SESSION["Unlocked profile session<br/>DEK only in memory; zeroized on lock"]
    SESSION --> SWITCH{"Lock / switch / idle auto-lock?"}
    SWITCH -- "Yes" --> ZERO["Zeroize DEKs, wipe UI surfaces<br/>return to lock screen"]
    SWITCH -- "No" --> SESSION
```

#### Power-button semantics

| Gesture | Action |
| :--- | :--- |
| Short press (off) | Power on → immediate fingerprint capture prompt; profile unlock required for vault content |
| Short press (on) | Wake; fingerprint unlock from lock screen; media can resume after unlock |
| Long press | Power menu (restart / power off / lock) with explicit menu confirmation |
| Double press | Quick camera? **No** — camera never opens implicitly; disabled by default on lock screen |
| Fingerprint touch while locked | Platform biometric prompt for the active profile |

Biometric templates stay in the fingerprint sensor/secure element; Blood Aura never receives fingerprint images or templates. The app requests `BiometricPrompt` with a `CryptoObject` bound to a Keystore key so a mere UI "unlock" event cannot decrypt the vault. StrongBox is preferred when available; TEE-backed Android Keystore is the minimum requirement for vault mode. If the secure hardware is unavailable or tampered with, vault features fail closed (guest/demo remains available).

#### Encryption and profile isolation

- Each profile has its own random **DEK** (256-bit) wrapped by an auth-bound Keystore key. Files, databases, drafts, calibration and flight cards use encrypt-then-MAC (AES-256-GCM) with unique nonces; keys are never written to disk unwrapped.
- Profiles are logical partitions with separate app data, notification streams, calibration, smarthome state cache, fitness/health data, recipes and backups. No cross-profile reads; search, recents and clipboard are per-profile.
- Locking zeroizes DEKs in RAM and clears HUD surfaces; memory holding key material is overwritten before release. A lock happens on manual lock, profile switch, profile idle auto-lock timeout (**60 s** default; configurable), deep-sleep lock (**5 min** off-head), or device reboot.
- **Crypto-erase:** deleting a profile destroys its wrapped DEK; ciphertext becomes unrecoverable immediately.

#### Lockout escalation

Platform biometric lockout plus Blood Aura's TEE-backed attempt counter (persists across reboot, not reset by clock changes):

| Consecutive failures | Cooldown | Additional behavior |
| :---: | ---: | :--- |
| 1–4 | 0 s | Biometric retry; gentle "Try again" rim; no wipe |
| 5–9 | **30 s** | Short lockout (`LOCKOUT_COOLDOWN`); fallback device PIN (4–8 digits) / pattern / password allowed; counter persisted |
| 10+ | **5 min** | Long lockout; primary credential required; repeated failures re-arm the 5-minute cooldown |
| Tamper option | — | Optional user-enabled "wipe vault after repeated tamper" crypto-erases the profile; **off by default** |

After a successful primary-credential unlock, the counter resets to 0 and a local audit event records the lockout. Counters are monotonic and protected against rollback; toggling airplane mode or changing the clock cannot shorten cooldown. Failed attempts never expose profile names, notification counts or previews.

### 4.2 `AuraPrivacyShield`

`AuraPrivacyShield` is the policy and hardware-enforcement layer covering the RGB AI camera, microphones, display, speakers and data egress.

#### Threat model → control map

| Threat | Control | User-visible proof |
| :--- | :--- | :--- |
| App captures RGB without user awareness | Hardware privacy LED interlock + foreground consent + permission | Persistent red camera indicator + LED lit; no software disable |
| Mic records background conversation | Wake-word/local endpointer or explicit app session; off-head mic off; mute switch honored | Persistent mic glyph; recording audit event |
| Bystander reads personal content | Additive emission only toward wearer; lock screen masks PNR/messages | No rear-facing screen; masks on lock |
| Open-ear audio leaks in public | Public-transit Bose cap + visual-only sensitive notifications + private LE Audio recommended | Route icon, "Private audio recommended" chip |
| Companion/phone forged input | 6-digit PIN pairing + HMAC-SHA256 request signatures + LAN-only guard + device allow-list | Connected-device indicator; no relay outside LAN |
| Guest leaves data behind | Ephemeral sandbox + automatic zeroize wipe | Large `DEMO` rim; "Demo ended — wiped" receipt |
| Backup leaks secrets | AES-256-GCM + Ed25519 signature + schema allow-list + secret scanner | Export preview lists included/excluded categories |
| Malicious QR/deep link | Scheme allowlist, IDN/credential checks, preview confirmer | Full destination preview; no auto-open |

#### RGB AI camera hardware privacy LED enforcement

```mermaid
sequenceDiagram
    participant App
    participant Arbiter as AuraPrivacyShield
    participant HAL as Camera HAL / driver
    participant LED as Privacy LED + current sense
    participant Sensor as RGB AI camera

    App->>Arbiter: request camera (purpose, foreground, duration)
    Arbiter->>Arbiter: permission + user consent + profile policy
    Arbiter->>LED: assert LED enable
    Arbiter->>Sensor: power on rail
    LED-->>Arbiter: current-sense confirms LED lit
    alt LED verified within 50 ms
        Arbiter->>HAL: open stream; persistent HUD indicator ON
        HAL-->>App: frames (on-device only)
    else LED open / short / mismatch
        Arbiter->>Sensor: latch power off; kill stream
        Arbiter->>App: CameraUnavailable(privacy LED fault)
    end
    App->>Arbiter: release
    Arbiter->>Sensor: power off; drop frames
    Arbiter->>LED: deassert
```

Enforcement details:

1. **Single hardware interlock:** the privacy LED and camera sensor power rail share an enable path monitored by a current/voltage sense. The driver refuses to deliver frames unless the LED feedback confirms emission. A failed LED forces the camera rail off and latches it off until a signed service test; software cannot bypass.
2. **Visible + persistent indicator:** while the camera is open, a red `REC / CAM` pill stays in the comfort-cone rim and cannot be hidden by the app. Frame capture for QR decoding discards frames immediately after on-device decode.
3. **No silent background capture:** camera opens only for a foreground user-facing session with a declared purpose (capture, QR scan, spatial video call). Lock screen, Guest Demo, off-head standby and tether-detach immediately close the camera. No OEM/debug backdoor; production builds expose no test override.
4. **Local inference:** the RGB AI camera's on-device models run on the 48 TOPS Reality Elite NPU; frames leave the device only if the user explicitly uploads or sends them. Raw frames are never logged.
5. **SLAM/hand cameras are separate:** the two corner tracking cameras are low-level tracking sensors isolated from app APIs and network; they do not provide a stored photographic stream. When off-head or in standby, their rails are off.
6. **Microphone:** 4-mic array is gated by mute/wake-word/active voice session rules; wake-word audio is processed on-device, discarded unless the user issues a command, and never stored as raw recordings by default.

#### Guest Demo Mode zero-leak sandbox

Guest Demo lets a friend or retail visitor experience Aura without touching owner data. It runs as an ephemeral profile with synthetic content and hard egress blocks.

| Surface | Owner profile | Guest Demo |
| :--- | :--- | :--- |
| Files / databases | Encrypted per-profile | Ephemeral tmpfs + per-boot key; deleted on wipe |
| Accounts / OAuth tokens | Available after unlock | **None mounted**; sign-in buttons disabled |
| Notifications | Live | Owner notifications suppressed; count hidden ("no new items") |
| Clipboard | Persistent (vaulted) | One-way sanitized; cleared on wipe; no host clipboard bridge |
| Network | Normal | Egress deny-by-default; local demo assets + mock responses only |
| Smart home | Read/write per permissions | **Mock devices only**; no LAN/BLE actuation |
| Camera / mic | Consent + LED | Disabled; voice demo uses pre-recorded canned commands only |
| Bluetooth / pairing | Paired devices | Pairing disabled; no Find-My, no watch bridge |
| Backup / export | Owner only | Blocked; guest data never enters `AuraProfileBackupEngine` |
| Spatially pinned room anchors | Real room map | Synthetic demo anchors only; never writes owner room map |

Lifecycle and auto-wipe triggers:

```mermaid
stateDiagram-v2
    [*] --> DEMO_ACTIVE: Owner starts Guest Demo (unlocked)
    DEMO_ACTIVE --> DEMO_IDLE: 5 min without input
    DEMO_IDLE --> DEMO_ACTIVE: touch / pinch / voice
    DEMO_ACTIVE --> WIPE: exit pressed / hard cap 60 min / owner returns / 15 min idle / 3 guest PIN failures / off-head 90 s / tether detach
    DEMO_IDLE --> WIPE: 10 min idle
    WIPE --> [*]: zeroize keys, unmount tmpfs, clear clipboard + caches, show wipe receipt
```

Wipe executes in two phases: logical wipe (hide surfaces, zeroize guest DEK/keys, clear clipboard/TTS/notification queues, reset window layout) within **250 ms**, then filesystem teardown asynchronously. The owner's vault is never mounted during Guest Demo. A large amber `DEMO` rim stays visible in the peripheral arc. Accidental exit requires a double pinch; leaving the demo automatically returns to the owner lock screen (biometric required to resume owner session).

#### Public-transit anti-leak Bose cap

Open-ear Bose speakers are excellent for situational awareness but leak sound. In public transit, trains, waiting rooms or quiet cars, the user can enable **Public Transit Privacy** (radial quick tile, voice, or an on-device GNSS geofence the user opts into):

- **SPL cap:** open-ear playback is capped to **≤ 55 dBA at 0.5 m** (software cap, verified at the audio mixer) versus the normal ~78 dBA ceiling. Volume keys above the cap show "Public transit cap — connect private earbuds".
- **Sensitive-category policy:** unknown apps default to `sensitive`. Message bodies, email bodies, 2FA codes, banking, health, PNR/passport data, and password-manager prompts are **never read aloud**; they appear as visual-only cards plus a soft haptic. Notification chimes are muted or reduced to a faint tick.
- **TTS and media:** user-initiated audiobooks/music may play at the cap; read-aloud of articles is allowed at the cap, while notification read-outs are suppressed. Voice dictation is muted in public transit unless the user holds the mic button with confirmation.
- **Privacy keypad:** password fields disable autocorrect, suggestions, clipboard paste and dictation; the companion phone keyboard may still type directly if the user chooses, with no echo/logging.
- **Override:** turning the cap off requires a long-press plus biometric confirmation (or connecting private **LE Audio LC3** earbuds, which automatically lifts the open-ear cap because audio is no longer leaking). The override auto-reverts after 10 minutes if the user stays in transit mode.
- **Visual privacy:** all PNR, message, route and health content is masked on the lock screen; the `Public Transit` indicator sits in the peripheral rim.

### 4.3 `AuraProfileBackupEngine`

`AuraProfileBackupEngine` creates portable, **signed and AES-256-GCM encrypted** backup bundles that deliberately exclude every secret and credential.

```mermaid
flowchart LR
    subgraph SRC["Profile data (allow-list)"]
        PREFS["Layouts, modes, dimming, gestures"]
        CAL["Optical calibration + safe cone"]
        LIFE["Recipes, fitness prefs, transit favorites"]
        META["Smart-home labels/rooms (no tokens)<br/>opt-in only"]
    end

    subgraph EXCL["Secret exclusion gate"]
        SCHEMA["Schema allow-list serializer"]
        SCAN["Secret scanner + entropy/field check"]
        TOMB["Tombstone excluded fields<br/>hard fail on any secret"]
    end

    subgraph CRYPTO["Bundle builder"]
        MAN["Manifest + chunk table"]
        CK["Random 256-bit content key CK"]
        GCM["AES-256-GCM chunks<br/>unique 96-bit nonces, AAD"]
        WRAP["Wrap CK: PBKDF2-HMAC-SHA256 passphrase KEK<br/>120k iterations default, 16 B salt<br/>or Keystore-bound / recovery key"]
        SIGN["Canonical SHA-256 section checksum<br/>+ Ed25519 sign header/ciphertext root<br/>monotonic backup counter"]
    end

    OUT["SAF destination bundle<br/>user-selected file or USB"]

    PREFS --> SCHEMA
    CAL --> SCHEMA
    LIFE --> SCHEMA
    META --> SCHEMA
    SCHEMA --> SCAN
    SCAN -->|"clean records"| MAN
    SCAN -->|"secret-like field"| TOMB
    TOMB --> MAN
    MAN --> CK --> GCM
    CK --> WRAP
    GCM --> SIGN --> OUT
```

#### Bundle format

| Component | Content | Protection |
| :--- | :--- | :--- |
| Header | Magic `AURA-BK1`, format version, bundle ID, opaque profile handle, created time, schema version, KDF parameters + salt, cipher suite, chunk size/count, canonical section SHA-256, signer public-key fingerprint, monotonic counter | Header bytes are authenticated as AES-GCM AAD and signed by Ed25519 |
| Chunks | 512 KiB chunks of canonical CBOR/JSON manifest + records | AES-256-GCM; unique 96-bit nonce per chunk derived from HKDF-SHA256(salt, chunk index); 128-bit tag; AAD binds header digest + bundle ID + chunk index |
| Key wrap | Random 256-bit content key `CK` wrapped by a key-encryption key `KEK` | Passphrase: PBKDF2-HMAC-SHA256, **120,000 iterations default** (accepted range 1,000–5,000,000), 16-byte salt → 256-bit KEK → AES-256-GCM wrap. Device-bound: Keystore auth-bound wrap. Recovery: user-held high-entropy recovery key shown once |
| Signature | Ed25519 over header + ciphertext root plus canonical SHA-256 checksum over sorted sections (verified before activation) | Signing key generated in Android Keystore/TEE; public key fingerprint confirmed on restore; reject bad signature/checksum before decrypting chunks |
| Rollback guard | Monotonic backup counter + bundle ID | Restore rejects a bundle whose counter is lower than the last restored counter for that profile |

No secret-shaped material appears in the clear header. The bundle is fully self-describing so a restore on a fresh Aura only needs the user's passphrase/recovery key and signature confirmation; the SHA-256 section checksum is recomputed over the sorted section entries and compared constant-time before any state is applied.

#### Secret exclusion: what is never exported

The serializer is **allow-list based** (unknown fields are dropped, not exported). On top of that, a secret scanner inspects every string/byte field for credential patterns, high-entropy tokens and sensitive key names; if a secret somehow reaches the serializer, export **fails closed** and reports the offending record type without printing the value.

| Category | Examples | Export policy |
| :--- | :--- | :--- |
| OAuth / AI account tokens | OpenAI access/refresh tokens, PKCE verifiers, session cookies, authorization headers | **Never exported** — omitted; user re-authenticates after restore |
| API keys & passwords | User-entered API keys, WebDAV/Wi-Fi/Thread/Matter credentials, smart-home long-lived tokens, SSH/private keys, TLS client keys | **Never exported**; replaced by schema tombstone if a record references them |
| Keystore & vault keys | Android Keystore aliases, wrapped DEKs, biometric-bound keys, recovery phrase, pairing session keys | **Never exported**; Keystore material stays in hardware |
| Biometric data | Fingerprint templates / enrollment | **Never exists in app storage**; never exported |
| Pairing secrets | Companion LAN session keys, watch pairing keys, BLE bond keys | **Never exported**; re-pair after restore |
| Sensitive history | Clipboard history, notification history, raw camera/mic captures, voice recordings, precise location trails, room anchor maps | **Excluded by default**; room map opt-in never includes credentials |
| Personal content | Unsaved drafts, message contents, boarding-pass PNR, health history | **Excluded by default**; health history opt-in remains encrypted, with a warning |
| Always included (non-secret) | Workspace layouts, mode/dimming preferences, gesture settings, optical calibration (IPD, safe cone), recipes, fitness display preferences, transit stop favorites, smart-home room labels (no IDs/tokens unless opted in) | Encrypted + signed |

#### Export and restore workflow

1. **Export:** user unlocks vault with fingerprint → `Backup profile` → chooses passphrase or device-bound mode → system file picker (SAF) selects destination. The engine builds the manifest in memory with secret exclusions, encrypts chunk-by-chunk to a temp file, signs, fsyncs and atomically renames. Plaintext intermediates are never written outside app-private encrypted storage; they are zeroized after export.
2. **Show recovery secret once:** in passphrase mode, show a recovery key once with copy-by-fingerprint-limited display; never store it in logs, clipboard history or backup. Confirmation check ensures the user saved it.
3. **Restore:** select bundle → parse header with strict size/parameter caps (prevent KDF/zip-bomb DoS) → verify signature/fingerprint → derive KEK, unwrap CK, verify counter → stream-decrypt and authenticate each chunk → parse allow-listed schema → migrate schema versions → stage into a **new isolated profile** (never merge into an active one) → user confirms diff summary → atomically activate and re-auth accounts/re-pair devices. Any signature, tag, counter or schema failure aborts and leaves existing profiles untouched.
4. **Rollback protection:** restore rejects an older counter than the last restored state, preventing an attacker from replaying an old backup to undo a lockout/policy change.
5. **Guest never exports or restores.** Backup operates locally to user-selected storage; no automatic cloud upload. If the user chooses a cloud-synced SAF folder, the bundle is already end-to-end encrypted and signed.

---

## 5. 6DoF Smart Home & Multi-Device Ecosystem

### 5.1 `SmartHomeSpatialController`

`SmartHomeSpatialController` pins room controls in 6DoF using persistent room anchors, speaks Matter natively via a local bridge/Thread border router or connects to a local Home Assistant instance, and requires verified state confirmation for locks and other critical devices.

```mermaid
flowchart LR
    subgraph AURA["XREAL Aura"]
        ANCHOR["Room anchors<br/>Jetpack XR / ARCore 6DoF map"]
        CARDS["Room-pinned device cards<br/>locks, lights, climate, scenes"]
        CTRL["Spatial + gaze-pinch + voice<br/>plugin tools, not new built-ins"]
        CONF["Confirmation & state verifier<br/>2-step for critical devices"]
    end

    subgraph HOME["Home LAN — local only"]
        HA["Home Assistant<br/>local WebSocket / REST"]
        MATTER["Matter controller / Thread border router"]
        DEV["Matter & LAN devices"]
    end

    DASH["Dashboard / permission store<br/>tokens in Keystore"]
    AUDIT["Local audit log (7 days)"]

    CARDS --> CTRL --> CONF
    ANCHOR --> CARDS
    CONF -->|"authenticated local command"| HA
    CONF -->|"Matter cluster command"| MATTER
    HA --> DEV
    MATTER --> DEV
    DEV -->|"state report / state_changed"| CONF
    CONF --> CARDS
    CONF --> AUDIT
    DASH --> HA
```

#### Room pinning in 6DoF

- The user saves a **room map** from the glasses (persistent anchors from the XR runtime) and places each device card at the real light switch, thermostat, TV or door lock with pinch-drag. Cards can be locked to a wall anchor or free-floating.
- Each card stores `entity_id`/Matter node ID, display label, room, capabilities and the anchor pose relative to the room map. Device names and states remain on-device; the room map is never uploaded.
- On re-entry, relocalization restores cards to their anchors. If the map drifts or is unavailable, cards fall back to a wall-docked shelf with a "Re-map" action; control still works, placement never guesses a wrong device. When relocalized, a 0.5 s fade re-attaches cards silently.
- All labels are large enough to read at 2–3 m (32 PPD, minimum 32 px glyphs, target ≥ 58 px). Additive cards use thin rims and a single icon/label/state line; no opaque backgrounds.

#### Integration and credentials

| Integration | Path | Credential handling |
| :--- | :--- | :--- |
| **Matter** (lights, locks, sensors, plugs) | On-device Matter controller with Thread border router or Wi-Fi; subscriptions for attribute reports | Fabric credentials/nodes encrypted in Keystore; commissioning QR/code never logged; guest cannot commission |
| **Home Assistant** | Local HTTPS REST + WebSocket over LAN; mDNS discovery optional | Long-lived token stored in Keystore-backed vault, never rendered in UI/logs/backups; TLS verification on; optional certificate pinning |
| **Scenes / scripts** | Home Assistant `scene.turn_on` or Matter scene/groups | Confirmation before any scene that touches locks or heaters; preview lists affected rooms |
| **Voice** | Signed smart-home plugin exposes tools to the existing voice agent | Plugin permission manifest declares domains/device classes; no new built-in command IDs |

No cloud relay is required; remote access is only whatever the user's own Home Assistant setup provides, and Aura never asks for cloud account credentials.

#### Control states and lock confirmation

Optimistic UI is forbidden for locks and other critical devices. Every card shows one of: `Offline`, `Pending`, `Confirmed`, or `Unknown — check manually`.

| Device class | Confirmation step | Verified feedback | Safety rules |
| :--- | :--- | :--- | :--- |
| Lights, scenes (non-critical), media | Single pinch/tap or voice | State report within 3 s | Preview affected rooms for "all off" |
| Plugs, fans, blinds | Single confirm; hold-to-repeat | State report within 4 s | Max-range clamps for blinds |
| Thermostat | Confirm with temperature preview | Setpoint report within 5 s | Clamp to **7–35 °C**; no surprise mode changes; mode-coupled scenes (Cinema, Gaming, Focus, Sleep) preview their light/cover/temperature targets |
| **Locks** (lock action) | **Two-step:** pinch card → confirm ring with entity name, room and current state → second pinch/hold 1.5 s; or voice "lock front door" → spoken read-back → explicit "Yes, lock front door" | Lock state report required within **8 s** | Show `Locked ✓` only after verified state; timeout shows `Unknown — verify door`; no replay of stale commands |
| **Locks** (unlock action) | Fingerprint/biometric + two-step confirm; voice alone cannot unlock | Verified unlocked state within 8 s | Disabled in Guest, public-transit privacy mode optional, and for `< 16`-year profiles? (policy: guardian-gated) |
| **Garage door / gate** | Two-step + hold; biometric preferred | Verified state within 10 s; obstruction warning surfaced | Never auto-retry after timeout; show "No confirmation — check manually" |
| **Alarm / oven / heater** | Two-step + audio read-back | Verified state within 5 s | Auto-off timer required for heaters/ovens; block if offline |

Verification loop:

```text
command(id, entity, action, params):
  if critical(entity) and not confirmed → return NEEDS_CONFIRMATION (show ring)
  send local command with idempotency key + expiresAt = now + 8 s
  wait for state report matching desired state (or explicit failure)
  if match within timeout      → UI "Locked ✓" (green rim), audit
  if explicit device failure   → UI "Failed — <reason>", audit
  if timeout                   → UI "Unknown — check manually" (amber), NEVER assumed success
```

Voice cannot bypass confirmation: "unlock the front door" responds "Unlocking requires Touch ID on the puck and confirmation. Say 'confirm unlock front door' after fingerprint." Gaze alone never actuates. Ambiguous targets ("turn off everything") open a preview card listing entities and require explicit "Yes, turn off all 9 devices." Offline commands expire and are discarded after 30 s; a stale lock command is never sent on reconnect.

Local audit log records timestamp, device label, action, result and confirmation method for 7 days, stored encrypted, no sensitive payloads. Guest Demo receives only mock cards and cannot reach the LAN.

### 5.2 `LanRemoteControlProtocol`

The companion phone becomes a low-latency trackpad and keyboard for Aura over the local network, secured by a **6-digit PIN pairing** and **HMAC-SHA256** authentication on every frame.

```mermaid
sequenceDiagram
    participant Phone as Companion phone / laptop
    participant Aura as Aura Puck
    participant UI as Aura input pipeline

    Note over Aura: User opens "Phone remote"<br/>mDNS advertises only while armed
    Phone->>Aura: discover local remote endpoint (RFC1918 / loopback only)
    Aura-->>Phone: pairing offer + one-time 6-digit PIN shown in glasses (90 s TTL)
    Phone->>Phone: user enters PIN
    Phone->>Aura: pair request with PIN + device identity
    Aura->>Aura: verify PIN, issue 256-bit session token (24 h TTL, max 3 paired)
    loop Trackpad / keyboard / media messages (coalesced <= 120 Hz)
        Phone->>Aura: request + timestamp + nonce + HMAC-SHA256(session key)
        Aura->>Aura: verify HMAC, 30 s timestamp window, 120 s nonce cache
        Aura->>UI: dispatch pointer / key / media event
    end
    Note over Aura: Lock, profile switch, Guest Demo, or revocation -> session closed
```

#### Discovery and pairing

- **LAN guard:** the companion transport accepts only **RFC1918 private LAN** peers (`10/8`, `172.16/12`, `192.168/16`) and loopback; no internet relay or cloud discovery. mDNS is advertised **only** while the glasses show the "Phone remote" pairing screen; it is off while locked, idle or in Guest Demo.
- **PIN:** a one-time **6-digit PIN** is generated from a CSPRNG, displayed only in the glasses' comfort cone, expires in **90 s**, and is never spoken, logged or reused. Pairing is rate-limited: **5 failed attempts → 60 s lockout** and a fresh PIN.
- **Pairing exchange:** the PIN authorizes issuance of a **256-bit session token** bound to the paired device ID, device name and a permission tier: `INPUT_ONLY` (trackpad, keyboard, media keys, heartbeat) or `FULL_CONTROL` (also Aura command execution and URL beaming). Maximum **3 paired devices**; tokens expire after **24 h** and can be revoked at any time from Aura settings (revocation history is retained for replay rejection).
- **Request signing:** every request is canonicalized and authenticated with **HMAC-SHA256** (32-byte key derived from the session token), including method/type, session ID, monotonic timestamp, nonce and payload. Aura rejects a request if the HMAC fails, the timestamp is outside **±30 s**, or the nonce was seen within the **120 s** replay window. Signature length is 64 hex characters; comparison is constant-time.
- **Transport posture:** traffic stays on the local LAN and is integrity/authenticity-protected by HMAC-SHA256; confidentiality relies on WPA2/WPA3 or a trusted private network. Open/public networks and Wi-Fi roaming to a non-LAN interface close the session immediately. Do not pair on untrusted Wi-Fi; Guest Demo cannot pair.

```text
signed request = { type, sessionId, timestampMs, nonce, payload }
macInput       = type | sessionId | timestampMs | nonce | canonicalJson(payload)
signature      = HMAC-SHA256(K_mac, macInput)          // 32 bytes, hex-encoded on wire
Accept iff: |now - timestampMs| <= 30 s
            and nonce unseen for >= 120 s
            and canonical construction matches (constant-time compare)
Limits: text <= 4,096 chars; URL <= 2,048 chars; command JSON <= 16 KiB; max 5 touch fingers
```

#### Message types and behavior

| Message type | Payload | Rules |
| :--- | :--- | :--- |
| `trackpad` | dx, dy, tap kind (`tap`, `double_tap`, `long_press`, `right_click`, `two_finger_tap`), finger count (≤ 5) | Coalesced to 120 Hz; relative cursor/scroll; deltas bounded |
| `keyboard` | committed text, keyboard-visible flag | Only to focused field; password fields disable suggestions/clipboard and are never echoed; text never logged |
| `media_key` | play/pause, next, previous, volume actions | Routed to active media session; respects public-transit Bose cap |
| `heartbeat` | client time, ack | 1 Hz keepalive; keeps session alive and updates last-seen |
| `execute_command` | JSON for one of the 24 Aura commands | Requires `FULL_CONTROL` tier; validated against protocol schema and guest/policy blocks; never bypasses lock/unlock/backup confirmations |
| `beam_url` | URL/title (≤ 2,048 / 512 chars) | Passes through `SpatialBeamHandoff` phishing guard and preview; never auto-opens |

Security and privacy invariants:

- **No internet relay**, no screen scraping, and no remote clipboard sync by default (one-shot paste is opt-in, capped and blocked in password/2FA fields). The phone sends input, never receives display contents.
- A persistent cyan `Phone remote` pill sits in the peripheral rim whenever a session is active. Sessions close on Aura lock, profile switch, Guest Demo, Wi-Fi roaming off-LAN, expiry, or 5 min idle.
- The keyboard never stores text history; the request buffer is cleared on session end. HMAC failures are dropped and counted; repeated failures revoke the session and require re-pairing.
- Input latency target **p95 < 25 ms** on local Wi-Fi 6E/LAN; HMAC-SHA256 verification over typical messages is well under 1 ms on the Reality Elite CPU, and the protocol rate-limits bursts (default 120 messages/s).

### 5.3 `SmartwatchTriggerBridge`

A Wear OS companion app plus Tile/complication lets the watch act as a glanceable remote — most importantly, **crown rotation controls electrochromic dimming** and brightness with haptic detents.

```mermaid
flowchart LR
    subgraph WATCH["Wear OS smartwatch"]
        CROWN["Rotary crown<br/>onRotaryScrollEvent"]
        TILE["Tile / complication<br/>dim, mode, battery"]
        HAP["Haptic detent engine"]
    end
    subgraph AURA["Aura"]
        BRIDGE["SmartwatchTriggerBridge"]
        DIM["Electrochromic + brightness"]
        STATE["Authoritative UI state"]
    end

    CROWN -->|"detents (coalesced 30 Hz)"| BRIDGE
    TILE -->|"tap / target switch"| BRIDGE
    BRIDGE --> DIM --> STATE
    STATE -->|"confirmed state echo"| TILE
    STATE -->|"detent ack"| HAP
```

| Watch input | Action | Feedback |
| :--- | :--- | :--- |
| Rotate crown clockwise / counter-clockwise (app open) | Dimming level **+1 / −1** on the 0–5 scale (default target) | One haptic detent per level; clamp at 0/5 |
| Tap target pill | Cycle crown target: Dimming → Brightness → Mode | Pill label updates; watch confirms with Aura |
| Tap `AUTO` on Tile/app | Toggle auto dimming (`AmbientLuxDimmerEngine`) | Sun/auto glyph; Aura echoes `auto=true/false` |
| Tap `LOCK ALL`? | **Not available** — watch cannot lock smarthome doors or unlock vault | — |
| Press crown on Tile | Open Blood Aura watch remote (normal Wear OS app launch) | — |
| Complication tap | Launch remote app; shows dim level, mode, Puck & glasses battery | Updated on change or every minute in ambient |

Sync and security:

- Communication uses the Wear OS Data Layer / MessageClient over the encrypted, paired Wear link; no Blood Aura cloud service. The watch app requires the watch to be **unlocked** and paired in Wear OS.
- Crown events are coalesced (30 Hz) and applied optimistically on the watch only as "pending"; the glasses return the authoritative level, and the watch reverts if no ack arrives within 2 s. Crown stepping is clamped and rate-limited to 5 steps/s to avoid flooding dimming.
- Aura can show watch battery in the power card; the watch cannot read notification bodies, vault data, camera, or messages. Guest Demo rejects all watch commands. Revoking the watch in Aura settings clears the bridge session and tells the watch to forget the remote.
- Off-head or missing watch: pending crown commands expire after 10 s and never queue up for surprise brightness jumps later.

### 5.4 `SpatialBeamHandoff`

`SpatialBeamHandoff` moves a map, article, recipe, call link, photo or panel session between Aura, a companion phone and another Aura. Because additive Micro-OLEDs emit toward the wearer's eye only, Aura never relies on a bystander scanning a QR off the lens: outbound handoff pushes the beam descriptor to the paired phone over LAN (the phone renders the QR for other devices), while inbound QR scanning uses Aura's **RGB AI camera with privacy LED** or a deep link delivered by the companion app.

```mermaid
sequenceDiagram
    participant Src as Source Aura / app
    participant Beam as SpatialBeamHandoff
    participant Phone as Companion phone
    participant Guard as Phishing guard
    participant Target as Destination app

    Src->>Beam: create beam (type, payload, origin app, TTL 120 s)
    Beam->>Beam: sign descriptor (Ed25519) + one-time beam ID
    Beam->>Phone: LAN push -> phone renders QR / deep link
    Note over Phone: Bystander or second Aura scans QR
    Phone->>Guard: bloodaura://beam/v1/<beam-id> or scanned QR URL
    Guard->>Guard: signature, TTL, replay, scheme, IDN, credential, IP checks
    Guard-->>Target: preview card (eTLD+1 large, source, action)
    Target->>Target: user confirms Open; app handles intent
```

Beam descriptor (cleartext fields, no secrets): version, one-time beam ID (128-bit random, single-use), type (`url`, `map`, `recipe`, `panel_session`, `call_link`), payload (for URLs, the full https URL), origin app ID + signing certificate digest, source device public-key fingerprint, created/expires timestamps (TTL 60–120 s), nonce, target capability. The descriptor is signed by the source device's Ed25519 key from the Keystore; paired targets verify the known device key, unpaired targets require the user to confirm a matching short fingerprint.

Supported payload taxonomy (each decoded by a strict typed parser, never by string concatenation):

| Payload kind | Examples | Handling / secret rule |
| :--- | :--- | :--- |
| **Web URL** | `https://` articles, YouTube, Plex, Jellyfin, GitHub PR, BloodXR worlds | Provider-aware routing (`WebProvider`) + eTLD+1 preview; no `http`, no embedded userinfo, no private IP on public beams |
| **Internal deep link** | `bloodaura://` mode / world / preset / watch-party routes | Route must be in the read/share allow-list; unknown hosts/routes rejected; cannot trigger lock, pay, delete, backup or permission actions |
| **Wi-Fi join QR** | `WIFI:T:WPA;S:<ssid>;...` | Passphrase kept only in encrypted memory, **redacted from previews/logs/history**, requires explicit "Join network" confirmation on owner profile; never auto-joins or overwrites saved networks |
| **LAN endpoints** | SSH host, Moonlight/GameStream host, tel, mailto, geo, contact, calendar | Typed fields only; SSH/Moonlight require paired host fingerprint and never carry passwords; tel/mailto/geo open the system dialer/composer/maps preview; contact/calendar require explicit import confirmation |
| **Unknown / legacy** | arbitrary custom schemes, raw intents | Rejected with a clear reason; never opened by a privileged bridge |

#### Phishing guard pipeline

Every inbound QR or deep link passes through the same asynchronous guard **before** any app opens:

| Check | Rule | Failure behavior |
| :--- | :--- | :--- |
| Scheme allow-list | Web only `https://`; internal only allow-listed `bloodaura://`; LAN QR classes (`WIFI:`, SSH/Moonlight, `tel:`, `mailto:`, `geo:`, contact/calendar) each require a typed parser + distinct confirmation | Block `http`, `javascript:`, `data:`, `file:`, `intent:`, unknown schemes |
| Parser hardening | Strict parser, reject control chars, whitespace smuggling, backslashes, malformed percent-encoding, oversize (> 2 KiB for URLs, > 4 KiB URI) | Block with "Invalid link" |
| Embedded credentials | Reject any `userinfo@host` form in web URLs; Wi-Fi/SSH secrets are never rendered | Block; never open login-prefilled URLs |
| Host / IP rules | Reject IP-literal hosts, loopback, link-local, RFC1918, `.local` for public web beams; allow LAN payload classes only from a **paired** device over the local link with signature and LAN warning | Block or downgrade to explicit LAN-pair flow |
| IDN / homoglyphs | Apply IDNA/Punycode, reject mixed-script labels and confusable characters; show Punycode spelling | Block mixed-script; warn on lookalike registrable domain |
| Destination display | Compute registrable domain (eTLD+1) via Public Suffix List; show it in large 32 PPD type, full path secondary, source app + device | Always show preview — **never auto-open** a scanned QR/link |
| Shorteners / redirects | Expand shorteners when possible; warn "shortened link"; after navigation, if final eTLD+1 differs from preview, re-prompt | Re-confirm cross-domain redirect |
| Sensitive action block | Beam cannot trigger lock/unlock, payment, delete, backup restore/export, permission grant, or account linking | Blocked; user must go directly to the trusted app |
| Auth links | OAuth/deep-link login must use verified app links and PKCE in the system browser; Aura never auto-fills credentials or injects a WebView bridge | Open in isolated browser/Custom Tab, no Aura JS bridge |
| Replay & freshness | Beam signature valid, not expired, beam ID unseen in replay cache, source key trusted | Reject replay/expired beam with clear message |
| Guest mode | All beam (inbound/outbound) disabled | Show "Unavailable in Guest Demo" |

QR decoding path: user opens "Scan beam" (explicit), camera opens with **hardware privacy LED** on and red indicator; only QR/barcode frames are decoded on-device; frames are discarded after decode and never saved. The preview card is the only path to action: "Open in Maps / Open link / Open recipe" requires a pinch. For `panel_session`, only layout + public URL/read-only state transfer; vault items, drafts and credentials are excluded, and a receiving Aura opens it in a sandboxed profile view unless the user chooses to import.

### 5.5 `BluetoothPeripheralHub`

`BluetoothPeripheralHub` arbitrates BT 5.3 peripherals — keyboards/mice/gamepads, HR straps, FTMS fitness machines, the Wear OS watch and audio routes — and decides between Aura's **Bose open-ear spatial speakers** and **LE Audio LC3** earbuds/headphones.

```mermaid
flowchart LR
    subgraph PERIPH["BT 5.3 peripherals"]
        HID["Keyboard / mouse / gamepad<br/>HOGP, LE Secure Connections"]
        SENS["HR strap 0x180D<br/>FTMS bike 0x1826"]
        WATCH["Wear OS watch"]
        LC3["LE Audio earbuds<br/>LC3, CIS/BIS"]
        A2DP["Legacy A2DP earbuds"]
    end

    subgraph HUB["BluetoothPeripheralHub"]
        ARB["Connection arbiter<br/>priority + snapshot"]
        ROUTE["Audio route policy<br/>Bose vs LC3 vs A2DP"]
        HIDP["HID input pipeline<br/>focus-aware"]
        SENSOR["Sensor pipeline<br/>0x2A37 / 0x2AD2 decoders"]
        SEC["Pairing & bond policy<br/>LE Secure Connections"]
    end

    subgraph AURA["Aura outputs"]
        BOSE["Bose open-ear spatial speakers"]
        HUD["HUD + TTS + timers"]
        COEX["2.4 GHz coexistence with Wi-Fi 6E / Thread"]
    end

    HID --> ARB --> HIDP --> HUD
    SENS --> SENSOR --> HUD
    WATCH --> ARB
    LC3 --> ARB --> ROUTE
    A2DP --> ARB --> ROUTE
    ROUTE --> BOSE
    ROUTE --> LC3
    ROUTE --> A2DP
    SEC --> ARB
    ARB --> COEX
```

#### Bose open-ear vs LE Audio LC3 routing

| Path | Privacy | Latency (typical) | Spatial / quality | Power | Ideal use |
| :--- | :--- | :---: | :--- | :--- | :--- |
| **Bose open-ear spatial** (onboard) | Low — leaks to nearby people | Lowest (onboard audio chain) | Full per-window spatial, cinema bass, voice clarity EQ | Glasses rail + negligible BT | Default at home, solo travel, gaming 120 Hz, situational awareness while running |
| **LE Audio LC3** (unicast CIS, 10 ms frames) | **High** — private to earbuds | **~20 ms** | Stereo + optional spatial; robust sync; Auracast possible; quality rank 3 | Low (in earbuds) | Public transit, calls, hotel/cinema night, private notifications, low-latency gaming |
| **aptX Adaptive** fallback | High | ~60 ms | High quality (rank 4) | Medium | Music, films |
| **LDAC** fallback | High | ~90 ms | Highest quality (rank 5) | Higher | Music/audiobooks |
| **AAC / SBC** legacy A2DP | High | ~180 / ~220 ms (lip-sync lag) | Stereo, no low-latency game path | Higher phone/earbud power | Music/audiobooks only; gaming warning if > 150 ms |

Low-latency budget: **≤ 30 ms** (Bose onboard or LE Audio LC3 qualify); high-latency warning if > **150 ms** (AAC/SBC).

Routing policy (`ROUTE(bus)` arbitration at every content start and privacy-state change):

1. **User pin wins** for a session (choose Bose or earbuds in the audio card / voice "Play on glasses" vs "Play on earbuds").
2. **Public Transit Privacy active:** if LE Audio LC3 buds are connected → route voice/notifications/media to LC3; else stay on Bose under the **≤ 55 dBA at 0.5 m** cap and visual-only sensitive notifications (§4.2).
3. **Cinema / night / private call:** prefer LE Audio LC3 if connected; otherwise Bose with cinema EQ at user volume. Captions remain word-synced; if A2DP latency > ~80 ms, shift captions +80–120 ms or prompt to use LC3/Bose.
4. **Gaming / DP-In / fitness 120 Hz:** only routes within the **≤ 30 ms** gaming latency budget — Bose onboard or LE Audio LC3 — are auto-selected; AAC/SBC above 150 ms triggers a high-latency warning and fallback to Bose.
5. **Workout / outdoor run:** default Bose open-ear for safety (hear traffic); if user wears LC3 buds, keep ambient transparency guidance and never force noise cancellation.
6. **Fallback:** when earbuds disconnect mid-stream, fade out 80 ms → reroute to Bose with a 300 ms fade-in, re-checking the public-transit cap first so a private call never blasts into a quiet carriage. If nothing is available, pause and show "Audio route lost".
7. **Never dual-route** the same voice prompt/TTS to both endpoints (echo and privacy risk). Notification chimes may be suppressed entirely in public transit.

Audio route indicator: a small ear/glasses glyph in the peripheral rim shows the active route and privacy level; switching routes mid-sentence re-synthesizes from the sentence boundary using NeuTTS, not a chopped sample.

#### Peripheral pairing, HID and coexistence

- **Security:** use LE Secure Connections with passkey/numeric comparison for keyboards and gamepads; reject Just Works for keyboards (prevents silent HID injection); BLE bonds stored in Android Bluetooth stack, never exported in backups. New pairings require an unlocked profile; Guest Demo cannot pair. Connected HIDs stop delivering input when Aura is locked, except keystrokes into the system unlock credential field.
- **HID pipeline:** keyboard/mouse/gamepad events route only to the focused app; password fields disable IME suggestions and clipboard; a `Keyboard connected` chip shows in the rim. Gamepad input during `hyper_gaming` maps to controller APIs; keyboard text never logged.
- **Connection arbitration:** up to **8 paired peripherals** with at most **4 simultaneous connections** (e.g., audio route + HID + sensor + watch); snapshot persists connections across sleep. Low-priority sensor polling slows to 1 Hz when the HUD is not visible. Reconnect backoff caps at 30 s; duplicate HID reports are filtered; a low-battery warning appears at 15%.
- **Coexistence:** Wi-Fi 6E primarily uses 5/6 GHz while BT uses 2.4 GHz; when 2.4 GHz Wi-Fi or Thread is active, the hub requests adaptive frequency hopping and pauses high-rate gamepad polling only under measured packet loss > 5%. BLE notifications are coalesced to protect battery.
- **Unpair:** clears the bond in Android, stops notifications, forgets device label; HR/FTMS local history optionally remains until user deletes it.

---

## 6. Everyday Lifestyle Companions

### 6.1 `SpatialFitnessHud`

`SpatialFitnessHud` connects to standard BLE sensors (Heart Rate Service `0x180D` / characteristic `0x2A37`, Fitness Machine Service `0x1826` / Indoor Bike Data `0x2AD2`) and renders a glanceable additive HUD without locking the user into a walled ecosystem.

```mermaid
flowchart LR
    HR["BLE HR strap<br/>GATT 0x2A37"] --> HUB["BluetoothPeripheralHub"]
    BIKE["BLE smart bike / FTMS<br/>GATT 0x2AD2"] --> HUB
    HUB --> DEC["Binary decoders<br/>bounds-checked, zero-alloc"]
    DEC --> FUSE["Signal quality + zone engine<br/>RR artifact filter, HRR zones"]
    FUSE --> HUD["Additive Fitness HUD<br/>HR, zone, power, cadence, time"]
    FUSE --> LOG["Local workout history<br/>profile-encrypted; opt-in export"]
    HUD --> AUDIO["Optional audio cues<br/>Bose or LE Audio"]
```

#### Heart Rate Measurement `0x2A37` decoder

| Byte / flag | Meaning | Parsing |
| :--- | :--- | :--- |
| Byte 0 flag bit 0 | HR value format | `0` → uint8 bpm; `1` → little-endian uint16 bpm |
| Flag bit 1 | Sensor contact detected | Valid only when bit 2 is set |
| Flag bit 2 | Sensor contact supported | If 0, contact state is `unknown` |
| Flag bit 3 | Energy Expended present | Skip little-endian uint16 (kJ) |
| Flag bit 4 | RR intervals present | Repeated little-endian uint16 values; `RR_ms = raw * 1000 / 1024` (1/1024 s units) |
| Bits 5–7 | Reserved | Ignore; never reject solely for reserved bits |

```kotlin
// Heart Rate Measurement 0x2A37: little-endian, variable length, bounds-checked
fun parseHeartRate(data: ByteArray): HeartRateSample {
    require(data.isNotEmpty())
    val flags = data[0].toInt() and 0xFF
    var i = 1
    val bpm = if ((flags and 0x01) != 0) {
        require(i + 2 <= data.size)
        val v = le16(data, i); i += 2; v
    } else {
        require(i + 1 <= data.size)
        val v = data[i++].toInt() and 0xFF; v
    }
    val contactSupported = (flags and 0x04) != 0
    val contactDetected = contactSupported && ((flags and 0x02) != 0)
    if ((flags and 0x08) != 0) { require(i + 2 <= data.size); i += 2 } // expended energy
    val rrMs = ArrayList<Double>(4)
    if ((flags and 0x10) != 0) {
        while (i + 2 <= data.size) {
            rrMs += le16(data, i) * 1000.0 / 1024.0
            i += 2
        }
    }
    return HeartRateSample(
        bpm = bpm.coerceIn(0, 300),
        contact = contactDetected,
        rrMs = rrMs.filter { it in 250.0..2000.0 }
    )
}
```

#### FTMS Indoor Bike Data `0x2AD2` decoder

Flags are a 16-bit little-endian bitfield; present fields appear **in ascending bit order** with no padding. The decoder checks remaining length before every read and rejects truncated notifications instead of guessing:

```kotlin
// FTMS Indoor Bike Data 0x2AD2: 16-bit flags, fields in ascending bit order
fun parseIndoorBike(data: ByteArray): IndoorBikeSample? {
    if (data.size < 2) return null
    val flags = le16(data, 0)
    var i = 2
    var s = IndoorBikeSample()
    // Bit 0 "More Data": 0 means Instantaneous Speed IS present; 1 omits it.
    if ((flags and 0x0001) == 0) {
        if (i + 2 > data.size) return null; s.speedKph = le16(data, i) * 0.01; i += 2
    }
    if (flags.bit(1))  { if (i + 2 > data.size) return null; s.avgSpeedKph = le16(data, i) * 0.01; i += 2 }
    if (flags.bit(2))  { if (i + 2 > data.size) return null; s.cadenceRpm  = le16(data, i) * 0.5;  i += 2 }
    if (flags.bit(3))  { if (i + 2 > data.size) return null; s.avgCadence  = le16(data, i) * 0.5;  i += 2 }
    if (flags.bit(4))  { if (i + 3 > data.size) return null; s.distanceM   = le24(data, i);         i += 3 }
    if (flags.bit(5))  { if (i + 2 > data.size) return null; s.resistance  = leS16(data, i) * 0.1;  i += 2 }
    if (flags.bit(6))  { if (i + 2 > data.size) return null; s.powerW      = leS16(data, i);        i += 2 }
    if (flags.bit(7))  { if (i + 2 > data.size) return null; s.avgPowerW   = leS16(data, i);        i += 2 }
    if (flags.bit(8))  { if (i + 2 > data.size) return null; s.totalEnergyKcal = le16(data, i);    i += 2 }
    if (flags.bit(9))  { if (i + 2 > data.size) return null; s.energyPerHourKcal = le16(data, i); i += 2 }
    if (flags.bit(10)) { if (i + 1 > data.size) return null; s.energyPerMinKcal = data[i++].toInt() and 0xFF }
    if (flags.bit(11)) { if (i + 1 > data.size) return null; s.heartRate    = data[i++].toInt() and 0xFF }
    if (flags.bit(12)) { if (i + 1 > data.size) return null; s.met          = (data[i++].toInt() and 0xFF) * 0.1 }
    if (flags.bit(13)) { if (i + 2 > data.size) return null; s.elapsedS     = le16(data, i);        i += 2 }
    if (flags.bit(14)) { if (i + 2 > data.size) return null; s.remainingS   = le16(data, i);        i += 2 }
    // bit 15 reserved: ignored; trailing bytes tolerated only after all flagged fields decode
    return s
}
```

(`le16`/`leS16`/`le24` are little-endian helpers; all arithmetic uses integer units until display.) Table of fields:

| Flag bit | Field | Type | Resolution | Unit |
| :---: | :--- | :--- | :---: | :--- |
| 0 | More Data / Instantaneous speed (present when **bit 0 = 0**) | uint16 | 0.01 | km/h |
| 1 | Average speed | uint16 | 0.01 | km/h |
| 2 | Instantaneous cadence | uint16 | 0.5 | rpm |
| 3 | Average cadence | uint16 | 0.5 | rpm |
| 4 | Total distance | uint24 | 1 | m |
| 5 | Resistance level | sint16 | 0.1 | level |
| 6 | Instantaneous power | sint16 | 1 | W |
| 7 | Average power | sint16 | 1 | W |
| 8 | Total energy | uint16 | 1 | kcal |
| 9 | Energy per hour | uint16 | 1 | kcal/h |
| 10 | Energy per minute | uint8 | 1 | kcal/min |
| 11 | Heart rate | uint8 | 1 | bpm |
| 12 | Metabolic equivalent | uint8 | 0.1 | MET |
| 13 | Elapsed time | uint16 | 1 | s |
| 14 | Remaining time | uint16 | 1 | s |
| 15 | Reserved | — | — | ignore |

#### Signal processing, zones and HUD

- **Artifact rejection:** 5-beat rolling median on RR intervals; beats outside 0.25–2.0 s or > 25% jump from median are flagged; if contact is lost or RR is invalid for > 3 s, HR shows `--` and zone pauses.
- **Zones** (default max HR = 220 − age, or user-set; Karvonen with resting HR optional): Z1 50–60%, Z2 60–70%, Z3 70–80%, Z4 80–90%, Z5 90–100% of HR reserve/max. Show zone color + name + elapsed time in zone.
- **Metrics:** optional power-to-weight if user enters weight (local only), cadence, speed, distance, elapsed; no medical diagnosis or treatment claims.
- **HUD geometry:** one 32–40 px HR numeral plus zone ring in the comfort cone; secondary cadence/power at 18°–25° yaw so the road or gym mirror stays visible. Additive minimal glyphs; static zone label orbits per burn-in guard. At 120 Hz only if gaming; otherwise 72/90 Hz saves battery.
- **Voice/audio cues:** optional 30 s split summary via Bose or LC3 earbuds; muted in public-transit privacy mode (visual only, 55 dBA cap).
- **Privacy:** requires explicit pairing; workout history is profile-encrypted and local-only; export only through user-initiated SAF; unpair clears bonds; no camera, no cloud sync. Off-head pauses display and drops sensor polling to 1 Hz.

### 6.2 `SpatialRecipeCompanion`

`SpatialRecipeCompanion` is a **voice-first, hands-free kitchen assistant**: multi-timer orchestration and deterministic recipe scaling with spoken confirmations, large captions and no sticky touch UI.

```mermaid
flowchart LR
    WAKE["4-mic wake word<br/>noise-robust beamforming"] --> STT["On-device STT / intent"]
    STT --> INTENT["Recipe intent parser<br/>scale, next, timers, ask"]
    INTENT --> SCALE["Scaling engine<br/>rational math + units"]
    INTENT --> TIMER["Multi-timer service<br/>up to 8 named timers"]
    RECIPE["Local recipe schema<br/>servings, ingredients, steps"] --> SCALE
    SCALE --> CAPTION["Additive captions + spoken read-back"]
    TIMER --> ALARM["Timer alarms + TTS labels"]
    CAPTION --> TTS["NeuTTS Mini 1<br/>24 kHz local"]
    TTS --> ROUTE["Bose open-ear / LC3"]
    ALARM --> ROUTE
    ALARM --> HUD["Glanceable timer stack"]
```

#### Voice-only kitchen interaction

- **Hands dirty / no gaze required:** wake word → "next step", "repeat", "back", "ingredients", "scale to 6 servings", "start a 9 minute pasta timer", "add 2 minutes to pasta", "what's left?", "cancel the oven timer". All actions have spoken confirmation; captions show the same words in the comfort cone at ≥ 42 px for noisy-room glance checks.
- **Barge-in:** user speech interrupts TTS at sentence boundary; timers continue. Long TTS (ingredient list) can be interrupted and resumed ("continue").
- **Large captions / additive minimal:** one step at a time, highlighted quantity and timer countdown; no opaque card. Timer stack stays in peripheral arc at 18°–25° so the user can keep moving around the kitchen.
- **Noise:** 4-mic beamforming + local endpointer; if confidence is low the assistant asks one short clarifying question ("Did you say 9 minutes or 19?"). Raw audio is never retained; wake-word audio stays on-device.

#### Multi-timer service

| Property | Specification |
| :--- | :--- |
| Concurrent timers | Up to **8** named timers (e.g., "pasta", "oven", "sauce", "rice", "rest") |
| Persistence | Foreground service; survives glasses off-head, display off and app switching; restored after reboot via encrypted profile state |
| Timing accuracy | `AlarmManager` exact alarms / `setExactAndAllowWhileIdle` where permitted; monotonic `elapsedRealtime` base; ±1 s display accuracy |
| Alerts | Distinct tone patterns for **done**, **pre-alarm 30 s**, and **overdue**; TTS speaks the timer label once, then repeats every 30 s up to 5 times; haptic on paired watch |
| Volume/privacy | Respects Bose public-transit cap; in transit mode uses haptics + visual only unless private earbuds connected; never silently drops a timer (falls back to visual + phone notification) |
| Voice ops | Start, pause/resume, cancel, extend/trim, query remaining, query all, rename ("call this timer sauce") |
| Conflicts | Two timers finishing together produce a single merged alert ("Pasta and sauce are done") rather than overlapping noise |
| Safety | Oven/stove timers only remind; they do not control appliances. No "keep warm indefinitely" assumptions |

#### Scaling math and unit safety

Recipes are stored locally with structured ingredients (`quantity`, `unit`, `dimension`, optional `densityGPerMl`). Scaling uses exact rational arithmetic where possible and rounds only at display:

```text
k = target_servings / original_servings        (k > 0; clamp k ∈ [0.25, 16] with warnings)

quantity_i' = quantity_i * k                  (dimensionless scale; units unchanged)
If unit is mass/volume and dimension matches: convert to base unit, multiply, convert back.
  Mass base g:    1 kg = 1000 g; 1 oz = 28.3495 g; 1 lb = 453.592 g
  Volume base mL: 1 L = 1000 mL; 1 tsp = 5 mL; 1 tbsp = 15 mL;
                  culinary cup = 240 mL, pint = 480 mL, quart = 960 mL, fl oz = 30 mL
                  (kitchen-rounded US customary factors used consistently for recipe text)
Mismatch guard:  dimension(q1) != dimension(q2) and no density → ask the user; never silently assume
                 volume↔mass conversion (ρ = mass/volume, e.g., water ≈ 1.00 g/mL).

Rounding policy:
  large amounts (> 50 g or > 50 mL): nearest whole gram/mL or 0.1 cup
  small amounts (< 10 g / 1 tsp):    nearest 0.25 tsp / 0.5 g with "≈" prefix
  eggs / whole items:                round to nearest half/whole and warn ("≈ 2½ eggs; beat before dividing")
  salt, leavening, strong spices:    round conservatively and warn "adjust to taste"
```

- **Pan/time guidance:** for same pan depth, scaling by `k` changes area by `k^(2/3)` and diameter by `k^(1/3)`; for same diameter, volume scales with height. Cooking time is **not** linear in quantity; the companion suggests keeping temperature and checking earlier rather than silently multiplying time. Example: doubling a cake batter in the same 20 cm tin increases depth ×2 and needs lower temperature/longer bake; the UI says so and suggests splitting the batter.
- **Spoken preview:** "Scaling from 4 to 6 servings, factor 1.5. Flour 300 grams becomes 450 grams, milk 240 milliliters becomes 360 milliliters, 2 eggs becomes 3 eggs. Confirm?" → "Yes, scale it." Changes are reversible by "undo scale".
- **Allergens/substitutions:** detect named allergen tokens from the local ingredient list, read them before the first step if the user enabled allergen alerts; substitutions only from a curated local table with density-aware conversions, and never silently.
- **Food safety:** optional local food-safety reminders (e.g., "cook poultry to 74 °C / 165 °F") cite standard guidance and are not a substitute for a thermometer or medical advice.
- **Privacy:** recipes, scaling presets and timers are profile-encrypted; no camera use in the kitchen; microphone opens only after wake word; shared kitchen devices do not get recipe history in Guest Demo (mock recipes only).

### 6.3 `SpatialWeatherTransitHud`

`SpatialWeatherTransitHud` pins a compact weather + **sun-glare dimming advisor** and a **live commute departure board** in the peripheral arc, with all location processing on-device.

```mermaid
flowchart LR
    GNSS["GNSS + clock + head pose"] --> SUN["Solar position solver<br/>elevation, azimuth, ENU vector"]
    IMU["IMU heading / gaze vector"] --> SUN
    SUN --> GLARE["Glare geometry<br/>gamma = angle(sun, gaze/forward)"]
    ALS["AmbientLuxDimmerEngine<br/>ALS reading"] --> GLARE
    GLARE --> ADVISE["Dimming advisor<br/>suggest/bias level 2–5 + shade tip"]
    ADVISE --> DIM["Electrochromic + brightness"]

    GTFS["Local GTFS static DB<br/>favorite stops"] --> DEP["Departure engine"]
    RT["GTFS-Realtime feed<br/>via HTTPS / companion cache"] --> DEP
    DEP --> BOARD["Peripheral departure card<br/>leave-by + next 3 trips"]
    WX["Weather API via coarse location<br/>cached + timestamped"] --> WXHUD["Weather card<br/>temp, rain, UV, wind"]
    WXHUD --> SUN
    DEP --> ALERT["Leave-by alert<br/>Bose / LC3 / watch haptic"]
```

#### Sun position and glare math

```text
Solar position (local clock, date, latitude phi, longitude; NOAA-style low-precision model):
  declination delta = 23.44° * sin( 360° * (284 + dayOfYear) / 365 )
  hour angle H = 15° * (solarTimeHours - 12)
  elevation alpha = asin( sin(phi)*sin(delta) + cos(phi)*cos(delta)*cos(H) )
  azimuth A = atan2( sin(H), cos(H)*sin(phi) - tan(delta)*cos(phi) )   // adjust to compass convention
  Sun unit vector in local ENU: s = (cos(alpha)*sin(A), cos(alpha)*cos(A), sin(alpha))

Head/forward unit vector f in ENU from IMU heading + pitch (or gaze):
  glare angle gamma = acos( clamp(dot(s, f), -1, 1) )
```

| Glare condition | Advisory |
| :--- | :--- |
| Sun below −0.83° (night) | No sun glare; dimming recommendation level **0**, rely on ALS curve |
| `gamma ≤ 15°` and clear sky | **Severe / Extreme:** walking-safe pre-tint **level 3 max**, Micro-OLED boost up to 1050 nits, warn "Sun in view — turn away / shade eyes"; if stationary or shaded, user may manually raise to level 4–5 |
| `15° < gamma ≤ 30°` | **High:** suggest level 2–3 (walking-safe clamp); raise text size; high-contrast palette |
| `30° < gamma ≤ 45°` | **Moderate:** suggest level 2; brightness boost; check glass/insert reflections |
| `gamma > 45°` | Low direct risk; still watch cloud-bright overcast (high ambient lux) |
| Overcast / snow / water reflection | Weather condition + UV + ALS override direct-beam geometry: high glare score → walking-safe level 2–3 and nits boost even without direct sun |
| Rain / thunderstorm / low visibility | **Keep passthrough clear** (low tint) so obstacles and traffic remain visible; rely on audio alerts |

Advisor behavior:

- The advisor **suggests** within the user's configured bounds; in auto dimming it can pre-position one level before leaving a building if GNSS heading + solar vector predicts sun within the next ~10 s (e.g., walking out of a station), clamped to one level per 1.5 s to avoid abrupt tint steps.
- Manual mode shows a one-pinch "Apply sun tint 5" chip and explains why ("Sun 18° left of view, UV 8"). It never silently overrides a manual dim level; voice can say "Dim for sun glare."
- **Do not stare at the sun** warning: the advisor is an optical legibility aid, not eye protection; real-world sunlight enters the transparent optic regardless of UI, and the user should use physical shade/sunglasses as appropriate. (Glasses' 5-level electrochromic tint does reduce transmitted light, but still never look directly at the sun.)
- Weather card shows temperature, feels-like, precipitation chance, UV index, wind and air quality if available, with source + observation time. Offline uses last cached forecast marked "cached"; severe-weather alerts show official source and timestamp, never generated warnings.
- Location privacy: GNSS stays on-device; weather fetch uses city-level or rounded coarse coordinates via the companion/HTTPS client; no precise location or movement history is uploaded; favorites are stored locally. The HUD stops requesting location when not visible or when commute alerts are off.

#### Live commute departures (GTFS / GTFS-Realtime)

| Source | Data used | Refresh / cache | Offline behavior |
| :--- | :--- | :--- | :--- |
| Local static GTFS | Stops, routes, trips, schedules, walk paths | Imported once, encrypted local DB | Always available; departures labeled "Scheduled" |
| GTFS-Realtime | `TripUpdate.stopTimeUpdate` arrival/departure delay, `ScheduleRelationship` (SCHEDULED / SKIPPED / NO_DATA / UNSCHEDULED), vehicle position if enabled | 15–30 s while commute card visible; exponential backoff to 2 min on errors; ETag/If-None-Match when supported | Marked "Live data stale" if > 60 s; falls back to scheduled counts |
| Companion phone cache | Optional relay when Aura has no direct connectivity | Last-known feed with timestamp | Display source + age; never silently pretends freshness |

Departure logic:

1. Find the 3 nearest favorite stops (or user-selected stop) using on-device GNSS; if location denied, user picks a stop manually.
2. For each route, compute next 3 departures from schedule + realtime delays; cancel `SKIPPED` trips; mark `UNSCHEDULED` accurately; show route color, headsign, platform/stop, countdown in minutes and delay badge (`+4 min`).
3. Compute **leave-by** = now + walk time (from local map distance + user pace) + boarding buffer (default 2 min) + transfer buffer if applicable. A single alert fires at leave-by via Bose/LC3 at capped volume and watch haptic; no repeated nagging (unless user snoozes 2 min).
4. Travel-mode coupling: when the user boards, optionally enable Public Transit Privacy automatically (only if the user pre-approved the geofence); the departure card shrinks to a tiny peripheral pill and then disappears to save battery and burn-in.
5. Power: refresh only while the board is visible or a leave-by alert is armed; BLE/GNSS duty-cycled; cache transit data encrypted per profile. No tracking identifiers, no ads, no location broker.

---

## 7. End-to-End Workflows & Failure Runbooks

### 7.1 Flight-day workflow

1. **Night before:** run `AuraProfileBackupEngine` to a user-selected encrypted bundle; enable 80% charge limit normally, switch to 100% for travel and charge to full; import boarding pass from phone via LAN/deep link (or scan QR next morning); pre-download media and offline maps; sleep pacer builds a destination-time plan.
2. **Airport / boarding:** `spatial_party` with dim auto 0–1; boarding pass card shows gate, seat, countdown; PNR masked until biometric hold. Open-ear audio remains at normal volume.
3. **Airplane mode:** radios off; flight card, stabilizer, timers, sleep pacer and offline media continue. `FlightCompanionHud` shows phase = Takeoff, dim 2–3, 90 Hz.
4. **Cruise:** reading / work / cinema per phase presets; endurance planner updates remaining flight-hours; turbulence triggers `stabilize_hud` and the 1.5–15 Hz adaptive filter; banked turns rotate the virtual horizon opposite the turn.
5. **Night:** sleep pacer switches to dim 0, 72 Hz amber clock; notifications silenced; Bose output low; wake 30 min before landing. Off-head standby shuts panels off automatically if glasses are placed on the tray.
6. **Landing:** dim 2, arrival gate/baggage and connection time shown; open-airport radios when allowed; 20%/10% battery warnings ensure landing reserve.

### 7.2 Travel day with public transit, smarthome and privacy

1. **Leaving home:** "Lock the front door" → confirmation ring naming `Front Door — Hallway`, second pinch → wait for verified lock report (`Locked ✓` within 8 s; timeout shows `Unknown — check manually`). Thermostat set to eco with preview confirm.
2. **Train platform:** Transit HUD shows next departures + leave-by; sun low on the horizon triggers "Tint 4 suggested" from the glare advisor. Enable Public Transit Privacy: Bose capped at 55 dBA at 0.5 m; notifications visual-only.
3. **On the train:** `focus_pod` with horizon stabilizer; reading works through 1.5–15 Hz rail vibration; Banked turns are compensated in gentle curves, tunnels use decaying speed estimate. A friend asks to try Aura → Guest Demo: synthetic content, mocked smarthome, no camera/mic, 60-min hard cap, auto-wipe with receipt.
4. **Hotel:** connect hotel Wi-Fi; pair companion phone via one-time 6-digit PIN and HMAC-SHA256-signed LAN requests; use LAN trackpad/keyboard. Pin "Do not disturb" and hotel room lights via Matter/HA local bridge; unlock requires fingerprint.
5. **If glasses separate from puck in the seat pocket:** tether-detach checkpoint commits within 250 ms; reconnect within the 15-minute resume window restores layout, reading position and media; fingerprint re-auth is required if auto-lock elapsed. Trigger Find-My chime from phone; chime stops when picked up.
6. **Lost device:** vault lockout and HMAC-SHA256 LAN request signing prevent forged input; no offline vault recovery without biometric/PIN; owner can crypto-erase the profile locally/remotely only via an authenticated companion if the user configured that; backups restore non-secret settings to a new device after re-auth.

### 7.3 Failure-mode runbook

| Failure | Detection | User-visible behavior | Recovery |
| :--- | :--- | :--- | :--- |
| IMU / stabilizer tracking loss | Health flag, residual drift | Amber `STAB` pill; cross-fade to `cabin_lock` | Re-localize on next clean motion; manual `off` |
| Turbulence filter over-smoothing | High RMS for > 10 s | HUD stays stable; comfort prompt | Auto recovers with 1.5 s release; user can select `off` |
| Battery critical / thermal S3 | Fuel gauge + thermal loop | Dim 72 Hz, paused charge, notification, checkpoint every 30 s; shutdown if temperature keeps rising after checkpoint | Charge after cooling to ≤ 44 °C skin and ≤ 57 °C SoC for 5 min |
| Checkpoint corruption | CRC32C or GCM fail | Brief "Restoring previous session" | Load older valid A/B slot; if both fail, start clean |
| OLED privacy LED fault | Current sense mismatch | Camera unavailable; error card | Service center only; camera stays latched off |
| Biometric lockout | Attempt counter | Cooldown countdown; primary credential fallback | Primary credential + optional 30-min cooldown; never bypass |
| LAN HMAC failure | Constant-time check fails | Input dropped and logged; repeated failures revoke the session (`Remote ended`) | Re-pair with fresh 6-digit PIN |
| Watch desync | No ack in 2 s | Watch reverts to last confirmed state ("Reconnecting") | Reconnect Wear link; no queued surprise changes |
| Smarthome lock timeout | No state report in 8 s | `Unknown — check manually`, never green check | User verifies door; retry only after fresh confirm |
| Phishing link / mixed-script IDN | Guard fail | Preview blocked with reason; no navigation | User may manually open trusted site in browser if they choose |
| Sun glare sensor off / night | ALS out of range | Manual hold badge; advisor still uses solar math | Manual dimming; sensor recalibrates next clean reading |
| Recipe unit mismatch | Dimension check | "I need density to convert volume to weight" | User provides density or picks matching unit |

---

## 8. Developer Reference, Test Matrix & Acceptance Checklist

### 8.1 Subsystem ownership map

| Class | Primary responsibility | Key inputs | Key outputs / invariants |
| :--- | :--- | :--- | :--- |
| `TravelHorizonStabilizer` | 3DoF attitude, 1.5–15 Hz suppression, banked-turn comp | IMU, GNSS speed, mode | Stabilized root pose; clamps ±35° roll; ≤ 0.4 ms/frame |
| `FlightCompanionHud` | BCBP parse, phase presets, endurance, sleep pacer | QR scan/deep link, clock/GNSS, power governor | Flight card TTL 24 h post-arrival; PNR masked; phase dim table |
| `ComputePuckPowerGovernor` | PD negotiation, CC/CV taper, thermal hysteresis | PD PDO, pack V/I/temp, skin/SoC/charger temp | 57W cap, 120→90→72 Hz, 3 °C hysteresis, S3 shutdown |
| `AuraWearStateManager` | Wear state, OLED burn-in guard, checkpoint, Find-My | Proximity/IMU/tether, pixel stress model | Display off ≤ 2 s, A/B checkpoint ≤ 250 ms, chime ≤ 75 dBA |
| `OpticalCalibrationWizard` | IPD 52–78 mm, per-eye alignment, insert padding | User alignment, insert metadata, edge targets | Saved profile: IPD, safe cone, clip margins |
| `AmbientLuxDimmerEngine` | Log-lux dimming + brightness, pupil ramp | ALS 0.1–100,000 lx, mode curve, user override | Entry `threshold×1.25`, exit `threshold×0.75`; 1.2 s dwell; τ 250 ms brighten / 1.5 s dim |
| `MultiUserBiometricVault` | Fingerprint gate, profiles, lockout | BiometricPrompt, TEE counters | Per-profile AES-256-GCM DEK; zeroize on lock; 5→30 s, 10→5 min backoff |
| `AuraPrivacyShield` | Camera LED interlock, Guest Demo, transit cap, policy | Camera/mic requests, mode, transit state | LED verified ≤ 50 ms or camera off; guest wipe ≤ 250 ms |
| `AuraProfileBackupEngine` | Signed encrypted export/restore | Allow-listed profile records | AES-256-GCM + Ed25519; secret exclusion; rollback counter |
| `SmartHomeSpatialController` | 6DoF room cards, Matter/HA, lock confirmation | Room map, local device state | Two-step critical confirm; verified state only; local tokens |
| `LanRemoteControlProtocol` | Phone trackpad/keyboard pairing and signed messages | LAN discovery, 6-digit PIN, HMAC-SHA256 | RFC1918-only guard; 90 s PIN; 30 s timestamp / 120 s nonce replay window; p95 < 25 ms |
| `SmartwatchTriggerBridge` | Wear OS crown dimming + tile state | Crown detents, tile taps | 0–5 levels; haptic detent; authoritative echo, no secrets |
| `SpatialBeamHandoff` | Signed QR/deep-link handoff with phishing guard | Descriptor, QR/deep link, preview | Scheme/IDN/IP/credential checks; 120 s TTL; no auto-open |
| `BluetoothPeripheralHub` | BT coalescing, LE Audio vs Bose routing, HID | Bonds, audio session, privacy state | No dual-route; fallback honors transit cap; LC3 private preferred |
| `SpatialFitnessHud` | 0x2A37 / 0x2AD2 decoding, zones, HUD | BLE notifications | Bounds-checked variable parse; local-only history |
| `SpatialRecipeCompanion` | Voice multi-timers, scaling math | Local recipes, voice intents | 8 timers; dimension-safe conversion; no raw audio retention |
| `SpatialWeatherTransitHud` | Solar glare advisor, GTFS/RT departures | GNSS/IMU/ALS, GTFS/RT, weather cache | Coarse-location weather; stale badge; leave-by alert |

### 8.2 Binary and math test vectors (property-level)

| Test | Expected invariant |
| :--- | :--- |
| HR `0x2A37` 8-bit vs 16-bit HR, contact bit, RR intervals | Decoder returns exact bpm, contact state, RR ms in `raw*1000/1024`; truncated frames throw typed error |
| HR RR artifact | RR outside 250–2000 ms filtered; > 3 s lost contact pauses zone |
| FTMS `0x2AD2` all flags set / sparse flags / reserved bits | Fields decoded in ascending bit order with correct scale; sparse payload works; truncated/extra reserved bytes handled safely |
| Lux sequence across each threshold ±25% | No level change inside band; up at `threshold×1.25`, down at `threshold×0.75`; 1.2 s dwell prevents chatter; mode range clamped |
| Pupil/ramp | Exponential brighten τ ≈ 250 ms, dim τ ≈ 1.5 s; 40-nit floor, 1050-nit ceiling never exceeded; WORK keeps contrast ≥ 10:1 |
| Turbulence synthesis (1.5–15 Hz sine bursts) | Band energy attenuated ≥ 20 dB at α_min; < 1.5 Hz and clean signals unaffected within 0.1° |
| Banked-turn kinematics | 25° bank at 230 m/s yields 1.14°/s yaw; horizon counter-roll ≈ 25° within slew clamp |
| IPD Vernier noise | ±0.5 mm repeatability; out-of-range 51/79 mm clamped/rejected; 0.5 m vergence error projected ≤ 1 px |
| CC/CV schedule | Peak input ≤ 57 W; current ≤ 1.5C; terminate at ≤ 0.05C; charge disabled < 0 °C / paused at battery 45 °C |
| Thermal hysteresis | skin 40 °C → 90 Hz; 44 °C → 72 Hz; 47.5 °C → critical; exits 37 / 40.5 / 44 °C + dwell; 120 Hz only S0 + 300 s |
| Burn-in stress model | `#000000` adds zero stress; compensation never exceeds 1.15×; blue channel ages faster; static chrome shifts ±2 px |
| Checkpoint A/B | Power cut during write leaves previous valid generation; CRC/GCM tamper rejected; destructive commands not replayed |
| Vault lockout | Counter persists reboot; failures 5–9 → 30 s lockout, 10+ → 5 min; successful primary credential resets |
| Camera LED interlock | LED open/short simulation blocks all frames within 50 ms; app release powers rail off; Guest cannot open |
| Guest wipe | Keys zeroized, tmpfs unmounted, clipboard/caches cleared, owner vault never mounted; wipe on all triggers |
| Backup exclusion | Inject secret-like fields into every record type → export fails closed or tombstones; header contains no secrets; tampered header/chunk/counter rejected |
| Lock confirmation | Command ack without state report never shows `Locked ✓`; timeout shows `Unknown`; unlock requires biometric + 2-step |
| LAN requests | Replayed nonce rejected (120 s cache); any bit flip fails HMAC-SHA256; timestamp outside ±30 s rejected; 5 wrong PINs lock 60 s; non-LAN peer rejected |
| Beam guard | Blocked schemes, `user@host`, mixed-script IDN, private IP on public web beams, replayed/expired beam; LAN payloads (Wi-Fi/SSH/Moonlight) redact secrets and require explicit confirm; no auto-open |
| Recipe scale | 4→6 servings ×1.5 exact; volume↔mass without density asks; eggs half-round warn; rational arithmetic no drift |
| Solar glare | Known date/lat/lon sun vector matches NOAA within ~1°; gamma thresholds map to advisory levels; no direct sun at night |
| GTFS-RT | SKIPPED trips removed; delay applied; stale > 60 s labeled; ETag 304 keeps cache |

### 8.3 Privacy & security acceptance criteria

- [ ] No raw RGB, mic audio, biometric template, PNR, OAuth token or pairing key appears in logs, analytics, crash reports or backups.
- [ ] Every secret exclusion path is covered by a fail-closed test; bundle header contains zero secret-shaped strings.
- [ ] Camera cannot produce a frame without hardware LED confirmation; fault latches camera off.
- [ ] Guest Demo cannot reach owner vault, accounts, LAN smart home, BLE pairing, backup, camera or mic; auto-wipe verified on all triggers.
- [ ] Vault auto-locks on idle timeout (60 s default), deep-sleep lock (5 min off-head), lock press and reboot; DEKs zeroized.
- [ ] Lock/unlock never displays success without verified device state; voice cannot bypass confirmation.
- [ ] Companion LAN pairing requires the on-glasses 6-digit PIN and HMAC-SHA256 request signatures; session closes on lock/profile switch/Guest/revocation.
- [ ] QR/deep link always shows preview; phishing guard blocks embedded-credential URLs, non-HTTPS web schemes, mixed-script IDNs and private-IP public links; LAN payloads redact secrets.
- [ ] Public-transit Bose cap enforces ≤ 55 dBA at 0.5 m and suppresses spoken sensitive notifications; override requires biometric confirmation.
- [ ] Backup restore validates signature, GCM tags, schema bounds and monotonic rollback counter before activation.

### 8.4 Hardware and protocol conformance checklist

- [ ] All UI surfaces respect **70° FOV**, **54° × 34°** comfort cone, **32 PPD**, **1920 × 1200** per eye and additive `#000000` transparency.
- [ ] Refresh requests stay within **120 / 90 / 72 Hz** and obey `ComputePuckPowerGovernor` thermal caps with **3 °C hysteresis**.
- [ ] Brightness never exceeds **1050 nits**; electrochromic levels are exactly **0–5**, auto/manual consistent with `AmbientLuxDimmerEngine`.
- [ ] Stabilizer, companion, HUD and voice budgets include **X1S 3 ms** MTP and the **48 TOPS** on-device NPU path.
- [ ] Battery math uses **4,455 mAh / 34.84 Wh** and **57W USB-C PD**; vesting reserves and taper documented in UI.
- [ ] RGB camera always pairs with **privacy LED**; **Bose open-ear** vs **LE Audio LC3** routing is explicit and never dual-routes.
- [ ] **24 commands / 5 modes** unchanged; Wave 9 features are overlays, plugins or companion transports. `Travel Mode` is not a sixth protocol mode.
- [ ] Guest Demo, backup bundles and public-transit policies pass the zero-secret test suite and documentation 100% matches `SPECS_XREAL_AURA.md` and `ARCHITECTURE.md`.

---

## Glossary

| Term | Meaning |
| :--- | :--- |
| **Additive optics** | The Micro-OLEDs add light to the real world; black pixels emit nothing and are transparent |
| **BCBP** | IATA Resolution 792 Bar Coded Boarding Pass (`M1` format, PDF417/Aztec barcode) |
| **CC/CV** | Constant-current / constant-voltage Li-ion charging profile |
| **Cant** | Track superelevation in a train curve; the rail equivalent of aircraft bank |
| **DoD** | Depth of discharge — fraction of pack energy usable before reserve |
| **Escapement-safe** | Guest/Guest-demo state that cannot leak or persist owner data |
| **LC3** | Low Complexity Communication Codec used by Bluetooth LE Audio |
| **PPD** | Pixels per degree; 32 PPD at the 1920 × 1200 70° Aura display |
| **Schmitt hysteresis** | Two-threshold state machine that prevents oscillating between adjacent levels |
| **HMAC-SHA256** | Hash-based message authentication code signing every companion LAN request; constant-time verify with a 30 s timestamp window and 120 s nonce replay cache |
| **Troland** | Retinal illuminance unit `T = L (cd/m²) × A_pupil (mm²)` |

---

*Wave 9 · W9-20 · Blood Aura — Travel, Smart Home, Multi-Device & Biometric Privacy Suite. Every constant in this guide is grounded in [SPECS_XREAL_AURA.md](SPECS_XREAL_AURA.md), [ARCHITECTURE.md](ARCHITECTURE.md), and the shared 24-command protocol.*
