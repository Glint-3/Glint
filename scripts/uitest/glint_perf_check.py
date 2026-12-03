#!/usr/bin/env python3
"""Glint speed and smoothness on a very large playlist (20,500 movies, 7,200 series on GitHub).

    python scripts/uitest/glint_perf_check.py [serial] [--first] [--starts N]

What it measures (Glint test app only; it moves around, it changes nothing):
  first start   --first: the very first opening, when the app reads the whole playlist
  cold start    the app closed and opened again (N times, 3 by default): until Home is shown whole
                (the app's own "GlintSpeed home" line) and the launch itself (am start -W)
  first rows    Home -> Movies and Home -> Series: until the highlight is on the page's first row
  page switch   the second time Home -> Movies (the page is ready by then)
  scrolling     20 rows down and 20 posters along a row, on Movies and on Series, frame by frame
                (dumpsys gfxinfo: the share of frames slower than 34 ms and 50 ms, and how many
                took longer than 100 ms; 16.7 ms is a smooth frame, 34 ms one skipped)
  memory        dumpsys meminfo TOTAL after each part, the highest is the one that counts

  --night       GitHub's pretend TV draws without a graphics chip, so there the frames are only
                written down, never warned about (smoothness is judged on the real TV)

Memory is read all through the run (every few seconds, except while a start or a page opening is
being timed) and the highest is told with the screen and the step it happened on.

Only gross problems FAIL (exit code 1): the app crashed or closed, or memory over 400 MB.
The rest are WARN lines (an emulator on a shared machine without a graphics card is slow and
uneven: its numbers are for comparing runs, not for judging the TV).
Writes perf.md and perf.json into GLINT_OUT (or .uitest/reports).
"""
import json
import os
import re
import statistics
import subprocess
import sys
import threading
import time

PKG = "com.osama.xtreamtv.glinttest"
UP, DOWN, LEFT, RIGHT, OK, BACK = 19, 20, 21, 22, 23, 4
SLOW = float(os.environ.get("GLINT_CHECK_SLOW", "1") or 1)
OUT = os.environ.get("GLINT_OUT") or os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", ".uitest", "reports")
os.makedirs(OUT, exist_ok=True)
args = [a for a in sys.argv[1:] if not a.startswith("--") and not a.isdigit()]
serial = args[0] if args else None
NIGHT = "--night" in sys.argv
STARTS = int(sys.argv[sys.argv.index("--starts") + 1]) if "--starts" in sys.argv else 3

# Gross limits (FAIL) and the warning lines (WARN). Emulator numbers: generous on purpose.
MEMORY_FAIL_MB = 400
WARN = {"home_ms": 10000, "first_rows_ms": 6000, "switch_ms": 4000, "over34": 20.0, "over50": 10.0, "over100": 5, "memory_mb": 300}

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import glint_home_check as g  # noqa: E402  (Screen: the screen's structure)
g.serial = serial

lines, gross, warns, data = [], [], [], {"scroll": {}, "memory": {}}


def adb(*a, timeout=120):
    cmd = ["adb"] + (["-s", serial] if serial else []) + list(a)
    try:
        return subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=timeout).stdout
    except subprocess.TimeoutExpired:
        return ""


def say(text):
    print(text, flush=True)
    lines.append(text)


def warn(text):
    warns.append(text)
    say("WARN " + text)


def fail(text):
    gross.append(text)
    say("FAIL " + text)


def keys(code, n, gap=0.3):
    """n presses in one go on the device (one adb call: no pause from the computer between them)."""
    adb("shell", "for i in $(seq %d); do input keyevent %d; sleep %s; done" % (n, code, gap), timeout=60 + n * 3)


def key(code, wait=1.0):
    adb("shell", "input", "keyevent", str(code))
    time.sleep(wait * SLOW)


