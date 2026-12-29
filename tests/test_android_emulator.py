"""Host checks for the disposable-emulator test driver. No connected device required."""

import runpy
import struct
import unittest
from pathlib import Path
from unittest.mock import Mock, patch

driver = runpy.run_path(str(Path(__file__).resolve().parents[1] / "tools" / "check-android-emulator.py"))
Emulator = driver["Emulator"]
FOCUS = """  mCurrentFocus=Window{ab134 u0 ImmersiveModeConfirmation}
  mFocusedApp=ActivityRecord{1fa u0 com.bloodaura.app/.MainActivity t5}
"""
TIP = """<hierarchy>
    <node package="android" resource-id="android:id/immersive_cling_title" text="Viewing full screen"/>
    <node package="android" resource-id="android:id/ok" text="Got it" class="android.widget.Button"
          enabled="true" clickable="true" bounds="[845,166][916,214]"/>
</hierarchy>"""
STAGE = """<hierarchy>
    <node package="com.bloodaura.app" text="Your room is clear" bounds="[100,200][300,400]"/>
</hierarchy>"""
FIELD = """<hierarchy>
    <node package="com.bloodaura.app" class="android.widget.EditText" enabled="true"
          focused="true" text="" bounds="[450,447][1001,495]"/>
</hierarchy>"""


class EmulatorInputTest(unittest.TestCase):
    def device(self, *trees):
        device = Emulator.__new__(Emulator)
        device.nodes = {}
        snapshots = iter(trees)
        device.shell = Mock(side_effect=lambda cmd: next(snapshots) if "uiautomator dump" in cmd else "")
        return device

    def commands(self, device):
        return [args[0] for args, _ in device.shell.call_args_list if args[0].startswith("input ")]

    @patch("time.sleep")
    def test_waits_for_focus_and_complete_text_without_retyping(self, _):
        device = self.device(
            FIELD.replace('focused="true"', 'focused="false"'), FIELD,
            "", FIELD.replace('text=""', 'text="Open Au"'), FIELD.replace('text=""', 'text="Open Aura Beats"'),
        )
        device.enter("Open Aura Beats")
        self.assertEqual(self.commands(device), ["input text Open%sAura%sBeats", "input keyevent ENTER"])
        self.assertEqual(device.nodes, {})

    @patch("time.sleep")
    def test_never_types_into_another_app_or_nonempty_field(self, _):
        for tree in (
            FIELD.replace("com.bloodaura.app", "com.example.other"),
            FIELD.replace('text=""', 'text="Previous entry"'),
            FIELD.replace('enabled="true"', 'enabled="false"'),
            FIELD.replace("EditText", "TextView"),
            FIELD.replace('focused="true"', 'focused="false"'),
            FIELD.replace("[1001,495]", "[450,495]"),
        ):
            with self.subTest(tree=tree):
                device = self.device(tree, tree, tree)
                with self.assertRaises(RuntimeError):
                    device.enter("Night Studio")
                self.assertEqual(self.commands(device), [])

    @patch("time.sleep")
    def test_does_not_submit_partial_text_or_a_stale_field(self, _):
        device = self.device(FIELD, FIELD.replace('text=""', 'text="Night"'), STAGE, "")
        with self.assertRaises(RuntimeError):
            device.enter("Night Studio")
        self.assertEqual(self.commands(device), ["input text Night%sStudio"])

    @patch("time.sleep")
    def test_finishes_only_the_missing_suffix_of_a_stable_prefix(self, _):
        prefix = FIELD.replace('text=""', 'text="Open Aura Whiteboa"')
        complete = FIELD.replace('text=""', 'text="Open Aura Whiteboard"')
        device = self.device(FIELD, prefix, prefix, prefix, complete)
        device.enter("Open Aura Whiteboard")
        self.assertEqual(self.commands(device), [
            "input text Open%sAura%sWhiteboard", "input text rd", "input keyevent ENTER",
        ])

    @patch("time.sleep")
    def test_never_replays_a_blank_or_unchanged_edit(self, _):
        prefix = FIELD.replace('text=""', 'text="Open Au"')
        for tree in (FIELD, prefix, FIELD.replace('text=""', 'text="Unrelated"')):
            device = self.device(FIELD, *([tree] * 6))
            with self.assertRaises(RuntimeError):
                device.enter("Open Aura Solar")
            self.assertEqual(self.commands(device), ["input text Open%sAura%sSolar"] +
                             (["input text ra%sSolar"] if tree == prefix else []))


