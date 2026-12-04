#!/usr/bin/env python3
"""Run Arsound checks against a signed-in Android emulator through ADB."""

import argparse
import datetime as dt
import json
import os
from pathlib import Path
import re
import struct
import subprocess
import sys
import time
import xml.etree.ElementTree as ET


PACKAGE = "com.arsound.app"
NATIVE_SECTIONS = (
    ("Basic settings", "Show comments and reactions on the waveform"),
    ("Account", "Email address"),
    ("Inbox", "Receive messages from anyone"),
    ("Notifications", "Notification settings"),
    ("Streaming quality", "Standard"),
    ("Downloads", "Storage and downloads"),
    ("Add widgets", "Select a widget to add to home screen"),
    ("Import my music", "Import files from this phone"),
    ("Upload", "Choose a file to upload from your device"),
    ("Privacy", "About Your Privacy"),
    ("Support", "help.soundcloud.com"),
    ("Legal", "Terms of Use"),
)
ARSOUND_SECTIONS = (
    ("Appearance", "Custom theme colours"),
    ("Bottom bar", "The tab that opens when the app starts."),
    ("Playback", "Smooth transition between tracks"),
    ("Equalizer", "Turn on the equalizer"),
    ("Your music", "Imported files"),
    ("Recommendations", "The tab of the bottom bar, the sources and what the wave remembers."),
    ("My Wave", '"My Wave" tab'),
    ("Listening statistics", "Collect statistics"),
    ("Scrobbling", "Scrobble to ListenBrainz"),
    ("Storage and downloads", "Used by the app"),
    ("Network", "Where the app goes online from"),
    ("Accounts", "SoundCloud accounts"),
    ("Ads and subscription", "Block ads"),
    ("Battery and privacy", "Goes online less in the background"),
    ("Updates and data", "What's new"),
    ("Developer", "Save the logs"),
)
DOWNLOAD_DIR = "/sdcard/Music/Arsound"
LIBRARY_SECTIONS = (
    ("Your likes", "Search"),
    ("Playlists", "Search"),
    ("Albums", "Search"),
    ("Collection", None),
    ("Following", None),
    ("Stations", None),
    ("Downloads", "Search"),
    ("Your insights", "SoundCloud"),
    ("Your uploads", "Search in your uploads"),
)


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


def label(node):
    return node.get("text") or node.get("content-desc") or ""


def bounds(node):
    return tuple(map(int, re.findall(r"-?\d+", node.get("bounds", ""))))


def center(node):
    left, top, right, bottom = bounds(node)
    return (left + right) // 2, (top + bottom) // 2


def matches(tree, text):
    return [node for node in tree.iter("node") if label(node) == text and bounds(node) != (0, 0, 0, 0)]


def resource(tree, name):
    return next((node for node in tree.iter("node") if node.get("resource-id", "").split("/")[-1] == name), None)


def string_at(tree, text):
    return any(text in label(node) for node in tree.iter("node"))


