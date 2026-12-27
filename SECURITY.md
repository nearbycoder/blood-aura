# Security Policy

**Blood Aura v1.0.0** is an open-source Android XR spatial OS for **XREAL Aura** that integrates with OpenAI (ChatGPT Subscription OAuth 2.0 PKCE or a bring-your-own API key), downloads gated **NeuTTS Mini 1** weights from Hugging Face, captures mixed-reality stills/clips through Aura's RGB camera, and runs native and WebAssembly **Blood XR** 3D worlds. This document describes our threat model, the controls in the codebase, and how to report vulnerabilities responsibly.

Blood Aura is **MIT-licensed**, has **no analytics, ad, or crash-upload SDKs**, zero npm runtime dependencies, and is designed to keep inference, voice cloning, and workspace data on-device except for the explicit OpenAI text/tool-calling turns.

---

## 1. Supported Versions

| Version | Status |
| :--- | :--- |
| **1.0.x** (current release — Blood Aura v1.0.0) | **Supported ✓** — actively maintained; security fixes on `main` |
| 0.2.x (Wave 2) | Unsupported; upgrade to 1.0.x for the Wave 9–11 security controls |
| 0.1.x and older / forks | Not supported; rebase or cherry-pick fixes yourself |

Security fixes are applied to the `main` branch and released in the next patch/minor version with notes in [CHANGELOG.md](CHANGELOG.md). The Android app targets `compileSdk 36`, `minSdk 28`, and Android XR APIs; keep Android OS/security patches up to date on the Compute Puck.

---

## 2. Security Summary (Blood Aura v1.0.0)

For the complete verified architecture — exact constants, file paths, test counts, trust-boundary diagram, and acceptance checklist — see **[docs/SECURITY_AND_VERIFICATION.md](docs/SECURITY_AND_VERIFICATION.md)**.

Blood Aura v1.0.0 adds defense-in-depth across every trust boundary. Key Wave 9–11 controls:

