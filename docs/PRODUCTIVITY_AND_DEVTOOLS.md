# Blood Aura — Pro Productivity, 5-Monitor Remote Desktop & Spatial DevTools Suite

> **Wave 8 · Agent W8-20 · Spec `PRODUCTIVITY_AND_DEVTOOLS.md`**
> Authoritative engineering and user specification for the Wave 8 productivity, remote-desktop and developer-tooling subsystems. Every constant in this document is anchored to the XREAL Aura hardware profile in [SPECS_XREAL_AURA.md](SPECS_XREAL_AURA.md), the module map in [ARCHITECTURE.md](ARCHITECTURE.md), the 24-command protocol in [aura_commands.json](../shared/protocol/aura_commands.json), and the Kotlin implementations under `android/feature-workspace/.../productivity/` and `.../devtools/`.

---

## 0. Hardware & Protocol Anchors

These constants are non-negotiable and recur in every subsystem below.

| Anchor | Value | Engineering Consequence |
| :--- | :--- | :--- |
| **Display** | Dual Sony Micro-OLED, **1920 × 1200** per eye (4.61M px total) | Native per-eye render target; 120×36 terminal grid maps 1:1 (16 × 33.33 px cells) |
| **Sharpness** | **32 PPD** | Fine code, diffs, terminal glyphs and LaTeX render crisply; minimum body size enforced |
| **FOV** | **70°** diagonal, X Prism optical see-through | Per-eye angular field ≈ 59.4° × 37.1°; active chrome lives in the center `54° × 34°` comfort cone |
| **Refresh** | **120 Hz** (8.33 ms budget); 72 / 90 / 120 Hz selectable | Command Center defaults to 90 Hz; Focus Pod 90 Hz; Hyper Gaming unlocks 120 Hz |
| **Brightness** | Up to **1050 nits** peak, 100% sRGB, ΔE < 3 | Daylight legibility headroom; dark-room sessions lower brightness to avoid halation |
| **Blend Mode** | **Additive light** — pure black `#000000` renders **transparent** | No opaque backdrops, no drop shadows; use luminous 1.5dp rims and glyph-only emission |
| **Electrochromic Dimming** | **5-level electrochromic dimming** (`0–5`, manual & auto) | `0` Clear Passthrough, `1` Light Tint, `2` Command Center, `3` Focus, `4` Gaming, `5` Cinema Blackout |
| **Glasses Co-Processor** | **XREAL X1S**, **3 ms** motion-to-photon | Fixed 3 ms term in every input/gaze/teleprompter latency budget; anchor reprojection |
| **Compute Puck** | Snapdragon Reality Elite, **48 TOPS** NPU, 12/16 GB RAM, 256/512 GB UFS 4.0, 265 g, active cooling | 12+ concurrent spatial apps; runs Remote Desktop decode, NeuTTS Mini 1, Whisper STT and XR HUDs simultaneously |
| **Battery & Power** | **4,455 mAh / 34.84 Wh**, 57 W PD | Energy budgets below; off-FOV hibernation and peripheral stream pausing preserve battery |
| **Cameras & Tracking** | 2 corner SLAM/hand cameras + 1 RGB camera with privacy LED; **26-joint** hand tracking | 6DoF room anchors for Kanban; teleprompter never turns on RGB without explicit recording consent + LED |
| **Input Modalities** | Bare hands, Puck capacitive touchpad, 4-mic voice, BT 5.3 keyboard/mouse/gamepad, fingerprint power button | Hands-first gestures plus precision keyboard/pointer for terminal, code and spreadsheets |
| **Audio** | Open-ear Bose EQ spatial speakers + 4-mic beamforming array | Per-window spatial audio, voice briefs, quick-capture dictation, meeting alerts |
| **Connectivity** | Wi-Fi 6E, BT 5.3, GNSS, USB-C DP Alt Mode | Wi-Fi 6E 6 GHz margin for multi-monitor streams; LAN clipboard stays on the local subnet |
| **On-Device Voice** | **NeuTTS Mini 1** (~80 MB Q8_0 GGUF, ~47 ms TTFA CPU, 24 kHz PCM) | PR/CI briefs, calendar callouts, document narration — zero cloud dependency |
| **Protocol Surface** | **24 commands**, **5 spatial modes** | All Wave 8 features compile down to existing commands; no new wire commands |

### 0.1 The five spatial modes (existing protocol)

| Mode ID | Label | Default Dimming | Target Refresh | Curvature | Wave 8 Role |
| :--- | :--- | :---: | :---: | :---: | :--- |
| `command_center` | Command Center | `2` | 90 Hz | 24° | Default for remote desktop, tiling WM, terminal, GitHub, API workbench, logcat, docs, kanban |
| `imax_cinema` | IMAX Cinema | `5` | 90 Hz | 42° | Not used for work; cinema break / demo playback |
| `hyper_gaming` | Hyper Gaming | `4` | 120 Hz | 30° | Dev Inspector HUD during 120 Hz frame pacing tests |
| `focus_pod` | Focus Pod | `3` | 90 Hz | 12° | Deep Work Pomodoro, teleprompter, single-window Monocle, distraction shield |
| `spatial_party` | Spatial Sandbox | `1` | 90 Hz | 18° | Quick Capture on the move, shared LAN clipboard with guests, low-dimming passthrough |

### 0.2 Additive-optics contract for every productivity surface

1. **Black is clear air.** Every panel, HUD, card, diff row, code block and terminal cell defaults to a `#000000` background that emits nothing. Background tints are capped at **≤ 12% emission** and only for transient selection/hover states.
2. **Rim, don't shadow.** Separate overlapping panels with `1.5dp` luminous rim strokes (`#FF3B5C`, `#38BDF8`, `#34D399`, `#F5B942`, `#A78BFA`, `#F8FAFC`). No drop shadows, no opaque modal scrims.
3. **Glyph-first legibility.** Text is emitted at full contrast; large translucent cards are forbidden because additive light over a bright real room washes out mid-tones. In bright rooms raise display brightness (up to **1050 nits**) and dimming level `3–5`, and raise type size instead of adding panel opacity.
4. **Center-weighted ergonomics.** Focused headers, terminal prompts, diff selections and voice captions stay inside the central **54° × 34°** comfort cone. Peripheral dashboards live at `18°–42°` yaw so the user glances without neck strain.
5. **No white pages.** Document Reader, diff viewer and API responses never emit a full-page white rectangle; light themes are replaced by high-contrast paper-dark or transparent ink themes.
6. **Emissive text does not light your face.** Because the Micro-OLEDs add light toward the eye only, teleprompter and night-reading text remains invisible to webcams and people facing you — a core privacy and eye-contact advantage.

### 0.3 Angular typography & target vocabulary (32 PPD)

| Token | Angular size | Pixels @ 32 PPD | Use |
| :--- | :---: | :---: | :--- |
| Micro label / pill | 0.35° | 11–12 px | Status pills, diff line numbers, metadata |
| Caption | 0.50° | 16 px | Terminal cell advance, tags, timestamps |
| Body / code | 0.70°–0.80° | 22–26 px | Reader body, API response, diff lines, terminal glyph |
| HUD numeral | 1.00°–1.25° | 32–40 px | FPS, timer ring, countdown |
| Teleprompter word | 1.30°–1.80° | 42–58 px | Current spoken word in the narrow column |
| Minimum pinch target | 1.80° | ≥ 58 px | Buttons, pane splitters, card handles |

### 0.4 Per-eye angular math used throughout this document

The dual 1920 × 1200 (16:10) panels with a **70° diagonal FOV** span approximately **59.4° horizontally × 37.1° vertically** per eye, giving `1920 / 59.4 ≈ 32.3` and `1200 / 37.1 ≈ 32.3` — the **32 PPD** rating. The `54° × 34°` comfort cone therefore covers roughly **87–92%** of each eye's angular axis and is the hard boundary for sustained reading and typing. A 360° carousel ring lets additional panels wait outside the FOV without competing for pixels.

### 0.5 Master performance & latency budgets

| Path | Budget | Owner |
| :--- | ---: | :--- |
| Frame budget @ 120 Hz / 90 Hz / 72 Hz | **8.33 ms** / **11.11 ms** / **13.89 ms** | Render pipeline |
| X1S display stabilization (fixed term) | **3.0 ms** | XREAL X1S |
| Gaze ray → hover highlight | ≤ **16 ms** (≤ 1 frame at 60 Hz sampling + 3 ms X1S) | Gaze pipeline |
| Gaze dwell → cursor teleport commit | **250 ms** dwell + one pinch frame | `RemoteMultiMonitorClient` |
| Remote desktop glass-to-host input (Wi-Fi 6E LAN) | **20–35 ms** typical (transport RTT 2–8 ms) | Host agent |
| Terminal keystroke echo (SSH LAN) | **12–30 ms**; local PTY < 8 ms | `SpatialTerminalEmulator` |
| Tiling relayout solve (≤ 12 windows) | ≤ **0.6 ms** (pure angular solver, no allocations after warmup) | `SpatialTilingWindowManager` |
| Inspector frame sample (`recordFrame`) | **0 allocations**, < 5 µs | `SpatialDevInspectorHud` |
| NeuTTS voice brief TTFA (CPU, Q8_0) | ~**47 ms** | NeuTTS Mini 1 |
| 20-20-20 eye-rest fade (out / in) | 250 ms / 300 ms | `DeepWorkPomodoroEngine` |
| Clipboard secret auto-wipe | **30 s** hard limit | `LanClipboardSync` |

---

## 1. 5-Monitor Remote Desktop & Gaze-Cursor Teleport (`RemoteMultiMonitorClient`)

`RemoteMultiMonitorClient` turns Aura into a wireless multi-monitor workstation for macOS, Linux and Windows hosts. A tiny host agent creates up to **5 virtual displays**, mirrors each one as an independent low-latency video stream, and injects absolute pointer/keyboard input back into the host operating system. The glasses render each monitor as a curved floating panel placed on Aura's cylindrical workspace arc.

### 1.1 Architecture

```mermaid
flowchart LR
    subgraph HOST["Host machine · macOS / Windows / Linux"]
        VD["Virtual displays 1–5<br/>Dual 4K · Triple Dev · Quad Trader · Command Bridge"]
        CAP["Per-monitor capture + encode<br/>4:4:4 AV1 / HEVC / H.264"]
        INJ["Absolute pointer + keyboard injection<br/>HID digitizer / SendInput / CGEvent / uinput"]
        VD --> CAP
    end
    subgraph AURA["XREAL Aura · Compute Puck"]
        LINK["QUIC / WebRTC transport<br/>TLS 1.3 · per-monitor streams + control channel"]
        DEC["Hardware decode · visible monitors only"]
        ALLOC["Gaze-focused bitrate allocator<br/>60% focused / 40% peripheral"]
        PANELS["Curved spatial monitor panels<br/>70° FOV · 32 PPD"]
        GAZE["Gaze ray + 250 ms dwell<br/>gaze-cursor teleport"]
        WARP["Mixed landscape/portrait cursor warp<br/>DPI + rotation transform"]
        INPUT["Pinch / puck / BT 5.3 keyboard & mouse"]
        DEC --> PANELS
        PANELS --> GAZE --> WARP
        INPUT --> WARP
    end
    CAP -->|"video streams"| LINK --> DEC
    ALLOC -.->|"target bitrate + IDR requests"| CAP
    WARP -->|"normalized pointer · keys · scroll"| LINK --> INJ
```

### 1.2 Host agents & transport

| Host OS | Virtual display creation | Capture & encode | Input injection | Notes |
| :--- | :--- | :--- | :--- | :--- |
| **macOS 14+** | CoreGraphics virtual display | ScreenCaptureKit → VideoToolbox (HEVC / H.264) | `CGEventPost` absolute mouse + keyboard | Menu-bar agent; one-time Screen Recording + Accessibility grants |
| **Windows 10/11** | IddCx indirect display driver | Windows.Graphics.Capture or DXGI Desktop Duplication → Media Foundation / NVENC / AMF / QSV | `SendInput` absolute move + Unicode keyboard | Virtual displays appear as real monitors in Display Settings |
| **Linux** | wlroots virtual output (Wayland) or XRandR virtual monitor (X11) | PipeWire xdg-desktop-portal ScreenCast or X11 capture → VAAPI / NVENC | `uinput` / evdev virtual pointer + keyboard | Wayland compositor must expose virtual-pointer protocol |

- **Transport:** QUIC (UDP, TLS 1.3) preferred on Wi-Fi 6E; WebRTC fallback for browser-based hosts. One video track per monitor plus a reliable control data channel for input, clipboard and resize events.
- **Pairing:** host displays a one-time 8-digit pairing code; Aura confirms and pins the host certificate fingerprint in the Keystore-backed credential vault. Subsequent sessions use mutual TLS without user interaction. No port forwarding or cloud relay.
- **Codec policy for text:** AV1 screen-content tools or HEVC with **4:4:4 RGB/grayscale** for the focused monitor; 4:2:0 permitted for peripheral motion-heavy screens. No temporal chroma subsampling on active text.
- **Security:** bind agent to LAN interfaces only, require mTLS, reject unpaired peers, and never persist typed input or screen frames beyond volatile decode buffers. Clipboard crosses between host and Aura only via the opt-in bridge described in Section 7.5 (`LanClipboardSync` or host-bridged clipboard with redaction).

### 1.3 Virtual display topologies

| Preset ID | Monitors | Native resolution & orientation | Virtual canvas | Aura mounting | Target bitrate | Use case |
| :--- | :---: | :--- | :--- | :--- | :---: | :--- |
| `dual_4k` | 2 | 2 × 3840 × 2160 landscape 16:9 | 7680 × 2160 | Side-by-side, yaw ±14° at 1.8 m, 12° curvature | 50–80 Mbps | Writing + reference, laptop replacement |
| `triple_dev` | 3 | 3 × 2560 × 1600 landscape 16:10 | 7680 × 1600 | −26° / 0° / +26° on 24° arc at 1.9 m | 70–110 Mbps | IDE + browser preview + docs/terminal |
| `quad_trader` | 4 | 4 × 1440 × 2560 portrait 9:16 | 4-column arc, declared per-monitor rects | −30° / −10° / +10° / +30° on 24° arc at 2.0 m | 70–110 Mbps | Charts, order books, watchlists, news |
| `command_bridge_5` | 5 | Center 3840 × 2160 landscape; 2 × 1440 × 2560 portrait inner flanks; 2 × 2560 × 1440 landscape outer flanks | Independent virtual displays placed left→right | Center 0° (26° wide), inners ±17° (14° wide), outers ±36° (20° wide) on 30° arc at 2.0 m | 90–150 Mbps | 5-monitor command bridge with off-FOV outer flanks |

