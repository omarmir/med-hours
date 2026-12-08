#!/usr/bin/env python3
"""Verify the native app and its in-place upgrade on a disposable Android emulator."""

import argparse
import os
import re
import shlex
import subprocess
import time
import xml.etree.ElementTree as ET
from datetime import datetime, timedelta, timezone
from pathlib import Path
from zoneinfo import ZoneInfo

PACKAGE = "com.medhours.app"
DATABASE = f"/data/user/0/{PACKAGE}/files/SQLite/med-hours.db"
TORONTO = ZoneInfo("America/Toronto")


class Device:
    def __init__(self, serial):
        self.command = [os.environ.get("ADB", "adb"), "-s", serial]

    def adb(self, *args):
        result = subprocess.run(
            self.command + list(args), capture_output=True, check=True, timeout=60,
        )
        return result.stdout.decode().strip()

    def shell(self, *args):
        return self.adb("shell", shlex.join(args))

    def sql(self, statement):
        return self.shell("sqlite3", DATABASE, statement)

    def restart(self):
        self.shell("am", "force-stop", PACKAGE)
        result = self.shell("am", "start", "-W", "-n", f"{PACKAGE}/.MainActivity")
        assert "Status: ok" in result, result

    def nodes(self):
        path = "/sdcard/med-hours-test.xml"
        self.shell("uiautomator", "dump", path)
        return list(ET.fromstring(self.adb("exec-out", "cat", path)).iter("node"))

    @staticmethod
    def labels(nodes):
        return [(node.get("text", ""), node.get("content-desc", "")) for node in nodes]

    def find(self, label, contains=False):
        nodes = self.nodes()
        for node in nodes:
            values = (node.get("text", ""), node.get("content-desc", ""))
            if any(label.casefold() in value.casefold() if contains
                   else label.casefold() == value.casefold() for value in values):
                return node
        raise AssertionError(f"{label!r} absent from {self.labels(nodes)}")

    def tap(self, label, contains=False):
        self.tap_node(self.find(label, contains))

    def resource(self, name):
        return next(node for node in self.nodes() if node.get("resource-id") == name)

    def tap_node(self, node):
        left, top, right, bottom = map(int, re.findall(r"\d+", node.get("bounds", "")))
        self.shell("input", "tap", str((left + right) // 2), str((top + bottom) // 2))

    def enter_number(self, name, value):
        field = self.resource(name)
        self.tap_node(field)
        self.shell("input", "keyevent", "KEYCODE_MOVE_END", "KEYCODE_DEL", "KEYCODE_DEL")
        self.shell("input", "text", str(value))

    def set_time(self, field, hour, minute):
        self.tap(field + ":", contains=True)
        self.tap("Switch to text input mode", contains=True)
        self.enter_number("android:id/input_hour", hour % 12 or 12)
        self.enter_number("android:id/input_minute", f"{minute:02d}")
        period = "PM" if hour >= 12 else "AM"
        spinner = self.resource("android:id/am_pm_spinner")
        if self.resource("android:id/text1").get("text") != period:
            self.tap_node(spinner)
            self.tap(period)
        self.tap("OK")

    def expect(self, *labels):
        visible = " ".join(" ".join(pair) for pair in self.labels(self.nodes())).casefold()
        for label in labels:
            assert label.casefold() in visible, f"{label!r} absent from {visible}"

    def capture(self, directory, name):
        if directory is not None:
            directory.mkdir(parents=True, exist_ok=True)
            (directory / f"{name}.png").write_bytes(
                subprocess.check_output(self.command + ["exec-out", "screencap", "-p"])
            )


def iso(value):
    return value.astimezone(timezone.utc).isoformat(timespec="milliseconds").replace("+00:00", "Z")


def seed_expo_data(device):
    today = datetime.now(TORONTO).replace(hour=8, minute=0, second=0, microsecond=0)
    first, second, third = [iso(today + timedelta(minutes=value)) for value in (0, 120, 180)]
    start = datetime.now(timezone.utc).replace(second=0, microsecond=0) - timedelta(minutes=40)
    pause, resume, last_pause = [iso(start + timedelta(minutes=value)) for value in (10, 15, 25)]
    day = today.date().isoformat()
    device.sql(f"""
        BEGIN;
        INSERT INTO time_blocks
        VALUES (42, '{day}', '{first}', '{second}', 120, 'direct', 'manual', '{first}', '{second}');
        INSERT INTO time_blocks
        VALUES (54, '{day}', '{second}', '{third}', 60, 'indirect', 'timer', '{first}', '{third}');
        INSERT INTO active_timer VALUES (1, '{iso(start)}', '{last_pause}', '{iso(start)}');
        INSERT INTO active_timer_pauses VALUES (1, '{pause}', '{resume}'), (2, '{last_pause}', NULL);
        INSERT INTO backup_state
        VALUES (1, 'success', 'fixture@example.test', '0123456789abcdef', '{first}', 'file-fixture',
                '{second}', NULL, '{second}');
        COMMIT;
    """)


def persisted_rows(device):
    return device.sql("""
        PRAGMA integrity_check;
        SELECT * FROM time_blocks ORDER BY id;
        SELECT * FROM active_timer ORDER BY id;
        SELECT * FROM active_timer_pauses ORDER BY id;
        SELECT * FROM backup_state ORDER BY id;
    """)


def capture_parity_screens(device, evidence, version):
    if evidence is None:
        return

    legacy = version == "expo"
    month_tab = ", Month" if legacy else "Month"
    backup_tab = ", Backup" if legacy else "Backup"

    device.expect("Paused", "Daily units")
    device.capture(evidence, f"{version}-today")
    device.tap("Stop")
    device.expect("Save timer as")
    device.capture(evidence, f"{version}-stop")
    device.restart()
    device.tap("Add")
    device.expect("Add block")
    device.capture(evidence, f"{version}-editor")
    device.restart()
    device.tap(month_tab, contains=legacy)
    device.expect("Indirect cap")
    device.capture(evidence, f"{version}-month")
    device.tap(backup_tab, contains=legacy)
    device.expect("Backup status")
    device.capture(evidence, f"{version}-backup")
    device.tap("Privacy policy")
    device.expect("Optional Google Drive backup")
    device.capture(evidence, f"{version}-privacy")

    device.shell("cmd", "uimode", "night", "yes")
    device.restart()
    device.expect("Paused", "Daily units")
    device.capture(evidence, f"{version}-dark")
    device.shell("cmd", "uimode", "night", "no")
    device.restart()


def upgrade(device, old, new, evidence):
    device.adb("install", str(old))
    device.restart()
    device.expect("Med Hours", "No timer is running")
    device.shell("am", "force-stop", PACKAGE)
    assert device.sql("PRAGMA user_version;") == "6"
    seed_expo_data(device)
    before = persisted_rows(device)
    assert before.startswith("ok\n42|") and "fixture@example.test" in before, before
    device.restart()
    device.expect("Paused", "20m", "2h", "Daily units", "Recommended indirect: 2 units")
    device.capture(evidence, "expo-before-upgrade")
    capture_parity_screens(device, evidence, "expo")
    device.shell("am", "force-stop", PACKAGE)
    device.adb("install", "-r", str(new))
    device.restart()
    after = persisted_rows(device)
    assert after == before, f"Rows changed during upgrade:\n{before}\n---\n{after}"
    device.expect("Paused", "20m", "2h", "Daily units", "Recommended indirect: 2 units")
    device.capture(evidence, "native-after-upgrade")
    capture_parity_screens(device, evidence, "native")
    if evidence is not None:
        (evidence / "migration-rows.txt").write_text(before + "\n")
    print("Upgrade retained every work block, timer, pause and backup-state column.")



def exercise_native(device, evidence):
    device.tap("Stop")
    device.expect("Direct", "Indirect")
    device.tap("Indirect")
    device.tap("Save")
    device.expect("No timer is running")
    assert device.sql("SELECT count(*) FROM active_timer;") == "0"
    assert device.sql("SELECT count(*) FROM active_timer_pauses;") == "0"
    stopped = device.sql("""
        SELECT duration_minutes FROM time_blocks
        WHERE id>54 AND source='timer' AND block_type='indirect' ORDER BY id;
    """).splitlines()
    assert stopped[:2] == ["10", "10"] and len(stopped) == 3, stopped
    count_after_stop = 2 + len(stopped)
    indirect_minutes = 60 + sum(map(int, stopped))
    cap_delta = (indirect_minutes + 7) // 15 - 2
    cap_label = f"{abs(cap_delta)} {'over' if cap_delta > 0 else 'under'}"

    device.tap("Start timer")
    device.expect("Started")
    device.tap("Pause")
    device.expect("Paused", "Resume")
    device.restart()
    device.expect("Paused", "Resume")
    device.tap("Resume")
    device.expect("Started", "Pause")
    device.tap("Cancel")
    device.expect("No timer is running")
    assert device.sql("SELECT count(*) FROM time_blocks;") == str(count_after_stop)
    print("Timer actions, persistence, stop type, and legacy pause accounting passed.")

    device.tap("Previous day")
    device.expect("No blocks recorded")
    device.tap("Next day")
    device.expect("Daily units")
    device.tap("Next day")
    device.expect("No blocks recorded")
    device.tap("Add")
    device.expect("Add block", "Date", "Start", "End", "Direct", "Indirect")
    device.tap("Date:", contains=True)
    device.tap("OK")
    device.set_time("Start", 13, 15)
    device.set_time("End", 13, 15)
    device.tap("Save")
    device.expect("End time must be after start time")
    device.set_time("End", 14, 0)
    device.tap("Save")
    device.expect("No timer is running", "45m")
    assert device.sql("SELECT duration_minutes FROM time_blocks ORDER BY id DESC LIMIT 1;") == "45"
    assert device.sql("SELECT count(*) FROM time_blocks WHERE source='manual';") == "2"
    device.tap("Add")
    device.set_time("Start", 13, 15)
    device.set_time("End", 14, 0)
    device.tap("Indirect")
    device.tap("Save")
    device.expect("overlap")
    device.tap("Cancel")

    device.tap("Edit block", contains=True)
    device.expect("Edit block")
    device.tap("Indirect")
    device.tap("Save")
    device.expect("No timer is running", "45m")
    assert device.sql("SELECT block_type || ':' || source FROM time_blocks ORDER BY id DESC LIMIT 1;") == "indirect:manual"
    device.tap("Edit block", contains=True)
    device.tap("Delete")
    device.expect("No blocks recorded")
    assert device.sql("SELECT count(*) FROM time_blocks;") == str(count_after_stop)
    device.tap("Previous day")
    device.expect("2h", "Recommended indirect: 2 units")
    print("Manual add, edit, type change, cross-type overlap, delete, and day navigation passed.")

    device.tap("Month")
    device.expect("Direct hours", "2.00", "Direct units", "Indirect cap", "Daily summaries", cap_label)
    device.capture(evidence, "native-month-after-timer")
    device.tap("Previous month")
    device.expect("No time this month")
    device.tap("Next month")
    device.expect("2.00", cap_label)
    device.tap("Next month")
    device.expect("No time this month")
    device.tap("Current")
    device.expect("2.00", cap_label)
    print("Month navigation, daily summaries, totals, and indirect-cap warning passed.")

    device.tap("Backup")
    device.expect("Hidden Google Drive app data", "Connect", "Not connected", "Recent versions", "No Drive account connected")
    device.capture(evidence, "native-backup-disconnected")
    device.tap("Privacy policy")
    device.expect("Privacy policy", "Optional Google Drive backup")
    device.capture(evidence, "native-privacy-navigation")
    device.shell("input", "keyevent", "KEYCODE_BACK")
    device.expect("Not connected")
    device.shell("am", "start", "-W", "-a", "android.intent.action.VIEW", "-d",
                 "medhours://month", PACKAGE)
    device.expect("Indirect cap")
    device.shell("cmd", "uimode", "night", "yes")
    time.sleep(1)
    device.expect("Indirect cap")
    device.capture(evidence, "native-dark-mode")
    device.shell("cmd", "uimode", "night", "no")
    print("Backup disconnected UI, privacy navigation, deep link and dark-mode recreation passed.")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--native", type=Path, required=True)
    parser.add_argument("--legacy", type=Path, required=True)
    parser.add_argument("--evidence", type=Path)
    args = parser.parse_args()
    if not re.fullmatch(r"emulator-\d+", args.serial):
        parser.error("Use a disposable Android emulator.")
    device = Device(args.serial)
    device.adb("root")
    device.adb("wait-for-device")
    if device.shell("pm", "list", "packages", PACKAGE):
        parser.error("The emulator already has Med Hours installed. Use a fresh disposable emulator.")
    device.shell("cmd", "uimode", "night", "no")
    device.shell("input", "keyevent", "KEYCODE_WAKEUP")
    device.shell("wm", "dismiss-keyguard")
    upgrade(device, args.legacy.resolve(), args.native.resolve(), args.evidence)
    exercise_native(device, args.evidence)


if __name__ == "__main__":
    main()
