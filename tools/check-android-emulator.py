#!/usr/bin/env python3
"""Exercise offline workspace controls on a disposable, already installed emulator."""

import argparse
import json
import re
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
        # A cold activity transition can briefly leave UI Automator without a root.
        # Let expect() request a fresh tree, never reuse the previous screen.
        if not xml:
            return
        for node in ET.fromstring(xml).iter("node"):
            if node.get("package") != PACKAGE:
                continue
            x1, y1, x2, y2 = map(int, re.findall(r"-?\d+", node.get("bounds")))
            if x2 <= x1 or y2 <= y1:
                continue
            for label in (node.get("content-desc"), node.get("text")):
                if label:
                    self.nodes.setdefault(label, ((x1 + x2) // 2, (y1 + y2) // 2))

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

    def enter(self, text):
        # Only the fixed test labels below reach the input command.
        if not re.fullmatch(r"[a-zA-Z0-9 ]+", text):
            raise ValueError("Unexpected input")
        self.shell(f"input text {text.replace(' ', '%s')}; sleep .35; input keyevent ENTER")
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
        self.shell(f"am start -W -n {PACKAGE}/.MainActivity")
        time.sleep(1)
        self.nodes.clear()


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


def check(device, all_worlds=False):
    device.launch()
    device.expect("Your room is clear", "Connect ChatGPT", absent=("Recent spaces",))
    worlds = ALL_WORLDS if all_worlds else WORLDS
    for count, title in enumerate(worlds, start=1):
        device.shortcut(f"Open {title}", f"Opened {title}.")
        device.expect(f"{count} open", f"Park {title}", "Step inside")
        print(f"Opened {title} offline ({count}/{len(worlds)}).")
    if all_worlds:
        check_all_worlds(device)
    else:
        check_pair(device)
    device.launch(restart=True)
    device.expect("Your room is clear", absent=("Recent spaces", f"Open {SPACE}"))
    device.offline()
    print("Verified persistent deletion and the empty stage.")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True, help="adb serial of the disposable emulator")
    parser.add_argument("--captures", type=Path, help="Optional new folder for screenshots")
    parser.add_argument("--all-worlds", action="store_true", help="Exercise all twelve worlds and all five modes")
    args = parser.parse_args()
    try:
        check(Emulator(args.serial, args.captures), args.all_worlds)
    except (OSError, RuntimeError, ValueError, ET.ParseError, subprocess.SubprocessError) as error:
        sys.exit(f"Android workspace check failed. {error}")
