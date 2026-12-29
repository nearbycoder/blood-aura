# Voice control, account access and speech playback

Open **Settings → Voice and account**. The voice orb in the dock starts listening. The **Workspace shortcuts** field runs a single local command without microphone access, even while you are signed in.

| Try | Expected result |
| --- | --- |
| `Open Solar`, `Open Aura Synth` | Opens the bundled world in a window or brings the existing one forward. |
| `Switch to Command Center`, `Focus mode` | Applies the requested workspace preset. |
| `Open space Night Studio` | Restores a layout saved as **Night Studio** under **Settings → Your space**, replacing the current layout. Use the full name. |
| `Recenter` | Repositions the workspace around the current view. |
| `Open Solar then take a photo` | The local parser rejects the entire request. Nothing opens or records. |

The local path accepts a named bundled world, a saved space, a mode change or recentering. It never sends the prompt to OpenAI or retains it in conversation history. Speech recognition is a separate step. Android’s installed speech recognizer may use the network. Use the keyboard if the device has no speech service or microphone permission.

Choose **Sign in with ChatGPT** to start the browser flow, or connect an API key. OpenAI access depends on the account and provider. Use the voice orb for connected conversation and the [24 Blood Aura commands](../shared/protocol/aura_commands.json). Connected requests can include recent conversation and a summary of the current workspace. The local **Run** button always uses the limited command set above.

## 1. Architecture

```text
Android SpeechRecognizer or LocalSttBridge
            ↓
VoiceToVoiceOrchestrator
    ├─ Signed out → exact local shortcut → AuraCommandBus.dispatchLocal
    └─ Connected  → OpenAiSpatialClient → AuraCommandBus (24 commands)
            ↓
Reply and captions → SentenceStreamChunker
    ├─ Native model + selected voice ready → NeuTtsEngine → 24 kHz mono PCM → AudioTrack
    └─ Otherwise → AndroidDeviceSpeech → installed offline Android voice
```

Interrupting a turn cancels the request and flushes speech. Leaving the app also releases the recognizer and Android speech service. Signing out clears conversational history, captions and word timings. A late login or refresh cannot replace a newer account. Simultaneous requests waiting for the same expiring session can share a refresh.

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

## 2. Android manifest and runtime permissions

The [app manifest](../android/app/src/main/AndroidManifest.xml) declares `INTERNET` and `RECORD_AUDIO`. The `queries` block includes `android.speech.RecognitionService` and `android.intent.action.TTS_SERVICE` so Android can find compatible speech services. The microphone prompt appears when starting a recording action. Denying access leaves the keyboard, workspace and voice preview available.

The normal callback uses `127.0.0.1:1455`. The manifest also forwards the optional `bloodaura://auth/callback` redirect to `MainActivity`. `BloodAuraRuntime.handleDeepLink` passes it to the running voice bridge.

### Recommended runtime wiring

```kotlin
val orchestrator = VoiceToVoiceOrchestrator.create(
    context = applicationContext,
    commandBus = auraCommandDispatcher, // implements AuraCommandBus
)
orchestrator.bindToModuleSlots()
AuraModuleSlots.voiceBridgeFactory = { _ -> orchestrator } // or let bindToModuleSlots() do it
```

Settings page (the shell shows it under **Settings → Voice and account**):

```kotlin
VoiceSettingsPanel(
    orchestrator = orchestrator,
    onSelectVoice = { voiceId, language -> /* dispatch SetVoicePersonaCommand */ },
    howItTalks = { /* speed and caption controls */ },
)
```

---

## 3. NeuTTS Mini 1 on-device setup

### 3.1 Speech on a fresh install

Open **Settings → Voice and account → Device voice** and tap **Play sample**. This uses an offline Android voice for the selected language. If Android has no matching voice installed, replies remain available as captions. You can use Android speech before installing a neural model, during setup and after cancelling a download.

**Natural voice** appears when the app loads the optional NeuTTS runtime. The app switches to the selected NeuTTS voice on a new reply once the model, voice and any required dictionary are ready. It streams 24 kHz mono speech into `AudioTrack`. The voice picker lists installed voices. Recording also needs the voice encoder.

### 3.2 Build with the optional Android library

The standard APK contains no model weights or Neuphonic runtime. Native tests have a deterministic PCM implementation. The app itself uses Android speech in that build.