def speed(pattern, timeout):
    """Waits for a GlintSpeed line matching [pattern]; its first number, or None."""
    end = time.time() + timeout * SLOW
    while time.time() < end:
        out = adb("logcat", "-d", "-s", "GlintSpeed:I")
        found = re.findall(pattern, out)
        if found:
            return int(found[-1])
        time.sleep(0.5)
    return None


def alive():
    return bool(adb("shell", "pidof", PKG).strip())


def crashed():
    out = adb("logcat", "-d", "-b", "crash")
    return [l for l in out.splitlines() if PKG in l or "FATAL EXCEPTION" in l]


PARTS = ("Java Heap", "Native Heap", "Code", "Stack", "Graphics", "Private Other", "System")
timing = threading.Event()   # set while a start or a page opening is timed: memory is not read then
sampling = threading.Event()
reading = threading.Lock()
step_now = ["the start"]
samples = []


def read_memory():
    """(MB, the parts in MB) of the app now, or (None, {})."""
    out = adb("shell", "dumpsys", "meminfo", PKG)
    m = re.search(r"TOTAL PSS:\s+(\d+)", out) or re.search(r"^\s*TOTAL:?\s+(\d+)", out, re.M)
    parts = {}
    for name in PARTS:
        p = re.search(r"^\s*%s:\s+(\d+)" % name, out, re.M)
        if p:
            parts[name] = round(int(p.group(1)) / 1024)
    return (round(int(m.group(1)) / 1024) if m else None), parts


def sample():
    with reading:
        mb, parts = read_memory()
        if mb:
            samples.append({"mb": mb, "step": step_now[0], "screen": g.front() or "?", "parts": parts})
        return mb


def sampler():
    while sampling.is_set():
        if not timing.is_set():
            try:
                sample()
            except Exception:  # a reading that fails is only a missing reading
                pass
        time.sleep(5)


def memory(where):
    mb = sample()
    data["memory"][where] = mb
    say("   memory %-22s %s MB" % (where, mb if mb is not None else "?"))
    return mb


def frames_reset():
    adb("shell", "dumpsys", "gfxinfo", PKG, "reset")


def frames_read(where):
    """Every frame since the reset, from gfxinfo's histogram; the slowest few from framestats."""
    out = adb("shell", "dumpsys", "gfxinfo", PKG, "framestats")
    hist = {}
    m = re.search(r"HISTOGRAM:([^\n]*)", out)
    if m:
        for ms, n in re.findall(r"(\d+)ms=(\d+)", m.group(1)):
            hist[int(ms)] = hist.get(int(ms), 0) + int(n)
    total = sum(hist.values())
    over = lambda limit: sum(n for ms, n in hist.items() if ms > limit)
    # framestats: one line per recent frame (the last 120 or so), times in nanoseconds.
    durations = []
    head = None
    for line in out.splitlines():
        if line.startswith("Flags,"):
            head = line.split(",")
            continue
        if head and re.match(r"^\d+,", line):
            cells = line.split(",")
            try:
                row = dict(zip(head, cells))
                if row.get("Flags") == "0":
                    durations.append((int(row["FrameCompleted"]) - int(row["IntendedVsync"])) / 1e6)
            except (KeyError, ValueError):
                pass
        elif head and not line.strip():
            head = None
    pct = lambda n: round(100.0 * n / total, 1) if total else 0.0
    r = {"frames": total, "over34_pct": pct(over(34)), "over50_pct": pct(over(50)), "over100": over(100),
         "p50_ms": percentile(hist, 50), "p90_ms": percentile(hist, 90), "p99_ms": percentile(hist, 99),
         "worst_recent_ms": round(max(durations), 1) if durations else None}
    data["scroll"][where] = r
    say("   frames %-22s %4d frames  over 34 ms %5.1f%%  over 50 ms %5.1f%%  over 100 ms %3d  (p50 %s, p90 %s, p99 %s ms; worst recent %s ms)" % (
        where, r["frames"], r["over34_pct"], r["over50_pct"], r["over100"], r["p50_ms"], r["p90_ms"], r["p99_ms"], r["worst_recent_ms"]))
    if total == 0:
        warn("%s: no frames were counted (gfxinfo said nothing)" % where)
    elif not NIGHT:
        if r["over34_pct"] > WARN["over34"]:
            warn("%s: %.1f%% of frames slower than 34 ms (warns above %s%%)" % (where, r["over34_pct"], WARN["over34"]))
        if r["over50_pct"] > WARN["over50"]:
            warn("%s: %.1f%% of frames slower than 50 ms (warns above %s%%)" % (where, r["over50_pct"], WARN["over50"]))
        if r["over100"] > WARN["over100"]:
            warn("%s: %d frames took longer than 100 ms (warns above %d)" % (where, r["over100"], WARN["over100"]))
    return r


