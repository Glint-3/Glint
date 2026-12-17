#!/usr/bin/env python3
"""The screen's thread only draws: no storage is read or written on it (plan rule, 17 Dec).

    python scripts/uitest/glint_reads_check.py [serial]

Uses the Glint test app only. It switches on the app's own detector (ScreenReads: test builds, the
system property debug.glint.screenreads), starts the app, walks Home, Movies with a title page, Series
with a series page and the quick menu, then asks the app for its list: every place where the screen's
thread touched storage, named by the app's own class and line. Nothing private is in that list.

One PASS / FAIL line per place:
  PASS  a place on the short list below (the start page before Home, once per start; debug-only code)
  FAIL  any other place: it can stop the screen on a TV with slow storage

The detector is switched off again at the end. It only moves around: nothing is wiped, no playlist is
touched, OK is pressed only on a page's tab and on a poster.
"""
import os
import re
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import glint_home_check as g  # noqa: E402  (adb, keys, Screen, cold_start, front)

g.serial = next((a for a in sys.argv[1:] if not a.startswith("--")), None)
SLOW = g.SLOW
# Places that may stay: each with why. A place is allowed when one of these words is in its line.
ALLOWED = [
    ("PlaylistsActivity.", "the start page, before Home is shown: once per start"),
    ("XtreamApp.onCreate", "the app's own start, before any page: once per start"),
    ("RatingBadges.sample", "debug builds only (sample scores for pictures), never in the released app"),
]
fails = 0


def line(ok, text):
    global fails
    if not ok:
        fails += 1
    print(("PASS " if ok else "FAIL ") + text, flush=True)


def note(text):
    print("   " + text, flush=True)


def focused_id():
    s = g.Screen()
    f = s.focused()
    return s, f, (s.rid(f) if f is not None else "")


def open_tab(tile):
    """From Home: onto the page's tab, OK only when the highlight is on it."""
    for _ in range(8):
        s, f, rid = focused_id()
        if rid.startswith("tile_"):
            break
        g.key(g.UP, 0.8)
    for _ in range(5):
        s, f, rid = focused_id()
        if rid == tile:
            break
        # The tabs in their order: Movies is right of Home, Series right of Movies.
        g.key(g.RIGHT, 0.8)
    s, f, rid = focused_id()
    if rid != tile:
        note("the highlight did not reach %s (on: %s): this page is not walked" % (tile, rid or "nothing"))
        return False
    g.key(g.OK, 1.5)
    return True


def back_to_home():
    for _ in range(6):
        if g.front() == "HomeActivity":
            return True
        g.key(g.BACK, 2.0)
    return g.front() == "HomeActivity"


def page_with_a_title(tile, deeper):
    """A page from its tab, along and down its rows, one title opened and left, back to Home."""
    if not open_tab(tile):
        return
    time.sleep(18 * SLOW)
    g.key(g.RIGHT, 0.8, times=3)
    g.key(g.DOWN, 1.2, times=2)
    s = g.Screen()
    f = s.focused()
    # OK only on something in the page's rows (a poster or a card), never on a top-bar button.
    if f is not None and s.inside(f, "home_rows"):
        g.key(g.OK, 9 * SLOW)
        g.key(g.DOWN, 1.2, times=deeper)
        g.key(g.RIGHT, 0.8, times=2)
        time.sleep(3)
    else:
        note("no poster under the highlight on %s: no title opened" % tile)
    back_to_home()


def main():
    g.adb("shell", "setprop", "debug.glint.screenreads", "1")
    try:
        g.adb("logcat", "-c")
        g.cold_start(13)
        time.sleep(12 * SLOW)
        # Home: down its rows, along one, back up.
        g.key(g.DOWN, 1.2, times=3)
        g.key(g.RIGHT, 0.8, times=4)
        g.key(g.LEFT, 0.8, times=2)
        g.key(g.UP, 1.2, times=3)
        page_with_a_title("tile_movies", deeper=2)
        page_with_a_title("tile_series", deeper=3)
        # The quick menu, opened and closed (Right closes it; nothing in it is pressed).
        if g.front() == "HomeActivity":
            g.key(g.INFO, 2.0)
            g.key(g.RIGHT, 1.5)
        time.sleep(4)
        g.adb("shell", "am", "broadcast", "-a", "com.osama.xtreamtv.debug.SCREEN_READS", "-p", g.PKG)
        time.sleep(2)
        out = g.adb("logcat", "-d", "-s", "GlintScreenReads") or ""
    finally:
        g.adb("shell", "setprop", "debug.glint.screenreads", "0")
    if "GlintScreenReads: on:" not in out:
        line(False, "the detector did not start (needs a Glint test build on Android 9 or later)")
        return 1
    rows = out.splitlines()
    last = max((i for i, r in enumerate(rows) if "GlintScreenReads: list:" in r), default=-1)
    if last < 0:
        line(False, "the app did not answer with its list")
        return 1
    places = []
    for r in rows[last + 1:]:
        m = re.search(r"GlintScreenReads: (\d+)x  (.+)$", r)
        if m:
            places.append((int(m.group(1)), m.group(2).strip()))
    for count, place in places:
        why = next((w for word, w in ALLOWED if word in place), None)
        line(why is not None, "%s  (%d)%s" % (place, count, "  [allowed: " + why + "]" if why else ""))
    line(True, "walked Home, Movies, Series, two title pages and the quick menu: %d places in all, %d not allowed" % (len(places), fails))
    return 1 if fails else 0


if __name__ == "__main__":
    sys.exit(main())
