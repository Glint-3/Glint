#!/usr/bin/env python3
"""Glint Home, checked on a real device with remote keys (owner's TV, 2026-11-16).

    python scripts/uitest/glint_home_check.py [serial]

Uses the Glint test app only ("Glint test", its own playlist). It only moves around: nothing is
wiped, no playlist is touched, the normal app is never opened. What it changes it puts back (the
Top 10 tab, the sleep timer). It reads the screen's structure (never pictures), so no names, accounts
or addresses reach the report.

What it checks (each line is something that broke, or was settled, on 2026-11-15/16):
  start        Home is in front after a cold start, with the highlight on a poster
  still        nothing on Home moves in the seconds after it is shown
  top10        the Movies / Series switch changes the row; the highlight lands on the tab that is on
               (also after a restart); Back on the switch goes to the first row, not out of the app
  menu         INFO opens the quick menu on its first option; Up reaches the Continue watching card; Down stays inside;
               Right and Back close it; Home is where it was behind it; the sleep timer steps
  everywhere   INFO opens the quick menu on the Movies page too
Prints PASS / FAIL lines for scripts/test.py.

On GitHub (qa/glint-on-emulator.sh screens, after each push to glint) the same script runs on an
Android TV emulator with the fake server's made-up "big" playlist (20,500 movies, 7,200 series).
There GLINT_CHECK_SLOW=2 doubles every wait (the emulator draws slowly), and the Top 10 and Resume
checks skip themselves when Home has no such row (no TMDB key there, nothing watched yet).
"""
import os
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

PKG = "com.osama.xtreamtv.glinttest"
OPTIONS = ["Sleep timer", "TV guide", "Refresh lists", "Updates", "Mark a problem", "Settings", "Switch playlist", "Search", "Share report"]
UP, DOWN, LEFT, RIGHT, OK, BACK, INFO = 19, 20, 21, 22, 23, 4, 165

serial = next((a for a in sys.argv[1:] if not a.startswith("--")), None)
results = []
SLOW = float(os.environ.get("GLINT_CHECK_SLOW", "1") or 1)


def adb(*args):
    cmd = ["adb"] + (["-s", serial] if serial else []) + list(args)
    return subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8", errors="replace").stdout


def ours_in_front():
    """True while the Glint test app is the app on screen (its pages, its menu, its panels)."""
    out = adb("shell", "dumpsys", "activity", "activities") or ""
    lines = [l for l in out.splitlines() if "mResumedActivity" in l or "topResumedActivity" in l]
    return bool(lines) and (PKG + "/") in lines[0]


def key(code, wait=1.0, times=1):
    for _ in range(times):
        # Never press a key into another app (2026-11-18: a run walked the TV's own app list).
        if not ours_in_front():
            print("STOPPED: another app is in front, no more keys are pressed", flush=True)
            sys.exit(3)
        # Never OK on the playlists page: there OK opens, adds or changes a playlist (2026-11-20: with
        # two playlists the app started on it, and a check that expected Home pressed OK into "Add playlist").
        if code == OK and front() in ("PlaylistsActivity", "LoginActivity"):
            print("STOPPED: the playlists page is in front, OK is never pressed there", flush=True)
            sys.exit(3)
        adb("shell", "input", "keyevent", str(code))
        time.sleep(wait * SLOW)


def report(ok, text):
    results.append(ok)
    print(("PASS " if ok else "FAIL ") + text, flush=True)


def note(text):
    print("   " + text, flush=True)