class Device:
    def __init__(self, adb, serial):
        self.command = [adb, "-s", serial]
        self.serial = serial
        self.width = self.height = 0

    def adb(self, *args, timeout=24):
        return subprocess.check_output(self.command + [str(arg) for arg in args], timeout=timeout)

    def shell(self, *args):
        return self.adb("shell", *args).decode("utf-8", "replace").strip()

    def prepare(self, avd, apk):
        if avd:
            probe = subprocess.run(self.command + ["get-state"], capture_output=True, timeout=8)
            if probe.returncode and b"offline" not in probe.stderr:
                default_sdk = Path(os.environ.get("LOCALAPPDATA", "")) / "Android" / "Sdk"
                sdk = Path(os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or default_sdk)
                emulator = sdk / "emulator" / ("emulator.exe" if os.name == "nt" else "emulator")
                args = [str(emulator), "-avd", avd, "-port", self.serial.split("-")[-1], "-no-snapshot-save"]
                subprocess.Popen(args, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                                 creationflags=subprocess.CREATE_NO_WINDOW if os.name == "nt" else 0)
        until = time.monotonic() + 120
        while time.monotonic() < until:
            try:
                if self.shell("getprop", "sys.boot_completed") == "1":
                    break
            except (subprocess.CalledProcessError, subprocess.TimeoutExpired):
                pass
            time.sleep(2)
        else:
            raise RuntimeError(f"Android did not boot on {self.serial}")
        if avd:
            running_avd = self.adb("emu", "avd", "name").decode("utf-8", "replace").splitlines()[0]
            require(running_avd == avd, f"{self.serial} is running {running_avd!r}, expected {avd!r}")
        if apk:
            result = self.adb("install", "-r", "--user", 0, str(apk.resolve()), timeout=150)
            require(b"Success" in result, "APK install did not succeed")
        require(PACKAGE in self.shell("pm", "list", "packages", PACKAGE), "Arsound is not installed")
        size = re.findall(r"(\d+)x(\d+)", self.shell("wm", "size"))[-1]
        self.width, self.height = map(int, size)

    def tree(self):
        for _ in range(2):
            try:
                raw = self.adb("exec-out", "uiautomator", "dump", "/dev/tty")
            except (subprocess.CalledProcessError, subprocess.TimeoutExpired):
                continue
            first, last = raw.find(b"<?xml"), raw.rfind(b"</hierarchy>")
            if first >= 0 and last >= 0:
                return ET.fromstring(raw[first:last + len(b"</hierarchy>")])
        raise RuntimeError("Android accessibility tree did not settle")

    def press(self, node):
        self.shell("input", "tap", *center(node))
        time.sleep(0.35)

    def hold(self, node):
        x, y = center(node)
        self.shell("input", "swipe", x, y, x, y, 680)
        time.sleep(0.35)

    def back(self):
        self.shell("input", "keyevent", "BACK")
        time.sleep(0.45)

    def scroll(self, forward=True):
        x = self.width // 2
        top, bottom = int(self.height * 0.30), int(self.height * 0.72)
        self.shell("input", "swipe", x, bottom if forward else top, x, top if forward else bottom, 360)
        time.sleep(0.35)

    def open(self, text, *, limit=5, native=True):
        for attempt in range(limit + 1):
            tree = self.tree()
            for node in matches(tree, text):
                if 0.15 * self.height < center(node)[1] < (0.81 if native else 0.965) * self.height:
                    self.press(node)
                    return
            if attempt < limit:
                self.scroll()
        raise RuntimeError(f"Could not find the row {text!r}")

    def launch(self):
        output = self.shell("cmd", "package", "resolve-activity", "--brief", "-a", "android.intent.action.MAIN",
                            "-c", "android.intent.category.LAUNCHER", PACKAGE)
        component = output.splitlines()[-1].strip()
        require(component.startswith(PACKAGE + "/"), "No enabled Arsound launcher activity")
        self.shell("am", "start", "-n", component, "-a", "android.intent.action.MAIN",
                   "-c", "android.intent.category.LAUNCHER")
        time.sleep(3)

    def media(self):
        raw = self.shell("dumpsys", "media_session")
        block = re.search(r"^    [^\n]*com\.arsound\.app/MediaService[^\n]*\n(.*?)(?=^    \S|\Z)", raw, re.M | re.S)
        if not block:
            return {}
        state = re.search(r"state=PlaybackState \{state=(.*?), position=(-?\d+)", block[1])
        meta = re.search(r"metadata: size=\d+, description=(.*)", block[1])
        if not state:
            return {}
        return {"state": state[1], "position": int(state[2]), "track": meta[1].strip() if meta else None}

    def pause(self):
        if self.media().get("state", "").startswith("PLAYING"):
            self.shell("cmd", "media_session", "dispatch", "pause")
            time.sleep(0.8)
            require(not self.media().get("state", "").startswith("PLAYING"), "Arsound is still playing")

    def wait_for_playback(self, track_matches, message):
        for _ in range(13):
            state = self.media()
            if state.get("state", "").startswith("PLAYING") and track_matches(state.get("track") or ""):
                return state
            time.sleep(0.65)
        raise RuntimeError(message)

    def app_errors(self):
        events = self.adb("logcat", "-b", "events", "-d", "-v", "epoch").decode("utf-8", "replace")
        return {line for line in events.splitlines() if PACKAGE in line and ("am_crash:" in line or "am_anr:" in line)}

    def screen_region(self, box):
        raw = self.adb("exec-out", "screencap")
        width, height, pixel_format = struct.unpack_from("<III", raw)
        offset = len(raw) - width * height * 4
        require(pixel_format in (1, 2) and offset in (12, 16), "ADB returned an unsupported screenshot format")
        left, top, right, bottom = box
        return b"".join(raw[offset + (y * width + left) * 4:offset + (y * width + right) * 4]
                        for y in range(top, bottom))


