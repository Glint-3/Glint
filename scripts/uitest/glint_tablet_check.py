#!/usr/bin/env python3
"""Glint on a tablet, checked with a finger (taps and swipes) on a pretend tablet (14 Dec 2026).

    python scripts/uitest/glint_tablet_check.py [serial]

Uses the Glint test app only, with the made-up playlist. It only moves around: nothing is wiped and
no playlist is touched. It reads the screen's structure (never pictures), so no names reach the report.

What it checks:
  kind      the app took this device for a tablet (Android's status bar is hidden: full screen)
  home      after a finger scroll, Home comes to rest with a row's title at the top of the rows
  live      on Live TV the first tap chooses a channel and stays on the page, the second plays it
  player    in the player a tap shows the controls
  words     Settings speaks of "this tablet", never of "this TV"
  as-tv     asked to be a TV (the test builds' switch), the same device keeps the status bar, says
            "this TV", and one tap on a channel plays it: a TV gets none of what a tablet gets
Prints PASS / FAIL lines for scripts/test.py and qa/glint-on-emulator.sh.
"""
import os
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

PKG = "com.osama.xtreamtv.glinttest"
serial = next((a for a in sys.argv[1:] if not a.startswith("--")), None)
SLOW = float(os.environ.get("GLINT_CHECK_SLOW", "1") or 1)
results = []


def adb(*args):
    cmd = ["adb"] + (["-s", serial] if serial else []) + list(args)
    return subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8", errors="replace").stdout


def wait(seconds):
    time.sleep(seconds * SLOW)


def page():
    out = adb("shell", "dumpsys", "activity", "activities") or ""
    for line in out.splitlines():
        if "ResumedActivity" in line:
            m = re.search(r"/([A-Za-z.]*Activity)", line)
            if m:
                return m.group(1).split(".")[-1]
    return ""


def nodes():
    """Every node on screen: (resource id without the package, text, left, top, right, bottom, clickable)."""
    for _ in range(3):
        adb("shell", "uiautomator", "dump", "/sdcard/tab.xml")
        xml = adb("shell", "cat", "/sdcard/tab.xml")
        try:
            root = ET.fromstring(xml)
        except ET.ParseError:
            time.sleep(1)
            continue
        out = []
        for n in root.iter("node"):
            m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.get("bounds", ""))
            if not m:
                continue
            l, t, r, b = map(int, m.groups())
            out.append((n.get("resource-id", "").split("/")[-1], n.get("text", ""), l, t, r, b, n.get("clickable") == "true"))
        return out
    return []


def find(ns, rid=None, text=None):
    for n in ns:
        if rid is not None and n[0] != rid:
            continue
        if text is not None and text.lower() not in n[1].lower():
            continue
        return n
    return None


