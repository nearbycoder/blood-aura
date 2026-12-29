# Blood Aura v1.1.1

Android build 3 brings twelve Blood XR worlds into one workspace. Open **Apps → Worlds**, launch Solar and Beats, then switch between Work, Watch, Play, Focus and Mix. Save your layout under **Settings → Your space** and reopen it from the empty room.

[Try the worlds in a browser](https://nearbycoder.github.io/blood-aura/arcade.html) · [Read the changelog](https://github.com/nearbycoder/blood-aura/blob/v1.1.1/CHANGELOG.md)

## Choose a download

- **app-debug.apk** is the installable test build for ARM64 Android devices and x86-64 emulators. It requires Android 9 or newer. Open the APK on your device or use `adb install -r app-debug.apk`.
- **app-release-unsigned.apk** is the smaller, optimized ARM64 build for developers. Sign it with your own release key before installing it.
- **SHA256SUMS.txt** lists the files in the release bundle. With your APK and the manifest in the same directory, run `sha256sum --check --ignore-missing SHA256SUMS.txt` and check that the downloaded APK reports `OK`.

Android can update an existing installation only when the signing keys match. A previous debug APK may use another key. Uninstalling removes saved rooms, voices and local settings. Back up anything you need before removing an installation.

## What changed

- Closing a world or the headset menu frees its backing storage. Repeated visits no longer leave an allocation behind on each close.
- Settings, Apps and the quick wheel pause covered worlds. After eight seconds, hidden worlds release graphics resources while keeping their simulation state.
- The workspace reuses artwork and avoids sorting the whole room when focus moves. World rendering reuses graphics bindings and checks each OpenXR eye image before drawing.
- Account restoration runs in the background. Local voice shortcuts work during startup. Stopping speech clears queued sentences.
- The web player supports offline world launches. The benchmark panel can time all twelve worlds and restore its baseline.

## Test coverage and limits

The Android emulator checks covered all five layouts, saving and restoring a room, and motion in panel and full-screen views of every world. Desktop OpenXR simulation covered 7,200 stereo frames. Under heavy host load, an Android emulator showed intermittent focus timeouts on cold starts. Startup latency, tracking, comfort and sustained frame rates still need physical XREAL Aura testing.

The APKs use Android’s installed speech engine. They exclude the optional NeuTTS runtime, gated model weights and personal voices. Live ChatGPT authorization, microphone input and neural voice synthesis were outside the offline test. External Android apps follow the device’s multitasking rules.

[Voice setup](https://github.com/nearbycoder/blood-aura/blob/v1.1.1/docs/VOICE_AND_OPENAI.md) · [Device checklist](https://github.com/nearbycoder/blood-aura/blob/v1.1.1/docs/ANDROID_DEVICE_VALIDATION.md) · [Source and license](https://github.com/nearbycoder/blood-aura/tree/v1.1.1)