> **Why the outer bridge displays park at ±36°:** the 70° diagonal FOV cannot show five readable monitors at once. The center and inner flanks occupy the `54° × 34°` comfort cone (`26° + 14° + 14° + gaps ≈ 56°`); the outer two live in the peripheral arc and wake on a natural 18° head turn. Off-FOV surfaces are hibernated, keeping only the focused + adjacent monitors decoded.

**Panel geometry rules for `RemoteMultiMonitorClient`:**

| Slot | Yaw | Angular width | Radius | Panel behavior |
| :--- | :---: | :---: | :---: | :--- |
| Center | 0° | 26° | 2.0 m | Always active, 60% bitrate, full framerate |
| Inner flanks | ±17° | 14° | 2.0 m | Active at reduced resolution/fps, glanceable |
| Outer flanks | ±36° | 20° | 2.0 m | Peripheral; wakes when head yaw > 18° or gaze dwell 250 ms; hibernated otherwise |
| Portrait inner | ±17° | 14° (portrait aspect) | 2.0 m | Rotated 90°; cursor layer uses portrait transform |

### 1.4 Gaze-focused 60% bitrate allocation

Each monitor is encoded independently so the allocator can shift bandwidth without re-encoding an entire desktop. The focused monitor always receives **60%** of the session bitrate envelope `B`; the remaining **40%** is split across visible non-focused monitors by a visibility weight.

- `B = min(profile_cap, measured_goodput × 0.75)` sampled every 1 s with EWMA smoothing; floor 15 Mbps for the bridge profiles.
- **Focus selection:** gaze ray hit + 250 ms dwell, explicit `focus_window`/pinch, or a voice command. Release hysteresis is 400 ms to prevent flapping when glancing.
- **Visibility weight** for peripheral monitors: `w_i = cos(offAxisAngle) × recencyFactor × motionFactor`, clamped to `[0.15, 1.0]`. A recently focused monitor keeps a 1.25× boost for 10 s.
- **Floor and ceiling:** each streaming peripheral receives at least 4% of `B` (renormalized if four peripherals are active); the focused monitor never drops below **60% of `B`** while `B ≥ 40 Mbps`. Below 40 Mbps the client enters **Survival Mode**: focused monitor keeps 50%, peripheral framerate drops to 10 fps, peripheral resolution scales to 0.5×, and a HUD pill reports `FOCUS-BIAS · REDUCED`.
- **Focus switch sequence:** request an IDR keyframe from the new focused monitor immediately; crossfade bitrate budgets over 400 ms; return the previous monitor to its weighted share after 400 ms hysteresis.

| Monitor | Role when `B = 100 Mbps` | Share | Allocation | Stream quality |
| :--- | :--- | :---: | :---: | :--- |
| Center 4K | Focused | 60% | 60 Mbps | Native 3840×2160, 60 fps, 4:4:4 |
| Inner left portrait | Adjacent | 14% | 14 Mbps | 0.75× linear, 30 fps, 4:2:0 |
| Inner right portrait | Adjacent | 10% | 10 Mbps | 0.75× linear, 30 fps, 4:2:0 |
| Outer left landscape | Peripheral | 8% | 8 Mbps | 0.5× linear, 15–24 fps |
| Outer right landscape | Peripheral | 8% | 8 Mbps | 0.5× linear, 15–24 fps |

```kotlin
// Gaze-focused allocation envelope: 60% to focused display, 40% weighted to the rest.
fun allocateBitrates(
    totalMbps: Float,
    focusedId: String,
    visible: List<MonitorWeight>,
): Map<String, Float> {
    if (visible.isEmpty()) return emptyMap()
    val out = mutableMapOf<String, Float>()
    val focusShare = totalMbps * 0.60f
    out[focusedId] = focusShare
    val rest = totalMbps - focusShare
    val others = visible.filter { it.id != focusedId }
    val weightSum = others.sumOf { it.weight.toDouble() }.toFloat().coerceAtLeast(1e-4f)
    val floor = totalMbps * 0.04f
    for (m in others) {
        val weighted = rest * (m.weight / weightSum)
        out[m.id] = weighted.coerceAtLeast(floor)
    }
    // Renormalize floods if floors exceed the peripheral envelope.
    val overflow = out.filterKeys { it != focusedId }.values.sum() - rest
    if (overflow > 0f) {
        val othersSum = out.filterKeys { it != focusedId }.values.sum().coerceAtLeast(1e-4f)
        for (m in others) {
            val current = out.getValue(m.id)
            out[m.id] = current - overflow * (current / othersSum)
        }
    }
    return out
}
```

**Per-monitor encode tiers:**

| Tier | Trigger | Resolution scale | FPS | Color | Codec behavior |
| :--- | :--- | :---: | :---: | :---: | :--- |
| Focused | Gaze dwell / explicit focus | 1.0× native | 60 (capped by host display) | 4:4:4 | QP tuned for text, IDR on focus switch |
| Visible peripheral | Inside 70° FOV, not focused | 0.75× linear | 30 | 4:2:0 | Temporal scalability allowed |
| Edge peripheral | Outer bridge flanks | 0.5× linear | 15–24 | 4:2:0 | Dynamic iframe interval 2 s |
| Off-FOV hibernated | Head yaw beyond ±42° | Stream paused | 0 | — | Zero bitrate; decode surface released; IDR on wake |

### 1.5 Gaze-cursor teleport & mixed landscape/portrait cursor warp

Moving a pointer across five monitors with a trackpad is slow. Aura decouples **where the cursor is** from **where the eyes look**:

1. The X1S-stabilized gaze ray intersects each monitor panel's curved quad (or cylinder patch) and reports `(monitorId, u, v)` in `[0,1]²`.
2. Hovering a monitor for **250 ms** draws a luminous focus ring around that panel edge and shows the target monitor's name pill (`DEV-2 · 1440×2560 · PORTRAIT`).
3. A **pinch** while highlighted commits **cursor teleport**: Aura warps the OS cursor to `(u, v)` on that monitor and moves spatial keyboard focus there. A pinch on the focused monitor acts as a normal click at the existing cursor position instead.
4. A physical mouse or Puck hover updates the cursor continuously; gaze only controls teleport and panel focus, so accidental glances never click or steal focus.

**Coordinate transform chain:**

`panel UV (u,v)` → `monitor-local pixels` (apply rotation + DPI scale) → `host absolute coordinates` (normalized 0…65535 HID digitizer or agent `SendInput`/`CGEventPost`/uinput call) → OS routes to the target monitor's virtual display.

| Monitor mode | Rotation | Local pixel mapping (from panel UV) | Cursor render note |
| :--- | :---: | :--- | :--- |
| Landscape | 0° | `x = u·W·s`, `y = v·H·s` | Pointer rendered at constant **0.75°** (24 px @ 32 PPD) |
| Portrait 90° CW | 90° | `x = (1 − v)·W·s`, `y = u·H·s` | Cursor is rotated with the panel so screen axes stay truthful |
| Portrait 270° | 270° | `x = v·H·s`, `y = (1 − u)·W·s` | Same constant angular size |
| HiDPI / Retina | 0/90/270 | Work in points; multiply by scale `s` (1× / 1.5× / 2×) for pixel injection | Cursor angular size unchanged; velocity gain normalized per monitor |

- **Mixed-DPI velocity:** pointer angular speed is matched across monitors so a 400 px sweep on a 1× display feels the same angular distance as a 800 px sweep on a 2× display.
- **Edge portal:** when two panels share a physical angular edge with a gap ≤ 1.2°, the cursor crosses naturally by continuous motion. When panels are separated by parked slots, hovering the shared virtual desktop edge for 180 ms shows a portal chevron and a pinch/click warps to the adjacent display's matching edge.
- **Portrait rotation consistency:** the host agent declares each virtual display's `rotationDeg`, `scale`, `widthPx`, `heightPx`, and `desktopOrigin`; Aura and the agent both use the same clockwise convention so a cursor click on line 12 of a portrait charter lands on line 12, never mirrored.
- **Cursor legibility:** cursor is drawn in `#F8FAFC` with a `#38BDF8` 1.5dp rim; on peripheral monitors it renders at 55% luminance until hovered to reduce distraction.

### 1.6 Workflow: connecting a 5-monitor command bridge

1. Install/start the Blood Aura Host Agent on the Mac/Linux/Windows workstation (LAN only).
2. On Aura: `switch_mode(mode="command_center")` → open **Remote Desktop** → **Pair host**; enter the 8-digit one-time code shown by the agent. Verify the certificate fingerprint on both screens.
3. Choose topology `command_bridge_5`; the agent creates five virtual displays and sends their EDID modes. Confirm host display resolution is native and refresh 60 Hz.
4. `arrange_workspace(layout="panoramic_arc", curvatureDeg=30)` positions the five panels on the 2.0 m cylinder; center `DEV-CENTER` opens focused with the inner portrait flanks inside the comfort cone and the two outer landscape flanks parked at ±36°.
5. Open your IDE on the center panel, terminals on the inner left, documentation on the inner right, and monitoring/browser on the outer flanks.
6. Glance at a panel, then pinch to teleport the cursor and focus it; head-turn 18° to wake an outer flank. Confirm the HUD shows `REMOTE · 5 DISPLAYS · FOCUS 60% · 100 Mbps`.
7. Save the layout: `save_workspace_snapshot(name="command bridge")`.

### 1.7 Troubleshooting (remote desktop)

| Symptom | Likely cause | Fix |
| :--- | :--- | :--- |
| Text looks soft on center monitor | Codec fell back to 4:2:0 or 0.75× scale | Confirm focused monitor is highlighted; close peripheral streams; ensure `B ≥ 60 Mbps`; keep host on 6 GHz |
| Cursor lands on wrong spot on portrait monitor | Rotation convention mismatch / stale scale | Re-run host agent pairing; verify portrait rotation 90° vs 270° and DPI scale in agent settings |
| Focus ring flickers when glancing | Gaze dwell threshold too low or competing panels overlap | Use `arrange_workspace` for zero-overlap layout; keep dwell at 250 ms; reduce panel curve overlap |
| Outer flank is black | Off-FOV hibernation active | Turn head toward it (18° threshold) or focus it via gaze dwell; check head tracking isn't paused |
| Bitrate drops to Survival Mode | Congested Wi-Fi or host encoder ceiling | Move to 6 GHz, reduce outer flank FPS, cap host to 80 Mbps, wire host to router |
| Input lag spikes | 2.4 GHz interference / host CPU saturated | Switch to 5/6 GHz, disable wallpaper animations on host, use hardware encoder (NVENC/VideoToolbox/VAAPI) |
| Host not discovered | mDNS blocked / agent bound elsewhere | Allow agent through host firewall on local subnet; enter host IP manually; confirm both on same VLAN |

---

## 2. 3D Spatial Tiling Window Manager (`SpatialTilingWindowManager`)

`SpatialTilingWindowManager` organizes mixed Android apps, web panels, remote displays, terminal panes and HUD widgets on Aura's **cylindrical workspace** with a mathematical **zero-overlap guarantee** and a non-destructive **Monocle zoom**. It complements the existing `SpatialWindowManager` layout solvers rather than replacing them: every tiling result is emitted as panel anchors and compiled into existing `arrange_workspace` / `move_resize_window` / `focus_window` protocol commands.

### 2.1 Cylindrical geometry & comfort cone

```
                70° diagonal FOV  ·  per-eye angular field ≈ 59.4° × 37.1°
        ┌──────────────────────── 54° × 34° comfort cone ────────────────────────┐
        │      yaw −27°                   0°                     yaw +27°         │
        │   ┌──────────┐          ┌───────────────┐            ┌──────────┐       │
        │   │  AUX L   │          │   PRIMARY     │            │  AUX R   │       │
        │   └──────────┘          └───────────────┘            └──────────┘       │
        └─────────────────────────────────────────────────────────────────────────┘
   peripheral arc 18°–42°      panels sit on a cylinder radius R (default 1.8 m)
```

| Parameter | Value | Rationale |
| :--- | :--- | :--- |
| Cylinder radius `R` | Default **1.8 m** (`1.4–2.4 m` allowed) | Panels at 1.8 m subtend comfortable text widths; never closer than 1.2 m for sustained work |
| Comfort cone | **54° × 34°** (`±27°` yaw × `±17°` pitch) | Headers, focused editor, prompt stay here |
| Peripheral placement | `±18°` to `±42°` yaw | Auxiliary monitors and HUD pills; glance, don't crane |
| Minimum panel gap | **0.8°** (default **1.2°**) | Luminous rims never touch or overlap; readable separation at 32 PPD |
| Default row pitch | Primary `0°`; upper row `+14°`; lower row `−12°` | Fits two vertical tiers in `34°` comfort cone |
| Arc width | `w = R · Δθ_rad`; chord `c = 2R·sin(Δθ/2)` | Used for panel surface meshes and curvature |
| Max tiled panes per arc | 8 (Monocle applies beyond that) | Keeps minimum pane angular width ≥ 8° |

**Zero-overlap invariant:** the solver represents every leaf as an angular rectangle `{ yawMin, yawMax, pitchMin, pitchMax }`. After solving, it validates that every pair of rectangles has an empty intersection once expanded by the minimum gap. If a requested ratio would violate the minimum pane width, the ratio is clamped and the overflow is pushed to the stack; if a free ring slot is needed, the panel parks at the nearest slot on the 360° carousel and hibernates.

### 2.2 Layout solvers

| Layout | Algorithm | Parameters | Best for |
| :--- | :--- | :--- | :--- |
| **Master-Stack** | Master pane takes golden-ratio share of usable arc; remaining windows stack/tab vertically on the right (or mirrored left) | `masterRatio = 0.618` (clamped `0.45–0.75`), stack max 4 visible tabs | Coding with one editor + terminal/browser stack |
| **BSP Binary Split** | Recursive binary partition; each split axis chosen by the longer angular extent (or explicit horizontal/vertical), ratio 0.5 by default | `splitRatio = 0.5`, `minLeafAngle = 8°`, alternating axis heuristic | Complex 4–8 pane debugging layouts |
| **Panoramic Columns** | Equal-width vertical columns distributed across the user's chosen arc (`18°–42°`), one primary card per column with optional vertical stack | `columns = 1..5`, `arcDeg = 24–42`, `gap = 1.2°` | Monitor-like workflow, trading dashboards, side-by-side docs |
| **Auto-Grid** | Chooses `cols × rows` from window count, merges last cell if odd, adapts curvature to columns | See table below | Quick "tile everything" command |
| **Monocle (zoom)** | Focused leaf expands to the full usable cone and moves closer (`R × 0.78`), non-focused leaves dim to 20% emission and stop hit-testing | `zoomRadiusFactor = 0.78`, animation 200 ms ease-out | Deep reading, terminal focus, single-editor flow; preserves tree |

**Auto-Grid mapping:**

