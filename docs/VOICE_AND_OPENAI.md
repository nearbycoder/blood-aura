# Blood Aura — On-Device NeuTTS Mini 1 + OpenAI Subscription OAuth + Full-Duplex Spatial Voice

This guide covers Workstream B of Blood Aura:

- **`:native-neutts`** — real on-device **NeuTTS Mini 1** (`neuphonic/neutts-mini-1`) JNI + C++ engine, Q8_0 model manager, 24 kHz low-latency player, voice catalog & 5–8 s voice cloning.
- **`:feature-openai`** — **OpenAI ChatGPT Subscription OAuth 2.0 PKCE** login (Custom Tabs + loopback callback + encrypted Keystore storage) and a streaming **Responses API** spatial tool-calling client for all 24 Blood Aura commands.
- **`:feature-voice`** — full-duplex **voice → OpenAI → NeuTTS → Bose spatial audio** orchestrator with instant barge-in, sentence streaming, word-timed spatial subtitles, and additive-optics Compose HUD (orb, subtitles, login card, Voice Studio).

---

## 1. Architecture

```
Aura 4-mic array / Android SpeechRecognizer  (or LocalSttBridge)
        │  VAD + RMS + barge-in
        ▼
VoiceToVoiceOrchestrator  ── implements AuraVoiceBridge + AuraVoiceCloning
        │   live AuraWorkspaceState summary
        ▼
OpenAiSpatialClient  ── SSE stream from chatgpt.com/backend-api/codex/responses
        │                 (or api.openai.com/v1/responses with API key)
        │  response.output_text.delta ──► SentenceStreamChunker ──► NeuTtsEngine
        │  function_call ──► AuraCommandBusToolExecutor ──► AuraCommandBus (24 commands)
        │  function_call_output ──► next model round (parallel tool calls)
        ▼
NeuTtsEngine (JNI) ──► libneutts.so (real) or fallback synth
        │  24 kHz mono float PCM chunks + word timings
        ├──► NeuTtsAudioPlayer ──► AudioTrack LOW_LATENCY / USAGE_ASSISTANT (Bose open-ear)
        └──► VoiceTelemetry (assistantCaption, activeWordIndex, ttfaMs, waveformRms…)
        ▼
VoiceOverlayUi (Compose, additive optics): orb · word-highlighted subtitles · account card · Voice Studio
```

### Shared contract names (defined in `:core-xr`)

| Contract | Package |
| :--- | :--- |
| `AuraCommandBus` (`suspend fun dispatch(command: AuraCommand): AuraCommandResult`, `val state: StateFlow<AuraWorkspaceState>`) | `com.bloodaura.core.protocol` |
| `AuraCommand`, `AuraCommandResult`, `AuraProtocolCodec`, `AuraWorkspaceState` | `com.bloodaura.core.protocol` |
| `AuraVoiceBridge`, `AuraVoiceCloning` | `com.bloodaura.core.voice` |
| `VoiceState`, `WordTiming`, `VoiceTelemetry` | `com.bloodaura.core.voice` |
| `AuraModuleSlots` (`voiceBridgeFactory`, `oauthCallbackHandler`, `voicePersonaNotifier`) | `com.bloodaura.core.xr` |

`VoiceToVoiceOrchestrator` implements both `AuraVoiceBridge` and `AuraVoiceCloning`. Tool calls are converted to `AuraCommand` via `AuraProtocolCodec.decodeFromElement` and dispatched through `AuraCommandBus.dispatch`.

---

## 2. Android manifest / runtime permissions

The host app must declare:

```xml
<uses-permission android:name="android.permission.INTERNET" />
<uses-permission android:name="android.permission.RECORD_AUDIO" />
```

Request `RECORD_AUDIO` at runtime before `startListening()`, `startVoiceClone()` or dictation. If a local STT bridge is not supplied, the app should ensure an Android `SpeechRecognizer` service is installed (Google app / Android XR speech service).

Optional custom-scheme OAuth callback deep link (in addition to the built-in loopback server on `127.0.0.1:1455`):

