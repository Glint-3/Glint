#!/usr/bin/env python3
"""Glint Live TV, Search and Settings with the remote keys, on any playlist.

    python scripts/uitest/glint_more_check.py live [serial]
    python scripts/uitest/glint_more_check.py search [serial]
    python scripts/uitest/glint_more_check.py settings [serial]

Short walks, written for GitHub's pretend TV (the fake server's "big" playlist) and safe on the
owner's TV and emulator: nothing is changed, nothing is played.

The walk, each line one PASS / FAIL:
  open     the page opens from Home's top bar (OK only with the highlight seen on its button)
  down     Down a few times: the highlight stays on something you can see, and it moves
  side     live: Right into the channels and Down; search: letters typed, results arrive
  back     Back, level by level, ends on Home (never out of the app)
  crash    the app did not crash during the walk

Rules kept by every key:
  - OK is pressed once only, on the top bar button, after its name is read from the screen.
    Never inside the pages (in Settings OK changes a setting, in Live TV it starts a channel).
  - A key is never pressed into another app or on the playlists page (glint_home_check.key).
GLINT_CHECK_SLOW=2 doubles every wait (the emulator draws slowly).
"""
import os
import re
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
KINDS = {
    "live": ("tile_live", "LiveActivity"),
    "search": ("tile_search", "SearchActivity"),
    "settings": ("settings_button", "SettingsActivity"),
}
KIND = next((a for a in sys.argv[1:] if a in KINDS), "live")
_args = [a for a in sys.argv[1:] if a not in KINDS]
sys.argv = sys.argv[:1] + _args  # glint_home_check reads the device from the first plain word
import glint_home_check as g  # noqa: E402  (adb, key, Screen, cold_start, front)

BUTTON, PAGE = KINDS[KIND]
BAR = ("tile_", "more_button", "settings_button", "playlist_chip")
OUT = os.environ.get("GLINT_OUT") or os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", ".uitest", "reports")
os.makedirs(OUT, exist_ok=True)
SLOW = g.SLOW
results = []


def report(ok, text):
    results.append(bool(ok))
    print(("PASS " if ok else "FAIL ") + text, flush=True)
    if not ok and os.environ.get("GLINT_OUT"):
        g.adb("shell", "screencap", "-p", "/sdcard/glint_walk.png")
        g.adb("pull", "/sdcard/glint_walk.png", os.path.join(OUT, "%s_fail_%d.png" % (KIND, len(results))))
    return ok


def note(text):
    print("   " + text, flush=True)


def box(n):
    m = re.match(r"\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]", (n.get("bounds") if n is not None else "") or "")
    return tuple(int(x) for x in m.groups()) if m else (0, 0, 0, 0)


def visible(s, n):
    if n is None:
        return False
    first = s.root.find(".//node")
    _, _, w, h = box(first)
    x1, y1, x2, y2 = box(n)
    cx, cy = (x1 + x2) / 2, (y1 + y2) / 2
    return x2 - x1 > 6 and y2 - y1 > 6 and 0 <= cx <= (w or 1920) and 0 <= cy <= (h or 1080)


def seen():
    """The screen, read until something visible has the highlight (two tries)."""
    s = None
    for _ in range(2):
        s = g.Screen()
        if s.read and visible(s, s.focused()):
            return s, None
        time.sleep(2.0 * SLOW)
    if not s.read:
        return s, "the screen could not be read"
    return s, "nothing visible has the highlight"


def on_button():
    """The highlight on this page's button of Home's top bar. True only when its name is read there."""
    for _ in range(14):
        s = g.Screen()
        f = s.focused()
        if f is not None and s.rid(f).startswith(BAR):
            break
        g.key(g.UP, 0.8)
    for code, n in ((g.RIGHT, 8), (g.LEFT, 12)):
        for _ in range(n):
            s = g.Screen()
            f = s.focused()
            if f is not None and s.rid(f) == BUTTON:
                return True
            g.key(code, 0.8)
    return False


def wait_front(name, seconds):
    end = time.time() + seconds * SLOW
    while time.time() < end:
        if g.front() == name:
            return True
        time.sleep(0.5)
    return False


def down(times):
    """Down [times] times. (every look held, how many different places the highlight was on)"""
    places, bad = set(), None
    for _ in range(times):
        g.key(g.DOWN, 1.0)
        if g.front() != PAGE:
            return "the page is not in front any more (%s)" % g.front(), len(places)
        s, problem = seen()
        if problem:
            bad = bad or problem
        else:
            places.add(s.focused().get("bounds"))
    return bad, len(places)


def crashed():
    return [l for l in g.adb("logcat", "-d", "-b", "crash").splitlines() if "Process: " + g.PKG in l]


def main():
    started = time.time()
    g.adb("logcat", "-b", "crash", "-c")
    g.cold_start()

    # open
    if not on_button():
        report(False, "open: the highlight did not reach the %s button of the top bar" % KIND)
        return finish(started)
    g.key(g.OK, 0.5)
    if not wait_front(PAGE, 40):
        s = g.Screen()
        if KIND == "settings" and any("PIN" in t for t in s.texts()):
            note("Settings is behind a PIN on this device: the walk stops here, nothing is typed")
            g.key(g.BACK, 1.5)
            report(True, "open: the PIN question came up (Settings is locked here)")
            return finish(started)
        report(False, "open: the page did not come in front (in front: %s)" % g.front())
        return finish(started)
    time.sleep((8 if KIND == "live" else 3) * SLOW)
    s, problem = seen()
    report(problem is None, "open: %s is in front with a highlight" % PAGE if problem is None else "open: " + problem)

    # down (Search types first: its letters go to the bar the page opens on)
    if KIND != "search":
        problem, places = down(4)
        if problem:
            report(False, "down: " + problem)
        else:
            report(places >= 2, "down: the highlight moved to %d places and stayed visible" % places)

    # side
    if KIND == "live":
        g.key(g.RIGHT, 1.5)
        problem, places = down(3)
        report(problem is None and g.front() == PAGE, "side: Right into the channels, then Down" if problem is None else "side: " + problem)
    elif KIND == "search":
        before = set(g.Screen().texts())
        g.adb("shell", "input", "text", "the")
        time.sleep(8 * SLOW)
        s = g.Screen()
        after = set(s.texts())
        typed = any(t.strip().lower() == "the" for t in after)
        new = after - before
        ok = g.front() == PAGE and typed and len(new) >= 2
        report(ok, "side: three letters typed and shown in the bar, the page changed (%d new lines of text)" % len(new) if ok
               else "side: after typing, the bar %s the letters and %d lines of text are new" % ("shows" if typed else "does not show", len(new)))
        problem, _ = down(2)
        report(problem is None, "side: Down into the results" if problem is None else "side: " + problem)

    # back
    for _ in range(6):
        if g.front() == "HomeActivity" or g.front() is None:
            break
        g.key(g.BACK, 2.0)
    report(g.front() == "HomeActivity", "back: Back ends on Home" if g.front() == "HomeActivity" else "back: ended on %s" % g.front())

    # crash
    lines = crashed()
    report(not lines, "crash: none during the walk" if not lines else "crash: the app crashed (%d lines in the crash log)" % len(lines))
    return finish(started)


def finish(started):
    g.adb("shell", "rm", "-f", "/sdcard/glint_check.xml", "/sdcard/glint_walk.png")
    passed = sum(results)
    print("| %s | %d passed | %d failed | %.1f min |" % (KIND, passed, len(results) - passed, (time.time() - started) / 60))
    return 0 if all(results) else 1


if __name__ == "__main__":
    sys.exit(main())