| Window count | Grid | Notes |
| :---: | :---: | :--- |
| 1 | 1 × 1 | Full cone, optional Monocle |
| 2 | 2 × 1 | Side-by-side on 18° curvature |
| 3 | 3 × 1 | Panoramic triple; 24° arc |
| 4 | 2 × 2 | 2×2 on 24° arc |
| 5 | 3 × 2 | Bottom-right spans last 2 columns |
| 6 | 3 × 2 | 24–30° arc |
| 7–8 | 4 × 2 | 30° arc; minimum leaf ≈ 11° |
| 9+ | 3 × 3 or Monocle | 9 panes → 3×3; beyond 9 park overflow in carousel ring |

```mermaid
stateDiagram-v2
    [*] --> Tiled
    Tiled --> Tiled: open / close / swap / resize
    Tiled --> Monocle: pinch-hold 600 ms or focus_window(monocle)
    Monocle --> Monocle: focus another pane
    Monocle --> Tiled: pinch-hold again / Esc / open_app
    Tiled --> Parked: wrist flick / off-FOV > 42°
    Parked --> Tiled: head turn or gaze wake
    Tiled --> Hibernated: surface outside 70° FOV
    Hibernated --> Tiled: head yaw within 30° for 120 ms
```

**Monocle rules:**

- The layout tree is never mutated by Monocle; it stores `previousAnchors`, expands the focused leaf to fill the usable comfort cone at `R × 0.78` (≈ 1.4 m for R = 1.8 m), and keeps the top bar at the top edge of the cone.
- Non-focused panels fade to **20% emission** with a single rim tick in the peripheral arc; they receive no hit-test events and no gaze clicks.
- Exit restores exact previous anchors in ≤ 200 ms; if a new app opened during Monocle, the tree inserts it beside the previously focused leaf.
- **Adaptive curvature:** Auto-Grid selects `0°` for 1 pane, `12°–18°` for 2, `24°` for 3–4, `30°` for 5–6, `36°–42°` for 7–8; Panoramic Columns uses the mode curvature unless overridden by two-hand twist.

### 2.3 Gestures & protocol mapping

| Action | Hands-first gesture | Puck / keyboard | Existing protocol command |
| :--- | :--- | :--- | :--- |
| Move / swap pane | Pinch + drag top bar to another slot | Drag title bar; `Alt+Shift+Arrow` | `move_resize_window` / `arrange_workspace` |
| Resize split | Two-hand pinch + pull on the split gutter | Touchpad two-finger drag | `move_resize_window` |
| Change curvature | Two-hand pinch + twist panel edges | `[` / `]` | `arrange_workspace(curvatureDeg=…)` |
| Focus pane | Gaze + pinch | Click; `Alt+Tab` cycle within tiling group | `focus_window` |
| Toggle Monocle | Pinch-hold 600 ms | Double-click gutter or `F11` | `focus_window(monocle=true)` |
| Park / close | Wrist flick down; wrist flick up closes with 500 ms undo toast | Swipe down / `Ctrl+W` | `close_app` / snapshot park |
| Auto-tile all | Palm-up wheel → **Tile All** | `Super+T` chord via BT keyboard | `arrange_workspace(layout="auto_grid")` |
| Save / restore | Voice "save workspace …" | — | `save_workspace_snapshot` / `load_workspace_snapshot` |

### 2.4 Off-FOV thermal hibernation

When a panel's angular bounding box leaves the head-forward frustum expanded by 10° (i.e., entirely beyond ~42° yaw or ~22° pitch), the tiling manager hibernates its surface: the Android app/web view stops rendering, the remote stream for that monitor pauses, and the panel anchor is kept in the tree. A head turn that brings the panel within 30° of forward for 120 ms wakes it with a pre-warmed surface. This keeps the Snapdragon Reality Elite cool during long 12-app sessions and is the reason a 5-monitor bridge can run on a 4,455 mAh / 34.84 Wh battery.

### 2.5 Tiling workflow & quick checks

1. Open your working set: editor, 2 terminals, browser, docs, remote display.
2. Say **"Auto-grid"** or call `arrange_workspace(layout="auto_grid")`; the solver selects 3 × 2 on a 24–30° arc with zero overlap.
3. Gaze at your editor and pinch-hold 600 ms for Monocle; peripheral panels dim to 20%.
4. Pinch-hold again to restore; drag the gutter to resize with two hands.
5. `save_workspace_snapshot(name="dev layout")`.
6. Check: (a) no rim touches another rim (min 0.8° gap), (b) focused header inside 54° × 34°, (c) parked panels are dimmed/hibernated, (d) Monocle exit returns exact anchors.

---

## 3. Spatial SSH Terminal Multiplexer (`SpatialTerminalEmulator`)

`SpatialTerminalEmulator` is a native 120 × 36 cell terminal designed for 32-PPD text on additive optics. It supports VT100/ANSI with 24-bit TrueColor, a local pane split multiplexer, incremental reverse search, and hardened SSH profiles backed by Android Keystore keys.

### 3.1 The 120 × 36 grid at 32 PPD

| Metric | Value |
| :--- | :--- |
| Grid | **120 columns × 36 rows** = 4,320 cells, double-buffered |
| Cell size | **16 × 33.33 px** (`1920 / 120` and `1200 / 36`) — 1:1 with the per-eye `1920 × 1200` panel |
| Angular cell | ≈ **0.50° × 1.04°** at 32 PPD |
| Actual glyph | ~24 px tall (0.75°), baseline aligned to a 33.33 px row |
| Typography | Default 24 px monospace with 1.39 line-height; min 16 px cell metrics never below 0.5° |
| Active comfort zone | Central **108 × 33 cells** (`54° × 34°`); edge columns/rows hold statusline, scrollbar ticks, margin marks |
| Rendering | Dirty-row diff renderer, double-buffered cell arrays, zero allocation per frame; coalesce output burst to next 8.33 ms frame (120 Hz) / 11.11 ms (90 Hz) |
| Palette | Default foreground `#E2E8F0`, background **`#000000` (transparent)**; ANSI 16 + 256 + 24-bit TrueColor |

### 3.2 Additive-optics TrueColor rules

- **Default background is transparent.** Cells with default background emit no pixels; the real world shows through. Color backgrounds (`SGR 48;2;r;g;b` or reverse video) are honored but capped at **≤ 12% emission** unless the user enables **"Solid TUI mode"** for full-screen TUIs.
- **Dim colors get a luminance floor.** ANSI colors below 20% relative luminance are clamped upward so dark-blue-on-black remains legible over bright rooms; bold/bright attributes add a 1px additive glow stroke instead of background fill.
- **Contrast over real world:** terminal offers three themes — **Obsidian Transparent** (default), **High-Contrast Daylight** (pure `#FFFFFF` glyphs, brightness boost for 1050-nit bright rooms), and **Low-Blue Night** (amber ink `#FFB454`). Theme cycling is a local action; no new protocol command.
- **Power saving:** only dirty rows re-emit; cursor blink is a 530 ms luminance toggle, and the cursor block is a 1.5dp outline rather than a filled cell so background content is not occluded.

### 3.3 VT100 / ANSI emulation matrix

| Capability | Sequences supported | Notes |
| :--- | :--- | :--- |
| Cursor | `CUU/CUD/CUF/CUB`, `CUP/HVP`, `CHA/VPA`, `SCP/RCP`, `DECTCEM` (`?25l/h`) | Clamped to 120×36 |
| Erase / edit | `ED` (0/1/2/3), `EL` (0/1/2), `ICH/DCH`, `IL/DL`, `ECH`, `REP` | Scrollback ring 5,000 lines |
| Scroll | `SU/SD`, `DECSTBM` margins, scroll region | Auto-scroll only at bottom row |
| SGR | Reset, bold, dim, italic, underline, blink, reverse, hidden, strike; 16-color, 256-color (`38;5;n`), 24-bit (`38;2;r;g;b`, `48;2;r;g;b`) | Bright styles via additive glow |
| Screen modes | Alt screen `?1049h/l`, save/restore cursor `?1048`, wrapping `?7`, origin mode `?6` | Clean restore on SSH drop |
| Input / paste | Bracketed paste `?2004`, focus events `?1004`, application cursor keys `DECCKM` | Paste sanitized and confirmed above 4 KiB |
| Mouse reporting | `?1000`, `?1002`, `?1003`, `?1006` (SGR) | Mapped from gaze/pinch/Puck; drag gestures forwarded in 1002/1003 |
| OSC | Title `0/2`, hyperlinks `8` (confirm before open), shell integration `133` prompt marks, `52` clipboard **disabled by default** | OSC 52 route requires explicit per-profile allowlist and flows through secret-wipe rules |
| Charsets | UTF-8, DEC special graphics line-drawing | Unicode width tables (CJK double-width, combining marks) |
| Unsupported / blocked | DCS passthrough, sixel/kitty graphics, window manipulation `CSI ... t`, 8-bit C1 controls | Stripped or ignored; never forwarded to the host |

### 3.4 Split panes & session persistence

```mermaid
flowchart LR
    IN["BT 5.3 keyboard · soft spatial keyboard · Puck · voice dictation"] --> ROUTER["Pane input router<br/>active pane rim"]
    ROUTER --> P1["Pane 1 · SSH profile prod"]
    ROUTER --> P2["Pane 2 · SSH profile staging"]
    ROUTER --> P3["Pane 3 · local PTY"]
    P1 --> MUX["SpatialTerminalEmulator<br/>120×36 VT parser · dirty-row renderer"]
    P2 --> MUX
    P3 --> MUX
    MUX --> OUT["Additive 32-PPD glyph grid<br/>#000000 transparent background"]
    PROFILES["SSH profiles · Keystore keys<br/>host key pinning · no agent forwarding"] --> P1
    PROFILES --> P2
```

- **Pane tree:** leaves hold an independent SSH channel or local PTY; supported presets are **1 pane**, **2 columns (1×2)**, **2 rows (2×1)**, **2×2 grid**, and **3 columns**. A 1-cell transparent gutter separates panes; the active pane gets a `#38BDF8` 1.5dp rim and brighter prompt glyphs.
- **Split / resize actions:** `Ctrl+B` prefix (`Ctrl+B %` vertical split, `Ctrl+B "` horizontal split, `Ctrl+B o` cycle pane, `Ctrl+B x` close pane); hands-first equivalent is pinch-drag from the terminal's top-right split handle. Two-hand pinch on the gutter resizes ratios; min pane 40×10.
- **Persistence:** panes keep a 5,000-line scrollback ring; `Ctrl+B d` detaches while remote `tmux`/`screen` keeps the session alive. On reconnect the emulator replays the alternate-screen state request and scrollback locally.
- **Broadcast mode:** optional "send to all panes" for fleet commands, displays a continuous crimson rim (`#FF3B5C`) and requires a second pinch or Enter to enable; it disables automatically on pane close or 60 s idle.
- **Reverse search:** `Ctrl+R` opens incremental history search in a bottom strip. Matches are case-insensitive substrings across the active profile's encrypted history ring (plus optional host shell history import). `Ctrl+R` cycles older matches, `Enter` runs, `Ctrl+G` cancels. Search results highlight matches in `#F5B942` on transparent background. Lines typed with a leading space or detected as secret-shaped are stored as `[redacted]` and never searchable.
- **Paste guard:** bracketed paste wraps multi-line input; if the text contains secret-shaped tokens (API keys, private-key headers, bearer tokens), the terminal shows a redaction prompt offering "Paste redacted" or "Paste once (not saved to history)".

### 3.5 SSH profiles & hardening

| Field | Type | Default | Notes |
| :--- | :--- | :--- | :--- |
| `id` / `label` | string | — | Display label and stable ID |
| `host` / `port` | string / int | port 22 | IPv4, IPv6 or MagicDNS name |
| `user` | string | current | SSH username |
| `auth` | enum | `keystore_key` | Hardware-backed Ed25519/ECDSA key alias in Android Keystore, or keyboard-interactive/password unlock via biometrics; passphrase never stored in plaintext |
| `hostKeyPolicy` | enum | `tofu_pin` | Trust-on-first-use displays SHA-256 fingerprint for confirmation; any later mismatch **fails closed** |
| `jumpHostId` | string? | null | Optional ProxyJump to another saved profile |
| `keepAliveSec` | int | 30 | ServerAliveInterval; auto-reconnect with exponential backoff (1, 2, 4, 8 s max 30 s) |
| `term` | string | `xterm-256color` | Advertised `$TERM`; color capability maps to 24-bit |
| `startDir` | string? | null | Initial `cd` |
| `forwardAgent` | bool | **false** | Explicit enable per profile only; never global |
| `allowOsc52` | bool | **false** | Allows remote clipboard writes only through safe path and wipes |
| `compression` | bool | off | Useful on slow WAN; off on LAN |

- **Security:** `StrictHostKeyChecking` semantics are always on (no global off switch); keys are generated/generated-imported into Keystore and used via hardware-backed signing where StrongBox is present; private key material never enters app memory or logs; session transcripts are off by default; terminal buffer is zeroed on profile close; screen content is excluded from `capture_spatial_moment` unless the user confirms.

### 3.6 Terminal workflow

1. Open Terminal from the radial wheel or `open_app` → `SpatialTerminalEmulator`; default profile is local PTY.
2. Create a profile: host, user, Keystore key, verify SHA-256 host fingerprint on first connect.
3. Split with `Ctrl+B %`; run logs in pane 2 and editor/build in pane 1; gaze-pinch to focus panes.
4. On a soft keyboard, use `Ctrl` latched pill + letter; or connect a BT 5.3 mechanical keyboard for long sessions.
5. Need an old command? `Ctrl+R`, type a fragment, `Enter`.
6. Check: background is transparent over the room; 120 columns fit without wrapping `git diff`; prompt row sits in the central 108 × 33 comfort zone.

---

## 4. GitHub Live PR/CI Dashboard & Code Diff Reviewer (`GitHubSpatialDashboard`, `SpatialCodeDiffViewer`)

The GitHub pair provides a live triage board and a code-review-quality diff viewer floating beside your editor. Authentication uses GitHub OAuth **Device Flow** or a fine-grained token stored in the Android Keystore-backed vault; no token is ever logged, rendered, or embedded in shared snapshots.

### 4.1 Data flow

```mermaid
flowchart LR
    GH["GitHub API · GraphQL + REST<br/>OAuth Device Flow · fine-grained scopes"]
    DASH["GitHubSpatialDashboard<br/>triage ranking · PR/CI states"]
    TTS["NeuTTS Mini 1<br/>~80 MB Q8_0 · ~47 ms TTFA · 24 kHz"]
    DIFF["SpatialCodeDiffViewer<br/>unified diff parser · intra-line diff"]
    REVIEW["Inline review comments<br/>pending review batch"]
    GH -->|"poll 60 s fg / 5 min bg<br/>ETag cache"| DASH
    DASH --> TTS
    DASH -->|"select PR"| DIFF
    DIFF --> REVIEW -->|"submit APPROVE / REQUEST_CHANGES / COMMENT"| GH
    DASH -.->|"local encrypted cache · last 50 PRs"| CACHE["Offline snapshot"]
```

