# Blood Aura architecture

The Android app manages a spatial workspace for XREAL Aura. A single command bus connects touch, available hand input, local voice shortcuts and OpenAI tools to the same window manager. Android controls external activity surfaces. Blood XR worlds render directly inside the app.

```mermaid
flowchart TD
  Controls["Compose controls and hand input"] -->|dispatchLocal| Bus
  Speech["Android recognizer or LocalSttBridge"] --> Voice
  Keyboard["Keyboard shortcut"] --> Local
  Voice["VoiceToVoiceOrchestrator"] -->|signed out| Local["Local shortcuts"]
  Local -->|dispatchLocal| Bus
  Voice -->|connected| Client["OpenAiSpatialClient"]
  Client -->|tool call| Bus["AuraCommandDispatcher"]
  Bus -->|state and result| Client
  Bus -->|StateFlow| Controls
  Bus -->|platform actions| Activity["Android activities"]
  Bus --> World["WorldHost"]
  World --> Native["OpenGL ES 3 and OpenXR"]
  Bus -->|moved and removed windows| Audio["SpatialAudioRouter"]
  Client -->|response text| Reply["Captions and speech"]
  Local -->|spoken requests| Reply
  Reply --> Neu["Native NeuTTS when bundled"]
  Reply --> Device["Installed Android voice in standard builds"]
```

## Module map

| Module | Path | Responsibility |
| --- | --- | --- |
| Shared protocol | [shared/protocol/aura_commands.json](../shared/protocol/aura_commands.json) | Defines 5 workspace modes and 24 AI/voice/hand spatial commands. |
| App | [android/app](../android/app) | Owns the runtime, lifecycle, Android XR session, launcher catalog, permissions and platform actions. |
| Core XR | [android/core-xr](../android/core-xr) | Defines the data model and command interface. Tracks device capabilities, gestures, input and spatial audio anchors. |
| Design system | [android/core-ui](../android/core-ui) | Provides reusable Compose controls, themes and captions. |
| Workspace | [android/feature-workspace](../android/feature-workspace) | Applies commands and manages windows, six layouts, saved spaces and the stage UI. |
| OpenAI | [android/feature-openai](../android/feature-openai) | Handles PKCE login, session refresh, streaming responses and tools. |
| Voice | [android/feature-voice](../android/feature-voice) | Handles recognition, local parsing, interruption, speech playback and captions. |
| NeuTTS | [android/native-neutts](../android/native-neutts) | Provides the optional JNI engine, model management and 24 kHz PCM playback. |
| Blood XR | [android/native-bloodxr](../android/native-bloodxr) | Loads the 12 [worlds](../xr-engine) and handles native drawing, controls, immersive views and sound effects. |
| Web | [site](../site) | Runs the WASM arcade, interactive showcase, documentation and remote demo on GitHub Pages. |

## State and rendering

`dispatch` returns the full serialized workspace with each command result for protocol clients. `dispatchLocal` returns status and a summary for local callers that already observe `state`. Both enter the same serialized command handler. Each successful command publishes its new state and revision together. A failed command preserves the published workspace revision.

The window manager normalizes focus and assigns rendering priority. It reuses unchanged window records when adjusting focus or visibility. The dispatcher compares the old and new sets by ID and sends a single batch of moved and removed anchors to the audio router. Parked and background worlds suspend rendering and playback. Visible unfocused worlds render at up to 30 fps.

Saved spaces use app-private storage. Startup loads their names without restoring windows. File reads and atomic replacements run off the UI thread. The empty stage offers the three most recently saved layouts. Settings asks before replacing or deleting a saved space. Deletion is a local operation outside the voice protocol. Backup rules exclude the layout archive, voice assets, captures and OpenAI preferences.

## Build and validation

The [Blood workspace](../workspace.blood) pins the compiler. [Android world checks](../tools/android-worlds.mjs) compare the checked-in native libraries to their source manifest. [APK checks](../tools/verify-release.mjs) verify the two packages, including ARM64 release and x86-64 emulator support in debug. For the exact commands see [Quick Start](../README.md#quick-start), [Voice control](VOICE_AND_OPENAI.md) and the [world catalog](WORLDS_12_SHOWCASE.md).