class Audit:
    def __init__(self, device, output, case_filter):
        self.d = device
        self.output = output
        self.case_filter = case_filter
        self.results = []

    def case(self, name, check):
        if self.case_filter and not self.case_filter.search(name):
            return
        try:
            details = check()
            result = {"case": name, "status": "pass", "details": details}
        except (RuntimeError, ValueError, IndexError, subprocess.SubprocessError, ET.ParseError) as error:
            result = {"case": name, "status": "fail", "message": str(error)}
            filename = re.sub(r"[^a-zA-Z0-9]+", "-", name).strip("-") + ".png"
            try:
                self.output.joinpath(filename).write_bytes(self.d.adb("exec-out", "screencap", "-p"))
                result["screenshot"] = filename
            except subprocess.SubprocessError:
                pass
        self.results.append(result)
        with self.output.joinpath("results.jsonl").open("a", encoding="utf-8") as file:
            file.write(json.dumps(result, ensure_ascii=False) + "\n")
        print(f"{result['status'].upper()} {name}" + (f": {result['message']}" if "message" in result else ""), flush=True)

    def library(self):
        for _ in range(5):
            screen = self.d.tree()
            if resource(screen, "librarySettingsButton") is not None:
                return
            if matches(screen, "Create new playlist") and matches(screen, "Upload a track"):
                self.d.back()
                continue
            tab = resource(screen, "libraryTab")
            if tab is not None:
                self.d.press(tab)
            else:
                self.d.back()
        raise RuntimeError("Could not find the Library tab")

    def settings(self):
        if matches(self.d.tree(), "Switch account"):
            return
        self.library()
        settings = resource(self.d.tree(), "librarySettingsButton")
        require(settings is not None, "Missing Settings button")
        self.d.press(settings)
        require(string_at(self.d.tree(), "Switch account"), "SoundCloud settings did not open")

    def open_section(self, name, custom=False):
        self.settings()
        if custom:
            self.d.open("Arsound")
        self.d.open(name, limit=7, native=not custom)

    def see_and_back(self, expected, context):
        for _ in range(3):
            if string_at(self.d.tree(), expected):
                self.d.back()
                return
        raise RuntimeError(f"Expected {expected!r} in {context!r}")

    def section(self, name, expected, custom=False):
        self.open_section(name, custom)
        self.see_and_back(expected, name)

    def settings_path(self, names, expected, custom=False):
        section, *rows = names
        self.open_section(section, custom)
        for row in rows:
            self.d.open(row, native=not custom)
        self.see_and_back(expected, names[-1])
        for _ in rows:
            self.d.back()

    def settings_search(self):
        self.settings()
        self.d.open("Arsound")
        search = next(iter(matches(self.d.tree(), "Search settings")), None)
        require(search is not None, "Missing Arsound settings search")
        self.d.press(search)
        self.d.shell("input", "text", "equalizer")
        self.d.open("Equalizer", limit=1, native=False)
        self.see_and_back("Turn on the equalizer", "settings search result")

    def waveform_switch(self):
        self.open_section("Basic settings")
        row = next(iter(matches(self.d.tree(), "Show comments and reactions on the waveform")), None)
        require(row is not None, "Missing waveform comments setting")
        _, _, right, _ = bounds(row)
        x = (right + self.d.width) // 2
        y = center(row)[1]
        radius = self.d.width // 30
        box = (x - radius, y - radius, x + radius, y + radius)
        before = self.d.screen_region(box)
        self.d.shell("input", "tap", x, y)
        try:
            time.sleep(0.9)
            require(self.d.screen_region(box) != before, "The waveform switch did not change visually")
        finally:
            self.d.shell("input", "tap", x, y)
            time.sleep(0.9)
            require(self.d.screen_region(box) == before, "The waveform switch did not return to its original state")
        self.d.back()

    def custom_switches(self, section, names):
        self.open_section(section, custom=True)
        tested = set()
        for _ in range(6):
            for name, item in self.switches(self.d.tree()).items():
                if name in names and name not in tested and 0.15 * self.d.height < center(item)[1] < 0.9 * self.d.height:
                    self.check_toggle(name)
                    tested.add(name)
            if tested == set(names):
                break
            self.d.scroll()
        require(tested == set(names), f"Missing switches in {section}: {sorted(set(names) - tested)}")
        self.d.back()
        return {"toggled_and_restored": sorted(tested)}

    def library_page(self, name, expected):
        self.library()
        self.d.open(name)
        tree = self.d.tree()
        require(resource(tree, "librarySettingsButton") is None and matches(tree, name), f"The Library item {name!r} did not open")
        require(expected is None or string_at(tree, expected), f"The Library item {name!r} lacked {expected!r}")
        self.d.back()

    def startup(self, expected):
        self.d.shell("am", "force-stop", PACKAGE)
        self.d.launch()
        time.sleep(4)
        tree = self.d.tree()
        require(not (matches(tree, "Create new playlist") and matches(tree, "Upload a track")),
                "A cold start opened the Create sheet without a tap")
        if expected:
            require(any(n.get("selected") == "true" for n in matches(tree, expected)),
                    f"The configured {expected!r} tab is not selected after a cold start")

    def likes_rows(self):
        self.library()
        self.d.open("Your likes")
        tree = self.d.tree()
        rows = [n for n in tree.iter("node") if n.get("resource-id") == "cell_small_track"
                and self.d.height * 0.16 < center(n)[1] < self.d.height * 0.80]
        require(len(rows) >= 2, "Fewer than two visible tracks in Your likes")
        return rows

    def selection(self):
        self.d.pause()
        first, second, *_ = self.likes_rows()
        before_media = self.d.media()
        self.d.hold(first)
        try:
            self.require_count(1)
            row_box = bounds(first)
            initial = self.d.screen_region(row_box)
            for delay in (0.25, 0.4, 0.6):
                time.sleep(delay)
                require(self.d.screen_region(row_box) == initial, "The selected row changed pixels while idle")
            _, top, right, bottom = bounds(second)
            self.d.shell("input", "tap", right - round(self.d.width * 0.06), (top + bottom) // 2)
            self.require_count(2)
            self.d.press(second)
            self.require_count(1)
            x, y = center(second)
            self.d.shell("input", "swipe", x, y, x - self.d.width // 14, y, 240)
            self.require_count(1)
            self.d.scroll()
            self.require_count(1)
            require(self.d.media() == before_media, "A selection gesture changed playback")
        finally:
            if matches(self.d.tree(), "✕"):
                self.d.back()
        require(not matches(self.d.tree(), "✕"), "Back did not close the selection bar")
        return {"gestures": "long press, right checkbox, deselect, drift, scroll and Back", "stable_row_pixels": True}

    def require_count(self, wanted):
        tree = self.d.tree()
        require(any(any(label(n) == "✕" for n in parent) and any(label(n) == str(wanted) for n in parent)
                    for parent in tree.iter("node")), f"Multi-select did not show {wanted} selected track(s)")

    def start_stream(self):
        self.d.pause()
        self.likes_rows()
        self.d.scroll()
        rows = [n for n in self.d.tree().iter("node") if n.get("resource-id") == "cell_small_track"
                and self.d.height * 0.23 < bounds(n)[1] < bounds(n)[3] < self.d.height * 0.80
                and not string_at(n, "Private")]
        require(rows, "No visible public SoundCloud track to play")
        self.d.press(rows[0])
        title = next(label(n) for n in rows[0].iter("node") if n.get("text"))
        return title, self.d.wait_for_playback(lambda track: title in track, "No playing Android media session for the tapped track")

    def playback(self):
        try:
            title, started = self.start_stream()
            time.sleep(2)
            advanced = self.d.media()
            require(advanced.get("position", 0) > started["position"], "Streaming position did not advance")
        finally:
            self.d.pause()
        paused = self.d.media()
        require(paused.get("state", "").startswith("PAUSED"), "Playback did not pause")
        row = self.find_track(self.d.tree(), title)
        self.d.hold(row)
        try:
            self.require_count(1)
            require(self.d.media() == paused, "Selecting the current track changed playback")
        finally:
            if matches(self.d.tree(), "✕"):
                self.d.back()
            self.d.pause()
        return {"advanced_ms": advanced["position"] - started["position"], "selected_current_track": True}

    def media_queue(self):
        try:
            _, started = self.start_stream()
            original = started["track"]
            self.d.shell("cmd", "media_session", "dispatch", "next")
            self.d.wait_for_playback(lambda track: track and track != original, "Next did not advance to another track")
            self.d.shell("cmd", "media_session", "dispatch", "previous")
            self.d.wait_for_playback(lambda track: track == original, "Previous did not return to the original track")
        finally:
            self.d.pause()
        return {"next_changed_track": True, "previous_returned_to_track": True}

    @staticmethod
    def find_track(tree, title):
        row = next((node for node in tree.iter("node") if node.get("resource-id") == "cell_small_track"
                    and matches(node, title)), None)
        require(row is not None, f"The expected track is missing: {title!r}")
        return row

    def download_files(self):
        return set(self.d.shell("find", DOWNLOAD_DIR, "-maxdepth", 1, "-type", "f").splitlines())

    def downloads(self):
        self.library()
        self.d.open("Downloads")

    def downloaded_row(self, title):
        self.downloads()
        for attempt in range(2):
            try:
                return self.find_track(self.d.tree(), title)
            except RuntimeError:
                if attempt:
                    raise
                self.d.shell("am", "force-stop", PACKAGE)
                self.d.launch()
                self.downloads()

    def download_and_play_offline(self, title):
        self.d.pause()
        self.likes_rows()
        for _ in range(6):
            rows = [node for node in self.d.tree().iter("node") if node.get("resource-id") == "cell_small_track"
                    and self.d.height * 0.19 < center(node)[1] < self.d.height * 0.79 and not string_at(node, "Private")]
            row = next((node for node in rows if title is None or matches(node, title)), None)
            if row is not None:
                break
            self.d.scroll()
        require(row is not None, "No matching public track is visible in Your likes")
        title = title or next(label(node) for node in row.iter("node") if node.get("text"))
        baseline = self.download_files()
        more = resource(row, "trackMoreMenuButton")
        require(more is not None, "The track menu is not available")
        self.d.press(more)
        self.d.open("Download")
        created = set()
        try:
            for _ in range(45):
                created = {file for file in self.download_files() - baseline if not Path(file).name.startswith(".")}
                if created:
                    break
                time.sleep(1)
            require(len(created) == 1, f"Expected a single new audio file, found {len(created)}")
            self.downloaded_row(title)
            position = self.play_download_without_network(title)
        finally:
            if len(created) == 1:
                row = self.downloaded_row(title)
                more = resource(row, "trackMoreMenuButton")
                require(more is not None, "Cannot open the audit download's menu for cleanup")
                self.d.press(more)
                self.d.open("Delete the downloaded file", limit=6, native=False)
                for _ in range(12):
                    if self.download_files() == baseline:
                        break
                    time.sleep(0.5)
                require(self.download_files() == baseline, "The files differ from the pre-download inventory")
        return {"offline_position_ms": position, "download_removed": True, "baseline_file_count": len(baseline)}

    def play_download_without_network(self, title):
        flags = {"wifi": self.d.shell("settings", "get", "global", "wifi_on"),
                 "data": self.d.shell("settings", "get", "global", "mobile_data")}
        require(set(flags.values()) <= {"0", "1"}, "Android network toggle states are unavailable")
        try:
            for name, value in flags.items():
                if value == "1":
                    self.d.shell("svc", name, "disable")
            for _ in range(14):
                if "Active default network: none" in self.d.shell("dumpsys", "connectivity"):
                    break
                time.sleep(0.5)
            else:
                raise RuntimeError("Android still has an active network")
            self.d.press(self.find_track(self.d.tree(), title))
            for _ in range(12):
                observed = self.d.media()
                if observed.get("state", "").startswith("PLAYING") and title in (observed.get("track") or ""):
                    time.sleep(2)
                    advanced = self.d.media().get("position", 0)
                    require(advanced > observed["position"], "The downloaded track did not advance offline")
                    return advanced
                time.sleep(0.6)
            raise RuntimeError("The downloaded track did not start offline")
        finally:
            try:
                self.d.pause()
            finally:
                for name, value in flags.items():
                    if value == "1":
                        self.d.shell("svc", name, "enable")
                for _ in range(10):
                    if (self.d.shell("settings", "get", "global", "wifi_on") == flags["wifi"]
                            and self.d.shell("settings", "get", "global", "mobile_data") == flags["data"]):
                        break
                    time.sleep(0.5)
                else:
                    raise RuntimeError("The emulator's Wi-Fi or mobile data setting was not restored")

    def notifications(self):
        self.settings()
        self.d.open("Notifications")
        tested = set()
        for _ in range(6):
            screen = self.d.tree()
            for name, item in self.switches(screen).items():
                if name in tested or name == "Enable all":
                    continue
                _, top, _, bottom = bounds(item)
                if top > self.d.height * 0.15 and bottom < self.d.height * 0.82:
                    self.check_toggle(name)
                    tested.add(name)
            self.d.scroll()
        self.d.back()
        require(tested, "No individual notification switch was available")
        return {"toggled_and_restored": sorted(tested)}

    @staticmethod
    def switches(tree):
        parents = {child: parent for parent in tree.iter() for child in parent}
        found = {}
        for node in tree.iter("node"):
            if node.get("checkable") != "true" or node.get("enabled") != "true":
                continue
            parent = node
            name = label(node)
            while not name and parent in parents:
                parent = parents[parent]
                name = next((label(child) for child in parent.iter("node")
                             if child.get("class") == "android.widget.TextView" and label(child) not in ("", "?", "More")), "")
            if name:
                found[name] = node
        return found

    def check_toggle(self, name):
        original = self.switches(self.d.tree()).get(name)
        require(original is not None, f"The {name!r} switch was not visible")
        value = original.get("checked")
        self.d.press(original)
        try:
            changed = self.switches(self.d.tree()).get(name)
            require(changed is not None and changed.get("checked") != value, f"The {name!r} switch did not change")
        finally:
            current = self.switches(self.d.tree()).get(name)
            if current is None:
                self.d.back()
                current = self.switches(self.d.tree()).get(name)
            require(current is not None, f"The {name!r} switch disappeared during restoration")
            if current.get("checked") != value:
                self.d.press(current)
            restored = self.switches(self.d.tree()).get(name)
            require(restored is not None and restored.get("checked") == value, f"The {name!r} switch was not restored")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--serial", default="emulator-5554")
    parser.add_argument("--avd", help="Start this existing AVD if the emulator is offline")
    parser.add_argument("--apk", type=Path, help="Install this APK as an update before testing")
    parser.add_argument("--output", type=Path, default=Path("local") / dt.datetime.now().strftime("qa-%Y%m%d-%H%M%S"))
    parser.add_argument("--suite", choices=("all", "smoke", "settings", "controls", "library", "downloads"), default="all")
    parser.add_argument("--case", type=re.compile, help="Run only the cases whose name matches this regular expression")
    parser.add_argument("--expected-tab", help="Visible name of the emulator's configured start tab")
    parser.add_argument("--download-track", help="A specific public title in Your likes for the offline test")
    args = parser.parse_args()
    require(re.fullmatch(r"emulator-\d+", args.serial), "Choose an Android emulator serial")
    args.output.mkdir(parents=True, exist_ok=True)
    require(not args.output.joinpath("results.jsonl").exists(), "Choose a fresh --output directory")
    d = Device(args.adb, args.serial)
    d.prepare(args.avd, args.apk)
    baseline_errors = d.app_errors()
    audit = Audit(d, args.output, args.case)
    audit.case("cold startup", lambda: audit.startup(args.expected_tab))
    if args.suite in ("all", "settings"):
        audit.case("open Settings from Library", audit.settings)
        for section, expected in NATIVE_SECTIONS:
            audit.case(f"SoundCloud settings - {section}", lambda section=section, expected=expected: audit.section(section, expected))
        audit.case("SoundCloud settings - notification switches", audit.notifications)
        for section, expected in ARSOUND_SECTIONS:
            audit.case(f"Arsound settings - {section}",
                       lambda section=section, expected=expected: audit.section(section, expected, custom=True))
    if args.suite in ("all", "settings", "controls"):
        native_controls = (
            (("Basic settings", "Language"), "App language"),
            (("Basic settings", "Change app icon"), "Classic"),
            (("Streaming quality", "Why high quality is unavailable"), "High quality audio (SoundCloud Go+)"),
            (("Account", "Sign out"), "Clear user data?"),
        )
        for path, target in native_controls:
            audit.case(f"SoundCloud control - {path[-1]}", lambda path=path, target=target: audit.settings_path(path, target))
        audit.case("SoundCloud control - waveform comments switch", audit.waveform_switch)
        audit.case("Arsound settings search", audit.settings_search)
        for section, names in (
            ("Appearance", ("Play button glow", "Smooth player collapse")),
            ("Playback", ("Smooth transition between tracks", "No gap between tracks", "Average volume")),
            ("Equalizer", ("Turn on the equalizer", "Extended mode")),
            ("Developer", ("Developer options",)),
        ):
            audit.case(f"Arsound switches - {section}", lambda section=section, names=names: audit.custom_switches(section, names))
    if args.suite in ("all", "library"):
        for name, expected in LIBRARY_SECTIONS:
            audit.case(f"Library - {name}", lambda name=name, expected=expected: audit.library_page(name, expected))
    if args.suite in ("all", "smoke"):
        if args.suite == "smoke":
            audit.case("SoundCloud settings - Downloads", lambda: audit.section("Downloads", "Storage and downloads"))
        audit.case("track multi-select", audit.selection)
        audit.case("real SoundCloud playback", audit.playback)
        audit.case("SoundCloud media queue", audit.media_queue)
    if args.suite in ("all", "downloads"):
        audit.case("download, play offline and remove the test copy", lambda: audit.download_and_play_offline(args.download_track))
    require(audit.results, "No scenario matched --case in the selected suite")
    errors = sorted(d.app_errors() - baseline_errors)
    args.output.joinpath("app-errors.log").write_text("\n".join(errors), encoding="utf-8")
    summary = {"emulator": args.serial, "passed": sum(r["status"] == "pass" for r in audit.results),
               "failed": sum(r["status"] != "pass" for r in audit.results), "new_crashes_or_anrs": len(errors)}
    args.output.joinpath("summary.json").write_text(json.dumps(summary, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(summary), flush=True)
    return 1 if summary["failed"] or errors else 0


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    raise SystemExit(main())