```xml
<activity android:name=".AuthCallbackActivity" android:exported="true">
    <intent-filter>
        <action android:name="android.intent.action.VIEW" />
        <category android:name="android.intent.category.DEFAULT" />
        <category android:name="android.intent.category.BROWSABLE" />
        <data android:scheme="bloodaura" android:host="auth" android:path="/callback" />
    </intent-filter>
</activity>
```

In `AuthCallbackActivity.onCreate`, forward the URI to the shared slot (or directly to the orchestrator):

```kotlin
AuraModuleSlots.oauthCallbackHandler?.invoke(intent.dataString ?: "")
// or: orchestrator.onOAuthCallback(intent.dataString ?: "")
```

`VoiceToVoiceOrchestrator.bindToModuleSlots()` registers the factory, OAuth callback handler and voice-persona notifier automatically.

### Recommended runtime wiring

```kotlin
val orchestrator = VoiceToVoiceOrchestrator.create(
    context = applicationContext,
    commandBus = auraCommandDispatcher, // implements AuraCommandBus
)
orchestrator.bindToModuleSlots()
AuraModuleSlots.voiceBridgeFactory = { _ -> orchestrator } // or let bindToModuleSlots() do it
```

Compose HUD:

```kotlin
AuraVoiceAndOpenAiPanel(orchestrator = orchestrator)
// or compose the pieces individually:
// AuraVoiceOrb / SpatialSubtitleBar / OpenAiAccountCard / NeuTtsVoiceStudioPanel
```

---

## 3. NeuTTS Mini 1 on-device setup

### 3.1 What Happens Out of the Box (clean CI / fresh checkout)

The real NeuTTS Mini 1 native runtime (`libneutts.so` + `neutts-data` + model weights) is **not committed** because the model is under the **NeuTTS Open License 1.1** and gated on Hugging Face.

`android/native-neutts/src/main/cpp/CMakeLists.txt` runs:

```cmake
find_package(neutts CONFIG QUIET)
```

- **If `android/native-neutts/libs/neutts.aar` is present**, Prefab exposes `neutts::neutts`; `neutts_jni.cpp` links the real `libneutts.so` (`-DNEUTTS_HAS_NATIVE=1`) and calls the exact `runtime/include/neutts.h` C API:
  - `NEUTTS_SAMPLE_RATE` (24 000 Hz mono float PCM)
  - `neutts_options_default()`, `neutts_model_open(backbone, decoder, &options, &model)`, `neutts_model_close`
  - `neutts_voice_open(model, voicePath, transcript, language, &voice)`, `neutts_voice_close`
  - `neutts_synthesize_stream_words(model, voice, text, language, seed, on_audio, on_word, user, &audio)` — streams PCM chunks and `(index, word, start_s, end_s)` timings; returning `0` from `on_audio` (or `nativeRequestCancel`) stops instantly for barge-in
  - `neutts_voice_create(model, encoder, samples, n_samples, sample_rate, transcript, language, outPath)`
  - `neutts_supports_language`, `neutts_model_compute`, `neutts_version`, `neutts_last_error`
- **If the AAR is absent**, CMake compiles `fallback_include/neutts.h` + `neutts_fallback.cpp` (`-DNEUTTS_HAS_NATIVE=0`): a deterministic 24 kHz formant fallback synthesizer with identical streaming + word-timing callbacks. This keeps Gradle builds green and lets the whole voice/OpenAI pipeline be developed and tested without gated binaries. It is **not** the neural voice.

`NeuTtsNativeBridge.isNativeEngineAvailable` reports which path is active; `NeuTtsEngineState.Ready.usingFallback` and the Voice Studio panel surface it.

### 3.2 Option A — Build and drop the real `neutts.aar` (recommended for neural voice)

1. Accept the model license at <https://huggingface.co/neuphonic/neutts-mini-1> and create a Hugging Face **read** token at <https://huggingface.co/settings/tokens>.
2. Build the Android runtime from source (requires NDK r28+, CMake 3.22+, JDK, `zip`, `unzip`, `python3`, `curl`, `make`, `clang`):

   ```sh
   git clone --recurse-submodules https://github.com/neuphonic/neutts.git
   cd neutts/runtime
   export ANDROID_NDK=/path/to/android-ndk-r28
   export ANDROID_HOME=/path/to/android-sdk
   scripts/build_android.sh            # produces dist/android/neutts.aar (~arm64-v8a prefab package)
   ```

