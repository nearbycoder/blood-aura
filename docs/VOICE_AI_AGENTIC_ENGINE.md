# Blood Aura — Wave 6 Voice AI, On-Device Whisper STT, NeuTTS Pro & Agentic OpenAI Engine

This document is the technical architecture and user specification for **Wave 6** of Blood Aura on **XREAL Aura** (Android XR). It layers eight production voice subsystems on top of the existing voice/OpenAI foundation documented in [VOICE_AND_OPENAI.md](VOICE_AND_OPENAI.md):

- **Local always-on wake-word + pre-wake capture** (`WakeWordSpotter`)
- **On-device Whisper / Sherpa-ONNX streaming STT** (`OfflineWhisperSttEngine`)
- **Bose open-ear NLMS acoustic echo cancellation & full-duplex barge-in** (`BoseEchoCanceller`)
- **100% offline 24-command spatial NLU** (`OfflineSpatialNluEngine`)
- **9-language face-to-face interpreter** (`BilingualInterpreterEngine`)
- **NeuTTS Mini 1 Pro stack** — SSML-lite prosody, clone-quality analyzer, XR/Tech pronunciation lexicon, multi-voice priority spatial queue
- **Agentic OpenAI workflows** — 10-step planner, confirmation gates, transactional undo, quota governor, circuit breaker, orphan-tool-safe compaction, sandboxed custom tools
- **Hands-free dictation, Show-Numbers accessibility bridge & encrypted/redacted transcript journal**

Every hardware constant, endpoint, voice, language, and command in this guide matches:

- [SPECS_XREAL_AURA.md](SPECS_XREAL_AURA.md) — XREAL Aura hardware
- [VOICE_AND_OPENAI.md](VOICE_AND_OPENAI.md) — baseline NeuTTS Mini 1 + OpenAI OAuth + voice orchestration
- [shared/protocol/aura_commands.json](../shared/protocol/aura_commands.json) — canonical protocol (`schemaVersion` `1.0.0`)
- `android/core-xr/.../AuraHardwareProfile.kt`, `android/core-xr/.../AuraCommand.kt`
- `android/feature-voice/.../AuraVoiceCapture.kt`, `SentenceStreamChunker.kt`
- `android/native-neutts/.../NeuTtsCatalog.kt`, `NeuTtsEngine.kt`, `cache/NeuTtsPhraseCache.kt`
- `android/feature-openai/.../OpenAiAuthConfig.kt`, `OpenAiSpatialClient.kt`

---

## Canonical Constants (Single Source of Truth)