def tap(n):
    adb("shell", "input", "tap", str((n[2] + n[4]) // 2), str((n[3] + n[5]) // 2))


def status_bar_shown():
    out = adb("shell", "dumpsys", "window") or ""
    # Android lists the bar once per window, in no fixed order: it is hidden when the window in front
    # (the app's) says so. The first line alone was another window's on a freshly started device (15 Dec).
    found = re.findall(r"(?:ITYPE_STATUS_BAR|statusBars)[^\n]*visible=(true|false)", out)
    return None if not found else "false" not in found


def result(ok, name, detail=""):
    results.append(ok)
    print(("PASS " if ok else "FAIL ") + name + (": " + detail if detail else ""), flush=True)


def start(kind):
    """Starts the app fresh as [kind] ("" for what the device is) and waits for Home."""
    adb("shell", "setprop", "debug.glint.device", kind or "none")
    # A device that has never been full screen shows Android's own "Viewing full screen" note over the app, and it
    # takes every tap until it is answered (GitHub's fresh tablet, 16 Dec: Settings and Live TV "did not open").
    adb("shell", "settings", "put", "secure", "immersive_mode_confirmations", "confirmed")
    adb("shell", "am", "force-stop", PKG)
    # The checks' own start, as on the TV: a plain one shows "What's new" over Home once after a version change, and
    # it takes every tap (GitHub, 17 Dec: Home, Settings and Live TV "did not open" on 3.1.2's first night).
    adb("shell", "am", "start", "-n", PKG + "/com.osama.xtreamtv.PlaylistsActivity", "--ez", "glint_open_active", "true")
    for _ in range(40):
        wait(2)
        if page() == "HomeActivity" and find(nodes(), rid="tile_live"):
            wait(4)
            return True
    return False


def home():
    for _ in range(6):
        if page() == "HomeActivity":
            return True
        adb("shell", "input", "keyevent", "4")
        wait(2)
    return page() == "HomeActivity"


def open_tab(rid, want):
    ns = nodes()
    n = find(ns, rid=rid)
    if not n:
        return False
    tap(n)
    for _ in range(10):
        wait(1.5)
        if page() == want:
            wait(3)
            return True
    return False


def first_channel():
    """A channel row on the Live TV page: the first clickable line of the list in the middle of the screen."""
    ns = nodes()
    title = find(ns, rid="live_list_title")
    if not title:
        return None
    rows = [n for n in ns if n[6] and n[3] > title[5] and n[2] >= title[2] - 40 and (n[4] - n[2]) > 300]
    rows.sort(key=lambda n: n[3])
    # The second line: the first is the one the page opened on (already chosen).
    return rows[1] if len(rows) > 1 else (rows[0] if rows else None)


def check_tablet():
    if not start(""):
        result(False, "kind", "Home did not open")
        return
    shown = status_bar_shown()
    result(shown is False, "kind", "Android's status bar is " + {True: "shown: not taken for a tablet", False: "hidden (full screen)", None: "not reported"}[shown])

    # Home rests on a whole row after a finger scroll.
    ns = nodes()
    scroll = find(ns, rid="home_scroll")
    if scroll is None:
        result(False, "home", "the rows were not found")
    else:
        x = (scroll[2] + scroll[4]) // 2
        h = scroll[5] - scroll[3]
        adb("shell", "input", "swipe", str(x), str(scroll[3] + int(h * 0.8)), str(x), str(scroll[3] + int(h * 0.45)), "400")
        wait(3)
        ns = nodes()
        scroll = find(ns, rid="home_scroll") or scroll
        titles = [n for n in ns if n[0].startswith("row_") and n[0].endswith("_title")] or [n for n in ns if n[1] and not n[6] and n[2] < scroll[2] + 400 and scroll[3] - 10 <= n[3] <= scroll[5]]
        near = min((abs(n[3] - scroll[3]) for n in titles), default=None)
        limit = int(h * 0.12)
        result(near is not None and near <= limit, "home", "no row title found" if near is None else f"the nearest row title rests {near} px from the top of the rows (limit {limit})")
        adb("shell", "input", "swipe", str(x), str(scroll[3] + int(h * 0.3)), str(x), str(scroll[3] + int(h * 0.9)), "300")
        wait(2)

    # Words.
    home()
    n = find(nodes(), rid="settings_button")
    if n:
        tap(n)
        wait(4)
    texts = " | ".join(x[1] for x in nodes())
    result("this tablet" in texts and "this TV" not in texts, "words", "Settings says " + ("this tablet" if "this tablet" in texts else "this TV" if "this TV" in texts else "neither (page " + page() + ", on screen: " + texts[:160] + ")"))
    home()

    # Live TV: the first tap chooses, the second plays.
    if not open_tab("tile_live", "LiveActivity"):
        result(False, "live", "the Live TV page did not open (page " + page() + ", on screen: " + " | ".join(x[1] for x in nodes() if x[1])[:160] + ")")
        return
    row = first_channel()
    if row is None:
        result(False, "live", "no channel line found")
        return
    tap(row)
    wait(3)
    stayed = page() == "LiveActivity"
    tap(row)
    played = False
    for _ in range(8):
        wait(1.5)
        if page() == "PlayerActivity":
            played = True
            break
    result(stayed and played, "live", f"first tap {'stayed on the page' if stayed else 'left the page'}, second tap {'played' if played else 'did not play'}")

    # The player: a tap shows something to press (the live bar's buttons).
    if played:
        wait(4)
        size = re.search(r"(\d+)x(\d+)", adb("shell", "wm", "size") or "")
        w, hh = (int(size.group(1)), int(size.group(2))) if size else (1920, 1200)
        w, hh = max(w, hh), min(w, hh)
        def pressable():
            # A playing video can make one reading come back empty: read again before believing "nothing".
            for _ in range(3):
                ns = nodes()
                if ns:
                    return len([n for n in ns if n[6]])
                wait(1)
            return 0
        before = pressable()
        adb("shell", "input", "tap", str(w // 2), str(hh // 3))
        wait(1)
        after = pressable()
        result(after > before, "player", f"buttons on screen before the tap {before}, after {after}")
    home()


def check_as_tv():
    if not start("tv"):
        result(False, "as-tv", "Home did not open")
        return
    shown = status_bar_shown()
    n = find(nodes(), rid="settings_button")
    if n:
        tap(n)
        wait(4)
    texts = " | ".join(x[1] for x in nodes())
    says_tv = "this TV" in texts and "this tablet" not in texts
    home()
    one_tap = False
    if open_tab("tile_live", "LiveActivity"):
        row = first_channel()
        if row:
            tap(row)
            for _ in range(8):
                wait(1.5)
                if page() == "PlayerActivity":
                    one_tap = True
                    break
    result(shown is not False and says_tv and one_tap, "as-tv",
           f"status bar {'kept' if shown is not False else 'hidden'}, Settings says {'this TV' if says_tv else 'not this TV'}, one tap on a channel {'plays' if one_tap else 'does not play'}")


def ask_leaks():
    """The leak finder's list (DebugChecks), asked while Glint still runs: this check closes Glint at its end, and a
    closed app never answers (night tests: "the leak finder did not finish", every tablet run until 22 Dec).
    Told, not judged, as on the TVs: qa/glint-on-emulator.sh collects the "GlintLeak" lines."""
    def lines():
        return [l for l in adb("logcat", "-d", "-s", "GlintLeak:I").splitlines() if "GlintLeak" in l]
    before = len(lines())
    adb("shell", "am", "broadcast", "-a", "glint.test.LEAKS", "-p", PKG)
    for _ in range(20):
        time.sleep(2)
        new = lines()[before:]
        if any("done:" in l for l in new):
            print("   closed pages still in memory: " + "; ".join(l.split(": ", 1)[-1] for l in new if "asked" not in l))
            return
    print("   the leak finder did not answer")


def main():
    try:
        check_tablet()
        ask_leaks()
        check_as_tv()
        ask_leaks()
    finally:
        # The device is itself again, whatever happened.
        adb("shell", "setprop", "debug.glint.device", "none")
        adb("shell", "am", "force-stop", PKG)
    print(f"\n{sum(results)} passed, {len(results) - sum(results)} failed")
    sys.exit(0 if all(results) else 1)


if __name__ == "__main__":
    main()