3. Copy the AAR into the module:

   ```sh
   cp dist/android/neutts.aar  <repo>/android/native-neutts/libs/neutts.aar
   ```

   `android/native-neutts/build.gradle.kts` automatically adds `libs/neutts.aar` only when it exists, so clean checkouts still build.

4. `neutts-data` ships inside `neutts.aar` as an asset. On startup `NeuTtsModelManager.ensureBundledAssets()` copies it from APK assets to `filesDir/neutts/neutts-data` (the native library reads files, not assets).

### 3.3 Option B — Download the gated Q8_0 weights on-device (Voice Studio)

`NeuTtsModelManager.downloadModel(hfToken, options)` downloads into `filesDir/neutts/` with live `StateFlow` progress (`state` + `progress`) and verification. **No Hugging Face token is ever hardcoded, persisted, or sent to any host other than `huggingface.co`.**

| File | Source | Required | Notes |
| :--- | :--- | :--- | :--- |
| `neutts-backbone-q8_0.gguf` | HF gated (`resolve/main`) | yes | ~54 MB, GGUF magic verified |
| `neutts-decoder-q8_0.gguf` | HF gated | yes | ~24 MB, GGUF magic verified |
| `neutts-voice-encoder-q8_0.gguf` | HF gated | optional | ~49 MB, needed only to clone voices |
| `japanese/*` (`char.bin`, `matrix.bin`, `sys.dic`, `unk.dic`, `*.def`, `COPYING`) | HF gated `japanese/` | optional | Required when speaking `ja` |
| `voices/<id>.mtv` × 22 | Public GitHub raw (`neuphonic/neutts/main/neutts/voices`) | optional | No token; can also be bundled in `assets/neutts/` |

Verification:
- If the repo's `SHA256SUMS` is reachable with the user token, every file is hashed and compared (SHA-256). Mismatched files are rejected.
- Structural checks always run: GGUF magic (`GGUF`) for model/encoder files, minimum size for `.mtv` and dictionary files.
- Re-running skips already valid files unless `overwriteExisting = true`.
- HTTP 401/403 produces a clear message telling the user to accept the license on the model page and use a read token.

In the UI open **Voice Studio → Download Q8_0 model**, paste a Hugging Face read token once, and tap download. `onDownloadVoices` fetches the 22 stock `.mtv` voices from GitHub without a token.

Programmatic usage:

```kotlin
val result = orchestrator.downloadNeuTtsModel(
    hfToken = userSuppliedToken, // never stored
    options = NeuTtsDownloadOptions(includeVoiceEncoder = true, includeJapaneseDictionary = true),
)
```

### 3.4 Storage layout

```
filesDir/neutts/
├── neutts-data/                          # copied from APK assets (neutts.aar or app assets)
├── neutts-backbone-q8_0.gguf
├── neutts-decoder-q8_0.gguf
├── neutts-voice-encoder-q8_0.gguf
├── voices/<id>.mtv                       # 22 built-in voices
├── japanese/                             # Japanese text normalisation dictionary
└── cloned_voices/<id>.mtv + <id>.meta.json
```

### 3.5 22 built-in voices across 9 languages

| Language | Voices |
| :--- | :--- |
| English (`en`, plus `en-GB` number/date reading) | `amelia` (F), `oscar` (M) |
| German (`de`) | `jonas` (M), `lena` (F), `felix` (M) |
| Spanish (`es`) | `lucia` (F), `carmen` (F), `diego` (M) |
| French (`fr`) | `camille` (F), `chloe` (F), `louis` (M) |
| Italian (`it`) | `giulia` (F), `marco` (M) |
| Japanese (`ja`, needs dictionary) | `haruka` (F), `kenji` (M) |
| Korean (`ko`) | `minji` (F), `junho` (M) |
| Portuguese (`pt`) | `rafael` (M), `beatriz` (F) |
| Chinese (`zh`) | `wei` (M), `mei` (F), `hao` (M) |

