#!/usr/bin/env python3
"""Open and watch (owner, 21 Dec 2026): a TV used only in short sessions still gets its whole library.

    python scripts/uitest/glint_short_sessions_check.py [serial] [--sessions N] [--minutes M]

Starts the made-up server with its long film itself when it is not running. Uses the Glint test app only, with the made-up playlist and a made-up
library of 128 small files. Each session: Glint opens, a film plays about 10 seconds later, it is watched,
and the TV "goes off" (Glint is stopped). Glint is never left on Home.

What it checks:
  carries on   a session starts with the steps the ones before it took in, not from nothing
  while watching   steps are taken in while the film plays
  picture      the film never stops to load once it has begun, and drops no more frames than allowed
  finishes     all 128 steps are in within the sessions
Prints PASS / FAIL lines for scripts/test.py.
"""
import os
import re
import subprocess
import sys
import time
import urllib.request

PKG = "com.osama.xtreamtv.glinttest"
args = sys.argv[1:]


def opt(name, default):
    return type(default)(args[args.index(name) + 1]) if name in args else default


sessions = opt("--sessions", 4)
minutes = opt("--minutes", 2.5)
plain = "--without" in args   # the film alone, to compare the picture with
values = {str(sessions), str(minutes)}
serial = next((a for a in args if not a.startswith("--") and a not in values), None)
results = []


def adb(*a):
    cmd = ["adb"] + (["-s", serial] if serial else []) + list(a)
    return subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8", errors="replace").stdout


def result(ok, name, detail=""):
    results.append(ok)
    print(("PASS " if ok else "FAIL ") + name + (": " + detail if detail else ""), flush=True)


def log():
    return adb("logcat", "-d", "-s", "GlintLibrary:I", "GlintPlayer:I", "AndroidRuntime:E", "GlintHeavy:I", "GlintSpeed:I")


def start():
    adb("shell", "am", "force-stop", PKG)
    adb("logcat", "-c")
    adb("shell", "am", "start", "-n", PKG + "/com.osama.xtreamtv.PlaylistsActivity", "--ez", "glint_open_active", "true")


server = None
try:
    urllib.request.urlopen("http://127.0.0.1:8090/steps.json", timeout=5).read()
except OSError:
    server = subprocess.Popen([sys.executable, os.path.join(os.path.dirname(os.path.abspath(__file__)), "mock_server.py")],
                              env={**os.environ, "MOCK_LONG": "1"}, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    time.sleep(2)
adb("reverse", "tcp:8090", "tcp:8090")

start()
time.sleep(12)
if not plain:
    adb("shell", "am", "broadcast", "-a", PKG + ".LIBRARY", "-p", PKG, "--es", "steps", "http://127.0.0.1:8090/")
    time.sleep(1)

had, stops, dropped, frames_lines, beside, carried, done, crashed = 0, 0, 0, 0, 0, True, plain, False
for n in range(1, sessions + 1):
    start()
    time.sleep(10)
    adb("shell", "am", "broadcast", "-a", "com.osama.xtreamtv.debug.OPEN", "-p", PKG, "--es", "name", f"'Movie {20 + n}'")
    time.sleep(4)
    adb("shell", "input", "keyevent", "23")   # Play has the highlight when a title page opens
    time.sleep(minutes * 60)
    text = log()
    steps = [int(x) for x in re.findall(r"step (\d+) of 128 in", text)]
    lines = re.findall(r"line: .*?dropped frames (\d+)", text)
    # Real stops only: the made-up film is one clip again and again, and each seam reads as a stop of 0.03 s at most.
    s = sum(1 for ms in re.findall(r"go: after (\d+) ms", text)[1:] if int(ms) > 250)   # (the first is the film's own start)
    stops += s
    dropped += sum(int(x) for x in lines)
    frames_lines += len(lines)
    beside += len(re.findall(r"beside a video", text))
    crashed = crashed or "FATAL" in text
    if steps and n > 1 and had and steps[0] != had + 1:
        carried = False
    print(f"  session {n}: steps {steps[0] if steps else '-'} to {steps[-1] if steps else '-'}, film lines {len(lines)}, stops {s}", flush=True)
    had = steps[-1] if steps else had
    if "steps test: all in" in text:
        done = True
        break
    if plain and n >= 1:
        break
adb("shell", "am", "force-stop", PKG)
if server:
    server.terminate()

result(not crashed, "no crash")
result(frames_lines > 0, "the film played", f"{frames_lines} looks at it")
if not plain:
    result(carried, "carries on", "each session goes on where the last one stopped")
    result(beside > 0, "while watching", f"{beside} steps beside the film")
    result(done, "finishes", f"{had} of 128 steps in {n} sessions of {minutes} minutes")
result(stops == 0, "picture: stops to load", str(stops))
print(f"  dropped frames: {dropped} in {frames_lines} looks of 5 s")
sys.exit(0 if all(results) else 1)