### 4.2 Authentication, polling & scopes

| Concern | Design |
| :--- | :--- |
| Sign-in | OAuth Device Flow (short user code entered on github.com/login/device) or fine-grained PAT pasted into a masked field and written directly to Keystore-backed encrypted storage |
| Minimum scopes | Metadata read, Contents read, Pull requests read & write, Checks read, Commit statuses read, Actions read (add Issues read for linked issue context) |
| Polling | Foreground every 60 s; background every 5 min; exponential backoff on 429/5xx; conditional `ETag`/`If-None-Match` caching to conserve rate limit |
| Rate budget | Track `X-RateLimit-Remaining`; degrade to cached view + "last updated" pill instead of hammering the API; batch PR/check/review queries in one GraphQL call |
| Real-time | Optional webhook relay only on the user's LAN/host; default is polling so no inbound port is required |
| Offline | Last 50 PRs and viewed diffs cached encrypted locally; read-only; actions queue drafts only |
| Sign-out | Clears tokens, cached PR bodies, drafts and rendered diffs; revokes OAuth token where possible |

### 4.3 Triage ranking

`GitHubSpatialDashboard` sorts open PRs so the most actionable item is always first. Score is deterministic and inspectable in a "Why this rank?" popover:

| Signal | Weight | Notes |
| :--- | :---: | :--- |
| Required CI check failing | **+40** | Only checks marked required by branch protection; pending checks get +10 |
| Review requested from me or my team | **+30** | Direct request or team request |
| Assigned to me | **+22** | Includes self-assigned |
| `@mention` or unread reply on my PR | **+18** | Unread thread activity |
| Changes requested on my PR | **+24** | My PR blocked by reviewer feedback |
| Approved + all checks green + mergeable | **+15** | Ready-to-merge queue |
| Draft | **−25** | Deprioritized until marked ready |
| Waiting on me > 7 days | **+8** | Capped age nudge |
| Very large diff (> 800 changed lines) | **−6** | Harder to review; still visible |

- Score is clamped to `0…100`; tiers: **P0 ≥ 70**, **P1 45–69**, **P2 20–44**, **P3 < 20**.
- Tie-break: most recently updated first, then oldest open PR.
- Each row emits only glyphs + 1.5dp rim: tier pill (P0 crimson, P1 amber, P2 cyan, P3 muted), repo/PR number, title (2 lines max), `CHECKS FAILED` / `REVIEW REQ` / `APPROVED` pills, diff stats `+128 −42`, age.
- **Additive-only layout:** 54° × 34° comfort cone holds the top 5 rows; remaining PRs live in a scrollable column or peripheral fleet board. No opaque row fills; selection is an outline + 12% tint.

### 4.4 NeuTTS voice briefs

- On demand ("Brief me on GitHub") or at session start, `GitHubSpatialDashboard` synthesizes a short spoken brief for the top **3** PRs through local **NeuTTS Mini 1** (~80 MB Q8_0 GGUF, ~47 ms TTFA on CPU, 24 kHz PCM), played through Bose spatial audio anchored to the dashboard panel.
- Template per PR (≤ 28 words, ~8–11 s at 150 wpm): `"{repo} PR {number}: {short title}. {checks state}. {review state}. {age} old."` Example: *"Blood Aura PR 412: fix spatial anchor drift. Checks failing. Review requested. Two hours old."*
- Voice orb listens for barge-in; "next", "repeat", "open diff", "comment …" are handled by the existing voice agent bridge. Briefs never read raw code or diffs aloud.
- Brief queue is local and rate-limited to one speaking item at a time; it yields to calendar meeting alerts and Pomodoro break prompts.

### 4.5 Diff viewer (`SpatialCodeDiffViewer`)

```mermaid
flowchart TD
    PATCH["Unified diff / GitHub patch"] --> PARSER["UnifiedDiffParser<br/>files · hunks · +/−/context lines<br/>rename/copy/binary metadata"]
    PARSER --> INLINE["Intra-line token diff<br/>word/char LCS · 1.5M DP cell cap"]
    INLINE --> SIDE["Side-by-side rows<br/>OLD | NEW aligned"]
    INLINE --> UNI["Unified rows"]
    SIDE --> VIEW["32-PPD additive diff canvas<br/>virtualized lines · file tree · hunk minimap"]
    UNI --> VIEW
    VIEW --> COMMENT["DiffReviewComment<br/>anchor path + line + side + commit"]
    COMMENT --> DRAFTS["Pending review batch<br/>APPROVE · REQUEST_CHANGES · COMMENT"]
    DRAFTS --> EXPORT["Review export<br/>Markdown / JSON"]
```

**Supported parsing & rendering:**

| Capability | Detail |
| :--- | :--- |
| Patch parsing | Unified diff with `diff --git`, `---/+++`, rename/copy metadata, `@@` hunks, `\ No newline at end of file`, binary file notice, file kinds `MODIFIED / ADDED / DELETED / RENAMED / COPIED` |
| Display modes | **Side-by-side** (default) and **Unified**; toggle in top bar or by voice |
| Intra-line diff | Token-level (word/punctuation) LCS highlighting differing spans within paired −/+ lines; guarded by a **1,500,000-cell DP cap** — beyond the cap, lines fall back to whole-line tint (no UI stall) |
| Line rendering | Monospace 22–24 px (0.70–0.75° @ 32 PPD), 2 px additive gutter bars: additions `#34D399`, deletions `#FF3B5C`, context muted `#94A3B8`; no opaque green/red row fills — changed rows use ≤ 10% tint plus a left bar and brighter intra-line spans |
| Virtualization | Only visible hunks are laid out/composed; files > 20k lines load hunks lazily; auto-generated files collapse behind a "Generated" chip |
| Navigation | File tree list, hunk minimap with change density ticks, next/prev file and hunk (`J`/`K` or wrist flick), "focus hunk" scroll-snap |
| Code gestures | pinch-drag to pan horizontally (wrap off for code); two-hand pinch scales 18–28 px; pinch-hold over a symbol copies it; gaze + pinch selects a line for comment |
| Comment anchoring | `DiffReviewComment` stores `filePath`, `lineNumber`, `side` (`OLD`/`NEW`), `commitSha`, `body`, `inReplyTo`, draft state; anchors re-resolve by hunk context if the PR head moves |
| Pending review | Comments accumulate in a local draft batch; submit as `APPROVE`, `REQUEST_CHANGES`, or `COMMENT` with optional summary; optimistic update with rollback on failure |
| Review export | Draft review can be exported locally as Markdown or JSON (`ReviewExportFormat`) for offline notes or a relay |

**Diff color & legibility rules:**

| Element | Emissive treatment |
| :--- | :--- |
| Addition text | `#34D399` bright emerald, optional 8% emerald tint bar in gutter only |
| Deletion text | `#FF3B5C` crimson, strikethrough optional |
| Intra-line add/remove span | Span background ≤ 18% emission + bold glyph — always secondary to text contrast |
| Moved / renamed file | `#F5B942` amber badge |
| Selection / active hunk | `#38BDF8` 1.5dp outline around hunk header, no fill |
| Comment thread | Additive callout card anchored to line with cyan left rim; expanded thread floats inward toward the center cone without covering the code it comments on |

### 4.6 Code review workflow

1. Say **"GitHub dashboard"** or open the dashboard app in Command Center; confirm top row is the highest-scored PR. Press **Brief me** (or pinch the speaker pill) to hear the NeuTTS summary.
2. Gaze + pinch a PR → `SpatialCodeDiffViewer` opens in side-by-side mode; the file tree stays on the left edge inside the comfort cone.
3. Wrist-flick or `J`/`K` to step hunks; pinch-drag to pan long lines; flag a line with gaze + pinch and dictate/type an inline comment.
4. Comments attach to `(path, line, side, commit)`; until submitted they sit in the local **Pending review** tray.
5. Open the Pending tray, choose **REQUEST_CHANGES / APPROVE / COMMENT**, add a summary, and submit; the dashboard row updates after the next poll.
6. Check: failed required CI PR rises to the top; intra-line spans are readable at 32 PPD; no opaque backgrounds obscure the room; token never appears in exports or logs.

---

## 5. Spatial REST API Workbench, Dev Inspector HUD & Logcat Analyzer

This trio covers debugging: compose and replay HTTP requests (`SpatialApiWorkbench`), watch the real-time XR performance overlay (`SpatialDevInspectorHud`), and cluster noisy device logs (`SpatialLogStreamAnalyzer`). All three redact secrets before display, export or storage.

### 5.1 `SpatialApiWorkbench` — REST workbench with cURL round-trip

```mermaid
flowchart LR
    REQ["Request builder<br/>method · URL · params · headers · body · auth ref"] --> SEC["Secret redactor<br/>headers · query · JSON keys"]
    SEC --> NET["HTTP client<br/>Cronet / OkHttp · HTTP/2+3 · TLS verify ON"]
    NET --> RES["Response viewer<br/>status · headers · pretty/raw · timing waterfall"]
    REQ <--> CURL["cURL importer / exporter<br/>$AURA_* env refs with &lt;REDACTED&gt; fallback"]
    REQ --> HIST["Encrypted history<br/>redacted at rest"]
    RES --> HIST
    RES --> DIFF2["Save example / diff responses"]
    NET --> LOG["Redacted request trace<br/>DNS · TCP · TLS · TTFB"]
```

| Feature | Implementation |
| :--- | :--- |
| Methods | `GET`, `POST`, `PUT`, `PATCH`, `DELETE`, `HEAD`, `OPTIONS` |
| URL & env | Environment variables such as `{{base_url}}` resolved per workspace/environment; unresolved vars block send with a clear error |
| Headers/params | Multi-row editors with enable toggles, duplicate header warning, query string auto-sync |
| Body | JSON (validated/formatted), `application/x-www-form-urlencoded`, `multipart/form-data`, raw text, and file upload via SAF |
| Auth | Auth tab references a Keystore credential alias (`Bearer`, `Basic`, API-key header/query); literal secrets are never required in the request editor |
| TLS | Certificate verification **always on**, no "disable TLS" switch; shows peer certificate subject, issuer, expiry and fingerprint on demand; optional user-installed CA trust |
| Redirects / timeouts | Follow redirects up to 5 hops (strip `Authorization` on cross-host redirect); connect 10 s, read 30 s defaults, per-request override |
| Response viewer | Status + size + total time; headers browser; body pretty JSON tree (collapsible), raw, hex/text for binary; copy/save; response diff against previous example |
| Timing waterfall | DNS, TCP connect, TLS handshake, TTFB, content download, total |
| Safety rails | Non-idempotent methods (`POST`, `PATCH`, `DELETE`) never auto-retry on timeout; history and traces are redacted before persist |

**cURL round-trip contract:**

- **Export** produces deterministic, copy-pasteable cURL for the request: `--request`, `--url`, ordered `--header`, `--data-raw` / `--data-binary` / `-F`, `--compressed`. Secrets are emitted as shell variable references (`$AURA_API_TOKEN` style) or `<REDACTED>` when no env alias exists; the user must opt in with a biometric confirmation to copy an unredacted command, and that copy is not written to history.
- **Import** parses shell quoting, backslash line continuations, `-X/--request`, `-H/--header`, `-d/--data*/--data-raw/--data-binary/--data-urlencode`, `-F/--form`, `-u/--user` (converted to a credential alias prompt), `-b/--cookie` (redacted), `--url`, `--compressed`, and multiple data flags.
- **Round-trip invariant:** for any supported request without inline secrets, `parseCurl(exportCurl(req)) == normalize(req)` across method, URL, headers, body and auth alias. Secret values are replaced by an env reference on export and resolved again from the environment on import, never embedded literally.

**Redaction rules (applied to UI, history, traces, cURL export, saved examples and exports):**

| Surface | Matched names/patterns | Replacement |
| :--- | :--- | :--- |
| Headers | `Authorization`, `Proxy-Authorization`, `Cookie`, `Set-Cookie`, `X-API-Key`, `X-Auth-Token`, `Api-Key` | `‹redacted›` (scheme prefix preserved only if non-sensitive, e.g. `Bearer ‹redacted›`) |
| Query params | `token`, `access_token`, `refresh_token`, `api_key`, `key`, `secret`, `signature`, `sig`, `password` | `?token=‹redacted›` |
| JSON body keys | `password`, `passwd`, `secret`, `client_secret`, `token`, `refresh_token`, `access_token`, `authorization`, `api_key` | `"password": "‹redacted›"` |
| Response bodies | Same key list plus `Set-Cookie` header | Redacted before rendering history/export; raw view reveals only with biometric unlock and does not persist |
| Logs / crash traces | Bearer-shaped strings, private-key markers, long high-entropy tokens | `‹redacted›` |

### 5.2 `SpatialDevInspectorHud` — 120 Hz frame sparkline & anchor drift overlay

`SpatialDevInspectorHud` is a zero-allocation hot-path telemetry HUD for Blood XR and Aura app developers. It owns a **120-sample** frame-time ring, memory/thermal heatmap, 6DoF anchor/wireframe overlay, alert rules, HUD layout modes and JSON/CSV snapshot export.

**Refresh-rate profiles & frame ring:**

| Profile | Refresh | Frame budget | Dropped-frame definition |
| :--- | :---: | :---: | :--- |
| `HZ_120` | 120 Hz | **8.33 ms** | `max(cpuMs, gpuMs) > budget` |
| `HZ_90` | 90 Hz | **11.11 ms** | Same |
| `HZ_72` | 72 Hz | **13.89 ms** | Same |

- **`FrameTimeSparklineRing`:** default capacity **120 samples** (≈ 1 s at 120 Hz, 1.33 s at 90 Hz), preallocated `FloatArray`/`IntArray` channels for CPU ms, GPU ms, X1S MTP ms, draw calls, instances and triangles plus a reusable scratch array.
- **`record(cpuMs, gpuMs, x1sMtpMs, drawCalls, instances, triangles)`** rejects negative/non-finite timings and **allocates nothing**; frame time = `max(cpu, gpu)`; a frame counts dropped when it exceeds the active budget; lifetime and window dropped counts are tracked.
- **Stats** (computed on `publishState()` cadence, not per frame): `fps`, `p50Ms`, `p95Ms`, `p99Ms` (nearest-rank over sorted scratch), latest CPU/GPU/MTP, draw calls, instances, triangles, mean frame ms and normalized `sparkline`.
- **Sparkline scaling:** full scale = **2× the frame budget**; an on-budget frame plots at `0.5`, a 2× budget frame clamps to `1.0`. The graph strip renders as a luminous line in the peripheral top strip (no opaque chart background), colored emerald under 70% budget, amber 70–100%, crimson over budget.
- **120 Hz frame sparkline** can be switched to a 2 s/5 s view in the diagnostics panel using multiple ring windows; the hot path ring itself stays at 120 samples.