`NeuTtsCatalog` holds the exact reference transcripts required by `neutts_voice_open` for each `.mtv`, language defaults, and cloned-voice metadata helpers. Voices can also be bundled by placing `<id>.mtv` in `app/src/main/assets/neutts/` or `app/src/main/assets/neutts/voices/`; `ensureBundledAssets()` copies them on startup.

### 3.6 5–8 second on-device voice cloning

- UI: **Voice Studio → Clone your voice**. The user reads the displayed prompt sentence (`OrchestratorConfig.cloneTranscript`, default *“Blood Aura on XREAL Aura, this is my voice.”*) for ~6.5 s from Aura's 4-mic array.
- API: `orchestrator.startVoiceClone(voiceName, language)` (implements `AuraVoiceCloning`, triggered by the `start_voice_clone` spatial command via the command dispatcher) or `startVoiceClone(name, language, transcript)`.
- Pipeline: `AuraVoiceCapture.recordSample()` (16 kHz mono float, 6.5 s) → `NeuTtsEngine.cloneVoice()` → `neutts_voice_create()` writes `cloned_voices/cloned_<slug>.mtv` + `.meta.json` → immediately becomes the active voice.
- Requires `neutts-voice-encoder-q8_0.gguf`. Only clone voices you have permission to use.

### 3.7 Latency, streaming and barge-in

- `NeuTtsEngine.speak(request)` returns a `Flow<NeuTtsEvent>`: `AudioChunk` (24 kHz float PCM, 20 ms chunks), `Word` (`NeuTtsWordTiming`), `Completed` (TTFA, audio duration, RTF) and `Failed`.
- Audio never waits for a full sentence: `SentenceStreamChunker` emits the first clause at the first comma/clause break (`minFirstClauseChars = 4`) or sentence boundary, enabling ~47 ms time-to-first-audio on Snapdragon Reality Elite once the first clause reaches `neutts_synthesize_stream_words`.
- `NeuTtsAudioPlayer` uses `AudioTrack` with `USAGE_ASSISTANT`, `CONTENT_TYPE_SPEECH`, `PERFORMANCE_MODE_LOW_LATENCY`, mono float 24 kHz, and a ~40–50 ms buffer. `stopAndFlush()` pauses + flushes in <10 ms and records `lastFlushLatencyMicros`.
- `NeuTtsEngine.stopAndFlush()` invalidates the current generation, calls the native cancel flag (so `on_audio` returns `0` on the next chunk) and flushes the player.
- Barge-in while the assistant speaks:
  - **Local STT mode** (`LocalSttBridge` provided + available): `AuraVoiceCapture` streams 4-mic VAD frames continuously; frames above the barge-in threshold for 2 consecutive 20 ms frames call `bargeIn()` and seed the new utterance without dropping audio.
  - **System SpeechRecognizer mode**: the recognizer is cancelled during TTS and `AuraVoiceCapture` runs a lightweight high-threshold barge-in monitor; on trigger it cancels the OpenAI request + TTS, flushes audio, and immediately restarts listening.
- `bargeIn()` also calls `OpenAiSpatialClient.cancelCurrentRequest()` (cancels the OkHttp call) and cancels the active turn/multi-tool job.

---

## 4. OpenAI Subscription OAuth 2.0 PKCE login

### 4.1 Endpoints and configuration (`OpenAiAuthConfig`)

| Setting | Value |
| :--- | :--- |
| Issuer | `https://auth.openai.com` |
| Authorize | `https://auth.openai.com/oauth/authorize` |
| Token | `https://auth.openai.com/oauth/token` |
| Public PKCE client ID | `app_EMoamEEZ73f0CkXaXp7hrann` |
| Scopes | `openid profile email offline_access` |
| Loopback redirect | `http://127.0.0.1:1455/auth/callback` |
| Custom scheme redirect | `bloodaura://auth/callback` |
| Subscription Responses endpoint | `https://chatgpt.com/backend-api/codex/responses` |
| Standard API Responses endpoint | `https://api.openai.com/v1/responses` |
| Default models | `gpt-5.1-codex` (subscription) · `gpt-4o-mini` (API key) |

