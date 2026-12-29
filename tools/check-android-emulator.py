#!/usr/bin/env python3
"""Exercise offline workspace controls on a disposable, already installed emulator."""

import argparse
import hashlib
import json
import re
import struct
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path

PACKAGE = "com.bloodaura.app"
SPACE = "Night Studio"
WORLDS = ("Aura Beats", "Aura Synth")
ALL_WORLDS = (
    *WORLDS, "Aura Pulse", "Aura Zen", "Aura Earth", "Aura Studio 3D", "Aura Whiteboard",
    "Aura Cinema", "Aura Tabletop", "Aura Cyberdeck", "Aura Stage", "Aura Solar",
)


class Emulator:
    def __init__(self, serial, captures):
        if not re.fullmatch(r"emulator-[0-9]+", serial):
            raise ValueError("Specify a disposable Android emulator, for example emulator-5554.")
        self.serial = serial
        self.captures = captures
        self.nodes = {}
        if self.shell("getprop ro.kernel.qemu") != "1":
            raise ValueError("This check runs only on an emulator.")
        self.offline()
        if captures:
            captures.mkdir(parents=True, exist_ok=False)

    def adb(self, *args):
        return subprocess.check_output(["adb", "-s", self.serial, *args], timeout=30)

    def shell(self, command):
        return self.adb("shell", command).decode().strip()

    def offline(self):
        if "Active default network: none" not in self.shell("dumpsys connectivity"):
            raise RuntimeError("Disconnect the test emulator from the network first.")
        if "android.permission.RECORD_AUDIO: granted=false" not in self.shell(f"dumpsys package {PACKAGE}"):
            raise RuntimeError("Install the APK and deny microphone access on the test emulator.")

    def read(self):
        xml = self.shell(
            'f=$(mktemp /data/local/tmp/aura.XXXXXX) || exit 1; '
            'trap \'rm -f "$f"\' EXIT; uiautomator dump "$f" >/dev/null && cat "$f"'
        )
        self.nodes = {}
        self.focused_input = None
        # A cold activity transition can briefly leave UI Automator without a root.
        # Let expect() request a fresh tree, never reuse the previous screen.
        if not xml:
            return
        tree = ET.fromstring(xml)
        for node in tree.iter("node"):
            if node.get("package") != PACKAGE:
                continue
            x1, y1, x2, y2 = map(int, re.findall(r"-?\d+", node.get("bounds")))
            if x2 <= x1 or y2 <= y1:
                continue
            if (node.get("class") == "android.widget.EditText" and node.get("enabled") == "true"
                    and node.get("focused") == "true"):
                self.focused_input = node.get("text")
            for label in (node.get("content-desc"), node.get("text")):
                if label:
                    self.nodes.setdefault(label, ((x1 + x2) // 2, (y1 + y2) // 2))
        if not self.nodes:
            self.dismiss_fullscreen_tip(tree)

    def dismiss_fullscreen_tip(self, tree):
        # Fresh AVDs may show Android's one-time tutorial over the first stage.
        # Never accept a generic system dialog, a permission request or a tip
        # belonging to another activity. expect() will read a new tree.
        if tree.find(".//node[@resource-id='android:id/immersive_cling_title']") is None:
            return
        if any(node.get("package") != "android" for node in tree.iter("node")):
            return
        button = tree.find(".//node[@resource-id='android:id/ok'][@text='Got it']"
                           "[@class='android.widget.Button'][@clickable='true'][@enabled='true']")
        if button is None:
            return
        bounds = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", button.get("bounds", ""))
        if not bounds:
            return
        x1, y1, x2, y2 = map(int, bounds.groups())
        if x2 <= x1 or y2 <= y1:
            return
        windows = self.shell("dumpsys window")
        if not re.search(r"(?m)^\s*mCurrentFocus=Window\{[^}\n]+ ImmersiveModeConfirmation\}", windows):
            return
        if not re.search(rf"(?m)^\s*mFocusedApp=ActivityRecord\{{[^}}\n]+ {re.escape(PACKAGE)}/\.MainActivity\b", windows):
            return
        self.shell(f"input tap {(x1 + x2) // 2} {(y1 + y2) // 2}")

    def expect(self, *labels, absent=()):
        for _ in range(3):
            self.read()
            if all(label in self.nodes for label in labels) and not any(label in self.nodes for label in absent):
                return
            time.sleep(0.3)
        missing = [label for label in labels if label not in self.nodes]
        unexpected = [label for label in absent if label in self.nodes]
        raise RuntimeError(f"Missing controls {missing}, unexpected controls {unexpected}")

    def tap(self, label):
        if label not in self.nodes:
            self.expect(label)
        x, y = self.nodes[label]
        self.shell(f"input tap {x} {y}")
        self.nodes.clear()
        time.sleep(0.4)

    def expect_input(self, text, previous=None):
        samples = []
        for _ in range(3):
            self.read()
            if self.focused_input == text:
                return text
            samples.append(self.focused_input)
            time.sleep(0.3)
        # Under load Android can accept only a prefix of a completed input
        # command. Continue only if all three reads confirm new progress.
        prefix = samples[-1]
        if (previous is not None and prefix and len(prefix) > len(previous)
                and text.startswith(prefix) and len(set(samples)) == 1):
            return prefix
        raise RuntimeError("The focused Aura input did not reach the expected state")

    def enter(self, text):
        # Only the fixed test labels below reach the input command.
        if not re.fullmatch(r"[a-zA-Z0-9 ]+", text):
            raise ValueError("Unexpected input")
        # A tap can return before Compose focuses the field. Send only
        # missing characters and never submit an unverified edit.
        entered = self.expect_input("")
        while entered != text:
            self.shell(f"input text {text[len(entered):].replace(' ', '%s')}")
            entered = self.expect_input(text, previous=entered)
        self.shell("input keyevent ENTER")
        self.nodes.clear()
        time.sleep(0.7)

    def shot(self, name):
        if self.captures:
            path = self.captures / (name + ".png")
            path.write_bytes(self.adb("exec-out", "screencap", "-p"))

    def shortcut(self, text, expected):
        self.tap("Connect ChatGPT")
        self.tap("Type a shortcut")
        self.enter(text)
        self.expect(expected, "Close")
        if text.startswith("Open space"):
            self.shot("shortcut")
        self.tap("Close")

    def space_settings(self):
        self.tap("Settings")
        self.tap("Your space")
        self.expect("Close", "Arrangement")
        # Swipe within the right pane, below the title and above the dock.
        x, y = self.nodes["Close"]
        left, top = self.nodes["Arrangement"]
        x = (left + x) // 2
        bottom = int(self.shell("wm size").split("x")[-1]) - y - 60
        self.shell(f"input swipe {x} {bottom} {x} {top + 8} 380")
        self.expect("Name this space")

    def launch(self, restart=False):
        if restart:
            self.shell(f"am force-stop {PACKAGE}")
        result = self.shell(f"am start -W -n {PACKAGE}/.MainActivity")
        time.sleep(1)
        self.nodes.clear()
        return result


def save_and_reopen(device):
    device.space_settings()
    device.tap("Name this space")
    device.enter(SPACE)
    device.expect(f"Open {SPACE}", f"Delete {SPACE}", "Close")
    device.tap("Close")
    device.launch(restart=True)
    device.expect("Recent spaces", f"Open {SPACE}", absent=ALL_WORLDS)
    device.shot("recent")
    device.tap(f"Open {SPACE}")


def delete_test_space(device):
    device.tap(f"Delete {SPACE}")
    device.expect("Delete", "Cancel")
    device.tap("Delete")
    device.expect("Close", absent=(f"Open {SPACE}", f"Delete {SPACE}"))
    device.tap("Close")


def check_pair(device):
    device.expect(*WORLDS)
    save_and_reopen(device)
    device.expect(*WORLDS, "2 open")
    device.shot("reopened")
    print("Restored both worlds from the empty stage after a cold start.")

    for title in reversed(WORLDS):
        device.tap(f"Park {title}")
    device.expect("Everything is parked", *WORLDS, absent=("Recent spaces", f"Open {SPACE}"))
    device.shot("parked")
    device.tap(WORLDS[0])
    device.expect(f"Park {WORLDS[0]}", "Step inside")
    print("Parked both windows and restored one from the shelf.")

    device.launch(restart=True)
    device.expect(f"Open {SPACE}")
    device.shortcut(f"Open space {SPACE}", f"Opened {SPACE}.")
    device.expect(*WORLDS)
    device.space_settings()
    device.tap("Name this space")
    device.enter(SPACE.lower())
    device.expect("Replace", "Cancel")
    device.tap("Cancel")
    device.tap(f"Delete {SPACE}")
    device.expect("Delete", "Cancel")
    device.shot("confirm")
    device.shell("input keyevent BACK")
    device.expect(f"Delete {SPACE}", absent=("Cancel",))
    delete_test_space(device)
    device.expect(*WORLDS)
    print("Verified the named shortcut and replacement and deletion safeguards.")


def check_shelf(device):
    # Switching mode may preserve a key partway through the list. Visit both ends.
    device.expect("Focus Pod", "12 open", "Park Aura Solar")
    shelf = [device.nodes[title] for title in ALL_WORLDS if title != "Aura Solar" and title in device.nodes]
    if not shelf:
        raise RuntimeError("No shelf entries in Focus Pod")
    y = shelf[0][1]
    width = int(device.shell("wm size").splitlines()[-1].split()[-1].split("x")[0])
    seen = set(device.nodes)
    for start, end in ((width // 10, width * 9 // 10), (width * 9 // 10, width // 10)):
        device.shell(f"input swipe {start} {y} {end} {y} 520")
        device.expect("12 open", "Park Aura Solar")
        seen.update(device.nodes)
    missing = set(ALL_WORLDS) - seen
    if missing:
        raise RuntimeError(f"Unreachable worlds in Focus Pod {sorted(missing)}")


def panel_positions(device):
    # Every live panel has a close control. Shelf entries only have a title.
    return {world: device.nodes[f"Close {world}"] for world in ALL_WORLDS if f"Close {world}" in device.nodes}


def check_all_worlds(device):
    # Use the full dock description. Cinema also has a media button named Play.
    modes = []
    for button, mode, panels in (
        ("Focus", "Focus Pod", 1), ("Watch", "IMAX Cinema", 1), ("Play", "Hyper Gaming", 1),
        ("Mix", "Spatial Sandbox", 5), ("Work", "Command Center", 5),
    ):
        device.tap(f"{button}: {mode}")
        device.expect(mode, "12 open", "Park Aura Solar", "Step inside")
        positions = panel_positions(device)
        if len(positions) != panels:
            raise RuntimeError(f"{mode} showed {len(positions)} of {panels} expected panels")
        modes.append({
            "mode": mode,
            "open": len(ALL_WORLDS),
            "placed": list(positions),
            "closeButtonCenters": positions,
        })
        print(f"{mode} kept Solar in focus with {len(positions)} visible {'panel' if panels == 1 else 'panels'}.")
        device.shot(f"mode-{button.lower()}")
        if button == "Focus":
            check_shelf(device)
    print("Reached all twelve worlds and retained focus across five modes.")
    save_and_reopen(device)
    device.expect("Command Center", "12 open", "Park Aura Solar")
    if panel_positions(device) != modes[-1]["closeButtonCenters"]:
        raise RuntimeError("Command Center panel positions changed after reopening the room")
    if device.captures:
        (device.captures / "modes.json").write_text(json.dumps(modes, indent=2) + "\n", encoding="utf-8")
    print("All five Command Center panels returned to their original positions.")
    device.shot("reopened")
    device.tap("Focus: Focus Pod")
    check_shelf(device)
    device.tap("Aura Stage")
    device.expect("12 open", "Park Aura Stage")
    device.tap("Park Aura Stage")
    device.expect("12 open, 1 parked", "Aura Stage", "Parked")
    device.shot("parked")
    device.tap("Aura Stage")
    device.expect("12 open", "Park Aura Stage")
    device.tap("Work: Command Center")
    device.expect("Command Center", "12 open", "Park Aura Stage")
    device.space_settings()
    delete_test_space(device)
    device.expect("12 open", "Park Aura Stage")
    print("Restored the full room after a cold launch and parked and resumed a shelf entry.")


def world_ticks(stats):
    # These two world threads live for the entire check. Other workers can
    # disappear between expanding /proc/*/task/* and reading the files.
    ticks = {}
    for match in re.finditer(r"^(\d+) \(world:[^)]+\) (.+)$", stats, re.MULTILINE):
        fields = match[2].split()
        try:
            ticks[match[1]] = int(fields[11]) + int(fields[12])  # utime + stime
        except (IndexError, ValueError) as error:
            raise RuntimeError("Unreadable world CPU counters") from error
    if len(ticks) != 2:
        raise RuntimeError(f"Expected two world threads, found {len(ticks)}")
    return ticks


def tick_delta(before, after):
    if before.keys() != after.keys() or any(after[key] < n for key, n in before.items()):
        raise RuntimeError("The world threads changed during the idle check")
    return {key: after[key] - n for key, n in before.items()}


def active_tracks(mixer, pid):
    # Android 15 AudioFlinger track table. An unsupported dump must not pass as silence.
    if not re.search(r"(?m)^\s*Type\s+Id\s+Active\s+Client\s+Session\b", mixer):
        raise RuntimeError("Could not read the AudioFlinger track table")
    return sum(line.split()[2:4] == ["yes", pid] for line in mixer.splitlines())


def app_pid(device):
    pid = device.shell(f"pidof {PACKAGE}")
    if not re.fullmatch(r"[1-9][0-9]*", pid):
        raise RuntimeError("Expected one running Aura process")
    return pid


def check_idle(device):
    pid = app_pid(device)

    def counters():
        return world_ticks(device.shell(f"cat /proc/{pid}/task/*/stat 2>/dev/null || true"))

    initial = counters()
    samples = []

    def measure(stage, paused):
        # Include the eight-second graphics retirement before sampling an idle room.
        time.sleep(10 if paused else 2)
        before = counters()
        tick_delta(initial, before)
        # Synth has short gaps between cues. Require playback during the
        # interval and silence at every sample when the room is hidden.
        tracks = []
        for index in range(3):
            if index:
                time.sleep(2)
            tracks.append(active_tracks(device.shell("dumpsys media.audio_flinger"), pid))
        ticks = tick_delta(before, counters())
        active = max(tracks)
        if app_pid(device) != pid:
            raise RuntimeError(f"The app restarted during {stage}")
        print(f"{stage} — world CPU ticks {list(ticks.values())}, peak active audio tracks {active}")
        device.shot(stage)
        samples.append(dict(stage=stage, worldTicks=list(ticks.values()), activeTracks=tracks))
        if paused and (any(ticks.values()) or active):
            raise RuntimeError(f"Worlds kept running during {stage}")
        if not paused and (not all(ticks.values()) or not active):
            raise RuntimeError(f"Rendering or playback missing during {stage}")

    device.expect("2 open", "Park Aura Synth", "Step inside")
    measure("open", False)
    for label, marker, stage in (
        ("Settings", "Voice and account", "settings"),
        ("Apps", "Search apps, sites and worlds", "launcher"),
        ("Quick wheel", "Recenter", "wheel"),
    ):
        device.tap(label)
        device.expect(marker, absent=("Step inside",))
        measure(stage, True)
        device.shell("input keyevent BACK")
        device.expect("2 open", "Park Aura Synth", "Step inside")
        measure(f"after-{stage}", False)
    device.shell("input keyevent HOME")
    measure("home", True)
    device.launch()
    device.expect("2 open", "Park Aura Synth", "Step inside")
    measure("resumed", False)
    if device.captures:
        (device.captures / "idle.json").write_text(json.dumps(samples, indent=2) + "\n")


def cold_launch_ms(output):
    fields = dict(re.findall(r"^([A-Za-z]+): *(.+)$", output, re.MULTILINE))
    if fields.get("Status") != "ok" or fields.get("LaunchState") != "COLD":
        raise RuntimeError(f"Expected a cold launch, got {fields.get('Status')} / {fields.get('LaunchState')}")
    if not re.fullmatch(r"[0-9]+", fields.get("TotalTime", "")):
        raise RuntimeError("Android did not report a cold launch time")
    return int(fields["TotalTime"])


def check_start_events(events, pid):
    # A previous launch may have used the same PID. Require a matching start
    # so that a restricted, truncated or unsupported log cannot pass as clean.
    started = False
    failure = None
    for line in events.splitlines():
        match = re.search(r"\b(am_proc_start|am_anr|am_crash)\b[^\[]*\[([^\]]+)\]", line)
        if not match:
            continue
        tag, payload = match.groups()
        fields = payload.split(",", 4)
        if len(fields) < 4 or fields[1] != pid:
            continue
        if tag == "am_proc_start" and fields[3] == PACKAGE:
            started = True
            failure = None
        elif started and fields[2] == PACKAGE:
            failure = tag
    if not started:
        raise RuntimeError("Could not find Aura's process start event")
    if failure:
        raise RuntimeError(f"Android reported {failure} during startup")


def check_startup(device):
    def empty_room():
        device.expect("Your room is clear", "Connect ChatGPT", absent=("Recent spaces", "Step inside"))

    if device.shell(f"pidof {PACKAGE} || true"):
        empty_room()
    samples = []
    for number in range(1, 4):
        elapsed = cold_launch_ms(device.launch(restart=True))
        pid = app_pid(device)
        # Android can report a successful launch before it detects a five-second
        # input dispatch timeout. Exercise the UI and include that interval.
        deadline = time.monotonic() + 6
        try:
            empty_room()
            device.tap("Settings")
            device.expect("Your space", "Close")
            device.tap("Close")
            empty_room()
        finally:
            time.sleep(max(0, deadline - time.monotonic()))
            events = device.shell("logcat -b events -d -v brief am_proc_start:I am_anr:I am_crash:I '*:S' "
                                  f"| grep -F ',{PACKAGE},' || true")
            check_start_events(events, pid)
        if app_pid(device) != pid:
            raise RuntimeError("The app restarted during the startup check")
        samples.append(dict(start=number, totalTimeMs=elapsed))
        if device.captures:
            (device.captures / "startup.json").write_text(json.dumps(samples, indent=2) + "\n", encoding="utf-8")
        print(f"Cold start {number} took {elapsed} ms. Settings opened and closed with no ANR or crash.")
    device.offline()


def scene_sample(raw):
    # Android 15 screencap emits a 16-byte header and tightly packed RGBA.
    # The central rectangle lies inside both the panel and the full-screen
    # scene at 1280 x 800, clear of the clock, dock, hint and controls.
    if len(raw) != 16 + 1280 * 800 * 4 or struct.unpack_from("<3I", raw) != (1280, 800, 1):
        raise RuntimeError("Playback requires a 1280 × 800 RGBA emulator display")
    pixels = []
    for y in range(192, 560, 4):
        row = 16 + 1280 * 4 * y
        for x in range(192, 1088, 4):
            offset = row + 4 * x
            pixels.append(bytes(raw[offset:offset + 3]))
    return pixels


def check_motion(device, title, stage):
    time.sleep(1.5)  # Let the controls settle and the first frame arrive.
    before = scene_sample(device.adb("exec-out", "screencap"))
    time.sleep(0.4)
    after = scene_sample(device.adb("exec-out", "screencap"))
    colors = min(len(set(before)), len(set(after)))
    changed = sum(a != b for a, b in zip(before, after))
    # Ignore isolated pixel changes and reject a transition to or from black.
    if colors <= 20 or changed < 32:
        raise RuntimeError(f"{title} {stage} has {colors} colors and {changed} changed samples")
    return dict(title=title, stage=stage, colors=colors, changedPixels=changed,
                sampledPixels=len(before), sampleSha256=hashlib.sha256(b"".join(before)).hexdigest())


def check_playback(device):
    pid = app_pid(device)
    samples = []
    fingerprints = set()
    for index, title in enumerate(ALL_WORLDS, 1):
        device.shortcut(f"Open {title}", f"Opened {title}.")
        device.expect("1 open", "Step inside", f"Close {title}", f"Park {title}")
        for stage in ("panel", "inside"):
            if stage == "inside":
                device.tap("Step inside")
                device.expect("Leave", "Back to the start", absent=("Step inside",))
            sample = check_motion(device, title, stage)
            if app_pid(device) != pid:
                raise RuntimeError(f"The app restarted during {title} {stage}")
            if sample["sampleSha256"] in fingerprints:
                raise RuntimeError(f"{title} {stage} repeated an earlier view")
            fingerprints.add(sample["sampleSha256"])
            sample["name"] = f"{index:02d}-{stage}"
            device.shot(sample["name"])
            samples.append(sample)
            if device.captures:
                (device.captures / "playback.json").write_text(json.dumps(samples, indent=2) + "\n", encoding="utf-8")
        device.shell("input keyevent BACK")
        device.expect("1 open", "Step inside", f"Close {title}")
        device.tap(f"Close {title}")
        device.expect("Your room is clear", "Connect ChatGPT", absent=("Step inside", "Recent spaces"))
        if app_pid(device) != pid:
            raise RuntimeError(f"The app restarted while closing {title}")
        print(f"{title} rendered in both views and returned to the empty stage ({index}/{len(ALL_WORLDS)}).")


def check(device, all_worlds=False, idle=False, playback=False):
    device.launch()
    device.expect("Your room is clear", "Connect ChatGPT", absent=("Recent spaces",))
    if playback:
        check_playback(device)
        device.offline()
        return
    worlds = ALL_WORLDS if all_worlds else WORLDS
    for count, title in enumerate(worlds, start=1):
        device.shortcut(f"Open {title}", f"Opened {title}.")
        device.expect(f"{count} open", f"Park {title}", "Step inside")
        print(f"Opened {title} offline ({count}/{len(worlds)}).")
    if all_worlds:
        check_all_worlds(device)
    elif idle:
        check_idle(device)
    else:
        check_pair(device)
    device.launch(restart=True)
    device.expect("Your room is clear", absent=("Recent spaces", f"Open {SPACE}"))
    device.offline()
    print("Verified the empty stage." if idle else "Verified persistent deletion and the empty stage.")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True, help="adb serial of the disposable emulator")
    parser.add_argument("--captures", type=Path, help="Optional new folder for screenshots")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--all-worlds", action="store_true", help="Exercise all twelve worlds and all five modes")
    mode.add_argument("--idle", action="store_true", help="Check pause and resume for three overlays and Home")
    mode.add_argument("--playback", action="store_true", help="Check motion in each world in a panel and full screen")
    mode.add_argument("--startup", action="store_true", help="Exercise Settings and check Android events on three cold starts")
    args = parser.parse_args()
    try:
        emulator = Emulator(args.serial, args.captures)
        if args.startup:
            check_startup(emulator)
        else:
            check(emulator, args.all_worlds, args.idle, args.playback)
    except (OSError, RuntimeError, ValueError, ET.ParseError, subprocess.SubprocessError) as error:
        sys.exit(f"Android workspace check failed. {error}")