**Memory, thermal & battery heatmap:**

| Metric | Source | Thresholds / behavior |
| :--- | :--- | :--- |
| JVM heap / native heap | Platform layer | Displayed in MB; no per-frame allocation calls |
| WASM linear memory pages | Blood XR runtime | Warmup **120 frames** snapshots baseline; growth after warmup raises `WASM_PAGES_GROWTH` alert |
| Puck RAM usage | Platform memory stats | Ceiling **12 GB** or **16 GB** (config validated); usage fraction `0…1` |
| SoC temperature | Thermal service | Tiers: **Nominal** < 40 °C, **Moderate** 40–42.9 °C, **Elevated** 43–45.9 °C, **Critical** ≥ 46 °C; heatmap normalized 30–50 °C |
| Battery draw | Power monitor | mW shown next to remaining battery context (4,455 mAh / 34.84 Wh pack); useful for `hyper_gaming` / remote-stream cost profiling |

**6DoF anchor drift overlay:**

- `SpatialAnchorDebugModel` stores anchors by id with position `(x,y,z)` meters, **driftMm**, confidence `0…1`, tracking state (`TRACKING`, `LIMITED`, `LOST`, `PAUSED`) and active flag.
- Overlay flags: wireframe bounding boxes, raycast rays, anchor labels. Anchors render as additive wire cubes + 1.5dp labels; no opaque boxes.
- **Drift visualization:** a ghost trail shows recent anchor position history; global drift is expressed in millimetres and as an angular reprojection error. Tracking states are color-coded: tracking cyan `#38BDF8`, limited amber, lost crimson, paused muted.
- Anchor drift alert: warning above **15 mm**, critical at **≥ 30 mm** (`anchorDriftMm × 2`); only active anchors evaluated.
- The **X1S 3 ms** MTP term is sampled into the ring so every frame row shows `CPU / GPU / MTP` together.

**Alert rule engine (non-intrusive additive pills, never blocking the workspace):**

| Alert code | Trigger | Severity |
| :--- | :--- | :--- |
| `p99_frame_budget` | p99 > **80%** of active frame budget (default 6.67 ms @ 120 Hz) | Warning |
| `wasm_pages_growth` | WASM linear pages grew after warmup baseline | Warning |
| `thermal_high` | SoC > **43 °C** | Warning; **Critical** at ≥ 46 °C |
| `anchor_drift` | Active anchor drift > **15 mm** | Warning; **Critical** at ≥ 30 mm |

**HUD layout modes:** `HIDDEN` (no overlay), `COMPACT_PILL` (FPS, MTP, battery), `GRAPH_STRIP` (FPS, MTP, sparkline, frame breakdown, alerts), `FULL_DIAGNOSTICS` (all widgets including memory/thermal and anchors). The full panel anchors at the upper-right peripheral edge of the comfort cone; compact pill sits top-center below the status bar.

**Snapshot export:** `DevInspectorSnapshotExporter.toJson` (compact/pretty) and `toCsv` emit refresh rate, budget, frame stats, CPU/GPU/MTP, draw calls/instances/triangles, JVM/native/wasm memory, puck RAM, SoC temp, battery draw, thermal tier, layout mode, alert codes, anchor counts and sparkline samples. No secrets are present; export is written via SAF.

### 5.3 `SpatialLogStreamAnalyzer` — Logcat error-burst clustering

`SpatialLogStreamAnalyzer` ingests Android log streams (main, system, crash buffers) and turns raw logcat noise into ranked error bursts.

| Stage | Behavior |
| :--- | :--- |
| Ingest | `logcat -v threadtime` style lines parsed into `{timestamp, pid, tid, level, tag, message}`; buffers `main`, `system`, `crash`; pause/freeze toggle for inspection |
| Ring buffer | **20,000 lines / 8 MB** default ring; older lines evicted; freeze keeps snapshot for export |
| Filters | Level `V/D/I/W/E/F`, tag substring/regex, PID, time window, free-text search; pinned filter chips hover above the log list |
| Template normalization | Strip numbers, hex addresses, UUIDs, URLs, timestamps, quoted payloads and whitespace variants → message template; group key = `(level, tag, template, top stack frame)` |
| Burst detection | Sliding window default **60 s**; burst if count ≥ **5 in 10 s** or rate ≥ **3×** the median rate of the prior 5 min; scoring weights `V=0, D=1, I=2, W=3, E=5, F=8`; score = `count × (1 + levelWeight) / √(spanSeconds + 1)` |
| Cluster card | Ranked stream with count, rate, first/last seen, top stack frame, level pill, expandable sample lines; repeated identical lines collapse into the cluster; a burst timeline histogram sits above the list |
| Crash grouping | Fatal exceptions group by exception class + top 3 stack frames; `FATAL EXCEPTION` lines auto-pin to the top |
| Redaction | Emails, bearer/token-like strings, `Authorization`/`Cookie` headers, API-key query parameters, private-key headers and session IDs are redacted before display/export; IP last octets masked in exports |
| Export | Redacted cluster report as text/JSON; never exports raw unredacted logcat by default |

### 5.4 DevTools workflows

**API debugging flow:** open `SpatialApiWorkbench` → pick method/URL → add auth alias (not a literal token) → Send → inspect status/timing/pretty JSON → export redacted cURL for a bug report. Check that history shows `Authorization: Bearer ‹redacted›` and that the exported command uses `$AURA_API_TOKEN`.

**Performance triage flow:**

1. Set `switch_mode(mode="hyper_gaming")` and `set_refresh_rate(hz=120)` for a 120 Hz frame test.
2. Open `SpatialDevInspectorHud` in `GRAPH_STRIP`; watch the 120-sample sparkline for p99 over 6.67 ms (80% of 8.33 ms).
3. If `wasm_pages_growth` fires, check the Blood XR warmup baseline before touching scene code.
4. If `anchor_drift` fires over 15 mm, look at the anchor overlay ghost trail (tracking state + confidence) before blaming content.
5. Toggle `FULL_DIAGNOSTICS` for memory/thermal/battery; export JSON/CSV to attach to a regression note.

**Logcat burst flow:** open `SpatialLogStreamAnalyzer` → filter `E`/`F` and your app PID → reproduce the bug → freeze on the burst spike → expand the top cluster and inspect the sample lines → export the redacted cluster report.

---

## 6. Additive-Optics Reader, 6DoF Kanban, Quick Capture & Math/LaTeX Workbench

### 6.1 `SpatialDocumentReader` — 32-PPD pagination

`SpatialDocumentReader` (implemented by `SpatialDocumentReaderEngine`, `MarkdownDocumentParser`, `SpatialPaginator`, `DocumentImportAdapter`, `VoiceNarrationExtractor`) replaces infinite scrolling with **fixed geometric pages** sized for Aura's 32 PPD panels and additive optics.

| Feature | Detail |
| :--- | :--- |
| Formats | **Markdown**, **PDF** (text pages), **ePub** (HTML chapters) — adapters convert HTML/PDF/ePub to a normalized Markdown block model |
| Block model | Headings (H1–H6 with unique anchors), paragraphs, code blocks, bullet/numbered lists, blockquotes, horizontal rules; inline bold/italic/code/links |
| Pagination | Deterministic page breaks from wrapped lines; headings keep 2 lines with following content; TOC anchors map to page indices |
| Typography presets | Font size **12–32 sp** (default **18 sp**), reading distance **1.2–2.8 m** (default **2.0 m**); reference 18 sp @ 2.0 m → **74 chars/line**, **26 lines/page**; clamped to **45–80 chars/line** and **14–36 lines/page** |
| Page turns | Swipe left/up or forward wrist flick → next page; swipe right/down or backward flick → previous page; voice "next page", "previous page", "go to page N", "read this page aloud", "bookmark" |
| Reading metrics | Word count, words read, progress %, ETA at WPM **100–600** (default **220**); TOC jump by anchor/title |
| Search | Case-insensitive full-text search across pages, max **200** matches with snippets and highlight spans |
| Annotations | Passage highlights storing quote + note + page + color; bookmarks per page; remove/restore; local-only |
| Narration | `VoiceNarrationExtractor` strips Markdown markers and sends the current page's clean text to NeuTTS Mini 1 (24 kHz, local) for read-aloud with page-synchronized progress |
| PDF/ePub import | SAF picker; HTML sanitization strips scripts/styles; text entities decoded; image-only PDFs show an unsupported notice instead of blank pages |

**Additive reading themes:**

| Theme | Background | Behavior |
| :--- | :---: | :--- |
| **Obsidian Transparent** (default) | `#000000` transparent | Glyph-only emission; real room stays visible; zero full-page light |
| **Warm Amber Night** | dark warm `#140D05` | Low blue-light amber palette, 72% blue-light filter, for bedtime reading |
| **High Contrast Paper Dark** | `#050505` | Pure white text for bright rooms / high brightness |
| **Crimson Focus** | `#120507` | Reduced-peripheral-stimulation crimson accent |

- **Pagination ergonomics:** body measure stays at **45–80 characters/line** (default ~74), line-height comfortable, page height 14–36 lines. Never frame scroll-jitter: a page is anchored at 2.0 m inside the comfort cone, text plane curved ≤ 12° or flat; turning a page swaps pages with a 180 ms crossfade, not a scroll.
- **Why no white page:** a full-screen white page at 1050 nits would wash out the real world and glare; additive ink-on-air keeps contrast on glyphs only.

### 6.2 `SpatialKanbanBoard` — 6DoF wall-pinned board with proximity sticky clustering

`SpatialKanbanBoard` (engine `SpatialKanbanEngine`) is a 6DoF **wall-pinned** board: columns and cards keep their room position when you walk around or look away, restored through saved 6DoF room anchors and workspace snapshots.

| Feature | Detail |
| :--- | :--- |
| Columns (default) | `backlog` (WIP 0 = unlimited), `in-progress` (**WIP 3**), `review` (**WIP 5**), `done` (unlimited); custom columns allowed |
| Card | Title, notes, priority (P0–P3), tags, checklist items, due date, assignee, color accent (default amber `#FFB300`), position in 3D column space |
| Anchoring | 6DoF anchor id + column-local coordinates; if anchor is lost, board re-projects head-relative and offers "re-pin to wall" without data loss |
| Proximity clustering | Cards within **0.45 m** (`DEFAULT_CLUSTER_RADIUS`) of each other group transitively into a `StickyCluster` via union-find / connected components; clusters show count badges and expand on pinch/gaze dwell |
| Deterministic K-Means | Optional **K-Means clustering** (farthest-first seeding, default 20 iterations) to group sticky notes by spatial/feature position for retro or affinity mapping |
| Drag & move | Pinch-drag cards; drop into another column reorders and records history (undo stack max **30**); WIP limit blocks with a non-blocking amber shake |
| Persistence & undo | Full board snapshot serialization (schema v1), last 30 actions undo/redo, JSON export/import; positions remain in room coordinates |
| Additive chrome | Columns are 1.5dp luminous frames with tiny headers; cards are outlined translucent glass (≤ 12% emission) so walls remain visible; no opaque white notes |

**Cluster interaction:** dropping a card inside 0.45 m of another card shows a luminous ring and a stack badge (`3`); releasing collapses them into a visually stacked bundle. Gaze + pinch opens the bundle into a fan inside the comfort cone; pulling a card out dissolves it from the cluster. WIP counts count every card, including those inside clusters.

### 6.3 `SpatialQuickCaptureInbox` — voice/text/share capture & Obsidian YAML export

`SpatialQuickCaptureInbox` is the zero-friction inbox for thoughts, links, snippets and screenshots captured on the move.

| Capture source | Flow |
| :--- | :--- |
| **Voice** | Palm-up radial → Capture, or wake phrase / push-to-talk on the 4-mic beamformed array; on-device Whisper STT transcribes locally; no audio leaves the device |
| **Text** | Soft spatial keyboard or BT 5.3 keyboard in a compact capture pill |
| **Share sheet** | Any Android app shares text, URL or image into the inbox |
| **Screenshot** | `capture_spatial_moment` can attach the captured moment as a reference thumbnail (screenshots of secure windows are blocked) |
| **Inline syntax** | `#tag` tags, `@context` (e.g. `@office`, `@read`), `!1`–`!3` priority, `due:YYYY-MM-DD`, auto-detected URLs |
| **Triage** | Inbox list newest-first; wrist flick archives, pinch-drag to convert to Kanban card or calendar draft; nothing syncs to any cloud by default |

**Obsidian export contract:** each note becomes one Markdown file via SAF folder access with YAML frontmatter; filename is `YYYY-MM-DD-slug.md` with `-2`, `-3` suffixes on collision; YAML strings are quoted when they contain `:`, `#`, leading/trailing spaces or reserved characters; tags normalized to lowercase hyphenated. Example note:

```yaml
---
title: "Spatial tiling invariants"
created: 2026-12-27T09:14:00-08:00
tags:
  - spatial
  - ux
  - wip
source: voice
priority: 1
status: inbox
context: office
---

Check that Master-Stack keeps a 1.2° gap between panes at 24° curvature.
```

- Batch export writes all inbox notes plus an optional `inbox-index.md`; existing files are never overwritten without a confirm dialog; exported notes are marked `exported` locally with export timestamp.

### 6.4 `SpatialMathWorkbench` — recursive-descent math & optics unit conversions

`SpatialMathWorkbench` pairs a LaTeX source editor with live typeset preview and a live evaluation strip. Math rendering is native/lightweight (no WebView), on a transparent panel.

**LaTeX support (subset):** fractions `\frac`, roots, superscripts/subscripts, `\sum`, `\int`, `\prod`, `\lim`, matrices (`pmatrix/bmatrix`), `aligned`/`cases`, Greek letters and common operators, `\text{}`, `\left`/`\right`, `\operatorname{}`. Preview typesets beside the source; pinch scales; export selection as LaTeX or MathML.

**Recursive-descent parser grammar:**

```text
expr    := term (('+' | '-') term)*
term    := unary (('*' | '/' | implicit-mul) unary)*
unary   := ('-' | '+') unary | power
power   := primary ('^' unary)?            // right-associative
primary := number | constant | unit | ident '(' args? ')' | '(' expr ')' | '|' expr '|'
```

- **Functions:** `sin cos tan asin acos atan sinh cosh tanh`, `ln log10 log2 sqrt abs exp floor ceil round min max`.
- **Constants:** `pi`, `e`, `phi`.
- **Angle mode:** degrees or radians toggle; trig functions honor it.
- **Safety:** grammar-only evaluator (never `eval`/script engines), recursion depth cap **64**, rejects `NaN`/`Infinity` results with a visible error, 10-significant-digit display with exact fraction/scientific view, dimensional mismatch throws a unit error instead of a silent number.
- **Units & dimensional analysis:** quantities carry SI dimension; adding mismatched dimensions is an error; conversion uses exact factors.

**Optics & unit conversion table:**

