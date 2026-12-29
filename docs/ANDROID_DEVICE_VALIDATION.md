# Test Blood Aura on Android

Use an Android 9 or newer device with OpenGL ES 3.0, or an x86-64 emulator with graphics acceleration. An emulator can verify the workspace, local commands, rendering and audio lifecycle. Keep a separate record of tests on XREAL Aura hardware.

## Install the debug build

Follow the [Android toolchain setup](../README.md#android). From the repository root, build the app and list connected devices.

```sh
gradle -p android :app:assembleDebug
adb devices -l
```

Set `SERIAL` to the device you intend to test. The debug APK includes ARM64 and x86-64. Installing with `-r` keeps existing data when the package signatures match. Use a test profile so restoring a layout won't replace an active project.

```sh
SERIAL=emulator-5554
adb -s "$SERIAL" install -r android/app/build/outputs/apk/debug/app-debug.apk
adb -s "$SERIAL" shell am start -W -n com.bloodaura.app/.MainActivity
```

## Run the emulator check

Use a disposable Android 15 emulator at 1280 × 800, 160 dpi, with English labels. Start with an empty workspace, signed out, no saved layouts, network disconnected and microphone permission denied. After installing the APK, run the following from the repository root with Python 3 and `adb` on your path.

```sh
python3 tools/check-android-emulator.py --serial "$SERIAL"
```

The check uses the same controls a person taps. It opens Beats and Synth, saves **Night Studio**, restarts the app, restores the layout, parks both windows, and checks a named shortcut after another restart. It tests **Cancel** and **Back** before deleting its test layout and restarting one last time. It leaves the app on the empty stage. On failure, the test layout may still be present. Use a fresh emulator or remove the test copy in **Your space** before retrying.

For a startup check, leave the empty workspace in front or stop the app first.

```sh
python3 tools/check-android-emulator.py --serial "$SERIAL" --startup --captures /tmp/aura-startup
```

The check stops the process before each of three starts. It requires a cold launch, opens and closes **Settings**, verifies that the same process returns to the empty room and reads the Android event log for that process. A successful launch time can precede a window focus timeout. The check waits at least six seconds after launch and fails on an app crash, an app-not-responding event or a missing process start record. The capture folder contains `startup.json` with each completed launch time in milliseconds. Treat these times as emulator diagnostics. Host load and software graphics can affect both startup and input latency.

For a larger workspace, run the same tool with `--all-worlds` from the empty stage.

```sh
python3 tools/check-android-emulator.py --serial "$SERIAL" --all-worlds
```

This run opens all 12 built-in worlds in one room. It checks that each new world takes focus, switches through the five modes, and scrolls the shelf in both directions. Command Center and Spatial Sandbox should show five panels. The three single-panel modes should keep Solar in front with the other 11 entries available on the shelf.

After a cold launch, the script reopens the saved room and compares the positions of all five Command Center panels using their close buttons. It checks that all 12 worlds are still reachable, brings Stage forward, parks and resumes it, then deletes the test layout.

To exercise each native renderer, start in an empty Command Center on the 1280 × 800 emulator and run the playback check.

```sh
python3 tools/check-android-emulator.py --serial "$SERIAL" --playback --captures /tmp/aura-playback
```

This opens one world at a time, checks its panel, selects **Step inside**, checks the full-screen scene, then returns and closes the panel. The app must stay in the same process. The check samples 20,608 RGB pixels from the center of two frames in each view. Both samples must contain more than 20 colors and at least 32 pixels must change. The clock, hints and toolbar sit outside the sample area. The check also rejects identical first samples across views. The capture folder contains 24 screenshots and `playback.json`. Inspect the screenshots for visual defects that motion alone cannot reveal.

To check whether covered worlds still consume CPU or play audio, use an empty Command Center with sound enabled. This check needs an Android 15 emulator that exposes thread counters and the AudioFlinger track table to `adb shell`.

```sh
python3 tools/check-android-emulator.py --serial "$SERIAL" --idle --captures /tmp/aura-idle
```

This opens Beats and Synth, then visits Settings, Apps, the quick wheel and Android Home. It waits ten seconds for each hidden room to release its graphics resources, then measures both world threads and takes three audio samples two seconds apart. Neither thread should accrue CPU ticks while covered, and the app should have zero active playback tracks at every sample. After each return, the same two threads must run again and the check must observe playback. The capture folder contains nine screenshots and the samples in `idle.json`. The check measures work on the two render threads and leaves the rest of the app free to handle input.

Add `--captures /path/to/new-folder` to save five screenshots for the default check. The larger check saves eight screenshots and a `modes.json` file with the visible panels and their close button coordinates in pixels. The script requires an emulator serial and checks offline status and microphone permission before launching. It never changes connectivity or permissions. A translated ARM64 release build also works when the system image supports it.

## Check everyday use offline

Start signed out, with microphone access off. Leave the device offline for these checks. Use the dock and touch controls on the emulator.

1. **Open two worlds.** In **Apps → Worlds**, tap the **Aura Solar** card, then open **Aura Beats**. Bring each forward. Check that both keep their place and that only the focused world plays effects.
2. **Save the layout.** In **Settings → Your space**, enter `Night Studio` under **Name this space** and save. Close settings. Stop and reopen the app with the commands below.

```sh
adb -s "$SERIAL" shell am force-stop com.bloodaura.app
adb -s "$SERIAL" shell am start -W -n com.bloodaura.app/.MainActivity
```

3. **Reopen the layout.** On an empty stage select **Open Night Studio**. Both windows should return. Park them both. Check that the shelf can bring each one back and that the parked windows take priority over the recent spaces list.
4. **Try local commands.** In **Settings → Voice and account → Workspace shortcuts**, run `Focus mode`, `Recenter` and `Open space Night Studio` one at a time. The last command should restore the saved layout. Try `Open Solar then take a photo`. Neither action should run. None of these typed commands should ask for microphone access or an account.
5. **Check playback.** In a focused Beats window, use **Settings → Sound → Mute** and unmute. Park Beats, bring it back, press Home and return. Effects should stop while parked or away and resume when focused. **Play sample** in voice settings needs an installed offline Android voice in the selected language.
6. **Enter and leave a world.** Use **Step inside** on Solar. Check that the scene responds to input, then leave. The workspace should return with its windows intact. Repeat with the remaining worlds. Record a blank view, an error card or a crash as a failure.
7. **Manage saved layouts.** Return to **Your space**, enter `night studio`, tap **Save** and choose **Cancel**. Check that **Night Studio** still opens the original layout. Tap its trash icon and press Back. The list should stay open. Repeat and confirm **Delete**. The live windows should stay in place, and the deleted name should stay gone after a restart.

## Test on XREAL Aura

- Allow hand tracking on supported hardware. Choose a hand in **Settings → Hands and puck**. Turn that palm up to open the quick wheel and away to dismiss it. Repeat after Home and after temporarily hiding both hands. The previous gesture should never replay.
- Turn **Show hand rays** on and off. On a spatial panel that reports hand input, check that each marker follows the corresponding target after moving and resizing the panel. Release or move off the panel to clear it. Ordinary taps should still work.
- In a disposable workspace, flick left to park the focused panel and right to close it. Check that losing tracking or returning to the app triggers neither action.
- In **Step inside**, check both eyes, head movement, in-world input, recentering and return to the shell. Record sustained frame times and heat separately from launch success. Test external video and optical controls only when the hardware exposes them.

## Test optional services separately

### Local speech

1. Keep the microphone off and the emulator offline. With a [compatible NeuTTS build](VOICE_AND_OPENAI.md) and no model files, check **Device voice → Play sample** using an installed Android voice. This exercises Android speech.
2. In **Natural voice**, start with English and both switches off. Check the fresh-install estimate of 81 MB. Select voice cloning (130 MB), add the Japanese dictionary (238 MB), then deselect cloning (189 MB). Switch the language from English to Japanese and check that the dictionary is selected.
3. While offline, enter a disposable placeholder in the token field and submit it with the keyboard. Confirm the field clears, the keyboard closes, the message suggests checking the connection and the switches retain their settings.
4. To test neural playback, reconnect and use an account with access to the gated model. Cancel a download and resume. Verify that completed files are reused and that the selected voice works on the next reply without restarting. Disconnect to confirm local playback. Test Japanese and recording only with the corresponding files installed.

### Account and microphone

Reconnect the network. With a test account, cancel browser sign-in once and retry. Verify one connected request, then sign out and relaunch. Confirm that local shortcuts still work. If testing microphone input, interrupt a reply and leave the app. Check that listening and playback stop.

For each failure, record the commit, APK variant, device, Android build, permission state, exact steps and observed result. Mark unavailable hardware and services as untested. Remove account details, speech, tokens and private app names before sharing any logs or screenshots.
