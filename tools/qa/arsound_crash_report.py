#!/usr/bin/env python3
"""Collect Arsound crash records from an ADB device or an Android bug report."""

import argparse
from datetime import datetime
import io
from pathlib import Path
import re
import subprocess
from zipfile import ZipFile


PACKAGES = ("com.arsound.app", "com.kugou.viper")
LOG_ENTRY = re.compile(r"\s(\d+)\s+\d+\s+[VDIWEFS]\s+(AndroidRuntime|DEBUG|libc|am_crash|am_anr)\s*:\s*(.*)$")
SENSITIVE = (
    (re.compile(r"https?://[^\s,<>\])]+", re.IGNORECASE), "[URL]"),
    (re.compile(r"\b[\w.%+-]+@[\w.-]+\.[A-Za-z]{2,}\b"), "[email]"),
    (re.compile(r"\b(?:Bearer|OAuth)\s+[\w./=+-]{12,}", re.IGNORECASE), "[authorization]"),
)


def crash_lines(lines, packages):
    package_pattern = "(?:" + "|".join(map(re.escape, packages)) + r")(?:\:[\w.-]+)?"
    owner = re.compile(r"(?:^Process:\s*" + package_pattern + r",\s*PID:|>>>\s*" + package_pattern + r"\s*<<<)")
    system_owner = re.compile(r"(?:\[|,)\s*" + package_pattern + r"\s*(?:,|\])")
    pending = {}
    selected = []
    for raw in lines:
        line = raw.rstrip()
        entry = LOG_ENTRY.search(line)
        if not entry:
            continue
        pid, tag, message = entry.groups()
        if tag in ("am_crash", "am_anr"):
            if system_owner.search(message):
                selected.append([line])
            continue
        key = pid, tag
        if (key not in pending or message.startswith("FATAL EXCEPTION:")
                or (tag == "DEBUG" and message.startswith("*** ***"))):
            pending[key] = ([], False)
        block, matches_owner = pending[key]
        if owner.search(message) and not matches_owner:
            selected.append(block)
            pending[key] = (block, True)
        if len(block) < 240:
            block.append(line)
    return list(dict.fromkeys(line for block in selected for line in block))[-1600:]


def from_bugreport(path, packages):
    if path.suffix.casefold() != ".zip":
        with path.open(encoding="utf-8", errors="replace") as report:
            return crash_lines(report, packages)
    with ZipFile(path) as archive:
        name = next((name for name in archive.namelist() if Path(name).name.startswith("bugreport-")
                     and name.endswith(".txt")), None)
        if name is None:
            raise RuntimeError("The ZIP does not contain a bugreport-*.txt file")
        with io.TextIOWrapper(archive.open(name), encoding="utf-8", errors="replace") as report:
            return crash_lines(report, packages)


def from_device(adb, serial, packages):
    command = [adb] + (["-s", serial] if serial else [])

    def run(*args):
        result = subprocess.run(command + list(args), capture_output=True, encoding="utf-8", errors="replace", timeout=30)
        if result.returncode:
            raise RuntimeError(result.stderr.strip() or f"ADB failed for {' '.join(args)}")
        return result.stdout.strip()

    version = run("shell", "getprop", "ro.build.version.release")
    sdk = run("shell", "getprop", "ro.build.version.sdk")
    model = run("shell", "getprop", "ro.product.model")
    details = [f"Device: {model}", f"Android: {version} (API {sdk})"]
    for package in packages:
        data = run("shell", "dumpsys", "package", package)
        fields = [line.strip() for line in data.splitlines()
                  if line.strip().startswith(("versionName=", "versionCode="))]
        if not fields:
            continue
        details.extend(["", package, *fields[:2]])
        if sdk.isdecimal() and int(sdk) >= 30:
            recent = run("shell", "dumpsys", "activity", "exit-info", package)
            process = re.escape(package) + r"(?::[\w.-]+)?"
            reasons = re.findall(r"^\s*timestamp=([^\r\n]+)\r?\n\s*(process=" + process +
                                 r"\s+reason=[^\r\n]+)", recent, re.MULTILINE)
            details.extend(f"{timestamp} {reason}" for timestamp, reason in reasons[:20])
    crash = run("logcat", "-b", "crash", "-d", "-v", "threadtime")
    events = run("logcat", "-b", "events", "-d", "-v", "threadtime", "am_crash:I", "am_anr:I", "*:S")
    records = crash_lines((crash + "\n" + events).splitlines(), packages)
    return details + [""] + (records or ["No matching Arsound crash records in logcat."])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--adb", default="adb", help="Path to the ADB executable")
    parser.add_argument("--serial", help="Device serial when more than one device is connected")
    parser.add_argument("--bugreport", type=Path, help="Use an Android bug report ZIP or text file instead of ADB")
    parser.add_argument("--package", choices=PACKAGES, help="Limit the report to one Arsound variant")
    parser.add_argument("--output", type=Path, default=Path(datetime.now().strftime("arsound-crashes-%Y%m%d-%H%M%S.txt")))
    args = parser.parse_args()
    packages = (args.package,) if args.package else PACKAGES
    lines = from_bugreport(args.bugreport, packages) if args.bugreport else from_device(args.adb, args.serial, packages)
    report = "Arsound crash report\n\n" + ("\n".join(lines) if lines else "No matching Arsound crash records found.") + "\n"
    for pattern, replacement in SENSITIVE:
        report = pattern.sub(replacement, report)
    try:
        with args.output.open("x", encoding="utf-8") as destination:
            destination.write(report)
    except FileExistsError:
        parser.error(f"The report already exists: {args.output}")
    print(args.output.resolve())


if __name__ == "__main__":
    main()
