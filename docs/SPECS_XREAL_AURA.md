# XREAL Aura Hardware Specification & Spatial UX Engineering Guide

Blood Aura is engineered specifically around the real hardware architecture of the **XREAL Aura** (Android XR) split-compute spatial glasses. Every layout, shader, input gesture, and on-device AI budget in Blood Aura maps directly to what the hardware can deliver.

## 1. Hardware Specs Matrix

| Subsystem | Specification | Blood Aura Engineering Exploitation |
| :--- | :--- | :--- |
| **Operating System** | **Android XR** (Jetpack XR SDK + OpenXR + Google Play) | Native `androidx.xr.compose`, `SceneCore`, `ARCore for Jetpack XR`, plus native Blood XR ARM64/OpenXR bridge. |
| **Display Panels** | Dual **Sony Micro-OLED**, `1920 × 1200` per eye (4.61M px total) | Crisp typography at **32 PPD**; sub-pixel tuned spatial chrome & readable multi-window coding/docs. |
| **Optics & FOV** | **70° diagonal FOV**, custom X Prism optical see-through | Wide panoramic workspace arc keeping 3 primary apps in immediate view and unlimited apps parked in a 360° carousel ring. |
| **Optical Blend Mode** | **Additive light** (`BLEND_ADDITIVE`) — pure black (`#000000`) renders **transparent** | Zero heavy opaque backdrops. Luminous thin prism borders, high-contrast typography, and true floating glass ergonomics. |
| **Refresh Rate** | Up to **120 Hz** (72 / 90 / 120 Hz) | 120 Hz unlocked for **Hyper Gaming** & USB-C DP-In; 90 Hz default for **Command Center**; 72 Hz power-saver. |
| **Brightness & Color** | Up to **1050 nits** peak, 100% sRGB, individually calibrated (`ΔE < 3`) | High-legibility outdoor HUDs + cinema-grade color accuracy for movie watching. |
| **Electrochromic Dimming** | **5-level electronic dimming** (manual & auto) | Voice & mode-coupled tinting: Level 0–1 (Passthrough/Party), Level 2 (Command Center), Level 4 (Gaming), Level 5 (IMAX Cinema blackout). |
| **Glasses Co-Processor** | **XREAL X1S Spatial Co-Processor** (~3 ms motion-to-photon) | Rock-solid 3DoF/6DoF display stabilization & ultra-low-latency anchor reprojection at 62–95g glasses weight. |
| **Compute Puck** | **Snapdragon Reality Elite** (48 TOPS NPU), 12/16 GB RAM, 256/512 GB UFS 4.0, 265g, active cooling, 4,455 mAh (34.84 Wh), 57W PD | Effortlessly runs **12+ concurrent spatial apps** + local **NeuTTS Mini 1** (~80 MB Q8_0 GGUF, ~47 ms TTFA on CPU) + Blood XR 3D worlds simultaneously. |
| **Tracking Cameras** | 2 corner world-facing SLAM/hand cameras + 1 high-res RGB camera w/ privacy LED | Native controller-free **26-joint hand tracking**, 6DoF room anchors, and gaze+pinch targeting. |
| **Input Modalities** | Bare hands, **Puck capacitive touchpad**, 4-mic voice, BT 5.3 (KB/mouse/gamepad), fingerprint power button | Seamless hands-first UX (pinch-drag, two-hand scale/curve, palm-up radial menu) + precision puck laser/trackpad + gamepad gaming. |
| **Audio** | Open-ear **Bose EQ spatial speakers** + **4-microphone beamforming array** | Spatialized per-window audio + ultra-clean voice capture for OpenAI Subscription + local NeuTTS Mini 1 voice-to-voice. |
| **I/O & Video** | Wi-Fi 6E, BT 5.3, GNSS, **USB-C DP Alt Mode** video in/out | Plug in a Steam Deck, Switch, PS5, or laptop over USB-C and pin it as a curved 120Hz gaming/desktop panel right inside Blood Aura! |

## 2. Additive Optics Design Rules

1. **Pure Black = Clear Air:** Because XREAL Aura adds light onto the real world, any `#000000` pixel disappears cleanly. Never render drop shadows; instead use luminous rim lighting (`1.5dp` neon crimson `#FF3B5C` or prism cyan `#38BDF8`) to separate overlapping panels.
2. **Center-Weighted Ergonomics (70° FOV):** Keep active window chrome, voice subtitles, and focused app headers within the central `54° × 34°` comfort cone. Peripheral panels curve inward at `18°–42°` so your eyes glance naturally without neck strain.
3. **Hands-First Interaction:** Every action works with bare hands in 1–2 motions:
   - **Pinch + Drag** top bar → reposition in 6DoF space
   - **Two-Hand Pinch + Pull/Twist** → resize & bend screen curvature live
   - **Left Palm-Up Glance** → Bloom the Blood Aura Radial Command Wheel (modes, dimming slider, voice orb, Blood XR worlds)
   - **Quick Wrist Flick** → Park or close window into the orbital dock
   - **Gaze + Pinch** → Interact with distant cinema/wall panels without reaching
   - **Puck Touchpad** → Precision cursor & buttery 120Hz scrolling when hands rest at your sides