class EmulatorIdleTest(unittest.TestCase):
    @patch("builtins.print")
    @patch("time.sleep")
    def test_checks_every_background_sample_and_both_resumed_threads(self, _sleep, _print):
        def exercise(leaked_audio=False, busy_background=False, frozen_resume=False):
            device = Mock(captures=None)
            device.shell.side_effect = lambda _: "510"
            counters = [{"33": 0, "34": 0}]
            playback = []
            for step in range(9):
                # Visible on even steps. A short cue need only occur at one sample.
                visible = step % 2 == 0
                playback.extend([0, int(visible or (leaked_audio and step == 5)), 0])
                previous = counters[-1]
                counters.extend([previous, {
                    "33": previous["33"] + int(visible or (busy_background and step == 7)),
                    "34": previous["34"] + int(visible and not (frozen_resume and step == 8)),
                }])
            with patch.dict(driver["check_idle"].__globals__, {
                "world_ticks": Mock(side_effect=counters),
                "active_tracks": Mock(side_effect=playback),
            }):
                driver["check_idle"](device)
            self.assertEqual(device.shot.call_count, 9)
            device.launch.assert_called_once_with()

        exercise()
        with self.assertRaisesRegex(RuntimeError, "wheel"):
            exercise(leaked_audio=True)
        with self.assertRaisesRegex(RuntimeError, "home"):
            exercise(busy_background=True)
        with self.assertRaisesRegex(RuntimeError, "resumed"):
            exercise(frozen_resume=True)

    def test_counts_both_cpu_counters_only_for_world_threads(self):
        # Fields 14 and 15 are user and kernel ticks. Later counters include child processes.
        data = """33 (world:aura-beat) R 1 2 3 4 5 6 7 8 9 10 54 66 77 88
34 (world:aura-synt) S 1 2 3 4 5 6 7 8 9 10 23 46 77 88
35 (other worker) S 1 2 3 4 5 6 7 8 9 10 33 88 77 99"""
        self.assertEqual(driver["world_ticks"](data), {"33": 120, "34": 69})
        for incomplete in ("", data.splitlines()[0], data.replace("54 66", "bad 66")):
            with self.assertRaises(RuntimeError):
                driver["world_ticks"](incomplete)

    def test_audio_ignores_inactive_tracks_and_other_applications(self):
        data = """3 Tracks of which 2 are active
    Type    Id Active Client Session Port Id
       S    56    yes    510   700     409
       S    57     no    510   702     410
       S    58    yes   1510   703     411"""
        self.assertEqual(driver["active_tracks"](data, "510"), 1)
        self.assertEqual(driver["active_tracks"](data, "512"), 0)
        with self.assertRaises(RuntimeError):
            driver["active_tracks"]("Permission denied", "510")

    def test_a_missing_or_replaced_thread_cannot_look_idle(self):
        ticks = {"33": 109, "34": 64}
        self.assertEqual(driver["tick_delta"](ticks, ticks), {"33": 0, "34": 0})
        self.assertEqual(driver["tick_delta"](ticks, {"33": 119, "34": 82}), {"33": 10, "34": 18})
        for after in ({"33": 110}, {"33": 109, "44": 64}, {"33": 90, "34": 64}):
            with self.assertRaises(RuntimeError):
                driver["tick_delta"](ticks, after)


class EmulatorStartupTest(unittest.TestCase):
    LAUNCH = "Status: ok\nLaunchState: COLD\nActivity: com.bloodaura.app/.MainActivity\nTotalTime: 742\n"
    START = "I/am_proc_start(  575): [0,123,10209,com.bloodaura.app,next-top-activity,main]"
    STALL = "I/am_anr  (  575): [0,123,com.bloodaura.app,552123972,Input dispatching timed out]"

    def test_requires_a_completed_cold_launch_and_a_time(self):
        read = driver["cold_launch_ms"]
        self.assertEqual(read(self.LAUNCH), 742)
        for output in ("", self.LAUNCH.replace("COLD", "WARM"), self.LAUNCH.replace("ok", "timeout"),
                       self.LAUNCH.replace("TotalTime", "WaitTime"), self.LAUNCH.replace("742", "-1")):
            with self.assertRaises(RuntimeError):
                read(output)

    def test_only_the_current_process_and_most_recent_start_count(self):
        verify = driver["check_start_events"]
        with self.assertRaisesRegex(RuntimeError, "start event"):
            verify("", "123")
        with self.assertRaisesRegex(RuntimeError, "start event"):
            verify(self.START.replace("com.bloodaura.app", "com.bloodaura.app.other"), "123")
        verify("\n".join((self.START, self.STALL, self.START, self.STALL.replace("123,", "1234,"),
                           self.STALL.replace("com.bloodaura.app", "other.app"))), "123")
        for tag in ("am_anr", "am_crash"):
            with self.assertRaisesRegex(RuntimeError, tag):
                verify(self.START + "\n" + self.STALL.replace("am_anr", tag), "123")

    @patch("builtins.print")
    @patch("time.sleep")
    def test_an_ok_launch_and_working_settings_cannot_hide_a_focus_timeout(self, _sleep, _print):
        device = Mock(captures=None)
        device.launch.return_value = self.LAUNCH
        events = self.START + "\n" + self.STALL
        device.shell.side_effect = lambda cmd: events if "logcat" in cmd else "123"
        with self.assertRaisesRegex(RuntimeError, "am_anr"):
            driver["check_startup"](device)
        device.launch.assert_called_once_with(restart=True)
        self.assertEqual([args[0] for args, _ in device.tap.call_args_list], ["Settings", "Close"])


