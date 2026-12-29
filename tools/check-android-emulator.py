#!/usr/bin/env python3
"""Exercise offline workspace controls on a disposable, already installed emulator."""

import argparse
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path

PACKAGE = "com.bloodaura.app"
SPACE = "Night Studio"
WORLDS = ("Aura Beats", "Aura Synth")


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
        if not re.fullmatch(r"[a-zA-Z ]+", text):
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


def check(device):
    device.launch()
    device.expect("Your room is clear", "Connect ChatGPT", absent=("Recent spaces",))
    for title in WORLDS:
        device.shortcut(f"Open {title}", f"Opened {title}.")
        device.expect(title, "Step inside")
    device.expect(*WORLDS)
    print("Opened both worlds offline.")
    device.space_settings()
    device.tap("Name this space")
    device.enter(SPACE)
    device.expect(f"Open {SPACE}", f"Delete {SPACE}", "Close")
    device.tap("Close")
    device.launch(restart=True)
    device.expect("Recent spaces", f"Open {SPACE}", absent=WORLDS)
    device.shot("recent")
    device.tap(f"Open {SPACE}")
    device.expect(*WORLDS)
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
    device.tap(f"Delete {SPACE}")
    device.tap("Delete")
    device.expect("Close", absent=(f"Open {SPACE}", f"Delete {SPACE}"))
    device.tap("Close")
    device.expect(*WORLDS)
    device.launch(restart=True)
    device.expect("Your room is clear", absent=("Recent spaces", f"Open {SPACE}"))
    device.offline()
    print("Verified the named shortcut, replacement safeguards and persistent deletion.")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True, help="adb serial of the disposable emulator")
    parser.add_argument("--captures", type=Path, help="Optional new folder for five screenshots")
    args = parser.parse_args()
    try:
        check(Emulator(args.serial, args.captures))
    except (OSError, RuntimeError, ValueError, ET.ParseError, subprocess.SubprocessError) as error:
        sys.exit(f"Android workspace check failed. {error}")
