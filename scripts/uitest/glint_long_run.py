#!/usr/bin/env python3
"""Glint used for hours, as a family TV is: is it as fast, as small and as steady at the end as at the start?

    python scripts/uitest/glint_long_run.py [serial] [--minutes 150]

The same round over and over (Glint test app, the made-up playlist): Home's rows, Movies (down, along, a title's
page), Series the same, Live TV, Search (a word typed and cleared), away to the TV's home and back. It only moves
and opens; it never presses OK on a button that changes something.

After every round: memory at rest on Home (and its parts), the time Movies took to open, what the app keeps on
storage. The first rounds warm everything up, so they are not compared.

FAIL: the app crashed, closed, or a round lost its way three times in a row.
WARN (until enough nights are known to set limits): the last quarter against the first (after the warm-up):
memory up over 25%, Movies over 1.5 times slower, storage up over 100 MB, memory at rest over 400 MB.
Writes long.md and long.json into GLINT_OUT (or .uitest/reports).
"""
import json
import os
import re
import statistics
import subprocess
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import glint_home_check as g  # noqa: E402

PKG = g.PKG
OUT = os.environ.get("GLINT_OUT") or os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", ".uitest", "reports")
os.makedirs(OUT, exist_ok=True)
MINUTES = int(sys.argv[sys.argv.index("--minutes") + 1]) if "--minutes" in sys.argv else 150
g.serial = next((a for a in sys.argv[1:] if not a.startswith("--") and not a.isdigit()), None)
UP, DOWN, LEFT, RIGHT, OK, BACK, TV_HOME = 19, 20, 21, 22, 23, 4, 3
WARM = 3   # rounds not compared
rounds, notes, warns, fails = [], [], [], []


def adb(*a, timeout=60):
    try:
        return subprocess.run(["adb"] + (["-s", g.serial] if g.serial else []) + list(a), capture_output=True, text=True,
                              encoding="utf-8", errors="replace", timeout=timeout).stdout
    except subprocess.TimeoutExpired:
        return ""


def keys(code, n=1, gap=0.5):
    adb("shell", "for i in $(seq %d); do input keyevent %d; sleep %s; done" % (n, code, gap), timeout=60 + int(n * (gap + 1.5)))


def wait_front(names, seconds):
    end = time.time() + seconds
    while time.time() < end:
        if g.front() in names:
            return True
        time.sleep(0.5)
    return False


def to_home():
    for _ in range(8):
        f = g.front()
        if f == "HomeActivity":
            return True
        if f is None:  # not in front at all
            launch()
            return wait_front(["HomeActivity"], 60)
        keys(BACK, 1, 0.2)
        time.sleep(2)
    return g.front() == "HomeActivity"


def launch():
    adb("shell", "am", "start", "-n", PKG + "/com.osama.xtreamtv.PlaylistsActivity", "--ez", "glint_open_active", "true")


def on_tile(tile):
    """The highlight on a tile of the top bar: up to the bar, then along it."""
    for _ in range(14):
        s = g.Screen()
        f = s.focused()
        if f is not None and s.rid(f).startswith("tile_"):
            break
        keys(UP, 1, 0.2)
        time.sleep(0.8)
    for code, n in ((RIGHT, 6), (LEFT, 10)):
        for _ in range(n):
            s = g.Screen()
            f = s.focused()
            if f is not None and s.rid(f) == tile:
                return True
            keys(code, 1, 0.2)
            time.sleep(0.7)
    return False


def open_tile(tile, front):
    """(reached, ms until the page is in front) pressing OK only with the highlight confirmed on the tile."""
    if not on_tile(tile):
        return False, None
    t = time.time()
    keys(OK, 1, 0)
    ok = wait_front([front], 40)
    return ok, int((time.time() - t) * 1000)


def memory():
    out = adb("shell", "dumpsys", "meminfo", PKG)
    m = re.search(r"TOTAL PSS:\s+(\d+)", out) or re.search(r"^\s*TOTAL:?\s+(\d+)", out, re.M)
    parts = {}
    for name in ("Java Heap", "Native Heap", "Graphics"):
        p = re.search(r"^\s*%s:\s+(\d+)" % name, out, re.M)
        if p:
            parts[name] = round(int(p.group(1)) / 1024)
    sql = re.search(r"MEMORY_USED:\s+(\d+)", out)
    parts["Database"] = round(int(sql.group(1)) / 1024) if sql else None
    views = re.search(r"Activities:\s+(\d+)", out)
    return (round(int(m.group(1)) / 1024) if m else None), parts, (int(views.group(1)) if views else None)


def storage():
    out = adb("shell", "run-as", PKG, "du", "-s", "-k", ".", timeout=90)
    m = re.match(r"\s*(\d+)", out)
    return round(int(m.group(1)) / 1024) if m else None


def crashed():
    return [l for l in adb("logcat", "-d", "-b", "crash").splitlines() if "Process: " + PKG in l]


def catalog(tile):
    ok, ms = open_tile(tile, "CatalogActivity")
    if not ok:
        return None
    time.sleep(6)
    keys(DOWN, 6, 0.6)
    keys(RIGHT, 8, 0.4)
    time.sleep(2)
    # A title's page, when the highlight is on a poster (never on a button of the page).
    s = g.Screen()
    f = s.focused()
    if f is not None and s.inside(f, "home_rows") and "RecyclerView" in (s.parent.get(f).get("class") if s.parent.get(f) is not None else ""):
        keys(OK, 1, 0)
        if wait_front(["TitleActivity"], 20):
            time.sleep(5)
            keys(DOWN, 3, 0.7)
            keys(UP, 3, 0.5)
    return ms