class EmulatorPlaybackTest(unittest.TestCase):
    def test_samples_the_scene_without_toolbars_or_alpha(self):
        sample = driver["scene_sample"]
        raw = bytearray(struct.pack("<4I", 1280, 800, 1, 0)) + bytearray(1280 * 800 * 4)
        baseline = sample(raw)
        raw[16:20] = b"ABCD"
        raw[-4:] = b"EFGH"
        raw[19::4] = b"\xff" * (1280 * 800)
        self.assertEqual(sample(raw), baseline)
        middle = 16 + 4 * (400 * 1280 + 640)
        raw[middle:middle + 3] = b"RGB"
        self.assertIn(b"RGB", sample(raw))
        for invalid in (b"", raw[:-1], struct.pack("<I", 800) + raw[4:], raw[:8] + struct.pack("<I", 4) + raw[12:]):
            with self.assertRaises(RuntimeError):
                sample(invalid)

    @patch("time.sleep")
    def test_rejects_blank_frozen_and_disappearing_scenes(self, _sleep):
        frame = [bytes([i, i, i]) for i in range(128)]
        blank = [bytes(3)] * len(frame)
        moving = frame[1:] + frame[:1]
        for samples in ((blank, moving), (frame, frame), (moving, blank), (frame, frame[:-1] + blank[:1])):
            with patch.dict(driver["check_motion"].__globals__, {"scene_sample": Mock(side_effect=samples)}):
                with self.assertRaisesRegex(RuntimeError, "Aura Solar"):
                    driver["check_motion"](Mock(), "Aura Solar", "panel")

    @patch("builtins.print")
    @patch("time.sleep")
    def test_checks_both_views_of_every_world_and_detects_process_loss(self, _sleep, _print):
        device = Mock(captures=None)
        device.shell.return_value = "510"
        frames = [[bytes([i, n, 0]) for i in range(128)] for n in range(48)]
        with patch.dict(driver["check_playback"].__globals__, {"scene_sample": Mock(side_effect=frames)}):
            driver["check_playback"](device)
        self.assertEqual(device.shortcut.call_count, 12)
        self.assertEqual(len({args[0] for args, _ in device.shot.call_args_list}), 24)
        self.assertEqual([args[0] for args, _ in device.tap.call_args_list],
                         [button for title in driver["ALL_WORLDS"] for button in ("Step inside", f"Close {title}")])
        repeated = frames[:2] * 2
        with patch.dict(driver["check_playback"].__globals__, {"scene_sample": Mock(side_effect=repeated)}):
            with self.assertRaisesRegex(RuntimeError, "repeated an earlier view"):
                driver["check_playback"](device)
        device.shell.side_effect = ["510", "621"]
        with patch.dict(driver["check_playback"].__globals__, {"scene_sample": Mock(side_effect=frames)}):
            with self.assertRaisesRegex(RuntimeError, "restarted"):
                driver["check_playback"](device)


class EmulatorTutorialTest(unittest.TestCase):
    def read(self, xml, focus=FOCUS):
        device = Emulator.__new__(Emulator)
        device.nodes = {"Stale label": (5, 5)}
        device.shell = Mock(side_effect=[xml, focus, ""])
        device.read()
        taps = [call.args[0] for call in device.shell.call_args_list if call.args[0].startswith("input tap ")]
        return device.nodes, taps

    def test_identifies_first_run_tip_over_aura_and_requests_a_fresh_tree(self):
        self.assertEqual(self.read(TIP), ({}, ["input tap 880 190"]))
        self.assertEqual(self.read(STAGE), ({"Your room is clear": (200, 300)}, []))
        self.assertEqual(self.read(""), ({}, []))

    def test_does_not_dismiss_permissions_or_another_app(self):
        for xml, focus in (
            (TIP.replace('package="android"', 'package="com.android.permissioncontroller"'), FOCUS),
            (TIP.replace("immersive_cling_title", "alertTitle"), FOCUS),
            (TIP.replace("android:id/ok", "android:id/button1"), FOCUS),
            (TIP.replace("Got it", "Allow"), FOCUS),
            (TIP.replace('enabled="true"', 'enabled="false"'), FOCUS),
            (TIP.replace("[916,214]", "[845,214]"), FOCUS),
            (TIP, FOCUS.replace("com.bloodaura.app", "com.example.other")),
            (TIP, FOCUS.replace("ImmersiveModeConfirmation", "PermissionDialog")),
            (TIP, ""),
        ):
            with self.subTest(xml=xml, focus=focus):
                self.assertEqual(self.read(xml, focus), ({}, []))