| Conversion / formula | Rule |
| :--- | :--- |
| Length | `m`, `cm`, `mm`, `ft`, `in` (exact `0.0254 m/in`, `0.3048 m/ft`) |
| Angle | `deg`, `rad`, `arcmin` (`180/π`), `PPD = px / deg` |
| Display PPD | `PPD = horizontalPx / horizontalFovDeg`; Aura check: `1920 / 59.4 ≈ 32.3 PPD` |
| Angular size | `θ = 2·atan(size / (2·distance))` |
| Diopter ↔ focal length | `D = 1 / f(m)`, `f(mm) = 1000 / D` (e.g. 2 D → 500 mm) |
| Thin lens | `1/f = 1/do + 1/di`; magnification `m = −di/do` |
| Curved panel on cylinder | `R = w / θ_rad`, sagitta `s = R·(1 − cos(θ/2))` |
| Luminance / illuminance | `nit = cd/m²`; `lux = lm/m²`; **no bare lux↔nit factor** — requires surface reflectance: `L = E·ρ/π` (assume ρ when explicitly given) |
| Battery energy | `Wh = (mAh / 1000)·V`; check `4.455 Ah × 7.82 V ≈ 34.84 Wh` |
| Frequency / data rate | `Hz ↔ kHz ↔ MHz`, `bps ↔ kbps ↔ Mbps ↔ Gbps` (decimal) |
| Panel curvature sanity | `θ = 30°`, `w = 1.0 m` → `R ≈ 1.91 m`, sagitta `≈ 0.066 m` |

**Workflow:** open `SpatialMathWorkbench` → type `\frac{1}{f} = \frac{1}{d_o} + \frac{1}{d_i}` and a numeric line `f = 1/2 D -> mm` → the strip shows `500 mm`; type `angular_size(1.2 m, 1.8 m) -> deg` → `36.87°`. Copy LaTeX or insert the result into a Quick Capture note.

---

## 7. Calendar HUD, Deep-Work Pomodoro, World Clock, Teleprompter & Encrypted LAN Clipboard

### 7.1 `SpatialCalendarHud` — RFC 5545 `.ics` agenda HUD

`SpatialCalendarHud` parses local/imported `.ics` files and CalDAV feeds per **RFC 5545** and floats a compact two-line agenda inside the top of the comfort cone.

| RFC 5545 element | Handling |
| :--- | :--- |
| Structure | `VCALENDAR` → `VEVENT`, `VTODO` ignored, `VTIMEZONE`; CRLF + line folding (continuation starts with space/tab) unfolded before parsing |
| Time fields | `DTSTART`, `DTEND`, `DURATION`, `DTSTAMP`, `CREATED`, `LAST-MODIFIED`; all-day (`VALUE=DATE`) and `TZID`-qualified date-times; UTC `Z` suffix; unknown TZID falls back to mapped IANA zone or UTC with warning |
| Recurrence | `RRULE` subset: `FREQ=DAILY/WEEKLY/MONTHLY/YEARLY`, `INTERVAL`, `COUNT`, `UNTIL`, `BYDAY`, `BYMONTHDAY`, `BYMONTH`, `WKST`; plus `EXDATE`, `RDATE`, and `RECURRENCE-ID` overrides; expansion horizon 90 days, cap 500 instances/event |
| Metadata | `UID`, `SEQUENCE`, `STATUS` (cancelled skipped), `SUMMARY`, `LOCATION`, `DESCRIPTION`, `URL`, `ORGANIZER`, `ATTENDEE` (names only, emails masked in HUD) |
| Alarms | `VALARM` with `ACTION=DISPLAY`, `TRIGGER` relative durations (`-PT10M`, `-PT5M`, `-P1D`) |
| Time zones | `java.time.ZoneId` IANA database with DST-aware conversions; `VTIMEZONE` custom offsets parsed, with IANA fallback |
| Sync | Local import via SAF or CalDAV with ETag/sync-token incremental fetch; all calendar data stored locally in an encrypted database; no third-party analytics |
| Join links | Detects Meet / Zoom / Teams / Webex URLs; a pinch opens the link in a web panel in the same meeting mode |

**HUD & alerts:**

- Compact pill at top of comfort cone shows **next event** + countdown (`Standup · 14:00 · in 12 min`) and a one-line look-ahead for the following event. A 24-hour timeline strip renders below in peripheral space.
- Alerts fire at **15 / 5 / 1 min** before start using an additive amber pulsing ring + optional NeuTTS voice brief (`"Standup starts in five minutes."`); if Deep-Work distraction shield is active, alerts queue silently unless marked meeting-critical (accepted meeting invites).
- Privacy toggle **Discreet mode** replaces titles with `Busy · in 12 min` for public/shared spaces; attendee emails are masked by default.
- Conflict detection highlights overlapping events with a crimson brace and offers reschedule in the World Clock planner.

### 7.2 `DeepWorkPomodoroEngine` — focus cadence, distraction shield & 20-20-20 eye rest

`DeepWorkPomodoroEngine` (implemented in `DeepWorkPomodoroEngine.kt`) is a deterministic, tick-driven timer (`tick(elapsedMs)`) with explicit lifecycle, XR automation plans compiled to existing protocol commands, and durable analytics.

**Cadence presets:**

| Preset | Wire ID | Focus | Short break | Long break | Long break every |
| :--- | :--- | :---: | :---: | :---: | :---: |
| Classic 25/5 | `classic_25_5` | 25 min | 5 min | 15 min | 4 |
| Deep Work 50/10 | `deep_work_50_10` | 50 min | 10 min | 25 min | 4 |
| Ultra 90/20 | `ultra_90_20` | 90 min | 20 min | 30 min | 3 |
| Sprint 15/3 | `sprint_15_3` | 15 min | 3 min | 10 min | 4 |
| Custom | `custom` | 1–180 min | 1–60 min | 1–120 min | 1–12 |

- **Phases:** `IDLE`, `FOCUS`, `SHORT_BREAK`, `LONG_BREAK`, `PAUSED`, `COMPLETED`. Pause stores the underlying phase; skip/abort emit cleanup plans; focus can be extended 1–240 min.
- **Tags & analytics:** `coding`, `writing`, `design`, `study`; tracks total/today focus, completed sessions, interruptions, interrupted focus, day streaks, daily goal (default **120 min**), eye-rest prompt count, breaks completed, tag breakdown, recent sessions (max 50) and automation history (max 20). Analytics export/import JSON round-trips.

```mermaid
stateDiagram-v2
    [*] --> IDLE
    IDLE --> FOCUS: start(tag)
    FOCUS --> PAUSED: pause()
    PAUSED --> FOCUS: resume()
    FOCUS --> SHORT_BREAK: focus complete, cycle < every
    FOCUS --> LONG_BREAK: focus complete, cycle == every
    SHORT_BREAK --> FOCUS: break complete / skip
    LONG_BREAK --> FOCUS: break complete / skip
    FOCUS --> IDLE: abort()
    SHORT_BREAK --> COMPLETED: finish
    LONG_BREAK --> COMPLETED: finish
    COMPLETED --> FOCUS: start(tag)
```

**XR automation plans (`SpatialAutomationPlan`):**

| Phase transition | Commands / effects emitted |
| :--- | :--- |
| Start / resume focus | `switch_mode(focus_pod)` (dimming **3** default, configurable 0–5, 90 Hz, 12° curvature), `set_electrochromic_dimming(level=focusDimming)`; distraction shield hides blocklisted social/game packages (unless allowlisted) and suppresses non-critical notifications |
| Break start | `set_electrochromic_dimming(level=0 or 1)` fade down (250 ms), panels fade to ~15% emission, **EyeRestPrompt** shown: "Look 20 feet away for 20 seconds to relax your eyes!" (`distanceFeet=20`, `durationSeconds=20`) |
| Break end / resume focus | Restores focus dimming, hidden packages restore, shield re-engages |
| Abort / completion | Restores original mode/dimming/packages, records analytics, clears eye-rest prompt |

- **20-20-20 eye-rest dimming automation:** every break phase carries the 20 ft / 20 s prompt. To protect long focus blocks (Deep Work 50 and Ultra 90), the shell also schedules a mid-focus 20-20-20 pause at 20-minute marks: electrochromic dims to level 0–1, a far-focus horizon reticle appears at optical infinity (6 m+), and all panels fade for **20 s**, then restore over 300 ms. Deferral is allowed twice for 5 minutes during an active call.
- **Distraction shield** defaults on; default blocklist covers common social/game packages, allowlist overrides per app; blocked launches show a calm "Focus until 10:25" pill, never a punishing modal.
- **Persistence:** timer state and analytics are explicit/observable via `StateFlow`; ticks are deterministic so time survives sleep/glasses-off by reconciling elapsed wall-clock delta on resume.

### 7.3 `WorldClockPlanner` — 24h team overlap solver

`WorldClockPlanner` (engine `WorldClockPlannerEngine`, `OverlapSolver`) shows pinned world clocks and finds the best meeting windows for a distributed team across a 24-hour day.

| Feature | Detail |
| :--- | :--- |
| Cities & zones | Built-in cities (San Francisco, New York, Austin, London, Berlin, Zurich, Dubai, Bengaluru, Singapore, Tokyo, Seoul, Sydney) with IANA `ZoneId`, DST-aware snapshots, day-rollover badges (`+1d`, `−1d`), UTC offset delta vs reference city |
| Working windows | Per-city `[workStartHour, workEndHour)`, supports wrap-around (e.g. 22:00–06:00) and 24:00 end; statuses `GREEN_ALL_WORKING`, `AMBER_STRETCH_HOURS`, `RED_OFF_HOURS` |
| Stretch band | **2 hours** on either side of the working window counted as amber stretch |
| 24h solver | Samples **96 slots/day** of **30 minutes** across a full day anchored to the reference/UTC zone, evaluated on the selected planning date; optional scrub ±7 days for DST/date hunting |
| Slot score | `score = (workingCount·100 + stretchCount·55) / totalCities`, clamped `0…100`; tier is GREEN if all working, AMBER if none off (only stretch), RED otherwise |
| Golden windows | Contiguous matching slots merged into `GoldenOverlapWindow`s; ranked by tier, working count, stretch count, score, duration; up to **12** windows by default; fallback shows best partial-overlap windows if no full green window exists |
| Solar strip | 24h ring colored by local solar phase: dawn 05:00–06:59, day 07:00–17:59, dusk 18:00–19:59, night otherwise |
| Actions | Pin top clocks to Calendar HUD; voice query (e.g. "best time for Tokyo and Berlin"); export chosen slot as RFC 5545 `.ics` with `TZID`; highlight clashes against imported calendar events |

**Example team overlap (planning date, local work 09:00–17:00):**

| Team member | Zone | Local work window | Notes |
| :--- | :--- | :---: | :--- |
| Austin (reference) | America/Chicago | 09:00–17:00 | Reference origin for day rollover |
| London | Europe/London | 09:00–17:00 | +6 h ahead of Austin |
| Berlin | Europe/Berlin | 09:00–17:00 | +7 h ahead of Austin |
| Bengaluru | Asia/Kolkata | 09:00–17:00 | +11.5 h ahead of Austin |
| Tokyo | Asia/Tokyo | 09:00–17:00 | +15 h ahead of Austin |

With Austin + London + Berlin, the solver finds a high-scoring GREEN window in the Austin morning / Europe afternoon. Adding Bengaluru and Tokyo moves full-team GREEN windows to shoulder hours (AMBER) and the golden window is clearly labeled as such; the solver never silently schedules someone at 3 a.m. without showing the RED/AMBER tier. On DST transition dates the engine evaluates snapshots per actual instant, so no manual offset math is needed.

### 7.4 `SpatialTeleprompter` — 18° invisible eye-contact HUD

`SpatialTeleprompter` floats a narrow speaker-notes column optimized for **invisible eye contact** through additive optics: because the Micro-OLEDs add light only toward your eyes, the audience/webcam sees no glowing text or glass reflection.

| Feature | Detail |
| :--- | :--- |
| Eye-contact column | Angular width clamped **6°–18°** (default **14°**); valid only while column width ≤ **18°** (`eyeContactColumnValid`), keeping the presenter's eyes visible and near the camera axis |
| Placement | Anchored just below the camera/line of sight at ~1.0–1.4 m, inside the comfort cone; text sits lower than the eye line so the speaker reads with small saccades, not head turns |
| Dimming | Recommended dimming **0 or 1** only (engine clamps to 0–1); toggles automatically based on ambient lux (>150 lux → level 1, otherwise 0), keeping eyes visible in low light |
| Script format | Words plus cues: `[SLIDE 1: Intro]`, `[NEXT_SLIDE]`, `[PAUSE 2s]` / `[PAUSE 500ms]`, `[EMPHASIS]…[/EMPHASIS]`; parser builds tokens, words, slides, pauses and estimated duration |
| Pacing | `CONSTANT_WPM` (default **145 wpm**, range **80–240**, step 10) or `VOICE_FOLLOW` driven by live on-device STT alignment within a forward lookahead window of **12 words**; fast speech skips ahead, ad-libs pause scroll and count as ad-lib words |
| Live HUD | Current/upcoming word highlight, slide banner, progress bar, pace delta (`+12s ahead` / `−8s behind`), live WPM, pause holds, word-level seek, next/prev slide, restart, finish; status `IDLE/RUNNING/PAUSED/FINISHED` |
| Display | Large type 42–58 px (1.3°–1.8°), amber/crimson or white ink on transparent background, 2–3 lines visible; never opaque backdrop or full white slide |
| Camera & privacy | Teleprompter itself never opens the RGB camera; camera use for recording/calls is explicit, shows the hardware privacy LED, and is never triggered by voice-follow alone unless the user starts a session |
| Storage | Scripts stored locally in encrypted storage; no cloud sync; delete wipes memory buffers |

**Positioning worked example:** phone on a stand at 1.2 m; the RGB camera sits 15 mm above the optical center. Place the note column at 18° angular width below the lens axis; reading a 50 px word (≈ 1.6°) requires a tiny eye movement inside the column, so on-camera gaze stays centered on the lens. Keep lines short (≤ 6–8 words) and the look-ahead at 12 words to avoid scanning.

### 7.5 `LanClipboardSync` — AES-256-GCM LAN clipboard with 30s secret auto-wipe

`LanClipboardSync` syncs clipboard text/links/images between the user's paired Aura glasses and devices on the **same LAN**, end-to-end encrypted, with automatic destruction of sensitive entries.

**Cryptography & transport:**