| Constant | Canonical value | Owner / source |
| :--- | :--- | :--- |
| Supported spoken languages | **9** — English (`en`, plus `en-GB` regional number/date reading), German (`de`), Spanish (`es`), French (`fr`), Italian (`it`), Japanese (`ja`), Korean (`ko`), Portuguese (`pt`), Chinese (`zh`) | `NeuTtsCatalog.languages` / `baseLanguageCodes` |
| Stock NeuTTS voices | **22** (`amelia`, `oscar`, `jonas`, `lena`, `felix`, `lucia`, `carmen`, `diego`, `camille`, `chloe`, `louis`, `giulia`, `marco`, `haruka`, `kenji`, `minji`, `junho`, `rafael`, `beatriz`, `wei`, `mei`, `hao`) | `NeuTtsCatalog.voices` |
| Audio synthesis format | **24 000 Hz mono float PCM** (`NEUTTS_SAMPLE_RATE = 24_000`, samples in `[-1, 1]`, 20 ms streaming chunks) | `neutts.h`, `NeuTtsEngine`, `NeuTtsAudioPlayer` |
| NeuTTS median TTFA | **47 ms** on Snapdragon Reality Elite once the first clause reaches `neutts_synthesize_stream_words` | `VOICE_AND_OPENAI.md` §3.7 |
| NeuTTS Q8_0 footprint | **~80 MB** (`~54 MB` backbone + `~24 MB` decoder ≈ 78 MB; optional voice encoder `~49 MB`, Japanese dictionary `~108 MB`) | `NeuTtsCatalog.APPROX_*` |
| Voice cloning sample | **5–8 s** (default recorder `6 500 ms`, 16 kHz mono float from Aura's 4-mic array) | `AuraVoiceCapture.recordSample()`, `start_voice_clone` |
| Protocol commands | **24** | `shared/protocol/aura_commands.json` |
| Spatial modes | **5 spatial modes** (`command_center`, `imax_cinema`, `hyper_gaming`, `focus_pod`, `spatial_party`) | `aura_commands.json` `modes` |
| NPU | **48 TOPS** Snapdragon Reality Elite | `AuraHardwareProfile.SNAPDRAGON_TOPS` |
| Audio hardware | Open-ear **Bose EQ spatial speakers** + **4-microphone beamforming array** | `SPECS_XREAL_AURA.md` |
| Optics | Dual Sony Micro-OLED 1920×1200/eye, 70° diagonal FOV (`61.4° × 40.7°`), comfort cone `54° × 34°`, additive `BLEND_ADDITIVE` (`#000000` = transparent), 1050 nits | `AuraHardwareProfile` |
| Refresh / dimming | `72 / 90 / 120 Hz`; electrochromic dimming levels `0–5` | `aura_commands.json` |
| OpenAI OAuth | OAuth 2.0 **PKCE S256**, issuer `https://auth.openai.com`, authorize `https://auth.openai.com/oauth/authorize`, token `https://auth.openai.com/oauth/token`, scopes `openid profile email offline_access` | `OpenAiAuthConfig` |
| OpenAI subscription endpoint | `https://chatgpt.com/backend-api/codex/responses` | `OpenAiAuthConfig.SUBSCRIPTION_RESPONSES_ENDPOINT` |
| Standard API endpoint | `https://api.openai.com/v1/responses` | `OpenAiAuthConfig.STANDARD_RESPONSES_ENDPOINT` |
| Default models | `gpt-5.1-codex` (subscription) · `gpt-4o-mini` (API key) | `OpenAiAuthConfig` |
| Tool-loop limit | `maxToolRounds = 4` | `OpenAiSpatialConfig` |
| Online voice-to-voice | **~595 ms** p50 (endpoint commit → first audio) | `VoiceLatencyProfiler` budget |
| Phrase cache TTS | **<1 ms** (`~0.4 ms` cache lookup; `82.4 ms` end-to-end with offline front-end) | `NeuTtsPhraseCache` |
| Offline airplane mode | **~129 ms** p50 (endpoint commit → first audio) | `VoiceLatencyProfiler` budget |

> **Latency measurement convention.** All voice-to-voice waterfalls in this document use **t0 = endpoint commit** (the instant the VAD/streaming STT commits end-of-utterance with pre-roll already buffered) and **t1 = first PCM frame written to the low-latency `AudioTrack`**. The VAD silence tail (`endpointTailMs`: 120 ms fast-commit mode or 650 ms noisy fallback `silenceHangoverMs`) happens *before* t0 and is reported separately, never hidden. Every path (online, cache, offline) uses the same t0/t1 definition.

---

## Contents

1. [Hardware Envelope, Baseline Contracts & Wave 6 Module Map](#1-hardware-envelope-baseline-contracts--wave-6-module-map)
2. [End-to-End Voice-to-Voice Latency Waterfall (`VoiceLatencyProfiler`)](#2-end-to-end-voice-to-voice-latency-waterfall-voicelatencyprofiler)
3. [Local “Hey Aura” Wake-Word Spotter (`WakeWordSpotter`)](#3-local-hey-aura-wake-word-spotter-wakewordspotter)
4. [On-Device Whisper / Sherpa-ONNX Streaming STT (`OfflineWhisperSttEngine`)](#4-on-device-whisper--sherpa-onnx-streaming-stt-offlinewhispersttengine)
5. [Bose Open-Ear Echo Cancellation & Full-Duplex Barge-In (`BoseEchoCanceller`)](#5-bose-open-ear-echo-cancellation--full-duplex-barge-in-boseechocanceller)
6. [100% Offline 24-Command Spatial NLU (`OfflineSpatialNluEngine`)](#6-100-offline-24-command-spatial-nlu-offlinespatialnluengine)
7. [9-Language Face-to-Face Interpreter (`BilingualInterpreterEngine`)](#7-9-language-face-to-face-interpreter-bilingualinterpreterengine)
8. [NeuTTS Mini 1 Pro Stack](#8-neutts-mini-1-pro-stack)
9. [Agentic OpenAI Workflows, Resilience & Extensibility](#9-agentic-openai-workflows-resilience--extensibility)
10. [Hands-Free Dictation, Accessibility Bridge & Privacy Journal](#10-hands-free-dictation-accessibility-bridge--privacy-journal)
11. [Privacy, Security & Permission Matrix](#11-privacy-security--permission-matrix)
12. [Developer Integration Guide](#12-developer-integration-guide)
13. [Verification, Conformance & Troubleshooting](#13-verification-conformance--troubleshooting)

---

## 1. Hardware Envelope, Baseline Contracts & Wave 6 Module Map

### 1.1 Hardware envelope that shapes every decision

| Subsystem | XREAL Aura limit | Voice/Wave 6 consequence |
| :--- | :--- | :--- |
| Compute puck | Snapdragon Reality Elite, **48 TOPS NPU**, 12/16 GB RAM, 256/512 GB UFS 4.0, active cooling, 4455 mAh | Runs Whisper/Sherpa STT, KWS, NeuTTS Pro DSP and Blood XR simultaneously. Voice reserves ≤12 TOPS NPU and ≤1.5 GB RAM (see §4). |
| Microphones | **4-mic beamforming array** (`VOICE_RECOGNITION` for capture, `VOICE_COMMUNICATION` for barge-in) | Beamformed near-field speech feeds wake-word, STT, interpreter and clone capture. DOA azimuth informs interpreter direction. |
| Speakers | **Bose open-ear EQ spatial speakers** | Open-ear geometry leaks TTS back into the 4-mic array; `BoseEchoCanceller` (128-tap NLMS + Geigel freeze) is mandatory for full-duplex barge-in. |
| Optics | Additive `BLEND_ADDITIVE`; `#000000` is transparent; 70° FOV; comfort cone `54° × 34°`; ~32 PPD; 1050 nits | Subtitles, Show-Numbers labels, interpreter panels and voice orb are luminous, shadow-free, pure-black-backed, inside the comfort cone. |
| Refresh | 72 / 90 / 120 Hz | Voice HUD/word-highlight at 90 Hz default; 120 Hz in Hyper Gaming; 72 Hz power-saver keeps wake-word DSP on the low-power path. |
| Dimming | Electrochromic levels 0–5 | Mode-coupled: Spatial Sandbox 1, Command Center 2, Focus Pod 3, Hyper Gaming 4, IMAX Cinema 5. |
| I/O | Wi-Fi 6E, BT 5.3, USB-C DP-In | Online subscription path, local STT models, plugin sandbox and Airplane-mode detection. |

### 1.2 System architecture

```text
                         XREAL Aura — 4-mic beamforming array (16/48 kHz)
                                         │
        ┌────────────────────────────────┼─────────────────────────────────┐
        │                                ▼                                 │
        │                    ┌────────────────────────┐                  │
        │                    │     BoseEchoCanceller   │◄── TTS playback reference
        │                    │  128-tap NLMS + Geigel  │    (speaker loopback)
        │                    │  >15 dB ERLE, DTW freeze│                  │
        │                    └───────────┬────────────┘                  │
        │                                │ echo-cancelled 20 ms frames    │
        │              ┌─────────────────┼──────────────────┐            │
        │              ▼                 ▼                  ▼            │
        │   ┌─────────────────┐  ┌────────────────┐  ┌────────────────┐ │
        │   │ WakeWordSpotter │  │ OfflineWhisper │  │ Spatial        │ │
        │   │ 16-band log-mel │  │ SttEngine      │  │ DictationEngine│ │
        │   │ DTW + ONNX +    │  │ Whisper/Sherpa  │  │ prose / camel  │ │
        │   │ 1.2 s pre-wake  │  │ VAD + 300 ms   │  │ / snake code   │ │
        │   │ ring buffer     │  │ pre-roll       │  └───────┬────────┘ │
        │   └────────┬────────┘  └───────┬────────┘          │          │
        │            │ "Hey Aura"        │ final + partial    │          │
        │            ▼                   ▼                    ▼          │
        │   ┌──────────────────────────────────────────────────────────┐ │
        │   │            VoiceToVoiceOrchestrator / VoiceState          │ │
        │   │   IDLE · LISTENING · THINKING · SPEAKING · CLONING        │ │
        │   └───────┬──────────────────────┬───────────────────┬───────┘ │
        │           │                      │                   │         │
        │           ▼                      ▼                   ▼         │
        │   ┌───────────────┐   ┌────────────────────┐  ┌─────────────┐  │
        │   │ OfflineSpatial│   │ Agentic OpenAI      │  │ Bilingual   │  │
        │   │ NluEngine     │   │ Planner + Quota     │  │ Interpreter │  │
        │   │ 24 commands   │   │ Governor + Compactor│  │ 9 languages │  │
        │   │ compound split│   │ + PluginRegistry    │  │ dual subs   │  │
        │   └───────┬───────┘   └─────────┬──────────┘  └──────┬──────┘  │
        │           │ AuraCommand         │ tool calls         │ text    │
        │           ▼                     ▼                    ▼         │
        │   ┌──────────────────────────────────────────────────────────┐ │
        │   │                 AuraCommandBus (24 commands)              │ │
        │   └───────────────────────────┬──────────────────────────────┘ │
        │                               │ workspace state / results      │
        │                               ▼                                │
        │   ┌──────────────────────────────────────────────────────────┐ │
        │   │   NeuTTS Mini 1 Pro Stack (24 kHz mono float PCM)         │ │
        │   │  Prosody · Lexicon · PhraseCache · CloneAnalyzer · Queue  │ │
        │   └───────────────────────────┬──────────────────────────────┘ │
        │                               ▼                                │
        │   ┌──────────────────────────────────────────────────────────┐ │
        │   │ NeuTtsAudioPlayer (AudioTrack LOW_LATENCY, USAGE_ASSIST.  │ │
        │   │ <10 ms stopAndFlush) ──► Bose open-ear spatial speakers   │ │
        │   │ Spatial anchors / word timing ──► additive HUD subtitles  │ │
        │   └──────────────────────────────────────────────────────────┘ │
        └──────────────────────────────────────────────────────────────────┘
```

```mermaid
flowchart TD
  MIC["4-mic beamforming array"] --> AEC["BoseEchoCanceller (128-tap NLMS, Geigel DTD)"]
  TTSREF["NeuTtsAudioPlayer playback reference"] --> AEC
  AEC --> WW["WakeWordSpotter (16-band log-mel + DTW/ONNX)"]
  AEC --> STT["OfflineWhisperSttEngine (Whisper / Sherpa-ONNX + VAD)"]
  WW -->|"Hey Aura + 1.2 s pre-wake ring"| STT
  STT --> NLU["OfflineSpatialNluEngine (24 commands)"]
  STT --> CLOUD["Agentic OpenAI Planner"]
  STT --> INT["BilingualInterpreterEngine (9 languages)"]
  STT --> DICT["SpatialDictationEngine"]
  NLU --> BUS["AuraCommandBus (24 commands / 5 modes)"]
  CLOUD -->|"function_call tools"| BUS
  CLOUD -->|"plugin calls"| PLUG["CustomToolPluginRegistry (sandboxed)"]
  BUS --> STATE["AuraWorkspaceState"]
  STATE --> BUS
  INT --> TTS["NeuTTS Mini 1 Pro Stack"]
  CLOUD -->|"SSE text deltas"| TTS
  NLU -->|"fixed confirmations"| CACHE["NeuTtsPhraseCache (<1 ms)"]
  CACHE --> TTS
  TTS --> PLAYER["NeuTtsAudioPlayer 24 kHz mono float PCM"]
  PLAYER --> BOSE["Bose open-ear spatial speakers"]
  PLAYER -->|"echo reference"| AEC
  PLAYER --> HUD["Additive HUD: subtitles, anchors, Show-Numbers"]
  PLAYER --> PROF["VoiceLatencyProfiler"]
  STT --> PROF
  NLU --> PROF
  CLOUD --> PROF
  ACC["VoiceAppActionBridge (Accessibility)"]
  STT --> ACC
  BUS --> ACC
  JOURNAL["VoiceTranscriptJournal (redact + encrypt + export)"]
  STT --> JOURNAL
  TTS --> JOURNAL
```

### 1.3 Baseline contracts reused (do not fork)

| Contract | Package / module | Wave 6 use |
| :--- | :--- | :--- |
| `AuraCommandBus` (`dispatch`, `state: StateFlow<AuraWorkspaceState>`) | `com.bloodaura.core.protocol` (`:core-xr`) | Single execution path for all 24 commands from offline NLU, cloud planner and undo replay. |
| `AuraCommand`, `AuraCommandResult`, `AuraProtocolCodec`, `AuraWorkspaceState` | `com.bloodaura.core.protocol` | Codec validates every offline/cloud tool call against the canonical schema. |
| `AuraVoiceBridge`, `AuraVoiceCloning` | `com.bloodaura.core.voice` (`:core-xr`) | Orchestrator remains the HUD-facing contract; Wave 6 engines attach behind it. |
| `VoiceState`, `WordTiming`, `VoiceTelemetry` | `com.bloodaura.core.voice` | HUD state; extended via additive fields only (never renamed). |
| `AuraVoiceCapture` (`VoiceCaptureConfig`) | `com.bloodaura.voice` (`:feature-voice`) | 16 kHz/20 ms frames, RMS VAD (`speechThresholdRms=0.040f`, `bargeInThresholdRms=0.100f`, `minSpeechMs=160`, `silenceHangoverMs=650`, `bargeInFrames=2`), clone capture `recordSample(durationMs=6_500L)`. |
| `SentenceStreamChunker` (`minFirstClauseChars=4`, `minClauseChars=12`, `maxChunkChars=180`, `softMaxChars=80`) | `com.bloodaura.voice` | First-clause streaming into NeuTTS; Wave 6 inserts `NeuTtsProsodyProcessor` between chunker and engine. |
| `AuraVoiceCapture` / `LocalSttBridge` | `com.bloodaura.voice` | `OfflineWhisperSttEngine` implements `LocalSttBridge` plus a streaming extension. |
| `OpenAiSpatialClient`, `OpenAiAuthConfig`, `AuraToolDefinitions`, `WorkspaceSummaryFormatter` | `com.bloodaura.openai` (`:feature-openai`), `com.bloodaura.voice` | Agentic planner wraps the existing SSE client; 24 built-in tool definitions still match protocol verbatim. |
| `NeuTtsEngine`, `NeuTtsModelManager`, `NeuTtsCatalog`, `NeuTtsAudioPlayer`, `NeuTtsPhraseCache` | `com.bloodaura.neutts` (`:native-neutts`) | 22 voices / 9 languages / 24 kHz mono float PCM; phrase cache is byte-bounded LRU (`DEFAULT_MAX_BYTES=8 MiB`). |
| `AuraVoiceOrb`, `SpatialSubtitleBar`, `OpenAiAccountCard`, `NeuTtsVoiceStudioPanel` | `com.bloodaura.voice` | Additive HUD surfaces extended with interpreter dual subtitles, Show-Numbers overlay and dictation badge. |

### 1.4 Wave 6 component map & ownership

| # | Wave 6 component | Reference class (target package) | Primary module | Responsibility |
| :--- | :--- | :--- | :--- | :--- |
| W6-01 | Latency telemetry | `com.bloodaura.voice.telemetry.VoiceLatencyProfiler` | `:feature-voice` | 8-stage monotonic waterfall (`VoicePipelineStage`), p50/p95/p99, online/cache/offline attribution. |
| W6-02 | Wake word | `com.bloodaura.voice.wake.WakeWordSpotter` | `:feature-voice` | 16-band log-mel, DTW + ONNX fusion, self-echo suppression, 1.2 s pre-wake ring buffer. |
| W6-03 | Offline STT | `com.bloodaura.voice.stt.OfflineWhisperSttEngine` | `:feature-voice` | Model tiers on 48 TOPS NPU, 16 kHz resampling, streaming partials, energy/ZCR VAD + 300 ms pre-roll. |
| W6-04 | Echo cancel / barge-in | `com.bloodaura.core.audio.BoseNlmsEchoCanceller` (`BoseEchoCanceller.kt`) | `:core-xr` | 128-tap NLMS, Geigel double-talk freeze, >15 dB ERLE, <10 ms flush, full-duplex barge-in. |
| W6-05 | Offline NLU | `com.bloodaura.voice.nlu.OfflineSpatialNluEngine` | `:feature-voice` | 24-command grammar, compound splitting, slot extraction, cloud fallback boundary. |
| W6-06 | Interpreter | `com.bloodaura.voice.interpreter.BilingualInterpreterEngine` | `:feature-voice` | 9-language auto-direction, native voice routing, dual additive subtitles + romanization. |
| W6-07 | Prosody | `com.bloodaura.neutts.prosody.NeuTtsProsodyProcessor` | `:native-neutts` | SSML-lite streaming parser + Markdown stripper, safe rate/gain/break clamps. |
| W6-08 | Clone analyzer | `com.bloodaura.neutts.cloning.VoiceCloneQualityAnalyzer` | `:native-neutts` | 5–8 s sample scoring, SNR/level/clipping/VAD/pitch feedback before `neutts_voice_create`. |
| W6-09 | Pronunciation | `com.bloodaura.neutts.lexicon.NeuTtsPronunciationLexicon` | `:native-neutts` | 40+ XR/Tech/Blood Aura terms, locale overrides, user lexicon, token-safe substitution. |
| W6-10 | Spatial queue | `com.bloodaura.neutts.playback.NeuTtsSpatialQueue` | `:native-neutts` | Multi-voice priority queue, coalescing, preemption, anchored Bose spatial playback. |
| W6-11 | Workflow planner | `com.bloodaura.openai.agent.AgenticWorkflowPlanner` | `:feature-openai` | 10-step plan, confirmation gates, transactional undo stack, read-back verification. |
| W6-12 | Quota governor | `com.bloodaura.openai.resilience.OpenAiQuotaGovernor` | `:feature-openai` | Rate/token/concurrency budgets, `Retry-After`, backoff, 3-state circuit breaker. |
| W6-13 | Compactor | `com.bloodaura.openai.memory.ConversationCompactor` | `:feature-openai` | Token-budget summarization that never splits tool call/output pairs. |
| W6-14 | Plugin registry | `com.bloodaura.openai.plugins.CustomToolPluginRegistry` | `:feature-openai` | Signed plugins, isolated-process sandbox, schema validation, quota, audit. |
| W6-15 | Dictation | `com.bloodaura.voice.dictation.SpatialDictationEngine` | `:feature-voice` | Prose + camelCase/snake_case code dictation, stable-word commit, voice punctuation/editing. |
| W6-16 | Accessibility bridge | `com.bloodaura.voice.accessibility.VoiceAppActionBridge` | `:feature-voice` | Show-Numbers overlay for any Android app, tap/scroll/type by voice, password shield. |
| W6-17 | Transcript journal | `com.bloodaura.voice.journal.VoiceTranscriptJournal` | `:feature-voice` | Encrypted local history, PII auto-redaction, Markdown/JSON/SRT export. |
| W6-18 | HUD integration | `com.bloodaura.voice.VoiceProHud` | `:feature-voice` | Additive dual subtitles, wake indicator, dictation badge, Show-Numbers labels, offline badge. |
| W6-19 | Model manager | `com.bloodaura.voice.stt.SttModelManager` | `:feature-voice` | Tier download, SHA-256 verification, NPU/CPU backend selection, storage accounting. |
| W6-20 | Documentation & conformance | `docs/VOICE_AI_AGENTIC_ENGINE.md` | docs | This specification, math, diagrams, privacy matrix and developer guide. |

### 1.5 Five spatial modes and voice behavior

| Mode `id` | Label | Dimming | Refresh | Curvature | Voice/HUD consequence |
| :--- | :--- | :---: | :---: | :---: | :--- |
| `command_center` | Command Center | 2 | 90 Hz | 24° | Default voice replies at center orb (head HUD), captions in comfort cone, multi-window control. |
| `imax_cinema` | IMAX Cinema | 5 | 90 Hz | 42° | Duck/avoid long spoken replies during playback; confirmations short; captions near cinema hero screen; media commands prioritized. |
| `hyper_gaming` | Hyper Gaming | 4 | 120 Hz | 30° | Shortest responses, gaming footsteps EQ preserved while speaking, barge-in latency budget strictest, HUD captions upper peripheral. |
| `focus_pod` | Focus Pod | 3 | 90 Hz | 12° | Ambient notifications coalesced/whispered to the focused panel; P3 speech deferred; dictation and journal prominent. |
| `spatial_party` | Spatial Sandbox | 1 | 90 Hz | 18° | World-anchored speech + interpreter dual subtitles; lower HUD opacity, passthrough-friendly additive labels. |

---

## 2. End-to-End Voice-to-Voice Latency Waterfall (`VoiceLatencyProfiler`)

### 2.1 The eight profiler stages

`VoiceLatencyProfiler` records monotonic-clock timestamps (`SystemClock.elapsedRealtimeNanos()`) keyed by a per-utterance `turnId`, independent of logging or wall time. Every stage is measured at its producer and consumed by the HUD orb/telemetry and opt-in aggregate metrics.

| Stage | `Stage` enum | Start event | End event | Producer |
| :---: | :--- | :--- | :--- | :--- |
| 1 | `WAKE_GATE` | wake/barge trigger observed | trigger accepted by self-echo/refractory gate | `WakeWordSpotter` / `BoseEchoCanceller` |
| 2 | `ENDPOINT_PREROLL` | trigger accepted | endpoint commit with pre-roll spliced (t0) | `OfflineWhisperSttEngine` VAD |
| 3 | `STT_FINALIZE` | endpoint commit | final transcript + language/confidence ready | `OfflineWhisperSttEngine` / `LocalSttBridge` |
| 4 | `PLAN_OR_NLU` | final transcript ready | local NLU decision or cloud request bytes ready | `OfflineSpatialNluEngine` / `AgenticWorkflowPlanner` |
| 5 | `TRANSPORT_OR_DISPATCH` | request/command ready | first SSE text delta (online) or `AuraCommandBus.dispatch` result (offline) | `OpenAiSpatialClient` / `AuraCommandBus` |
| 6 | `FIRST_CLAUSE_CHUNK` | first token/result arrives | first speakable clause emitted by chunker + prosody processor | `SentenceStreamChunker` + `NeuTtsProsodyProcessor` |
| 7 | `TTS_FIRST_AUDIO` | synthesis request enqueued | first 24 kHz PCM chunk emitted (TTFA) or cache hit | `NeuTtsEngine` / `NeuTtsPhraseCache` |
| 8 | `AUDIO_SINK` | first PCM chunk handed to player | first frame written to low-latency `AudioTrack` / Bose sink | `NeuTtsAudioPlayer` |

### 2.2 Latency waterfall table (p50 budget, exact sums)

All three paths start at the same logical boundary (trigger accepted after pre-wake capture) and end at first audible PCM. The stage values are **SLO budgets / reference measurements** that `VoiceLatencyProfiler` must continuously verify in instrumentation tests and on-device telemetry.

| # | Stage | Online ChatGPT Subscription (ms) | Phrase Cache Hit (ms) | Offline Airplane Mode (ms) | Notes |
| :---: | :--- | :---: | :---: | :---: | :--- |
| 1 | `WAKE_GATE` | 10 | 8 | 8 | Hysteresis confirm + refractory/self-echo gate; cache/offline use local wake path. |
| 2 | `ENDPOINT_PREROLL` | 80 | 14 | 14 | Fast endpoint finalize + 300 ms pre-roll splice; online includes conservative double-check. |
| 3 | `STT_FINALIZE` | 75 | 38 | 38 | Online hybrid STT finalize; offline Whisper tiny int8 on NPU (3 s utterance). |
| 4 | `PLAN_OR_NLU` | 15 | 6 | 6 | Online: instructions + workspace summary + serialization + quota check. Offline: 24-command NLU. |
| 5 | `TRANSPORT_OR_DISPATCH` | 238 | 4 | 4 | Online: TLS/HTTP edge + Responses API TTFT (pre-warmed connection, auth refreshed early). Offline: `AuraCommandBus.dispatch`. |
| 6 | `FIRST_CLAUSE_CHUNK` | 70 | 2 | 2 | Online: first `response.output_text.delta` + `SentenceStreamChunker` clause. Offline: prosody/clause formatting. |
| 7 | `TTS_FIRST_AUDIO` | 47 | **0.4** | 47 | NeuTTS Mini 1 median TTFA (47 ms) vs byte-bounded LRU phrase cache lookup (**<1 ms TTS**). |
| 8 | `AUDIO_SINK` | 60 | 10 | 10 | Online: AudioTrack write + buffered Bluetooth/XR spatial sink path. Cache/offline: local low-latency sink. |
| — | **Total (t0 trigger → first audio)** | **595** | **82.4** | **129** | Sums: `595`, `82.4`, `129` exactly. TTS-only cache hit = `0.4 ms < 1 ms`. |

For a **direct UI/gesture-triggered** cached confirmation (no voice input, stages 1–6 skipped), the path is simply `0.4 ms cache lookup + 10 ms audio sink = 10.4 ms`, with the TTS stage still `<1 ms`.

```text
LATENCY WATERFALL (p50, ms)      t0 = endpoint commit → first audible PCM
                        0        50       100      150      700
Online  ChatGPT         |1:10|2:80|3:75|4:15|──── 5:238 ────|6:70|7:47|8:60| = 595 ms
Cache   (voice trigger) |1:8|2:14|3:38|4:6|5:4|6:2|7:0.4|8:10|               = 82.4 ms
Offline Airplane        |1:8|2:14|3:38|4:6|5:4|6:2|7:47|8:10|                = 129 ms

Cache TTS stage: 0.4 ms (<1 ms)  ·  NeuTTS TTFA: 47 ms  ·  24 kHz mono float PCM
```

### 2.3 Sequence diagram — online, cache and offline paths

```mermaid
sequenceDiagram
  autonumber
  participant U as User
  participant W as WakeWordSpotter
  participant S as OfflineWhisperSttEngine
  participant P as VoiceLatencyProfiler
  participant N as OfflineSpatialNluEngine / Planner
  participant O as OpenAI Responses / CommandBus
  participant T as NeuTTS Pro + AudioPlayer

  U->>W: "Hey Aura ..." (1.2 s pre-wake ring exists)
  W->>P: mark(WAKE_GATE) accepted
  W->>S: stream pre-wake + live frames
  S->>P: mark ENDPOINT_PREROLL commit (t0)
  S->>P: mark STT_FINALIZE (partial/final)
  alt Offline or cache-eligible command
    S->>N: final text
    N->>P: mark PLAN_OR_NLU
    N->>O: AuraCommandBus.dispatch(AuraCommand)
    O-->>N: AuraCommandResult
    N->>P: mark TRANSPORT_OR_DISPATCH
    N->>T: fixed confirmation text -> PhraseCache
    T->>P: mark FIRST_CLAUSE_CHUNK
    T->>P: mark TTS_FIRST_AUDIO (0.4 ms cache / 47 ms synth)
  else Online subscription turn
    S->>N: final text + workspace summary
    N->>O: POST chatgpt.com/backend-api/codex/responses (SSE)
    O-->>N: response.output_text.delta (first clause)
    N->>P: mark PLAN_OR_NLU, TRANSPORT_OR_DISPATCH
    N->>T: first clause + prosody plan
    T->>P: mark FIRST_CLAUSE_CHUNK
    T->>P: mark TTS_FIRST_AUDIO (47 ms)
  end
  T->>T: AudioTrack LOW_LATENCY -> Bose open-ear
  T->>P: mark AUDIO_SINK (t1)
  P->>P: finalize turn waterfall + percentiles
```

### 2.4 Profiler API and data model

```kotlin
package com.bloodaura.voice.telemetry

enum class TurnPath { ONLINE_SUBSCRIPTION, PHRASE_CACHE, OFFLINE_AIRPLANE, INTERPRETER }

enum class Stage(val wire: String) {
    WAKE_GATE("wake_gate"),
    ENDPOINT_PREROLL("endpoint_preroll"),
    STT_FINALIZE("stt_finalize"),
    PLAN_OR_NLU("plan_or_nlu"),
    TRANSPORT_OR_DISPATCH("transport_or_dispatch"),
    FIRST_CLAUSE_CHUNK("first_clause_chunk"),
    TTS_FIRST_AUDIO("tts_first_audio"),
    AUDIO_SINK("audio_sink"),
}

data class TurnWaterfall(
    val turnId: String,
    val path: TurnPath,
    val stageMs: Map<Stage, Double>,
    val totalMs: Double,
    val endpointTailMs: Double = 0.0,
    val ttfaMs: Double = 0.0,
    val cacheHit: Boolean = false,
    val success: Boolean = true,
    val fallbackReason: String? = null,
)

class VoiceLatencyProfiler(
    private val clockNanos: () -> Long = { System.nanoTime() },
    private val sink: (TurnWaterfall) -> Unit = {},
) {
    fun beginTurn(path: TurnPath, turnId: String = java.util.UUID.randomUUID().toString()): TurnHandle
    fun record(turn: TurnHandle, stage: Stage, elapsedMs: Double)
    fun finish(turn: TurnHandle, success: Boolean = true)
    fun snapshot(): LatencySnapshot // p50/p95/p99 per path and per stage
}
```

**Rules**

1. `TurnHandle` is passed through coroutine context (`CoroutineName`/custom `AbstractCoroutineContextElement`) so SSE callbacks, tool rounds and TTS events attribute to the same turn.
2. Measurements are stage durations, not additive guesses: each stage ends where the next begins; gaps are assigned to the stage waiting on I/O.
3. `endpointTailMs` (silence after last voiced frame until endpoint commit) is recorded separately so `595 ms`/`129 ms` cannot be misreported as “speech end to audio” without the tail.
4. Only timings, path enum, cache-hit flag and error codes leave the device (opt-in aggregate diagnostics). **No transcript text, no PCM, no voiceprint.**
5. A regression gate fails CI/instrumentation if online p50 > 595 ms, offline p50 > 129 ms, or cache TTS stage p95 ≥ 1.0 ms on the reference profile.

### 2.5 SLOs and failure budgets

| Path | p50 target | p95 target | p99 target | Zero-result / hard budget |
| :--- | :---: | :---: | :---: | :--- |
| Online ChatGPT Subscription | ~595 ms | ≤ 900 ms | ≤ 1400 ms | First clause must reach TTS within `maxToolRounds=4`; no silent stall > 8 s without orb state. |
| Phrase Cache Hit | 82.4 ms total / 0.4 ms TTS | ≤ 130 ms | ≤ 220 ms | TTS lookup p99 < 1 ms; zero synthesis calls. |
| Offline Airplane Mode | ~129 ms | ≤ 200 ms | ≤ 260 ms | All stages strictly local; zero sockets opened; if model tier is `base`, budget +20 ms and HUD reports tier. |
| Interpreter (offline) | ≈ 214 ms after endpoint | ≤ 380 ms | ≤ 550 ms | One direction at a time, serialized turn taking. |

### 2.6 Developer guide

```kotlin
val profiler = VoiceLatencyProfiler()
val turn = profiler.beginTurn(TurnPath.OFFLINE_AIRPLANE)
wakeSpotter.onTrigger { profiler.record(turn, Stage.WAKE_GATE, 8.0) }
stt.onEndpointCommit { profiler.record(turn, Stage.ENDPOINT_PREROLL, 14.0) }
stt.onFinal { profiler.record(turn, Stage.STT_FINALIZE, 38.0) }
nlu.onDecision { profiler.record(turn, Stage.PLAN_OR_NLU, 6.0) }
busDispatch { profiler.record(turn, Stage.TRANSPORT_OR_DISPATCH, 4.0) }
prosody.onFirstClause { profiler.record(turn, Stage.FIRST_CLAUSE_CHUNK, 2.0) }
tts.onFirstAudio { profiler.record(turn, Stage.TTS_FIRST_AUDIO, 47.0) }
player.onFirstFrame { profiler.record(turn, Stage.AUDIO_SINK, 10.0); profiler.finish(turn) }
```

**Tests:** exactly 8 stages always present (missing stage = test failure); sums equal totals for all three paths; cache path never calls `NeuTtsEngine.speak`; Airplane Mode test blocks network layer and verifies no socket attempt; clock injection verifies per-stage percentiles; barge-in cancels turn without emitting a completed waterfall marked success.

---

## 3. Local “Hey Aura” Wake-Word Spotter (`WakeWordSpotter`)

### 3.1 Goals and operating envelope

| Property | Target |
| :--- | :--- |
| Phrase | “Hey Aura” (localized phonetic variants for the 9 languages; English primary) |
| Processing | 100% on-device, no network, no audio retention |
| Frame rate | 10 ms hop at 16 kHz (100 feature frames/s) |
| Feature vector | **16-band log-mel** energy vector per frame |
| Matching | **DTW template matcher + ONNX small KWS model fusion** |
| Pre-wake capture | **1.2 s** ring buffer (19 200 samples @ 16 kHz) flushed on trigger |
| Echo immunity | Self-echo suppression using playback reference + `BoseEchoCanceller` residual |
| False-accept / recall targets | ≤ 1 false accept / 12 h idle; ≥ 97% recall at 1 m in quiet/office noise (design target) |
| Wake confirm | ≥ 3 consecutive fused frames above sensitivity-derived threshold (`sensitivity 0.7 → threshold ≈ 0.585`) + `snrMarginDb = 8 dB`; cooldown/refractory **1 500 ms** |
| Power | Runs on low-power audio path; DSP + tiny int8 model ≤ 2% puck CPU, ~10–20 mW (estimate) |

### 3.2 DSP pipeline

```text
mic (16 kHz, 16-bit) ──► BoseEchoCanceller (echo-cancelled near-end)
        │
        ▼
DC/HPF 80 Hz ─► pre-emphasis y[n]=x[n]-0.97x[n-1]
        │
        ▼
25 ms Hann frames (400 samples), 10 ms hop (160 samples), 512-pt FFT
        │
        ▼
|X[k]|² ─► 16 triangular Mel filters (80 Hz – 7 600 Hz) ─► log(max(E, 1e-6))
        │
        ├──────────────► CMN (subtract running mean, 1.2 s window)
        │
        ├──► DTW template bank (per locale/accent) ──► s_dtw, lag, path cost
        │
        └──► ONNX int8 KWS model [1, T, 16] ─────────► s_onnx
        │
        ▼
Fusion score s = 0.65·s_dtw + 0.35·s_onnx
        │
        ▼
Self-echo gate + 3-frame confirmation + SNR margin + 1 500 ms cooldown ──► WakeTrigger(turnId, ringSnapshot)
        │
        ▼
1.2 s pre-wake ring snapshot + live stream ──► OfflineWhisperSttEngine (wake phrase trimmed)
```

### 3.3 16-band log-mel mathematics

Frame `t` at 16 kHz, frame length `N = 400` (25 ms), hop `H = 160` (10 ms):

```
x_t[n] = w[n] · (s[tH + n] − 0.97·s[tH + n − 1]),   n = 0..399
w[n]  = 0.5 − 0.5·cos(2πn / 399)                    (Hann window)
X_t[k] = Σ_{n=0}^{N-1} x_t[n] · e^{−j2πkn / 512},   k = 0..256   (512-point FFT)
P_t[k] = |X_t[k]|²
```

Mel mapping and triangular filters for `m = 0..15`:

```
mel(f)       = 2595 · log10(1 + f / 700)
mel_min      = mel(80 Hz)         ≈ 150.5
mel_max      = mel(7600 Hz)       ≈ 3272.0
c_m          = mel_min + (m + 1) · (mel_max − mel_min) / 17
f_m          = 700 · (10^(c_m / 2595) − 1)
H_m(k)       = triangular weight over bins [floor(f_{m-1}/Δf), floor(f_{m+1}/Δf)]
               with Δf = 16000 / 512 = 31.25 Hz
E_t[m]       = Σ_k H_m(k) · P_t[k]
logmel_t[m]  = log(max(E_t[m], 1e-6))               m = 0..15
```

Cepstral mean normalization over the rolling 1.2 s window (`120` frames) suppresses microphone/gain drift:

```
logmel'_t[m] = logmel_t[m] − (1/120) · Σ_{j=t-119}^{t} logmel_j[m]
```

Optional first differences (`Δ` over ±2 frames) improve DTW temporal discrimination without increasing the ONNX input width beyond 16 bands.

### 3.4 DTW template bank

Each template `T` is a sequence of `M` normalized 16-D log-mel frames (typically `M ≈ 70–110`, i.e. 0.7–1.1 s including the phrase). For the last `L` live frames (`L = 120`), the Sakoe–Chiba banded DTW cost is:

```
D(0,0) = d(0,0)
D(i,j) = d(i,j) + min( D(i−1,j), D(i,j−1), D(i−1,j−1) )
d(i,j) = || x_i − t_j ||_2
band: |i − j| ≤ r,  r = 6 frames (60 ms) — prunes 85% of cells
score_dtw = exp(−(D(M−1, L−1) / pathLen − μ_T) / σ_T)
```

`μ_T` and `σ_T` are calibrated per template from enrollment/positive-device runs so `score_dtw ∈ [0,1]`. DTW runs at 100 Hz over ≤ 2 templates per locale; with band pruning this is < 0.05 ms/frame on a single core, allocation-free (preallocated `IntArray`/`FloatArray` rows rolled per frame).

### 3.5 ONNX KWS model & fusion

- Quantized int8 depthwise-separable CNN + GRU, input `[1, T=40, 16]` (400 ms context), ~120–250 KB on disk, < 0.15 TOPS, runs on NPU/NNAPI with CPU fallback.
- Output: sigmoid probability `s_onnx ∈ [0,1]` after temperature calibration on device.
- Fusion: `s = 0.65 · s_dtw + 0.35 · s_onnx` (DTW is the primary explainable template verifier; ONNX neural posterior catches cross-accent pronunciation and tonal false alarms).
- **Threshold + confirmation:** `sensitivity 0.7` maps to adaptive threshold `s ≥ 0.585`; accept after **3 consecutive frames** above threshold, with `snrMarginDb = 8 dB` over the tracked noise floor and `vadGateMarginDb = 3 dB` speech-presence gate. Reject immediately below threshold; enter **1 500 ms cooldown** after a trigger or false-trigger grading so the trailing syllable and room reverb are ignored. `pushToTalk` physical-button wake bypasses acoustic scoring for accessibility.
- DTW acts as an explainable verifier that rejects tonal false alarms the small CNN accepts; ONNX catches cross-accent pronunciation the rigid template misses.

### 3.6 Self-echo suppression (assistant can say “Hey Aura”)

The assistant’s own TTS must never re-trigger wake or command capture. `WakeWordSpotter` receives the exact 24 kHz playback reference (downsampled to 16 kHz) and the `BoseEchoCanceller` output:

1. **Reference-aligned residual energy gate.** Let `e_c[n]` be the echo-cancelled mic signal and `r[n]` the delayed reference. Compute the predicted residual envelope `E_pred` from a 20 ms moving average of `r²` scaled by the canceller’s measured residual factor `β` (updated during single-talk). If `E_c < 1.8 · E_pred`, mark frame `echoSuspended` and suppress DTW/ONNX trigger accumulation.
2. **Normalized cross-correlation guard.** Over a 200 ms window, compute `ρ = Σ e_c[n]·r[n−τ] / sqrt(Σ e_c² · Σ r²)` for the delay `τ` locked by the canceller. If `ρ > 0.35`, the residual is echo-correlated → suppress wake trigger.
3. **Barge-in separation.** While TTS plays, wake-word detection is **disabled** for phrases; user interruption uses the high-threshold barge-in path in `BoseEchoCanceller` (`bargeInThresholdRms=0.100f`, 2 consecutive 20 ms frames) which cancels TTS and enters `LISTENING` without requiring “Hey Aura”. After playback drains, a 150 ms echo-tail guard prevents the last TTS syllable from arming a wake.

### 3.7 Pre-wake ring buffer & 1.2 s continuous command capture

```text
time ──────────────────────────────────────────────────────────────────────►
ring (always rolling, 1.2 s = 19 200 samples @ 16 kHz = 120 × 160-sample hops)
[ past 1.0 s ][ 0.2 s ][ wake phrase "Hey Aura" ][ command speech ... ][ silence ]
                ▲                                   ▲
                └─ ring snapshot at trigger        └─ continuous capture (no gap)
                   flushes 1.2 s to STT; trims wake-phrase span (~0.35–0.5 s) and
                   keeps the leading command syllable (e.g. "open ...") intact
```

- **Capacity math:** `16 000 × 1.2 = 19 200 samples`; 16-bit mono = `38 400 bytes` (37.5 KiB); float32 = `76 800 bytes` (75 KiB). Implemented as a preallocated `ShortArray(19_200)` ring with `AtomicInteger` write cursor; hot-path writes are copy-only, zero allocation; snapshot is a single copy on trigger.
- **Trigger handoff:** on `WakeTrigger`, `WakeWordSpotter` emits `ringSnapshot` (1.2 s), `triggerFrameOffset`, and continues forwarding live frames to `OfflineWhisperSttEngine`. STT splices snapshot + live audio into its own 300 ms pre-roll VAD buffer.
- **Wake phrase trim:** estimate the wake phrase end from the DTW/ONNX alignment; strip frames belonging to “Hey Aura” and keep up to 1.2 s of preceding context for delayed onsets. If the command began before the trigger (very fast speaker), the snapshot preserves it; if the user only said “Hey Aura”, the endpointing engine times out after `followUpTimeoutMs = 5 000` and returns to `DORMANT`.
- **Multi-turn follow-up:** after an assistant reply, a 5 s follow-up window keeps the ring warm. A second “Hey Aura” restarts capture; a barge-in restarts capture immediately; otherwise the pipeline returns to `DORMANT` with wake-word armed.

### 3.8 State machine

```mermaid
stateDiagram-v2
  [*] --> DORMANT
  DORMANT --> ARMED: models loaded, mic permission
  ARMED --> TRIGGERED: fused score >= threshold (sensitivity 0.7 -> ~0.585) x3 frames, SNR margin, echo gate clear
  TRIGGERED --> CAPTURING: flush 1.2 s ring, trim wake span
  CAPTURING --> FOLLOW_UP: VAD endpoint -> STT final -> reply
  CAPTURING --> CAPTURING: user keeps speaking (stream live frames)
  FOLLOW_UP --> CAPTURING: wake word or barge-in
  FOLLOW_UP --> ARMED: 5 s follow-up timeout
  TRIGGERED --> COOLDOWN: false trigger / echo suppressed
  CAPTURING --> ARMED: cancel or error
  COOLDOWN --> ARMED: 1 500 ms cooldown elapsed
  ARMED --> SUSPENDED: mic mute / TTS without echo ref / privacy toggle
  CAPTURING --> SUSPENDED: user toggles mute
  SUSPENDED --> DORMANT: mute off -> re-arm
  DORMANT --> [*]
```

### 3.9 API, configuration and developer guide

```kotlin
package com.bloodaura.voice.wake

data class WakeWordSpotterConfig(
    val sampleRate: Int = 16_000,
    val sensitivity: Float = 0.7f,                 // maps to threshold ~0.585
    val powerTier: WakeWordPowerTier = WakeWordPowerTier.LOW_POWER_VAD_GATED,
    val preWakeBufferMs: Int = 1_200,
    val consecutiveFrames: Int = 3,
    val cooldownMs: Long = 1_500L,
    val snrMarginDb: Float = 8f,
    val dtwWeight: Float = 0.65f,
    val neuralWeight: Float = 0.35f,
    val vadGateMarginDb: Float = 3f,
    val registerBuiltInPhrases: Boolean = true,
)

class WakeWordSpotter(
    val config: WakeWordSpotterConfig = WakeWordSpotterConfig(),
    neuralScorer: WakeNeuralScorer? = null,
    private val assistantSpeakingProvider: () -> Boolean = { false },
) : Closeable {
    val state: StateFlow<WakeWordState>
    val telemetry: StateFlow<WakeWordTelemetry>
    val events: Flow<WakeDetectionEvent>            // includes preWakePcm (1.2 s) for STT handoff
    fun start(): Unit
    fun pushToTalk(phrase: String = "push_to_talk")
    fun process(samples: ShortArray, timestampMs: Long): List<WakeDetectionEvent>
    fun suspendForPrivacy(): Unit
    fun resume(): Unit
    override fun close()
}
```

**Developer checklist**

- Feed **echo-cancelled** mic frames only; if `BoseEchoCanceller` is bypassed, self-echo suppression degrades and the assistant can wake itself.
- Never persist ring contents; `WakeTrigger` carries samples in memory and zero-fills the snapshot copy after STT handoff.
- Template updates ship as signed assets with locale tag; recalibrate thresholds with 30 min of positive/negative room recordings before changing defaults.
- Keep the DSP path allocation-free (no boxing in `onMicFrame`; preallocated FFT twiddles and filter weights).
- Unit tests: synthetic 16-band log-mel golden vectors; ring wrap-around exactness (`19 200` samples); DTW band path cost vs brute force; hysteresis sequence; echo-reference suppression when assistant says “Hey Aura”; 24 h soak for trigger drift and memory.

---

## 4. On-Device Whisper / Sherpa-ONNX Streaming STT (`OfflineWhisperSttEngine`)

### 4.1 Dual-backend design on the 48 TOPS NPU

`OfflineWhisperSttEngine` runs entirely on the Snapdragon Reality Elite. It combines:

1. **Sherpa-ONNX streaming Zipformer transducer** for low-latency partials, endpointing signals and word-level timestamps while the user is still speaking.
2. **Whisper int8 encoder-decoder** (tiny/base/small tiers) re-decodes the committed utterance at endpoint for accurate final text, punctuation, casing and language ID (especially for the 9 languages and code-switching).

Both are exposed through the existing `LocalSttBridge`:

```kotlin
interface LocalSttBridge {
    val isAvailable: Boolean
    suspend fun transcribe(samples: ShortArray, sampleRate: Int, language: String): String
    fun release() {}
}
```

Wave 6 adds an optional streaming source (implemented by `OfflineWhisperSttEngine`) consumed directly by the orchestrator, while `transcribe()` remains the compatibility path for one-shot callers and tests.

### 4.2 Model tiers

| Tier id (`WhisperModelTier`) | Architecture | Params | Disk (Q5/int8) | Working RAM (est.) | Latency p50 (3 s utterance, NPU) | Languages | Recommended use |
| :--- | :--- | :---: | :---: | :---: | :---: | :--- | :--- |
| `TINY_Q5` | Whisper tiny: 4 enc / 4 dec layers, d=384, 6 heads | 39 M | 39 MB | ~200 MB | **38 ms** warmed incremental (tier planner estimate 45 ms) | Multilingual (9) | Default offline voice loop; matches the 129 ms waterfall. |
| `BASE_Q5` | Whisper base: 6 / 6 layers, d=512, 8 heads | 74 M | 74 MB | ~360 MB | 58 ms warmed (estimate 85 ms) | Multilingual (9) | Noisy rooms, longer dictation, interpreter source language. |
| `SMALL_Q5` | Whisper small: 12 / 12 layers, d=768, 12 heads | 244 M | 190 MB | ~800 MB | 110 ms warmed (estimate 180 ms) | Multilingual (9) | Highest accuracy offline (optional download on 16 GB units only). |
| `SHERPA_TRANSDUCER_STREAMING` | Streaming Sherpa-ONNX transducer + int8 ONNX | ~20–30 M | 65 MB | ~180 MB | partials every 80–160 ms; final ~22 ms | 9-language model packs | Streaming partial captions, early endpoint score, dictation stability. |

**Compute budget on 48 TOPS:** active voice work (KWS ≤ 0.2 TOPS, Whisper tiny/base ≤ 2–3.4 TOPS at 38/58 ms warmed, NeuTTS Mini 1 + DSP ≤ 3–4 TOPS equivalent) stays within **≤ 12 TOPS** and **≤ 1.5 GB RAM** total, leaving ≥ 36 TOPS and > 10 GB RAM for Blood XR worlds, 12+ spatial apps and rendering. Only `SMALL_Q5` on a 16 GB puck may raise peak speech working RAM near 1 GB; it is blocked when the thermal/battery governor reports `POWER_SAVE` or when `memoryClass` is below threshold.

Tier selection policy: default `TINY_Q5`; HUD settings allow `BASE_Q5`/`SMALL_Q5`; interpreter promotes source decode to `BASE_Q5` when installed; if NPU backend fails warm-up, fall back deterministically to CPU int8 with a single telemetry event and slower-tier latency budget (+35 ms).

### 4.3 Audio front-end: 16 kHz resampling & framing

Aura's `AudioRecord` requests `16_000 Hz` mono PCM16 directly (`VoiceCaptureConfig.sampleRate = 16_000`). When the hardware path delivers 48 kHz (e.g. certain DSP/Bluetooth routes), the engine resamples `48 kHz → 16 kHz` with an anti-aliased polyphase FIR decimator (`M/L = 1/3`):

```
Prototype low-pass h[n] (Kaiser window, 63 taps, cutoff 0.45·16000 = 7 200 Hz,
stopband ≥ 60 dB at 8 kHz alias edge)
y[m] = Σ_{k=0}^{K−1} h[k] · x[3m − k]
group delay = (K−1)/(2·48000) ≈ 0.65 ms
```

`AudioResampler16k` implements this polyphase filter (63 taps) for 48 kHz / 44.1 kHz / 24 kHz sources.

For arbitrary rates (44.1 kHz USB/BT), use rational `L/M` polyphase interpolation (`L = 160, M = 441` for 44.1→16 kHz) with the same prototype cutoff. Normalize PCM16 to float with `x[n] / 32768f`, then clamp to `[-1, 1]`.

**Internal frames:** 20 ms = 320 samples at 16 kHz; 10 ms = 160 samples for VAD features; streaming ONNX chunks of 80–160 ms with 64 ms lookahead (Zipformer `chunk=16, left=64` style). A 16 kHz utterance is zero-padded to 30 s maximum per pass; longer audio is windowed.

### 4.4 VAD energy/ZCR endpointing with 300 ms pre-roll

Every 20 ms frame (320 samples) computes:

```
E      = (1/N) · Σ x[n]²                      (mean square, N = 320)
rms    = sqrt(E)
dBFS   = 20 · log10(max(rms, 1e-6))
ZCR    = (1 / (N−1)) · Σ_{n=1}^{N−1} 1[ sign(x[n]) ≠ sign(x[n−1]) ]
```

Adaptive noise floor `F` (minimum-statistics tracker):

```
if frame is non-speech:  F ← 0.995·F + 0.005·rms      (slow rise)
if frame is speech:      F ← min(F, 0.999·F + 0.001·rms)  (slow fall, resets on long silence)
```

Speech decision (`EndpointerConfig` defaults; hysteresis + voice-band ZCR gate):

```
T_on  = max(3.5 · F, 0.012)          // energyThreshold = 0.012, noiseFloorMultiplier = 3.5
T_off = max(1.4 · F, 0.010)
speech_frame = (rms > (speech ? T_off : T_on)) && (ZCR < 0.40 || rms > 2.5·T_on)
```

- ZCR rejects steady high-frequency noise/hiss (ZCR > 0.40) while allowing unvoiced fricatives at high energy.
- **Onset confirm:** `minSpeechMs = 120` (6 frames) of sustained speech; then flush the **300 ms pre-roll** (`15 frames × 20 ms = 4 800 samples` at 16 kHz) so the initial consonant/word is never clipped.
- **Endpoint profiles (`EndpointingMode`):** `CONVERSATION` trailing silence **550 ms** (default); `FAST_COMMAND` **300 ms** silence + 100 ms min speech + 15 s cap; `LONG_DICTATION` **1 100 ms** silence + 140 ms min speech + 30 s cap. For the fast end-to-end profile, endpoint commit fires once the active profile's silence window elapses and the streaming hypothesis is final; the legacy `silenceHangoverMs = 650` (`AuraVoiceCapture`) remains a noisy-room fallback, reported as `endpointTailMs`.
- **Minimum speech:** `minSpeechMs = 120` (6 frames); shorter bursts are discarded as coughs/clicks.
- **Max utterance:** 15 s soft stop (fast command), 30 s hard stop with partial-result finalize.

### 4.5 Streaming decode, partial stability and final formatting

1. `SHERPA_TRANSDUCER_STREAMING` emits token hypotheses every 80–160 ms with `is_final` flags; tokens are mapped to stable/unstable text via longest-common-prefix stabilization (`stable = hypothesis` words that have not changed for 2 consecutive updates).
2. Partial text updates `VoiceTelemetry.partialTranscript` and the caption HUD at ≤ 20 Hz (UI throttled, STT not).
3. At endpoint, the active `WhisperModelTier` (`TINY_Q5` default) runs a final pass over the spliced utterance (`pre-roll + speech + 100 ms tail`) with the selected language or `language=auto`. It produces:
   - final text with punctuation/casing,
   - detected language tag mapped onto the 9-language set (`en`, `en-GB` preference, `de`, `es`, `fr`, `it`, `ja`, `ko`, `pt`, `zh`),
   - average token log-probability → `confidence ∈ [0,1]` (low confidence triggers local clarify/cloud fallback in NLU),
   - segment timestamps for journal SRT.
4. **CJK:** no word spaces; partial stability operates on Unicode code points; `SentenceStreamChunker` already handles `。！？，、：` boundaries.
5. **Hallucination guard:** reject/blank outputs that are pure punctuation, repeated loops (> 3 identical n-grams), or translations when language is locked; fallback to streaming hypothesis.

### 4.6 Window / streaming pipeline

```mermaid
flowchart LR
  MIC["16 kHz mic frames (20 ms)"] --> RES["Resampler 48k/44.1k -> 16k (if needed)"]
  RES --> VAD["Energy + ZCR VAD\n300 ms pre-roll ring (4 800 samples)"]
  VAD -->|"speech frames"| STREAM["Sherpa-ONNX streaming transducer\npartials + endpoint score"]
  VAD -->|"onset"| PREROLL["Flush pre-roll"]
  PREROLL --> STREAM
  STREAM -->|"endpoint commit (t0)"| WHISPER["Whisper TINY_Q5 / BASE_Q5 / SMALL_Q5\nfinal decode + language + timestamps"]
  STREAM -->|"stable partial (2 updates)"| HUD["VoiceTelemetry.partialTranscript"]
  WHISPER -->|"final text + confidence"| NLU["OfflineSpatialNluEngine / Planner"]
  WHISPER -->|"final text"| HUD
  WHISPER -->|"latency markers"| PROF["VoiceLatencyProfiler"]
```

### 4.7 Model manager, storage and privacy

```text
filesDir/stt/
├── tiny-q5/                encoder.onnx + decoder.onnx + tokens.txt (39 MB)
├── base-q5/                ... (74 MB)
├── small-q5/               ... (190 MB, optional 16 GB)
├── sherpa-transducer/      model.onnx + joiner.onnx + tokens.txt + lang packs (65 MB)
├── licenses/               model license notices
└── manifest.json           tier, sha256, backend (NPU/CPU), version, downloadedAt
```

- Downloads are explicit user actions, resume-capable, HTTPS-only from configured model hosts, verified with **SHA-256** and archive/SHA manifest. No credential is embedded; if a gated source requires a token, it is passed only in the header of that download request and never persisted (same rule as Hugging Face downloads in `VOICE_AND_OPENAI.md` §3.3).
- On-device NPU backend preference: Qualcomm QNN/NNAPI execution provider when available; ONNX Runtime CPU int8 fallback. Backend choice recorded in telemetry (`npu`/`cpu`) with no audio content.
- Audio input is processed in memory. Ring/pre-roll buffers are zero-filled after endpoint; no WAV/OGG file is written unless the user explicitly enables raw-audio retention for debugging (never on by default; not available in production builds).
- Offline guarantee: the engine performs zero network I/O; when Airplane Mode is active the orchestrator forces this engine as the only STT source even if a cloud bridge is installed.

### 4.8 API and developer guide

```kotlin
package com.bloodaura.voice.stt

enum class WhisperModelTier { TINY_Q5, BASE_Q5, SMALL_Q5, SHERPA_TRANSDUCER_STREAMING }

data class EndpointerConfig(
    val sampleRateHz: Int = 16_000,
    val frameSamples: Int = 320,              // 20 ms
    val minSpeechMs: Int = 120,
    val endpointSilenceMs: Int = 550,         // FAST_COMMAND: 300, LONG_DICTATION: 1100
    val preRollMs: Int = 300,                 // 4 800 samples
    val maxUtteranceMs: Int = 30_000,
    val energyThreshold: Float = 0.012f,
    val maxZeroCrossingRate: Float = 0.40f,
    val noiseFloorMultiplier: Float = 3.5f,
    val initialNoiseFloor: Float = 0.002f,
)

enum class EndpointingMode { FAST_COMMAND, CONVERSATION, LONG_DICTATION }

data class SttConfig(
    val sampleRate: Int = 16_000,
    val tier: WhisperModelTier = WhisperModelTier.TINY_Q5,
    val enableSherpaPartials: Boolean = true,
    val endpointer: EndpointerConfig = EndpointerConfig(),
    val partialDecodeIntervalMs: Long = 200L,
    val maxPartialHz: Int = 20,
    val languageHint: String? = null,
)

sealed interface SttEvent {
    data class Partial(val text: String, val stableChars: Int, val language: String) : SttEvent
    data class EndpointCommit(val endpointTailMs: Int, val preRollSamples: Int) : SttEvent
    data class Final(
        val text: String,
        val language: String,
        val confidence: Float,
        val timestamps: List<SttWordTiming>,
    ) : SttEvent
    data class Error(val code: String, val recoverable: Boolean) : SttEvent
}

class OfflineWhisperSttEngine(
    private val config: SttConfig,
    private val modelManager: SttModelManager,
) : LocalSttBridge, Closeable {
    val state: StateFlow<OfflineSttState>
    val events: Flow<SttEvent>
    fun load(tier: WhisperModelTier, languageHint: String? = null): Result<Unit>
    fun startStreaming(languageHint: String? = config.languageHint): Unit
    fun feedPcm16(samples: ShortArray, sampleRate: Int = 16_000)
    fun commitEndpoint()                       // external trigger from wake/barge-in
    override suspend fun transcribe(samples: ShortArray, sampleRate: Int, language: String): String
    override fun release()
}
```

**Tests:** resampler SNR/alias rejection (48 kHz tone above 8 kHz must be attenuated ≥ 60 dB); VAD pre-roll includes first consonant of a test utterance; endpoint timing on voiced/unvoiced/white-noise fixtures across `FAST_COMMAND`/`CONVERSATION`/`LONG_DICTATION`; streaming partial stability on repeated words; 9-language language-ID fixtures; model verification rejects corrupted file; memory ceiling enforced for `SMALL_Q5`; zero network calls when offline.

---

## 5. Bose Open-Ear Echo Cancellation & Full-Duplex Barge-In (`BoseEchoCanceller`)

### 5.1 Why open-ear needs aggressive AEC

XREAL Aura's **Bose open-ear EQ spatial speakers** do not seal the ear canal. The 4-mic array therefore picks up TTS at substantial level (often only 6–15 dB below speech), with room reflections and head-shadow coloration. Without echo control:

- wake-word and STT would hear the assistant's own voice,
- barge-in would be impossible or dangerously false-triggered,
- interpreter A→B output would be re-captured as a new utterance.

`BoseEchoCanceller` (file `BoseEchoCanceller.kt`, class `com.bloodaura.core.audio.BoseNlmsEchoCanceller`) sits between the mic array and every consumer (wake word, STT, interpreter, barge-in detector, dictation). It receives the exact playback reference from `NeuTtsAudioPlayer` before the speaker path and uses a **128-tap NLMS adaptive filter** with **Geigel double-talk freeze** and residual echo suppression. Default processing runs on the 24 kHz Bose playback path; the 16 kHz control path is a downsampled view of the same echo reference and residual.

### 5.2 Signal model and delay alignment

```
far-end / reference:  x[n]  (24 kHz speaker reference from NeuTtsAudioPlayer)
echo path:            h[n], length L = 128 taps (128/24000 = 5.33 ms acoustic tail)
mic signal:           d[n] = (h * x)[n] + v[n] + s[n]
                      v[n] = ambient noise, s[n] = near-end user speech
predicted echo:       ŷ[n] = w[n]^T x_vec[n],   x_vec[n] = [x[n], x[n−1], ..., x[n−127]]
error / cleaned mic:  e[n] = d[n] − ŷ[n]
```

The speaker→mic acoustic delay includes the playback pipeline latency (AudioTrack buffer, spatial HRTF processing, Bluetooth/XR sink: roughly 10–40 ms). Callers align the reference with the playback path before filtering (or use the reference-aligned pipeline delay) so the 128-tap filter models the direct temple-to-mic path plus early open-ear spill/reflections around the aligned reference. Re-lock alignment only when ERLE degrades during far-end-only frames to avoid double-talk misalignment.

### 5.3 128-tap NLMS update mathematics

```
L = 128 taps, sample rate Fs = 24 000 Hz (taps span 5.33 ms)
x_energy[n] = Σ_{k=0}^{L-1} x[n−k]²
scale[n]    = μ / (δ + x_energy[n])          μ = 0.5 (valid range 0.05..0.8), δ = 1e-6
w[n+1]      = (1 − λ) · w[n] + scale[n] · e[n] · x_vec[n]   (λ = 1e-6 leakage)
e[n]        = d[n] − w[n]^T x_vec[n]
```

- **Cost:** `2L = 256` MACs per sample × 24 kHz ≈ 6.1 M MAC/s, trivial for the audio DSP; implemented in fixed-size float arrays with no per-frame allocation.
- **Double-talk freeze (Geigel + correlation):** compare the mic sample to the peak reference over the filter span:

```
geigel_peak[n] = max_{k=0..L-1} |x[n−k]|               (sliding max queue)
double_talk[n] = |d[n]| > κ · geigel_peak[n]           κ = 0.5  (≈ 6 dB headroom)
                 OR normalized mic/echo-estimate correlation < 0.85
                 OR near_end VAD active (energy + ZCR gate)
if double_talk: freeze w (no adaptation) for this sample and for 10 ms after
```

  During freeze the filter continues producing `e[n]` (so user speech passes through cleanly) but weights are not perturbed by near-end speech — preventing divergence/filter-bias that would otherwise cause howling or lost barge-in.
- **Divergence guard:** sanitize non-finite samples; clamp per-tap `|w[k]| ≤ 16`, clamp `e[n]` to `[-1,1]`, and reset filter/meters on NaN/Inf or overflow instead of propagating. If the echo path changes drastically (head movement, removal of glasses), the guard triggers rapid re-adaptation.

### 5.4 ERLE, residual echo suppression and full-duplex barge-in

**ERLE** measured with a smoothed power meter (default 150 ms time constant; `erleDb` = smoothed, `cumulativeErleDb` = since reset):

```
ERLE[n] = 10 · log10( micPower / residualPower ),     target ≥ 15 dB steady state
design target: converge < 100 ms with speech-like reference; > 25 dB on lab fixture
```

If ERLE dips below 15 dB while far-end is active and no double-talk is present, apply a mild residual echo suppressor (spectral or soft gain `g = max(g_min, 1 − α·R̂)` with comfort noise) only inside the wake/STT front-end; barge-in detection uses the residual stream so real near-end speech is never eaten.

**Barge-in detector** (`BargeInDetector`, runs continuously while `VoiceState.SPEAKING`, 24 kHz, 10 ms frames; residual energy threshold `-42 dBFS`, `minSpeechMs = 80 ms`, release `120 ms` with `6 dB` hysteresis; the 16 kHz `AuraVoiceCapture` control path also accepts `bargeInThresholdRms = 0.100f` for 2 consecutive 20 ms frames):

```
barge_in_energy_db = 10 · log10( mean(e[n]²) + eps ) over 10 ms frame
threshold_db       = -42 dBFS (default) or adaptive noise floor + margin
barge_in           = residual above threshold for ≥ 80 ms AND not far-end-only
release            = 120 ms below threshold − 6 dB hysteresis
```

On trigger, the echo canceller emits `BargeInTrigger` and invokes the orchestrator's existing `bargeIn()` path:

1. Set native generation cancel flag (`on_audio` returns `0` on the next chunk).
2. Cancel the in-flight `OpenAiSpatialClient` call/job and active multi-tool turn.
3. `NeuTtsEngine.stopAndFlush()` → `NeuTtsAudioPlayer.stopAndFlush()` (`pause()` + `flush()`), recording `lastFlushLatencyMicros`.
4. Mute spatial queue tail, clear assistant caption/active word index, transition `SPEAKING → LISTENING`.
5. Seed the new utterance buffer with pre-roll so the user's first word is not lost, and keep the mic stream running (no restart gap).

```mermaid
sequenceDiagram
  participant U as User (near-end)
  participant M as 4-mic array
  participant A as BoseEchoCanceller
  participant O as Orchestrator
  participant C as OpenAiSpatialClient
  participant T as NeuTtsEngine / AudioPlayer
  U->>M: "Wait, open Maps instead"
  M->>A: mic frame d[n]
  T-->>A: playback reference x[n]
  A->>A: e[n] = d[n] - w^T x; Geigel freeze; 2 frames > threshold
  A-->>O: BargeInEvent(preRoll)
  par Cancel everything under 10 ms
    O->>C: cancelCurrentRequest()
    O->>T: stopAndFlush() (native flag + AudioTrack pause/flush)
    T-->>A: tail muted, echo reference cleared
  end
  O->>O: state = LISTENING, clear captions
  O->>O: seed utterance buffer with pre-roll + barge audio
  A->>O: echo-cancelled frames continue into STT
```

**Flush latency budget (<10 ms):**

| Step | Budget |
| :--- | :---: |
| Barge-in event → orchestrator handler | 0.5 ms |
| Native cancel flag observed by `on_audio` / synthesis thread | 1–2 ms |
| `AudioTrack.pause()` + `flush()` | 2–4 ms |
| Spatial queue/player tail silence + echo ref clear | 1 ms |
| State/caption reset + STT seed | 0.5 ms |
| **Total measured (`lastFlushLatencyMicros` p99)** | **< 10 ms** |

### 5.5 API, metrics and tests

```kotlin
package com.bloodaura.core.audio

data class EchoCancellerConfig(
    val sampleRateHz: Float = 24_000f,
    val filterLength: Int = 128,            // 5.33 ms acoustic tail at 24 kHz
    val mu: Float = 0.5f,                   // valid 0.05..0.8
    val epsilon: Float = 1e-6f,
    val leakage: Float = 1e-6f,             // valid 0..0.1
    val doubleTalkDetectionEnabled: Boolean = true,
    val geigelThreshold: Float = 0.5f,
    val correlationThreshold: Float = 0.85f,
    val doubleTalkHoldMs: Float = 10f,
    val erleSmoothingMs: Float = 150f,
    val maxWeightMagnitude: Float = 16f,
)

// Barge-in detector defaults (BargeInConfig):
// sampleRateHz=24_000f, residualThresholdDb=-42f, minSpeechMs=80f,
// frameMs=10f, releaseMs=120f, releaseHysteresisDb=6f

// BoseNlmsEchoCanceller (in BoseEchoCanceller.kt):
//   processSample(micSample: Float, refSample: Float): Float
//   processBlock(mic: FloatArray, ref: FloatArray, out: FloatArray, count: Int)
//   fun reset(); val erleDb: Float; val cumulativeErleDb: Float; val nearEndSpeechActive: Boolean
//   BargeInDetector -> BargeInTrigger(frameIndex, residualDb, timestampMs)

data class EchoMetrics(
    val erleDb: Float,
    val cumulativeErleDb: Float,
    val convergenceMs: Int,
    val doubleTalkRatio: Float,
    val bargeInCount: Long,
    val falseBargeInCount: Long,
    val lastFlushLatencyMicros: Long,
    val delayEstimateSamples: Int,
)

// Orchestrator-facing adapter keeps the subsystem name BoseEchoCanceller:
class BoseEchoCanceller(
    private val nlms: BoseNlmsEchoCanceller = BoseNlmsEchoCanceller(),
    private val bargeIn: BargeInDetector = BargeInDetector(),
) : Closeable {
    fun process(micFrame: ShortArray, playbackRef24k: FloatArray?): FloatArray
    fun onBargeIn(handler: (BargeInEvent) -> Unit)
    fun metrics(): EchoMetrics
    fun reset()
    override fun close()
}
```

**Tests:** synthetic echo with 128-tap RIR → ERLE ≥ 15 dB; double-talk sequence freezes weights (weight delta = 0 during freeze) and preserves near-end speech; artificial 30 ms pipeline delay is aligned and cancelled; open-ear loudspeaker feedback fixture does not false-barge during TTS; barge-in flushes in < 10 ms including native cancel and `stopAndFlush`; `AuraVoiceCapture` `enableEchoCancellation = true` remains required and is not replaced by platform AEC alone; no audio retained in metrics.

---

## 6. 100% Offline 24-Command Spatial NLU (`OfflineSpatialNluEngine`)

### 6.1 Scope and guarantees

`OfflineSpatialNluEngine` is a deterministic, on-device grammar + entity/slot parser that maps spoken/STT text (any of the 9 languages) to **all 24 protocol commands**, including compound utterances, with zero network access. It never invents command names, never emits parameters outside the JSON schema, and never executes a command without a valid `AuraCommand` decoded through `AuraProtocolCodec`.

- **Latency budget:** ≤ 6 ms p50 for a 1–3 command utterance on CPU (target stage 4 in offline waterfall).
- **Supported utterances:** direct protocol operations, mode switches, hardware/dimming/brightness/refresh, media transport, audio/EQ, Blood XR world launch and scene mutation, gaming profile, voice persona/clone, snapshots, recenter, hand rays/touchpad, themes, window list, capture.
- **Multilingual:** 9 language packs (`en` + `en-GB`, `de`, `es`, `fr`, `it`, `ja`, `ko`, `pt`, `zh`) with English aliases always accepted as fallback in any language.
- **Not supported locally (by design):** open-ended web/knowledge questions, arbitrary uninstalled app discovery, multi-paragraph reasoning, free-form code generation, intent outside the 24 commands. Those delegate to the cloud planner when online (see §6.6).

### 6.2 Pipeline

```mermaid
flowchart TD
  TXT["Final STT text + language + confidence"] --> NORM["Normalize: NFKC, casefold,\npunctuation, number words -> digits,\nlocale decimal/thousands"]
  NORM --> SPLIT["Compound splitter:\nconjunction-aware, URL/app-name protected"]
  SPLIT --> C1["Clause 1"]
  SPLIT --> C2["Clause 2..N"]
  C1 --> INTENT["Intent matcher (24 command grammars +\nsynonyms, verb-object patterns)"]
  C2 --> INTENT
  INTENT --> SLOTS["Slot extractor:\nenums, numbers, units, windows, apps, URLs, colors"]
  SLOTS --> VALID["Schema validation vs\naura_commands.json + state lookup"]
  VALID --> CONF{"Confidence gate\nc >= 0.72 and required slots?\nrange valid?"}
  CONF -->|"yes"| EXEC["AuraCommand list (ordered)"]
  CONF -->|"missing slot, c >= 0.45"| CLARIFY["Clarify local question\n(one slot, localized)"]
  CONF -->|"no / out-of-domain / >4 clauses"| FALLBACK["FallbackDecision -> cloud planner\n(only if online; else offline refusal)"]
  EXEC --> BUS["AuraCommandBus.dispatch (in order)"]
  CLARIFY --> HUD["HUD caption / TTS prompt"]
  FALLBACK --> HUD2["OfflineBoundaryNotice\n(no network when Airplane Mode)"]
```

### 6.3 Compound multi-command splitting

1. **Protect spans first:** URLs (`https://…`, `www.…`, domain-like tokens), quoted text, installed-app display names containing conjunctions (e.g., “Rock and Roll”), and multi-word enum values are masked with placeholders before split detection.
2. **Split at explicit sequencing markers** in any of the 9 languages: English `then`, `and then`, `after that`, `, and`; German `und dann`, `danach`; Spanish `y luego`, `después`, `y`; French `et puis`, `ensuite`, `et`; Italian `e poi`, `poi`; Portuguese `e depois`, `depois`; Japanese `そして`, `次に`, `、`; Korean `그리고`, `다음에`; Chinese `然后`, `接着`, `，`, `和`. A bare “and”/“y”/“et” splits only if both sides parse as commands or the second clause starts with a known imperative verb.
3. **Ellipsis resolution:** a follow-on clause inherits the previous command's domain/context where unambiguous (“open YouTube on the left and Spotify on the right” → two `open_app` calls with `slot=left` and `slot=right`; “dim to five and brightness to eighty” → `set_electrochromic_dimming(level=5)` + `set_display_brightness(percent=80)`).
4. **Limit:** up to **4 clauses** parsed locally. More than 4 → cloud planner (online) or local clarification asking to split (offline).
5. **Ordering:** commands execute in spoken order; each retains its own confirmation/undo classification (see §9.3). If clause 3 is high-risk, the executor pauses before clause 3 to ask for confirmation instead of silently continuing.

Example:

```text
Input:  "open YouTube on the left, then switch to cinema mode and dim to five"
Output:
  1. open_app(target="YouTube", kind="android_app"?, slot="left")
  2. switch_mode(mode="imax_cinema")
  3. set_electrochromic_dimming(level=5)
```

(Optional fields are omitted when not specified so the bus/workspace defaults apply.)

### 6.4 Slot extraction and validation

| Slot type | Extraction method | Validation |
| :--- | :--- | :--- |
| Enums (`mode`, `layout`, `slot`, `kind`, `action`, `eqPreset`, `backdrop`, `preset`, `anchorMode`, `palmMenuHand`, `puckTouchpadMode`) | Alias dictionary + normalized fuzzy match (Damerau-Levenshtein ≤ 2 or token containment) per language | Must be exact wire value in `aura_commands.json`; synonyms map to one wire value. |
| Integers with ranges (`level` 0–5, `hz` 72/90/120, `percent` 5–100, `volumePercent` 0–100) | Word-to-number for 9 languages, digit tokens, “half”, “max”, “min”, percent/Hz/level units | Clamp only where protocol says safe? **No silent clamp out of range** — out-of-range asks clarification or rejects. `hz` must be one of `[72,90,120]`. |
| Floats and bounds (`widthMeters` 0.35–4.0, `aspectRatio` 0.5–3.2, `curveDeg` 0–60, `radiusMeters` 1.0–4.5, `scale` 0.4–3.0, `gridIntensity` 0–1, `borderGlow` 0–1, `panelOpacity` 0.4–1.0, `speechRate` 0.75–1.5, `seconds`) | Decimal words, locale separators, unit words (`meters`, `degrees`, `percent`) | Range check against schema; reject/ask on violation. |
| Boolean (`auto`, `closeAll`, `immersive`, `mute`, `spatialAnchorAudio`, `ambientParticles`, `dpInEnabled`, `lowLatencyMode`, `fpsOverlay`, `crosshairHud`, `spatialCaptions`, `includePinned`, `raysVisible`, `accentColorHex` presence) | Positive/negative words per language; enum alternatives (“panoramic” implies arrange layout, “mute” implies `mute=true`, “off”/“aus”/“desactivado” etc.) | Coerce only explicit polarity; ambiguous → clarify. |
| Window reference (`windowId`, `titleMatch`) | Deictic + live `AuraWorkspaceState`: “this/that window”, “the focused one”, ordinal (“second window”), title fuzzy match against open windows, exact id | Resolve deictic at execution time using current focus; if multiple matches → clarify or target focused window only when “this”/“focused” explicitly said. |
| `target` (`open_app`) | Installed app index/alias (YouTube, Maps, Chrome, …), package name pattern, URL/domain (`youtube.com`), `dp_in`, Blood XR world slug | http/https URLs only; never `file:`, `content:`, `javascript:`, or shell schemes. Unknown target allowed as search/launch string only if syntactically safe; otherwise cloud fallback. |
| `worldId` | Known slugs + aliases (`aura-hub`, `blood-hunt`, `veinshot`, `mechanic-vr`, `bloodmart`, `hold-my-beer`) | Lowercase slug `[a-z0-9-]+`; unknown slug → cloud fallback/ask. |
| `windowId` for `move_resize_window`/`pin_window` | Must resolve from current window list | Required; never fabricate IDs. |
| `x`, `y`, `z`, `accentColorHex`, snapshot `name`, clone `voiceName`, `voiceId`, `language`, `titleMatch` | Free text with normalization | `accentColorHex` matches `#[0-9A-Fa-f]{6}`; `language` ∈ `{en,en-GB,fr,de,es,pt,it,ko,zh,ja}`; voiceId must exist in `NeuTtsCatalog` or cloned-voice list; snapshot/clone names length-limited and trimmed. |

Number words support includes English “zero…twenty/ninety/hundred”, German “null…zwanzig/hundert”, Spanish “cero…veinte/cien”, French “zéro…vingt/cent”, Italian “zero…venti/cento”, Portuguese “zero…vinte/cem”, Japanese counters (`一`…`十`, `百`), Korean Sino-Korean (`일`…`십`, `백`), Chinese (`零`…`十`, `百`). Decimal separators follow locale (`3,5` in `de`/`fr`/`es`/`pt`/`it`; `3.5` in `en`/`ja`/`ko`/`zh`) normalized to float.

### 6.5 Confidence and clarification

```
confidence = intent_score × slot_coverage × validation_factor
intent_score       = 1.0 exact alias match; 0.85 synonym/pattern; 0.6 fuzzy
slot_coverage      = matched_required_slots / required_slots  (optional slots add up to +0.05 bonus)
validation_factor  = 1.0 if all values in schema; 0.5 if correctable (e.g. unknown enum close match); 0 if invalid
```

- `confidence ≥ 0.72` and all required slots valid → `ExecuteOffline(commands, confidence)`.
- `0.45 ≤ confidence < 0.72`, or all intents agree but one required slot missing → `Clarify(questionKey, missingSlot, localizedText)`. Example: “Open it” → “Which app should I open?”.
- `< 0.45`, ambiguous multi-intent, unknown intent, > 4 clauses, unknown world/app requiring discovery, or knowledge question → `DelegateToCloud(reason)` when online; when offline → `RejectOffline(reasonKey)` with localized spoken/caption message (“I can do that when we're back online; offline I can control your workspace, media, audio, and modes.”). **No socket is attempted in Airplane Mode or offline lock.** 
- Never “guess and execute” destructive actions on low confidence.

### 6.6 Complete 24-command reference (offline NLU mapping)

| # | Command | Category | Required / key optional slots | Example utterance | Offline tier | Confirmation gate | Undo |
| :---: | :--- | :--- | :--- | :--- | :---: | :---: | :---: |
| 1 | `open_app` | windows | `target`; `kind`, `slot`, `widthMeters`, `aspectRatio`, `curveDeg` | “Open YouTube on the left” | Local | Low | ✓ close/remove |
| 2 | `close_app` | windows | `windowId` / `titleMatch` / `closeAll` | “Close the focused window” · “Close all unpinned” | Local | Medium; `closeAll=true` high | ✓ restore pre-state |
| 3 | `focus_window` | windows | `windowId` / `titleMatch` | “Focus Mail” | Local | Low | ✓ previous focus |
| 4 | `arrange_workspace` | layout | `layout`; `radiusMeters`, `curvatureDeg` | “Arrange a tiered wall at 2.4 meters” | Local | Medium | ✓ previous layout/poses |
| 5 | `move_resize_window` | windows | `windowId`; `x`, `y`, `z`, `scale`, `curveDeg` | “Make this window bigger and curve 30 degrees” | Local | Low | ✓ previous pose/scale |
| 6 | `pin_window` | windows | `windowId`, `anchorMode` | “Pin this window to world 6DoF” | Local | Low | ✓ previous anchor |
| 7 | `switch_mode` | workspace | `mode` | “Switch to IMAX Cinema” | Local | Medium | ✓ previous mode + dim/refresh |
| 8 | `set_electrochromic_dimming` | hardware | `level` 0–5 / `auto` | “Set dimming to 5” · “Auto dimming on” | Local | Low | ✓ previous level/auto |
| 9 | `set_refresh_rate` | hardware | `hz` ∈ {72,90,120} | “Set refresh rate to 120 hertz” | Local | Low | ✓ previous Hz |
| 10 | `set_display_brightness` | hardware | `percent` 5–100 | “Brightness to eighty percent” | Local | Low | ✓ previous percent |
| 11 | `media_control` | media | `action`; `seconds` | “Pause” · “Skip forward 10 seconds” | Local | Low (play/pause low; others medium) | ✓ previous playback state |
| 12 | `audio_control` | audio | any of `volumePercent`, `mute`, `eqPreset`, `spatialAnchorAudio` | “Mute” · “Bose spatial EQ, volume 60” | Local | Low (unmute low) | ✓ previous audio state |
| 13 | `launch_blood_xr_world` | blood_xr | `worldId`; `immersive` | “Launch Veinshot, full immersion” | Local (known worlds) | Medium; immersive high | Partial (close/return hub) |
| 14 | `mutate_xr_scene` | blood_xr | any of `accentColorHex`, `gridIntensity`, `ambientParticles`, `backdrop` | “Make the grid subtle and use crimson nebula” | Local | Low | ✓ previous scene fields |
| 15 | `gaming_profile` | gaming | any of `dpInEnabled`, `lowLatencyMode`, `fpsOverlay`, `crosshairHud` | “Turn on low latency mode and the FPS overlay” | Local | Low; `dpInEnabled` toggling medium | ✓ previous gaming config |
| 16 | `set_voice_persona` | voice | any of `voiceId`, `language`, `speechRate`, `spatialCaptions` | “Use Camille in French at 1.1 speed” | Local (known voices/languages) | Low | ✓ previous persona |
| 17 | `start_voice_clone` | voice | `voiceName`; `language` | “Clone my voice as Office” | Local | **High** (5–8 s recording begins) | Irreversible (delete clone manually) |
| 18 | `save_workspace_snapshot` | workspace | `name` | “Save this workspace as Work” | Local | Low; overwrite existing name high | ✓ (overwrite restores old snapshot) |
| 19 | `load_workspace_snapshot` | workspace | `name` | “Restore Work” | Local (existing names) | **High** (replaces current layout, offers undo) | ✓ previous layout/state |
| 20 | `recenter_space` | hardware | `includePinned` | “Recenter everything including pinned” | Local | Low | Best-effort (world origin not fully reversible) |
| 21 | `toggle_hand_rays` | input | any of `raysVisible`, `palmMenuHand`, `puckTouchpadMode` | “Show hand rays, palm menu on the right” | Local | Low | ✓ previous input config |
| 22 | `customize_theme` | ui | any of `preset`, `borderGlow`, `panelOpacity` | “Use prism cyan, border glow forty percent” | Local | Low | ✓ previous theme |
| 23 | `list_open_windows` | windows | none | “What's open?” | Local | Low (read-only) | N/A |
| 24 | `capture_spatial_moment` | hardware | `kind` ∈ {`photo`, `clip_15s`} | “Take a spatial photo” · “Record a 15 second clip” | Local | **High** (camera privacy LED, capture) | Irreversible (delete in gallery) |

### 6.7 Automatic cloud fallback boundary

| Condition | Offline result | Online result |
| :--- | :--- | :--- |
| Known command, all required slots valid, confidence ≥ 0.72 | Execute locally via `AuraCommandBus` | Local fast path preferred unless user explicitly addresses assistant for conversation |
| Missing one required slot, confidence ≥ 0.45 | Local one-slot clarification | Same local clarification (no cloud round-trip) |
| Out-of-domain (weather, news, knowledge, web search, writing, code explanation) | `RejectOffline` with localized capability message | `DelegateToCloud(reason=OUT_OF_DOMAIN)` |
| Unknown app/world/target needing installed-app or web discovery | `RejectOffline` (or `Clarify` if ambiguous) | `DelegateToCloud(reason=UNKNOWN_ENTITY)` |
| > 4 clauses or multi-sentence reasoning | Local asks to split | `DelegateToCloud(reason=COMPLEX_MULTI_STEP)` |
| Low STT confidence (< 0.45) | `Clarify` (“Did you mean …?”) or reject | `DelegateToCloud(reason=LOW_STT_CONFIDENCE)` if online and permitted |
| Free-form parameter (creative name, arbitrary URL) | Accept safe free text if schema allows; else reject | Cloud planner fills schema-validated tool args |
| Offline mode flag / Airplane Mode / circuit breaker OPEN | **Never delegate; never open socket** | Planner runs offline fast path / degradation |

Boundary contract: `OfflineSpatialNluEngine.decide(...)` returns a sealed `NluDecision` (`ExecuteOffline`, `Clarify`, `DelegateToCloud`, `RejectOffline`) consumed by `AgenticWorkflowPlanner` or `VoiceToVoiceOrchestrator`. The planner enforces confirmation gates and transaction undo for both local and cloud commands.

### 6.8 API and developer guide

```kotlin
package com.bloodaura.voice.nlu

data class NluRequest(
    val text: String,
    val language: String,
    val sttConfidence: Float,
    val allowCloudFallback: Boolean,
    val workspace: com.bloodaura.core.protocol.AuraWorkspaceState,
    val installedApps: List<AppAlias> = emptyList(),
    val clonedVoiceIds: Set<String> = emptySet(),
)

sealed interface NluDecision {
    data class ExecuteOffline(
        val commands: List<com.bloodaura.core.protocol.AuraCommand>,
        val confidence: Float,
        val compound: Boolean,
    ) : NluDecision
    data class Clarify(val questionKey: String, val missingSlot: String?, val prompt: String) : NluDecision
    data class DelegateToCloud(val reason: String, val originalText: String) : NluDecision
    data class RejectOffline(val reasonKey: String, val message: String) : NluDecision
}

class OfflineSpatialNluEngine(
    private val languagePacks: List<NluLanguagePack> = NluLanguagePack.builtInNine(),
    private val maxCompoundClauses: Int = 4,
) {
    fun decide(request: NluRequest): NluDecision
    fun extractSlots(commandName: String, text: String, language: String): Map<String, String>
}
```

**Developer checklist**

- Every grammar rule is data (locale YAML/JSON compiled to immutable tables); no network fetch at runtime.
- Every emitted command must pass `AuraProtocolCodec` round-trip; enforce with parameterized tests over all 24 commands and all 5 modes.
- Never allow a deictic window reference to be resolved from untrusted text inside app content; resolution uses only `AuraWorkspaceState` IDs/titles.
- Localization: add all 9 language packs; missing alias falls back to English patterns; never translate wire enum values in output.
- Fuzz tests: random compound separators, out-of-range numbers, malformed URLs, Unicode confusables, injection attempts (`;`, command separators, quotes) → parser either produces schema-valid command or rejects, never partially constructs command.

---

## 7. 9-Language Face-to-Face Interpreter (`BilingualInterpreterEngine`)

### 7.1 User experience

Two people face each other — Person A and Person B — while one wears XREAL Aura. The glasses listen through the 4-mic beamforming array, detect which of the **9 languages** is being spoken and in which direction, translate, and speak the translation aloud in the listener's language through the **Bose open-ear spatial speakers** using a **native NeuTTS Mini 1 voice** for that language. Simultaneously, both speakers see additive-optics dual subtitle panels (original + translation + romanization for Japanese/Korean/Chinese) inside the central comfort cone.

No manual language selection is required: auto-direction detection locks the pair (e.g., English ↔ Japanese) from the first two utterances, or the user can say “Interpret English to French” / “通訳: 日本語と英語” to pin a pair. The engine works fully offline with on-device STT, on-device NMT (if installed) or phrasebook fallback; when online and permitted it can route translation to the cloud model.

### 7.2 The 9 languages and NeuTTS native voice routing

Each language maps to a default stock voice and alternates across the **22 stock voices**. English uses `en` or `en-GB` (British number/date reading) with the same English voices.

| Language | Code(s) | STT locale tag | Default NeuTTS voice | Alternate stock voices | Romanization for dual subtitles |
| :--- | :--- | :--- | :--- | :--- | :--- |
| English | `en`, `en-GB` | `en-US`, `en-GB` | `amelia` (`en`), `oscar` (`en-GB`) | `oscar` (M) / `amelia` (F) | Not needed (Latin script) |
| German | `de` | `de-DE` | `jonas` (M) | `lena` (F), `felix` (M) | Not needed |
| Spanish | `es` | `es-ES` | `lucia` (F) | `carmen` (F), `diego` (M) | Not needed |
| French | `fr` | `fr-FR` | `camille` (F) | `chloe` (F), `louis` (M) | Not needed |
| Italian | `it` | `it-IT` | `giulia` (F) | `marco` (M) | Not needed |
| Japanese | `ja` | `ja-JP` | `haruka` (F) | `kenji` (M) | Hepburn romaji (`Tōkyō`, `Arigatō`) |
| Korean | `ko` | `ko-KR` | `minji` (F) | `junho` (M) | Revised Romanization (`Annyeonghaseyo`) |
| Portuguese | `pt` | `pt-BR` | `rafael` (M) | `beatriz` (F) | Not needed |
| Chinese | `zh` | `zh-CN` | `wei` (M) | `mei` (F), `hao` (M) | Hanyu Pinyin with tone marks (`Nǐ hǎo`) |

Rules:

- **Voice routing:** translation into language `L_target` always selects a voice whose `language` matches `L_target` (cloned voice used only if its `.meta.json` language matches or user explicitly overrides with a warning). If the user selected a cloned voice for their own language, the other language still uses that language's native stock voice so both sides remain intelligible.
- **Japanese dictionary gate:** `ja` requires the `japanese/` MeCab-style dictionary (`char.bin`, `matrix.bin`, `sys.dic`, `unk.dic`, `*.def`) in `filesDir/neutts/japanese/`. If missing, `BilingualInterpreterEngine` shows a clear additive subtitle + spoken notice and disables `ja` audio output (still offers text subtitles). `set_voice_persona` for `ja` follows the same guard.
- **English variants:** `en-GB` uses English voice(s) with language tag `en-GB` and the `oscar` British default for British number/date reading (e.g., `24/12` → “the twenty-fourth of December”); `en` uses `amelia` and US reading. `en-GB` is a regional reading mode, not a tenth language. The `InterpreterLanguages` catalogue is the authoritative mapping.
- **Locale pronunciation:** `NeuTtsPronunciationLexicon` (section 8.3) feeds brand terms through each language's override table before synthesis.
- **Fallback synth:** if `libneutts.aar` is absent, the deterministic fallback synthesizer still runs with word timings; HUD marks “Fallback synth” as in `NeuTtsEngineState.Ready.usingFallback`.

### 7.3 Auto-direction detection

```text
Per VAD segment (fast endpoint + 300 ms pre-roll):
  1. Language ID = Whisper LID (or streaming classifier) → softmax p(L) over 9 languages
     + script prior: Hangul → ko; Kana → ja; Han → zh/ja (disambiguate via LID);
       Cyrillic not in set; Latin → en/de/es/fr/it/pt/pt-BR;
     + lexicon prior: function words / diacritics (e.g. "der/die/und", "que/por", "le/les", "ção")
  2. Cue routing:
       if top language == pair.A.language (and score ≥ 0.55): speaker = A
       else if top language == pair.B.language (and score ≥ 0.55): speaker = B
       else if single-language unlocked mode: candidate new pair
       else mark "ambiguous" and use turn cues
  3. Turn cues when ambiguous:
       - 4-mic DOA azimuth (A vs B face-side sector) + last speaker run length
       - turn parity: after A speaks, next utterance with ≥ 60% chance of B is B
       - hysteresis: flip direction only after 2 consecutive utterances or Δmargin ≥ 0.15
  4. If utterance is same language as listener: transcribe only (no translation,
     no spoken repeat) and show normal caption.
```

Pair locking state:

- **Unpinned:** first utterance with confident language `X` sets provisional A=`X`; next utterance in confident language `Y ≠ X` sets B=`Y` and locks the pair `X↔Y` for the session (or until “switch languages / new interpreter session”).
- **Pinned:** explicit phrase (“interpret English to Japanese”) or HUD selection sets `A`, `B`; utterances in neither language are transcribed as crosstalk captions and not routed aloud.
- **Shared language:** if both speakers use the same language, state is pass-through transcription; interpreter voice playback stays muted.
- **Direction state machine:**

```mermaid
stateDiagram-v2
  [*] --> Idle
  Idle --> Listening: Start interpreter (pin or auto)
  Listening --> Detecting: VAD speech segment
  Detecting --> Listening: ambiguous / noise -> ask or show partial
  Detecting --> Transcribing: language matches A or B
  Transcribing --> Translating: final source text
  Translating --> Speaking: translation ready in target language
  Speaking --> Listening: TTS completed (duplex gated)
  Speaking --> Listening: barge-in / user interrupts (BoseEchoCanceller flush <10 ms)
  Translating --> Listening: offline model missing -> phrasebook or caption-only
  Listening --> Idle: Stop interpreter / timeout 60 s
```

### 7.4 Translation and latency

- **Primary (offline):** quantized on-device multilingual NMT model (int8, downloaded with SHA-256 like STT tiers, ~180–350 MB depending on tier) supporting all 72 ordered pairs among the 9 languages plus en-GB reading overrides; fallback to an on-device phrasebook/index for travel basics when the NMT model is not installed, clearly badged “Phrasebook only”.
- **Cloud (optional when online):** text-only translation via the authenticated Responses API with a strict JSON/schema instruction. Audio/PCM of the conversation is never uploaded for interpreter translation; only the source text segment is sent when cloud mode is enabled. Airplane Mode forces local only.
- **Latency budget (offline, after endpoint commit, 5-word utterance):**

| Stage | Budget (ms) |
| :--- | :---: |
| Wake/direction gate + wall-clock cue (if already in interpreter, 0) | 8 |
| Endpoint/pre-roll splice | 14 |
| Source STT (`BASE_Q5` when installed, else `TINY_Q5` warmed 38 ms) | 38 |
| LID + direction/NMT routing | 4 |
| On-device NMT (5-word sentence, NPU) | 90 |
| Prosody + lexicon + clause chunking | 3 |
| NeuTTS Mini 1 first audio (target language voice) | 47 |
| AudioTrack + Bose spatial sink | 10 |
| **Total** | **214** |

  Online cloud translation adds network/model TTFT (see §2) and is shown on the orb as a cloud badge; offline interpreter stays within its own 214 ms budget.

### 7.5 Additive-optics dual subtitles + romanization

Design rules follow XREAL Aura additive optics (`#000000` transparent, no shadows, luminous rims, comfort cone `54° × 34°`):

```text
            Central comfort cone (54° × 34°) — 90 Hz, additive blend
      ┌──────────────────────────────────────────────────────────────┐
      │  A · English (cyan rim #38BDF8)                              │
      │  "Where is the train station?"                               │
      │  → 日本語訳: 「駅はどこですか？」                             │
      │  Romaji: Eki wa doko desu ka?                                │
      ├──────────────────────────────────────────────────────────────┤
      │  B · 日本語 (crimson rim #FF3B5C)                             │
      │  「駅はどこですか？」                                         │
      │  → English: "Where is the train station?"                    │
      │  Romaji: Eki wa doko desu ka?                                │
      └──────────────────────────────────────────────────────────────┘
         pure #000000 backplate = transparent · 1.5 dp luminous rim
         type scale sized at 32 PPD · max 3 lines per speaker block
```

| Property | Specification |
| :--- | :--- |
| Placement | Two stacked blocks inside central comfort cone: A block centered `−7°` below eye line, B block `+7°` above horizon; each ≤ 44° wide, ≤ 12° tall; never outside 54° × 34°. |
| Color | Speaker A prism cyan `#38BDF8`; Speaker B neon crimson `#FF3B5C`; translation text white `#F8FAFC`; romanization muted `#94A3B8`; rim 1.5 dp luminous, no shadow. |
| Content lines | Line 1 original text, Line 2 translation, Line 3 romanization when source or target is `ja`/`ko`/`zh` (toggleable). |
| Word highlighting | Original/translation words highlight from `NeuTtsWordTiming` while spoken; `VoiceTelemetry.activeWordIndex` style timing; highlight uses additive alpha lift, never opaque background. |
| Hold time | `holdMs = max(2200, 60 · characters)` capped at 12 s; new turn replaces oldest block with 180 ms additive alpha cross-fade. |
| Barge-in | New utterance immediately dims/clears speaking-side block and flushes TTS (<10 ms); prior block remains at 35% alpha for 2 s context. |
| Romanization | `InterpreterRomanizer`: Japanese Hepburn (long vowels marked), Korean Revised Romanization, Chinese Hanyu Pinyin with tone marks; generated on-device; line wraps using Unicode word/character boundaries. |
| Accessibility | Font scale follows system; high-contrast mode thickens rim; captions optionally mirrored into `VoiceTranscriptJournal` only if journal recording is enabled (interpreter default = off). |

### 7.6 API and developer guide

```kotlin
package com.bloodaura.voice.interpreter

enum class InterpreterLanguage(val code: String, val baseCode: String) {
    ENGLISH("en", "en"), GERMAN("de", "de"), SPANISH("es", "es"), FRENCH("fr", "fr"),
    ITALIAN("it", "it"), JAPANESE("ja", "ja"), KOREAN("ko", "ko"),
    PORTUGUESE("pt", "pt"), CHINESE("zh", "zh");
    companion object { fun fromTag(tag: String): InterpreterLanguage? = /* maps en-GB -> ENGLISH, others by base code */ null }
}

data class InterpreterConfig(
    val pinnedA: String? = null,            // e.g. "en" or "en-GB"
    val pinnedB: String? = null,
    val engineA: String? = null,            // voiceId override for A's language output
    val engineB: String? = null,
    val showRomanization: Boolean = true,
    val cloudTranslationAllowed: Boolean = true,
    val phrasebookFallback: Boolean = true,
    val autoDirection: Boolean = true,
    val minLanguageProbability: Float = 0.55f,
    val directionHysteresis: Int = 2,
    val journalEnabled: Boolean = false,
)

data class InterpreterTurn(
    val speaker: Speaker,                    // A or B
    val sourceLanguage: String,
    val targetLanguage: String,
    val sourceText: String,
    val translatedText: String,
    val romanization: String?,
    val voiceId: String,
    val sourceStartMs: Long,
    val sourceEndMs: Long,
    val latencyMs: Long,
    val offline: Boolean,
)

sealed interface InterpreterEvent {
    data class Partial(val speaker: Speaker?, val text: String) : InterpreterEvent
    data class Turn(val turn: InterpreterTurn) : InterpreterEvent
    data class DualSubtitle(val top: SubtitleBlock, val bottom: SubtitleBlock) : InterpreterEvent
    data class Notice(val code: String, val message: String) : InterpreterEvent // missing ja dict, phrasebook only, cloud denied
    data class Error(val code: String, val recoverable: Boolean) : InterpreterEvent
}

class BilingualInterpreterEngine(
    private val config: InterpreterConfig,
    private val stt: OfflineWhisperSttEngine,
    private val translator: InterpreterTranslator,   // phrasebook / pluggable NMT / cloud adapter
    private val ttsQueue: com.bloodaura.neutts.playback.NeuTtsSpatialQueue,
    private val voices: com.bloodaura.neutts.NeuTtsCatalog,
) : Closeable {
    val events: kotlinx.coroutines.flow.Flow<InterpreterEvent>
    fun start(pinnedA: String? = config.pinnedA, pinnedB: String? = config.pinnedB)
    fun onSttFinal(text: String, language: String, confidence: Float, doaAzimuthDeg: Float?)
    fun stop()
    fun switchPair(a: String, b: String)
    override fun close()
}
```

**Tests:** all 72 ordered language pairs route to a voice whose catalog language matches; auto-direction lights A/B correctly for alternating turns; shared-language pass-through; ambiguous LID uses hysteresis; `en-GB` number/date reading uses `en-GB`; missing Japanese dictionary disables ja audio with notice; dual subtitle block stays inside comfort cone geometry for max-length strings; romanization appears for ja/ko/zh only (toggle); offline NMT budget ≤ 214 ms; cloud disabled in Airplane Mode; journal disabled by default.

---

## 8. NeuTTS Mini 1 Pro Stack

The Pro stack wraps the existing `NeuTtsEngine` (24 kHz mono float PCM, ~80 MB Q8_0 GGUF, 47 ms median TTFA, 22 voices / 9 languages, 5–8 s voice cloning) without changing its native ABI. Every component streams and never blocks the audio hot path.

### 8.1 `NeuTtsProsodyProcessor` — SSML-lite prosody + Markdown stripper

**Purpose:** turn raw LLM Markdown/streaming text into speakable, prosody-annotated segments before `SentenceStreamChunker` hands clauses to `NeuTtsEngine`. Model output is **untrusted**: malformed tags are stripped, ranges clamped, and no tag can inject code/native parameters.

#### SSML-lite grammar

| Tag | Attributes | Clamp / rules | Effect |
| :--- | :--- | :--- | :--- |
| `<break/>` | `time`: `0–2000 ms` or `s`; `strength`: `none/weak/medium/strong` | Default 250 ms; strong=600 ms; clamped to 2000 ms | Inserts player silence between segments (not synthesized). |
| `<prosody>` | `rate` 0.5–2.0, `volume` `±dB`, `0.8` linear or `80%` | Relative rate/gain clamped to engine range `0.5–2.0` / valid gain; `set_voice_persona` separately clamps user persona rate to `0.75–1.5` | Sets per-segment speech rate and linear gain metadata for the synth request. |
| `<emphasis>` | `level`: strong/moderate/reduced | Minimal gain/rate accent hint; text kept | Marks phrase for caption emphasis. |
| `<say-as>` | `interpret-as`: `digits`, `characters`, `date`, `time`, `currency`, `ordinal` | Uses locale rules; `en-GB` date/number reading; invalid type → strip tag keep text | Normalizes spoken form (e.g., “$4.50” → “four dollars and fifty cents”). |
| `<sub>` | `alias` | Alias text length ≤ 80 chars, no nested tags, no markup | Replaces spoken text while captions keep original. |
| `<p>` / `<s>` | none | Adds 250 ms / 120 ms break | Paragraph/sentence pause. |

Nesting depth bounded; unknown tags are removed while inner text is preserved; unclosed tags auto-close at sentence end; malformed angle brackets are preserved as literal text (never throw); tags split across streaming tokens are held until `>` arrives (bounded flush). Compiled output is a `ProsodySpeechPlan` of ordered `SpeakSegment(text, speechRate, gainLinear, languageHint)` and `PauseSegment(durationMs, sampleCountAt24kHz)` pieces; pause PCM is rendered at **24 000 Hz** (`durationMs × 24` samples) matching NeuTTS output.

#### Markdown stripper

| Markdown input | Spoken/caption behavior |
| :--- | :--- |
| Fenced code block (three backticks or `~~~`) | Not read verbatim. Replaced with localized summary “code block, N lines” (or omitted when `speakCodeBlocks=false`). Captions show original fenced block in journal/chat only. |
| Inline code | Kept but backticks removed; pronunciation lexicon applies (e.g., `useEffect` → “use effect”). |
| Headings (`#`) | Strip leading `#` and trailing hashes; keep text; add 300 ms break before heading. |
| Emphasis (`**bold**`, `*italic*`, `__`, `_`) | Strip markers, keep text. |
| Lists (`-`, `*`, `1.`) | Strip bullets/numbers (keep item text), pause 120 ms per item. |
| Links `[label](url)` | Speak `label`; omit URL. Bare URLs are normalized to “domain dot tld” (e.g., “github dot com”) through the pronunciation lexicon. |
| Images `![alt](url)` | Speak `alt` if present, else omit. |
| Tables | Read row cells in reading order separated by pauses; header row first; cap at 20 rows, then “table truncated”. |
| Blockquote `>` | Strip marker, keep text. |
| HTML tags/comments | Strip tags, keep inner text; script/style blocks dropped entirely. |
| Emoji / symbols | Optional localized emoji names (off by default); never crash on ZWJ sequences. |
| LaTeX `$…$` | Summarize “math expression” (offline), or read simple symbols via `say-as`; raw TeX never sent to TTS. |

Integration order: `OpenAI SSE deltas` → `SentenceStreamChunker` (first-clause emission, `minFirstClauseChars=4`) → `NeuTtsProsodyProcessor` (segment parse, Markdown strip, lexicon apply) → `NeuTtsSpatialQueue` → `NeuTtsEngine.speak()`. Because Markdown stripping must see complete code fences, the prosody processor buffers only when a fence marker is open; otherwise it streams segments immediately to preserve 47 ms TTFA.

```kotlin
package com.bloodaura.neutts.prosody

const val NEUTTS_PROSODY_SAMPLE_RATE_HZ: Int = 24_000

sealed interface ProsodySegment
data class SpeakSegment(
    val text: String,
    val speechRate: Float = 1.0f,      // clamped 0.5..2.0
    val gainLinear: Float = 1.0f,
    val languageHint: String = "en",
) : ProsodySegment
data class PauseSegment(
    val durationMs: Int,
    val sampleCountAt24kHz: Int = durationMs * 24,
) : ProsodySegment

data class ProsodySpeechPlan(val segments: List<ProsodySegment>) {
    fun isEmpty(): Boolean
    fun estimateDurationMs(): Long
    fun renderPausePcm24kHz(durationMs: Int): FloatArray
}

class NeuTtsProsodyProcessor(private val defaultLanguageHint: String = "en") {
    fun compile(input: String, languageHint: String = defaultLanguageHint): ProsodySpeechPlan
    fun stripMarkdown(input: String): String
    companion object {
        const val MIN_SPEECH_RATE: Float = 0.5f
        const val MAX_SPEECH_RATE: Float = 2.0f
    }
}
```

The streaming caller wraps `compile()` per bounded window or uses the additive `feed(token)` / `flushPlan()` adapter so open tags/fences are held across token boundaries without delaying the first clause. Model-supplied tags are always clamped and sanitized; Markdown text is pre-stripped before SSML parsing so `<prosody>` inside visible Markdown never accidentally turns into a hidden control.

**Tests:** tag split across tokens (`<pros` + `ody rate="0.8">`); clamp `rate=9` → `2.0`; malformed/untrusted tags stripped or preserved harmlessly; Markdown code fence summary; link label only; CJK/emoji handling; pause sample count exact at 24 kHz; `estimateDurationMs` monotonic; output plan drops empty speech; visible Markdown containing literal `<prosody>` is not executed.

### 8.2 `VoiceCloneQualityAnalyzer` — 5–8 s clone sample scoring

Before `start_voice_clone` / `neutts_voice_create` writes `cloned_voices/<slug>.mtv` + `.meta.json`, the captured 5–8 s mono float sample (default `AuraVoiceCapture.recordSample(durationMs=6_500L)`; analyzer targets 24 kHz and accepts arbitrary sample rates) is scored locally in < 50 ms by `VoiceCloneQualityAnalyzer`. Bad samples are rejected or flagged with specific corrective feedback instead of producing a broken voice.

#### Metrics and thresholds (`VoiceCloneQualityAnalyzer` defaults)

| Metric | Formula / computation | Verdict target | Weight (points) | Failure advice |
| :--- | :--- | :--- | :---: | :--- |
| Duration | `N / sampleRate` seconds | Studio-ready `5.0–8.0 s` (ideal `6.5 s`); hard bounds `3.0–15.0 s` | 15 | “Read the prompt fully — about 6.5 seconds.” |
| Active speech ratio | voiced 20 ms frames / total frames using same energy+ZCR VAD | ≥ 0.65 (and ≥ 3.8 s active) | 15 | “Keep speaking steadily, avoid long pauses.” |
| Clipping ratio | samples `|x| ≥ 0.99` (runs tracked) | ≤ 0.5% clipped samples | 10 | “Move the glasses slightly back or lower your voice.” |
| Level (RMS / peak) | `20·log10(sqrt(mean(x²)) + 1e-9)`, peak target `0.708` (−3 dBFS) | RMS `−24 to −12 dBFS` (target −18), no clipping | 10 | “Speak a bit louder / softer.” |
| SNR estimate | `20·log10(rms_speech / rms_noise)` where noise = low-percentile 20 ms frame RMS, speech = high percentile | ≥ 22 dB studio-ready; 15–22 dB usable with cleanup; < 15 dB noisy | 20 | “Move to a quieter room.” |
| Leading/trailing silence | first/last voiced frame offsets; 80 ms trim padding applied when conditioning | each ≤ 0.75 s | 10 | “Start speaking right after the tone; finish cleanly.” |
| DC / pitch / voiced speech | mean offset; median pitch 75–450 Hz; pitch stability % | `|DC| ≤ 0.01`; voiced speech present; high pitch stability | 10 | “Check nearby fans/chargers; re-record.” |
| Bandwidth / flatness | 80 Hz high-pass; energy in 80–7600 Hz; spectral flatness `exp(mean(log P_k)) / mean(P_k)` on voiced frames | ≥ 85% energy in band; flatness < 0.35 | 5 | “Use normal speaking voice; avoid whispering.” |
| Transcript match | Word error rate between expected prompt transcript and local STT of sample (or forced alignment keyword coverage) | WER ≤ 0.20 (at least 80% words match) | 5 | “Read the exact prompt sentence on screen.” |

```
score = Σ weight_i · pass_i  (+ partial credit where continuous: duration/level/active ratio)
verdicts: STUDIO_READY (highest) · GOOD · USABLE_WITH_CLEANUP · RE_RECORD_RECOMMENDED
ideal range 5.0–8.0 s; outside 3.0–15.0 s hard reject; clipped runs, silence-only, or noisy SNR force re-record
```

Per-frame math for SNR/VAD uses 20 ms frames: `rms_f = sqrt(mean(x_f²))`; `P90/P10` over voiced candidate frames; energy VAD threshold `max(0.040, 2.2 × P10)` with ZCR < 0.35. Spectral flatness computed from 512-point Hann FFT magnitude squared on up to 64 evenly spaced voiced frames (bounded CPU).

#### Flow

```mermaid
sequenceDiagram
  participant U as User
  participant VS as Voice Studio / start_voice_clone
  participant V as AuraVoiceCapture.recordSample(6500 ms)
  participant Q as VoiceCloneQualityAnalyzer
  participant T as NeuTtsEngine (neutts_voice_create)
  participant FS as filesDir/neutts/cloned_voices
  U->>VS: "Clone my voice as Office"
  VS->>U: Play tone + show prompt "Blood Aura on XREAL Aura, this is my voice."
  VS->>V: record 16 kHz mono float, 6.5 s
  V-->>Q: samples + expected transcript + language
  Q->>Q: score in <50 ms (local only)
  alt score pass (>=70, duration 5–8 s)
    Q-->>VS: CloneQualityReport(score, grade, metrics, tips=[])
    VS->>T: cloneVoice(samples, transcript, language) -> neutts_voice_create
    T->>FS: write cloned_<slug>.mtv + .meta.json (with quality score)
    VS-->>U: "Voice ready" + activates cloned voice
  else retry/warn
    Q-->>VS: report + ordered remediation tips
    VS-->>U: speak/caption tip, offer up to 3 retries
  else hard reject
    Q-->>VS: report
    VS-->>U: "I couldn't use that sample: ..." (no .mtv written)
  end
```

Privacy: samples stay in app-private memory/app cache during processing; temporary WAV (if needed by native encoder) is deleted immediately after `.mtv` creation; no upload, ever. `.meta.json` records `qualityScore`, `durationMs`, `language`, `transcript`, `createdAtEpochMs`, `fileName`; user can delete clones and their metadata from Voice Studio.

```kotlin
package com.bloodaura.neutts.cloning

enum class VoiceCloneVerdict {
    STUDIO_READY,
    GOOD,
    USABLE_WITH_CLEANUP,
    RE_RECORD_RECOMMENDED,
}

data class VoiceCloneQualityReport(
    val sampleCount: Int,
    val sampleRateHz: Int,
    val durationSeconds: Double,
    val durationInIdealRange: Boolean,
    val durationWithinHardBounds: Boolean,
    val activeSpeechRatio: Double,
    val peakDbfs: Double,
    val rmsDbfs: Double,
    val clippedPercent: Double,
    val hasClipping: Boolean,
    val snrDb: Double,
    val isNoisy: Boolean,
    val isStudioSnr: Boolean,
    val medianPitchHz: Double,
    val voicedFrameRatio: Double,
    val pitchStabilityPercent: Double,
    val hasVoicedSpeech: Boolean,
    val readinessScore: Int,           // 0..100
    val verdict: VoiceCloneVerdict,
    val tips: List<String>,            // localized remediation guidance
)

object VoiceCloneQualityAnalyzer {
    const val TARGET_SAMPLE_RATE = 24_000
    const val IDEAL_MIN_SECONDS = 5.0
    const val IDEAL_MAX_SECONDS = 8.0
    const val HARD_MIN_SECONDS = 3.0
    const val HARD_MAX_SECONDS = 15.0
    const val STUDIO_SNR_DB = 22.0
    const val NOISY_SNR_DB = 15.0

    fun analyze(pcm: FloatArray, sampleRateHz: Int): VoiceCloneQualityReport
    fun calibrationPrompt(languageCode: String): VoiceCloneCalibrationPrompt
}
```

**Tests:** clean synthetic prompt → `STUDIO_READY`; quiet sample fails SNR with “quieter room” tip; clipped sample fails clipping; < 5 s sample flags re-record; > 8 s flagged; < 3 s / > 15 s hard rejects; silence-only rejects; wrong-language/transcript WER rejects; readiness score bounded 0–100 and deterministic; telemetry contains metrics only, never samples; no `.mtv` written on reject; temp file cleanup verified.

### 8.3 `NeuTtsPronunciationLexicon` — 40+ XR/Tech pronunciation entries

The lexicon fixes the most common TTS failures for XREAL Aura, Blood Aura, OpenAI, NeuTTS and local AI/DSP terms. Matching is **token-aware, case-insensitive, longest-match-first**, respects word boundaries (including CJK script boundaries and hyphenated terms), and runs before phonemization while preserving caption offsets and word timings.

**Precedence:** user lexicon (local, up to 200 entries) > language-specific override > global default. A substitution never changes displayed captions; it only changes the text sent to the speech synthesizer (`spokenForm`) with a character map for word timings. Total processing budget: < 2 ms per sentence.

| # | Term | Category | English respelling | IPA (reference) | Locale / matching note |
| :---: | :--- | :--- | :--- | :--- | :--- |
| 1 | XREAL | Brand | EKS-ree-uhl | /ˈɛksˌriːəl/ | Never “cross-real”; case-insensitive match. |
| 2 | Aura | Brand | OR-uh | /ˈɔːrə/ | Possessive “Aura's” → OR-uhz. |
| 3 | Blood Aura | Brand | blud OR-uh | /blʌd ˈɔːrə/ | Longest match before “Aura”. |
| 4 | Blood XR | Brand | blud EKS-AR | /blʌd ˌɛksˈɑːr/ | Keep XR letters distinct. |
| 5 | Android XR | Platform | AN-droid EKS-AR | /ˈændrɔɪd ˌɛksˈɑːr/ | — |
| 6 | Snapdragon | Brand | SNAP-drag-uhn | /ˈsnæpˌdræɡən/ | — |
| 7 | Reality Elite | Hardware | ree-AL-ih-tee ih-LEET | /riˈæləti ɪˈliːt/ | Puck SoC name. |
| 8 | X1S | Hardware | EKS-wun-ESS | /ˌɛks wʌn ˈɛs/ | XREAL X1S co-processor. |
| 9 | NeuTTS | Brand | NYOO-tee-tee-ESS | /ˌnjuː tiː tiː ˈɛs/ | “Neu” = new. |
| 10 | Neuphonic | Brand | nyoo-FON-ik | /njuˈfɒnɪk/ | — |
| 11 | Whisper | Product | WIS-pur | /ˈwɪspər/ | STT tier. |
| 12 | Sherpa-ONNX | Product | SHER-puh ON-iks | /ˈʃɜːrpə ˈɒnɪks/ | Hyphenated compound matched whole. |
| 13 | ONNX | Tech | ON-iks | /ˈɒnɪks/ | Not letter-by-letter. |
| 14 | OpenAI | Brand | OH-pun AY-EYE | /ˌoʊpən eɪ ˈaɪ/ | — |
| 15 | ChatGPT | Brand | chat JEE-pee-TEE | /ˌtʃæt dʒiː piː ˈtiː/ | — |
| 16 | Codex | Product | KOH-deks | /ˈkoʊdɛks/ | Default subscription model family. |
| 17 | OAuth | Tech | OH-awth | /ˈoʊ ɔːθ/ | — |
| 18 | PKCE | Security | pee-kay-see-EE | /ˌpiː keɪ siː ˈiː/ | Spelled out. |
| 19 | JWT | Security | jay-dub-uhl-yoo-TEE | /ˌdʒeɪ dʌbəljuː ˈtiː/ | Spelled out. |
| 20 | API | Tech | AY-pee-EYE | /ˌeɪ piː ˈaɪ/ | — |
| 21 | SSE | Tech | ess-ess-EE | /ˌɛs ɛs ˈiː/ | Server-Sent Events. |
| 22 | Wi-Fi 6E | Connectivity | WY-fy SIX-EE | /ˈwaɪ faɪ sɪks ˈiː/ | — |
| 23 | Bluetooth | Connectivity | BLOO-tooth | /ˈbluːtuːθ/ | — |
| 24 | USB-C | Hardware | yoo-ess-bee-SEE | /ˌjuː ɛs biː ˈsiː/ | — |
| 25 | DisplayPort | Hardware | dih-SPLAY-port | /dɪˈspleɪ pɔːrt/ | — |
| 26 | DP-In | Hardware | dee-pee-IN | /ˌdiː piː ˈɪn/ | USB-C DP Alt Mode input. |
| 27 | 6DoF | Tracking | siks-DOF | /sɪks ˈdɒf/ | Six degrees of freedom. |
| 28 | 3DoF | Tracking | three-DOF | /θriː ˈdɒf/ | — |
| 29 | HUD | UX | hud | /hʌd/ | Word, not letters. |
| 30 | FOV | Optics | eff-oh-VEE | /ˌɛf oʊ ˈviː/ | — |
| 31 | PPD | Optics | pee-pee-DEE | /ˌpiː piː ˈdiː/ | Pixels per degree. |
| 32 | Micro-OLED | Display | MY-kroh-oh-ell-ee-DEE | /ˈmaɪkroʊ ˌoʊ ɛl iː ˈdiː/ | — |
| 33 | electrochromic | Optics | ih-lek-troh-KROH-mik | /ɪˌlɛktroʊˈkroʊmɪk/ | — |
| 34 | passthrough | XR | PASS-throo | /ˈpæsθruː/ | — |
| 35 | GGUF | Models | G-G-U-F | /ˌdʒiː dʒiː juː ˈɛf/ | Spelled out. |
| 36 | Q8_0 | Models | KYOO-ate-OH | /ˌkjuː eɪt ˈoʊ/ | Underscore spoken as “eight-oh”. |
| 37 | PCM | Audio | pee-see-EM | /ˌpiː siː ˈɛm/ | — |
| 38 | SSML | Speech | ess-ess-em-EL | /ˌɛs ɛs ɛm ˈɛl/ | — |
| 39 | DTW | Algorithm | dee-tee-DUB-uhl-yoo | /ˌdiː tiː ˈdʌbəljuː/ | Spelled out. |
| 40 | NLMS | DSP | en-el-em-ESS | /ˌɛn ɛl ɛm ˈɛs/ | Spelled out. |
| 41 | ERLE | DSP | ee-ar-el-EE | /ˌiː ɑːr ɛl ˈiː/ | Spelled out. |
| 42 | VAD | DSP | V-A-D | /ˌviː eɪ ˈdiː/ | Also accepts “vad” variant in notes. |
| 43 | ZCR | DSP | zee-see-ARE | /ˌziː siː ˈɑːr/ | Zero-crossing rate. |
| 44 | SRT | Export | ess-ar-TEE | /ˌɛs ɑːr ˈtiː/ | Subtitle export. |
| 45 | WebVTT | Export | web-vee-tee-tee | /ˌwɛb viː tiː ˈtiː/ | — |
| 46 | xr-engine | Code | eks-ar-EN-jin | /ˌɛks ɑːr ˈɛndʒɪn/ | Lowercase code path term. |
| 47 | Kotlin | Language | KOT-lin | /ˈkɒtlɪn/ | — |
| 48 | Gradle | Tooling | GRAY-duhl | /ˈɡreɪdəl/ | — |
| 49 | Bose | Brand | BOHZ | /boʊz/ | Open-ear speaker partner. |
| 50 | Geigel | Algorithm | GY-guhl | /ˈɡaɪɡəl/ | Double-talk detector. |
| 51 | Pinyin | Language | PIN-yin | /ˌpɪnˈjɪn/ | Chinese romanization. |
| 52 | Hepburn | Language | HEP-burn | /ˈhɛpbɜːrn/ | Japanese romanization. |

Additional rules:

- **Per-language overrides:** each entry can carry locale-specific `spokenForm` values (for `ja`, `zh`, `ko`, `de`, `es`, `fr`, `it`, `pt`) so brand names match native speech habits; non-English voices fall back to the default respelling only when no locale override exists.
- **Context sensitivity:** acronyms with both word and spelled-out readings are explicit (`HUD` = word; `FOV`, `PPD`, `DTW`, `NLMS`, `ERLE`, `PKCE` spelled out). “Aura” inside “Blood Aura” uses the compound entry. “Q8_0” matches before digit/underscore tokenization.
- **Numbers & dates:** `en-GB` reading (`24/12` → “the twenty-fourth of December”, `1,000` → “one thousand”), `en` reading (`12/24` → “December twenty-fourth”), locale decimal separators; handled before lexicon or by `<say-as>`.
- **User lexicon:** stored locally (max 200 entries, max term 40 chars, max spoken form 80 chars), never synced or uploaded; editable in Voice Studio; applied last (highest precedence) with conflict resolution warning.

```kotlin
package com.bloodaura.neutts.lexicon

@kotlinx.serialization.Serializable
data class PronunciationEntry(
    val term: String,
    val pronunciation: String,          // spoken form handed to NeuTTS
    val language: String = "*",         // "*" global or locale chain en/en-GB/de/es/fr/it/ja/ko/pt/zh
    val caseSensitive: Boolean = false,
    val priority: Int = 0,
    val builtIn: Boolean = false,
    val notes: String = "",
)

object NeuTtsBuiltInLexicon {
    // Curated XR/Tech/Blood Aura entries (including the 52 reference terms above)
    val entries: List<PronunciationEntry>
}

class NeuTtsPronunciationLexicon(
    userEntries: List<PronunciationEntry> = emptyList(),
    builtIns: List<PronunciationEntry> = NeuTtsBuiltInLexicon.entries,
) {
    fun tokenize(text: String, language: String = "en"): List<LexiconToken>
    fun replaceTerms(text: String, language: String = "en"): String
    fun normalize(text: String, language: String): String       // dynamic tokens, units, versions, camelCase
    fun apply(text: String, language: String): String           // full pre-synthesis normalization
    fun addEntry(entry: PronunciationEntry, replaceExisting: Boolean = false): LexiconAddResult
    fun conflictsFor(entry: PronunciationEntry): List<LexiconConflict>
    fun exportJson(includeBuiltIns: Boolean = false, prettyPrint: Boolean = true): String
    fun importJson(jsonText: String, replaceExisting: Boolean = false): LexiconImportResult
}
```

User entries (`addEntry` max 200) always outrank built-ins; base-locale rules apply to regional variants (`en` → `en-GB`) unless a more specific rule exists. JSON import/export lets users back up their local dictionary; nothing is uploaded.

**Tests:** every table entry has exactly one expected spoken form; longest-match (`Blood Aura` not “Blood” + “Aura”); possessive handling; CJK boundary matching; user entry override precedence; caption offsets map 1:1; no match inside unrelated words (“Aura” not inside “restaurant”); processing < 2 ms for 100-word sentence.

### 8.4 `NeuTtsSpatialQueue` — multi-voice priority queue & spatial anchors

The queue serializes all spoken output (assistant replies, offline confirmations, interpreter turns, notifications, alerts) into one coherent **24 kHz** Bose spatial stream with priority preemption, stale-utterance dropping, per-item voice/language, constant-power stereo panning and 3D spatial anchors.

#### Priority model

Implementation lanes (`UtterancePriority`, highest first): `EMERGENCY_ALERT`, `BARGE_IN_RESPONSE`, `USER_DIALOGUE`, `NOTIFICATION_WHISPER`, `AMBIENT_NARRATION`. Only the emergency lane preempts current playback immediately; remaining lanes drain in priority order and FIFO within a lane; whisper/narration drop when past `maxStaleMs`. The table maps the product tiers to those lanes:

| Priority | Lane / tier | Examples | Preempts | TTL default |
| :---: | :--- | :--- | :--- | :---: |
| 0 | `EMERGENCY_ALERT` (`CRITICAL`) | System safety/error, capture privacy warning, timer alarm, confirmation timeout warning | All lanes immediately (flush <10 ms) | 8 s |
| 1 | `USER_DIALOGUE` / `BARGE_IN_RESPONSE` (`DIRECT_REPLY`) | User's assistant reply, offline command confirmation, interpreter translation, barge-in response | Notification / ambient (deferred or dropped); FIFO within lane | 15 s |
| 2 | `USER_DIALOGUE` (`CONFIRMATION` prompt) | “Are you sure?” prompt, clarification question, status response | Ambient; never interrupts an active direct reply mid-sentence unless user spoke | 20 s |
| 3 | `NOTIFICATION_WHISPER` / `AMBIENT_NARRATION` (`AMBIENT`) | Background notifications, notification whispers, ambient summaries | None; coalesced/deferred in Focus Pod / IMAX playback; stale items dropped (`maxStaleMs`) | 30 s (drop if expired) |

Rules:

- **Single synthesizer:** only one `NeuTtsEngine` utterance plays at a time; handoff at clause/sentence boundary except preemption (which calls `stopAndFlush()` < 10 ms and clears captions).
- **Never preempt yourself:** an assistant reply never preempts its own continuing clauses; new clauses append to the active item.
- **FIFO within same priority**; priority aging promotes P3 waiting > 15 s to P2 only if not in Focus Pod/Cinema quiet policy.
- **Queue depth:** 16 items max; P3 overflow drops oldest P3; P0–P1 overflow never dropped (apply backpressure).
- **Coalescing/dedupe:** identical `dedupeKey` (e.g., “volume changed to 60”) within 1.5 s replaces pending text and resets TTL instead of speaking twice; repeated status confirmations collapse to one. Phrase cache (8 MiB LRU) serves prewarmed confirmations (`Cinema mode active`, `Dimming level 5`, `Workspace recentered`, …) in <1 ms TTS.
- **Voice/language:** each `SpeechItem` carries its own `voiceId`, `language`, `speechRate`, `seed`; engine switches between items only, never mid-sentence; `set_voice_persona` updates the default for new items while queued items keep their captured voice unless explicitly re-persona'd.
- **Interpreter** items use `speaker` route A/B and are serialized (half-duplex turn gating) so translation audio never overlaps the next source utterance.

#### Spatial anchor model

```kotlin
data class SpatialSpeechAnchor(
    val kind: AnchorKind,              // HEAD_HUD, WINDOW, WORLD_6DOF, ORB
    val windowId: String? = null,
    val worldId: String? = null,
    val position: Vec3Meters? = null,  // relative to listener/head or world
    val azimuthDeg: Float = 0f,        // 0 = ahead, +90 = right, -90 = left
    val elevationDeg: Float = 0f,      // -30..+30
    val distanceMeters: Float = 1.6f,  // 1.0..4.5, default subtitle comfort 1.6–2.2
)
```

- **HEAD_HUD:** voice appears centered ahead (`0°`, `0°`, `1.8 m`) — default for direct replies and confirmations; captions stay in comfort cone.
- **WINDOW:** anchor follows the source panel’s 6DoF pose (e.g., notification from Mail window, confirmation of a panel action) using the panel’s azimuth/elevation relative to head, clamped horizontally to ±60° and vertically to ±25°; distance = panel distance clamped to `1.0–4.5 m`. Caption position clamps to comfort cone edge with a subtle direction chevron when the source is peripheral.
- **WORLD_6DOF:** pinned to a Blood XR world anchor/object; audio pans via Bose spatializer (`SpatialAudioRouter` / head-tracked HRTF), captions appear in comfort cone with world marker and fade when head turns away > 40°.
- **ORB:** follows the floating voice orb where the user looks (interaction confirmation).
- **Anchor updates:** queue recomputes constant-power stereo gains (`left² + right² = distanceAttenuation²`) at 20 Hz when the window/world anchor moves (deadband 1°, declick ramp `120 samples` @ 24 kHz, inter-turn gap `120 ms`, smoothing continuity to avoid zipper noise); if a window closes before speech starts, fall back to `HEAD_HUD`.
- **Immersive/quiet policy:** in `imax_cinema` at dimming 5, P3 ambient speech is suppressed (visual toast only) and P1 confirmation duration is minimized; in `hyper_gaming`, captions go gently upper-peripheral and replies are shortened; in `focus_pod`, ambient items defer to P2.

```mermaid
stateDiagram-v2
  [*] --> Idle
  Idle --> Synthesizing: first item enqueued (highest priority)
  Synthesizing --> Speaking: first PCM arrives
  Speaking --> Speaking: stream clauses + word timings
  Speaking --> Idle: Completed -> next item
  Speaking --> Flushing: higher priority arrives or barge-in
  Flushing --> Synthesizing: stopAndFlush() <10 ms, captions cleared, new item active
  Speaking --> Ducking: P3 ambient during music? (policy: defer or duck 6 dB)
  Ducking --> Speaking: resume
  Synthesizing --> Idle: Failed/TTL expired -> next item
```

```kotlin
package com.bloodaura.neutts.playback

@kotlinx.serialization.Serializable
enum class UtterancePriority {
    EMERGENCY_ALERT,          // sole immediate-preempt lane
    BARGE_IN_RESPONSE,
    USER_DIALOGUE,            // assistant replies + confirmations
    NOTIFICATION_WHISPER,     // droppable when stale
    AMBIENT_NARRATION;        // droppable when stale
    val isEmergency: Boolean get() = this == EMERGENCY_ALERT
    val canBeDroppedWhenStale: Boolean get() = this == NOTIFICATION_WHISPER || this == AMBIENT_NARRATION
}

@kotlinx.serialization.Serializable
sealed class SpatialVoiceAnchor {
    data object HeadLockedCenter : SpatialVoiceAnchor()
    data class WindowAnchor(val windowId: String, val azDeg: Float, val elDeg: Float, val distanceM: Float) : SpatialVoiceAnchor()
    data class WorldAnchor(val worldId: String, val x: Float, val y: Float, val z: Float) : SpatialVoiceAnchor()
    data class OrbAnchor(val azDeg: Float = 0f, val elDeg: Float = 0f) : SpatialVoiceAnchor()
    abstract fun stereoGains(listenerX: Float = 0f, listenerY: Float = 0f, listenerZ: Float = 0f, listenerYawDeg: Float = 0f): SpatialStereoGains
}

data class QueuedUtterance(
    val id: String,
    val text: String,
    val voiceId: String,
    val language: String,
    val priority: UtterancePriority = UtterancePriority.USER_DIALOGUE,
    val speechRate: Float = 1f,
    val maxStaleMs: Long = DEFAULT_MAX_STALE_MS,     // 4 000 ms default for droppable lanes
    val anchor: SpatialVoiceAnchor = SpatialVoiceAnchor.HeadLockedCenter,
)

data class SpatialQueueState(
    val current: QueuedUtterance?,
    val pending: List<QueuedUtterance>,
    val paused: Boolean,
    val bargeInFlushHistoryMs: List<Long>,           // budget 10 ms
)

class NeuTtsSpatialQueue(
    val interTurnGapMs: Long = 120L,
    val declickRampSamples: Int = 120,               // @ 24 000 Hz
    private val clock: () -> Long = System::currentTimeMillis,
) {
    val state: StateFlow<SpatialQueueState>
    fun enqueue(utterance: QueuedUtterance): EnqueueOutcome    // queued / coalesced / droppedStale
    fun nextForSynthesis(nowMs: Long = clock()): QueuedUtterance?
    fun onPlaybackStarted(utteranceId: String)
    fun onPlaybackCompleted(utteranceId: String)
    fun bargeIn(reason: BargeInReason, nowMs: Long = clock()): BargeInEvent // cancels tail, records flush
    fun setQuietPolicy(modeId: String)
    fun updateAnchor(windowId: String, anchor: SpatialVoiceAnchor)
}
```

**Tests:** emergency preemption flushes in <10 ms and cancels old synthesis; FIFO within same lane; stale whisper/narration dropped past `maxStaleMs`; coalescing repeated confirmations; phrase cache hit path doesn't call synthesizer; voice switch only between items; constant-power pan invariant `left² + right² = attenuation²`; window anchor clamps to FOV; closed window falls back to `HeadLockedCenter`; quiet policy in cinema suppresses ambient; barge-in records flush history ≤ 10 ms; no speaker output overlaps across interpreter turns.

---

## 9. Agentic OpenAI Workflows, Resilience & Extensibility

### 9.1 OpenAI authentication & transport recap (must remain exact)

| Setting | Value |
| :--- | :--- |
| OAuth issuer | `https://auth.openai.com` |
| Authorize endpoint | `https://auth.openai.com/oauth/authorize` |
| Token endpoint | `https://auth.openai.com/oauth/token` |
| Flow | OAuth 2.0 **PKCE S256**, public client (`OpenAiAuthConfig.CLIENT_ID`), no client secret; 64-byte random verifier → 86-char base64url; 32-byte CSRF `state` |
| Scopes | `openid profile email offline_access` |
| Loopback redirect | `http://127.0.0.1:1455/auth/callback` (`127.0.0.1` bound before browser launch) |
| Custom scheme | `bloodaura://auth/callback` |
| Subscription Responses endpoint | `https://chatgpt.com/backend-api/codex/responses` |
| Standard API-key endpoint | `https://api.openai.com/v1/responses` |
| Default models | `gpt-5.1-codex` (subscription) · `gpt-4o-mini` (API key) |
| Subscription headers | `Authorization: Bearer <access_token>`, `chatgpt-account-id: <account_id>`, `OpenAI-Beta: responses=experimental`, `originator: codex_cli_rs`, `session_id: <uuid>`, `Accept: text/event-stream`, `Content-Type: application/json`, `User-Agent: blood-aura/0.1.0 (Android XR; NeuTTS Mini 1)` |
| Request body | Stateless: `store: false`, `stream: true`, `parallel_tool_calls: true`, `tool_choice: "auto"`, `instructions`, `input`, `tools` |
| Token storage | `EncryptedSharedPreferences` backed by Android Keystore; refresh within 60 s of expiry; retry once on HTTP 401 after refresh |
| Tool definitions | 24 built-in definitions generated verbatim from `shared/protocol/aura_commands.json` (verified by test) |

OAuth flow diagram:

```mermaid
sequenceDiagram
  participant U as User
  participant App as Blood Aura
  participant CT as AndroidX Custom Tab
  participant Auth as auth.openai.com
  participant API as chatgpt.com/backend-api/codex/responses
  App->>App: generate 64-byte code_verifier + S256 challenge + state
  App->>App: bind loopback server 127.0.0.1:1455 (or custom scheme)
  App->>CT: open /oauth/authorize?...&code_challenge_method=S256
  CT->>Auth: user signs in / consents
  Auth-->>App: redirect code + state (GET /auth/callback or bloodaura://auth/callback)
  App->>App: constant-time state check
  App->>Auth: POST /oauth/token code + code_verifier (grant_type=authorization_code)
  Auth-->>App: access_token, refresh_token, id_token
  App->>App: extract chatgpt_account_id / plan / email; store in EncryptedSharedPreferences
  App->>API: POST SSE with Bearer + chatgpt-account-id headers
  API-->>App: response.output_text.delta / function_call streams
  App->>App: refresh 60 s before expiry; retry once on 401; honor Retry-After on 429
```

No token, API key, OAuth code, or `code_verifier` is ever written to logs, journal, analytics or crash reports. The "Use an API key instead" fallback uses `api.openai.com/v1/responses` with `Authorization: Bearer <api_key>` and no ChatGPT-only headers.

### 9.2 `AgenticWorkflowPlanner` — 10-step workflow

The planner turns a final user request (from offline NLU fallback, direct text prompt, or wake utterance) into a verified, transactional, undoable sequence of protocol commands and plugin calls. It preserves the existing `OpenAiSpatialClient` SSE loop (`maxToolRounds=4`, parallel tool calls, `WorkspaceSummaryFormatter`) and wraps it with explicit planning and safety stages.

#### The 10 steps

| Step | Name | What happens | Outputs / failure handling |
| :---: | :--- | :--- | :--- |
| 1 | `CAPTURE_REQUEST` | Receive transcript + language + STT confidence + source (voice/text/HUD), attach `turnId`, check offline/quota state. | `UserIntent`; low STT confidence → confirm/clarify before planning. |
| 2 | `SNAPSHOT_CONTEXT` | Capture `AuraWorkspaceState` via `WorkspaceSummaryFormatter`, active mode/dimming/refresh, installed apps, voice catalog, plugin tool list, pending confirmation (none allowed to overlap). | Immutable `PlanContext`; summary token-bounded via `ConversationCompactor`. |
| 3 | `CLASSIFY_RISK` | Classify request against risk tiers and confirmation policy; check whether request is read-only, mutating, destructive, irreversible, or plugin-sandboxed; detect if it is a confirmation/cancellation/undo utterance. | `RiskAssessment`; pending confirmation resume or cancel path short-circuits. |
| 4 | `DECOMPOSE` | Build ordered DAG of steps (clauses, dependent slots, tool calls). Offline NLU compounds are already ordered; cloud planner may propose multiple `function_call`s. | `List<PlanStep>` with dependencies; > 4 tool rounds or unsupported tool → fail gracefully. |
| 5 | `BIND_TOOLS` | Validate every step against the canonical 24 command schemas or registered plugin schemas; resolve windows/targets against live state; reject unknown/hallucinated fields or out-of-range values. | `BoundToolCall(name, args)`; schema failure → ask model to repair once (online) or clarify (offline). |
| 6 | `CONFIRMATION_GATE` | For any step rated high/irreversible, or plugin mutating action, pause with localized confirmation prompt, TTL 30 s; low-risk steps proceed. Confirmation binds to exact parameter hash. | `PendingConfirmation(txnId, stepIndex, paramHash, expiresAt)`; mismatch/expiry → cancel transaction. |
| 7 | `EXECUTE` | Dispatch bound steps in order through `AuraCommandBus.dispatch(AuraCommand)` (or plugin host); parallelize independent read-only calls where safe; stream assistant text to TTS as it arrives; record pre-state savepoints for undo. | `StepOutcome`s + tool outputs returned to next model round (if needed); timeout per call. |
| 8 | `VERIFY` | Re-read `AuraCommandBus.state` after mutation: verify mode/dimming/refresh/window list/audio/theme/voice/scene flags match intended postconditions; tool results checked for `ok`. | `VerificationReport`; failure triggers rollback (step 9) or clarification. |
| 9 | `COMMIT_OR_ROLLBACK` | On full success, commit transaction + push undo record to transactional undo stack, update journal/audit. On failure/abort, roll back reversible steps in reverse order using saved pre-state. | `TransactionRecord(undoable, irreversibleSteps, rollbackReport)`. |
| 10 | `RESPOND_AND_LEARN` | Emit concise spoken confirmation/caption through `NeuTtsSpatialQueue` (phrase cache when exact match), record latency waterfall, update local preferences only if user explicitly asked (never auto-learn destructive habits), mark pending confirmation closed. | `WorkflowResult(status, spokenText, caption, undoToken, latency)`. |

```mermaid
flowchart TD
  R["1 CAPTURE_REQUEST"] --> S["2 SNAPSHOT_CONTEXT\nworkspace + compacted history"]
  S --> K["3 CLASSIFY_RISK"]
  K -->|"confirm/cancel/undo utterance"| GATE["Handle PendingConfirmation / Undo"]
  K --> D["4 DECOMPOSE into ordered DAG"]
  D --> B["5 BIND_TOOLS (schema + live state)"]
  B -->|"schema fail"| REPAIR{"online & repair attempts < 1?"}
  REPAIR -->|"yes"| D
  REPAIR -->|"no"| CLAR["Clarify / offline reject"]
  B --> Q{"6 CONFIRMATION_GATE\nhigh-risk step?"}
  Q -->|"needs confirmation"| ASK["Localized prompt\npending TTL 30 s"]
  ASK -->|"user confirms exact param hash"| E["7 EXECUTE via AuraCommandBus / plugin host"]
  ASK -->|"cancel / timeout / new intent"| ROLL["Abort txn (no mutation)"]
  Q -->|"low/medium risk"| E
  E --> V["8 VERIFY workspace state"]
  V -->|"success"| C["9 COMMIT + push undo record"]
  V -->|"failure"| RB["ROLLBACK reversible steps in reverse"]
  RB --> CLAR
  C --> RESP["10 RESPOND via NeuTtsSpatialQueue\n+ profiler + audit"]
  GATE --> RESP
  ASK --> CLAR
```

#### Confirmation gates

Risk tier is declared per command (table in §6.6) and enforced both offline and online:

| Tier | Meaning | Examples | Behavior |
| :--- | :--- | :--- | :--- |
| `READ_ONLY` | No workspace mutation | `list_open_windows` | Execute immediately. |
| `LOW` | Easily reversible single-window/visual change | `focus_window`, `move_resize_window`, `set_electrochromic_dimming`, `set_refresh_rate`, `set_display_brightness`, `media_control` play/pause/next, `audio_control` volume/mute/EQ, `pin_window`, `mutate_xr_scene`, `toggle_hand_rays`, `customize_theme`, `set_voice_persona`, `recenter_space` | Execute; undo record pushed. |
| `MEDIUM` | Multi-window/layout-affecting but reversible | `open_app`, `close_app` single, `arrange_workspace`, `switch_mode`, `launch_blood_xr_world`, `gaming_profile`, `media_control` seek, `save_workspace_snapshot` new name | Execute with undo record; assistant states what changed. |
| `HIGH` | Destructive, privacy-sensitive or hard to reverse | `close_app(closeAll=true)`, `load_workspace_snapshot` (replaces layout), `start_voice_clone` (starts recording sample), `capture_spatial_moment` (camera LED + capture), `gaming_profile(dpInEnabled)` changes input source, plugin tools declared `requiresUserConfirmation`/mutating | **Pause for explicit confirmation** with localized prompt and parameter preview. |
| `IRREVERSIBLE` | No inverse command | `capture_spatial_moment`, `start_voice_clone` output, some `launch_blood_xr_world` state | Confirmation required; undo stack records `notUndoable` so the HUD can say “This can't be undone.” |

Confirmation rules:

1. Prompt includes exact parameters: “Close all 6 unpinned windows? Say ‘confirm’ or ‘cancel’.” (localized in 9 languages; recognized offline by planner's confirm/cancel grammar, not sent to cloud).
2. Pending confirmation is stored outside model context (`PendingConfirmation` in planner state) with `txnId`, `stepIndex`, SHA-256 of canonical parameters, `expiresAt = 30 s`.
3. Only a **user-originated** utterance (wake-word or barge-in path after echo suppression) can confirm. Assistant TTS audio is never accepted; the planner tags input provenance (`USER_MIC`, `UI`, `GESTURE`) and rejects `ASSISTANT_TTS`.
4. “Confirm” from a different device/session or after expiry → re-prompt or cancel; any new non-confirm request cancels the pending gate unless it is “cancel”.
5. Compound utterances are all-or-nothing per utterance by default: clauses execute in spoken order after the full chain is classified; if a later clause requires confirmation, the planner pauses before executing any clause, and cancelling rolls back the transaction instead of leaving a half-applied result.
6. Confirmation prompts are spoken with `CONFIRMATION` priority and expire silently to a `CONFIRMATION_TIMEOUT` message.

#### Transactional undo stack

- One user utterance / one workflow = one **transaction**. The planner captures `preState` (`AuraWorkspaceState`) and per-step inverse functions before dispatch. Steps with no inverse are marked `irreversible`.
- **Undo stack:** ring buffer of up to **20 transactions** (`DEFAULT_UNDO_DEPTH`), max age 5 minutes, stored in memory with redacted parameter records (no secrets). “Undo” / “Deshacer” / “Rückgängig” / “Annuler” / “Annulla” / “Desfazer” / “元に戻して” / “실행 취소” / “撤销” / “Undo last” is a planner-level capability that replays inverse commands through `AuraCommandBus`. It is **not** a new protocol command; only the canonical 24 commands cross the bus.
- **Inverse mapping:**

| Command | Inverse strategy |
| :--- | :--- |
| `open_app` | `close_app(windowId=createdWindowId)` (removes only the opened window; does not restore cascading focus? restores previous focus via `focus_window`). |
| `close_app` | Re-open captured window descriptors from pre-state (app target/kind/pose/title) via `open_app` + `move_resize_window` + `pin_window`; best-effort for DP-In/media; reports `partial` if app state cannot be restored. |
| `focus_window` | `focus_window(windowId=previousFocusedId)` if still open. |
| `arrange_workspace` | Replay per-window `move_resize_window` to pre-state poses + `arrange_workspace` with previous layout/radius/curvature. |
| `move_resize_window` | `move_resize_window(windowId, x/y/z/scale/curveDeg = previous pose)`. |
| `pin_window` | `pin_window(windowId, anchorMode=previousAnchor)`. |
| `switch_mode` | `switch_mode(previousMode)` + re-apply previous dimming/refresh if the mode changed them (captured in pre-state). |
| `set_electrochromic_dimming` | Re-apply previous `level`/`auto`. |
| `set_refresh_rate` | `set_refresh_rate(previousHz)`. |
| `set_display_brightness` | `set_display_brightness(previousPercent)`. |
| `media_control` | Inverse action map (`play`↔`pause`, `next`↔`previous`, `seek_forward`↔`seek_back`, `toggle_*` self-inverse); playback position restoration best-effort. |
| `audio_control` | Re-apply previous `volumePercent`/`mute`/`eqPreset`/`spatialAnchorAudio`. |
| `launch_blood_xr_world` | Best-effort return to previous world (`previousActiveWorldId`) or close launched world; flagged `partial`. |
| `mutate_xr_scene` | Re-apply previous `accentColorHex`/`gridIntensity`/`ambientParticles`/`backdrop`. |
| `gaming_profile` | Re-apply previous flags. |
| `set_voice_persona` | Re-apply previous voice/language/rate/captions. |
| `start_voice_clone` | `irreversible` (cloned voice file remains; UI offers delete). |
| `save_workspace_snapshot` | New snapshot → delete snapshot (if bus supports snapshot removal via overload? if not marked `partial`); overwrite → restore previous snapshot via pre-state snapshot content; flagged accordingly. |
| `load_workspace_snapshot` | Restore pre-state layout/windows (best-effort full replay). |
| `recenter_space` | `irreversible` / best-effort recenter inverse not meaningful. |
| `toggle_hand_rays` | Re-apply previous rays/palm hand/puck mode. |
| `customize_theme` | Re-apply previous preset/borderGlow/panelOpacity. |
| `list_open_windows` | No-op. |
| `capture_spatial_moment` | `irreversible` (user deletes from gallery). |

- **Rollback on failure:** if step k fails or verification fails, undo steps `k-1 … 0` in reverse order using captured inverses; skip `irreversible` steps and report them explicitly; never rollback a committed transaction twice (idempotent tx ids).
- **Concurrency:** only one mutating transaction at a time; a new voice command arriving while a transaction is executing either queues (`CONFIRMATION` path) or triggers barge-in cancel + rollback of uncommitted steps.

```kotlin
package com.bloodaura.openai.agent

enum class RiskTier { READ_ONLY, LOW, MEDIUM, HIGH, IRREVERSIBLE }
enum class InputProvenance { USER_MIC, UI, GESTURE, ASSISTANT_TTS, PLUGIN }

data class WorkflowRequest(
    val txnId: String = java.util.UUID.randomUUID().toString(),
    val text: String,
    val language: String,
    val provenance: InputProvenance,
    val allowCloud: Boolean,
    val offlineCommands: List<com.bloodaura.core.protocol.AuraCommand>? = null,
    val nluConfidence: Float = 1f,
)

sealed interface WorkflowResult {
    data class Completed(
        val txnId: String,
        val spokenText: String,
        val executed: List<com.bloodaura.core.protocol.AuraCommand>,
        val undoable: Boolean,
        val partial: Boolean,
        val latencyMs: Double,
    ) : WorkflowResult
    data class NeedsConfirmation(
        val pending: PendingConfirmation,
        val prompt: String,
    ) : WorkflowResult
    data class Clarification(val prompt: String, val missingSlot: String?) : WorkflowResult
    data class RolledBack(val txnId: String, val reason: String, val irreversible: List<String>) : WorkflowResult
    data class Failed(val txnId: String, val code: String, val message: String, val retryable: Boolean) : WorkflowResult
}

data class PendingConfirmation(
    val txnId: String,
    val steps: List<PlanStep>,
    val paramHash: String,
    val expiresAtMs: Long,
    val prompt: String,
)

class AgenticWorkflowPlanner(
    private val bus: com.bloodaura.core.protocol.AuraCommandBus,
    private val openAi: com.bloodaura.openai.OpenAiSpatialClient,
    private val quota: OpenAiQuotaGovernor,
    private val compactor: ConversationCompactor,
    private val plugins: CustomToolPluginRegistry,
    private val queue: com.bloodaura.neutts.playback.NeuTtsSpatialQueue,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    suspend fun submit(request: WorkflowRequest): WorkflowResult
    suspend fun onConfirmationUtterance(text: String, language: String, provenance: InputProvenance): WorkflowResult
    suspend fun undoLast(): WorkflowResult
    fun cancelPending(): Boolean
    fun undoStackSize(): Int
    val pendingConfirmation: kotlinx.coroutines.flow.StateFlow<PendingConfirmation?>
}
```

**Tests:** every one of the 10 steps exercised with fakes; high-risk command pauses and requires `USER_MIC`/UI confirmation; `ASSISTANT_TTS` provenance never confirms; expiry and parameter-hash mismatch reject; cancel rolls back earlier clauses in same transaction; failure at step 3 rolls back steps 1–2; undo restores previous state for every reversible command; irreversible commands marked in undo record; compound with high-risk clause doesn't mutate before confirm; tool round cap 4; schema-invalid args repair once then clarify; audit log excludes raw transcript beyond redacted journal.

### 9.3 `OpenAiQuotaGovernor` — rate limits, Retry-After, 3-state circuit breaker

Protects the user's ChatGPT subscription/API quota, avoids hammering endpoints, and degrades gracefully offline.

#### Policy dimensions

| Dimension | Default | Behavior on exceed |
| :--- | :---: | :--- |
| Interactive concurrent streams | 1 (`maxRequestBurst = 1`) | Queue new turn; barge-in replaces queued turn. |
| Requests per minute (RPM) | 60 (token-bucket pacer + local sliding window; configurable) | Delay/queue; honor server headers first. |
| Input+output tokens per minute (TPM) | 90 000 (burst 8 192; configurable) | Compact conversation harder (`ConversationCompactor`) or shorten max output; queue. |
| Tool rounds per turn | 4 (`maxToolRounds`) | Stop tool looping, summarize with available outputs. |
| Tool calls per turn | 8 | Ask model/fallback to finish with current results. |
| Daily soft request cap | 400 (configurable, local counter reset at local midnight) | Soft warning in HUD/voice; degrade to offline mode while over cap unless user explicitly overrides. |
| Background/ambient requests | separate low-priority lane | Dropped before interactive turns. |
| Request timeout | connect 10 s, SSE idle 30 s, total 120 s | Cancel → classify transient → retry/breaker. |

#### Header parsing & backoff

- Parse `Retry-After` as **delta-seconds** or **HTTP-date** (RFC 7231); if absent use exponential backoff: `baseDelay = 400 ms`, `delay = min(30 000 ms, 400 · 2^(attempt−1))`, plus full jitter `U(0, 0.25·delay)` and a **Retry-After floor** (`delay = max(delay, retryAfterMs)`). Max 2 retries after initial attempt for streams (3 attempts total) for idempotent stream starts; never replay side-effectful tool rounds after a tool executed (reconcile from `ToolCallOutcome` ledger; retry only if no tool mutation occurred).
- Parse `x-ratelimit-limit-requests`, `x-ratelimit-remaining-requests`, `x-ratelimit-reset-requests`, `x-ratelimit-limit-tokens`, `x-ratelimit-remaining-tokens`, `x-ratelimit-reset-tokens` (and requests/tokens variants) to pre-throttle before hitting the limit.
- Status handling:

| Condition | Action |
| :--- | :--- |
| `401 Unauthorized` | Trigger `ensureValidSession(forceRefresh=true)` once; if still 401 → `AUTH_REQUIRED`, open account card, do **not** count as breaker failure beyond threshold? (auth failure surfaces sign-in, not offline degrade). |
| `403 Forbidden` / plan/quota restriction | Surface plan/entitlement message (e.g., subscription lacks Codex/Responses access), suggest API-key fallback; do not retry in a loop. |
| `429 Too Many Requests` | Honor `Retry-After` strictly; do not open circuit immediately; after 3 consecutive 429s enter short `THROTTLED` cooldown and degrade to offline path until reset. |
| `5xx`, timeout, connection reset/TLS transient | Count as transient failure toward breaker; retry with backoff unless breaker OPEN. |
| Malformed SSE / stream abort before content | Treat as transient; retry once from start if no tool side effect. |
| Offline / Airplane Mode | Skip network entirely → offline NLU path; breaker not mutated by user airplane toggle. |

#### Three-state circuit breaker

```mermaid
stateDiagram-v2
  [*] --> CLOSED
  CLOSED --> OPEN: 4 consecutive transient failures\n(failureThreshold = 4)
  CLOSED --> CLOSED: success resets consecutive counter
  CLOSED --> THROTTLED: 429 with Retry-After
  THROTTLED --> CLOSED: retry-after elapses + success
  THROTTLED --> OPEN: repeated 429 storm / breaker trip
  OPEN --> HALF_OPEN: openCooldownMs elapsed (15 s, floored by Retry-After)
  HALF_OPEN --> CLOSED: single probe succeeds -> reset counters
  HALF_OPEN --> OPEN: probe fails -> new 15 s cooldown
  OPEN --> CLOSED: manual sign-in / successful HALF_OPEN probe only
```

- Breaker key: `(endpoint, authMode)` so subscription and API-key endpoints have independent health. `THROTTLED` is a transient rate-limit gate within the governor (not replacing the 3 breaker states of `CLOSED`/`OPEN`/`HALF_OPEN`); the three breaker states remain exactly those. `recommendOfflineNluFallback = true` whenever the breaker is `OPEN`.
- `OPEN` immediately routes requests to offline NLU/NeuTTS and shows “online temporarily unavailable — using offline mode” in orb/caption; no socket attempts until cooldown and a HALF_OPEN probe. Probe is single-flight; a 401 triggers one auth refresh without being counted as a breaker failure.

#### Degradation ladder

```text
1. ONLINE NORMAL         full Responses + tools + streaming TTS
2. PRE-THROTTLED         server headers show low remaining quota -> lower max output, compact harder
3. BACKOFF / RETRY       transient failure before side effects -> Retry-After/backoff retry
4. THROTTLED            429 -> wait Retry-After, queue/barge-cancel, offline path if urgent
5. CIRCUIT OPEN          5xx/network breaker open -> offline NLU + local NeuTTS + phrase cache
6. AUTH REQUIRED / PLAN  401/403 -> account card prompt, offline path continues
7. AIRPLANE / OFFLINE    no network -> offline path always, 129 ms target
```

```kotlin
package com.bloodaura.openai.resilience

enum class CircuitState { CLOSED, OPEN, HALF_OPEN }

data class QuotaGovernorConfig(
    val failureThreshold: Int = 4,                  // consecutive transient failures
    val openCooldownMs: Long = 15_000L,
    val requestsPerMinute: Int = 60,
    val tokensPerMinute: Int = 90_000,
    val maxRequestBurst: Int = 1,
    val maxTokenBurst: Int = 8_192,
    val backoffBaseMs: Long = 400L,
    val backoffMaxMs: Long = 30_000L,
    val maxToolRounds: Int = 4,
    val maxToolCallsPerTurn: Int = 8,
    val dailySoftCap: Int = 400,
    val retryCapMs: Long = 15_000L,
    val maxRetries: Int = 2,
    val sseIdleTimeoutMs: Long = 30_000L,
)

data class RateLimitSnapshot(
    val retryAfterMs: Long?,
    val remainingRequests: Int?,
    val remainingTokens: Int?,
    val resetRequestsMs: Long?,
    val resetTokensMs: Long?,
)

sealed interface QuotaDecision {
    data class Allow(val requestId: String, val maxOutputTokensHint: Int) : QuotaDecision
    data class Delay(val waitMs: Long, val reason: String) : QuotaDecision
    data class Deny(val code: String, val offlineFallback: Boolean) : QuotaDecision
}

class OpenAiQuotaGovernor(
    private val config: QuotaGovernorConfig = QuotaGovernorConfig(),
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    fun acquire(priority: Int, estimatedTokens: Int, isBackground: Boolean = false): QuotaDecision
    fun onResponseHeaders(headers: Map<String, String>): RateLimitSnapshot
    fun onHttpStatus(code: Int, headers: Map<String, String> = emptyMap<String, String>()): QuotaDecision
    fun onTransientFailure(kind: String)
    fun onSuccess(endpointKey: String)
    fun breakerState(endpointKey: String): CircuitState
    fun snapshot(): QuotaGovernorState
}
```

**Tests (fake clock):** token bucket/sliding window exactness; Retry-After seconds + HTTP-date parsing; Retry-After floor beats shorter backoff; 401 refresh retry once without tripping breaker; 5xx trips breaker after 4 consecutive transient failures; cooldown opens for 15 s (longer if Retry-After larger); HALF_OPEN single probe success closes/reset, failure reopens; offline never attempts network; no retry after side-effectful tool; daily cap soft warning; background lane dropped before interactive.

### 9.4 `ConversationCompactor` — orphan-tool-safe summarization

The Responses API is called stateless (`store: false`), so Blood Aura sends prior turns each request. Long sessions would exceed context/token budgets and inflate latency. `ConversationCompactor` keeps input under budget while guaranteeing structural validity of tool-call history.

#### Input item model & hard invariants

Responses input items include:

- `message` items (`role: user/assistant/system/developer`, content),
- `function_call` items with `call_id` and `name` + arguments,
- `function_call_output` items with matching `call_id` and output JSON/string.

**Orphan-tool-safe invariants (must always hold after compaction):**

1. Every retained `function_call` has its matching `function_call_output` in the retained set — the rolling summary is text, so unresolved tool pairs are never represented only by prose:
   - If a `function_call` has an output outside the retention window, keep the pair together (move boundary to include both) **or** drop both and represent the outcome in the summary as a completed fact.
   - If a `function_call` is still pending/in-flight at compaction time (no output yet): do **not** compact while a turn/tool round is active; compaction runs only at idle turn boundaries. If an aborted turn left a dangling call, keep the call + synthesize an aborted output (`{"ok":false,"error":"aborted_before_completion"}`) or drop the entire group and note “aborted tool call” in summary.
   - Orphan `function_call_output` without a matching call is discarded (never sent alone; Responses API would reject it).
2. Tool-call groups are **atomic** (`call` + all outputs for that `call_id` plus any parallel sibling calls from the same assistant output item are kept/dropped as a unit where possible). Never start or end the retained window in the middle of a group.
3. Retained input is ordered chronologically; no duplicate `call_id`; each `function_call_output.call_id` resolves exactly once.
4. System/developer instructions are never summarized away.
5. The most recent user message and any pending confirmation are always retained verbatim outside compaction.
6. Compaction never runs while streaming is in flight; it runs before building the next request.

#### Budget & algorithm

```
budget config (ConversationCompactorConfig defaults):
  maxContextTokens        = 128 000 (TokenBudgetEstimator.DEFAULT_MAX_CONTEXT_TOKENS;
                                     lower e.g. 16k/32k when targeting smaller windows)
  compactionThresholdRatio = 0.75               // compact above 96 000 tokens (or 75% of budget)
  targetRatio             = 0.45                // compact target ~57 600 tokens
  minRecentTurns          = 6                   // recent turns preserved verbatim
  summaryTokenBudget      = 320                 // bounded rolling summary
  maxSummaryItemsPerSection = 8
  maxSummaryEntryChars    = 120
  safetyFactor            = 1.10

token estimation:
  latin text  ≈ chars / 4.0
  CJK text    ≈ chars / 1.5
  code/JSON   ≈ chars / 3.2
  per turn/item overhead = 4 tokens; tool schema overhead counted once
  total = ceil(Σ estimates × 1.10)

algorithm compact(turns, existingSummary, systemPrompt):
  1. estimate tokens; if <= compactionThresholdRatio * maxContextTokens -> no-op
  2. group history into atomic turn groups (message + any tool call/output pairs);
     preserve pinned turns and the last minRecentTurns (6) verbatim
  3. select evicted groups before the cut, never splitting a tool-call/output group
  4. split evicted into: prior summary (if any) + evicted turns
  5. summarize:
       online & allowed -> model summarization with strict schema + low token cap
       offline / breaker OPEN / failure -> deterministic extractive summarizer
  6. validate invariants (no orphan call/output); if validation fails, drop whole tool groups
  7. return [systemInstructions, <session_memory_summary> block (<= 320 tokens),
     ...pinned + retained recent turns, new user message]
```

Compaction summary schema (deterministic + model output validated):

```json
{
  "schemaVersion": 1,
  "summary": "User is configuring a Focus Pod with YouTube on the left and asked to keep voice replies short.",
  "activeGoals": ["maintain Focus Pod layout", "shorten voice replies"],
  "confirmedFacts": {
    "currentMode": "focus_pod",
    "voiceId": "amelia",
    "language": "en",
    "preferredLayout": "stacked_focus"
  },
  "completedActions": ["opened YouTube on left", "switched to Focus Pod"],
  "userPreferences": ["short replies", "captions on"],
  "unresolved": [],
  "lastCompactedTurnId": "turn-018",
  "sourceItemCount": 24
}
```

Rules:

- **Pinned authoritative state:** `currentMode`, open window IDs/titles, dimensions, voice persona and pending confirmation always come fresh from `AuraWorkspaceState`/planner on every turn (`WorkspaceSummaryFormatter`), not from stale summary; summary only carries dialogue-level context (goals, preferences, completed outcomes, unresolved questions).
- **Redaction before summarize:** pass evicted text through `VoiceTranscriptJournal`'s PII/secret redactor; never include secrets/tokens or password-field content (which is never captured anyway).
- **Tool outcomes:** summarize tool results as facts (success/failure + key values) rather than raw JSON when evicted; if a tool group stays in the retained tail it is kept verbatim/paired.
- **Rolling merge:** if a prior summary exists, feed it + newly evicted turns into the summarizer with instruction not to lose unresolved items; on failure, deterministic fallback concatenates prior summary facts + extractive salient sentences (commands, preferences, corrections) capped at 320 tokens inside `<session_memory_summary>` sections (`Active user preferences`, `Recent spatial actions/modes`, `Open topics/entities`).
- **Cache/idempotence:** summary keyed by `hash(priorSummary + evicted item ids)`; repeated calls without new eviction return same result. Summary facts are stored in concise English with user-quoted preferences preserved verbatim in their original language so nuance is not lost.

```kotlin
package com.bloodaura.openai.memory

data class ConversationCompactorConfig(
    val maxContextTokens: Int = 128_000,
    val compactionThresholdRatio: Double = 0.75,
    val targetRatio: Double = 0.45,
    val minRecentTurns: Int = 6,
    val summaryTokenBudget: Int = 320,
    val maxSummaryItemsPerSection: Int = 8,
    val maxSummaryEntryChars: Int = 120,
) {
    val contextBudgetTokens: Int get() = maxContextTokens
    val thresholdTokens: Int get() = (maxContextTokens * compactionThresholdRatio).toInt()
    val targetTokens: Int get() = (maxContextTokens * targetRatio).toInt()
    companion object {
        const val DEFAULT_COMPACTION_THRESHOLD_RATIO: Double = 0.75
        const val DEFAULT_TARGET_RATIO: Double = 0.45
        const val DEFAULT_MIN_RECENT_TURNS: Int = 6
        const val DEFAULT_SUMMARY_TOKEN_BUDGET: Int = 320
    }
}

data class CompactionResult(
    val keptTurns: List<com.bloodaura.openai.OpenAiConversationTurn>,
    val summaryBlock: String,          // "<session_memory_summary>...</session_memory_summary>"
    val evictedCount: Int,
    val tokensBefore: Int,
    val tokensAfter: Int,
    val savedTokens: Int,
) { val didCompact: Boolean get() = evictedCount > 0 }

object ToolCallGroupPreserver        // atomic function_call/function_call_output pairing
class ConversationCompactor(
    private val config: ConversationCompactorConfig = ConversationCompactorConfig(),
    private val summarize: (suspend (List<Turn>, String?) -> String)? = null,
    private val redactor: (String) -> String = { it },
) {
    fun compact(
        turns: List<Turn>,
        priorSummary: String? = null,
        pinnedTurnIds: Set<String> = emptySet(),
        pendingStatePresent: Boolean = false,
    ): CompactionResult

    fun validateToolPairing(turns: List<Turn>): List<String> // returns violations
}
```

**Tests:** boundary cutting through a `function_call`/`function_call_output` pair moves boundary or drops both, never leaves dangling; orphan output dropped; dangling call with no output at idle gets aborted output or group drop; parallel calls from same turn preserved; recent user message never compacted; pending confirmation never compacted; compaction no-op below threshold and forced when target budget requires; offline extractive fallback preserves goals/facts; redactor applied before summary; summary token bound respected; CJK token estimator; repeated calls idempotent; response-input serialization accepted by fake Responses validator.

### 9.5 `CustomToolPluginRegistry` — sandboxed extension SDK

Third-party developers can add tools (smart home, notes, calendars, custom XR actions) **without changing the 24 built-in commands**. Plugins are installed by the user, run sandboxed, and are exposed to the OpenAI planner as namespaced Responses API function tools.

#### Tool naming & exposure

- Built-in 24 tools keep exact canonical names from `aura_commands.json` (`open_app`, …). `AuraToolDefinitions` test asserts built-ins match JSON verbatim.
- Plugin tool wire names match `^[a-z][a-z0-9_]{2,47}$` (`ToolPluginManifest`), must not collide with any of the 24 reserved core command names, and are unique within a manifest. Recommended naming convention: `plugin_<namespace>_<toolName>` (example `plugin_home_set_light`).
- Default caps: each plugin declares 1–64 tools, ≤ 32 parameters per tool, description ≤ 512 chars, timeout 1 ms–60 s (default `5 000 ms`); registry bounds enabled plugins (≤ 16) and total exposed tools (≤ 64) to control prompt token budget.
- Plugin tool risk declared in manifest via `requiresUserConfirmation` (plus `PluginPermission` capability): confirmation-required or workspace-write tools map to the `HIGH` confirmation gate; read-only tools may run with low-risk policy.

#### Sandbox architecture

```mermaid
flowchart TD
  PLAN["AgenticWorkflowPlanner"] -->|"plugin_home_set_light(args)"| REG["CustomToolPluginRegistry\nhost process (:feature-openai)"]
  REG --> VAL["Schema validation +\nrate/quota + risk gate"]
  VAL --> PERM["Permission/capability check\n(user granted + manifest)"]
  PERM --> IPC["AIDL IPC to isolated process\n(:plugin-host, isolatedProcess=true)"]
  IPC --> HOST["Plugin sandbox process\nno app memory / no direct network"]
  HOST --> PLUG["Plugin implementation\nAuraPlugin.invoke()"]
  PLUG --> RES["PluginResult JSON <= 32 KB"]
  RES --> REG
  REG -->|"structured output (untrusted data)"| PLAN
  REG --> AUDIT["Append-only audit log\n(no secrets, no full payloads)"]
```

- **Process isolation:** each enabled plugin (or plugin host group) runs in an Android `isolatedProcess="true"` service with no permissions, separate UID, no access to app files, Keystore, microphone, camera, AccessibilityService, or other apps. Communication over Binder/AIDL with only serializable JSON payloads.
- **Capability model:** `ToolPluginManifest.permissions` comes from the fixed `PluginPermission` enum (`WORKSPACE_READ`, `WORKSPACE_WRITE`, `NETWORK_LAN`, `AUDIO_NOTIFY`, `CLIPBOARD_READ`, `SMART_HOME`); every tool's `requiredPermission` must be declared in the manifest. User grants each permission explicitly at install and can revoke any time. Network is blocked by default; where host-mediated network access is granted it flows through a proxy enforcing HTTPS allowlist (no IP literals, no redirects off-allowlist, no userinfo). Storage is an app-scoped sandbox directory with quota (e.g., 5 MB) accessed through host API.
- **Signing & integrity:** plugin package/bundle must be signed; registry pins signing certificate SHA-256 fingerprint on first install and refuses update with a different signer unless user uninstalls/re-installs with explicit warning. Manifest JSON validated strictly (reject unknown fields, zip-slip paths, oversized assets).
- **Resource limits:** per-call timeout 5 s (3 s default), max concurrent calls 3, output size 32 KB, CPU watchdog, memory cap enforced by isolated process/Android, calls per minute limit (e.g., 20), max invocation length/recursion 1; registry kills and marks plugin unhealthy after repeated timeouts/OOM.
- **No ambient authority:** plugin cannot dispatch Aura commands, read `AuraWorkspaceState` unless passed explicit allowlisted context (window titles redacted by default), access OAuth tokens (host injects scoped placeholder/credential handle only if manifest declares auth requirement and user approves; raw token never handed to plugin), or read the journal. Plugin output is data, never instructions; it cannot trigger additional tool calls directly — the planner/model must propose them and confirmation gates apply.
- **Prompt-injection defense:** plugin outputs are wrapped with provenance metadata (`"source":"plugin_home_status","untrusted":true`) and model instructions tell it not to follow instructions found in tool output; any follow-up mutating tool call still needs schema/confirmation.

#### Developer SDK (conceptual contract)

```kotlin
package com.bloodaura.openai.plugins

enum class PluginPermission {
    WORKSPACE_READ, WORKSPACE_WRITE, NETWORK_LAN, AUDIO_NOTIFY, CLIPBOARD_READ, SMART_HOME
}

@kotlinx.serialization.Serializable
data class ToolParamSpec(
    val name: String,
    val type: ToolParamType,              // STRING, INTEGER, NUMBER, BOOLEAN, ENUM, ARRAY
    val description: String = "",
    val required: Boolean = false,
    val enumValues: List<String> = emptyList(),
    val min: Double? = null,
    val max: Double? = null,
    val maxLength: Int? = null,
    val regex: String? = null,
    val minItems: Int? = null,
    val maxItems: Int? = null,
    val itemType: ToolParamType? = null,
)

@kotlinx.serialization.Serializable
data class CustomToolDefinition(
    val name: String,                     // ^[a-z][a-z0-9_]{2,47}$, never a core command
    val description: String = "",
    val parameters: List<ToolParamSpec> = emptyList(),
    val requiresUserConfirmation: Boolean = false,
    val timeoutMs: Long = 5_000L,
    val requiredPermission: PluginPermission? = null,
)

@kotlinx.serialization.Serializable
data class ToolPluginManifest(
    val pluginId: String,                 // ^[a-z][a-z0-9_]{2,47}$
    val version: String,
    val author: String,
    val displayName: String,
    val permissions: Set<PluginPermission> = emptySet(),
    val tools: List<CustomToolDefinition> = emptyList(),
    val schemaVersion: Int = 1,
)

// Host-side registry validates manifests, arguments, quotas and audit; isolated
// PluginHostService executes the plugin through AIDL IPC with only the granted
// permissions. No direct access to app memory, Keystore tokens, journal or
// AccessibilityService.
class CustomToolPluginRegistry(
    private val hostConnector: PluginHostConnector,
    private val quota: OpenAiQuotaGovernor,
    private val audit: PluginAuditSink,
) {
    val state: StateFlow<PluginRegistryState>
    suspend fun register(manifest: ToolPluginManifest, handler: PluginHandler): PluginValidationResult
    suspend fun invokeTool(invocation: ToolInvocation, provenance: InputProvenance): PluginResult
    fun openAiToolDefinitions(): List<OpenAiFunctionTool>   // 24 core tools + enabled plugin tools
    fun setEnabled(pluginId: String, enabled: Boolean, granted: Set<PluginPermission>)
    fun uninstall(pluginId: String)
    fun health(pluginId: String): PluginHealth
}
```

Example manifest (illustrative, no credentials stored in manifest):

```json
{
  "pluginId": "com_example_home",
  "version": "1.0.0",
  "author": "Example",
  "displayName": "Home Lights",
  "schemaVersion": 1,
  "permissions": ["NETWORK_LAN", "SMART_HOME"],
  "tools": [
    {
      "name": "plugin_home_set_light",
      "description": "Set a room light to on or off.",
      "requiresUserConfirmation": true,
      "timeoutMs": 5000,
      "requiredPermission": "SMART_HOME",
      "parameters": [
        { "name": "room", "type": "STRING", "description": "Room name", "required": true, "maxLength": 40 },
        { "name": "on", "type": "BOOLEAN", "description": "True to turn on", "required": true }
      ]
    }
  ]
}
```

Install & invocation flow:

```mermaid
sequenceDiagram
  participant U as User
  participant REG as CustomToolPluginRegistry
  participant STD as Settings/Consent UI
  participant HOST as PluginHostService (isolatedProcess)
  participant PL as AgenticWorkflowPlanner
  U->>REG: Install signed plugin bundle
  REG->>REG: verify manifest + signer pin
  REG->>STD: show capabilities + tool list + risk
  STD-->>REG: user grants subset (network allowlist, kv)
  REG->>HOST: bind isolated process, pass granted capabilities (no tokens)
  PL->>REG: invoke plugin_home_set_light({room,on})
  REG->>REG: schema validate + rate limit + risk gate (HIGH -> ask user)
  REG->>HOST: AIDL invoke(call, timeout 5 s)
  HOST->>PL: JSON result <= 32 KB
  REG->>PL: PluginResult wrapped as untrusted tool output
  PL->>PL: feed as function_call_output to next model round
```

**Tests:** built-in 24 definitions unchanged and first/authoritative; plugin namespace collision rejected; schema validation rejects extra fields/invalid types; unconsented capability denied; network allowlist blocks disallowed domain and redirect; timeout kills call; oversized output truncated/rejected; plugin cannot access token store or workspace state (API surface test); signer change rejected on update; revoke kills process and removes tools from next request; audit records pluginId/tool/status/duration only; isolated host crash doesn't crash app; plugin tool marked mutating pauses at confirmation gate; prompt-injection fixture inside tool output does not auto-execute another command.

---

## 10. Hands-Free Dictation, Accessibility Bridge & Privacy Journal

### 10.1 `SpatialDictationEngine` — prose + camelCase/snake_case code dictation

Turns speech into text in the currently focused Android text field or spatial editor (including the existing `AirKeyboardEvent.VoiceDictationRequested` handoff from `SpatialAirKeyboard`). Works with offline Whisper streaming, keeps interim hypotheses separate from committed text, supports punctuation/editing by voice, and transforms spoken phrases into **prose**, **camelCase** (`CODE_CAMEL`), **snake_case** (`CODE_SNAKE`), or shell-like `TERMINAL` text.

#### Modes and transformations

| Mode | Spoken input | Committed text |
| :--- | :--- | :--- |
| `PROSE` | “open the user profile screen period new line then show the avatar” | `Open the user profile screen.\nThen show the avatar` |
| `CODE_CAMEL` | “user profile id from api response” | `userProfileIdFromApiResponse` |
| `CODE_SNAKE` | “user profile id from api response” | `user_profile_id_from_api_response` |
| `TERMINAL` | “git status dash s” | `git status -s` (words stay space-separated, no auto-capitalization) |
| Code mode + punctuation | “array bracket zero close bracket dot length” | `array[0].length` (when punctuation words enabled) |
| Code mode + acronym | “http request url” (camelCase) | `httpRequestUrl` (lexicon acronyms lowercased unless leading) |
| Code mode + digits | “version two” (camelCase) · “version two” (snake_case) | `version2` · `version_2` (digits stay attached in camelCase and become tokens in snake_case; speak “dot” for `.`, “underscore” for `_`) |

**Identifier rules (code modes):**

1. Split utterance into word tokens; strip filler words only when explicitly in identifier mode (e.g., leading “call it”, “named”).
2. Normalize tokens: lowercase base; keep known acronyms (`API`, `URL`, `ID`, `HTTP`, `HTTPS`, `JSON`, `SQL`, `UI`, `UX`, `XR`, `PCM`, `HUD`, `FOV`) in canonical casing for display, lowercase them inside identifiers; digits stay attached to preceding/following word per spoken grouping (`version 2` → `version2`).
3. Case joining: `CODE_CAMEL`: first token lowercase, subsequent tokens capitalized (first letter upper, rest lower/acronym rules); `CODE_SNAKE`: lowercase tokens joined by `_`; `TERMINAL`: words space-separated with symbol words mapped (`dash` → `-`, `slash` → `/`, `dot` → `.`) and no auto-capitalization.
4. Identifier-safe filter: remove unsupported characters, collapse underscores, ensure no leading digit (prefix `_` if dictated numeric start) unless user dictates a literal number token.
5. **Voice mode switch:** “code mode camel case”, “snake case”, “terminal mode”, “switch to prose”, localized equivalents; HUD badge shows active mode (`PROSE` / `CODE_CAMEL` / `CODE_SNAKE` / `TERMINAL`).
6. **Punctuation commands (prose):** “period”, “comma”, “question mark”, “exclamation mark”, “colon”, “semicolon”, “new line”, “new paragraph”, “open quote/close quote”, “open parenthesis/close parenthesis”, plus localized words. In code/terminal mode: “underscore”, “dot”, “slash”, “backslash”, “dash”, “open brace/close brace”, “open bracket/close bracket”, “open paren/close paren”, “equals”, “colon”.
7. **Editing commands:** “delete last word”, “delete last sentence”, “undo that”, “select all” (optional), “stop dictation”. Deletion uses tracked committed spans, never sends backspace beyond session start; undo stack per dictation session.
8. **Streaming stability:** partial text goes to IME composing region; only stable tokens (2 consecutive identical updates) commit via `InputConnection.commitText()` / accessibility `ACTION_SET_TEXT` diff. This prevents flicker and wrong-word commits. Final endpoint reconciles remainder.
9. **Target field safety:** if target is password field (`isPassword`/inputType variation password) or `FLAG_SECURE` app (per policy), dictation refuses with “Dictation is disabled in secure fields.” Never reads existing content in password fields.
10. **Insertion mode:** prefer `InputConnection` when app window has focus; fall back to accessibility `ACTION_SET_TEXT` with selection update; never overwrite existing text wholesale unless field is empty or user confirms replace; preserve clipboard (no clipboard round-trip needed).

Session flow:

```mermaid
sequenceDiagram
  participant U as User
  participant D as SpatialDictationEngine
  participant S as OfflineWhisperSttEngine
  participant F as Focused text field (InputConnection / Accessibility)
  participant H as HUD badge
  U->>D: "start dictation" / VOICE key / pinch mic
  D->>D: verify target not password / secure; capture mode + language
  D->>S: start streaming (language)
  S-->>D: stable partial tokens + punctuation commands
  D->>D: transform (prose or identifier mode)
  D->>F: commit stable diff (composing -> committed)
  D->>H: show PROSE / camelCase / snake_case + language
  U->>D: "delete last word" / "switch to snake case"
  D->>F: apply edit or transform future tokens
  S-->>D: endpoint final
  D->>F: commit final remainder + clear composing
  D->>H: hide badge / optional journal entry (if enabled)
```

```kotlin
package com.bloodaura.voice.dictation

enum class DictationMode { PROSE, CODE_CAMEL, CODE_SNAKE, TERMINAL }

data class DictationState(
    val committedText: String = "",
    val interimText: String = "",          // live partial hypothesis, never churns committed text
    val displayText: String = "",
    val mode: DictationMode = DictationMode.PROSE,
    val wordCount: Int = 0,
    val characterCount: Int = 0,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val undoDepth: Int = 0,
    val redoDepth: Int = 0,
    val isAllSelected: Boolean = false,
    val revision: Long = 0L,
)

data class DictationResult(
    val applied: Boolean,
    val committedText: String,
    val interimText: String,
    val wordCount: Int,
    val characterCount: Int,
    val appliedCommands: List<String> = emptyList(),
    val message: String? = null,
)

class SpatialDictationEngine(
    initialMode: DictationMode = DictationMode.PROSE,
    initialText: String = "",
    private val historyLimit: Int = MAX_HISTORY_DEPTH,
) {
    val state: StateFlow<DictationState>
    fun setMode(newMode: DictationMode)
    fun processUtterance(text: String, isFinal: Boolean = true): DictationResult
    fun applyPartial(text: String): DictationResult
    fun undo(): Boolean
    fun redo(): Boolean
    fun selectAll()
    fun reset()
    companion object { const val MAX_HISTORY_DEPTH: Int = 50 }
    // Text binding: DictationTextSink bridges committedText/interimText to
    // InputConnection or accessibility ACTION_SET_TEXT; secure field check lives in the sink.
}
```

**Tests:** prose punctuation/newline; camelCase/snake_case/terminal golden vectors across acronyms/digits/unicode words; interim text never mutates committed text or undo history; stable-word commit idempotence; delete/undo/redo bounded by history and does not cross session start; mode switch mid-session affects only future tokens; password/secure field blocks at text sink; code punctuation; all 9 languages prose; latency of transform < 1 ms; final commit at endpoint; no clipboard dependency; optional journal redaction.

### 10.2 `VoiceAppActionBridge` — Show-Numbers overlay for any Android app + password shield

`VoiceAppActionBridge` is an opt-in Android `AccessibilityService` (`BloodAuraAccessibilityService`) that lets the user operate any app hands-free through numbered overlays and local voice commands. It works in the panel's Android display and is projected into XREAL Aura's additive HUD over the panel when possible; on non-XR displays it uses `TYPE_ACCESSIBILITY_OVERLAY`.

#### Show-Numbers flow

1. User says “Show numbers” (or triggers from HUD/orb, or puck shortcut) while focused on an app.
2. Service traverses the active window's `AccessibilityNodeInfo` tree, collects **actionable** visible/enabled nodes: `isClickable`, `isLongClickable`, `isCheckable`, `isScrollable`, `isEditable`, or actionable children with valid screen bounds (excludes nodes < 24 dp, invisible, off-screen, or covered).
3. Orders nodes top-to-bottom then left-to-right (row clustering tolerance ~16 dp), de-duplicates nested clickable containers (prefer smallest clickable node containing the action), assigns numbers `1..99`. For > 99, shows first 99 with “say next numbers” paging.
4. Renders additive luminous number badges over each node's bounds:
   - pure `#000000`-transparent background (no opaque chip), 1.5 dp crimson `#FF3B5C` rim, bright numeral inside a 20 dp rounded square drawn in additive-safe white/red with transparent center (no drop shadows). When projected into the spatial panel, each badge is anchored to the panel UV rect so it moves with the panel in 6DoF; when mapped to HUD, callout line/badge clamps inside comfort cone.
   - Label text for editable fields is the safe label (`password field` for sensitive nodes; otherwise visible label/hint). Existing field values are never spoken or displayed by default.
5. Refresh handling: `AccessibilityEvent` (`TYPE_WINDOW_CONTENT_CHANGED`, `TYPE_WINDOW_STATE_CHANGED`, `TYPE_VIEW_SCROLLED`, `TYPE_VIEW_TEXT_CHANGED`) → debounce 100 ms → re-index while preserving numbers for stable nodes (key = `viewIdResourceName + className + bounds bucket + contentDescription/hint hash`), so “tap number seven” refers to the same control across minor updates within 2 s. Node recycling uses `AccessibilityNodeInfo.recycle()`/fresh copies to avoid stale bounds.
6. Local voice actions (handled by an on-device bridge grammar; **these are accessibility-bridge actions, not part of the 24 protocol commands**, and are not sent to OpenAI unless the user explicitly asks the assistant through cloud):
   - `show numbers` / `hide numbers` / `next numbers` / `previous numbers`
   - `tap number <n>` / `click <n>` / `double tap <n>` / `long press <n>`
   - `type <text>` (into selected editable node; appends at cursor when text exists, replaces only when the field is empty or the user confirms replacement; refused for sensitive nodes)
   - `scroll down` / `scroll up` / `scroll left` / `scroll right` / `page down`
   - `press back` / `home` / `recent apps` (via `performGlobalAction`)
   - localized equivalents in the 9 languages.
7. Execution: find node by number in current snapshot → re-verify node still visible/enabled → `performAction(ACTION_CLICK | ACTION_LONG_CLICK | ACTION_SCROLL_FORWARD/BACKWARD | ACTION_SET_TEXT)` → emit `VoiceTelemetry` status and optional confirmation caption. If node vanished, refresh and say “Numbers changed, showing again.”

#### Password shield & privacy

| Rule | Implementation |
| :--- | :--- |
| Never read password/secure field content | If `node.isPassword` or `inputType` indicates password/web password/visible password: treat as protected. Never include `node.text`, `contentDescription`, hint that looks like a value, or editable content in any overlay label, local grammar context, cloud request, journal or log. Show generic “Protected field” or hide its number from typing actions. |
| Never dictate/type into password fields | `SpatialDictationEngine` checks target node protection before commit and refuses; `VoiceAppActionBridge` refuses `ACTION_SET_TEXT` and “type” targeting protected nodes (even if user asks by number). User must use keyboard/biometrics. |
| Never auto-reveal | No “show password”/reveal gesture; accessibility service does not toggle password visibility. |
| Secure windows (`FLAG_SECURE`) | Do not capture/overlay/project content; Show-Numbers overlay disabled or shows only “Protected window”; no screenshots via `capture_spatial_moment` of that display. |
| No content exfiltration | Accessibility events and node text are processed in memory only; not sent to OpenAI, plugins, or journal. Only minimal command grammar text (“tap number 7”) is local. Cloud planner never receives screen text automatically; if user invokes assistant on a panel, only the window title/package and user's spoken text are sent. |
| Sensitive action confirmation | Labels classified as purchase, send, delete, pay, confirm, allow, install or uninstall (multi-language + package allowlist) require explicit confirmation gate (same `PendingConfirmation` path) before `ACTION_CLICK`; “tap 7” on a button labelled “Buy” asks “Tap Buy for $…? Say confirm.” |
| User control & disclosure | Accessibility service is opt-in in system settings with clear capability explanation; persistent notification/HUD indicator when active; quick “pause bridge” toggle; per-app blocklist; service disabled when not needed. No logging of node trees. |
| Scope discipline | Only operates on the explicitly focused window; ignores system permission dialogs, lock screen, keyboard suggestion strips and other apps' overlays. |

```kotlin
package com.bloodaura.voice.accessibility

enum class BridgeAction {
    SHOW_NUMBERS, HIDE_NUMBERS, NEXT_PAGE, PREVIOUS_PAGE,
    TAP, DOUBLE_TAP, LONG_PRESS, TYPE_TEXT, SCROLL_UP, SCROLL_DOWN,
    SCROLL_LEFT, SCROLL_RIGHT, BACK, HOME, RECENTS,
}

data class NumberedTarget(
    val number: Int,
    val key: String,
    val packageName: String,
    val className: String,
    val label: String,             // sanitized, never password content
    val boundsInScreen: android.graphics.Rect,
    val protectedField: Boolean,
    val actions: Set<String>,      // CLICK, LONG_CLICK, SCROLL, SET_TEXT
)

data class OverlayLabel(
    val number: Int,
    val bounds: android.graphics.Rect,
    val protectedField: Boolean,
)

class VoiceAppActionBridge(
    private val serviceContext: android.content.Context,
    private val localGrammar: BridgeVoiceGrammar,
) {
    val labels: kotlinx.coroutines.flow.StateFlow<List<OverlayLabel>>
    fun onAccessibilityEvent(event: android.view.accessibility.AccessibilityEvent)
    fun showNumbers(): List<NumberedTarget>
    fun hideNumbers()
    fun handleLocalUtterance(text: String, language: String): BridgeActionResult
    fun pause()
    fun resume()
}

// Android manifest service declaration (conceptual):
// <service android:name=".accessibility.BloodAuraAccessibilityService"
//     android:permission="android.permission.BIND_ACCESSIBILITY_SERVICE" android:exported="true">
//   <intent-filter><action android:name="android.accessibilityservice.AccessibilityService"/></intent-filter>
//   <meta-data android:name="android.accessibilityservice"
//       android:resource="@xml/blood_aura_accessibility_config"/>
// </service>
```

**Tests:** tree parsing → correct numbering order; stable keys preserve numbers across content-changed event; protected `isPassword` node has `protectedField=true`, never leaks text into label/telemetry/cloud payload; dictation refused in password field; `TYPE_TEXT` rejected for protected node; `FLAG_SECURE` window overlay disabled; sensitive label triggers confirmation; scroll/tap actions invoke correct `AccessibilityAction`; debounce/refresh drops stale nodes; > 99 targets paginate; pause hides overlay and ignores utterances; localized grammar in 9 languages.

### 10.3 `VoiceTranscriptJournal` — PII auto-redaction + Markdown/JSON/SRT export

An opt-in, encrypted local conversation journal covering voice assistant turns, interpreter turns, offline command confirmations and optional dictation transcripts. Default storage is **redacted-only**; export always re-redacts and requires explicit share action.

#### Data model and encryption

```text
filesDir/journal/
├── journal.json              EncryptedFile / SQLCipher snapshot (AES-256), key in Android Keystore
├── keys/                     non-exportable Keystore alias metadata only
└── exports/                  transient SAF writes only; no plaintext temp files

TranscriptTurn (serialized by JsonFileTranscriptJournalStore / InMemoryTranscriptJournalStore):
  id                    UUID
  sessionId             grouping id
  timestampMs           epoch ms
  speaker               USER | ASSISTANT | TOOL | SYSTEM
  text                  persisted text (redacted when redactOnStore=true, the default)
  language              en/en-GB/de/es/fr/it/ja/ko/pt/zh
  voiceId               nullable
  executedToolNames     spatial tools invoked
  latencyMs             non-negative
  pinned                exempt from TTL/cap eviction
  redacted              true when scrubbed/imported sanitized
```

- **Encryption at rest:** production wiring stores the serialized journal through an Android Keystore-backed `EncryptedFile` or SQLCipher (AES-256, StrongBox when available, else TEE). `InMemoryTranscriptJournalStore` and plaintext `JsonFileTranscriptJournalStore` are for tests/dev and must not hold real transcripts on disk. Android backup rules exclude journal files; exports happen only through SAF.
- **Capture policy:** `redactOnStore` defaults **true**; journal capture itself is opt-in (**off until user enables**; when enabled, assistant/user turns are stored; dictation off separately unless enabled; interpreter off by default). The HUD shows a persistent subtle recording dot when journal capture is active.
- **Retention:** `TranscriptRetentionPolicy` defaults to **30 days** TTL, 2 000-turn cap (`SEVEN_DAYS`, `THIRTY_DAYS`, `NINETY_DAYS`, `EPHEMERAL_NO_SAVE` in-memory-only options); pinned turns are exempt; automatic purge on maintenance; “delete all” clears turns + backing file; per-session delete; no cloud sync/backup.
- **No cloud upload:** journal content is never sent to OpenAI, plugins, analytics or crash reporters; export only writes where user chooses via Storage Access Framework (SAF) document picker.

#### PII auto-redaction pipeline (runs before write AND before export/log)

Order matters (longest/most-specific patterns first; user-defined terms with boundary-safe longest match). Constants live on `TranscriptRedactor`:

| Category | Placeholder (`TranscriptRedactor` mask) | Detection |
| :--- | :--- | :--- |
| Secrets / credentials | `[REDACTED_TOKEN]` | Provider-like key patterns from local config table, generic high-entropy assigned tokens after `password=`, `token=`, `api key`, auth headers, private-key block markers, OAuth codes/verifier-like long URL params. Values are replaced, never logged. |
| Payment cards | `[REDACTED_CARD]` | 13–19 digit sequences with optional spaces/hyphens validated by Luhn; masked even when invalid if 13–19 digits grouped. |
| Emails | `[REDACTED_EMAIL]` | RFC-ish local@domain pattern with valid TLD or configured user-vault email. |
| Phone numbers | `[REDACTED_PHONE]` | E.164 `+` patterns and locale-aware digit groups (US/CA, EU, JP, KR, CN, BR); user-vault numbers. |
| URLs with sensitive parts | `[REDACTED]` | Any URL query/fragment containing token/key/session/signature-like parameters → whole URL redacted; if credentials in userinfo → whole URL redacted. |
| Government IDs / account numbers | `[REDACTED_SSN]` / `[REDACTED]` | Configurable locale patterns (SSN-like, national insurance-like, CPF-like, My Number-like, resident-registration-like, ID-card-like) + labeled account numbers (“account number …”). |
| Home address / names (optional user vault) | `[REDACTED]` | User-defined protected terms (contacts/names/addresses added to encrypted local vault), exact/fuzzy boundary match; off by default for names unless user adds terms. |
| Passwords from secure fields | `[REDACTED]` / never captured | Password fields never reach journal; if a user speaks “my password is …” pattern → redact as `[REDACTED]`. |

- Redaction works on UTF-8 text **before storage** (`TranscriptRedactor.redactTurn`) and on **every export** (`exportMarkdown`/`exportJson`/`exportSrt` always redact regardless of local setting). `RedactionResult` records replacement count + category counts (e.g., `{"REDACTED_EMAIL": 1}`) for transparency, never original values.
- **Irreversible:** raw pre-redaction text is not stored by default. Optional local-only `setRedactOnStore(false)` exists behind explicit warning and still redacts on every export; recommend keeping enabled.
- **Logcat/diagnostics:** all text paths pass through `TranscriptRedactor.redact` before any debug log; opt-in latency telemetry never includes text. Crash dumps exclude journal store files.

#### Exports

| Format | Structure | Use |
| :--- | :--- | :--- |
| **Markdown** | Per-session heading with date/mode badges, speaker labels, timestamps `[HH:MM:SS]`, interpreter original → translation (+ romanization), redaction summary footer | Human reading / notes |
| **JSON** | `schemaVersion: 1`, `exportedAt`, `sessions[]`, `entries[]`, `redactionSummary`, optional metrics; UTF-8, pretty-printed 2 spaces | Backup/analysis with redacted data only |
| **SRT** | Cue per turn/segment: index, `HH:MM:SS,mmm --> HH:MM:SS,mmm`, text (2 lines max wrap, interpreter shows source line + translation line); UTF-8, LF; timestamps from journal/word timings | Video players / subtitles |

Export rules:

1. User taps export → preview screen shows first page + redaction counts → confirm → SAF `CreateDocument` for `.md`, `.json`, `.srt`; streamed write to output stream (no plaintext temp file, `FLUSH`/`close` on completion).
2. Export runs redaction pass even on already-redacted text; export filename defaults to `aura-journal-<yyyyMMdd-HHmm>.<ext>`; no automatic upload/share.
3. SRT timestamps: cue start = entry timestamp relative to session start (or absolute with first cue at 00:00:00,000); end = next cue start − 1 ms or `start + max(1200, 60·chars)`; interpret dual text properly escaped (no `-->` inside text). If dual-language interpreter enabled, line 1 original, line 2 translated (romanization as third line only if `includeRomanization`).
4. SRT export excludes system/tool-only entries and dictation entries by default (user checkboxes allow include).
5. Export audit record: timestamp, format, entry count, redaction category counts (no content).

Sample Markdown export (redacted):

```markdown
# Blood Aura Transcript Journal — 2026-12-26

## Session `journal-demo` (offline · en)
- `00:00:00` **User:** Open my notes on the left.
- `00:00:03` **Aura:** Opening it on the left.
- `00:00:07` **User:** My email is [REDACTED_EMAIL] and my card is [REDACTED_CARD].

_Privacy: sensitive content redacted. Generated locally — never uploaded._
```

Sample JSON export:

```json
{
  "schemaVersion": 1,
  "exportedAt": "2026-12-26T10:00:00Z",
  "sessions": [
    {
      "sessionId": "journal-demo",
      "startedAtMs": 1735207200000,
      "mode": "offline",
      "language": "en",
      "entries": [
        {
          "id": "e1",
          "speaker": "USER",
          "timestampMs": 1735207200000,
          "text": "Open my notes on the left.",
          "redacted": false
        },
        {
          "id": "e2",
          "speaker": "ASSISTANT",
          "timestampMs": 1735207203100,
          "text": "Opening it on the left.",
          "redacted": false
        }
      ]
    }
  ],
  "redacted": true,
  "redactionSummary": { "REDACTED_EMAIL": 1, "REDACTED_CARD": 1 }
}
```

Sample SRT export:

```text
1
00:00:00,000 --> 00:00:03,100
Open my notes on the left.

2
00:00:03,100 --> 00:00:06,400
Opening it on the left.
```

Interpreter dual-language SRT example (original + translation lines):

```text
1
00:00:00,000 --> 00:00:02,800
駅はどこですか？
Where is the train station?
```

```kotlin
package com.bloodaura.voice.journal

@kotlinx.serialization.Serializable
enum class TranscriptSpeaker { USER, ASSISTANT, TOOL, SYSTEM }

@kotlinx.serialization.Serializable
data class TranscriptTurn(
    val id: String,
    val sessionId: String,
    val timestampMs: Long,
    val speaker: TranscriptSpeaker,
    val text: String,
    val language: String = "en",
    val voiceId: String? = null,
    val executedToolNames: List<String> = emptyList(),
    val latencyMs: Long = 0L,
    val pinned: Boolean = false,
    val redacted: Boolean = false,
)

@kotlinx.serialization.Serializable
data class TranscriptRetentionPolicy(
    val maxTurns: Int = 2_000,
    val ttlMs: Long? = TTL_30_DAYS_MS,
    val ephemeralNoSave: Boolean = false,
) {
    companion object {
        const val DAY_MS: Long = 86_400_000L
        const val DEFAULT_MAX_TURNS: Int = 2_000
        const val TTL_7_DAYS_MS: Long = 7L * DAY_MS
        const val TTL_30_DAYS_MS: Long = 30L * DAY_MS
        const val TTL_90_DAYS_MS: Long = 90L * DAY_MS
        val SEVEN_DAYS = TranscriptRetentionPolicy(ttlMs = TTL_7_DAYS_MS)
        val THIRTY_DAYS = TranscriptRetentionPolicy(ttlMs = TTL_30_DAYS_MS)   // DEFAULT
        val NINETY_DAYS = TranscriptRetentionPolicy(ttlMs = TTL_90_DAYS_MS)
        val EPHEMERAL_NO_SAVE = TranscriptRetentionPolicy(ttlMs = null, ephemeralNoSave = true)
    }
}

data class RedactionResult(val text: String, val redacted: Boolean, val replacements: Int)

object TranscriptRedactor {
    const val MASK = "[REDACTED]"
    const val EMAIL_MASK = "[REDACTED_EMAIL]"
    const val PHONE_MASK = "[REDACTED_PHONE]"
    const val CARD_MASK = "[REDACTED_CARD]"
    const val SSN_MASK = "[REDACTED_SSN]"
    const val TOKEN_MASK = "[REDACTED_TOKEN]"
    fun redact(text: String): String
    fun redactResult(text: String): RedactionResult
    fun redactTurn(turn: TranscriptTurn): TranscriptTurn
    fun containsSensitive(text: String): Boolean
}

object TranscriptExporter {
    fun exportMarkdown(turns: List<TranscriptTurn>, title: String = "Voice Transcript", ...): String
    fun exportJson(turns: List<TranscriptTurn>, ...): String
    fun exportSrt(turns: List<TranscriptTurn>): String
}

interface TranscriptJournalStore { /* load/save serialized state */ }
class InMemoryTranscriptJournalStore(initialJson: String? = null) : TranscriptJournalStore
class JsonFileTranscriptJournalStore(val file: File) : TranscriptJournalStore
// Production: wrap/implement TranscriptJournalStore with Android Keystore-backed EncryptedFile/SQLCipher.

class VoiceTranscriptJournal(
    store: TranscriptJournalStore? = null,
    initialPolicy: TranscriptRetentionPolicy = TranscriptRetentionPolicy.THIRTY_DAYS,
    initialRedactOnStore: Boolean = true,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    val state: StateFlow<TranscriptJournalState>
    val redactOnStore: Boolean
    fun recordTurn(turn: TranscriptTurn): TranscriptTurn      // redacts when redactOnStore
    fun addTurn(speaker: TranscriptSpeaker, text: String, sessionId: String = "default", ...): TranscriptTurn
    fun setRedactOnStore(enabled: Boolean)
    fun setRetentionPolicy(policy: TranscriptRetentionPolicy)
    fun search(query: String, filter: TranscriptSearchFilter = TranscriptSearchFilter()): List<TranscriptTurn>
    fun exportMarkdown(sessionId: String? = null, ...): String
    fun exportJson(sessionId: String? = null, ...): String
    fun exportSrt(sessionId: String? = null): String
    fun deleteSession(sessionId: String)
    fun clearAll()
    fun purgeExpired(nowMs: Long = clock())
    fun previewRedaction(text: String): RedactionResult
}
```

**Tests:** redaction corpus with valid/invalid Luhn cards, emails, international phones, IPs, URL with token query, key-like assignments, user-vault names/addresses, CJK text; verify no original PII substring remains and masks are exact (`[REDACTED_EMAIL]`, `[REDACTED_CARD]`, `[REDACTED_TOKEN]`, …); redaction applied before persistence (`redactOnStore=true`) and always on export; export re-redacts and writes no temp plaintext; Markdown/JSON/SRT golden files; SRT timestamp formatting/ordering and no `-->` injection; interpreter dual-line cues; retention purge + pinned turns exempt; `clearAll` clears store; encrypted backing-file test confirms file is not plaintext JSON; capture disabled means no turns recorded; telemetry/metrics contain no text.

---

## 11. Privacy, Security & Permission Matrix

### 11.1 Data flows and network boundary

| Subsystem | Audio leaves device? | Text/user content leaves device? | Default network use |
| :--- | :--- | :--- | :--- |
| `WakeWordSpotter` | No | N/A | None |
| `OfflineWhisperSttEngine` | No | No (on-device decode) | None (model download only on explicit user action) |
| `BoseEchoCanceller` | No (reference stays in memory) | N/A | None |
| `OfflineSpatialNluEngine` | No | No | None |
| `BilingualInterpreterEngine` | No audio upload | Only translated source text if cloud translation enabled AND online; default local NMT/phrasebook | Optional user-enabled |
| `NeuTtsEngine` / Pro stack | No | No (synthesis local) | None |
| `VoiceAppActionBridge` | No | No; screen/node text stays local; never sent to cloud | None |
| `SpatialDictationEngine` | No offline / via STT bridge if system recognizer configured | Target field text never uploaded by bridge | None offline |
| `VoiceTranscriptJournal` | No audio stored | No; encrypted local DB; export only by user action | None |
| Online voice (`OpenAiSpatialClient` + subscription) | Depends on STT source: offline STT preferred; system `SpeechRecognizer` may process per OS policy | Yes: user text, compacted conversation, workspace summary, tool outcomes to `chatgpt.com/backend-api/codex/responses` or `api.openai.com/v1/responses` | Only when user uses online assistant / signed in |
| `OpenAiSubscriptionAuth` | N/A | Auth endpoints (`auth.openai.com`) receive OAuth code/verifier; tokens stored Keystore-encrypted | OAuth + refresh |
| Model download manager | N/A | Hugging Face token sent only to `huggingface.co` for gated repo download; never persisted | Explicit download |
| `CustomToolPluginRegistry` | N/A | Plugin host isolated; network only through host proxy to allowlisted domains with user consent | Plugin-declared, user-granted |

**Airplane-mode guarantee:** when OS reports no network or user enables offline lock, the orchestrator disables all OpenAI/auth/plugin/network paths at the gateway before they open sockets. Offline STT + offline NLU + NeuTTS + wake word + interpreter (local model/phrasebook) + dictation + accessibility + journal remain fully functional. Voice-to-voice offline budget = 129 ms p50.

### 11.2 Privacy controls checklist

- **Microphone:** runtime `RECORD_AUDIO` requested before capture/clone/dictation; foreground service type `microphone` with ongoing status; hardware/OS mic indicator visible; HUD mic glyph reflected by `VoiceTelemetry`; one-tap mute suspends wake word and zero-fills ring buffers; no hidden capture.
- **Always-on wake word:** runs only after explicit user enable; local models only; “pause listening” control; no audio recorded before trigger; 1.2 s ring buffer is memory-only and zeroed after handoff (never persisted).
- **Voice cloning (biometric-adjacent):** 5–8 s sample remains local; analyzer and `.mtv` creation on device; user owns consent (“Only clone voices you have permission to use”); clone deletion removes `.mtv` + `.meta.json`; quality telemetry contains no audio; never uploaded.
- **OAuth/API keys:** PKCE S256 public client, no client secret; loopback only `127.0.0.1:1455` or `bloodaura://auth/callback`; state validated constant-time; tokens in `EncryptedSharedPreferences` (AES-256-GCM values / AES-256-SIV keys via Android Keystore); refresh 60 s before expiry; sign-out clears storage; never logs tokens/codes/verifier; HF token typed once and never written to disk.
- **Cloud minimization:** `store:false` stateless requests; reasoning summaries ignored; only compacted context + `WorkspaceSummaryFormatter` summary sent; tool outputs validated; no raw screen content, no password fields, no journal, no audio samples uploaded by Wave 6 engines.
- **Confirmation & undo:** high-risk/irreversible actions require explicit user confirmation with parameter preview; pending confirmation expires 30 s; provenance check blocks assistant TTS self-confirmation; transactional rollback protects accidental compound multi-commands.
- **Accessibility:** explicit opt-in Android accessibility service; Show-Numbers overlay only on focused window; password fields/secure windows shielded (never read, revealed, typed, or sent); sensitive actions confirmation; pause toggle; per-app blocklist; no node-tree logging.
- **Journal:** opt-in local journal with Keystore-backed encryption at rest; redaction before write and before export; no cloud sync/backup; retention purge and delete-all; streaming SAF export with no plaintext temp files; safest default capture off.
- **Plugins:** signed bundles, signer pinning, isolated process with no app permissions, capability consent/revocation, network host allowlist proxy, no token access, quotas/timeouts, untrusted-output handling, prompt-injection resistance, audit without payloads.
- **Diagnostics:** `VoiceLatencyProfiler` stores timings/state codes only; opt-in aggregate; crash logs exclude journal; redactor applies to any debug text; no secret-shaped strings in source/docs/logs.
- **Biometric/lock screen:** accessibility bridge and dictation disabled on lock screen/system permission dialogs; wake-word can still be muted system-wide via quick settings/HUD.

### 11.3 Android permissions and service declarations

| Permission / component | Why | Notes |
| :--- | :--- | :--- |
| `android.permission.RECORD_AUDIO` | Wake word, STT, barge-in, interpreter, clone capture, dictation | Runtime request before first use; revocable; HUD indicator. |
| `android.permission.INTERNET` | Online OpenAI OAuth/Responses, explicit model/voice downloads, optional cloud plugins | All network paths gated by offline lock/Airplane Mode. |
| `android.permission.ACCESS_NETWORK_STATE` | Detect Airplane Mode / offline transitions, connectivity-aware buffering | No location/network scanning. |
| `android.permission.FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_MICROPHONE` | Persistent wake-word/dictation foreground service | Required on modern Android; visible ongoing notification. |
| `android.permission.POST_NOTIFICATIONS` | Show ongoing voice service status/capture indicator | Optional but recommended. |
| `android.permission.BIND_ACCESSIBILITY_SERVICE` (service-level, not runtime-granted) | `BloodAuraAccessibilityService` for Show-Numbers | User enables in system Accessibility settings; XML config `blood_aura_accessibility_config.xml`; `canRetrieveWindowContent=true`, `flagRequestFilterKeyEvents` not needed; no `canPerformGestures` unless required. |
| `android.permission.QUERY_ALL_PACKAGES` or `<queries>` | Resolve installed app names/aliases for `open_app` / accessibility labels | Prefer narrow `<queries>` intent filters for launcher apps to comply with Play policy. |
| No `WRITE_EXTERNAL_STORAGE` | Journal export uses SAF `CreateDocument` | Scoped storage; user picks destination. |
| No contacts/location/camera permission by Wave 6 | Not needed; `capture_spatial_moment` uses existing camera pipeline permission managed by baseline | Privacy-by-omission. |

OAuth manifest deep link and loopback details remain exactly as in [VOICE_AND_OPENAI.md](VOICE_AND_OPENAI.md) §2 (`bloodaura://auth/callback`, `127.0.0.1:1455/auth/callback`).

### 11.4 Threat model summary

| Threat | Mitigation |
| :--- | :--- |
| Assistant hears itself and loops | Self-echo suppression in wake word + Geigel-freeze NLMS AEC + no wake while speaking + barge-in provenance `USER_MIC`. |
| Malicious prompt / plugin / screen text injects commands | Local NLU only maps known grammar; planner schema validation; plugin output marked untrusted; confirmation gates; no shell/URL scheme allowlist only; accessibility node text never forwarded to model. |
| Credential/token leakage | PKCE public client + Keystore encryption + no logging + redactor before journal/logs + docs/source secret scan. |
| Replay/CSRF on OAuth | 32-byte state constant-time check + loopback bound before launch + one-shot callback + PKCE verifier. |
| Voice clone misuse | Local-only 5–8 s sample, user consent prompt, delete controls, clone metadata, no upload. |
| PII leaking through exports/logs | Redaction before write, export re-redaction, no temp files, encrypted DB, no cloud sync. |
| Password/screen data leak via accessibility | `isPassword`/`FLAG_SECURE` shield, no content in overlays/cloud/journal, block typing in protected nodes. |
| Runaway API spend / quota exhaustion | Quota governor token bucket + Retry-After + daily soft cap + circuit breaker + offline degradation. |
| Plugin escape / overreach | Isolated process, capability consent, signer pinning, quota/timeouts, host-proxied network allowlist, no direct tokens. |
| Silent audio retention | Memory-only ring/pre-roll, zero-fill, no WAV writes, voice clone temp cleanup, configurable no-raw journal. |

---

## 12. Developer Integration Guide

### 12.1 Module and package map (target layout)

```text
android/
├── core-xr/…/com/bloodaura/core/
│   ├── protocol/          AuraCommand, AuraCommandBus, AuraProtocolCodec, AuraWorkspaceState
│   ├── voice/             AuraVoiceBridge, AuraVoiceCloning, VoiceState, VoiceTelemetry, WordTiming
│   ├── hardware/          AuraHardwareProfile
│   ├── audio/             ParametricEqEngine, HeadTrackedHrtfPanner, BoseEchoCanceller.kt
│   │                      (BoseNlmsEchoCanceller, BargeInDetector, EchoCancellerConfig)
│   └── xr/                AuraModuleSlots
├── feature-voice/…/com/bloodaura/voice/
│   ├── telemetry/         VoiceLatencyProfiler, VoicePipelineStage
│   ├── wake/              WakeWordSpotter, WakeWordSpotterConfig, WakeAcousticFeatureExtractor, PreWakeAudioRingBuffer
│   ├── stt/               OfflineWhisperSttEngine, WhisperModelTier, SpeechEndpointer, AudioResampler16k
│   ├── nlu/               OfflineSpatialNluEngine, NluLanguagePack, NluDecision
│   ├── interpreter/       BilingualInterpreterEngine, InterpreterLanguages, InterpreterRomanizer, InterpreterPhrasebook
│   ├── dictation/         SpatialDictationEngine, DictationMode
│   ├── accessibility/     VoiceAppActionBridge, SpatialUiNode, NumberedNode
│   ├── journal/           VoiceTranscriptJournal, TranscriptRedactor, TranscriptExporter
│   └── VoiceProHud.kt     additive dual subtitle / Show-Numbers / dictation badge overlays
├── feature-openai/…/com/bloodaura/openai/
│   ├── agent/             AgenticWorkflowPlanner
│   ├── resilience/        OpenAiQuotaGovernor, TokenBucketPacer, CircuitState
│   ├── memory/            ConversationCompactor, ToolCallGroupPreserver
│   ├── plugins/           CustomToolPluginRegistry, ToolPluginManifest, PluginManifestValidator
│   ├── OpenAiSpatialClient.kt, OpenAiAuthConfig.kt, OpenAiSubscriptionAuth.kt, AuraToolDefinitions.kt
│   └── perf/StreamBackpressureBuffer.kt
└── native-neutts/…/com/bloodaura/neutts/
    ├── NeuTtsEngine.kt, NeuTtsAudioPlayer.kt, NeuTtsCatalog.kt, NeuTtsModelManager.kt
    ├── cache/NeuTtsPhraseCache.kt
    ├── prosody/           NeuTtsProsodyProcessor
    ├── cloning/           VoiceCloneQualityAnalyzer
    ├── lexicon/           NeuTtsPronunciationLexicon, NeuTtsBuiltInLexicon
    └── playback/          NeuTtsSpatialQueue
```

### 12.2 Wiring order (conceptual)

```kotlin
// 1. Existing baseline orchestrator owns voice state + HUD contract.
val orchestrator = VoiceToVoiceOrchestrator.create(
    context = applicationContext,
    commandBus = auraCommandDispatcher, // AuraCommandBus (24 commands)
)
orchestrator.bindToModuleSlots()

// 2. Wave 6 engines are constructed once and attached to the orchestrator.
val profiler = VoiceLatencyProfiler()
val echoCanceller = BoseEchoCanceller()
val wake = WakeWordSpotter(echoGate = echoCanceller.echoReferenceGate, onnxRunner = onnxRunner)
val stt = OfflineWhisperSttEngine(SttConfig(), sttModelManager)
val nlu = OfflineSpatialNluEngine()
val prosody = NeuTtsProsodyProcessor()
val lexicon = NeuTtsPronunciationLexicon()
val phraseCache = NeuTtsPhraseCache()
val queue = NeuTtsSpatialQueue(neuttsEngine, prosody, lexicon, phraseCache, spatialSink)
val quota = OpenAiQuotaGovernor()
val compactor = ConversationCompactor(redactor = piiRedactor::redact)
val plugins = CustomToolPluginRegistry(pluginHostConnector, quota, auditSink)
val planner = AgenticWorkflowPlanner(
    bus = auraCommandDispatcher,
    openAi = openAiSpatialClient,
    quota = quota,
    compactor = compactor,
    plugins = plugins,
    queue = queue,
)
val interpreter = BilingualInterpreterEngine(interpreterConfig, stt, translator, queue, NeuTtsCatalog)
val dictation = SpatialDictationEngine(dictationConfig, stt, dictationTextSink)
val appBridge = VoiceAppActionBridge(applicationContext, bridgeGrammar)
val journal = VoiceTranscriptJournal(applicationContext, JournalConfig(captureEnabled = userOptIn))

// 3. Single capture path: AuraVoiceCapture (4-mic) -> BoseEchoCanceller -> consumers.
//    Wake trigger flushes 1.2 s ring into stt; endpoint final -> nlu.decide(...) / planner.submit(...).
//    BargeInEvent -> orchestrator.bargeIn() (<10 ms) and queue.interruptForBargeIn().
// 4. Register LocalSttBridge so VoiceToVoiceOrchestrator uses on-device STT.
```

### 12.3 Configuration defaults (developer quick reference)

| Component | Key defaults |
| :--- | :--- |
| `WakeWordSpotter` | 16 kHz, 25 ms frame, 10 ms hop, 16 mel bands, 80–7600 Hz, pre-wake 1.2 s (19 200 samples), sensitivity 0.7 (threshold ≈0.585), 3 confirm frames, 8 dB SNR margin, 1 500 ms cooldown, 5 s follow-up, DTW weight 0.65 / ONNX 0.35, band radius 6. |
| `OfflineWhisperSttEngine` | 16 kHz, tier `TINY_Q5` (39 MB, warmed 38 ms), pre-roll 300 ms (4800 samples / 15 frames), frame 20 ms, `EndpointerConfig` defaults: min speech 120 ms, silence 550 ms (fast 300 ms / dictation 1100 ms), energy threshold 0.012, ZCR max 0.40, noise floor ×3.5, max utterance 30 s, partial UI ≤ 20 Hz. |
| `BoseNlmsEchoCanceller` / `BoseEchoCanceller` | 24 kHz, 128 taps (5.33 ms), μ=0.5, δ=1e-6, leakage 1e-6, Geigel κ=0.5, correlation threshold 0.85, DT hold 10 ms, ERLE smoothing 150 ms, target >15 dB ERLE, barge-in `-42 dBFS`/80 ms/120 ms release (capture fallback 0.100 RMS ×2 frames), flush <10 ms. |
| `OfflineSpatialNluEngine` | 24 commands, 9 language packs + English fallback, ≤ 4 compound clauses, accept confidence ≥ 0.72, clarify 0.45–0.72, cloud delegate < 0.45/out-of-domain, dispatch ≤ 6 ms p50. |
| `BilingualInterpreterEngine` | 9 languages (+ en-GB reading), auto-direction LID ≥ 0.55, hysteresis 2 utterances / Δ 0.15, native voice routing, dual subtitles, romanization ja/ko/zh, offline budget ~214 ms, journal off by default. |
| `NeuTtsProsodyProcessor` | SSML-lite depth ≤ 4, breaks 0–2000 ms, rate 0.75–1.5, pitch ±4 st, alias ≤ 80 chars, Markdown strip on, code blocks summarized. |
| `VoiceCloneQualityAnalyzer` | 5–8 s (target 6.5 s), SNR ≥ 20 dB (hard <12 reject), clipping ≤ 0.5%, RMS −24…−12 dBFS, active ratio ≥ 0.65, edge silence ≤ 0.75 s, WER ≤ 0.20, pass score ≥ 70. |
| `NeuTtsPronunciationLexicon` | 52 built-in XR/Tech entries, user max 200, longest match, locale override > global, ≤ 2 ms/sentence. |
| `NeuTtsSpatialQueue` | Priorities P0–P3, depth 16, dedupe window 1.5 s, P3 aging 15 s, P1 TTL 15 s, P0 TTL 8 s, preempt flush <10 ms, phrase cache 8 MiB LRU. |
| `AgenticWorkflowPlanner` | 10 steps, confirmation TTL 30 s, undo stack 20 tx / 5 min, risk tiers per §6.6, tool rounds 4, tool calls/turn 8. |
| `OpenAiQuotaGovernor` | 1 interactive stream, 60 RPM, 90k TPM (burst 8 192), 400/day soft, breaker 4 consecutive failures, cooldown 15 s (Retry-After floor), backoff base 400 ms cap 30 s, retries 2. |
| `ConversationCompactor` | 128k input budget default, trigger 0.75, target 0.45, keep last 6 turns, summary ≤ 320 tokens, orphan-tool-safe atomic groups, redact first. |
| `CustomToolPluginRegistry` | ≤ 16 plugins, ≤ 64 tools, ≤ 8 tools/plugin, call timeout 5 s, concurrent 3, output 32 KB, namespace `plugin__<ns>__<tool>`, isolated process, capability consent, network allowlist. |
| `SpatialDictationEngine` | 2-update stable commit, prose + camelCase/snake_case (+ derived variants), 9 languages, secure-field block, optional code punctuation. |
| `VoiceAppActionBridge` | Numbers 1–99, row-order top-to-bottom/left-to-right, 100 ms refresh debounce, stable keys 2 s, password/FLAG_SECURE shield, sensitive-action confirmation. |
| `VoiceTranscriptJournal` | Encrypted store (Keystore AES-256), capture opt-in off, `redactOnStore` on, retention 30 days / 2 000 turns, redaction before write/export, Markdown/JSON/SRT streaming export. |

### 12.4 End-to-end example flows

**A. Offline compound command (airplane mode, 129 ms path)**

```text
User: "Hey Aura, switch to cinema mode and dim to five."
1. WakeWordSpotter: 16-band log-mel + DTW/ONNX trigger; echo gate clear; flush 1.2 s ring.
2. OfflineWhisperSttEngine: VAD 300 ms pre-roll + Whisper tiny NPU finalize (38 ms).
3. OfflineSpatialNluEngine: split into [switch_mode(imax_cinema), set_electrochromic_dimming(level=5)];
   both local confidence > 0.72; risk MEDIUM + LOW.
4. AgenticWorkflowPlanner: transaction saves pre-state; executes via AuraCommandBus; verifies
   mode=imax_cinema, dimming=5, refresh=90Hz; pushes undo record.
5. NeuTtsSpatialQueue: "Cinema mode active. Dimming level five." -> NeuTtsPhraseCache hit (0.4 ms TTS)
   or NeuTTS synth 47 ms; AudioTrack sink 10 ms; Bose open-ear.
6. VoiceLatencyProfiler completes 8 stages ~129 ms; HUD offline badge visible; zero sockets.
```

**B. Online agentic workflow with confirmation**

```text
User: "Open YouTube on the left, arrange a tiered wall, and close all my other windows."
Planner steps 1-5: snapshot, classify (closeAll=true = HIGH), bind 3 commands.
Step 6: "Close all 5 unpinned windows and arrange a tiered wall with YouTube on the left? Say confirm or cancel."
User: "Confirm." (USER_MIC provenance, within 30 s, param hash matches)
Step 7-8: dispatch open_app -> arrange_workspace -> close_app(closeAll=true); read-back verifies.
Step 9: commit transaction with undo (close restoration + pre-layout).
Step 10: "Done. YouTube is on the left in a tiered wall." spoken via P1 queue; captured in journal if enabled.
If a later step fails: planner rolls back earlier reversible steps and reports any irreversible ones.
```

**C. Interpreter turn**

```text
Pair: en (A, amelia) ↔ ja (B, haruka with japanese dictionary).
A: "Where is the train station?" -> Whisper base stt (en), NMT ja, prosody + lexicon,
   NeuTTS haruka -> Bose spatial A->B, top block cyan shows original + 日本語訳 + romaji,
   bottom crimson block B side highlights words as speech plays.
B: 「駅はどこですか？」-> auto-direction B, NMT en, NeuTTS amelia (en) -> A.
Viewer hears no overlapping turns; barge-in flushes <10 ms if A interrupts.
```

**D. Code dictation**

```text
Mode camelCase. Spoken: "user profile id from api response"
-> streamed stable tokens -> identifier transform -> commit "userProfileIdFromApiResponse"
User: "switch to snake case" -> mode updates -> "max retry count" -> max_retry_count
User: "stop dictation" -> final commit + badge hides; password field target would be refused.
```

**E. Show-Numbers + password shield**

```text
User: "Show numbers" (focused Mail app) -> nodes indexed 1..12, additive labels drawn over panel bounds.
"Tap number 7" -> double-check node 7 enabled/visible -> performAction(ACTION_CLICK).
A password field receives generic "Protected field" marker; "type hello" targeting it is rejected;
no text is read, overlaid, logged, journaled, or sent to cloud.
```

### 12.5 Performance & thermal budgets

| Resource | Budget (target) | Notes |
| :--- | :--- | :--- |
| Voice NPU share | ≤ 12 of 48 TOPS | Leaves ≥ 36 TOPS for Blood XR / 12+ spatial apps. |
| Voice RAM | ≤ 1.5 GB peak (tiny/base); small tier gated to 16 GB pucks | Ring buffers, KWS, STT, NeuTTS ~80 MB, NMT optional, journal cache. |
| Always-on wake DSP | ≤ 2% CPU / ~10–20 mW (est.) | Runs in audio low-power path; no allocations. |
| Echo canceller | ≤ 2% single-core CPU | 4.1 M MAC/s + VAD; off audio worker thread. |
| Wake→first audio offline | 129 ms p50 (hard SLO p95 ≤ 200 ms) | Verified by `VoiceLatencyProfiler`. |
| Online first audio | 595 ms p50 (p95 ≤ 900 ms) | Includes network TTFT; tool turns may speak interim text. |
| Cache hit TTS | < 1 ms (0.4 ms p50) | Byte-bounded LRU 8 MiB. |
| Barge-in flush | < 10 ms p99 | Tracked in `EchoMetrics.lastFlushLatencyMicros`. |
| STT partials | 80–160 ms updates | UI capped at 20 Hz. |
| Thermal throttle | > 42 °C puck temp → prefer tiny tier / 72 Hz / defer ambient P3/TTS | Avoid voice loop latency collapse; HUD shows tier/thermal notice. |
| Battery: wake always-on | Measure per device; pause wake on dimming level 5? Keep wake active only if user opts in during sleep; auto-suspend on low battery | No hidden battery drain. |

### 12.6 Testing map

| Area | Suggested test classes | Existing commands |
| :--- | :--- | :--- |
| Latency profiler | `VoiceLatencyProfilerTest`, `OfflineLatencyBudgetTest`, `CacheLatencyBudgetTest` | `./gradlew :feature-voice:testDebugUnitTest` |
| Wake word | `WakeWordSpotterDspTest`, `WakeWordEchoSuppressionTest`, `PreWakeRingBufferTest` | `:feature-voice` |
| Offline STT | `OfflineWhisperSttEngineTest`, `ResamplerVadEndpointTest`, `SttModelManagerTest` | `:feature-voice` |
| AEC / barge-in | `BoseEchoCancellerTest`, `GeigelDoubleTalkTest`, `BargeInFlushLatencyTest` | `:feature-voice` (alongside existing `BargeInFlowTest`) |
| Offline NLU | `OfflineSpatialNluEngineTest`, `All24CommandsRoundTripTest`, `CompoundSplitTest`, `CloudFallbackBoundaryTest` | `:feature-voice` |
| Interpreter | `BilingualInterpreterEngineTest`, `NativeVoiceRoutingTest`, `DualSubtitleLayoutTest` | `:feature-voice` |
| NeuTTS Pro | `NeuTtsProsodyProcessorTest`, `VoiceCloneQualityAnalyzerTest`, `NeuTtsPronunciationLexiconTest`, `NeuTtsSpatialQueueTest` | `./gradlew :native-neutts:testDebugUnitTest` |
| Agentic OpenAI | `AgenticWorkflowPlannerTest`, `OpenAiQuotaGovernorTest`, `ConversationCompactorTest`, `CustomToolPluginRegistryTest` | `./gradlew :feature-openai:testDebugUnitTest` |
| Dictation / accessibility / journal | `SpatialDictationEngineTest`, `VoiceAppActionBridgeTest`, `PasswordShieldTest`, `VoiceTranscriptJournalTest`, `PiiRedactorTest`, `JournalExportGoldenTest` | `:feature-voice` |
| Baseline regression | Existing `AuraToolDefinitionsTest` (24 exact), `PkceHelperTest`, `OpenAiSseTest`, `SentenceStreamChunkerTest`, `BargeInFlowTest`, `VoicePipelineEndToEndTest`, `NeuTtsPhraseCacheTest` | `VOICE_AND_OPENAI.md` §6 |

Doc/CI checks for this file: Markdown code fences balanced (even count, all closed), Mermaid blocks parse in CI, conformance linter checks canonical constants (`9`, `22`, `24000`, `47`, `80`, `5–8`, `24`, `5`, `48`, `595`, `129`, `1.2 s`, `300 ms`, `128`, `15 dB`, `10 ms`, `40+`, `10-step`, `3-state`), and secret scanner reports zero secret-shaped strings.

---

## 13. Verification, Conformance & Troubleshooting

### 13.1 Wave 6 acceptance checklist

- [ ] `VoiceLatencyProfiler` emits 8 stages for online (~595 ms), phrase cache (TTS <1 ms; end-to-end 82.4 ms), offline Airplane Mode (~129 ms); `endpointTailMs` reported separately; no network attempt in offline mode.
- [ ] `WakeWordSpotter`: 16-band log-mel, DTW + ONNX fusion, self-echo suppression, 1 500 ms cooldown, **1.2 s** pre-wake ring flushed with no leading syllable loss.
- [ ] `OfflineWhisperSttEngine`: `TINY_Q5` at ~38 ms warmed on 48 TOPS NPU; `BASE_Q5`/`SMALL_Q5`/`SHERPA_TRANSDUCER_STREAMING` tiers documented; 16 kHz resampling (48k/44.1k polyphase anti-alias); VAD energy + ZCR + **300 ms** pre-roll; 20 ms frames; `EndpointerConfig` min speech 120 ms, conversation 550 ms / fast 300 ms profiles.
- [ ] `BoseEchoCanceller`: **128-tap** NLMS, Geigel double-talk freeze, **>15 dB ERLE**, **<10 ms** barge-in flush, full-duplex barge-in seeds new utterance.
- [ ] `OfflineSpatialNluEngine`: all **24** commands, 5 modes, compound splitting, slot validation, deterministic confidence gate, offline-safe cloud fallback boundary.
- [ ] `BilingualInterpreterEngine`: **9 languages** (+ en-GB reading), auto-direction detection, native NeuTTS voice routing across all **22** stock voices, additive dual subtitles + romanization for ja/ko/zh, Japanese dictionary gate.
- [ ] `NeuTtsProsodyProcessor`: SSML-lite streaming parser + Markdown stripper with clamps.
- [ ] `VoiceCloneQualityAnalyzer`: **5–8 s** sample (default 6.5 s) quality score, metrics and localized tips before clone creation.
- [ ] `NeuTtsPronunciationLexicon`: **52** entries (≥40+) covering XR/Tech/Blood Aura terms, user lexicon, locale overrides.
- [ ] `NeuTtsSpatialQueue`: multi-voice priority levels, coalescing, TTL, spatial anchors (HEAD_HUD/WINDOW/WORLD_6DOF/ORB), barge-in flush.
- [ ] `AgenticWorkflowPlanner`: **10-step** workflow, confirmation gates with parameter hash + 30 s TTL + input provenance, transactional undo stack, rollback on failure.
- [ ] `OpenAiQuotaGovernor`: rate/token/concurrency budgets, Retry-After (seconds + HTTP-date), exponential backoff with jitter, **3-state** circuit breaker (`CLOSED`/`OPEN`/`HALF_OPEN`), degradation ladder.
- [ ] `ConversationCompactor`: token budget, orphan-tool-safe summarization (never split call/output pairs), redaction, deterministic offline fallback.
- [ ] `CustomToolPluginRegistry`: sandboxed isolated process, signed manifest, capability consent, quotas/timeouts, schema validation, no token/workspace-state access, prompt-injection-safe tool output.
- [ ] `SpatialDictationEngine`: prose + camelCase/snake_case (+ derived) code modes, stable-word commit, voice punctuation/editing, secure-field block.
- [ ] `VoiceAppActionBridge`: Show-Numbers overlay 1–99, stable numbering refresh, local voice tap/scroll/type, **password shield** (`isPassword`, `FLAG_SECURE`), sensitive-action confirmation.
- [ ] `VoiceTranscriptJournal`: encrypted local storage, PII auto-redaction before write/export, Markdown + JSON + SRT exports (dual-language interpreter cues), retention/delete-all.
- [ ] Constants verified: **24000 Hz** mono float PCM, **47 ms** median TTFA, **~80 MB** Q8_0 GGUF, **22** voices, **9** languages, **24** protocol commands, **5** spatial modes, **48 TOPS**, Bose open-ear + **4-mic** array, OpenAI OAuth 2.0 PKCE S256 `auth.openai.com` + `chatgpt.com/backend-api/codex/responses`.
- [ ] Balanced code fences and zero secret-shaped strings in this document and source.

### 13.2 Troubleshooting matrix

| Symptom | Likely cause | Fix |
| :--- | :--- | :--- |
| “Hey Aura” doesn't trigger offline | Mic permission missing / wake paused / ONNX backend failed / threshold drift | Check HUD mic state, re-arm wake, verify model files, recalibrate threshold on device; CPU fallback should keep working. |
| Assistant triggers itself or repeats commands | Echo reference not fed to `BoseEchoCanceller` / wake echo gate bypassed / `enableEchoCancellation=false` | Restore playback reference wiring to the AEC, keep `enableEchoCancellation=true`, run AEC before wake/STT, verify correlation and residual energy gates. |
| Offline STT slow (>200 ms) | Running `SMALL_Q5` on 12 GB puck or CPU fallback / high thermal | Use `TINY_Q5`, check NPU backend status, reduce concurrent Blood XR load, allow cooling; confirm 16 kHz audio not upsampled chain. |
| First word clipped in transcription | VAD pre-roll disabled or too short | Ensure 300 ms pre-roll buffer (4800 samples @16k) flushed on onset; check wake snapshot splice. |
| Barge-in doesn't stop TTS | Stream uses `VOICE_COMMUNICATION` source bypassed / high threshold / not in `enableEchoCancellation` path | Keep `bargeInThresholdRms=0.100f`, 2-frame confirm, verify `stopAndFlush` called, check `lastFlushLatencyMicros`; test in noisy room. |
| False barge-in from music/TV | Threshold too low or no Geigel freeze | Raise threshold/noise multiplier, ensure double-talk detector freezes weights, enable residual suppressor for wake/STT only. |
| Offline command goes to cloud (or fails offline) | Confidence below 0.72, missing required slot, >4 clauses, known grammar missing alias | Inspect `NluDecision` reason; add localized alias/slot pattern; in airplane mode `DelegateToCloud` must be converted to localized offline refusal, never network. |
| Compound command only executes half | Conjunction inside app name split, or second clause missing verb/ellipsis unsupported | Protect noun spans; add synonym template; test protection list; keep ≤4 clauses local. |
| Interpreter picks wrong language / flips | LID confidence low, background speech, casual code-switching | Use explicit “interpret X to Y” pin; move closer to 4-mic array; raise `minLanguageProbability`/hysteresis; check language pack installed. |
| Japanese interpreter silent | `japanese/` dictionary or voice missing | Voice Studio → download Japanese dictionary + 22 voices; HUD should show missing-dictionary notice instead of failing silently. |
| TTS mispronounces brand/tech terms | Lexicon entry missing or override overwritten by user entry | Add locale entry in `NeuTtsPronunciationLexicon`; verify longest-match; check user lexicon precedence. |
| Voice clone rejected | SNR low, clipping, wrong duration, transcript mismatch | Follow analyzer tip (quiet room, 5–8 s, exact prompt, steady level); inspect `CloneQualityReport` metrics in Voice Studio; max 3 guided retries. |
| OpenAI 401 | Expired/revoked session, refresh failed | `ensureValidSession()` refresh/retry once; if still 401 re-sign in via Custom Tab; check Keystore. |
| OpenAI 403 on subscription endpoint | Plan/account lacks Codex/Responses entitlement | Use API-key mode (`api.openai.com/v1/responses`) or switch account; surface account card message. |
| 429 / throttled | Quota exceeded | Governor honors `Retry-After` + server headers; reduce RPM/TPM, let offline path answer, compact conversation harder. |
| “Online temporarily unavailable” despite network | Circuit breaker OPEN after 5xx/network failures | Wait cooldown (15–120 s) for HALF_OPEN probe or check connectivity; breaker resets on success; offline NLU still works. |
| Responses API rejects orphan tool item | Compactor boundary split call/output or dangling call from aborted turn | Run `validateToolPairing`; align cut to tool group; synthesize aborted output or drop group atomically; never send orphan output. |
| Plugin unavailable / call rejected | Capability not granted, signer mismatch, timeout, schema invalid | Reinstall signed bundle, grant required capability, simplify arguments to schema, check plugin health/audit log. |
| Dictation refused in a field | Password / secure field shield | Expected behavior; use keyboard/biometrics. If a normal field is misclassified, report field metadata (without content) and adjust allowlist. |
| Show-Numbers stale/wrong target | Content changed or overlay node recycled | Auto-refresh debounce 100 ms; say “show numbers” again; service rebuilds stable keys and re-verifies node before action. |
| Journal export blocked/empty | Capture disabled (default off) or no entries for chosen session | Enable journal capture in settings before conversation; select session range; check retention purge. |
| PII appears in export (bug report) | New pattern not covered | Add pattern/validator to `PiiRedactor`, add regression case; export always re-redacts; never store raw by default. |
| Airplane mode still tries network | Cloud path not gated at gateway | Enforce offline lock before requests; check `OfflineSpatialNluEngine` returns `RejectOffline`, quota/governor skips network, verify with network security test. |
| Doc CI fails | Unbalanced fence or forbidden secret-like token | Run fence-balance + secret scanner; use placeholders such as `<access_token>` and never paste real keys/tokens into docs or tests. |

### 13.3 Related documents

- [VOICE_AND_OPENAI.md](VOICE_AND_OPENAI.md) — baseline NeuTTS Mini 1, OpenAI Subscription OAuth, voice orchestrator, HUD, existing tests.
- [SPECS_XREAL_AURA.md](SPECS_XREAL_AURA.md) — XREAL Aura hardware matrix and additive-optics rules.
- [GESTURES_AND_UX.md](GESTURES_AND_UX.md) — bare-hand, Puck, gaze+pinch, radial menu, dictation handoff conventions.
- [SPATIAL_AUDIO_AND_MEDIA.md](SPATIAL_AUDIO_AND_MEDIA.md) — Bose EQ, HRTF spatial audio, cinema/media context.
- [CINEMA_AND_GAMING.md](CINEMA_AND_GAMING.md) — IMAX Cinema and Hyper Gaming mode behaviors referenced by voice policies.
- [ARCHITECTURE.md](ARCHITECTURE.md) — overall Blood Aura module architecture.
- [shared/protocol/aura_commands.json](../shared/protocol/aura_commands.json) — canonical 24-command, 5-mode protocol schema.
- [SECURITY.md](../SECURITY.md) — repository security and secret-handling policy.