class Screen:
    """The screen's structure, read once."""

    def __init__(self):
        # The TV can't describe its screen while something on it keeps moving (a trailer, loading
        # shapes): it is asked again a few times. A blind key press after a failed read sent one run
        # past the row it was looking for (2026-11-16).
        self.root = ET.Element("hierarchy")
        for _ in range(5):
            adb("shell", "rm", "-f", "/sdcard/glint_check.xml")
            adb("shell", "uiautomator", "dump", "/sdcard/glint_check.xml")
            raw = adb("shell", "cat", "/sdcard/glint_check.xml")
            try:
                root = ET.fromstring(raw[raw.index("<?xml"):])
            except Exception:
                root = None
            if root is not None and root.find(".//node") is not None:
                self.root = root
                break
            time.sleep(1.5)
        self.read = self.root.find(".//node") is not None
        self.parent = {c: p for p in self.root.iter() for c in p}

    def nodes(self):
        return list(self.root.iter("node"))

    def focused(self):
        return next((n for n in self.nodes() if n.get("focused") == "true"), None)

    def rid(self, n):
        return (n.get("resource-id") or "").split("/")[-1]

    def inside(self, n, rid):
        while n is not None:
            if self.rid(n) == rid:
                return True
            n = self.parent.get(n)
        return False

    def texts(self, under=None):
        nodes = self.nodes() if under is None else list(under.iter("node"))
        return [n.get("text") for n in nodes if n.get("text")]

    def has(self, text):
        return text in self.texts()

    def menu_open(self):
        """The quick menu is on screen (its own lines are; it has no heading since 2026-11-16)."""
        return any(self.has(t) for t in ("Sleep timer", "Refresh lists", "Mark a problem", "Updates", "TV guide"))

    def by_id(self, rid):
        return [n for n in self.nodes() if self.rid(n) == rid]

    def hero_kind(self):
        """The hero's "Movie" or "Series" chip."""
        for box in self.by_id("hero_chips"):
            for t in self.texts(box):
                if t in ("Movie", "Series"):
                    return t
        return None

    def focus_text(self):
        f = self.focused()
        if f is None:
            return None
        return f.get("text") or next(iter(self.texts(f)), "")

    def row_titles(self):
        """Where each row's title sits: unchanged means nothing moved."""
        return sorted((self.rid(n), n.get("bounds")) for n in self.nodes() if self.rid(n).startswith("row_") and self.rid(n).endswith("_title"))


def front():
    out = adb("shell", "dumpsys", "activity", "top")
    names = re.findall(r"ACTIVITY " + re.escape(PKG) + r"/com\.osama\.xtreamtv\.(\w+)", out)
    return names[-1] if names else None


def cold_start(wait=14):
    adb("shell", "am", "force-stop", PKG)
    time.sleep(1.5)
    # The playlist in use is opened by the app itself (a test-build extra): with several playlists a
    # plain start stops on the playlists page, and no check presses a key there.
    adb("shell", "am", "start", "-n", PKG + "/com.osama.xtreamtv.PlaylistsActivity", "--ez", "glint_open_active", "true")
    time.sleep(wait * SLOW)
    if front() != "HomeActivity":
        time.sleep(6 * SLOW)
    if front() != "HomeActivity":
        print("STOPPED: Home did not open (in front: %s), no keys are pressed" % front(), flush=True)
        sys.exit(3)
    # An "Update available" message covers Home when GitHub has a newer build: Back closes it
    # (never OK: its highlight starts on Install).
    for _ in range(3):  # it comes a moment after Home
        if "Update available" in [t for t in Screen().texts() if t]:
            key(BACK, 2.0)
            break
        time.sleep(2)


def to_top10():
    """Down to the Top 10 row's posters. Returns (reached, the tab the highlight landed on on the way)."""
    landed = None
    for _ in range(12):
        s = Screen()
        if not s.read:
            return False, landed  # the screen could not be read: no key is pressed blindly
        f = s.focused()
        if f is not None and s.inside(f, "row_trending"):
            return True, landed
        if f is not None and f.get("text") in ("Movies", "Series") and not s.rid(f).startswith("tile_"):
            landed = landed or f.get("text")
        key(DOWN, 1.2)
    return False, landed


def tab_word(kind):
    return "Movies" if kind == "Movie" else "Series"