| Control | What it guarantees | Details |
| :--- | :--- | :--- |
| **LAN clipboard encryption** | **AES-256-GCM** (`LanClipboardSync.kt`): 32-byte key from a 6-digit pairing code + salt, fresh 12-byte IV, 128-bit tag, AAD-bound envelope, RFC-1918/loopback LAN peers only, 30 s sensitive-entry TTL, sensitive entries never persisted | [§2.2](docs/SECURITY_AND_VERIFICATION.md#22-lan-clipboard-sync) |
| **LAN remote authentication** | **HMAC-SHA256** signed requests with a **6-digit** single-use PIN (90 s TTL), 5-attempt / 60 s lockout, 256-bit session token, ±30 s timestamp window + 120 s replay-nonce cache, 3-device cap, 120 msg/s rate limit, LAN-only peers | [§2.3](docs/SECURITY_AND_VERIFICATION.md#23-lan-companion-remote) |
| **OpenAI OAuth 2.0 PKCE** | **RFC 7636 PKCE S256** (64-byte verifier, 32-byte CSRF state compared constant-time), single-use pending login, loopback bound before browser launch, Keystore AES-256-GCM vault, no plaintext fallback | [§2.1](docs/SECURITY_AND_VERIFICATION.md#21-openai-subscription-oauth-20-pkce) |
| **Backup secret exclusion** | **`SecretExclusionStripper`** runs on backup create/import/migrate, strips OAuth/HF/SSH/Wi-Fi/API secrets before the canonical SHA-256 seal; optional PBKDF2 + AES-256-GCM encrypted archive; secret-bearing bundles are rejected even with a valid checksum | [§2.4](docs/SECURITY_AND_VERIFICATION.md#24-signed-checksum-sealed--encrypted-os-backups) |
| **RGB camera LED interlock** | **`AuraPrivacyShield`** / `CameraPrivacyController`: explicit consent + mandatory `ephemeralOnly`, silent shutter/LED-fault denials, 5 s ephemeral frame leases, hardware LED asserted on allowed capture and cleared only when the last lease releases, 512-entry pixel-free audit | [§2.5](docs/SECURITY_AND_VERIFICATION.md#25-camera-privacy-shield--multi-user-guest-demo-sandbox) |
| **Guest sandbox & biometric lock** | **`MultiUserBiometricVault`**: `GUEST_DEMO` blocks OpenAI subscription, private browser tabs, notifications, clipboard, SSH keys, and GitHub sessions; 3-app allowlist; guest session wiped on glasses-off/owner unlock; salted SHA-256 PIN + 5/10-attempt lockout; instant and auto-lock | [§2.5](docs/SECURITY_AND_VERIFICATION.md#25-camera-privacy-shield--multi-user-guest-demo-sandbox) |
| **Blood XR WASM sandbox** | **`BxrAbiFrameValidator`** (20 ABI violation bits, quarantine after 3 corrupt frames) + **`WasmExecutionGuard`** (64 KiB pages, 8 MB soft / 32 MB hard ceiling, zero growth after warmup, instruction fuel, thermal scaling, capability sandbox with network un-grantable), plus crash-isolated supervisor and atomic LAN hot-reload rollback | [§3](docs/SECURITY_AND_VERIFICATION.md#3-blood-xr-wasm-sandbox--120hz-safety-guarantees) |
| **R8 / ProGuard release rules** | **8-module** release keep rules (app + 7 module `consumer-rules.pro` files): manifest components, kotlinx.serialization, JNI native methods and callbacks preserved; release `Log.v`/`Log.d` stripped; enforced by `tests/proguard-rules.test.mjs` | [§4](docs/SECURITY_AND_VERIFICATION.md#4-r8--proguard-release-hardening) |

### 2.1 One-Command Verification

```bash
node tools/security-audit-cli.mjs --strict
```

Expected on v1.0.0: **`100/100 · Grade A+`** — 16/16 checks passed, 0 skipped (supply chain, crypto/privacy controls, PII redaction, static hygiene, R8/ProGuard, 9/9 WASM headers + SHA-256 checksums, protocol manifest integrity). `--strict` exits non-zero on any failed or skipped check. See [§5.5](docs/SECURITY_AND_VERIFICATION.md#55-security-audit-cli--static-audit-gates) and [§5.7](docs/SECURITY_AND_VERIFICATION.md#57-local-gate-runbook) for the full verification matrix.

---

## 3. Reporting a Vulnerability

**Please do not open a public GitHub issue, discussion, or PR for a security vulnerability.**

- **Preferred:** use GitHub **Private Vulnerability Reporting** (Security Advisories) on the repository:
  <https://github.com/nearbycoder/blood-aura/security/advisories/new>
- If private reporting is unavailable, contact the maintainer privately via the GitHub account [@nearbycoder](https://github.com/nearbycoder) and ask for a secure channel before sharing details.

### What to include

- Affected component (e.g., `feature-openai`, `native-neutts`, `native-bloodxr`, `xr-engine`, `site`, `app` manifest) and version/commit.
- Impact and a clear proof-of-concept or reproduction steps (minimal test project, crafted intent/URL, or malicious Blood XR package).
- Any logs or screenshots **with tokens, API keys, personal data, and raw camera/mic content redacted**.
- Suggested fix or mitigation, if you have one.

### What to expect

- We aim to acknowledge reports within **3 business days** and complete initial triage within **7 business days** (best effort; this is a volunteer open-source project).
- We will confirm the issue, coordinate a fix and release, and keep you updated on material progress.
- **Coordinated disclosure:** we ask for **90 days** (or an agreed shorter window once a fix ships) before public disclosure. We will credit reporters in the advisory/release notes unless you prefer to remain anonymous.
- There is currently **no paid bug-bounty program**; we do not promise monetary rewards.
- **Safe harbor:** good-faith research that follows this policy, avoids privacy violations, avoids degrading other users' service, and does not exfiltrate data will not be pursued by the maintainers. Do not test against accounts, devices, or infrastructure you do not own or have permission to use.

### In scope

- The Blood Aura repository: Android app and modules (`android/`), shared protocol (`shared/protocol/`), Blood XR stage and vendored engine (`xr-engine/`, `vendor/blood-xr/`), native JNI/CMake host, web showcase/simulator (`site/`, `tools/`).
- Authentication/token handling: OpenAI OAuth PKCE flow, loopback/custom-scheme callback handling, token store, refresh, sign-out; Hugging Face token handling and model download verification.
- Privacy controls: camera capture/privacy LED state, `AuraPrivacyShield` interlock, microphone/voice processing behavior, `MultiUserBiometricVault` guest sandbox and biometric lockout, local storage of voice clones/captures/workspace snapshots, transcript redaction and password-field shielding, absence of telemetry.
- LAN and mobile boundaries: LAN clipboard AES-256-GCM envelopes, LAN companion remote 6-digit PIN/HMAC-SHA256 request signing, Blood XR LAN hot reload, QR/deep-link/phone beam validation, profile backup `SecretExclusionStripper` and encrypted archive.
- Input/parsing boundaries: protocol codec, JSON/SSE parsing, OAuth redirect URI parsing, `BxrAbiFrameValidator`/`WasmExecutionGuard` WASM sandbox host validation, shell/launch intents, web simulator XSS/URL handling.
- Build/release hardening: the 8-module R8/ProGuard rule set, static security audit CLI, and CI verification gates.

### Out of scope

- Vulnerabilities in XREAL Aura hardware/firmware, the Android OS/Google Play services, OpenAI/ChatGPT or Hugging Face/Neuphonic servers, or third-party apps you open in a Blood Aura panel.
- Physical attacks requiring an unlocked bootloader/rooted device or hardware modification, unless Blood Aura itself significantly worsens the impact (for example storing secrets in plaintext).
- Social engineering, phishing, spam, and volumetric denial-of-service.
- License/terms violations (NeuTTS Open License 1.1, OpenAI terms, service quotas) with no security impact.
- Missing hardening measures listed as “known limitations” below unless a concrete exploit path is demonstrated; **new bypasses of the controls in §5 are in scope**.

---

## 4. Threat Model

### 4.1 Assets

| Asset | Where it lives | Why it matters |
| :--- | :--- | :--- |
| OpenAI OAuth tokens (`access_token`, `refresh_token`, `id_token`), account id/email/plan, or optional API key | Android Keystore-backed `EncryptedSharedPreferences` (`blood_aura_openai_auth`) | Unauthorized use of the user's ChatGPT/OpenAI account and tool-calling agent |
| Hugging Face read token | **In memory only** during a model download call | Access to the user's gated Hugging Face repos |
| NeuTTS weights, 22 stock voices, Japanese dictionary, cloned voices (`.mtv`, `.meta.json`) | App-private `filesDir/neutts/` | Local voice data; cloning sample is biometric-adjacent |
| Voice audio, transcripts, assistant replies, word timings | In-memory streams/telemetry; Android `SpeechRecognizer`/optional local STT | Private conversation content |
| Workspace state, window titles/targets, snapshots, themes | In-memory + `filesDir/workspace_snapshots.json`; OpenAI system-prompt summary | Reveals apps and activities on the user's device |
| Persona/memory preferences (preferred apps, curvature, dimming habits, aliases, facts) | `SpatialMemoryStore` JSON (caller-owned app-private file) + prompt context | Personal preferences injected into AI turns; must stay bounded and user-clearable |
| RGB camera captures (photo / 15 s clip) + metadata | Capture pipeline; metadata under `filesDir/captures/`; optional per-turn `PrivacyVisionContext` frame for OpenAI | Bystander and room privacy; must never be covert or attached without per-turn opt-in + LED acknowledgement |
| 26-joint hand skeleton, head/eye pose, room/planes | Processed by Android XR/OpenXR/ARCore and Blood XR host | Biometric motion data; kept on-device |
| Microphone stream (4-mic array) | Processed locally for VAD/barge-in/cloning; STT path depends on `SpeechRecognizer` vs `LocalSttBridge` | Private audio |
| Blood XR worlds/plugins (WASM or native `.so`) | `xr-engine/`, `site/xr/`, `jniLibs/` | Native code runs with app privileges; web worlds run in browser sandbox |
| USB-C DP-In video feed, Bluetooth gamepad/input | Local hardware/session only | Screen content and input integrity |

### 4.2 Adversaries & attack surfaces

| Threat | Example | Primary mitigations |
| :--- | :--- | :--- |
| **OAuth code interception / CSRF** | Malicious app claims `bloodaura://auth/callback`; attacker injects a callback with their code | RFC 7636 PKCE S256 (verifier never leaves app), 32-byte random `state` compared in constant time, loopback server bound before browser launch, short login timeout, single-use pending login, Custom Tabs (no embedded WebView) |
| **Token theft at rest / from backups** | Device backup extraction or another app reading `shared_prefs` | `EncryptedSharedPreferences` + Android Keystore `MasterKey` (AES-256-GCM), AES-256-SIV keys + AES-256-GCM values; in-memory fallback if Keystore fails; no token logging; Keystore keys are non-exportable |
| **Network attacker / MITM** | Public Wi-Fi intercepting token exchange or API calls | HTTPS to fixed OpenAI/HF/GitHub endpoints; OAuth authorization in trusted Custom Tab; no cleartext endpoints in code; tokens only sent as `Authorization` to the matching host |
| **Malicious Hugging Face/GitHub response** | Compromised mirror or HTML error page served instead of a model | Token sent only to `huggingface.co` for gated files, never to GitHub; `SHA256SUMS` SHA-256 verification when reachable; GGUF magic/min-size checks; atomic `.part` download + rename; temp cleanup |
| **Malicious or compromised web content** | Phishing page in a web panel, XSS in the showcase simulator | Web panel is isolated app content; voice agent only uses its built-in 24-tool schema and workspace summary; site is static, zero telemetry; tests validate DOM/parser behavior; no eval of page content |
| **Malicious Blood XR world/plugin** | Untrusted native `.so` or wasm doing arbitrary file/network access | Native library loading is trusted-code only; `bxr.abi` v1 validates config version, handle and buffer sizes; `BxrAbiFrameValidator` sanitizes 20 violation classes and quarantines a world after 3 corrupt frames; `WasmExecutionGuard` enforces 64 KiB pages, 8 MB soft / 32 MB hard memory ceilings, zero growth after warmup, instruction fuel/thermal scaling, and a capability sandbox where network imports can never be granted; web wasm runs in browser sandbox; Blood XR packages declare `caps: []` and load external files only through host-mediated `LOAD_*` requests; review third-party worlds before bundling |
| **Malicious installed Android app** | App tries to read Blood Aura prefs / send intents | Android app sandbox + Keystore; only `MainActivity` exported (launcher + `bloodaura://auth/callback`), OAuth callbacks validated by PKCE/state; `OAuthCallbackParser` only accepts expected scheme/host/path |
| **Local device access** | Someone picks up an unlocked Puck | Android lock screen/fingerprint power button; `signOut()` clears tokens and cancels pending login; strict workspace data minimization |
| **Prompt injection / tool abuse** | Untrusted text tries to make the voice agent launch apps, capture the room, or sign out | Tool calls are explicit functions with validated parameters against the 24-command schema; capture always reports/flags the privacy LED; dispatcher validates/clamps inputs and rolls back failures; barge-in/stop available; model only receives limited workspace summary (no page content dumped) |
| **Privacy LED bypass** | Any path accessing RGB camera without visible indicator | All capture goes through `capture_spatial_moment` → `SpatialCapture(cameraPrivacyLed = true)` → platform capture; Wave 11 `AuraPrivacyShield`/`CameraPrivacyController` requires explicit consent, `ephemeralOnly = true`, and an active LED self-check, silently denying shutter/LED-fault requests with a pixel-free audit (see §5.3) |
| **LAN eavesdrop / credential stuffing** | Companion remote or clipboard sync over shared Wi-Fi | RFC-1918/loopback peer guards; AES-256-GCM clipboard envelopes with 6-digit pairing code + 30 s sensitive TTL; 6-digit single-use 90 s PIN, 5-attempt/60 s lockout, HMAC-SHA256 signed requests, timestamp window + nonce replay cache, 3-device cap, 120 msg/s limit |
| **Guest Demo data leak** | Shared headset handed to a guest | `MultiUserBiometricVault` guest sandbox blocks OpenAI subscription, private browser tabs, notifications, clipboard, SSH keys, and GitHub sessions; 3-app allowlist; guest session wiped on glasses-off or owner unlock |
| **Secret leakage in profile backup** | Exported backup or tampered import | Mandatory `SecretExclusionStripper` on create/import/migrate + canonical SHA-256 seal; optional PBKDF2 + AES-256-GCM archive; secret-bearing imports rejected even with a valid checksum |
| **Crafted protocol/state input** | Huge/negative numbers, malformed hex, overflowing indices, unknown enum | Kotlin serialization + explicit validation/clamping in dispatcher (`level 0..5`, `hz ∈ {72,90,120}`, `width 0.35–4.0 m`, `curve 0–60°`, hex regex, scale 0.4–3.0); wasm host bounds checks; box handle generation checks |
| **Supply chain / repo hygiene** | Secrets, gated weights, or keystores committed | `.gitignore` excludes `.so`, `.aar`, `.gguf`, `.mtv`, `.apk`, keystores, `local.properties`; CI runs tests without gated binaries using fallback paths |

---

## 5. Security Controls in Detail

### 5.1 OpenAI OAuth 2.0 PKCE & Android Keystore token vault

**Configuration** (`OpenAiAuthConfig`):

| Setting | Value |
| :--- | :--- |
| Issuer | `https://auth.openai.com` |
| Authorize / Token endpoints | `https://auth.openai.com/oauth/authorize` · `https://auth.openai.com/oauth/token` |
| Client ID | `app_EMoamEEZ73f0CkXaXp7hrann` (public PKCE client — not a secret; no client secret is used or embedded) |
| Scopes | `openid profile email offline_access` |
| Loopback redirect | `http://127.0.0.1:1455/auth/callback` |
| Custom scheme redirect | `bloodaura://auth/callback` |
| Subscription Responses endpoint | `https://chatgpt.com/backend-api/codex/responses` |
| Standard API endpoint (API-key mode) | `https://api.openai.com/v1/responses` |

**Login flow (`PkceHelper`, `OpenAiSubscriptionAuth`):**

1. Generates a **64-byte random** `code_verifier` (86 base64url chars, within RFC 7636’s 43–128) via `SecureRandom`, a `S256` challenge (`BASE64URL(SHA-256(ASCII(verifier)))`), and a **32-byte random CSRF `state`**.
2. Launches the authorize URL in an AndroidX Browser **Custom Tab** (`OpenAiSubscriptionAuth.openInCustomTab`) — the user’s credentials are entered in the trusted browser, never inside a WebView controlled by the app.
3. **Loopback path:** binds `ServerSocket` to `127.0.0.1:1455` **before** launching the browser (so a local process cannot pre-bind the port after the browser starts), accepts one callback, validates `state` with `MessageDigest.isEqual` (constant-time), and closes the socket in `finally`. Binding failure (port busy) aborts without launching login. Renders a minimal dark success/error page with no secrets.
4. **Custom scheme path:** `bloodaura://auth/callback` is delivered to `MainActivity` (`onNewIntent` → `BloodAuraRuntime.handleDeepLink` → `OAuthCallbackParser` → orchestrator/auth). The parser only accepts `bloodaura://auth/callback…`; `completeAuthorization` requires an active pending login, validates `state` constant-time, and uses PKCE so an intercepted code cannot be redeemed without the in-app `code_verifier`.
5. Exchanges `code` + `code_verifier` + `client_id` + `redirect_uri` at `/oauth/token`; extracts `chatgpt_account_id`, plan, email and user id from the `https://api.openai.com/auth` claims in the ID token (falling back to access token).
6. Stores the session in **`EncryptedSharedPreferences`** (`EncryptedOpenAiTokenStore`, file `blood_aura_openai_auth`):
   - `MasterKey` with `KeyScheme.AES256_GCM` in Android Keystore;
   - key encryption **AES-256-SIV**; value encryption **AES-256-GCM**;
   - encrypted fields: `access_token`, `refresh_token`, `id_token`, `account_id`, `expires_at`, `mode` (`subscription_oauth` / `api_key`), `api_key`, `email`, `plan_type`, `api_base`.
   - If Keystore initialization fails, `OpenAiTokenStores.create()` falls back to **`InMemoryOpenAiTokenStore`** — there is no plaintext-on-disk fallback.
7. Refreshes access tokens with `grant_type=refresh_token` when within **60 seconds** of expiry (`REFRESH_SKEW_MS`) and forces one refresh + retry on HTTP 401. A revoked/expired refresh token clears the token store and requires a fresh login.
8. `signOut()` cancels pending login/server, clears encrypted storage, and resets listening state. `clear()` commits an empty editor.

**Additional practices:**

- Tokens and API keys are never written to logs, crash reports, `AuraWorkspaceState`, workspace snapshots, analytics, or the web simulator.
- The Responses request is stateless (`store: false`); conversation history is sent per turn from the orchestrator, not persisted by Blood Aura.
- `OpenAiAuthSession.apiBaseUrlOverride` (stored as encrypted `api_base`) is intended for programmatic proxies/tests; do **not** populate it from untrusted input or web content — it can redirect API-key requests to another host. Treat it as a debug/enterprise configuration.
- Optional **bring-your-own API key** mode stores the key in the same encrypted vault; it is sent only to `https://api.openai.com/v1/responses` (or an explicit trusted override).

### 5.2 Hugging Face gated token non-persistence & model integrity

Implemented in `android/native-neutts/.../NeuTtsModelManager.kt`:

- **Token is call-scoped.** `downloadModel(hfToken, options)` accepts the token as a parameter. It is used only in the `Authorization: Bearer …` header for requests whose source is `HUGGING_FACE`, and is **never**:
  - hardcoded or committed;
  - written to `SharedPreferences`, files, logs, or crash reports;
  - sent to GitHub, OpenAI, Blood Aura, or any host other than `huggingface.co`.
- Stock voices (`.mtv`) download from the public Neuphonic GitHub repository **without any token**; the code explicitly skips the auth header for `Source.GITHUB`.
- **License gating:** the required model weights are behind the NeuTTS Mini 1 Hugging Face repository under the NeuTTS Open License 1.1. Users must accept the license and provide a read token with gated access; HTTP 401/403 returns a clear message pointing to the license page.
- **Integrity checks:**
  - If the repo’s `SHA256SUMS` manifest is reachable with the user token, every downloaded/cached file is hashed (SHA-256) and mismatches are rejected.
  - Structural checks always run: GGUF magic (`GGUF`) for backbone/decoder/voice-encoder, minimum sizes for `.mtv`/dictionary/binary files, non-empty text.
  - Downloads stream to a `.part` temp file, verify, then rename; temp files are deleted on failure.
  - Re-running skips valid existing files unless `overwriteExisting = true`.
- **Storage:** weights, `neutts-data`, Japanese dictionary, stock and cloned voices live under app-private `filesDir/neutts/`. Cloned voices are created only by explicit user action (`start_voice_clone`) from a prompted 5–8 s recording; the UI shows the prompt sentence and the sample stays local.
- No model binaries or voice encoders are committed to the repository (see `.gitignore`); `neutts.aar` and weights are intentionally absent on a clean checkout, producing the deterministic fallback synthesizer.

### 5.3 XREAL Aura RGB camera privacy LED enforcement

XREAL Aura has:
- **two corner world-facing SLAM/hand cameras** used for 26-joint hand tracking and 6DoF room anchors (on-device skeleton/pose processing), and
- **one high-resolution RGB camera with a hardware privacy LED**.

Blood Aura’s enforcement and policy:

1. **Capture is explicit and user-initiated.** The only spatial media capture path is the `capture_spatial_moment` tool (`kind = "photo" | "clip_15s"`), invoked by a direct user action/voice command or UI control. There is no background, periodic, or analytics camera capture, and no camera use in the Blood XR host or voice pipeline.
2. **Privacy LED is always on and reported.** `AuraCommandDispatcher.handleCaptureSpatialMoment` constructs `SpatialCapture(…, cameraPrivacyLed = true, …)`, returns a summary explicitly stating “with Aura's RGB camera (privacy LED on)”, and includes the flag in workspace state. `AndroidAuraPlatformActions.captureSpatialMoment` persists capture metadata with `"cameraPrivacyLed":true` under app-private `filesDir/captures/`. The RGB camera is accessed only through the OS/XR camera pipeline that drives the hardware LED; the app has no mechanism to turn the LED off or read the sensor covertly, and we will reject any contribution that weakens or hides this guarantee.
3. **No covert sensing / opt-in vision contract.** Hand tracking uses the separate SLAM/hand cameras and produces joint/pose data only — no RGB frames are persisted or sent off-device. Default voice turns send no camera frames to OpenAI. The optional Wave 2 `PrivacyVisionContext` (`:feature-openai/.../personas/PrivacyVisionContext.kt`) is **default-deny**:
   - `VisionTurnConsent` must carry **`explicitOptIn = true`** for *this* turn (consent is never sticky) **and** **`privacyLedAcknowledged = true`** (the hardware RGB privacy LED is active/lit). Missing either throws `VisionPrivacyException` and attaches nothing.
   - Accepted frames must be JPEG (validated by magic bytes) within the inline byte limit (`4 MB` default); frames longer than the max dimension (`1280 px` default) are downscaled.
   - EXIF/GPS/device metadata is stripped; only a small allowlisted set of non-identifying metadata keys survives (`redactedMetadataKeys` counts what was removed).
   - Audit records (`VisionAuditRecord`) record timestamp, turn id, consent grant and frame count for the caller.
   - No camera frame, capture, or mic audio is ever used for analytics, crash reporting, or advertising.
4. **Visible feedback:** capture produces UI/state feedback (`lastCapture`, summary, LED) so the user and bystanders can see when capture is active. Any UI that offers “show Aura what I see” must surface the per-turn consent and active privacy LED before attaching a frame.
5. **Permissions:** `CAMERA`, `HAND_TRACKING`, and `RECORD_AUDIO` are declared in the app manifest and requested before use; `INTERNET` is needed for OpenAI/Hugging Face; `QUERY_ALL_PACKAGES` powers the installed-app launcher; `BLUETOOTH_CONNECT` supports gamepads. See §5.6 for current known hardening gaps (e.g., `CAMERA` permission is requested in the initial permission batch and can be moved to just-in-time).
6. **Wave 11 hardware-interlock layer (`AuraPrivacyShield` / `CameraPrivacyController`):** capture requests (`VisionCaptureRequest`) carry no pixel buffer and must be `ephemeralOnly = true` with an explicit consent value. Shutter engaged, LED self-check fault, blank caller/purpose, non-ephemeral requests, and missing consent are silently denied (no frame, no lease, no `frameAutoDeletedMs`) and audit-logged. Allowed captures assert `privacyLedActive = true`, receive a 5 s default frame lease, and clear the LED only when the last lease is released or expired. The audit log holds up to 512 entries with no image bytes. Public-space environments clamp Bose open-ear volume to 55%, disable mirroring/notification previews, and provide panic blackout + hardware mic mute. The full contract and test references are in [docs/SECURITY_AND_VERIFICATION.md §2.5](docs/SECURITY_AND_VERIFICATION.md#25-camera-privacy-shield--multi-user-guest-demo-sandbox).

### 5.4 Microphone, voice, OpenAI data flows & local TTS

- **Microphone permission:** `RECORD_AUDIO` is required before `startListening()`, `startVoiceClone()` or dictation; the Android runtime permission prompt is shown. Capture uses `MediaRecorder.AudioSource.VOICE_COMMUNICATION` with AEC/VAD for barge-in; audio is not recorded continuously while idle.
- **Two STT options:**
  - **`LocalSttBridge`** (if provided) keeps recognition on-device; continuous 4-mic VAD/streaming is used for barge-in.
  - **Default Android `SpeechRecognizer`** (`AndroidSpeechRecognizerStt`) uses the OS speech service (`EXTRA_PREFER_OFFLINE = false`), which **may send audio to the configured system/Google speech service**. This is an OS/service data flow outside Blood Aura; privacy-sensitive users should supply a local STT bridge or disable voice input. The SpeechRecognizer is cancelled during TTS and a lightweight high-threshold barge-in monitor detects speech to interrupt.
- **What OpenAI receives (only when signed in / API key configured):** transcribed user text, conversation history in the request, the static tool definitions for the 24 Blood Aura commands, a compact **workspace summary** (mode, hardware state, layout, window titles/targets/poses, snapshots, voice settings), the active persona/short bounded spatial-memory context when configured, and — **only with per-turn `explicitOptIn` + `privacyLedAcknowledged` via `PrivacyVisionContext`** — one or more sanitized, downscaled JPEG frames with metadata stripped. It does **not** receive raw microphone audio, unsanitized camera frames, model weights, or OAuth/HF tokens. Default (no consent) sends no images.
- **Local speech output:** `NeuTtsEngine` synthesizes 24 kHz mono PCM on-device via NeuTTS Mini 1 JNI (`libneutts.so`) or the deterministic fallback; `NeuTtsAudioPlayer` plays via `USAGE_ASSISTANT`/low-latency `AudioTrack` to the Bose open-ear speakers. No text leaves the device for TTS.
- **Voice cloning:** requires explicit user initiation, a displayed prompt sentence, a 6.5 s local recording, and the downloaded voice encoder. Cloned `.mtv` files stay in `filesDir/neutts/cloned_voices/`. Only clone voices you have permission to use; the UI/API treats cloning as a local action (no upload).
- **Agent output is not trusted blindly by the UI:** every tool call is converted via `AuraProtocolCodec.decodeFromElement` and dispatched through `AuraCommandBus` with validation and rollback; user-facing summaries report what happened. The orchestrator only uses static tool schemas and explicit workspace state.

### 5.5 Data storage & network endpoints

**On-device storage**

| Location | Contents | Protection |
| :--- | :--- | :--- |
| `SharedPreferences` `blood_aura_openai_auth` | OpenAI OAuth tokens / API key / account metadata | `EncryptedSharedPreferences` (Keystore AES-256-GCM master key, AES-256-SIV keys, AES-256-GCM values) |
| `filesDir/neutts/` | Q8_0 GGUF weights, `neutts-data`, stock/cloned `.mtv` voices, dictionary | App-private storage; no other app access on non-rooted Android |
| `filesDir/workspace_snapshots.json` | Named workspace layouts, window metadata, dimming/audio/input prefs, capture IDs | App-private storage; **no tokens or credentials** in `AuraWorkspaceState` |
| Caller-chosen file for `SpatialMemoryStore` (if persisted) | Bounded preferences: preferred apps, curvature, dimming habits, aliases, facts, active persona id | App-private recommended; schema-versioned, size-capped, user-clearable; **no tokens or camera/audio content** |
| `filesDir/captures/` | Capture metadata JSON with `cameraPrivacyLed: true` | App-private storage; not uploaded |
| Android Keystore | Master key for token vault | Hardware-backed Keystore where available; non-exportable |

**Network endpoints Blood Aura contacts**

| Endpoint | When | Data |
| :--- | :--- | :--- |
| `https://auth.openai.com/oauth/authorize`, `/oauth/token` | User-initiated OpenAI sign-in/refresh | PKCE exchange, auth code, tokens (TLS) |
| `https://chatgpt.com/backend-api/codex/responses` | Voice/text turn with ChatGPT Subscription | Bearer token, account id, prompt text, tool schemas, workspace summary, persona/memory context; optional sanitized image blocks only with explicit per-turn opt-in + LED acknowledgement |
| `https://api.openai.com/v1/responses` | Voice/text turn with API key | API key, prompt text, tool schemas, workspace summary, persona/memory context; optional sanitized image blocks only with explicit per-turn opt-in + LED acknowledgement |
| `https://huggingface.co/...` (gated model files + `SHA256SUMS`) | User-initiated NeuTTS model download | HF read token + download requests; token **not** persisted |
| `https://raw.githubusercontent.com/neuphonic/neutts/...` | User-initiated stock voice download | No token |
| User-opened Android apps / web URLs / Blood XR world URLs (`bloodxr.com/worlds/...`) | User opens them via `open_app`/launcher | Whatever that app/site does under its own policies |
| `http://127.0.0.1:1455/auth/callback` | Local OAuth loopback | One-time authorization code + state on loopback only |
| Localhost static server (`npm run serve:site`) | Local showcase development | Local assets only |

There are **no analytics, crash-reporting, advertising, or telemetry endpoints**. Additional endpoints must not be added without updating this table and [CONTRIBUTING.md](CONTRIBUTING.md) review.

**Parsing & host boundary hardening**

- OAuth callback parsing is pure Kotlin with strict scheme/host/path matching; token JSON/SSE parsing is bounded; unknown/missing fields produce explicit failures.
- `AuraProtocolCodec` validates enum wire values, required fields and ranges; `AuraCommandDispatcher` clamps and rolls back failed commands.
- `bxr.abi` v1 host validates `CFG_VERSION == 1`, non-zero handle, config buffer limits; wasm memory buffers are allocated once and bounds-checked; native host checks `dlopen` symbol set and traps; unknown tool/op returns error code rather than crashing.
- The Aura stage and core Blood XR packages declare `caps: []` and explicit `ffi` symbol lists; file/texture/sound loads go through the host (`LOAD_*` events) so the host controls URL fetching. Native `.so` plugins run in-process and are **trusted code** — do not load untrusted shared libraries.

### 5.6 Known limitations & hardening roadmap

These are documented honestly so operators can make informed decisions; they are tracked for future hardening (and a concrete exploit of any control above is still in scope):

1. **`android:allowBackup="true"`** in the app manifest. Encrypted prefs are protected by non-exportable Keystore keys (a backup restored on another device cannot decrypt them), and Blood Aura's own profile backup export/import passes through `SecretExclusionStripper` + SHA-256 sealing; Android backup rules should still explicitly exclude `blood_aura_openai_auth`, `filesDir/captures`, `filesDir/neutts`, and workspace snapshots for defense in depth.
2. **Permission batching:** `RECORD_AUDIO`, `CAMERA`, and `HAND_TRACKING` are requested together at first launch; camera permission should be requested just-in-time on first capture, and `QUERY_ALL_PACKAGES` is used solely for the installed-app launcher (a narrower query/launcher API would reduce surface).
3. **System speech recognition:** the default Android `SpeechRecognizer` path sets `EXTRA_PREFER_OFFLINE=false` and may use a network speech service; use `LocalSttBridge` for fully local STT. Microphone capture cannot prevent other nearby speakers from issuing voice commands — barge-in/mute controls and the listening indicator are the user-facing controls.
4. **Custom scheme callback:** `bloodaura://auth/callback` has `android:autoVerify="false"`; another app could register the same scheme. PKCE + constant-time `state` validation protect the code exchange, but the recommended path is the single-use loopback listener on `127.0.0.1:1455` (bound before browser launch). Android App Links/verified links would further reduce ambiguity.
5. **`api_base` override** is stored encrypted but is a redirect primitive for API-key mode; keep it programmatic-only and never accept it from untrusted content (see §5.1).
6. **Native plugin trust:** `libblood_aura_xr.so` / `libbloodxr_*.so` run in the app process with no sandbox; only bundle binaries you built or reviewed. WebAssembly worlds are sandboxed by the browser/WebXR host and by `BxrAbiFrameValidator` + `WasmExecutionGuard` (ABI sanitization, quarantine, memory ceilings, fuel/thermal limits, network-un-grantable capability sandbox); release minification activates by flipping `isMinifyEnabled = true` per `docs/SECURITY_AND_VERIFICATION.md` §4.2.
7. **No certificate pinning / root detection:** Blood Aura relies on Android’s system trust store and TLS; pinning is intentionally avoided to keep the project open and maintainable, at the cost of trusting device CAs. Do not use on rooted/compromised devices for high-value accounts.
8. **Capture storage & vision wiring:** the current `capture_spatial_moment` platform action persists metadata JSON and always flags the privacy LED; `AuraPrivacyShield` enforces explicit consent, ephemeral leases, shutter/LED self-check denials, and a pixel-free audit, while `PrivacyVisionContext` enforces per-turn consent + LED acknowledgement, downscaling, JPEG validation, and metadata redaction as a library contract. Host integrations that attach frames to OpenAI turns must call this contract on every frame and surface the consent/LED prompt; any future image/video encoding must use the same LED, visibility, and app-private storage rules.
9. **Memory preferences:** `SpatialMemoryStore` data is bounded, schema-versioned, and persisted by the caller (use an app-private JSON file, exclude it from backups, provide a clear action). It never contains OAuth/HF tokens or raw media, but it can contain personal app/alias/fact strings injected into prompts.
10. **DP-In / Bluetooth / web panels** are local inputs; content played from consoles/PCs or web apps is governed by those sources’ own security and privacy policies.

---

## 6. Operator & User Security Checklist

- Keep the Compute Puck’s Android XR build and Blood Aura updated; use the fingerprint power button lock.
- Sign out (`Settings → Voice and account → Sign out` / `orchestrator.signOut()`) on shared devices; that cancels pending logins and clears the encrypted vault.
- Use **Guest Demo** (`MultiUserBiometricVault`) when handing the headset to someone else; guest mode blocks OpenAI access, private tabs, notifications, clipboard, SSH keys, and GitHub sessions, and wipes the guest session on glasses-off or owner unlock.
- Pair LAN clipboard / companion remote devices only on trusted private LANs; pairing codes are single-use (LAN remote PIN expires in 90 s) and sensitive clipboard entries expire after 30 s and are never persisted.
- Export/import profile backups only through `AuraProfileBackupEngine` (mandatory `SecretExclusionStripper` + checksum seal; enable the encrypted archive for portable backups).
- Use a **fine-grained read token** for Hugging Face gated downloads and revoke it after downloading the model; the token is never stored by Blood Aura.
- Prefer the loopback OAuth callback (`127.0.0.1:1455`) over custom-scheme if your build allows choosing; ensure nothing else occupies port 1455 during login.
- Audit installed Blood XR worlds/plugins before bundling; load native `.so` worlds only from trusted builds.
- Verify the privacy LED is on and unmasked whenever capturing spatial photos/clips; avoid capturing bystanders without consent. Only opt in to camera vision per turn when you want Aura to see the current frame, and confirm the LED acknowledgement is shown.
- Use a local STT bridge if you do not want the system speech service to handle audio; remember that OpenAI turns send transcribed text, workspace summary, and configured persona/memory context to OpenAI when signed in.
- Review or clear stored spatial-memory preferences and workspace snapshots on shared devices; both are local files and contain no credentials.
- Use trusted Wi-Fi/Ethernet for streaming and cloud gaming; keep the device’s system CA store and browser/Custom Tabs up to date.
- When reporting issues publicly, redact tokens, emails, local paths, window titles, and capture content.
- Run `node tools/security-audit-cli.mjs --strict` before release or after any security-sensitive change; it must report `100/100 · Grade A+` with 0 skipped checks.

---

## 7. Contributor Security Requirements

Before opening a PR:

- No secrets, tokens, real account data, gated model weights, `neutts.aar`, keystores, or captured media in code, tests, fixtures, commit history, or screenshots.
- New network calls must use TLS, be added to §5.5 (and `docs/SECURITY_AND_VERIFICATION.md` §1.1/§2), and justify scope/data minimization.
- Changes touching OAuth, token storage, HF downloads, camera/mic permissions, capture, clipboard/LAN sync, LAN remote, backup export/import, biometric/guest vault, transcript redaction, intents/beams, WASM/ABI runtime, native loading, or R8/ProGuard rules require security-focused review in the PR description and tests (e.g., PKCE vector, state mismatch, token-store roundtrip/clear, HF header scoping, capture LED flag, clipboard envelope tamper, HMAC replay/lockout, `SecretExclusionStripper`, guest wipe, `BxrAbiFrameValidator`/`WasmExecutionGuard`, protocol validation).
- Keep all **7 R8/ProGuard rule files** (app + 6 module `consumer-rules.pro`) valid and wired; `node --test tests/proguard-rules.test.mjs` must pass.
- Preserve fallback paths (in-memory token store, fallback synthesizer, fallback Blood XR scene) so CI and clean checkouts never require secrets or binaries.
- Run `node tools/security-audit-cli.mjs --strict` and keep it at `100/100 · Grade A+` (16/16 checks, 0 skipped); run `npm test` for the Wave 11 Node gates and `cd android && gradle testDebugUnitTest assembleDebug --no-daemon` for the Kotlin suites.
- Update [CHANGELOG.md](CHANGELOG.md) (and this document plus [docs/SECURITY_AND_VERIFICATION.md](docs/SECURITY_AND_VERIFICATION.md) if controls/endpoints change).

---

## 8. References

- Security architecture, Wave 9–11 controls & verification matrix: [docs/SECURITY_AND_VERIFICATION.md](docs/SECURITY_AND_VERIFICATION.md)
- OpenAI OAuth flow & endpoints: [docs/VOICE_AND_OPENAI.md](docs/VOICE_AND_OPENAI.md) §4
- Protocol & module architecture: [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md), [shared/protocol/aura_commands.json](shared/protocol/aura_commands.json)
- Hardware camera/audio specs: [docs/SPECS_XREAL_AURA.md](docs/SPECS_XREAL_AURA.md)
- Blood XR execution model: [docs/BLOOD_XR_PLUGIN_GUIDE.md](docs/BLOOD_XR_PLUGIN_GUIDE.md)
- Contribution process: [CONTRIBUTING.md](CONTRIBUTING.md)

*Last reviewed: Wave 11 (v1.0.0).*