def percentile(hist, p):
    total = sum(hist.values())
    if not total:
        return None
    seen = 0
    for ms in sorted(hist):
        seen += hist[ms]
        if seen * 100 >= total * p:
            return ms
    return max(hist)


def launch_component():
    out = adb("shell", "cmd", "package", "resolve-activity", "--brief", "-c", "android.intent.category.LEANBACK_LAUNCHER", PKG)
    # Only Glint's own: with two launcher entries in the app, Android answers with its own "choose an app" window
    # (3 Dec: the leak finder's entry, and the night's Speed run measured nothing).
    comp = [l.strip() for l in out.splitlines() if l.strip().startswith(PKG + "/")]
    return comp[-1] if comp else None


def start(label, timeout):
    """Closes the app, opens it, waits for Home shown whole. (launch ms, home ms, wall ms)."""
    step_now[0] = label
    timing.set()
    with reading:  # a memory reading under way ends first
        pass
    adb("shell", "am", "force-stop", PKG)
    time.sleep(1.5)
    adb("logcat", "-c")
    comp = launch_component()
    t0 = time.time()
    # With several playlists a plain start stops on the playlists page: the playlist in use is
    # opened by the app itself (a test-build extra), as a TV with one playlist starts.
    out = adb("shell", "am", "start", "-W", "-n", comp or (PKG + "/com.osama.xtreamtv.PlaylistsActivity"), "--ez", "glint_open_active", "true")
    m = re.search(r"TotalTime:\s*(\d+)", out)
    launch = int(m.group(1)) if m else None
    home = speed(r"GlintSpeed[^:]*: home (\d+)", timeout)
    timing.clear()
    wall = int((time.time() - t0) * 1000) if home is not None else None
    say("   %-14s launch %s ms, Home shown whole %s ms after it started (about %s ms on the clock)" % (label, launch, home, wall))
    return launch, home, wall


def to_tile(tile):
    for _ in range(8):
        s = g.Screen()
        f = s.focused()
        if f is not None and s.rid(f).startswith("tile_"):
            break
        key(UP, 0.8)
    # Back from a page leaves the highlight on that page's tile, which can be either side of the
    # one wanted (Series sits right of Movies), so look both ways: Right first, then Left.
    for direction, presses in ((RIGHT, 6), (LEFT, 10)):
        for _ in range(presses):
            s = g.Screen()
            f = s.focused()
            if f is not None and s.rid(f) == tile:
                return True
            key(direction, 0.8)
    s = g.Screen()
    f = s.focused()
    return f is not None and s.rid(f) == tile


def open_page(kind, label):
    """Home -> the page. ms until the highlight is on its first row (the app's own line)."""
    want = "MOVIE" if kind == "movies" else "SERIES"
    if not to_tile("tile_" + kind):
        warn("%s: the %s tile on Home was not reached" % (label, kind))
        return None
    step_now[0] = label
    timing.set()
    with reading:
        pass
    adb("logcat", "-c")
    frames_reset()
    key(OK, 0.2)
    ms = speed(r"catalog %s highlight on the first row (\d+) ms" % want, 90)
    timing.clear()
    say("   %-22s the highlight on the first row %s ms after the page opened" % (label, ms))
    time.sleep(3 * SLOW)
    return ms