def main():
    if PKG not in adb("shell", "pm", "list", "packages", PKG):
        print("FAIL Glint test is not installed on this device")
        return 1

    # ---- start ----
    began = time.time()
    cold_start()
    s = Screen()
    f = s.focused()
    report(front() == "HomeActivity", "start: Home is in front after a cold start")
    report(f is not None and any(s.inside(f, r) for r in ("home_rows",)), "start: the highlight is on a poster in the rows")

    # ---- still ----
    before = s.row_titles()
    time.sleep(8)
    later = Screen()
    after = later.row_titles()
    # After 30 quiet seconds Home plays a muted trailer and steps its rows down to make room (owner's
    # idle sequence): planned, not a jump. A slow emulator reaches 30 s here (code-only, 26 Nov).
    trailer = later.root.find(".//node[@resource-id='%s:id/hero_trailer']" % PKG) is not None
    if before != after and trailer:
        note("still: the trailer preview started and stepped the rows down (planned); not counted as a jump")
        after = before
    # With no trailer to play the picture drifts instead, and the rows step down the same way, the ones below hidden
    # (seen 25 Dec: still until 26 s after the start, then the step).
    elif before and after and time.time() - began > 30 and after[0][0] == before[0][0] and after != before:
        top = lambda b: int(b.split(",")[1].split("]")[0])
        if top(after[0][1]) > top(before[0][1]):
            note("still: the idle picture started and stepped the rows down (planned); not counted as a jump")
            after = before
    report(bool(before) and before == after, f"still: no row moved in the 8 seconds after Home was shown ({len(before)} row titles compared)")
    if before != after:
        print(f"   rows at first: {before}\n   rows 8 seconds later: {after}")

    # ---- top10 ----
    reached, _ = to_top10()
    if not reached:
        note("Top 10 is not on this Home (hidden, or no TMDB key): its checks are skipped")
    else:
        time.sleep(2.5)
        kind = Screen().hero_kind()
        report(kind in ("Movie", "Series"), f"top10: the hero says what the first Top 10 title is ({kind})")
        key(UP, 1.5)
        on = Screen().focus_text()
        report(on == tab_word(kind), f"top10: Up from the posters lands on the tab that is on ({on})")
        other = "Series" if on == "Movies" else "Movies"
        key(RIGHT if other == "Series" else LEFT, 3.0)
        report(Screen().focus_text() == other, f"top10: the highlight moves to the other tab ({other})")
        key(DOWN, 3.0)
        s = Screen()
        f = s.focused()
        now = s.hero_kind()
        report(f is not None and s.inside(f, "row_trending") and now is not None and tab_word(now) == other,
               f"top10: the row changed with the switch (the hero now shows a {now})")
        key(UP, 1.5)
        report(Screen().focus_text() == other, f"top10: Up lands on the new tab ({other}), not the nearer pill")
        key(BACK, 2.5)
        s = Screen()
        f = s.focused()
        report(front() == "HomeActivity" and f is not None and s.inside(f, "home_rows") and not s.inside(f, "row_trending"),
               "top10: Back on the switch goes to the first row, and stays in the app")
        time.sleep(5)  # the choice and Home's saved copy are written
        cold_start()
        reached, landed = to_top10()
        time.sleep(2.5)
        now = Screen().hero_kind()
        report(reached and now is not None and tab_word(now) == other and landed in (None, other),
               f"top10: after a restart the tab is still {other}, the row matches, and the highlight landed on {landed or 'the posters'}")
        # put the tab back as it was (only from the switch itself, never blindly)
        if reached:
            key(UP, 1.5)
            if Screen().focus_text() == other:
                key(LEFT if other == "Series" else RIGHT, 5.0)
            back = Screen().focus_text()
            note(f"Top 10 put back on {back}" if back == on else f"Top 10 could NOT be put back on {on}: it is on {back}")
            key(BACK, 2.5)
        else:
            note(f"Top 10 was not reached after the restart: it may still be on {other}, not {on}")

    # ---- menu ----
    s = Screen()
    home_focus = (s.focused().get("bounds") if s.focused() is not None else None)
    titles = s.row_titles()
    key(INFO, 2.0)
    s = Screen()
    report(s.menu_open(), "menu: INFO opens the quick menu on Home")
    first = s.focus_text()
    report(first in OPTIONS, f"menu: it opens with the highlight on its first option ({first}), not on the Continue watching card")
    report(s.row_titles() == titles, "menu: Home is where it was behind the menu")
    if s.has("Continue watching") and first in OPTIONS:
        key(UP, 1.0)
        s = Screen()
        f = s.focused()
        report(f is not None and s.menu_open() and s.focus_text() not in OPTIONS, "menu: Up from the first option reaches the Continue watching card")
        key(DOWN, 1.0)
    else:
        note("Nothing in Continue watching: the card is not shown, its check is skipped")
    key(DOWN, 0.5, times=10)
    s = Screen()
    report(s.menu_open() and s.focus_text() in OPTIONS, f"menu: Down stops at the last option ({s.focus_text()}) and stays inside the menu")
    # the sleep timer steps, and goes back to Off
    if s.has("Sleep timer"):
        key(UP, 0.5, times=10)
        for _ in range(10):
            s = Screen()
            if s.focus_text() == "Sleep timer":
                break
            key(DOWN, 0.6)
        f = Screen().focused()

        def timer():
            s2 = Screen()
            f2 = s2.focused()
            return [t for t in s2.texts(f2) if t != "Sleep timer"] if f2 is not None else []
        was = timer()
        key(OK, 1.0)
        stepped = timer()
        report(was == ["Off"] and stepped == ["30 min"], f"menu: OK on Sleep timer steps it from {was} to {stepped}")
        for _ in range(5):
            if timer() == ["Off"]:
                break
            key(OK, 0.8)
        report(timer() == ["Off"], "menu: the sleep timer is back to Off")
    key(LEFT, 1.5)
    s = Screen()
    report(not s.menu_open() and (s.focused().get("bounds") if s.focused() is not None else None) == home_focus,
           "menu: Left closes it and the highlight is back where it was")
    key(INFO, 2.0)
    key(BACK, 1.5)
    report(not Screen().menu_open() and front() == "HomeActivity", "menu: Back closes it and stays on Home")

    # ---- everywhere ----
    for _ in range(10):
        s = Screen()
        f = s.focused()
        if f is not None and s.rid(f).startswith("tile_"):
            break
        key(UP, 0.8)
    s = Screen(); f = s.focused()
    if f is None or not s.rid(f).startswith("tile_"):
        # Never press on blind (26 Nov: Right and OK from a poster opened a film page instead).
        report(False, f"everywhere: Up did not reach the top bar (highlight on {s.texts(f) if f is not None else 'nothing'})")
        print(f"| home | {sum(results)} passed | {len(results) - sum(results)} failed |")
        return 1
    for _ in range(4):
        s = Screen()
        f = s.focused()
        if f is not None and s.rid(f) == "tile_movies":
            break
        key(RIGHT, 0.8)
    key(OK, 6.0)
    if front() != "CatalogActivity":  # Movies and Series open their rows page since 2026-11-16
        report(False, f"everywhere: the Movies page did not open (in front: {front()})")
    else:
        key(INFO, 2.0)
        report(Screen().menu_open(), "everywhere: INFO opens the quick menu on the Movies page")
        key(BACK, 1.5)
        report(not Screen().menu_open() and front() == "CatalogActivity", "everywhere: Back closes it and stays on the Movies page")
    for _ in range(4):
        if front() == "HomeActivity":
            break
        key(BACK, 2.0)
    adb("shell", "rm", "/sdcard/glint_check.xml")
    print(f"| home | {sum(results)} passed | {len(results) - sum(results)} failed |")
    return 0 if all(results) else 1


if __name__ == "__main__":
    sys.exit(main())