| Layer | Design |
| :--- | :--- |
| Pairing | Out-of-band QR/pairing code between Aura and trusted device; devices exchange ephemeral **X25519** keys; user confirms a short numeric fingerprint on both screens |
| Key derivation | X25519 shared secret → **HKDF-SHA256** with per-session salt → 256-bit session key (`AES-256-GCM`); keys live only in memory, rekey every 24 h or 2³² messages |
| Nonce | 12-byte **96-bit nonce** = 4-byte session epoch + 8-byte monotonic message counter; never reused; counter persisted across reconnects within an epoch |
| AAD | Authenticated metadata: `version`, `senderId`, `seq`, `kind`, `timestamp` — tampering breaks authentication |
| Replay protection | 64-message sliding replay window + ±60 s clock-skew check; duplicate/old seq dropped |
| Envelope | `{v, senderId, seq, epoch, ts, kind, len, nonce, ciphertext, tag}`; payload max **64 KiB** standard, chunked frames up to **1 MiB** for images |
| Transport | mDNS discovery (`_bloodaura-clip._udp.local`) on local subnet; direct QUIC/TLS 1.3 datagrams between paired devices; **LAN only**, no relay, no cloud, no internet fallback |
| Application layer | App-level AES-256-GCM provides end-to-end confidentiality/authenticity even over local transport; pair trust is pinned per device id |

**Envelope example (schema illustration, values are placeholders):**

```json
{
  "v": 1,
  "senderId": "aura-glasses",
  "seq": 1042,
  "epoch": 1,
  "ts": 1798400000000,
  "kind": "text",
  "len": 58,
  "nonce": "<12-byte-base64>",
  "ciphertext": "<base64>",
  "tag": "<16-byte-base64>"
}
```

**Data lifecycle & secret auto-wipe:**

| Item | Behavior |
| :--- | :--- |
| Ordinary clipboard text/link/image | Synced to paired devices; retained in local 10-item encrypted ring / in-memory clipboard TTL **5 min**; optional system clipboard integration with sensitive flag |
| **Secret-marked entry** | Detected via OS `EXTRA_IS_SENSITIVE` clipboard flag, manual "Secret" toggle, or high-confidence secret-shaped content; marked `sensitive=true` inside the encrypted envelope and **auto-wiped after 30 s** |
| 30 s wipe scope | Recipient clipboard cleared if still holding the entry, notification shade item removed, in-memory plaintext zeroized (`ByteArray.fill(0)`), not written to history, excluded from keyboard learning/suggestion, suppressed from Recents/screenshots, no re-broadcast |
| History | Only non-secret text/link kinds kept (10 entries); images kept only as transient blobs until TTL; delete-all zeroizes ring buffers and revokes epoch keys |
| User controls | Per-device enable/disable, "pause sync", "forget device" (removes pinned keys), per-item "Secret" toggle, wipe-now action |
| Anti-abuse | Only foreground/visible clipboard changes sync; rate limit 10 messages/min per device; no auto-paste, no auto-open links without confirmation; oversized or executable-looking files rejected (text/image only) |

**Clipboard workflow:** copy a verification code on the phone → it arrives in Aura's clipboard pill marked `SECRET · 29s` → paste into SSH/API field with pinch-hold → at 0 s the clipboard clears and the in-memory buffer is zeroized. Check that recents, notifications and Kanban/Quick Capture did not store the code.

### 7.6 Meeting & focus flow (combined)

1. **Before the call:** Calendar HUD shows the next meeting + join link; World Clock confirms the slot is not in a red off-hours band for the team.
2. **Start the call:** pinch the join link → meeting opens in a web panel; Pomodoro pause or defer eye-rest for 5 min if needed.
3. **Present:** open `SpatialTeleprompter` at dimming 0/1, 14° column, 145 wpm or voice-follow; keep the column just below the camera axis; RGB LED confirms active camera.
4. **Share secrets:** copy a one-time code from phone via LAN clipboard; it auto-wipes in 30 s.
5. **After the call:** resume Pomodoro; the break prompt dims optics to 0–1 for 20 s and shows the 20-ft horizon cue.

---

## 8. Cross-Subsystem Architecture & Resource Envelopes

```mermaid
flowchart TB
    subgraph MODES["Aura Modes · 90 Hz / 120 Hz · 5-Level Dimming"]
        CC["Command Center<br/>dim 2 · 90 Hz · 24°"]
        FP["Focus Pod<br/>dim 3 · 90 Hz · 12°"]
        HG["Hyper Gaming<br/>dim 4 · 120 Hz · 30°"]
    end
    subgraph PROD["Productivity · feature-workspace/productivity"]
        RMM["RemoteMultiMonitorClient"]
        TWM["SpatialTilingWindowManager"]
        TERM["SpatialTerminalEmulator"]
        DOC["SpatialDocumentReader"]
        KAN["SpatialKanbanBoard"]
        QC["SpatialQuickCaptureInbox"]
        MATH["SpatialMathWorkbench"]
        CAL["SpatialCalendarHud"]
        POM["DeepWorkPomodoroEngine"]
        WC["WorldClockPlanner"]
        TEL["SpatialTeleprompter"]
        CLIP["LanClipboardSync"]
    end
    subgraph DEV["DevTools · feature-workspace/devtools"]
        GHD["GitHubSpatialDashboard"]
        DIFF["SpatialCodeDiffViewer"]
        API["SpatialApiWorkbench"]
        HUD["SpatialDevInspectorHud"]
        LOG["SpatialLogStreamAnalyzer"]
    end
    subgraph CORE["Core · XR · Voice · Neuro"]
        BUS["AuraBus · 24 commands · 5 modes"]
        X1S["XREAL X1S · 3 ms MTP · 70° FOV"]
        TTS["NeuTTS Mini 1 · 24 kHz · ~47 ms TTFA"]
        KEEP["Android Keystore · encrypted local stores"]
    end
    CC --> PROD
    CC --> DEV
    FP --> POM
    FP --> TEL
    HG --> HUD
    PROD --> BUS
    DEV --> BUS
    BUS --> X1S
    DOC --> TTS
    GHD --> TTS
    CAL --> TTS
    POM --> TTS
    TEL --> TTS
    PROD --> KEEP
    DEV --> KEEP
    QC --> KAN
    GHD --> DIFF
    CAL --> WC
    CLIP --> TERM
    CLIP --> API
```

### 8.1 Protocol mapping — all 24 existing commands

No new wire commands are introduced. Wave 8 subsystems compile their actions into the canonical 24-command catalog:

| # | Command | Wave 8 producers |
| :---: | :--- | :--- |
| 1 | `open_app` | Remote displays, Terminal, GitHub, API workbench, devtools panels, Reader, Kanban, Quick Capture, Math, Calendar, Teleprompter |
| 2 | `close_app` | Tiling WM close/park, review/eval cleanup |
| 3 | `focus_window` | Tiling focus, Monocle, Remote monitor focus, pane focus |
| 4 | `arrange_workspace` | Tiling layouts (master-stack, BSP, panoramic, auto-grid), remote monitor arc placement |
| 5 | `move_resize_window` | Tiling ratio changes, panel resizing, teleprompter/reader sizing |
| 6 | `pin_window` | Pin Kanban 6DoF anchor, pin Calendar HUD, pin Remote monitor |
| 7 | `switch_mode` | Pomodoro enters `focus_pod` / restores previous; teleprompter; dev HUD 120 Hz tests |
| 8 | `set_electrochromic_dimming` | Pomodoro focus/break automation, teleprompter 0–1, reader dimming presets, dev break |
| 9 | `set_refresh_rate` | 120 Hz gaming-frame profiling, 90 Hz work default |
| 10 | `set_display_brightness` | Reader daylight mode, dev room-light adjustments |
| 11 | `media_control` | Reader narration playback, break ambient soundscape |
| 12 | `audio_control` | Spatial voice brief output, `voice_clarity` EQ for meetings/teleprompter |
| 13 | `launch_blood_xr_world` | Quick Capture from a Blood XR world, dev scene testing |
| 14 | `mutate_xr_scene` | Kanban/Quick Capture scene anchors, Dev Inspector debug overlays |
| 15 | `gaming_profile` | Not used by Wave 8 productivity (reserved) |
| 16 | `set_voice_persona` | Voice briefs, narration, calendar alerts persona |
| 17 | `start_voice_clone` | Optional personal voice for briefs/narration (local 5–8 s clone) |
| 18 | `save_workspace_snapshot` | Save multi-monitor bridge, tiling layout, Kanban board, reader position |
| 19 | `load_workspace_snapshot` | Restore any saved productivity session |
| 20 | `recenter_space` | Recover lost anchors, recenter teleprompter/reader |
| 21 | `toggle_hand_rays` | Remote desktop/tiling hand aiming helper |
| 22 | `customize_theme` | Reader theme, diff palette accents, additive chrome |
| 23 | `list_open_windows` | Tiling WM inventory, remote monitor panel list |
| 24 | `capture_spatial_moment` | Quick Capture attachment, review evidence, teleprompter still |

### 8.2 Resource envelopes (Snapdragon Reality Elite)

Budgets measured against the 48 TOPS NPU, 12/16 GB RAM puck and 4,455 mAh / 34.84 Wh battery, with Command Center 90 Hz and 3–5 active panels.

| Subsystem | CPU | GPU | NPU | RAM | Notes |
| :--- | :---: | :---: | :---: | :---: | :--- |
| `RemoteMultiMonitorClient` (5 displays, 1 focused + 2 visible) | 6–12% | HW decode 8–15% | 1–2% | 260–380 MB | Add ~45 MB per extra active decoder surface; hibernated monitors 0 |
| `SpatialTilingWindowManager` | < 1% | 1% | – | 18 MB | Pure angular solver; allocations only on gesture end |
| `SpatialTerminalEmulator` (3 panes) | 1–3% | 1% | – | 24 MB | 120×36×2 cell buffers; 5k-line scrollback per pane |
| `GitHubSpatialDashboard` + `SpatialCodeDiffViewer` | 2–4% | 4–6% | 3–5% (ranking/voice) | 60–140 MB | Diff virtualization dominates RAM with very large files |
| `SpatialApiWorkbench` | 1–2% | 1% | – | 20 MB | Network-dominated |
| `SpatialDevInspectorHud` | 1–2% | 2% | – | 12 MB | Zero-alloc hot path; overlay only when visible |
| `SpatialLogStreamAnalyzer` | 2–4% | < 1% | – | 48 MB | 20k-line / 8 MB ring + normalized template index |
| `SpatialDocumentReader` | 2–3% | 3% | 5–8% (TTS/STT optional) | 80 MB | Pagination cached per layout |
| `SpatialKanbanBoard` | 1% | 2% | – | 32 MB | 6DoF anchors + card stack |
| `SpatialQuickCaptureInbox` | 2% | 1% | 10–15% (Whisper STT bursts) | 40 MB | Offline model shared with voice engine |
| `SpatialMathWorkbench` | 1% | 2% | – | 16 MB | Native typesetting |
| `SpatialCalendarHud` | < 1% | < 1% | – | 8 MB | Recurrence cache 90-day horizon |
| `DeepWorkPomodoroEngine` | < 1% | – | – | 4 MB | Deterministic tick |
| `WorldClockPlanner` | < 1% | < 1% | – | 4 MB | 96-slot day evaluation |
| `SpatialTeleprompter` | 1–2% | 1% | 4–6% (voice-follow STT) | 12 MB | Constant-WPM mode needs no NPU |
| `LanClipboardSync` | < 1% | – | – | 6 MB | AES-GCM via hardware crypto |

### 8.3 Data, persistence & privacy boundary

| Data | Storage | Protection |
| :--- | :--- | :--- |
| Host credentials, Keystore SSH keys, GitHub token, API env secrets | Android Keystore / hardware-backed encrypted vault | Never displayed after entry, excluded from logs, snapshots and clipboard sync |
| Workspace snapshots (panels, tiling trees, monitor layout, reader page) | Local app-private encrypted store | No secrets included; portable layout only |
| GitHub cache, PR drafts, API history | Local encrypted database | Redacted before write |
| Reader library, annotations, Kanban board, Quick Capture inbox | Local encrypted database + user-selected SAF export | Export only on explicit user action |
| Calendar `.ics` data | Local encrypted database | No third-party sync; titles hidden in Discreet mode |
| LAN clipboard payloads | Memory + transient encrypted ring | Secret entries auto-wipe in 30 s; LAN only |
| Dev Inspector / Logcat exports | User-chosen SAF file | Logs redacted before export |

---

## 9. Ergonomic Guidelines for Pro Productivity

### 9.1 Angular layout blueprint (70° FOV · 32 PPD)

| Zone | Angular position | Contents | Rule |
| :--- | :--- | :--- | :--- |
| Focus header | Top of `54° × 34°` cone | App title, status pills, timer ring, countdown | Always legible with gaze alone; ≤ 3° tall |
| Active work | Center of cone (±27° × ±17°) | Editor, diff, terminal, API response, reader page | Primary target; nothing overlaps it |
| Glance row | Left/right of cone at ±18°–±27° | PR list, file tree, terminal panes, calendar strip | Secondary; larger type ≥ 0.7° |
| Peripheral dashboards | ±27°–±42° yaw | Sparkline HUD, world-clock ring, monitor flanks, pomodoro progress | Read with quick glance; never sustained typing |
| Upper/lower aux | Pitch +14° / −12° | Voice captions, teleprompter column, doc TOC | Lower teleprompter column stays ≤ 18° wide |
| Parked carousel | Beyond ±42° | Additional apps, outer bridge monitors | Hibernated until head/gaze wake |

### 9.2 Typography & color tokens

| Token | Hex | Use |
| :--- | :--- | :--- |
| Blood Crimson | `#FF3B5C` | Errors, deletions, destructive actions, critical alerts, P0 |
| Prism Cyan | `#38BDF8` | Focus rims, links, selection outlines, tracking state |
| Emerald | `#34D399` | Additions, passing checks, on-budget frame rate |
| Amber | `#F5B942` | Warnings, stretch hours, highlights, P1/paused |
| Violet | `#A78BFA` | Secondary accents, voice/thinking states |
| Cloud White | `#F8FAFC` | Primary text, cursor, headings |

- **Type scale at 32 PPD:** micro 0.35°, caption/terminal cell 0.50°, body/code 0.70–0.80° (22–26 px), headings 1.0–1.25°, teleprompter 1.3–1.8°, HUD numerals 1.0–1.25°.
- **Never below 0.5°** for sustained reading; terminal cells never below 16 px; diff lines never below 20 px.
- **Line measure:** 45–80 characters for prose (reader default 74), code lines ideally ≤ 100 characters; turn on soft wrap for reading, keep wrap off for code/diff and pan horizontally.
- **Contrast:** body text uses full luminance; dimmed metadata stays ≥ 60% luminance. In bright rooms raise brightness (up to **1050 nits**) and dimming `3–5`, not card opacity.
- **Emissive budget:** background fills ≤ 12% emission; avoid large saturated blocks of color; prefer rims, gutters and glyph color.

### 9.3 Mode, brightness & dimming matrix

