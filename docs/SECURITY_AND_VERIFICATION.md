# Security and verification

## Current Android checks

The [manifest](../android/app/src/main/AndroidManifest.xml) limits package visibility to launchable activities and relevant speech services. The app requests microphone access on demand and stops recognition and audio when the app stops. [Backup rules](../android/app/src/main/res/xml/backup_rules.xml) and [transfer rules](../android/app/src/main/res/xml/data_extraction_rules.xml) exclude OpenAI preferences, captures, local voice files and saved workspace data.

The [account transition tests](../android/feature-openai/src/test/kotlin/com/bloodaura/openai/AccountTransitionTest.kt) cover cancellation, account changes and concurrent refreshes using fixtures. See [Voice control](VOICE_AND_OPENAI.md) for local command boundaries. Run [the build and packaging checks](../README.md#quick-start) for both variants. The release APK needs a distribution signature.

## Historical verification notes

The sections below describe earlier implementation waves. Current workflows and package requirements are in [Android CI](../.github/workflows/android-ci.yml) and [release packaging](../.github/workflows/release-apk.yml). Static checks cover the rules they inspect. They cannot establish complete security or certify a headset deployment.

---

## Table of Contents

1. [Threat Model & Zero-Trust Spatial OS Boundaries](#1-threat-model--zero-trust-spatial-os-boundaries)
2. [Cryptographic & Privacy Controls Matrix](#2-cryptographic--privacy-controls-matrix)
3. [Blood XR WASM Sandbox & 120Hz Safety Guarantees](#3-blood-xr-wasm-sandbox--120hz-safety-guarantees)
4. [R8 / ProGuard Release Hardening](#4-r8--proguard-release-hardening)
5. [Continuous Verification Matrix & Quality Gates](#5-continuous-verification-matrix--quality-gates)

---

## 1. Threat Model & Zero-Trust Spatial OS Boundaries

Blood Aura is a split-compute Android XR spatial OS: an Android app on the **XREAL Aura Compute Puck** (Snapdragon Reality Elite, Android Keystore/TEE, 4-mic array, fingerprint power button), dual Micro-OLED optical see-through displays driven by the **X1S co-processor**, a private-LAN companion surface, an optional **OpenAI ChatGPT Subscription** cloud boundary, sandboxed **Blood XR WebAssembly worlds**, and the **RGB AI camera hardware privacy LED interlock**. The security model treats each boundary as hostile until a specific, testable control proves otherwise:

- **Fail closed.** Missing consent, missing state, unreadable Keystore, bad signature, non-LAN peer, wrong ABI, or malformed frame denies the request rather than degrading silently.
- **Zero plaintext secret storage.** OAuth tokens and optional API keys are written only through Keystore-backed `EncryptedSharedPreferences`; backups are passed through `SecretExclusionStripper` before sealing; voice transcripts are redacted on store and on every export; LAN clipboard sensitive entries are never persisted.
- **LAN-only peer surface.** Companion remote, LAN clipboard, and Blood XR hot reload accept only RFC-1918 private IPv4 subnets (`10/8`, `172.16/12`, `192.168/16`) plus `127.0.0.1` / `localhost`, never public Internet peers.
- **Least privilege by capability.** Blood XR worlds receive only a bounded capability set (`CLOCK`, `HAND_TRACKING`, `AUDIO_EVENTS`, `PERSISTENT_KV`); network-style imports are un-grantable and terminate the module.
- **Hardware-visible privacy.** Any allowed RGB camera capture must assert `privacyLedActive = true` and produce an ephemeral, audited frame lease; shutter-engaged, LED-fault, missing-consent and non-ephemeral requests are silently denied with no pixels.
- **Bounded memory, bounded fuel, atomic swap.** `bxr.abi` v1 frame validation, zero-growth linear-memory policing, LRU warm-pool limits, and boot-then-swap hot reload prevent one bad world or build from taking down the spatial OS.
- **No telemetry, zero npm runtime dependencies, MIT licensed.** No analytics, ad, or crash-upload SDKs are present; supply-chain posture is enforced by `tools/security-audit-cli.mjs`.

### 1.1 Assets and Trust Zones

| Asset | Trust zone | Storage / transport | Primary controls |
| :--- | :--- | :--- | :--- |
| OpenAI OAuth access/refresh/id tokens, account id, email, plan; optional BYO API key | Compute Puck hardware boundary | `EncryptedSharedPreferences` (`blood_aura_openai_auth`) under Android Keystore `MasterKey` (`AES256_GCM`) | PKCE `S256`, constant-time CSRF `state`, AES-256-SIV keys / AES-256-GCM values, no plaintext fallback; guest sandbox blocks OpenAI subscription capability |
| Biometric lock state / PIN verifier / per-profile data | Compute Puck hardware boundary | Android Keystore + TEE/StrongBox seam via `BiometricAuthenticator`; salted SHA-256 PIN verifier only | `PinHashing` (16-byte salt, constant-time compare), lockout escalation, instant lock on glasses-off/Puck power tap, guest session wipe |
| Profile backups (optical calibration, rooms, templates, voice macros, game profiles, shortcuts, accessibility, theme, pronunciation lexicon) | Boundary crossing: Puck → user-selected archive | `AuraBackupBundle` JSON or `EncryptedBackupArchive` (PBKDF2WithHmacSHA256 + AES-256-GCM) | `SecretExclusionStripper` mandatory on create/import/migrate; canonical SHA-256 checksum; GCM 128-bit tag over header AAD; schema migration 0→1 |
| LAN clipboard snippets (text/plain, text/uri-list, text/code) | Local LAN RFC-1918 boundary | `EncryptedClipboardEnvelope` with AES-256-GCM; in-memory `ClipboardHistoryRing` (50 max) | 6-digit pairing code + salt SHA-256 key derivation, fresh 12-byte IV, 128-bit tag, AAD `version|senderDeviceId|sentAtMs`, 30 s sensitive TTL, no persisting sensitive |
| Companion remote input, Aura commands, beam URLs | Local LAN RFC-1918 boundary | Signed JSON requests over LAN; `RemoteSignedRequest` | 6-digit 90 s single-use PIN, 5-attempt / 60 s lockout, 256-bit session token, HMAC-SHA256 envelope, ±30 s timestamp window, 120 s replay-nonce cache, 3-device cap, 120 msg/s rate limit |
| One-shot QR / deep-link / phone beams | Untrusted input → LAN/Puck boundary | `SpatialBeamHandoffEngine` queue/history | `SpatialPayloadParser` + `BeamSecurityValidator`: dangerous-scheme blocks, control-char/length limits, IDN/punycode and homograph/lookalike warnings, explicit confirmation gates, 3 s dedup cooldown |
| Voice transcripts, assistant replies, tool names, synthetic speech | Voice/PII privacy boundary | `VoiceTranscriptJournal` in-memory or caller-provided `TranscriptJournalStore` | `TranscriptRedactor` masks email/phone/card/SSN/tokens/secrets on store (default) and unconditionally on Markdown/JSON/SRT export; 30-day default TTL, 2,000-turn cap, ephemeral no-save policy |
| Password/PIN fields in third-party Android UIs | Accessibility/voice boundary | `SpatialUiNode` tree processed by `VoiceAppActionBridge` | `isSensitive` fields pruned from `extractReadableSummary`; labels become `password field N`; input/clear feedback never echoes contents; `sanitizeIntent` redacts text/rawUtterance |
| RGB AI camera frames + capture audit | RGB Camera Privacy LED Hardware Interlock | `CameraPrivacyController` audit log (no pixels stored) + ephemeral leases | 7 silent denial reasons, shutter/LED-fault gates, `ephemeralOnly` requirement, explicit consent enum, 5 s default ephemeral TTL, 512-entry audit, LED asserted on allowed capture and cleared when last lease released |
| Blood XR world binaries, state, and frames | Sandboxed Blood XR WASM Linear Memory | `site/xr/*.wasm` validated with `\0asm` v1 header + SHA-256; native bridge `libbloodxr_host.so` + optional `libblood_aura_xr.so` | `BxrAbiFrameValidator` (20 violation bits), `WasmExecutionGuard` (64 KiB pages, 8 MB soft / 32 MB hard, fuel + thermal), `BloodXrWorldSupervisor` (5 ms LRU swap, fault fallback), `BloodXrHotReloadClient` (atomic rollback), capability sandbox with network denied |
| Repository / supply chain | Build & release boundary | Git tree, GitHub Actions, npm scripts (zero runtime npm dependencies) | `tools/security-audit-cli.mjs` (16 checks / 100 pts), `tests/security-static-audit.test.mjs`, `tests/proguard-rules.test.mjs`, `tests/cpp-headers-audit.test.mjs`, `.gitignore` excludes gated weights/binaries |

### 1.2 Trust-Boundary Diagram

```mermaid
flowchart TB
    subgraph CLOUD["Boundary 3 — OpenAI PKCE OAuth Cloud Boundary (public Internet / TLS)"]
        AUTH["auth.openai.com<br/>/oauth/authorize + /oauth/token"]
        API["chatgpt.com/backend-api/codex/responses<br/>api.openai.com/v1/responses"]
        HF["huggingface.co<br/>gated model download"]
    end

    subgraph PUCK["Boundary 1 — Compute Puck Hardware Keystore / Biometrics (Android XR app process)"]
        KEY["Android Keystore / TEE<br/>MasterKey AES-256-GCM"]
        BIO["BiometricPrompt + salted SHA-256 PIN<br/>BiometricLockController"]
        VAULT["MultiUserBiometricVault<br/>profiles + GuestSandboxPolicy"]
        PKCE["PkceHelper + OpenAiSubscriptionAuth<br/>S256 + constant-time state"]
        STORE["EncryptedOpenAiTokenStore<br/>EncryptedSharedPreferences"]
        BACKUP["AuraProfileBackupEngine<br/>SecretExclusionStripper + SHA-256 + AES-256-GCM"]
        BEAM["SpatialBeamHandoff + BeamSecurityValidator"]
        VOICE["VoiceTranscriptJournal + VoiceAppActionBridge<br/>TranscriptRedactor + password-field shield"]
    end

    subgraph LAN["Boundary 2 — Local LAN RFC-1918 Boundary (10/8 · 172.16/12 · 192.168/16 · 127.0.0.1)"]
        REMOTE["Companion Remote<br/>6-digit PIN + HMAC-SHA256 envelopes"]
        CLIP["LAN Clipboard Sync<br/>AES-256-GCM envelopes"]
        HOT["Blood XR LAN Hot Reload<br/>ws/wss/http/https LAN endpoint"]
    end

    subgraph CAM["Boundary 5 — RGB Camera Privacy LED Hardware Interlock"]
        CAMCTL["AuraPrivacyShield / CameraPrivacyController<br/>consent + ephemeral leases + audit"]
        LED["Hardware privacy LED + shutter + self-check<br/>allowed capture MUST assert privacyLedActive"]
    end

    subgraph WASM["Boundary 4 — Sandboxed Blood XR WASM Linear Memory (bxr.abi v1)"]
        ABI["BxrAbiFrameValidator / bxr_abi_validator.hpp<br/>20 violation bits + quarantine"]
        GUARD["WasmExecutionGuard<br/>64 KiB pages · 8 MB soft · 32 MB hard"]
        SUP["BloodXrWorldSupervisor<br/>3-world warm LRU · 5 ms swap · fault fallback"]
        RELOAD["BloodXrHotReloadClient<br/>0asm + SHA-256 + atomic rollback"]
        WORLD["site/xr/*.wasm — 9 worlds<br/>CLOCK / HANDS / AUDIO / KV only · network denied"]
    end

    USER["Wearer: voice / hands / Puck touchpad"] --> PKCE
    USER --> BIO
    BIO --> VAULT
    KEY --> STORE
    KEY --> BACKUP
    PKCE -- "TLS + PKCE S256 + 32-byte state" --> AUTH
    AUTH -- "authorization code" --> PKCE
    PKCE -- "code + code_verifier" --> AUTH
    AUTH -- "access / refresh / id token" --> STORE
    STORE -- "Bearer token + account id" --> API
    HF -- "gated weights (token call-scoped)" --> PUCK
    USER --> VOICE
    VOICE --> VAULT
    BACKUP -- "explicit export: checksum-sealed / AES-256-GCM" --> ARCHIVE["User-selected plain or encrypted archive"]
    USER --> BEAM
    BEAM -- "LAN-only signed/confirmed handoff" --> LAN

    REMOTE -- "RFC-1918 peer + HMAC-SHA256 request" --> PUCK
    CLIP -- "RFC-1918 peer + AES-256-GCM envelope" --> PUCK
    HOT -- "LAN peer + chunked WASM + SHA-256" --> RELOAD
    RELOAD -- "validate + boot-then-swap" --> SUP
    SUP --> WORLD
    WORLD --> ABI
    ABI --> GUARD
    GUARD --> SUP
    SUP -- "instanced draws + telemetry" --> USER

    USER -- "voice/UI capture intent" --> CAMCTL
    CAMCTL -- "allowed: ephemeral lease + LED on" --> LED
    LED -- "LED active / shutter / fault state" --> CAMCTL
    CAMCTL -- "denied: silent, audited, no frame" --> USER
    VAULT -- "Guest Demo blocks OpenAI / browser / notifications / clipboard / SSH / GitHub" --> PKCE
    VAULT -- "glasses-off / owner unlock wipes guest session" --> VOICE
```

### 1.3 Adversaries and Attack Surfaces

| Threat | Attack surface | Control path | Verified by |
| :--- | :--- | :--- | :--- |
| OAuth code interception / CSRF / malicious callback app | `bloodaura://auth/callback` deep link; browser redirect | RFC 7636 PKCE `S256`; 32-byte random `state`; `MessageDigest.isEqual`; single-use pending login; loopback server binds `127.0.0.1:1455` before launch; `OAuthCallbackParser` only accepts `bloodaura://auth/callback` | `PkceHelperTest` (5), `OAuthCallbackParserTest` (5), `OpenAiSecurityResilienceAuditTest` (22) |
| Token theft at rest / backups | App-private prefs or backup extraction | Keystore `MasterKey(AES256_GCM)`, AES-256-SIV keys, AES-256-GCM values; in-memory fallback (no plaintext file); backup stripper rejects OAuth/HF/SSH/Wi-Fi secrets | `OpenAiTokenParsingTest`, `AuraProfileBackupEngineTest` (100), `CoreXrCryptoSecurityAuditTest` (13) |
| LAN eavesdrop / replay / credential stuffing | Companion remote, clipboard sync, hot reload | RFC-1918/loopback guards, AES-256-GCM clipboard envelopes, HMAC-SHA256 signed requests with nonce cache + ±30 s window, 5-attempt PIN lockout, 3-device cap, 120 msg/s limit | `LanRemoteControlProtocolTest` (71), `LanClipboardSyncTest` (63), `BloodXrRuntimeHardeningTest` (14) |
| Malicious QR / beamed deep link / phishing | Camera QR, deep-link, phone beam | Dangerous schemes blocked (`javascript:`, `data:text/html`, `file:///`, `intent:`, …), control-char/length checks, IDN/punycode + homograph/lookalike warnings, confirmation gates, secret redaction in Wi-Fi/SSH payloads | `SpatialBeamHandoffTest` (132), `CoreXrCryptoSecurityAuditTest` |
| Covert or unsolicited camera capture | RGB AI camera, companion requests, plugin prompts | Hardware privacy LED invariant, shutter + LED self-check denials, mandatory ephemeral-only + explicit consent, 5 s frame lease, 512-entry audit without pixels | `AuraPrivacyShieldTest` (65), `CoreXrCryptoSecurityAuditTest` |
| Guest Demo data leak | Shared headset handed to a friend | `GuestSandboxPolicy` blocks 6 capabilities, 3-app allowlist, guest session wiped on glasses-off and on owner unlock, guest never receives OpenAI session | `MultiUserBiometricVaultTest` (96), `CoreXrCryptoSecurityAuditTest` |
| Secret leakage through backup export | Profile export JSON/archive | `SecretExclusionStripper` mandatory scrub + audit; checksum over scrubbed sections; import rejects secret-bearing bundles even with valid checksum; AES-256-GCM AAD authenticates archive header | `AuraProfileBackupEngineTest` (100) |
| Voice PII / password echo | Transcript journal, accessibility voice bridge | `TranscriptRedactor` on store + always on export; `SpatialUiNode.isSensitive` prunes password subtrees; no echo of sensitive input; retention TTL + wipe | `VoiceTranscriptJournalTest` (69), `VoiceAppActionBridgeTest` (72), `VoicePipelineFuzzTest` (10) |
| Malicious Blood XR world / hot-reload build | Third-party `.wasm`, LAN dev bridge | `BxrAbiFrameValidator`, no-network capability policy, 8 MB/32 MB linear-memory ceilings, quarantine after 3 corrupt frames, LRU eviction, abort/rollback on bad ABI/hash/magic | `BxrAbiFrameValidatorTest` (67), `WasmExecutionGuardTest` (70), `BloodXrWorldSupervisorTest` (65), `BloodXrHotReloadClientTest` (82), `wasm-soak-stress.test.mjs` |
| Public-Internet / supply-chain compromise | npm/packages, repo artifacts, WASM binaries | Zero npm runtime deps, MIT license, byte-identical protocol mirror, static secret/dynamic-exec scans, 9 WASM header + SHA-256 manifest checks, clean `.gitignore` for gated binaries | `tools/security-audit-cli.mjs` (16 checks / 100 pts), `tests/security-static-audit.test.mjs` (6), `tests/cpp-headers-audit.test.mjs` |

---

## 2. Cryptographic & Privacy Controls Matrix

### 2.0 Control Matrix Overview

| # | Control | Primary implementation | Cryptographic / privacy primitive | Test coverage |
| :--- | :--- | :--- | :--- | :--- |
| 1 | OpenAI Subscription OAuth 2.0 PKCE | `android/feature-openai/src/main/kotlin/com/bloodaura/openai/PkceHelper.kt`, `OpenAiSubscriptionAuth.kt`, `OpenAiAuthConfig.kt`, `OpenAiTokenStore.kt`, `JwtUtils.kt`; `android/app/src/main/kotlin/com/bloodaura/app/OAuthCallbackParser.kt` | RFC 7636 `S256` (64-byte verifier, 32-byte state), constant-time state compare, Keystore AES-256-GCM vault, no embedded/required API key | `PkceHelperTest`, `OAuthCallbackParserTest`, `JwtUtilsTest`, `OpenAiTokenParsingTest`, `OpenAiSecurityResilienceAuditTest` |
| 2 | LAN Clipboard Sync | `android/core-xr/src/main/kotlin/com/bloodaura/core/connectivity/LanClipboardSync.kt` | AES-256-GCM, 12-byte IV, 128-bit tag, SHA-256(pairingCode‖salt) room key, 30 s sensitive TTL, RFC-1918 guard | `LanClipboardSyncTest`, `CoreXrCryptoSecurityAuditTest` |
| 3 | LAN Companion Remote | `android/core-xr/src/main/kotlin/com/bloodaura/core/connectivity/LanRemoteControlProtocol.kt` | 6-digit 90 s single-use PIN, 5-attempt/60 s lockout, 256-bit session token, HMAC-SHA256 envelopes, ±30 s timestamp + 120 s nonce replay cache, RFC-1918 guard | `LanRemoteControlProtocolTest`, `CoreXrCryptoSecurityAuditTest` |
| 4 | Signed / checksum-sealed OS Backups | `android/core-xr/src/main/kotlin/com/bloodaura/core/security/AuraProfileBackupEngine.kt` | Mandatory `SecretExclusionStripper`, canonical SHA-256 checksum, PBKDF2WithHmacSHA256 + AES-256-GCM archive | `AuraProfileBackupEngineTest`, `CoreXrCryptoSecurityAuditTest` |
| 5 | Camera Privacy Shield & Guest Demo Sandbox | `android/core-xr/src/main/kotlin/com/bloodaura/core/security/AuraPrivacyShield.kt`, `MultiUserBiometricVault.kt` | LED state invariant, shutter/LED-fault denials, 5 s ephemeral leases, 55% transit Bose cap; 6-capability guest sandbox + wipe triggers; salted SHA-256 PIN + lockout escalation | `AuraPrivacyShieldTest`, `MultiUserBiometricVaultTest`, `CoreXrCryptoSecurityAuditTest` |
| 6 | Voice PII Redaction & Password Field Shield | `android/feature-voice/src/main/kotlin/com/bloodaura/voice/journal/VoiceTranscriptJournal.kt`, `android/feature-voice/src/main/kotlin/com/bloodaura/voice/accessibility/VoiceAppActionBridge.kt` | `TranscriptRedactor` typed masks on store + exports; `SpatialUiNode.isSensitive` subtree pruning; no-input-echo feedback; TTL/ephemeral retention | `VoiceTranscriptJournalTest`, `VoiceAppActionBridgeTest`, `VoicePipelineFuzzTest` |
| 7 | Beam Handoff Anti-Phishing | `android/core-xr/src/main/kotlin/com/bloodaura/core/connectivity/SpatialBeamHandoff.kt` | Scheme deny-list (`javascript:`, `data:`, `file:`, `intent:`, …), IDN/punycode + homograph/leet lookalike warnings, confirmation gates, 3 s dedup | `SpatialBeamHandoffTest`, `CoreXrCryptoSecurityAuditTest` |

### 2.1 OpenAI Subscription OAuth 2.0 PKCE

**Files**
- `android/feature-openai/src/main/kotlin/com/bloodaura/openai/OpenAiAuthConfig.kt`
- `android/feature-openai/src/main/kotlin/com/bloodaura/openai/PkceHelper.kt`
- `android/feature-openai/src/main/kotlin/com/bloodaura/openai/OpenAiSubscriptionAuth.kt`
- `android/feature-openai/src/main/kotlin/com/bloodaura/openai/OpenAiTokenStore.kt`
- `android/feature-openai/src/main/kotlin/com/bloodaura/openai/JwtUtils.kt`
- `android/app/src/main/kotlin/com/bloodaura/app/OAuthCallbackParser.kt`

**Exact configuration and protocol parameters**

| Item | Exact value / behavior |
| :--- | :--- |
| Issuer | `https://auth.openai.com` |
| Authorize endpoint | `https://auth.openai.com/oauth/authorize` |
| Token endpoint | `https://auth.openai.com/oauth/token` |
| Public PKCE client id | `app_EMoamEEZ73f0CkXaXp7hrann` (no client secret is used or embedded) |
| Scopes | `openid profile email offline_access` |
| Loopback redirect | `http://127.0.0.1:1455/auth/callback` (`LOOPBACK_HOST = "127.0.0.1"`, `LOOPBACK_PORT = 1455`, `LOOPBACK_CALLBACK_PATH = "/auth/callback"`) |
| Custom scheme redirect | `bloodaura://auth/callback` (`CUSTOM_SCHEME = "bloodaura"`, `CUSTOM_SCHEME_HOST = "auth"`) |
| Subscription API endpoint | `https://chatgpt.com/backend-api/codex/responses` |
| Default subscription model | `gpt-5.1-codex` |
| Standard API endpoint (optional API-key mode) | `https://api.openai.com/v1/responses` (`gpt-4o-mini`) |
| PKCE verifier | 64 random bytes (`VERIFIER_BYTES = 64`), Base64URL without padding → 86 chars (RFC 7636 range 43–128) |
| PKCE challenge | `BASE64URL(SHA-256(ASCII(code_verifier)))`, `code_challenge_method=S256` |
| OAuth CSRF state | 32 random bytes (`STATE_BYTES = 32`); `generateState` requires at least 16 bytes; compared with `MessageDigest.isEqual` |
| Login timeout | `loginTimeoutMs = 180_000L` default; loopback socket `soTimeout = 10_000`; single pending login |
| Refresh skew | `REFRESH_SKEW_MS = 60_000L` |
| Token store | `EncryptedOpenAiTokenStore`: `EncryptedSharedPreferences` file `blood_aura_openai_auth`; `MasterKey` scheme `AES256_GCM`; `PrefKeyEncryptionScheme.AES256_SIV`; `PrefValueEncryptionScheme.AES256_GCM` |
| Stored fields | `access_token`, `refresh_token`, `id_token`, `account_id`, `expires_at`, `mode` (`subscription_oauth` / `api_key`), `api_key`, `email`, `plan_type`, `api_base` |
| Fallback | `OpenAiTokenStores.create(context)` uses `EncryptedOpenAiTokenStore`, or **`InMemoryOpenAiTokenStore`** if Keystore creation fails; there is no plaintext-on-disk fallback |
| Account claims | `JwtUtils.extractAccountClaims` reads `https://api.openai.com/auth` / profile claims (`chatgpt_account_id`, `chatgpt_plan_type`, `chatgpt_user_id`, email) from `id_token` then `access_token` |

**Flow and CSRF defenses**
1. `OpenAiSubscriptionAuth.login(launchBrowser, redirectUri)` generates a fresh `PkcePair` and stores one `PendingLogin`; a new login replaces the pending pair.
2. Authorize URL carries `response_type=code`, `client_id`, `redirect_uri`, `scope`, `state`, `code_challenge`, `code_challenge_method=S256`, `id_token_add_organizations=true`, `codex_cli_simplified_flow=true`.
3. Loopback mode binds `ServerSocket` to `127.0.0.1:1455` **before** calling `launchBrowser`; accepts one callback path, parses query params, validates `state` with `MessageDigest.isEqual`, and always closes the socket in `finally`.
4. Custom-scheme mode accepts `bloodaura://auth/callback?...` through `OAuthCallbackParser` (case-insensitive prefix `bloodaura://auth/callback`, pure-Kotlin query parsing) and calls `completeAuthorization`/`completeWithRedirectUri`.
5. Missing `state`, mismatched `state` (`"OAuth state mismatch — login aborted to protect against CSRF"`), or missing `code` fails the pending login and returns `OpenAiLoginResult.Failure`; no session is saved.
6. `exchangeCode` posts `grant_type=authorization_code`, `code`, `redirect_uri`, `client_id`, `code_verifier` to the token endpoint, extracts claims, and saves the session.
7. `ensureValidSession` / `refreshTokens` use `grant_type=refresh_token` with `refresh_token`, `client_id`, `scope`; a 400/401 refresh failure clears the vault and requires a fresh login; `signOut()` cancels any pending login/server and clears encrypted storage.
8. **Zero API keys by default:** the ChatGPT Subscription flow requires no API key and no client secret. The optional BYO API-key mode (`signInWithApiKey`) stores the key in the same encrypted vault and is not required.

**Verification**
- `android/feature-openai/src/test/kotlin/com/bloodaura/openai/PkceHelperTest.kt` — 5 tests, including RFC 7636 S256 test vector `dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk` → `E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM`, verifier length/encoding, URL parameters, exact endpoints.
- `android/app/src/test/kotlin/com/bloodaura/app/OAuthCallbackParserTest.kt` — 5 tests (recognizes callback, parses code/state, error callback, rejects unrelated URIs, extracts state from authorize URL).
- `android/feature-openai/src/test/kotlin/com/bloodaura/openai/hardening/OpenAiSecurityResilienceAuditTest.kt` — 22 tests: PKCE entropy/unique 50 pairs, CSRF mismatched and missing state rejection, quota governor circuit-breaker + Retry-After floor, token bucket bounds, workflow planner high-risk confirmation/undo, reserved 24-tool sandbox + plugin identifier/argument validation, conversation compaction.
- Also `JwtUtilsTest.kt` (4), `OpenAiTokenParsingTest.kt` (5), `OpenAiSseTest.kt` (4).

### 2.2 LAN Clipboard Sync

**File:** `android/core-xr/src/main/kotlin/com/bloodaura/core/connectivity/LanClipboardSync.kt`

| Parameter | Exact value / behavior |
| :--- | :--- |
| Cipher | `AES/GCM/NoPadding` (`ALGORITHM = "AES"`, `TRANSFORMATION = "AES/GCM/NoPadding"`) |
| Key size | `KEY_BYTES = 32` (AES-256); key = `SHA-256(pairingCode UTF-8 ‖ salt)` via `ClipboardCrypto.deriveRoomKey` |
| Pairing code | `PAIRING_CODE_LENGTH = 6`, digits `0–9` only; salt default `generateSalt(16)` (non-empty required) |
| IV / tag | `IV_BYTES = 12`, `TAG_BYTES = 16`, `TAG_BITS = 128`; fresh random IV per encryption |
| Envelope | `EncryptedClipboardEnvelope(version = 1, senderDeviceId, ivBase64, ciphertextBase64, tagBase64, sentAtMs)` |
| AAD | `"$version|$senderDeviceId|$sentAtMs"` (UTF-8), verified before plaintext is accepted |
| Integrity | Decrypt rejects malformed base64, bad IV/tag sizes, unsupported version, blank sender, sender/packet device mismatch, and packet SHA-256 mismatch; throws `ClipboardAuthenticationException` |
| Packet fields | `deviceId`, `deviceName`, `sequenceNum`, `timestampMs`, `mimeType`, `content`, `sha256`, `isSensitive`; `sha256 = ClipboardCrypto.sha256Hex(content)` |
| MIME allow-list | `text/plain`, `text/uri-list`, `text/code` (`ClipboardMimeTypes.ALL`) |
| Sensitive detection | `ClipboardSensitivity.isSensitive`: credential keywords (password/passcode/passphrase/secret/api key/access key/private key/auth/access/refresh token/token/otp/one-time code|password|pin/2fa/mfa/verification code/recovery code/bearer/credit card/cvv/cvc/pin code/seed phrase/mnemonic), `Authorization:` headers, `Bearer <token>`, standalone 6-digit OTP, keyword + 4–8 digit codes, opaque 24+ char token candidates (excluding URLs/UUIDs) |
| Sensitive retention | `SENSITIVE_TTL_MS = 30_000L`; `ClipboardHistoryRing` stores 50 entries max (`DEFAULT_CAPACITY = 50`, `MAX_CAPACITY = 50`), dedup by SHA-256, pinned entries retained, `persistableEntries` filters out all sensitive entries; `ClipboardPersistence.save` is called only for non-sensitive packets |
| LAN guard | `LanPeerGuard.isLanAddress`: `10.x.x.x`, `172.16–31.x.x`, `192.168.x.x`, only loopback `127.0.0.1`; rejects public, malformed, leading-zero octets, IPv6/hostnames |
| Sync engine | `LanClipboardSyncEngine` (`captureLocalCopy`, `encryptOutgoing`, `receiveEnvelope`, `receivePacket`, `registerPeer`, `pruneExpired`, `persistableHistory`, `fromPairingCode`); rejects echoes from `localDeviceId`, duplicates by SHA-256, non-LAN peers, invalid ciphertext/plaintext |

**Verification** — `LanClipboardSyncTest.kt` (63 tests) and `CoreXrCryptoSecurityAuditTest.kt` (3 clipboard tests): ciphertext/IV/tag/AAD tamper rejection, wrong 6-digit code failure, sensitive OTP expiry + persistence exclusion.

### 2.3 LAN Companion Remote

**File:** `android/core-xr/src/main/kotlin/com/bloodaura/core/connectivity/LanRemoteControlProtocol.kt`

| Parameter | Exact value / behavior |
| :--- | :--- |
| PIN | `PIN_LENGTH = 6`; `PIN_TTL_MS = 90_000L`; single-use (consumed on successful pair); constant-time `MessageDigest.isEqual` compare |
| Lockout | `MAX_FAILED_ATTEMPTS = 5`, `LOCKOUT_DURATION_MS = 60_000L`; fifth failure returns `PairingOutcome.Failure(LOCKED_OUT)`; correct PIN rejected while locked out |
| Device cap / session | `MAX_PAIRED_DEVICES = 3`; `SESSION_TOKEN_BYTES = 32` (`SESSION_TOKEN_BITS = 256`); `DEFAULT_SESSION_TTL_MS = 24h`; base64url token doubles as HMAC key; re-pairing same device revokes old session |
| Permissions | `RemoteDevicePermission.INPUT_ONLY` (trackpad/keyboard/media/heartbeat) vs `FULL_CONTROL` (also `ExecuteAuraCommand` and `BeamUrl`); server rejects privileged messages from `INPUT_ONLY` with `PERMISSION_DENIED` |
| Signing | `RemoteRequestSigner`: `HmacSHA256`, 64 lowercase hex chars; canonical string `METHOD\n/path\ntimestampMs\nnonce\npayload`; constant-time verify via `MessageDigest.isEqual` |
| Replay / freshness | `SIGNATURE_VALIDITY_MS = 30_000L` (reject if `abs(now - timestampMs) > 30_000`), `NONCE_RETENTION_MS = 120_000L`, `MAX_NONCE_LENGTH = 128`; per-session nonces rejected with `REPLAY_NONCE` |
| LAN guard | `LanPeerGuard`/`RemoteLanGuard`: RFC-1918 private IPv4 + `127.0.0.1` only (`NON_LAN_PEER` otherwise) |
| Rate limit | `DEFAULT_MAX_MESSAGES_PER_WINDOW = 120`, `DEFAULT_RATE_LIMIT_WINDOW_MS = 1_000L` per session; overflow rejected with `RATE_LIMITED`; `MAX_EVENT_HISTORY = 50` |
| Message validation | `RemoteMessageValidator`: `MAX_TEXT_LENGTH = 4096`, `MAX_KEY_CODE = 0xFFFF`, `MAX_FINGERS = 5`, `MAX_DELTA = 100_000f`, `MAX_COMMAND_JSON_LENGTH = 16_384`, `MAX_URL_LENGTH = 2048`, `MAX_TITLE_LENGTH = 512`; `BeamUrl` must be finite `http`/`https` URL with no whitespace/control chars; `ExecuteAuraCommand` validated by `AuraProtocolCodec.decodeOrNull` |
| Session lifecycle | `RemotePairingManager` states ACTIVE/EXPIRED/REVOKED/UNKNOWN; `revokeSession`, `revokeDevice`, `revokeAll`, `pruneExpired`; `LanRemoteControlServerLogic.handleSignedRequest` verifies HMAC/LAN/window/replay before decoding JSON |

**Verification** — `LanRemoteControlProtocolTest.kt` (71 tests) and `CoreXrCryptoSecurityAuditTest.kt` (3 remote tests): public IP rejection, 5-failure lockout, replay/expired-timestamp/tampered-HMAC rejection, permission enforcement, revocation, session expiry.

### 2.4 Signed (Checksum-Sealed) & Encrypted OS Backups

**File:** `android/core-xr/src/main/kotlin/com/bloodaura/core/security/AuraProfileBackupEngine.kt`

| Parameter | Exact value / behavior |
| :--- | :--- |
| Backup sections | 9 enum values: `OPTICAL_CALIBRATION`, `SPATIAL_ROOMS`, `WORKSPACE_TEMPLATES`, `VOICE_MACROS`, `GAME_PROFILES`, `SHORTCUTS`, `ACCESSIBILITY`, `THEME_AND_PREFS`, `PRONUNCIATION_LEXICON` |
| Bundle | `AuraBackupBundle(schemaVersion = 1, appVersion, createdAtMs, deviceModel = "XREAL Aura", sections, sha256Checksum)` |
| Mandatory stripper | `SecretExclusionStripper` runs on `createBundleWithAudit`/`createBundle`, `sanitizeBundle`, `parseBundle`/`decodeBundle` (via `requireNoSecrets`), migration v0→v1, and import paths |
| Forbidden keys (examples) | OAuth/access/refresh/id/auth/session/bearer/API tokens, passwords/passwd/passphrase/passcode/pwd, secrets/client secrets, private/SSH keys, PEM keys (`id_rsa*`, `id_ed25519*`, `id_ecdsa*`, `pem`), credentials, cookies, `authorization`/`bearer`, Wi-Fi/WLAN/WPA passwords/keys/PSKs, OTP, seed phrase/mnemonic; false-positive allow-list keeps `tokenizer`, `tokenization`, `tokens`, `maxTokens`, passwordless keys |
| Secret-value detection | PEM private-key blocks (including unclosed), `Bearer <token>`, JWT `eyJ…`, token prefixes (GitHub, OpenAI `sk-`, AWS `AKIA`/`ASIA`, Slack `xox…`, Google `AIza`, etc.), JSON object/array values and plain-text key/value lines |
| Audit | `SecretExclusionAudit(scrubbedKeyCount, scrubbedValueCount, affectedSections, scrubbedPaths)`; `totalScrubbed`, `isClean`; `SecretExclusionStripper.REDACTED = "[REDACTED]"`; `isForbiddenKey`, `looksLikeSecretValue`, `containsSecrets`, `scrub`, `audit` |
| Checksum seal | Canonical SHA-256 (`CHECKSUM_ALGORITHM = "SHA-256"`, 64 lowercase hex) over sections sorted by enum name: for each section, digest absorbs `name`, NUL, payload UTF-8, NUL; verified with constant-time `MessageDigest.isEqual`; mismatch/tamper → `BackupIntegrityException` |
| Import secret rejection | A bundle with a valid checksum but any forbidden secret is rejected with `BackupIntegrityException` (`requireNoSecrets` runs after checksum verification) |
| Archive encryption | `EncryptedBackupArchive(formatVersion = 1, kdf = "PBKDF2WithHmacSHA256", iterations, saltBase64, ivBase64, ciphertextBase64)`; `DEFAULT_PBKDF2_ITERATIONS = 120_000`, range `1_000..5_000_000`; `SALT_BYTES = 16`, `IV_BYTES = 12`, `AES/GCM/NoPadding`, 256-bit key, `GCM_TAG_BITS = 128`; AAD = `"AuraBackupArchive|1|PBKDF2WithHmacSHA256|$iterations|$saltBase64|$ivBase64"`; wrong passphrase/tampered header/IV/salt/ciphertext → `BackupCryptoException` |
| Schema migration | `CURRENT_SCHEMA_VERSION = 1`, `MIN_SUPPORTED_SCHEMA_VERSION = 0`; v0→v1 compacts JSON payloads, scrubs secrets, re-seals checksum; future versions/downgrades rejected (`UnsupportedSchemaVersionException`) |
| Restore | `previewRestore` dry-run diff (`addedSections`, `changedSections`, `unchangedSections`, `localOnlySections`); `restoreSections` only selected sections with `RestoreMode.MERGE` (deep-merge JSON objects) or `RestoreMode.REPLACE`; rejected bundle leaves local state untouched; `restoreAll` |
| Integrity note | The integrity seal implemented here is the canonical SHA-256 checksum plus AES-256-GCM authentication tag (and AAD-bound header). The class does not implement a separate public-key/Ed25519 signature. |

**Verification** — `AuraProfileBackupEngineTest.kt` (100 tests: secret stripping, checksum order/tamper, migration, encryption/tamper, preview/restore semantics) and `CoreXrCryptoSecurityAuditTest.kt` (2 backup tests: stripper removes tokens/Wi-Fi PSK/PEM; tampered and secret-injected bundles rejected). `tools/security-audit-cli.mjs` check `privacy.secret-stripping-backup`.

### 2.5 Camera Privacy Shield & Multi-User Guest Demo Sandbox

**Files**
- `android/core-xr/src/main/kotlin/com/bloodaura/core/security/AuraPrivacyShield.kt`
- `android/core-xr/src/main/kotlin/com/bloodaura/core/security/MultiUserBiometricVault.kt`

**`AuraPrivacyShield` / `CameraPrivacyController` / `PublicPrivacyShield`**

| Control | Exact behavior |
| :--- | :--- |
| Capture request | `VisionCaptureRequest(caller, purpose, ephemeralOnly = true, consent)` — carries **no pixel buffer**; `CameraAccessAuditEntry` has no image bytes |
| Consent enum | `CaptureConsent.ONE_SHOT_VOICE`, `MANUAL_CAPTURE`, `SESSION_GRANTED`; `CaptureConsent.SESSION_GRANTED` requires `grantSessionConsent()` and is revocable |
| Silent denial reasons | `PRIVACY_SHUTTER_ENGAGED`, `LED_SELF_CHECK_FAULT`, `INVALID_CALLER` (blank), `INVALID_PURPOSE` (blank), `EPHEMERAL_ONLY_REQUIRED` (`ephemeralOnly == false`), `CONSENT_REQUIRED` (null consent), `SESSION_NOT_GRANTED`; every refusal returns `allowed = false`, `frameLeaseId = null`, no `frameAutoDeletedMs`, and is audit-logged |
| LED hardware invariant | Allowed capture sets `privacyLedActive = true` and returns `frameLeaseId`; `releaseFrameLease` clears LED only when no active leases remain; `purgeExpiredFrameLeases` drops leases past deadline and clears LED when empty |
| Ephemeral frame lease | `DEFAULT_EPHEMERAL_FRAME_TTL_MS = 5_000L`; default audit cap `DEFAULT_MAX_AUDIT_ENTRIES = 512`; `frameAutoDeletedMs = timestamp + ttl` |
| Bystander public-space shield | `PrivacyEnvironment.HOME`, `PUBLIC_TRANSIT`, `OFFICE_SHARED`; public spaces disable screen mirroring and notification previews, cap Bose open-ear volume at `ANTI_LEAKAGE_VOLUME_CAP = 55` percent (default volume `DEFAULT_VOLUME_PERCENT = 60`) unless Bluetooth earbuds are connected; volume request above cap clamps and sets `earbudsPromptVisible`; panic blackout hides sensitive panels and disables outward channels; `clearPanicBlackout` keeps mirroring/previews blocked in public |
| Mic mute & indicator | `setMicrophoneHardwareMuted(true)` forces microphone off and rejects activation until unmuted; unified `PrivacyIndicatorState`: camera in use → `GREEN`, microphone only → `AMBER`, none → `NONE`; banner text when camera/mic active; shutter/LED-fault states propagate |
| Hardware contract | `CameraPrivacyController` is the policy/state/audit arbiter; the host camera pipeline must drive the Aura RGB privacy LED, shutter and LED self-check and report them here. Any approved capture requires the LED active state. |

**`MultiUserBiometricVault` / `GuestSandboxPolicy` / `BiometricLockController`**

| Control | Exact behavior |
| :--- | :--- |
| Roles & profiles | `UserProfileRole.OWNER`, `FAMILY_MEMBER`, `GUEST_DEMO`; one OWNER only; `AuraUserProfile` stores spatial preferences (`preferredIpdMm = 63.5f`, `preferredVoiceId = "aura-default"`, `preferredLanguage = "en-US"`, `autoLockTimeoutSec = 60`, guest timeout `GUEST_AUTO_LOCK_TIMEOUT_SEC = 120`) |
| Guest sandbox | `GuestSandboxPolicy` blocks 6 capabilities for `GUEST_DEMO`: `OPENAI_SUBSCRIPTION_TOKEN`, `PRIVATE_BROWSER_TABS`, `NOTIFICATIONS`, `CLIPBOARD`, `SSH_KEYS`, `GITHUB_SESSIONS`; allowlist is exactly 3 apps: `blood_xr_9_worlds`, `imax_demo`, `youtube`; `grantGuestOpenAiAccess()` always returns false for guest |
| Guest session wipe | `GuestSessionState` tracks browser tabs, notifications, clipboard, SSH sessions, GitHub accounts, open apps, OpenAI active flag; wiped on `onGlassesRemoved()`, owner successful unlock, switching away from guest, updating active guest to non-guest, and starting a new guest demo; `lock()` preserves guest session unless reason is `GLASSES_REMOVED`; `exitGuestDemo()` returns to owner |
| Lock state machine | `BiometricLockState`: `UNLOCKED`, `LOCKED`, `BIOMETRIC_PENDING`, `LOCKOUT_COOLDOWN`; `BiometricAuthenticator` seam drives Android `BiometricPrompt`; `beginBiometricUnlock`, `completeBiometricUnlock`, `cancelBiometricUnlock`, `handleBiometricOutcome` (`AUTHENTICATED`, `FAILED`, `CANCELED`, `UNAVAILABLE`) |
| PIN hashing | `PinHashing`: salted SHA-256 (16-byte salt, `deriveHash(pin, salt) = SHA-256(salt ‖ pin UTF-8)`), constant-time byte-wise XOR comparison (`constantTimeEquals`); `PinCredential(algorithm = "SHA-256", saltHex, hashHex)` never stores plaintext; `PIN_MIN_LENGTH = 4`, `PIN_MAX_LENGTH = 8`, digits only |
| Lockout | 5 consecutive failed PIN/biometric attempts → `SHORT_LOCKOUT_MS = 30_000L`; 10 failures → `LONG_LOCKOUT_MS = 300_000L` (5 min); attempts ignored while in cooldown; success resets failure count; `refresh()` transitions cooldown → locked when deadline elapses |
| Instant lock / auto-lock | `onGlassesRemoved()` (DoF headset-off) → instant lock; `onPuckPowerButtonTap()` → instant lock; `enforceAutoLock` locks after per-profile timeout (`timeout <= 0` disables); `LockReason` records `MANUAL`, `GLASSES_REMOVED`, `PUCK_POWER_BUTTON`, `AUTO_LOCK_TIMEOUT` |

**Verification** — `AuraPrivacyShieldTest.kt` (65 tests) and `MultiUserBiometricVaultTest.kt` (96 tests), plus `CoreXrCryptoSecurityAuditTest.kt` checks `privacy.led-shield`, `privacy.biometric-vault`, and guest sandbox/brute-force cases. `tools/security-audit-cli.mjs` checks `privacy.led-shield` and `privacy.biometric-vault`.

### 2.6 Voice PII Redaction & Password Field Shield

**Files**
- `android/feature-voice/src/main/kotlin/com/bloodaura/voice/journal/VoiceTranscriptJournal.kt`
- `android/feature-voice/src/main/kotlin/com/bloodaura/voice/accessibility/VoiceAppActionBridge.kt`

**`VoiceTranscriptJournal` / `TranscriptRedactor` / `TranscriptExporter`**

| Control | Exact behavior |
| :--- | :--- |
| Turn model | `TranscriptTurn(id, sessionId, timestampMs, speaker, text, language = "en", voiceId, executedToolNames, latencyMs, pinned, redacted)`; `TranscriptSpeaker`: `USER`, `ASSISTANT`, `TOOL`, `SYSTEM` |
| Typed masks | `TranscriptRedactor`: `MASK = "[REDACTED]"`, `EMAIL_MASK = "[REDACTED_EMAIL]"`, `PHONE_MASK = "[REDACTED_PHONE]"`, `CARD_MASK = "[REDACTED_CARD]"`, `SSN_MASK = "[REDACTED_SSN]"`, `TOKEN_MASK = "[REDACTED_TOKEN]"` |
| Redaction rules | Email addresses; US/international phone numbers and local 7-digit forms (date-like values preserved); contiguous or grouped 16-digit card runs; SSN `###-##-####`; `Bearer` tokens with `Bearer [REDACTED_TOKEN]`; JWTs; OpenAI/Anthropic `sk-`/`pk-`/`rk-`, GitHub `gh[pousr]_`, AWS `AKIA`, Slack `xox…`, Google `AIza`, Hugging Face `hf_`; JSON-quoted and bare `key=value` secret names; spoken phrases (`my password is …`, `api key is …`) conservatively; deterministic and idempotent |
| Redact on store | `redactOnStore = true` by default; enabling it later scrubs existing stored turns; disabling it never unmasks prior masks; `redactTurn` also scrubs `sessionId`, `voiceId`, `executedToolNames` and sets `redacted = true` |
| Exports | `TranscriptExporter.exportMarkdown`, `exportJson`, `exportSrt` **always** redact every turn and title regardless of local setting; `importJson` sanitizes every imported turn; `TranscriptArchive` schema version 1 |
| Retention | `TranscriptRetentionPolicy(maxTurns = 2_000, ttlMs = 30 days, ephemeralNoSave = false)`; presets `SEVEN_DAYS`, `THIRTY_DAYS`, `NINETY_DAYS`, `EPHEMERAL_NO_SAVE`; pinned turns exempt from TTL/cap; `setRetentionPolicy` to ephemeral clears persisted store; `wipeAll` / `wipeSession`; `JsonFileTranscriptJournalStore` optional, `InMemoryTranscriptJournalStore` for tests |
| Stores | `TranscriptJournalStore` (`load`/`save`/`clear`); no store means in-memory only |

**`VoiceAppActionBridge` / `SpatialUiNode`**

| Control | Exact behavior |
| :--- | :--- |
| Sensitive-field predicate | `SpatialUiNode.isSensitive = isPassword || className.lowercase().contains("password")`; `safeLabel` returns `"password field"`; `isPassword` mirrors `AccessibilityNodeInfo.isPassword` |
| Read-aloud shield | `extractReadableSummary(root, maxChars = 600)` marks every sensitive subtree (node + descendants) and skips those node ids entirely before building reading-order text; password/PIN field text and content descriptions never enter spoken feedback |
| Labels / feedback | `displayName(node, number)` returns `"password field $number"` or `"password field"` for sensitive nodes; `handleInputText` on sensitive field returns feedback `"Text entered."`; `handleClearText` returns `"Field cleared."`; never echoes typed content or field text |
| Intent sanitization | `sanitizeIntent` replaces `intent.text` and `intent.rawUtterance` with `"[REDACTED]"` when `resolvedNode?.isSensitive == true` |
| Interaction safeguards | `resolveTarget` handles numbered badges, exact/prefix/substring/token matches and ambiguous ties ask for clarification; number overlay and scroll/click actions carry no sensitive payloads |

**Verification** — `VoiceTranscriptJournalTest.kt` (69 tests), `VoiceAppActionBridgeTest.kt` (72 tests), `VoicePipelineFuzzTest.kt` (10 tests, including `passwordNodesNeverLeakTextInSummariesFeedbackOrLabels`, `transcriptRedactorScrubsAdversarialPiiCompletely`, `transcriptJournalExportsNeverLeakAdversarialPii`). `tools/security-audit-cli.mjs` checks `privacy.pii-redactor`.

### 2.7 Beam Handoff Anti-Phishing

**File:** `android/core-xr/src/main/kotlin/com/bloodaura/core/connectivity/SpatialBeamHandoff.kt`

| Control | Exact behavior |
| :--- | :--- |
| Parser | `SpatialPayloadParser.parse(raw)` is pure/total (malformed input becomes `UnknownPayload`); recognizes `WEB_URL`, `WIFI`, `BLOOD_AURA_DEEPLINK`, `SSH`, `MOONLIGHT`, `TEL`, `MAILTO`, `GEO`, `CONTACT`, `CALENDAR`, `UNKNOWN`; `WifiPayload.toString()` redacts password, `SshPayload.toString()` redacts raw when credentials present |
| Length / control guard | `BeamSecurityValidator.MAX_URI_LENGTH = 4096`; rejects over-length payloads; rejects control characters (allows `\n`, `\r`, `\t` only for contact/calendar multiline); rejects single-line URI payloads containing line breaks |
| Dangerous schemes | Blocks (case/whitespace/control-normalized prefixes): `javascript:`, `data:` (including `data:text/html`), `file:` (`file:///`), `vbscript:`, `blob:`, `intent:`, `content:`, `jar:`, `view-source:`, `about:` |
| Web URL checks | Rejects missing host, credentials in URL flagged (`hasCredentials` → warning + confirmation), `http://` flagged as insecure warning; IDN/non-ASCII host or punycode (`xn--`) → warning + confirmation; homograph skeleton mapping (Cyrillic/Greek confusables), leet normalization (`0→o`, `1→l`, `3→e`, `4→a`, `5→s`, `7→t`, `8→b`, `9→g`), edit-distance ≤1 matching against 15 `TRUSTED_DOMAINS` (`bloodxr.com`, `youtube.com`, `youtu.be`, `github.com`, `plex.tv`, `jellyfin.org`, `google.com`, `netflix.com`, `spotify.com`, `apple.com`, `microsoft.com`, `paypal.com`, `amazon.com`, `twitch.tv`, `discord.com`) → lookalike warning + confirmation; trusted brand embedded in another domain warns + confirms |
| Payload-specific rules | Wi-Fi: blank SSID blocks; control char blocks; `OPEN`/`WEP`/`OTHER` warnings; hidden network warning; secured network without password warns; requires confirmation. Web URL: provider-aware routing (`YOUTUBE`, `PLEX`, `JELLYFIN`, `GITHUB_PR`, `BLOODXR_WORLD`, `GENERIC`). SSH: embedded password blocks; blank host blocks; confirmation required. Moonlight/Tel/Mailto/Geo/Contact/Calendar require confirmation; blank fields block. `bloodaura://` deep links validate mode/world/preset/watch-party route; `bloodaura://auth/...` is blocked (`Authentication deep links cannot be opened from a beam`); unknown routes blocked |
| Risk model | `BeamRiskLevel`: `BLOCKED` if any blocks; `WARNING` if warnings or confirmation needed; `SAFE` only when no blocks, no warnings, no confirmation; `BeamSecurityAssessment(allowed, riskLevel, requiresConfirmation, blocks, warnings)` |
| Handoff engine | `SpatialBeamHandoffEngine`: `submit(raw, source)` applies 3 s dedup cooldown (`DEFAULT_COOLDOWN_MS = 3_000L`, max 256 dedup keys), bounded history `DEFAULT_HISTORY_LIMIT = 50`; statuses `READY`, `PENDING_CONFIRMATION`, `BLOCKED`, `CONSUMED`, `DISMISSED`; blocked entries route no commands; pending entries require `confirm`/`confirmAndConsume`; `consumeCommands` only for `READY`; `SpatialBeamCommandMapper` maps safe payloads to typed `AuraCommand`s (e.g., YouTube → `SwitchModeCommand(IMAX_CINEMA)` + media panel; Moonlight → `SetRefreshRateCommand(120)` + `com.limelight`; SSH → `COMMAND_CENTER`) |

**Verification** — `SpatialBeamHandoffTest.kt` (132 tests) and `CoreXrCryptoSecurityAuditTest.kt` `spatialBeam_dangerousSchemesControlCharsOversizeAndSshPasswordBlocked`.

---

## 3. Blood XR WASM Sandbox & 120Hz Safety Guarantees

Blood XR worlds are compiled Blood 0.0.25 modules speaking **`bxr.abi` v1**. The contract is defined once in `android/native-bloodxr/src/main/cpp/abi.h` (C constants), mirrored by `vendor/blood-xr/host/abi.js` and the Kotlin layer (`BxrAbi` in `android/native-bloodxr/src/main/kotlin/com/bloodaura/bloodxr/abi/BxrAbiFrameValidator.kt`), and enforced in C++ by `android/native-bloodxr/src/main/cpp/perf/bxr_abi_validator.hpp`.

### 3.1 `bxr.abi` v1 Frame Contract & Validation

**Files**
- `android/native-bloodxr/src/main/cpp/abi.h` — generated C header, `VERSION 1u`, `CFG_WORDS 16u`, input/output layout constants.
- `android/native-bloodxr/src/main/cpp/perf/bxr_abi_validator.hpp` — header-only C++20 validator (`bloodxr::perf`).
- `android/native-bloodxr/src/main/kotlin/com/bloodaura/bloodxr/abi/BxrAbiFrameValidator.kt` — Kotlin mirror (`BxrAbi`, `BxrAbiFrameValidator`, `BxrPluginQuarantine`, `BxrAbiFrameBuffers`, `BxrFrameLimits`, `BxrBootConfigResult`, `BxrFrameValidationResult`, `BxrAbiViolation`).

**Boot contract and limits**

| Field | Exact constant / default |
| :--- | :--- |
| ABI version | `VERSION = 1` (`CFG_VERSION` word 0 must equal 1) |
| Config layout | `CFG_WORDS = 16`; `CFG_VERSION = 0`, `CFG_MAX_INSTANCES = 1`, `CFG_MAX_DRAWS = 2`, `CFG_MAX_EVENTS = 3`, `CFG_WANTS = 4`, `CFG_TARGET_HZ = 5` |
| Wants mask | `WANT_VR = 1`, `WANT_AR = 2`, `WANT_HANDS = 4`, `WANT_PLANES = 8`, `WANT_DEPTH = 16`, `WANT_LIGHT = 32`, `WANT_ANCHORS = 64`, `WANT_NO_MENU = 128`, `WANT_MENU_RIGHT = 256`, `WANT_RUN_ON = 512`; unknown bits flagged and masked out |
| Limits | defaults `DEFAULT_MAX_INSTANCES = 4096`, `DEFAULT_MAX_DRAWS = 512`, `DEFAULT_MAX_EVENTS = 128`, `DEFAULT_TARGET_HZ = 120`; caps `MAX_INSTANCES_CAP = 65536`, `MAX_DRAWS_CAP = 16384`, `MAX_EVENTS_CAP = 4096`; non-positive/oversized values flagged and replaced with defaults |
| Refresh rates | `isSupportedTargetHz` / `is_supported_target_hz`: `72`, `90`, `120` only |
| Output header | `OUT_WORDS = 32`; `OUT_DRAWS = 0`, `OUT_INSTANCES = 1`, `OUT_EVENTS = 2` |
| Instance layout | `INSTANCE_STRIDE = 12` words: `INST_POS = 0` (3 floats), `INST_COLOR = 3` (one packed `unorm8x4` RGBA word — **not** a float lane; white `0xffffffff` has NaN float bits), `INST_ROT = 4` (4 floats), `INST_SCALE = 8` (3 floats), `INST_PARAM = 11` (1 float) |
| Draw / event / env layout | `DRAW_STRIDE = 4` (`DRAW_MESH = 0`, `DRAW_MATERIAL = 1`, `DRAW_FIRST = 2`, `DRAW_COUNT = 3`); `EVENT_STRIDE = 8`; `ENV_WORDS = 96` (`ENV_SUN_DIR = 0`, `ENV_EXPOSURE = 3`, `ENV_FOG_END = 11`) |
| Modes / blends | `MODE_FLAT = 0`, `MODE_VR = 1`, `MODE_AR = 2`; `BLEND_OPAQUE = 0`, `BLEND_ALPHA = 1`, `BLEND_ADDITIVE = 2` |
| Quarantine | `DEFAULT_QUARANTINE_THRESHOLD = 3` consecutive corrupt frames latch `BxrPluginQuarantine.isQuarantined` / C++ `PluginQuarantine.quarantined`; stays latched after clean frames until explicit `releaseQuarantine()` / `release_quarantine()` or `reset()` |

**Violation bitmask (20 named codes, shared by Kotlin `BxrAbiViolation` and C++ `kViolation*`)**

| Bit | Code | Meaning / sanitizer action |
| :--- | :--- | :--- |
| 0 | `CONFIG_TOO_SHORT` | Config array shorter than 16 words; missing words use defaults |
| 1 | `VERSION_MISMATCH` | `cfg[0] != 1`; sanitized to 1 |
| 2 | `MAX_INSTANCES_INVALID` | ≤0 or >65536; reset to 4096 |
| 3 | `MAX_DRAWS_INVALID` | ≤0 or >16384; reset to 512 |
| 4 | `MAX_EVENTS_INVALID` | ≤0 or >4096; reset to 128 |
| 5 | `TARGET_HZ_INVALID` | Not 72/90/120; reset to 120 |
| 6 | `WANTS_UNKNOWN_BITS` | Negative or bits outside known mask; masked |
| 7 | `OUT_HEADER_TOO_SHORT` | `out` shorter than 32 words; counts treated as 0 |
| 8 | `INSTANCE_BUFFER_TOO_SHORT` | `inst` shorter than `maxInstances * 12`; effective cap reduced to available words |
| 9 | `DRAW_BUFFER_TOO_SHORT` | `draws` shorter than `maxDraws * 4`; effective cap reduced |
| 10 | `EVENT_BUFFER_TOO_SHORT` | `events` shorter than `maxEvents * 8`; effective cap reduced |
| 11 | `ENV_BUFFER_TOO_SHORT` | `env` shorter than 96 words; available words sanitized only |
| 12 | `INSTANCE_COUNT_OUT_OF_BOUNDS` | Negative → 0; > effective cap → cap |
| 13 | `DRAW_COUNT_OUT_OF_BOUNDS` | Negative → 0; > effective cap → cap |
| 14 | `EVENT_COUNT_OUT_OF_BOUNDS` | Negative → 0; > effective cap → cap |
| 15 | `DRAW_RANGE_OUT_OF_BOUNDS` | `first/count` outside `[0, instanceCount]`; clamped to instance range |
| 16 | `INSTANCE_NON_FINITE` | Non-finite pos → 0, scale → 1, param → 0; non-finite rotation lanes replaced with identity `(0,0,0,1)` |
| 17 | `INSTANCE_ROTATION_INVALID` | Finite quaternion with norm² ≤ 1e-12 or non-finite norm; replaced with identity |
| 18 | `ENVIRONMENT_NON_FINITE` | Non-finite env word → dark safe fallback: sun dir index 1 → `1.0f`, exposure → `1.0f`, fog end → `52.0f`, else `0.0f` |
| 19 | `AR_CLEAR_NOT_BLACK` | In `MODE_AR` or additive blend, non-pure-black RGB clear color flagged and forced to `(0,0,0,0)` (colors forced black, not white) |

`BxrAbiFrameValidator()` composes `validateBootConfig` and `validateFrame` (which calls `validateAndSanitizeFrame` then records into quarantine); clean frames are left byte-for-byte untouched. Top-level wrappers `validateBootConfig` and `validateAndSanitizeFrame` mirror the C++ free functions.

**Verification** — `BxrAbiFrameValidatorTest.kt` (67 tests) and `BloodXrRuntimeHardeningTest.kt` (14 tests covering ABI sanitization, clamp ranges, AR/additive clear, quarantine latch/release, mesh batching, LOD, layer composer, staging ring, material compiler); `tools/security-audit-cli.mjs` verifies all 9 `site/xr/*.wasm` headers and SHA-256 manifest entries.

### 3.2 Linear-Memory Zero-Growth & 120Hz Execution Guard (`WasmExecutionGuard`)

**File:** `android/native-bloodxr/src/main/kotlin/com/bloodaura/bloodxr/runtime/WasmExecutionGuard.kt`

| Control | Exact constants / behavior |
| :--- | :--- |
| Page accounting | `PAGE_SIZE_BYTES = 65_536L` (64 KiB); default ceiling `DEFAULT_MAX_PAGES = 128` (8 MB); absolute hard cap `MAX_HARD_CAP_PAGES = 512` (32 MB) |
| Strictness profiles | `WasmMemoryStrictness.PROD_STRICT` (default; any post-warmup page growth is a terminating violation) vs `DEV_PERMISSIVE` (`WasmGuardConfig.development`: 120 warmup frames, 12 consecutive-growth leak threshold); `WasmGuardConfig.production()` / `.development()` / `.forEnvironment(development, targetRefreshHz)` |
| Guard config defaults | `targetRefreshHz = 120`, `maxPages = 128`, `hardCapPages = 512`, `memoryWarmupFrames = 30`, `leakConsecutiveGrowthFrames = 6`, `sustainedOverrunFrames = 5`, `spikeFraction = 0.5`, `rollingWindowFrames = 120`, `fuelSafetyHeadroomFraction = 0.10f`, `maxConsecutiveFuelExhaustions = 3`, `terminateOnFloorSustainedOverrun = true` |
| Memory violations | `MEMORY_GROWTH_AFTER_WARMUP` (strict post-warmup growth latches termination), `MEMORY_LEAK_DETECTED` (consecutive growth frames), `MEMORY_LIMIT_EXCEEDED` (pages > maxPages), `MEMORY_HARD_LIMIT_EXCEEDED` (pages > hardCapPages) |
| Refresh tiers | `SUPPORTED_REFRESH_RATES = [120, 90, 72]`; `normalizeRefreshRate` snaps to nearest, ties prefer lower tier; frame budgets are `1_000_000 / hz` µs (120 Hz = 8,333.33 µs; 90 Hz = 11,111.11 µs) |
| Frame watchdog | `FRAME_SPIKE` when frame > 50% of budget (`spikeFraction`); `FRAME_OVERRUN` when frame > budget; after `sustainedOverrunFrames = 5` consecutive overruns adds `SUSTAINED_OVERRUN` and steps down refresh `120 → 90 → 72` (`REFRESH_STEP_DOWN_RECOMMENDED`); at 72 Hz floor latches termination when `terminateOnFloorSustainedOverrun` is true |
| Instruction fuel | Base per-frame allowance `FUEL_120_HZ = 4_000_000L`, `FUEL_90_HZ = 5_500_000L`, `FUEL_72_HZ = 7_000_000L`; thermal scaling `NOMINAL 1.0f`, `WARM 0.85f`, `HOT 0.65f`, `CRITICAL 0.40f`; `fuelAllowanceFor` = round(base × thermal scale × (1 − headroom)); over-allowance adds `FUEL_EXHAUSTED`; `maxConsecutiveFuelExhaustions = 3` → `FUEL_STARVATION` + termination |
| Capability sandbox | `WasmCapabilityPolicy` maps import names to `WasmCapability.CLOCK`, `HAND_TRACKING`, `AUDIO_EVENTS`, `PERSISTENT_KV`; unknown imports denied (`DISALLOWED_IMPORT`); network/socket/HTTP/WebSocket/`://` patterns classify as `NETWORK_DENIED` and can never be granted (constructor enforces `NETWORK_DENIED !in allowedCapabilities`), latching `NETWORK_ACCESS_DENIED` + termination; policies `standard()`, `clockOnly()`, `pureCompute()` |
| Snapshot / telemetry | `WasmHealthSnapshot` exposes memory pages, peak, bytes, utilization, pageGrowthFrames, leakGrowthEvents, fuel remaining, frame utilization, rolling avg/p95/max, spike/overrun counts, violations, denied imports, `terminated`; `shouldTerminate()` and `terminationReasons()` |
| Lifecycle hooks | `recordModuleLoaded(initialPages)`, `recordMemoryPages(pages)`, `updateThermalPressure`, `validateImportTable(names)`, `recordFrameExecution(frameMicros, fuelConsumed, memoryPages?, thermalPressure?)`, `reset()` |

**Verification** — `WasmExecutionGuardTest.kt` (70 tests: warmup boundary, strict/dev growth, capacity/hard-cap, leak creep, thermal scaling, fuel tiers/headroom/starvation, refresh step-down, capability/network denial) and `BloodXrRuntimeHardeningTest.kt` (post-warmup leak, fuel starvation, thermal scaling across tiers).

### 3.3 Crash-Isolated Supervisor & LRU Teardown (`BloodXrWorldSupervisor`)

**File:** `android/native-bloodxr/src/main/kotlin/com/bloodaura/bloodxr/runtime/BloodXrWorldSupervisor.kt`

| Control | Exact behavior |
| :--- | :--- |
| Lifecycle states | `WorldLifecycleState`: `UNLOADED`, `LOADING`, `ACTIVE`, `SUSPENDED`, `FAULTED`, `DISPOSED` |
| Fault reasons | `WorldFaultReason`: `BOOT_FAILURE`, `WASM_TRAP`, `ABI_VALIDATION_FAILED`, `FRAME_WATCHDOG`, `RESTORE_FAILURE` |
| Defaults | `DEFAULT_MAX_WARM_WORLDS = 3`; `DEFAULT_FRAME_WATCHDOG_MS = 50f`; `DEFAULT_WATCHDOG_CONSECUTIVE_FRAMES = 3`; `DEFAULT_MAX_MEMORY_PAGES = 256` (16 MB across active + warm); `DEFAULT_FALLBACK_WORLD_ID = "blood_aura_stage"`; `DEFAULT_FRAME_TIME_MS = 1000f / 120f`; `HOT_SWAP_BUDGET_MILLIS = 5L` (`HOT_SWAP_BUDGET_NANOS`); `ABI_VERSION = 1`, `CONFIG_WORDS = 16`, page size 64 KiB |
| Backend seam | `BloodXrRuntimeBackend`: `boot(worldId, configWords)`, `stepFrame(handle, frameTimeMillis)`, `free(handle)`, optional `readConfigWords`, `memoryPages`, `readState`, `restoreState`; `FRAME_OK = 0`; any thrown trap or non-zero status faults only the offending world |
| Hot swap | Active world is saved (`WorldStateSnapshot` with `customStateWords`, `dimLevel`, `cameraPosition`, `cameraOrientation`), moved to warm `SUSPENDED`; target warm world resumes without reboot and restores state; LRU pool max 3, least-recently-used evicted (`bxr_free`) when exceeding capacity or 256-page budget |
| Crash isolation | Boot failure, null handle, ABI version mismatch (`readConfigWords` check `words[0] == abiVersion`), thrown JNI/native trap, non-zero frame status, 3 consecutive >50 ms frames, or restore failure fault the world, emit `WorldCrashDiagnostics` + `WorldLifecycleEvent`, free the handle (`bxr_free` always called once), and auto-activate the fallback stage (`DEFAULT_FALLBACK_WORLD_ID`) |
| Teardown | `unloadWorld`, `suspendActiveWorld`, `enforceMemoryBudget`, `dispose`/`close` free handles of all active/suspended worlds; `FAULTED` slots always free their handles; lifecycle listeners via `BloodXrLifecycleListener` / `addLifecycleListener` |
| State/telemetry | `WorldSlotState` (handle, memoryPages, savedState, crash, bootCount, frameCount, consecutiveSlowFrames), `WorldSupervisorState` (activeWorldId, worlds, warmWorldIds LRU order, totalMemoryPages/Bytes, lastFault, lastEvent, swapCount, faultCount, fallbackCount, evictionCount, `lastSwitchWasHotSwap`), `WorldFrameResult` |

**Verification** — `BloodXrWorldSupervisorTest.kt` (65 tests: state machine, boot/ABI validation failures, step traps, restore failures, LRU eviction, 5 ms warm swap, fallback activation, handle freeing) and `BloodXrRuntimeHardeningTest.kt` (rapid 50-world swaps with faults never leak handles or overflow LRU; lifecycle hardening).

### 3.4 Atomic LAN Hot-Reload & Rollback (`BloodXrHotReloadClient`)

**File:** `android/native-bloodxr/src/main/kotlin/com/bloodaura/bloodxr/dev/BloodXrHotReloadClient.kt`
**Companion dev CLI:** `scripts/dev-bloodxr.mjs` (LAN-only HTTP + SSE, `DEFAULT_PORT = 7788`, `DEFAULT_HOST = "127.0.0.1"`, `DEFAULT_CHUNK_BYTES = 65536`, `MAX_WASM_BYTES = 16 * 1024 * 1024`, protocol/abi version 1)

| Control | Exact behavior |
| :--- | :--- |
| Protocol constants | `PROTOCOL_VERSION = 1`, `ABI_VERSION = 1`, `DEFAULT_PORT = 8765`, `MAX_WASM_BYTES = 16 * 1024 * 1024` (16 MiB), `MAX_FRAME_BYTES = MAX_WASM_BYTES + 64 * 1024`, `RELOAD_TARGET_MS = 200` |
| Wire format | `HotReloadWire`: 4-byte magic `"BXRH"`, 1-byte type, 4-byte big-endian payload length, payload; `HEADER_BYTES = 9`; message types `HELLO=1`, `BUILD_STARTED=2`, `BINARY_READY=3`, `BINARY_CHUNK=4`, `BUILD_ERROR=5`, `ACK=6`, `PING=7`, `PONG=8`; decode rejects bad magic, truncated header, unknown type, length mismatch, oversized payload, trailing bytes |
| LAN endpoint guard | `LanEndpointGuard.validate`: schemes `ws`, `wss`, `http`, `https`; host must be RFC-1918 IPv4 (`10.x`, `172.16–31.x`, `192.168.x`), `127.0.0.1`, or `localhost`; rejects credentials (`@`), IPv6 (`[`, multiple colons), invalid ports outside `1..65535`; default port 8765; error codes include `INVALID_ENDPOINT`, `UNSUPPORTED_SCHEME`, `CREDENTIALS_NOT_ALLOWED`, `IPV6_NOT_ALLOWED`, `INVALID_PORT`, `HOST_NOT_LAN` |
| Reassembly | `WasmChunkReassembler(maxBinaryBytes = 16 MiB)`: tolerates out-of-order chunks and identical duplicates, rejects negative buildSeq, blank worldId, non-positive byteSize/chunkCount, size > max, chunkCount > byteSize, invalid sha256 format, invalid chunk index, empty chunk, conflicting duplicate, size mismatch, missing chunk, invalid `\0asm` magic, SHA-256 mismatch; requires exact SHA-256 match before emitting `Complete(ReassembledWasm)` |
| ABI validation | `AbiV1Validator.validate`: `booted.handle != 0L` and `booted.abiVersion == 1`; errors `BOOT_RETURNED_NULL_HANDLE`, `ABI_VERSION_MISMATCH`; errors `BOOT_FAILED`, `INVALID_WASM_MAGIC`, `BINARY_TOO_LARGE`, `INVALID_WORLD_ID`, `STALE_BUILD_SEQ`, `WORLD_ID_MISMATCH`, etc. |
| Atomic swap | `AtomicWorldSwapper`: boot candidate on a **fresh handle** first; only after handle/ABI validation activates it and destroys previous handle; any failure calls loader destroy on failed handle and leaves `activeWorld` unchanged (rollback), reporting `HotReloadErrorReport` with `preservedBuildSeq`, `failedBuildSeq`, `rollbackPerformed`; emits `ACK(buildSeq, reloadMs)` on success |
| State machine / reconnect | `HotReloadPhase`: `DISCONNECTED`, `CONNECTING`, `CONNECTED`, `RECEIVING`, `SWAPPING`, `ERROR`; `HotReloadState` variants carry endpoint/world/build/chunk progress; `ReconnectBackoffPolicy(initialDelayMs = 500, maxDelayMs = 8000, multiplier = 2.0)`; error stages `ENDPOINT`, `CONNECTION`, `PROTOCOL`, `REASSEMBLY`, `VALIDATION`, `BOOT`, `COMPILE`, `SWAP` |
| Local development gate | `LanEndpointGuard` blocks public Internet endpoints before connection; public peers are rejected with `HOST_NOT_LAN`; `scripts/dev-bloodxr.mjs` serves generated WASM plus manifest only over LAN/localhost with SSE reload events |

**Verification** — `BloodXrHotReloadClientTest.kt` (82 tests: wire round-trips/bounds, LAN guard, chunk reassembly, SHA/magic checks, ABI validation, atomic rollback, backoff) and `BloodXrRuntimeHardeningTest.kt` (`hotReloadClient_badPayloadsAndPublicEndpointRollBackAtomically`). `tests/wasm-soak-stress.test.mjs` exercises three cold reload cycles per world across all 9 worlds with deterministic geometry/ABI and zero memory growth.

### 3.5 C++20 Host Boundary and Validator Mirror

- `android/native-bloodxr/src/main/cpp/abi.h` — generated `bxr.abi` v1 constants (not hand-edited).
- `perf/bxr_abi_validator.hpp` — header-only C++20 mirror of the 20 violation bits, `BootConfigValidation`, `FrameBufferViews`, `FrameValidationOptions`, `FrameValidationResult`, `validate_boot_config`, `validate_and_sanitize_frame`, `PluginQuarantine`, `AbiFrameValidator`, `record_frame`, `environment_fallback`.
- `perf/bxr_instance_culler.hpp`, `perf/bxr_mesh_batcher.hpp`, `perf/bxr_lod_selector.hpp`, `vulkan/xr_multilayer_compositor.hpp`, `vulkan/xr_staging_ring.hpp`, `vulkan/xr_frame_pacing.hpp`, `vulkan/xr_swapchain_additive.hpp` — header-only C++20 hot paths.
- `bloodxr_host_jni.cpp` — JNI host; `dlopen`/`dlsym` loader for optional `libblood_aura_xr.so`, `BLEND_ADDITIVE` 120 Hz 1920×1200 contract, deterministic embedded fallback scene when the `.so` is absent; CMake target `bloodxr_host` (`-Wall -Wextra`, C++20).
- `android/native-neutts/src/main/cpp/neutts_jni.cpp`, `neutts_fallback.cpp`, `fallback_include/neutts.h` — C++20 JNI fallback synthesizer; CMake `-Wall -Wextra -Wno-unused-parameter`.
- Module CMake configs: `android/native-bloodxr/src/main/cpp/CMakeLists.txt` (C++20), `android/native-neutts/src/main/cpp/CMakeLists.txt` (C++20).
- Standalone strict compile gate: `tests/cpp-headers-audit.test.mjs` compiles six headers together with `g++ -std=c++20 -Wall -Wextra -Werror -Wpedantic -O2 -I android/native-bloodxr/src/main/cpp`, runs the binary, and requires `ALL_6_CPP20_HEADERS_PASS` (see §5.3).

---

## 4. R8 / ProGuard Release Hardening

All eight Android modules ship an R8/ProGuard rule file: the app rule file (`android/app/proguard-rules.pro`) plus one `consumer-rules.pro` in each of the seven library modules. Total = **7 files**:

1. `android/app/proguard-rules.pro`
2. `android/core-xr/consumer-rules.pro`
3. `android/feature-openai/consumer-rules.pro`
4. `android/feature-voice/consumer-rules.pro`
5. `android/feature-workspace/consumer-rules.pro`
6. `android/native-bloodxr/consumer-rules.pro`
7. `android/native-neutts/consumer-rules.pro`
8. `android/core-ui/consumer-rules.pro`

### 4.1 Per-File Rule Summary

| File | Key rules / preserved surfaces |
| :--- | :--- |
| `android/app/proguard-rules.pro` | Crash/readability attributes (`SourceFile`, `LineNumberTable`), `-renamesourcefileattribute SourceFile`; annotation/InnerClasses/EnclosingMethod/Signature; keeps `MainActivity`, `BloodAuraApplication`, and `com.bloodaura.app.**` extending `android.app.Activity`, `android.app.Service`, `android.content.BroadcastReceiver`, `android.content.ContentProvider`, `android.app.Application`, `android.app.backup.BackupAgent`; keeps kotlinx.serialization annotations/`Serializable`/`Serializer`/`KSerializer`, `kotlinx.serialization.json.**` Companion/serializer, `com.bloodaura.**` Companion/`KSerializer`, `com.bloodaura.**$$serializer`; keeps Charge/XR entrypoints `androidx.xr.**`, `com.google.android.xr.**`, `com.android.extensions.xr.**`, `org.khronos.openxr.**` + `native <methods>`; `-keepclasseswithmembernames class com.bloodaura.** { native <methods>; }`; strips verbose release logs with `-assumenosideeffects class android.util.Log { public static int v(...); public static int d(...); }`; `-dontwarn` Conscrypt/BouncyCastle/OpenJSSE |
| `android/core-ui/consumer-rules.pro` | Annotation attributes only; the design system is reached through ordinary calls and needs no keeps. |
| `android/core-xr/consumer-rules.pro` | Attributes (`*Annotation*`, `Signature`, `InnerClasses`, `EnclosingMethod`); kotlinx.serialization Json Companion/serializer; `-keep @kotlinx.serialization.Serializable class com.bloodaura.core.** { *; }`; `com.bloodaura.core.**$$serializer`; Companion/serializer members; enum `values()`/`valueOf(String)`/`getEntries()`; `@SerialName` annotations/fields; `-keep class com.bloodaura.core.protocol.** { *; }` (sealed `AuraCommand` hierarchy, modes, workspace state, codec) |
| `android/feature-openai/consumer-rules.pro` | Attributes incl. `Exceptions`; kotlinx.serialization runtime keep + Json factories; `-keep @kotlinx.serialization.Serializable class com.bloodaura.openai.** { *; }`; generated `$$serializer`; Companion/`INSTANCE`/serializer + custom serializers; enum names; `-dontwarn` okhttp3/okio/javax.annotation/Conscrypt/BouncyCastle/OpenJSSE |
| `android/feature-voice/consumer-rules.pro` | Keeps `com.bloodaura.voice.VoiceToVoiceOrchestrator { public *; }`; attributes incl. `Exceptions`; kotlinx.serialization runtime + Json factories; `-keep @kotlinx.serialization.Serializable class com.bloodaura.voice.** { *; }`; generated `$$serializer`; Companion/`INSTANCE`/serializer; enum names; `-dontwarn` okhttp3/okio/javax.annotation/Conscrypt/BouncyCastle/OpenJSSE |
| `android/feature-workspace/consumer-rules.pro` | Attributes; kotlinx.serialization Json factories; `-keep @kotlinx.serialization.Serializable class com.bloodaura.workspace.** { *; }`; generated `$$serializer`; Companion/serializer; enum helpers; `@SerialName` annotations/fields; keeps public constructors/fields/methods for `com.bloodaura.workspace.**` state models used by Compose/JSON persistence |
| `android/native-bloodxr/consumer-rules.pro` | JNI boundary: `-keepclasseswithmembernames class com.bloodaura.bloodxr.** { native <methods>; }`; keeps `BloodXrEngineBridge`, `BloodXrEngineBridge$*`, `BloodXrEngineHost`, `BloodXrWorldCatalog`, `BloodXrWorld`; keeps `com.bloodaura.bloodxr.abi.**`, `.catalog.**`, `.dev.**`, `.runtime.**`, `.materials.**`; attributes incl. `Exceptions`; kotlinx.serialization runtime; `@Serializable` bloodxr models + `$$serializer` + Companion/`INSTANCE`/serializer + enum names |
| `android/native-neutts/consumer-rules.pro` | JNI boundary: `-keepclasseswithmembernames class com.bloodaura.neutts.** { native <methods>; }`; keeps `NeuTtsJni`, `NeuTtsNativeBridge`, `NeuTtsNativeBridge$*`, `NeuTtsException`; keeps `NeuTtsStreamCallbacks` and callback methods `boolean onAudio(float[])`, `void onWord(int, java.lang.String, double, double)`; attributes incl. `Exceptions`; kotlinx.serialization runtime; `@Serializable` neutts models + `$$serializer` + Companion/`INSTANCE`/serializer + enum names; `-dontwarn` okhttp3/okio/javax.annotation/Conscrypt/BouncyCastle/OpenJSSE |

### 4.2 Build Wiring and Current Activation State

- `android/app/build.gradle.kts` release build type declares `proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")`.
- All seven library modules declare `consumerProguardFiles("consumer-rules.pro")` in `android { defaultConfig { ... } }`:
  `core-ui`, `core-xr`, `feature-workspace`, `feature-openai`, `feature-voice`, `native-neutts`, `native-bloodxr`.
- **Release optimization.** R8 minification and resource shrinking run when building the unsigned ARM64 release. The debug build stays unminified and additionally supports x86_64. The release bundle includes the matching crash mapping.

### 4.3 Static Verification Gate

`tests/proguard-rules.test.mjs` (8 tests) enforces:

1. Exactly the 7 expected `.pro` files exist under `android/` and are non-empty.
2. Balanced braces in every `.pro` file.
3. Directives outside blocks start with valid ProGuard/R8 directives (`keep`, `keepclassmembers`, `keepclasseswithmembers`, `assumenosideeffects`, `keepattributes`, `dontwarn`, etc.).
4. `native-neutts` and `native-bloodxr` consumer rules keep their JNI classes and preserve native methods (`native <methods>;` or wildcard keep).
5. `app/proguard-rules.pro` keeps manifest components (`MainActivity`, `BloodAuraApplication`, `Activity`/`Service`/`BroadcastReceiver`/`ContentProvider` subclasses).
6. `app/proguard-rules.pro` contains an `-assumenosideeffects class android.util.Log { ... }` block stripping `Log.v` and `Log.d` and has no `-dontoptimize`.
7. `app/proguard-rules.pro` keeps crash attributes (`SourceFile`, `LineNumberTable`), serialization (`Serializable`/`Serializer`/`KSerializer`, `$$serializer`, `KSerializer serializer(...)`), XR (`androidx.xr.**`, `org.khronos.openxr.**`, `com.android.extensions.xr.**`) and JNI (`-keepclasseswithmembernames class com.bloodaura.** { native <methods>; }`).
8. All seven library modules declare `consumerProguardFiles("consumer-rules.pro")` in their `build.gradle.kts`.

Run: `node --test tests/proguard-rules.test.mjs` (also included in `npm test`).

---

## 5. Continuous Verification Matrix & Quality Gates

### 5.1 Kotlin JUnit 4 Suites Across 8 Modules

Run all Android unit tests + build debug APK (matches CI):

```bash
cd android
gradle testDebugUnitTest assembleDebug --no-daemon
```

Targeted module runs:

```bash
cd android
gradle :app:testDebugUnitTest
gradle :core-xr:testDebugUnitTest
gradle :feature-openai:testDebugUnitTest
gradle :feature-voice:testDebugUnitTest
gradle :feature-workspace:testDebugUnitTest
gradle :native-bloodxr:testDebugUnitTest
gradle :native-neutts:testDebugUnitTest
```

| Module | Test `.kt` files | `@Test` cases | Wave 11 hardening/fuzz/stress files (cases) |
| :--- | ---: | ---: | :--- |
| `:app` | 8 | 66 | — |
| `:core-ui` | 1 | 8 | — |
| `:core-xr` | 55 | 2,648 | 3 files / 28 cases: `CoreXrAudioDspStressTest.kt` (10), `CoreXrCryptoSecurityAuditTest.kt` (13), `CoreXrProtocolFuzzTest.kt` (5) |
| `:feature-openai` | 15 | 484 | 1 file / 22 cases: `OpenAiSecurityResilienceAuditTest.kt` (22) |
| `:feature-voice` | 21 | 887 | 2 files / 19 cases: `VoiceInterpreterLatencyStressTest.kt` (9), `VoicePipelineFuzzTest.kt` (10) |
| `:feature-workspace` | 93 | 4,472 | 3 files / 26 cases: `WorkspaceGamingMediaStressTest.kt` (6), `WorkspaceParsersFuzzTest.kt` (7), `WorkspaceConcurrencyStressTest.kt` (13) |
| `:native-bloodxr` | 15 | 757 | 1 file / 14 cases: `BloodXrRuntimeHardeningTest.kt` (14) |
| `:native-neutts` | 8 | 385 | 1 file / 13 cases: `NeuTtsPipelineHardeningTest.kt` (13) |
| **Total** | **216** | **9,707** | **11 files / 122 hardening cases** |

**Hardening/fuzz/stress suites — exact test coverage**

| File | Cases | Focus |
| :--- | ---: | :--- |
| `android/core-xr/src/test/kotlin/com/bloodaura/core/hardening/CoreXrAudioDspStressTest.kt` | 10 | 48k-sample echo-canceller soak with non-finite spikes, divergence guard, double-talk freeze, parametric EQ extreme boost/cut soak, HRTF pole sweep, acoustic room Sabine/reflections extremes, 20k SPSC ring FIFO, 50k object-pool churn |
| `android/core-xr/src/test/kotlin/com/bloodaura/core/hardening/CoreXrCryptoSecurityAuditTest.kt` | 13 | Clipboard AES-GCM tamper/wrong code/sensitive TTL; remote public IP, 5-fail lockout, replay/expired/tampered HMAC; beam dangerous schemes/control chars/oversize/SSH password; backup stripper/tamper; guest sandbox/lockout; privacy camera denial and transit volume cap |
| `android/core-xr/src/test/kotlin/com/bloodaura/core/hardening/CoreXrProtocolFuzzTest.kt` | 5 | Protocol codec fuzz (garbage/truncated/mutated/deep JSON/unicode), BVH fuzz vs brute force, optical calibration fuzz, ambient-lux dimmer fuzz, travel stabilizer fuzz |
| `android/feature-openai/src/test/kotlin/com/bloodaura/openai/hardening/OpenAiSecurityResilienceAuditTest.kt` | 22 | PKCE entropy/S256/50 unique pairs, mismatched/missing OAuth state, 429/Retry-After circuit breaker + half-open probes, token bucket bounds, planner high-risk confirmation + undo, reserved 24 tool names/plugin identifier/argument validation, 100-turn compaction |
| `android/feature-voice/src/test/kotlin/com/bloodaura/voice/hardening/VoiceInterpreterLatencyStressTest.kt` | 9 | All 9 languages + `en-GB` bidirectional sessions, offline phrasebook determinism, emoji/overlong/empty resilience, rapid language-pair switching, 1,000-turn mixed-regime latency percentiles, stage bottleneck spike, SLA grades, rolling window monotonicity |
| `android/feature-voice/src/test/kotlin/com/bloodaura/voice/hardening/VoicePipelineFuzzTest.kt` | 10 | NLU garbage/compound parsing, endpointer adversarial PCM, offline Whisper adversarial PCM, wake spotter 200 adversarial frames + self-echo suppression, dictation fuzz, password nodes never leak, transcript redactor/exports adversarial PII |
| `android/feature-workspace/src/test/kotlin/com/bloodaura/workspace/hardening/WorkspaceGamingMediaStressTest.kt` | 6 | 3,000-chunk replay buffer RAM cap/IDR clips, 5,000 120 Hz OpenTrack poses with NaN/gimbal lock, Stream Deck hysteresis/folders, 200-step watch-party drift with 4 peers + seek spike, 1–16 window tiling overlap, 1–5 monitor remote bitrate budgets |
| `android/feature-workspace/src/test/kotlin/com/bloodaura/workspace/hardening/WorkspaceParsersFuzzTest.kt` | 7 | ANSI terminal hostile escapes, unified diff malformed input, log-stream malformed JSON/bad regex/flood, iCalendar truncation/folding, markdown paginator pathologies, math expression clean errors, BCBP boarding-pass corrupted scans |
| `android/feature-workspace/src/test/kotlin/com/bloodaura/workspace/hardening/WorkspaceConcurrencyStressTest.kt` | 13 | 1,000-step 120 Hz window physics finite/energy stable, 500-notification burst bounded queues/eviction, cinema/focus suppression, clear-all, 50-mutation Kanban undo/redo/JSON, 300-capture inbox/search/Obsidian export/archive, smart-home lock explicit confirmation + staged voice unlock, Home Assistant LAN guard + token redaction, env interpolation + guard, cURL export redaction, concurrent StateFlow collector storms |
| `android/native-bloodxr/src/test/kotlin/com/bloodaura/bloodxr/hardening/BloodXrRuntimeHardeningTest.kt` | 14 | ABI NaN/Inf matrix sanitize + packed color preservation, draw/instance clamps, AR/additive clear, quarantine latch/release, WASM page-creep leak, fuel starvation, thermal tier scaling, 50-world rapid swaps/faults no handle leak, hot-reload bad payload/public endpoint rollback, 1,000-instance mesh batch stress, LOD hysteresis, 16-layer OpenXR eviction, staging ring wrap, additive material pure black |
| `android/native-neutts/src/test/kotlin/com/bloodaura/neutts/hardening/NeuTtsPipelineHardeningTest.kt` | 13 | Prosody SSML fuzz (150 inputs), huge Markdown/emoji, zero/blank plans, lexicon regex metacharacter terms, core XR terms expansion, spatial queue priority/FIFO/preemption/stale drop/100-utterance storm, phrase cache 500-entry churn/Unicode/oversize rejection, analyzer empty/silence/DC/clipping/NaN/Inf |

### 5.2 C++20 Multi-Header Compile & Execution Audit

**Command**

```bash
node --test tests/cpp-headers-audit.test.mjs
```

- File: `tests/cpp-headers-audit.test.mjs` — 7 runtime cases: 6 generated static-hygiene cases (one per header) + 1 live `g++` compile/execute case. The compile case is skipped only if `g++` is unavailable on `PATH`.
- Audited headers (6): `perf/bxr_instance_culler.hpp` (`bloodxr::perf`), `perf/bxr_mesh_batcher.hpp` (`bloodxr::perf`), `perf/bxr_lod_selector.hpp` (`bloodxr::perf`), `perf/bxr_abi_validator.hpp` (`bloodxr::perf`), `vulkan/xr_multilayer_compositor.hpp` (`bloodxr::xr`), `vulkan/xr_staging_ring.hpp` (`bloodxr::vulkan`).
- Static hygiene checks per header: non-empty; documents C++20; `#pragma once` or include guard (with matching `#endif` comment); namespace open/close; no raw heap allocation (`new`, `malloc`, `calloc`, `realloc`, `free`); no `std::vector` in hot-path surface (the diagnostic helper above `BootConfigValidation` in `bxr_abi_validator.hpp` is exempt; everything from `BootConfigValidation` onward is allocation-free); no `std::string` (uses `std::string_view`).
- Live compile command invoked by the test:

```bash
g++ -std=c++20 -Wall -Wextra -Werror -Wpedantic -O2 \
  -I android/native-bloodxr/src/main/cpp \
  <temp>/cpp_headers_audit.cpp -o <temp>/cpp_headers_audit
```

- The compiled test exercises all 6 headers together (dual-eye frustum culling, mesh batching sort keys/coalescing, LOD hysteresis + thermal scaling, ABI frame sanitization/quarantine, 16-layer compositor eviction/dimming/luminance, triple-buffered staging ring allocation/overflow/reset) and must print exactly `ALL_6_CPP20_HEADERS_PASS`.
- Additional C++20 translation units outside this audit: `android/native-bloodxr/src/main/cpp/abi.h`, `vulkan/xr_frame_pacing.hpp`, `vulkan/xr_swapchain_additive.hpp`, `bloodxr_host_jni.cpp`; NeuTTS JNI in `android/native-neutts/src/main/cpp/` (`neutts_jni.cpp`, `neutts_fallback.cpp`, `fallback_include/neutts.h`). Module CMake flags: native-bloodxr `-Wall -Wextra` (C++20); native-neutts `-Wall -Wextra -Wno-unused-parameter` (C++20). The audit test adds `-Werror -Wpedantic`.

### 5.3 All-9-WASM Benchmark & Soak Stress Gate

**Compiled worlds in `site/xr/` (9):** `aura-beats.wasm`, `aura-cinema.wasm`, `aura-cyberdeck.wasm`, `aura-pulse.wasm`, `aura-solar.wasm`, `aura-tabletop.wasm`, `aura-whiteboard.wasm`, `aura-zen.wasm`, `blood-aura.wasm`.

**Benchmark CLI** — `tools/bench-all-xr.mjs`

```bash
node tools/bench-all-xr.mjs
node tools/bench-all-xr.mjs --json --frames 500
node tools/bench-all-xr.mjs --frames 300
```

- Discovers every `.wasm` in `site/xr/`, boots `bxr_boot` via the vendored Blood XR host, warms up (`WARMUP_FRAMES = 120`), steps `DEFAULT_FRAMES = 500` frames with moving 6DoF head + dual tracked 26-joint hands.
- Per binary gates: zero WASM memory page growth after warmup (`growthPages == 0`), p99 frame time ≤ **50%** of the active refresh budget (`P99_BUDGET_LIMIT_RATIO = 0.5`; 120 Hz budget 8,333.33 µs → 4,166.67 µs p99 limit; 90 Hz budget 11,111.11 µs → 5,555.56 µs p99 limit), mean ≤ budget, non-zero draws/instances, zero errors; measures raw + gzip size; prints a markdown table; `--json` outputs `benchmark: "blood-aura-xr-unified-benchmark"` and `pass` boolean; exit code non-zero on failure or bad args.
- Tests: `tests/bench-all-xr.test.mjs` — 7 cases (discovery/120-frame gates, refresh budget/p99 ≤50%, zero growth, raw/gzip sizes, markdown table, CLI `--json`, CLI human 40-frame).

**Soak stress suite** — `tests/wasm-soak-stress.test.mjs` (3 cases, runner `BloodXrWasmSession` from `site/js/live-wasm-runner.js`)

```bash
node --test tests/bench-all-xr.test.mjs tests/wasm-soak-stress.test.mjs
```

- Constants: `WORLD_COUNT = 9`, `WARMUP_FRAMES = 6`, `INTERLEAVED_FRAMES = 60`, `CHAOS_FRAMES = 60`, `COLD_RELOAD_CYCLES = 3`, `COLD_FRAMES = 20`; suite asserts total elapsed `< 5000 ms`.
- Case 1 — **simultaneous 9-world co-existence:** parallel boot of all 9 worlds, distinct instance/module/linear-memory buffers, 60 interleaved frames rotating world order, zero cross-world interference, valid `bxr.abi` v1 (`abiVersion == 1`, `version == 1`, target Hz), finite transform words (`words 0..2, 4..11`; skips packed color word 3), zero page growth, `zeroMemoryGrowth == true`, per-world time cadence exact.
- Case 2 — **chaos input resilience:** 60 frames × 9 worlds with extreme `dt` (`0`, `0.0001`, `0.1`, `1/120`), mode switches (`ar`, `vr`, `flat`, numeric), out-of-range pointers (`-1..2`), full ±2π yaw, ±1.4 pitch, extreme eye/head positions, blend changes and beat spikes; no WASM traps, all emitted transforms finite, zero memory growth, finite session mean/max frame time.
- Case 3 — **three-cycle cold reload & dispose leak gate:** each world cold-read from disk 3 times; asserts clean boot, ABI/config/version all 1, deterministic mesh/material geometry and vertex/index counts across cycles, 20 frames/cycle with zero growth, idempotent double-`dispose()`.

### 5.4 Static Site & 100/100 Lighthouse Budget Gate

```bash
node tools/verify-site.mjs
node tools/lighthouse-budget.mjs
node tools/lighthouse-budget.mjs --strict
node tools/lighthouse-budget.mjs --json
node tools/lighthouse-budget.mjs --site <dir>
```

**`tools/verify-site.mjs`** — currently **62 checks** (current output: `15 local references · 0 CSS assets · 24 JS imports · 24 commands · 5 modes · 22 voices · 9 languages · 7/7 Blood XR worlds`). Checks:
- required files (`index.html`, `.nojekyll`, `assets/icon.svg`, `assets/aura_commands.json`, 4 stylesheets, `protocol-data.js`, `world.js`, `voice-parser.js`, `renderer.js`, `simulator.js`, `voice-console.js`, `site.js`), brand icon canonical match;
- protocol JSON parses; `site/assets/aura_commands.json` byte-identical to `shared/protocol/aura_commands.json`; schema v1.0.0, 24 unique commands, 5 modes;
- `site/js/protocol-data.js` imports cleanly, modes/commands/categories/themes match protocol, 22 unique voices / 9 languages / 10 locales, 7 Blood XR worlds wired to apps, ≥16 unique apps, voice prompts;
- HTML integrity: unique IDs, required DOM hooks, anchor links, local `href`/`src` references resolve, favicon/brand links, all DOM IDs requested by scripts exist, key spec markers present, JSON-LD `SoftwareApplication` valid;
- Each stylesheet contains rules, local CSS `url()` references and JS imports resolve, each client JS file parses as an ES module, and the service worker parses as a classic script.
- protocol coverage: all 24 commands in protocol-data/world/voice-parser, all 5 modes wired in data/world/HTML buttons, native XR handshake strings (`xr/blood-aura.wasm`, `isSessionSupported('immersive-vr')`, `WebAssembly.validate`, `speechSynthesis`);
- CLI `--quiet` for tests; exit non-zero on any failed check.

**`tools/lighthouse-budget.mjs`** — zero-dependency static Lighthouse-style audit of `site/`; default output on current tree: **Overall 100/100**, all **18 checks** passed (Performance 6/6, Accessibility 8/8, Best Practices 4/4). Categories: Performance weight 0.4, Accessibility 0.35, Best Practices 0.25.
- Performance budgets (`DEFAULT_BUDGETS`): `indexHtmlGzipBytes = 45 * 1024`, `cssFileGzipBytes = 25 * 1024` per file, `jsFileGzipBytes = 45 * 1024` per file, `wasmTotalGzipBytes = 800 * 1024`, `wasmExpectedCount = 9`, `maxRenderBlockingExternalScripts = 0`; uses `node:zlib` gzip measurements (no headless Chrome).
- Accessibility checks: `<html lang="en">`, viewport meta, non-empty `<title>`, meta description, `<main>` landmark, `<img alt>`, accessible SVG names (`role="img"`, `<title>`, or `aria-label`), `@media (prefers-reduced-motion)` present in `site/styles/`.
- Best-practices checks: zero inline `javascript:`/`vbscript:` hrefs, zero hardcoded secrets in text assets (OpenAI/Google/GitHub/AWS/Stripe/Slack/private-key/JWT/generic key-value patterns; placeholders ignored), external `target="_blank"` links require `noopener` or `noreferrer`, `site/.nojekyll` present.
- CLI: `--json` emits full `{ ok, score, grade, categories, checks, warnings, errors, metrics }` (score, categories, checks, warnings, errors, metrics); `--strict` fails on warnings too; `--site <dir>` audits another directory; `-h/--help`; exit codes `0` pass, `1` budget failure (or warnings with `--strict`), `2` invalid args.
- Tests: `tests/lighthouse-budget.test.mjs` — 12 cases (real site 100/100, CLI modes, synthetic fixtures for every failure mode); `tests/site.test.mjs` (51 cases); `tests/web-labs-integration.test.mjs` (5 cases across 18 labs hub + overlays).

### 5.5 Security Audit CLI & Static Audit Gates

```bash
node tools/security-audit-cli.mjs
node tools/security-audit-cli.mjs --json
node tools/security-audit-cli.mjs --strict
node tools/security-audit-cli.mjs --root <dir>
node --test tests/security-audit-cli.test.mjs
node --test tests/security-static-audit.test.mjs
```

**`tools/security-audit-cli.mjs`** — zero-dependency posture audit exporting `runSecurityAudit({ root })` and `formatAuditReport(result)`; current run: **16/16 checks, 100/100, Grade A+**, 404 production files / 36 `site/js` modules / 1,509 repo files scanned, protocol manifest 13,545 bytes (`sha256 527a0a00cc6bd369…`), 9/9 WASM headers + SHA-256 manifest checksums.

| Category | Weight | Checks (IDs) |
| :--- | ---: | :--- |
| Supply Chain & Licensing | 27 | `supply.zero-npm-runtime-deps` (6), `supply.mit-license` (5), `supply.wasm-headers` (8 — all 9 `site/xr/*.wasm` carry `\0asm` v1 header), `supply.wasm-checksums` (8 — SHA-256 matches `site/assets/site-stats.json`) |
| Crypto & Privacy Controls | 35 | `crypto.pkce-auth` (5), `crypto.lan-clipboard-aes-gcm` (5), `crypto.lan-remote-hmac-sha256` (5), `privacy.secret-stripping-backup` (5), `privacy.biometric-vault` (5), `privacy.led-shield` (5), `privacy.pii-redactor` (5) |
| Static Hygiene | 33 | `hygiene.no-hardcoded-secrets` (12 — scans `android/*/src/main`, `site`, `scripts`, `tools`; current 0 hits), `hygiene.no-dynamic-code-exec` (8 — no `eval()` / `new Function()` in `site/js`), `hygiene.no-stray-binaries` (6 — zero `.class`/`.jar` in source tree outside Gradle wrapper), `hygiene.r8-proguard-rules` (7 — all 7 modules ship wired non-empty keep-rule files) |
| Protocol Integrity | 5 | `protocol.byte-identical-manifest` (5 — `shared/protocol/aura_commands.json` byte-identical to `site/assets/aura_commands.json`) |
| **Total** | **100** | **16 checks** |

- Grading: `A+ ≥ 97`, `A ≥ 90`, `B ≥ 80`, `C ≥ 70`, `F < 70`.
- CLI options: `--json` structured output; `--strict` exits non-zero unless `ok` **and** score 100 **and** no checks skipped; `--root <dir>` audits another repo root; `-h/--help`; exit codes `0` pass, `1` failed posture (or skipped checks under `--strict`), `2` bad usage.
- Tests: `tests/security-audit-cli.test.mjs` — 4 cases (live repo 100/A+, CLI `--json`/`--help`/`--strict`, synthetic hardcoded-secret injection drops score/fails, corrupted WASM magic drops score/fails).

**`tests/security-static-audit.test.mjs`** — 6 independent read-only checks:
1. Zero hardcoded secrets across production source trees (`android/*/src/main`, `site`, `scripts`, `tools`, `xr-engine`, `shared`) using OpenAI-style, GitHub PAT, Hugging Face token, AWS access key, private-key-block patterns (patterns composed dynamically in the test).
2. Client JS/HTML contain no `eval(`, `new Function(`, `document.write(`, or `javascript:` hrefs.
3. Zero committed `.class`/`.jar` artifacts outside `gradle/wrapper/`.
4. `package.json` has zero runtime dependencies and `LICENSE` is MIT.
5. `site/assets/aura_commands.json` byte-equals `shared/protocol/aura_commands.json`.
6. `android/app/src/main/AndroidManifest.xml` exists and does not set `android:usesCleartextTraffic="true"`.

### 5.6 GitHub Actions Workflows

| Workflow / file | Trigger | Jobs & exact commands |
| :--- | :--- | :--- |
| **Blood Aura Android XR & Protocol CI** — `.github/workflows/android-ci.yml` | `push` to `main`, `pull_request` to `main`, `workflow_dispatch` | **`protocol-and-site`** (ubuntu-latest): checkout v4 → setup-node v4 (`node-version: "22"`) → `npm run test:ci && node tools/verify-site.mjs`. **`android-xr-build`** (ubuntu-latest): checkout v4 → setup-java v4 (Temurin, `java-version: "21"`) → `android-actions/setup-android@v3` with `packages: "platforms;android-36 build-tools;36.0.0 ndk;28.0.13004108 cmake;3.22.1"` → `gradle/actions/setup-gradle@v4` (`gradle-version: "8.11.1"`) → working-directory `android`, `gradle testDebugUnitTest assembleDebug --no-daemon` → upload-artifact v4 `blood-aura-android-xr-debug-apk` from `android/app/build/outputs/apk/debug/*.apk` |
| **Deploy Blood Aura GitHub Pages** — `.github/workflows/pages.yml` | `push` to `main`, `workflow_dispatch` | Permissions: `contents: read`, `pages: write`, `id-token: write`; concurrency group `pages`, `cancel-in-progress: false`. **`build`**: checkout v4 → setup-node v4 (`node-version: "22"`) → best-effort Blood compiler install (`curl … anomalyco/blood/raw/HEAD/tools/install/install.sh`) → best-effort `node tools/build-xr.mjs` if `blood` is on `PATH` else prebuilt site artifacts → `npm run test:ci && node tools/verify-site.mjs` → `actions/configure-pages@v5` → `actions/upload-pages-artifact@v3` (`path: "site"`). **`deploy`** (`needs: build`, environment `github-pages`, url from `steps.deployment.outputs.page_url`): `actions/deploy-pages@v4` |

**npm scripts relevant to verification (`package.json`):**

| Script | Exact command |
| :--- | :--- |
| `npm test` | `node --test tests/*.test.mjs` (runs all 59 Node test files, including all Wave 11 gates) |
| `npm run test:ci` | `node --test tests/protocol.test.mjs tests/conformance.test.mjs tests/site.test.mjs tests/spatial-audio.test.mjs tests/voice-studio.test.mjs tests/experience-demos.test.mjs tests/gesture-lab.test.mjs tests/architecture-explorer.test.mjs tests/showcase-extras.test.mjs tests/scripts.test.mjs` |
| `npm run test:xr` | `node --test tests/xr-engine.test.mjs tests/aura-pulse.test.mjs tests/aura-cinema.test.mjs` |
| `npm run test:protocol` | `node --test tests/protocol.test.mjs tests/conformance.test.mjs` |
| `npm run test:site` | `node --test tests/site.test.mjs` |
| `npm run test:labs` | `node --test tests/spatial-audio.test.mjs tests/voice-studio.test.mjs tests/experience-demos.test.mjs tests/gesture-lab.test.mjs tests/architecture-explorer.test.mjs tests/showcase-extras.test.mjs tests/scripts.test.mjs` |
| `npm run build:xr` | `node tools/build-xr.mjs && node tools/build-pulse.mjs && node tools/build-cinema.mjs` |
| `npm run build:site` | `npm run build:xr && node tools/verify-site.mjs` |
| `npm run bench` | `node tools/bench-xr.mjs` |
| `npm run doctor` | `node scripts/doctor.mjs` |

**CI scope note:** the two workflows currently run `npm run test:ci && node tools/verify-site.mjs`, where `test:ci` is the 10-file curated list above; the Wave 11 Node gates (`security-audit-cli`, `security-static-audit`, `proguard-rules`, `cpp-headers-audit`, `wasm-soak-stress`, `bench-all-xr`, `lighthouse-budget`, `web-labs-integration`) are all picked up by `npm test` (`tests/*.test.mjs`) and should be run explicitly or added to `test:ci` when promoting a release.

### 5.7 Local Gate Runbook

```bash
# Full Node verification (all 59 test files; includes all Wave 11 security/quality gates)
npm test

# Security posture CLI (16 checks · 100 points · grade A+)
node tools/security-audit-cli.mjs
node tools/security-audit-cli.mjs --strict
node tools/security-audit-cli.mjs --json

# Focused Wave 11 gates
node --test tests/security-static-audit.test.mjs
node --test tests/security-audit-cli.test.mjs
node --test tests/proguard-rules.test.mjs
node --test tests/cpp-headers-audit.test.mjs
node --test tests/bench-all-xr.test.mjs tests/wasm-soak-stress.test.mjs
node --test tests/lighthouse-budget.test.mjs tests/site.test.mjs tests/web-labs-integration.test.mjs

# Static site & performance budget gates
node tools/verify-site.mjs
node tools/lighthouse-budget.mjs --strict
node tools/bench-all-xr.mjs --json --frames 500

# Android XR Kotlin suites + debug APK (CI-equivalent)
cd android && gradle testDebugUnitTest assembleDebug --no-daemon
```

### 5.8 Acceptance Checklist

- [ ] `node tools/security-audit-cli.mjs` reports `100/100 · Grade A+ · PASS · 16/16 checks passed` and all 9 `site/xr/*.wasm` headers + SHA-256 checksums match `site/assets/site-stats.json`.
- [ ] `node --test tests/security-static-audit.test.mjs` (6 cases) and `node --test tests/security-audit-cli.test.mjs` (4 cases) pass; zero secrets, zero dynamic code execution in `site/js`, zero stray `.class`/`.jar`, zero npm runtime deps, MIT license, byte-identical protocol mirror, AndroidManifest has no `usesCleartextTraffic="true"`.
- [ ] `node --test tests/proguard-rules.test.mjs` (8 cases) passes; all 8 `.pro` files exist with valid directives, JNI native methods and kotlinx.serialization preserved, `Log.v`/`Log.d` stripped in app release rules, and all six library modules declare `consumerProguardFiles("consumer-rules.pro")`.
- [ ] `node --test tests/cpp-headers-audit.test.mjs` passes with `g++` on `PATH` and prints `ALL_6_CPP20_HEADERS_PASS` (6 headers, `-std=c++20 -Wall -Wextra -Werror -Wpedantic -O2`).
- [ ] `node tools/bench-all-xr.mjs` passes all 9 WASM binaries: p99 ≤ 50% of refresh budget, mean ≤ budget, zero page growth.
- [ ] `node --test tests/wasm-soak-stress.test.mjs` passes all 3 cases (9-world simultaneous interleaved frames, chaos resilience, 3-cycle cold reload/dispose) with zero traps, finite transforms, zero growth, suite < 5000 ms.
- [ ] `node tools/verify-site.mjs` reports 62 checks passed; `node tools/lighthouse-budget.mjs --strict` reports 100/100 across 18 checks (6 performance / 8 accessibility / 4 best practices, budgets within 45 KB HTML, 25 KB CSS, 45 KB JS, 800 KB total WASM / 9 binaries, 0 render-blocking external scripts).
- [ ] `cd android && gradle testDebugUnitTest assembleDebug --no-daemon` passes all 8 modules (216 test files / 9,707 JUnit 4 cases including 11 hardening/fuzz/stress files / 122 cases) and produces `app/build/outputs/apk/debug/app-debug.apk`.
- [ ] CI workflows (`.github/workflows/android-ci.yml`, `.github/workflows/pages.yml`) are green with `npm run test:ci && node tools/verify-site.mjs`; Pages deployment publishes `site/` to GitHub Pages.
- [ ] Build both APKs, run both unit test variants and check native libraries and web files with `node tools/verify-release.mjs`. Keep the R8 mapping with the release.