### 4.2 Flow

1. `OpenAiSubscriptionAuth.login(launchBrowser)` generates a 64-byte random `code_verifier` (86-char base64url), S256 `code_challenge`, and 32-byte CSRF `state` (`PkceHelper`).
2. Opens the authorize URL in an AndroidX Browser **Custom Tab** (`OpenAiSubscriptionAuth.openInCustomTab`).
3. For loopback redirects, a temporary `ServerSocket` is bound to `127.0.0.1:1455` **before** the browser launches; it accepts one GET `/auth/callback`, validates `state` in constant time, renders a dark Blood Aura success/error page, and closes.
   For `bloodaura://auth/callback`, `onOAuthCallback(uri)` / `completeWithRedirectUri(uri)` resolves the pending login.
4. Exchanges `code` + `code_verifier` at `/oauth/token` (`grant_type=authorization_code`, `client_id`, `redirect_uri`).
5. Extracts `chatgpt_account_id`, `chatgpt_plan_type`, `email`, `chatgpt_user_id` from the `https://api.openai.com/auth` claims of the `id_token` (falling back to `access_token`).
6. Stores the session in **`EncryptedSharedPreferences`** backed by Android Keystore (AES-256-GCM values / AES-256-SIV keys): `access_token`, `refresh_token`, `id_token`, `account_id`, `expires_at`, `mode` (`subscription_oauth` / `api_key`), `api_key`, `email`, `plan_type`.
7. `ensureValidSession()` automatically refreshes with `grant_type=refresh_token` when within 60 s of expiry (or forces refresh on HTTP 401 and retries the request once). `signOut()` cancels any pending login, clears encrypted storage and listening state.

### 4.3 Subscription Responses request headers

`OpenAiSpatialClient` sends:

```
Authorization: Bearer <access_token>
chatgpt-account-id: <chatgpt_account_id>
OpenAI-Beta: responses=experimental
originator: codex_cli_rs
session_id: <per-request uuid>
Accept: text/event-stream
Content-Type: application/json
User-Agent: blood-aura/0.1.0 (Android XR; NeuTTS Mini 1)
```

Body is stateless (`store: false`, `stream: true`, `parallel_tool_calls: true`, `tool_choice: "auto"`, `instructions`, `input`, `tools`).

### 4.4 Bring-your-own API key fallback

In the login card choose **Use an API key instead**, or call `orchestrator.signInWithApiKey("sk-…")`. The same `OpenAiSpatialClient` then targets `https://api.openai.com/v1/responses` with `Authorization: Bearer <api_key>` and no ChatGPT-only headers. Optional `OpenAiAuthSession.apiBaseUrlOverride` redirects the API-key endpoint for proxies/tests.

### 4.5 Tool calling loop

- `AuraToolDefinitions.definitions` embeds all 24 commands from `shared/protocol/aura_commands.json` verbatim (verified by unit test) and emits Responses API function tools.
- `systemPrompt(workspaceSummary, language)` injects the compact live `AuraWorkspaceState` summary produced by `WorkspaceSummaryFormatter` (mode, hardware, audio, media, theme, XR scene, voice, gaming, input, windows with ids/poses, snapshots).
- `OpenAiSpatialClient.streamConversation()` streams `response.output_text.delta` immediately and ignores reasoning summaries so only user-facing text reaches TTS.
- `function_call` items are collected, executed in parallel through `AuraCommandBusToolExecutor` → `AuraCommandBus.dispatch(AuraCommand)`, and returned as `function_call_output` items for the next round (up to `OpenAiSpatialConfig.maxToolRounds`, default 4).
- `response.function_call_arguments.delta`/`.done`, `response.output_item.added`/`.done`, `response.completed`, `response.failed` and error frames are handled in `ResponsesStreamAccumulator`.
- `set_voice_persona` tool calls also switch the local NeuTTS engine voice immediately so the next sentence uses the new voice/language/rate.

---

## 5. HUD UI (`VoiceOverlayUi.kt`)