def one_round():
    if not to_home():
        return "Home was not reached"
    keys(DOWN, 8, 0.5)
    keys(RIGHT, 6, 0.4)
    keys(UP, 9, 0.4)
    ms = catalog("tile_movies")
    if ms is None:
        return "Movies was not reached"
    to_home()
    if catalog("tile_series") is None:
        return "Series was not reached"
    to_home()
    ok, _ = open_tile("tile_live", "LiveActivity")
    if ok:
        time.sleep(8)
        keys(DOWN, 5, 0.8)
        time.sleep(4)
    to_home()
    ok, _ = open_tile("tile_search", "SearchActivity")
    if ok:
        time.sleep(2)
        adb("shell", "input", "text", "the")
        time.sleep(8)
        keys(67, 4, 0.3)
    to_home()
    # Away and back, as when someone presses the TV's home button.
    keys(TV_HOME, 1, 0)
    time.sleep(8)
    launch()
    if not wait_front(["HomeActivity"], 60):
        return "Home did not come back after the TV's home"
    time.sleep(15)
    mb, parts, pages = memory()
    rounds.append({"at_min": round((time.time() - began) / 60, 1), "memory_mb": mb, "parts": parts, "pages": pages, "movies_ms": ms, "storage_mb": storage()})
    r = rounds[-1]
    save_so_far()
    print("   round %d at %s min: memory %s MB (%s), pages %s, Movies %s ms, storage %s MB" % (
        len(rounds), r["at_min"], mb, ", ".join("%s %s" % kv for kv in parts.items()), pages, ms, r["storage_mb"]), flush=True)
    return None


def save_so_far():
    """Every round is kept as it ends (5 Dec: a run stopped after two hours had kept nothing)."""
    json.dump({"rounds": rounds, "notes": notes, "warnings": warns, "failures": fails, "running": True},
              open(os.path.join(OUT, "long.json"), "w", encoding="utf-8"), indent=1)


def answering():
    """The device still answers (5 Dec: the emulator froze and the run waited on it for good)."""
    for _ in range(3):
        if "ok" in adb("shell", "echo", "ok", timeout=20):
            return True
        time.sleep(10)
    return False


def median(rows, key):
    v = [r[key] for r in rows if r.get(key) is not None]
    return statistics.median(v) if v else None


def warn(text):
    warns.append(text)
    print("WARN " + text, flush=True)


def main():
    global began
    if PKG not in adb("shell", "pm", "list", "packages", PKG):
        print("FAIL Glint test is not installed on this device")
        return 1
    print("## Glint used for %d minutes" % MINUTES)
    adb("logcat", "-b", "crash", "-c")
    began = time.time()
    launch()
    wait_front(["HomeActivity"], 120)
    time.sleep(30)
    lost = 0
    while time.time() - began < MINUTES * 60:
        why = one_round()
        if not answering():
            fails.append("the device stopped answering after %d rounds (%d minutes)" % (len(rounds), (time.time() - began) / 60))
            break
        if crashed():
            fails.append("the app crashed: %s" % crashed()[0][:150])
            break
        lost = lost + 1 if why else 0
        if why:
            print("   a round lost its way: " + why, flush=True)
            notes.append(why)
        if lost >= 3:
            fails.append("three rounds in a row lost their way: " + why)
            break
        if why and g.front() is None:
            launch()
            time.sleep(10)
    return finish()


def finish():
    steady = rounds[WARM:]
    q = max(1, len(steady) // 4)
    first, last = steady[:q], steady[-q:]
    rows = []
    if len(steady) >= 4:
        for key, name, unit, limit in (("memory_mb", "Memory at rest on Home", "MB", 1.25), ("movies_ms", "Movies opens in", "ms", 1.5), ("storage_mb", "Kept on storage", "MB", None), ("pages", "Pages in memory", "", 1.5)):
            a, b = median(first, key), median(last, key)
            rows.append("| %s | %s %s | %s %s |" % (name, a, unit, b, unit))
            if a and b and limit and b > a * limit:
                warn("%s went from %s to %s %s" % (name, a, b, unit))
            if key == "storage_mb" and a and b and b - a > 100:
                warn("storage went from %s to %s MB" % (a, b))
    elif not fails:
        fails.append("only %d rounds were finished: nothing to compare" % len(rounds))
    top = max([r["memory_mb"] for r in rounds if r["memory_mb"]] or [0])
    if top > 400:
        warn("memory at rest reached %d MB" % top)
    for f in fails:
        print("FAIL " + f, flush=True)
    if not fails:
        print("PASS %d rounds in %d minutes without a crash" % (len(rounds), (time.time() - began) / 60))
    md = ["## Used for hours (pretend TV, made-up playlist)", "", "%d rounds in %d minutes, %d that lost their way." % (len(rounds), (time.time() - began) / 60, len(notes)), "",
          "| What | First quarter (after warm-up) | Last quarter |", "|---|---|---|"] + rows + ["", "Memory at rest, highest: %d MB" % top, ""]
    if fails:
        md += ["**Failed:**"] + ["- " + f for f in fails] + [""]
    if warns:
        md += ["Warnings (told, not red, until enough nights are known):"] + ["- " + w for w in warns] + [""]
    open(os.path.join(OUT, "long.md"), "w", encoding="utf-8").write("\n".join(md) + "\n")
    json.dump({"rounds": rounds, "notes": notes, "warnings": warns, "failures": fails}, open(os.path.join(OUT, "long.json"), "w", encoding="utf-8"), indent=1)
    print("\n".join(md))
    return 1 if fails else 0


began = 0.0
if __name__ == "__main__":
    sys.exit(main())