def back_home():
    for _ in range(4):
        if g.front() == "HomeActivity":
            return True
        key(BACK, 2.5)
    return g.front() == "HomeActivity"


def scroll(kind):
    step_now[0] = "%s, 20 rows down" % kind
    frames_reset()
    keys(DOWN, 20)
    time.sleep(2)
    frames_read("%s, 20 rows down" % kind)
    keys(UP, 3)
    time.sleep(1.5)
    step_now[0] = "%s, along a row" % kind
    frames_reset()
    keys(RIGHT, 20)
    time.sleep(2)
    frames_read("%s, along a row" % kind)
    memory("after %s" % kind)


def check_alive(where):
    if not alive() or g.front() is None:
        c = crashed()
        fail("the app closed or crashed %s%s" % (where, (": " + c[0][:200]) if c else ""))
        return False
    return True


def main():
    if PKG not in adb("shell", "pm", "list", "packages", PKG):
        print("FAIL Glint test is not installed on this device")
        return 1
    adb("logcat", "-b", "crash", "-c")
    sampling.set()
    threading.Thread(target=sampler, daemon=True).start()
    say("## Glint speed and smoothness")

    if "--first" in sys.argv:
        launch, home, wall = start("first start", 300)
        data["first_start"] = {"launch_ms": launch, "home_ms": home, "wall_ms": wall}
        if home is None:
            warn("first start: Home was not shown whole within 5 minutes")
        time.sleep(20 * SLOW)  # the pages are worked out in the background after Home is shown
        check_alive("on the first start")

    homes, launches = [], []
    for n in range(STARTS):
        launch, home, wall = start("cold start %d" % (n + 1), 120)
        if launch is not None:
            launches.append(launch)
        if home is not None:
            homes.append(home)
        time.sleep(4 * SLOW)
    data["cold_start"] = {"launch_ms": launches, "home_ms": homes}
    if homes:
        med = int(statistics.median(homes))
        say("   cold start: Home shown whole after %d ms (middle of %d)" % (med, len(homes)))
        if med > WARN["home_ms"]:
            warn("cold start: Home took %d ms to be shown whole (warns above %d)" % (med, WARN["home_ms"]))
    else:
        warn("cold start: no 'Home shown' line from the app")
    if not check_alive("after the cold starts"):
        return finish()
    time.sleep(10 * SLOW)  # Home rests: the Movies and Series pages are prepared meanwhile
    memory("Home")

    for kind in ("movies", "series"):
        ms = open_page(kind, "%s first rows" % kind.capitalize())
        data["%s_first_rows_ms" % kind] = ms
        frames_read("Home to %s" % kind)
        if ms is None:
            warn("%s: no 'highlight on the first row' line within 90 s" % kind)
        elif ms > WARN["first_rows_ms"]:
            warn("%s: first rows after %d ms (warns above %d)" % (kind, ms, WARN["first_rows_ms"]))
        if not check_alive("on the %s page" % kind):
            return finish()
        scroll(kind)
        if not check_alive("while scrolling %s" % kind):
            return finish()
        if not back_home():
            warn("Back did not bring Home back from %s" % kind)
        time.sleep(3 * SLOW)

    # The page switch: Home -> Movies again, now that the page is ready.
    ms = open_page("movies", "page switch Home to Movies")
    data["switch_ms"] = ms
    frames_read("page switch")
    if ms is not None and ms > WARN["switch_ms"]:
        warn("page switch Home to Movies: %d ms (warns above %d)" % (ms, WARN["switch_ms"]))
    check_alive("on the page switch")
    memory("end")
    back_home()
    return finish()