Designed for XREAL Aura additive optics (`#000000` = transparent; luminous gradient rims, no shadows, no opaque cards):

- **`AuraVoiceOrb`** — floating crimson/cyan orb with radial additive halo, rotating rings while listening/thinking/speaking, mic glyph, reactive to `VoiceTelemetry.waveformRms` and `VoiceState`.
- **`SpatialSubtitleBar`** — live word-highlighted assistant caption (`highlightCaption` uses NeuTTS word timings surfaced as `activeWordIndex`) + cyan user partial transcript.
- **`OpenAiAccountCard`** — one-tap Custom Tab sign-in, signing-in/cancel state, plan/email/account status, sign-out, and API-key fallback toggle.
- **`NeuTtsVoiceStudioPanel`** — model download manager (HF token field — never persisted, progress bar, SHA/GGUF status), 22 stock voices across 9 languages with language filter, cloned voices with remove, and 5–8 s clone recorder with prompt sentence.
- **`AuraVoiceAndOpenAiPanel(orchestrator)`** — wires all of the above to live flows via `collectAsStateWithLifecycle()`.

---

## 6. Tests

```sh
cd android
./gradlew :feature-openai:testDebugUnitTest   # PKCE S256, JWT account ID, SSE parsing, sentence chunker-adjacent parsing, tool schema
./gradlew :feature-voice:testDebugUnitTest    # SentenceStreamChunker, barge-in, end-to-end voice→tool→NeuTTS pipeline
./gradlew :native-neutts:testDebugUnitTest
```

Covered by unit tests:

- `PkceHelperTest` — RFC 7636 S256 vector, 64-byte base64url verifier, CSRF state, authorize URL/endpoints.
- `JwtUtilsTest` — `chatgpt_account_id` / plan / email extraction from id_token and access_token, organization fallback, malformed tokens.
- `OpenAiTokenParsingTest` — token exchange JSON, OAuth error messages, query parsing, session expiry/plan labels.
- `OpenAiSseTest` — incremental SSE chunk framing, multi-line/CRLF frames, text deltas, reasoning filtering, parallel function-call argument accumulation.
- `AuraToolDefinitionsTest` — all 24 tools exactly match `shared/protocol/aura_commands.json`, Responses API request body shape.
- `SentenceStreamChunkerTest` — first-clause comma emission, sentence streaming, CJK, decimals, max-length chunking, flush.
- `BargeInFlowTest` — barge-in flushes TTS (`<10 ms` path), cancels OpenAI stream, clears captions and resumes `LISTENING`.
- `VoicePipelineEndToEndTest` — real `OpenAiSpatialClient` against a local MockWebServer SSE stream → tool call executed through `InMemoryAuraCommandBus` → chunked NeuTTS events → telemetry/history; 401 error surfacing; voice persona switch.

---

## 7. Troubleshooting

| Symptom | Fix |
| :--- | :--- |
| Voice Studio shows “Fallback synth” | `libs/neutts.aar` is missing. Build it with `runtime/scripts/build_android.sh` and copy to `android/native-neutts/libs/neutts.aar`. |
| Download says 401/403 from Hugging Face | Accept the license at <https://huggingface.co/neuphonic/neutts-mini-1> and use a read token with gated-repo access. |
| “Voice 'amelia.mtv' is not installed” | Tap **Download 22 voices** (public GitHub, no token) or bundle `.mtv` files in assets. |
| OpenAI 401 after sign-in | Session expired/revoked; sign in again. `ensureValidSession` retries once after refresh. |
| OpenAI 403 on subscription endpoint | The ChatGPT account/plan lacks Codex/Responses access; switch to the API-key mode. |
| Loopback login times out | Port 1455 is busy or another login is pending. `cancelLogin()` / tap Cancel, close other Codex/Bloom sessions using 1455, retry. |
| No speech recognition | Install/enable an Android `SpeechRecognizer` service or supply a `LocalSttBridge` implementation. |
| Barge-in triggers from TTS | Lower `VoiceCaptureConfig.bargeInThresholdRms` sensitivity (raise the threshold) or keep `enableEchoCancellation = true`. |