| Situation | Mode | Dimming | Refresh | Brightness | Notes |
| :--- | :--- | :---: | :---: | :---: | :--- |
| Indoor desk, bright room | `command_center` | 2–3 | 90 Hz | 60–80% | Default productivity |
| Indoor dim room / evening | `command_center` | 1–2 | 90 Hz | 35–55% | Avoid halation |
| Deep focus / reading / teleprompter | `focus_pod` | 3 (prompter 0–1) | 90 Hz | 40–65% | Distraction shield on |
| 120 Hz profiling / game | `hyper_gaming` | 4 | 120 Hz | 55–75% | Keep cooling vents clear |
| Daylight outdoors | `command_center` | 4–5 | 90 Hz | 90–100% (up to 1050 nits) | Larger type, high-contrast theme |
| Cinema / video break | `imax_cinema` | 5 | 90 Hz | 50–70% | Not for sustained text |
| Pass-through / walking | `spatial_party` | 0–1 | 90 Hz | 30–50% | Quick Capture, clipboard only |

### 9.4 Eye, neck and session hygiene

1. **20-20-20:** automated in Pomodoro — every 20 minutes look at something ~20 feet (6 m) away for 20 seconds; dimming drops to 0–1 and panels fade so the eye actually focuses at distance.
2. **Micro-breaks:** 5 minutes every 30–45 minutes; stand, roll shoulders, look across the room. Save snapshots before long breaks (`save_workspace_snapshot`).
3. **Neck neutral:** keep primary content at eye height and inside the central 54° × 34°. If you find yourself turning > 30° repeatedly, move the window into the comfort cone or use the 360° carousel/wake rather than craning.
4. **Limit active layers:** at most one focused surface, 2–3 glance panes, and 1–2 peripheral HUDs. Hide the Dev Inspector when not measuring (`HIDDEN`).
5. **Motion comfort:** keep panels at radius ≥ 1.4 m; avoid rapid curvature changes while reading; 120 Hz motion for scrolling with 90 Hz default.
6. **Visual rest at night:** use Warm Amber Night in the reader and lower brightness to avoid halation; enable auto electrochromic dimming for changing room light.
7. **Hand rest:** use the Puck touchpad or BT keyboard/mouse for long terminal/coding sessions; alternate hands-first gestures with forearm support to avoid gorilla-arm fatigue.

---

## 10. Master Quick-Start Workflows

### 10.1 Developer morning setup

1. `switch_mode(mode="command_center")` · `set_refresh_rate(hz=90)` · confirm dimming `2`.
2. Pair the workstation via `RemoteMultiMonitorClient`; pick `command_bridge_5` (or `triple_dev`) → verify 4:4:4 focused stream and 60% focus allocation.
3. `arrange_workspace(layout="panoramic_arc", curvatureDeg=30)`; open Terminal on inner-left, GitHub dashboard on inner-right, outer flanks for docs/monitoring.
4. Open `SpatialTerminalEmulator` with your Keystore SSH profile; split panes for build + logs.
5. Start `DeepWorkPomodoroEngine` with `deep_work_50_10` and tag `coding`; distraction shield on.
6. `save_workspace_snapshot(name="dev morning")`.

### 10.2 PR review flow

1. GitHub dashboard ranks the top PR; press **Brief** for a ≤ 28-word NeuTTS summary of the top 3.
2. Open the PR in `SpatialCodeDiffViewer`; side-by-side mode, step hunks with `J`/`K` or wrist flick.
3. Gaze + pinch a line to add an inline comment anchored to `(path, line, side, commit)`; it joins the pending review batch.
4. Submit `REQUEST_CHANGES`, `APPROVE`, or `COMMENT`; export the review draft as Markdown/JSON if needed.
5. Failed required checks automatically rise to P0 on the next dashboard poll.

### 10.3 Bug reproduction & triage flow

1. Open `SpatialLogStreamAnalyzer`, filter `E`/`F` and your PID; reproduce the issue.
2. Freeze the log on the burst; expand the top-ranked cluster (normalized template + top stack frame) and note the sample lines.
3. Reproduce the API call in `SpatialApiWorkbench` with an env-locked auth alias; compare timing waterfall and pretty JSON.
4. Export a redacted cURL command for the bug report.
5. If performance-related, open `SpatialDevInspectorHud` in 120 Hz `GRAPH_STRIP`: watch the 120-sample sparkline, p99 vs 6.67 ms alert, thermal tier and anchor drift overlay; export JSON/CSV.

### 10.4 Research → note → Kanban → Obsidian flow

1. Import a Markdown/PDF/ePub into `SpatialDocumentReader`; read page-by-page at ~74 chars/line; highlight passages or listen via NeuTTS narration.
2. `capture_spatial_moment` or voice **Capture** into `SpatialQuickCaptureInbox` with `#tags`.
3. Convert captures into Kanban cards (columns backlog → in-progress WIP 3 → review WIP 5 → done); group related stickies within 0.45 m into clusters; optionally K-Means cluster for affinity review.
4. Export the inbox to Obsidian as YAML-frontmatter Markdown files via SAF.
5. Verify a calculation in `SpatialMathWorkbench` (e.g., panel curvature or diopter) and paste the LaTeX into the note.

### 10.5 Distributed team & presentation flow

1. Import `.ics` into `SpatialCalendarHud`; verify next meeting countdown and join link.
2. Open `WorldClockPlanner`; select team cities; check the 24h ring/slot scores for a GREEN or AMBER window; export `.ics` if rescheduling.
3. Join the meeting in a web panel; open `SpatialTeleprompter` at dimming 0–1 with a 14°–18° column and 145 wpm or voice-follow.
4. Use `LanClipboardSync` between phone and Aura for links/codes; secret entries show a 30 s wipe countdown and disappear from clipboard/history.
5. End with the Pomodoro break prompt: look 20 ft away for 20 s while the optics dim to 0–1.

---

## 11. Master Troubleshooting Matrix

| Symptom | Subsystem | Likely cause | Fix |
| :--- | :--- | :--- | :--- |
| Focused remote monitor blurry | `RemoteMultiMonitorClient` | Fell back to 4:2:0 / scaled tier | Focus monitor with gaze+pinch; ensure ≥ 60 Mbps; 6 GHz Wi-Fi; check host encoder |
| Cursor offset on portrait monitor | `RemoteMultiMonitorClient` | Rotation/DPI mismatch in host agent | Re-pair agent; set portrait rotation 90° CW vs 270° to match OS; verify scale |
| Remote frame stutters every few seconds | `RemoteMultiMonitorClient` | Peripheral streams starving focus / Wi-Fi retries | Park outer flanks (head turn away), lower peripheral FPS, wire host |
| Panels overlap after relayout | `SpatialTilingWindowManager` | Min pane width/gap clamping conflict | Reduce pane count or enter Monocle; re-run `arrange_workspace`; check gap ≥ 0.8° |
| Monocle exit moves windows | `SpatialTilingWindowManager` | Window tree changed while zoomed | Close new panel before exit; restore snapshot if needed |
| Terminal text unreadable in bright room | `SpatialTerminalEmulator` | Low-luminance ANSI colors over bright background | Switch to High-Contrast Daylight theme; raise brightness/dimming; enable luminance floor |
| Keys duplicated or delayed | `SpatialTerminalEmulator` | 2.4 GHz interference or key repeat | Use BT 5.3 keyboard, 6 GHz Wi-Fi; reduce pane blur; reconnect SSH |
| Terminal background opaque white | `SpatialTerminalEmulator` | `Solid TUI mode` / app painted white bg | Disable Solid TUI; reset theme to Obsidian Transparent |
| GitHub dashboard stale | `GitHubSpatialDashboard` | Rate limit / background poll interval, token expired | Check rate-limit pill; wait for backoff; re-auth Device Flow; pull to refresh |
| Intra-line diff slow on huge file | `SpatialCodeDiffViewer` | Huge paired lines exceed DP budget | Falls back automatically beyond 1.5M cells; focus hunk or collapse generated files |
| Review comment lands on wrong line | `SpatialCodeDiffViewer` | PR head moved after anchor captured | Re-open diff; anchor re-resolves by hunk context; refresh PR |
| cURL export contains secret | `SpatialApiWorkbench` | Inline secret not mapped to env alias | Replace literal with `{{env_var}}` auth; use biometric-confirmed unredacted copy only; rotate credential |
| API shows latency but content missing | `SpatialApiWorkbench` | Response > memory/view limit or binary body | Inspect headers/status; save response to file; stream/chunk large payload |
| Sparkline flat or empty | `SpatialDevInspectorHud` | No frames recorded / wrong refresh profile | Ensure `recordFrame()` called per frame; match profile to actual refresh (72/90/120) |
| p99 alert fires at 6.67 ms | `SpatialDevInspectorHud` | Threshold is 80% of 8.33 ms @ 120 Hz | Expected warning; optimize frame or run at 90 Hz |
| WASM growth alert after launch | `SpatialDevInspectorHud` | Warmup baseline captured too early | Complete 120-frame warmup before measuring; check scene allocations after warmup |
| Anchor drift warning > 15 mm | `SpatialDevInspectorHud` / Kanban | Weak texture, lighting change, SLAM relocalization | Improve lighting/texture; recenter space; re-pin Kanban anchor |
| Logcat shows too many clusters | `SpatialLogStreamAnalyzer` | Low burst threshold / noisy debug logs | Raise min level to W/E/F, filter PID, narrow time window, freeze during repro |
| Reader page is blank | `SpatialDocumentReader` | Image-only PDF / unsupported format | Use text-based PDF/ePub/Markdown; check import notice; fall back to OCR externally |
| Teleprompter eyes drift visibly on camera | `SpatialTeleprompter` | Column width > 18° or too far off axis | Reduce column to 6–14°; place just below camera axis; shorten lines; keep den 0–1 |
| Voice-follow scroll jumps | `SpatialTeleprompter` | STT lag / ad-libs / noisy room | Use constant WPM mode; keep 12-word lookahead; use 4-mic beamforming close talk |
| Pomodoro didn't switch dimming | `DeepWorkPomodoroEngine` | Host shell didn't apply automation commands | Register automation listener; verify `switch_mode`/`set_electrochromic_dimming` dispatch; check current mode override |
| World Clock shows no GREEN window | `WorldClockPlanner` | Team spans > 12 h zones | Use AMBER stretch windows or split meetings; review fallback partial-overlap windows |
| Clipboard sync not discovering peer | `LanClipboardSync` | AP isolation / different VLAN / mDNS blocked | Same subnet, disable client isolation, allow mDNS; re-pair via QR |
| Secret didn't wipe after 30 s | `LanClipboardSync` | Entry not marked sensitive / OS clipboard owner changed | Toggle Secret manually; re-copy from Aura; ensure clipboard manager respects clear command; update app |

---

## 12. Verification Checklist & Related Documents

### 12.1 Acceptance checklist for Wave 8

- [ ] `RemoteMultiMonitorClient` supports all four topologies and 5 virtual displays, with measured focused-monitor share ≈ 60%.
- [ ] Gaze dwell + pinch teleports cursor; landscape/portrait/HiDPI transforms verified on each monitor with no mirroring.
- [ ] `SpatialTilingWindowManager` passes zero-overlap invariant for Master-Stack, BSP, Panoramic Columns and Auto-Grid at all pane counts; Monocle restores exact anchors.
- [ ] `SpatialTerminalEmulator` renders 120×36 at 1:1 with 1920×1200, transparent default background, 24-bit SGR, pane splits, Ctrl+R reverse search and Keystore-only SSH keys.
- [ ] `GitHubSpatialDashboard` ranking weights and P0–P3 tiers match Section 4.3; NeuTTS brief ≤ 28 words; diff intra-line cap 1.5M cells; inline review comments anchor on path/line/side/commit.
- [ ] `SpatialApiWorkbench` cURL round-trip and redaction tests pass; TLS verification cannot be disabled.
- [ ] `SpatialDevInspectorHud` ring capacity 120, zero-alloc `recordFrame`, 2× budget sparkline scale, 80% p99 alert, 15/30 mm drift thresholds, 43/46 °C thermal thresholds, 12/16 GB ceiling, JSON/CSV export.
- [ ] `SpatialLogStreamAnalyzer` normalizes templates, detects bursts (5-in-10s or 3× baseline), ranks with level weights and redacts exports.
- [ ] `SpatialDocumentReader` pagination defaults 18 sp / 2.0 m / 74 chars × 26 lines with clamps 45–80 / 14–36, four themes, Transparent default.
- [ ] `SpatialKanbanBoard` WIP limits 3/5, proximity radius 0.45 m union-find clusters, deterministic K-Means, 6DoF anchor persistence, 30-step undo.
- [ ] `SpatialQuickCaptureInbox` voice/text/share capture offline; Obsidian YAML frontmatter export.
- [ ] `SpatialMathWorkbench` recursive-descent evaluation with depth 64, unit dimensional checks, optics conversions (diopter, lens, curvature, PPD, Wh).
- [ ] `SpatialCalendarHud` RFC 5545 parsing with RRULE/EXDATE/TZID/VALARM, 15/5/1 min alerts, join-link detection.
- [ ] `DeepWorkPomodoroEngine` presets/clamps match Section 7.2, 20-20-20 eye-rest prompt 20 ft/20 s, distraction shield, analytics JSON round-trip.
- [ ] `WorldClockPlanner` 96 × 30-min slots, score (100/55 weights), 2-hour stretch, 12 max windows, DST-correct snapshots.
- [ ] `SpatialTeleprompter` clamp 6–18° column (default 14°), dimming 0–1, WPM 80–240 default 145, 12-word lookahead, cues.
- [ ] `LanClipboardSync` X25519 + HKDF-SHA256 + AES-256-GCM, 12-byte nonce/epoch+counter, 64-seq replay window, 30 s secret wipe.
- [ ] Every surface follows additive optics: `#000000` transparent, no opaque cards, 1.5dp luminous rims, 54° × 34° comfort cone.
- [ ] No secrets in logs, snapshots, exports, docs or code samples.

### 12.2 Related documents

- [SPECS_XREAL_AURA.md](SPECS_XREAL_AURA.md) — hardware constants, additive optics, FOV rules
- [ARCHITECTURE.md](ARCHITECTURE.md) — module map, protocol surface, engine layout
- [GESTURES_AND_UX.md](GESTURES_AND_UX.md) — palm radial wheel, pinch-drag, gaze+pinch, recenter, input ergonomics
- [CINEMA_AND_GAMING.md](CINEMA_AND_GAMING.md) — mode defaults, electrochromic dimming curve, curvature guidance
- [PRO_GAMING_AND_SIM_COCKPIT.md](PRO_GAMING_AND_SIM_COCKPIT.md) — 120 Hz cockpit, HUD patterns, performance budgeting
- [VOICE_AND_OPENAI.md](VOICE_AND_OPENAI.md) — voice commands, NeuTTS Mini 1, spatial audio
- [GITHUB protocol catalog](../shared/protocol/aura_commands.json) — canonical 24 commands and 5 modes