def finish():
    sampling.clear()
    with reading:
        peak = max(samples, key=lambda x: x["mb"]) if samples else None
    top = peak["mb"] if peak else None
    data["memory_max_mb"], data["memory_peak"], data["memory_samples"] = top, peak, samples
    where = ""
    if peak:
        where = " on %s, during: %s" % (peak["screen"], peak["step"])
        say("   memory, highest of %d readings: %d MB%s (%s)" % (
            len(samples), top, where, ", ".join("%s %d" % (k, v) for k, v in sorted(peak["parts"].items(), key=lambda x: -x[1]))))
    if top is None:
        fail("memory could not be read at all")
    elif top > MEMORY_FAIL_MB:
        fail("memory reached %d MB%s (the limit is %d MB)" % (top, where, MEMORY_FAIL_MB))
    elif top > WARN["memory_mb"]:
        warn("memory reached %d MB%s (warns above %d MB)" % (top, where, WARN["memory_mb"]))
    c = crashed()
    if c and not any("crash" in x for x in gross):
        fail("a crash was logged: %s" % c[0][:200])
    data["warnings"], data["failures"] = warns, gross
    json.dump(data, open(os.path.join(OUT, "perf.json"), "w", encoding="utf-8"), indent=1)
    table = perf_table()
    open(os.path.join(OUT, "perf.md"), "w", encoding="utf-8").write(table)
    print(table)
    print("| perf | %d failed | %d warnings |" % (len(gross), len(warns)))
    return 1 if gross else 0


def perf_table():
    """The numbers as a table for the run's Summary page."""
    def v(x, unit=" ms"):
        return "-" if x is None else ("%s%s" % (x, unit))
    first = data.get("first_start", {})
    cold = data.get("cold_start", {})
    rows = ["## Speed and smoothness (emulator, 20,500 movies and 7,200 series)", "",
            "| What | Result |", "|---|---|"]
    if first:
        rows.append("| First start (reads the whole playlist), Home shown | %s |" % v(first.get("home_ms")))
    if cold.get("home_ms"):
        rows.append("| Cold start, Home shown whole (middle of %d) | %s |" % (len(cold["home_ms"]), v(int(statistics.median(cold["home_ms"])))))
    if cold.get("launch_ms"):
        rows.append("| Cold start, first picture of the app | %s |" % v(int(statistics.median(cold["launch_ms"]))))
    rows.append("| Movies: highlight on the first row | %s |" % v(data.get("movies_first_rows_ms")))
    rows.append("| Series: highlight on the first row | %s |" % v(data.get("series_first_rows_ms")))
    rows.append("| Page switch Home to Movies (second time) | %s |" % v(data.get("switch_ms")))
    rows.append("| Memory, highest | %s |" % v(data.get("memory_max_mb"), " MB"))
    peak = data.get("memory_peak")
    if peak:
        rows.append("| ...on this screen | %s |" % peak["screen"])
        rows.append("| ...during | %s |" % peak["step"])
        rows.append("| ...made of | %s |" % ", ".join("%s %d MB" % (k, v) for k, v in sorted(peak["parts"].items(), key=lambda x: -x[1])))
    if NIGHT:
        rows += ["", "Frames (a pretend TV draws without a graphics chip: written down for later, never a warning; smoothness is judged on the real TV):"]
    rows += ["", "| Frames | Frames drawn | Slower than 34 ms | Slower than 50 ms | Over 100 ms | Middle | 9 in 10 under |", "|---|---|---|---|---|---|---|"]
    for where, r in data["scroll"].items():
        rows.append("| %s | %d | %.1f%% | %.1f%% | %d | %s | %s |" % (where, r["frames"], r["over34_pct"], r["over50_pct"], r["over100"], v(r["p50_ms"]), v(r["p90_ms"])))
    rows.append("")
    if gross:
        rows += ["**Failed:**"] + ["- " + x for x in gross] + [""]
    if warns:
        rows += ["Warnings (the emulator is slow; compare with earlier runs):"] + ["- " + x for x in warns] + [""]
    return "\n".join(rows) + "\n"


if __name__ == "__main__":
    sys.exit(main())