To build the library, set `ANDROID_HOME` to the SDK and install NDK r28 or newer, CMake, Ninja, a JDK, Python 3, Git, Make, Clang, curl, zip and unzip. From the Blood Aura checkout, use the [runtime revision tested with the app](https://github.com/neuphonic/neutts/tree/508ae30ef672c0c523365d1671fbbd29851ada4d). These commands disable the runtime's usage reporting.

```sh
neutts_src="$(mktemp -d)"
git clone https://github.com/neuphonic/neutts.git "$neutts_src"
git -C "$neutts_src" checkout --detach 508ae30ef672c0c523365d1671fbbd29851ada4d
git -C "$neutts_src" submodule update --init --recursive
export ANDROID_NDK="${ANDROID_NDK:-${ANDROID_NDK_HOME:-$ANDROID_HOME/ndk/28.0.13004108}}"
(cd "$neutts_src/runtime" && NEUTTS_TELEMETRY_DEFAULT=-1 NEUTTS_TELEMETRY_URL="" scripts/build_android.sh --abi arm64-v8a,x86_64)
mkdir -p android/native-neutts/libs
cp "$neutts_src/runtime/dist/android/neutts.aar" android/native-neutts/libs/neutts.aar
```

Rebuild the app after adding or removing the archive. Gradle uses a local Ivy repository scoped to the NeuTTS module. CMake requires the `neutts::neutts` Prefab target when the archive is present. An ARM64-only archive also works. Debug builds on x86-64 use Android speech unless the archive includes that ABI. Release builds target ARM64.

The library supplies `neutts-data` and license notices as APK assets. The installer copies front-end data to `filesDir/neutts/neutts-data` for native file access. `node tools/verify-release.mjs` checks both APKs for the matching ABIs, runtime, support files and notices. Keep the local archive and downloaded files out of Git.

### 3.3 Install the model weights for a native build

1. Review the [model license](https://huggingface.co/neuphonic/neutts-mini-1) and obtain a [Hugging Face read token](https://huggingface.co/settings/tokens) with access to the gated model.
2. Open **Settings → Voice and account → Natural voice**. The base download includes two model files and 22 public voices. Choose **Voice cloning** for recording or **Japanese dictionary** for Japanese. Japanese is preselected when it is the active language. You can add either later.
3. Enter the token and tap **Download**. The field clears on submission. **Cancel download** stops the current request. Completed files remain on the device for the next attempt.

| Selected files | Estimated download on a fresh install |
| --- | ---: |
| Playback | 81 MB |
| Playback and voice cloning | 130 MB |
| Playback and Japanese | 189 MB |
| All files | 238 MB |

These estimates use decimal MB and exclude the APK. A partial install can require fewer bytes.

`NeuTtsModelManager.downloadModel(hfToken, options)` downloads into `filesDir/neutts/` with live `StateFlow` progress (`state` + `progress`) and verification. **No Hugging Face token is ever hardcoded, persisted, or sent to any host other than `huggingface.co`.**

| File | Source | Required | Notes |
| :--- | :--- | :--- | :--- |
| `neutts-backbone-q8_0.gguf` | HF gated (`resolve/main`) | yes | ~54 MB, GGUF magic verified |
| `neutts-decoder-q8_0.gguf` | HF gated | yes | ~24 MB, GGUF magic verified |
| `neutts-voice-encoder-q8_0.gguf` | HF gated | optional | ~49 MB, needed only to clone voices |
| `japanese/*` (`char.bin`, `matrix.bin`, `sys.dic`, `unk.dic`, `*.def`, `COPYING`) | HF gated `japanese/` | optional | Required when speaking `ja` |
| `voices/<id>.mtv` × 22 | [Pinned public catalog](https://github.com/neuphonic/neutts/tree/508ae30ef672c0c523365d1671fbbd29851ada4d/neutts/voices) | Selected voice | No token required. You can also bundle voices in `assets/neutts/` |

### Download verification

- When the repository provides a `SHA256SUMS` entry, the installer calculates the corresponding checksum as it writes the file. It rejects mismatches before replacing an existing file.
- The installer checks the GGUF header for models and the encoder, the MTV1 header, frame dimensions and payload length for voices, and nonempty dictionary files. It rejects downloads that end before the advertised length.
- Cancelling closes the HTTP request and removes the partial file. The installer replaces each file atomically, so completed files remain available for a retry.
- Re-running skips already valid files unless `overwriteExisting = true`.
- HTTP 401/403 produces a clear message telling the user to accept the license on the model page and use a read token.

Once the model is on the device, use **Download N voices** to repair missing public files without a token. Existing playable voices remain available after a failed add-on install. For a desktop setup, the following commands show the available options.

```sh
# Only public voices, no token or model requests
node scripts/setup-neutts.mjs --voices-only
node scripts/setup-neutts.mjs --voices-only --voice amelia

# Preview a playback-only model install before providing HF_TOKEN to the real run
node scripts/setup-neutts.mjs --voices --no-encoder --no-japanese --dry-run
```

The app requests playback-only files with these options.

```kotlin
val result = orchestrator.downloadNeuTtsModel(
    hfToken = userSuppliedToken,
    options = NeuTtsDownloadOptions(includeVoiceEncoder = false, includeJapaneseDictionary = false),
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

- Open **Settings → Voice and account → Use your own voice**. The user reads the displayed prompt sentence (`OrchestratorConfig.cloneTranscript`, default *“Blood Aura on XREAL Aura, this is my voice.”*) for ~6.5 s from Aura's 4-mic array.
- API: `orchestrator.startVoiceClone(voiceName, language)` (implements `AuraVoiceCloning`, triggered by the `start_voice_clone` spatial command via the command dispatcher) or `startVoiceClone(name, language, transcript)`.
- Pipeline: `AuraVoiceCapture.recordSample()` (16 kHz mono float, 6.5 s) → `NeuTtsEngine.cloneVoice()` → `neutts_voice_create()` writes `cloned_voices/cloned_<slug>.mtv` + `.meta.json` → immediately becomes the active voice.
- Requires `neutts-voice-encoder-q8_0.gguf`. Only clone voices you have permission to use.

### 3.7 Latency, streaming and barge-in

- `NeuTtsEngine.speak(request)` returns a `Flow<NeuTtsEvent>`: `AudioChunk` (24 kHz float PCM, 20 ms chunks), `Word` (`NeuTtsWordTiming`), `Completed` (TTFA, audio duration, RTF) and `Failed`.
- To reduce the wait before speech starts, `SentenceStreamChunker` emits the first clause at the first comma/clause break (`minFirstClauseChars = 4`) or sentence boundary, enabling ~47 ms time-to-first-audio on Snapdragon Reality Elite once the first clause reaches `neutts_synthesize_stream_words`.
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
User-Agent: blood-aura/1.1.0 (Android XR)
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

## 5. Voice UI

- **Workspace shortcuts** accepts typed commands. Press **Run** or the keyboard action to submit. A successful command closes the keyboard and shows a short confirmation.
- **How it talks** controls speed and captions. With speech unavailable, leave captions enabled to see replies.
- **Device voice** appears when the selected NeuTTS voice is unavailable. Choose the language, then tap **Play sample**. The app uses only matching offline voices with their data already installed. If a sample fails, install an offline voice in Android settings or choose another language. **Stop sample** interrupts playback. The microphone stays off.
- **Natural voice** manages downloads. **Voice** lists installed voices. **Use your own voice** needs the encoder and microphone permission.

## 6. Tests

`LocalWorkspaceCommandTest` exercises all 12 worlds and five modes while signed out. `AccountTransitionTest` uses a local callback and simulated token endpoint for refresh, cancellation and account changes. `AndroidDeviceSpeechTest` exercises voice selection and playback. `BargeInFlowTest` covers interruption during the first callback. These checks use fixtures and do not require a live subscription or model weights.

```sh
cd android
gradle :feature-openai:testDebugUnitTest   # PKCE S256, JWT account ID, SSE parsing, sentence chunker-adjacent parsing, tool schema
gradle :feature-voice:testDebugUnitTest    # SentenceStreamChunker, barge-in, end-to-end voice→tool→NeuTTS pipeline
gradle :native-neutts:testDebugUnitTest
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
| Settings shows **Device voice** | If **Natural voice** is present, install or repair the selected language files. Otherwise build the app with the compatible Prefab archive. |
| Download says 401/403 from Hugging Face | Accept the license at <https://huggingface.co/neuphonic/neutts-mini-1> and use a read token with gated-repo access. |
| “Voice 'amelia.mtv' is not installed” | In **Natural voice**, download the missing public voices or bundle the matching `.mtv` files in assets. |
| OpenAI 401 after sign-in | Session expired/revoked; sign in again. `ensureValidSession` retries once after refresh. |
| OpenAI 403 on subscription endpoint | The ChatGPT account/plan lacks Codex/Responses access; switch to the API-key mode. |
| Loopback login times out | Port 1455 is busy or another login is pending. `cancelLogin()` / tap Cancel, close other Codex/Bloom sessions using 1455, retry. |
| No speech recognition | Install/enable an Android `SpeechRecognizer` service or supply a `LocalSttBridge` implementation. |
| Barge-in triggers from TTS | Lower `VoiceCaptureConfig.bargeInThresholdRms` sensitivity (raise the threshold) or keep `enableEchoCancellation = true`. |
