#!/usr/bin/env python3
"""The family dashboard and a TV (step 2, 21 Dec 2026): what the TV tells, and what may be asked of it.

    python scripts/uitest/glint_family_check.py [serial]

Uses the Glint test app with a made-up code and the made-up dashboard in mock_server.py (started here when it is not
running); the family's own code and dashboard are never used, and the made-up code is taken off again at the end.

  numbers      the daily line arrives with the version, the time to Home and the switches acting
  switches     two set on the dashboard act on the TV and are said so; taken off, they go off
  freeze       one that never ended (Glint closed meanwhile) is told at the next start
  full report  asked for once, it arrives once, with the lines the Share report has, and no login or address
Prints PASS / FAIL lines for scripts/test.py.
"""
import json
import os
import re
import subprocess
import sys
import time
import urllib.request

PKG = "com.osama.xtreamtv.glinttest"
HERE = os.path.dirname(os.path.abspath(__file__))
serial = next((a for a in sys.argv[1:] if not a.startswith("--")), None)
results = []


def adb(*a):
    cmd = ["adb"] + (["-s", serial] if serial else []) + list(a)
    return subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8", errors="replace").stdout


def dash(query=""):
    return json.loads(urllib.request.urlopen("http://127.0.0.1:8090/dash?" + query, timeout=5).read())


def result(ok, name, detail=""):
    results.append(ok)
    print(("PASS " if ok else "FAIL ") + name + (": " + detail if detail else ""), flush=True)


def library(*extras):
    adb("shell", "am", "broadcast", "-a", PKG + ".LIBRARY", "-p", PKG, *extras)
    time.sleep(1)


def daily():
    """A daily line now; what the dashboard then holds."""
    before = len([s for s in dash()["seen"] if s.get("kind") == "daily"])
    adb("shell", "am", "broadcast", "-a", PKG + ".PROBLEM", "-p", PKG, "--es", "kind", "daily")
    for _ in range(20):
        time.sleep(0.5)
        lines = [s for s in dash()["seen"] if s.get("kind") == "daily"]
        if len(lines) > before:
            time.sleep(1)   # the answer is taken in
            return lines[-1]
    return None


server = None
try:
    dash()
except (OSError, ValueError):
    server = subprocess.Popen([sys.executable, os.path.join(HERE, "mock_server.py")], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    for _ in range(40):
        time.sleep(0.5)
        try:
            dash()
            break
        except (OSError, ValueError):
            pass
adb("reverse", "tcp:8090", "tcp:8090")
dash("set=&ask=&forget=1")
# The day's count of sends starts again (the test app's own file; a debuggable build only).
adb("shell", "am", "force-stop", PKG)
adb("shell", f"run-as {PKG} rm -f shared_prefs/family_problems.xml")
adb("logcat", "-c")
adb("shell", "am", "start", "-n", PKG + "/com.osama.xtreamtv.PlaylistsActivity", "--ez", "glint_open_active", "true")
began = time.time()
time.sleep(14)
library("--es", "server", "http://127.0.0.1:8090/")
library("--es", "family_test", "on")

try:
    one = daily()
    health = (one or {}).get("health") or {}
    result(bool(one) and one.get("sw") == [], "numbers: the daily line arrives, no switch acting", f"version {one and one.get('app')}, day {one and one.get('day')}")
    result(0 < health.get("home_ms", 0) <= 600000 and "free_mb" in health, "numbers: time to Home and free room", ", ".join(f"{k} {v}" for k, v in health.items()))

    dash("set=light_mode,pause_background&ask=check-1")
    daily()            # its answer brings the switches and the request
    two = daily()      # and this one says what acts
    result(sorted((two or {}).get("sw") or []) == ["light_mode", "pause_background"], "switches: set on the dashboard, they act", str((two or {}).get("sw")))

    full = []
    while time.time() - began < 200 and not full:   # big jobs wait for the start's first 90 seconds
        time.sleep(3)
        full = dash()["full"]
    result(len(full) == 1 and full[0]["ask"] == "check-1", "full report: asked for, it arrives", f"{full[0]['packed'] // 1024} KB packed, version {full[0]['app']}" if full else "none came")
    if full:
        text = urllib.request.urlopen("http://127.0.0.1:8090/dash-full", timeout=10).read().decode()
        own = adb("exec-out", "run-as", PKG, "cat", "files/diagnostics.log").splitlines()
        numbers = {m[0] for l in own if (m := re.match(r"#\d+", l))}
        there = {m[0] for l in text.splitlines() if (m := re.match(r"#\d+", l))}
        # What was written after the report was made is not in it.
        top = max((int(n[1:]) for n in there), default=0)
        # A report over the size limit leaves out its oldest lines, and says so.
        cut = re.search(r"\((\d+) older entries left out", text)
        low = min((int(n[1:]) for n in there), default=0) if cut else 0
        missing = [n for n in numbers if low <= int(n[1:]) <= top and n not in there]
        result(len(there) > 20 and not missing, "full report: every line the Share report has",
               f"{len(there)} lines, {len(missing)} missing" + (f", the {cut[1]} oldest left out for the size" if cut else ""))
        result("Storage:" in text and "crashes:" in text and "Totals:" in text, "full report: its summary and storage too")
        # The made-up playlist's own login and server, and anything that looks like an address.
        found = [w for w in ("uitest", "127.0.0.1", "TESTTEST") if w.lower() in text.lower()] + re.findall(r"https?://\S+|\b\d{1,3}(?:\.\d{1,3}){3}\b", text)[:3]
        result(not found, "full report: no login, code or address", f"{len(found)} found")

    dash("set=")
    daily()
    three = daily()
    result(bool(three) and three.get("sw") == [], "switches: taken off, they go off", str((three or {}).get("sw")))
    result(len(dash()["full"]) == 1, "full report: sent once, not again", str(len(dash()["full"])))
    # A freeze nobody waited for: the screen stands still, Glint is closed, and the next start tells it.
    # (In the background: "am broadcast" waits for the answer, and Glint must be closed while it still stands still.)
    adb("shell", f"am broadcast -a {PKG}.PROBLEM -p {PKG} --es kind stuck >/dev/null 2>&1 &")
    time.sleep(8)
    adb("shell", "am", "force-stop", PKG)
    adb("shell", "am", "start", "-n", PKG + "/com.osama.xtreamtv.PlaylistsActivity", "--ez", "glint_open_active", "true")
    told = []
    for _ in range(25):
        time.sleep(2)
        told = [s for s in dash()["seen"] if s.get("kind") == "freeze"]
        if told:
            break
    result(len(told) == 1, "a freeze that never ended: told at the next start", f"{len(told)} told")
    result("FATAL" not in adb("logcat", "-d", "-s", "AndroidRuntime:E"), "no crash")
finally:
    library("--es", "family_test", "off")
    library("--es", "server", "")
    adb("shell", "am", "force-stop", PKG)
    if server:
        server.terminate()
sys.exit(0 if all(results) else 1)
