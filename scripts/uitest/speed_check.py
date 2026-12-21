#!/usr/bin/env python3
"""Speed check for Glint (Home): how long Home takes to be shown whole after a cold start, and how
long the hero takes to show the next title. Warns when either is slower than the targets tuned on the
owner's TV (2026-11-14). Uses the Glint test app only ("Glint test", its own playlist); it never
touches the normal app, and never runs device tests.

    python scripts/uitest/speed_check.py [serial] [--starts N]

Reads the app's "GlintSpeed" lines (no titles, addresses or names in them):
    home <ms> <why>       Home shown whole, ms after Home started
    hero <ms> <kind>      the hero's words and picture fully in, ms after it began moving
                          (only those after Home was shown count as moves)
    handoff glide <ms> ms, <n> frames, worst gap <ms> ms    the start screen's word gliding to the mark
    handoff lift <ms> ms, <n> frames                        the dark lifting off Home
    draw <ms> ms <fps> fps hidden=...                       Home drawn whole, 60 times (asked for here)
Smoothness is in frames a second: 60 is the most a TV shows; under 45 a movement looks like steps
(owner, 2026-11-15: the gliding word "like pictures" at 16 a second).
Prints PASS / FAIL lines for scripts/test.py.
"""
import re
import statistics
import subprocess
import sys
import time

PKG = "com.osama.xtreamtv.glinttest"
HOME_TARGET_MS = 5000   # Home whole after it starts (measured 2.5-4 s on the owner's TV)
HERO_TARGET_MS = 900    # hero fully changed after the move (measured about 0.75 s)
SMOOTH_TARGET_FPS = 45  # the hand-off's glide and lift (measured about 60 on the owner's TV)
DRAW_TARGET_MS = 18.5   # Home drawn whole, a frame (measured 16.7 = 60 a second)


def adb(serial, *args, text=True):
    cmd = ["adb"] + (["-s", serial] if serial else []) + list(args)
    return subprocess.run(cmd, capture_output=True, text=text, encoding="utf-8" if text else None, errors="replace")


def speed_lines(serial):
    out = adb(serial, "logcat", "-d", "-s", "GlintSpeed:I").stdout
    return [l.split("GlintSpeed:", 1)[1].strip() for l in out.splitlines() if "GlintSpeed:" in l]


def main():
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    serial = args[0] if args else None
    starts = 3
    if "--starts" in sys.argv:
        starts = int(sys.argv[sys.argv.index("--starts") + 1])
    if PKG not in adb(serial, "shell", "pm", "list", "packages", PKG).stdout:
        print("FAIL Glint test is not installed on this device")
        return 1

    homes, heroes, glides, lifts, draws = [], [], [], [], []
    for n in range(starts):
        adb(serial, "shell", "input", "keyevent", "3")
        time.sleep(2)
        adb(serial, "shell", "am", "force-stop", PKG)
        adb(serial, "logcat", "-c")
        # With several playlists a plain start stops on the playlists page: the playlist in use is
        # opened by the app itself (a test-build extra), as a TV with one playlist starts.
        adb(serial, "shell", "am", "start", "-n", PKG + "/com.osama.xtreamtv.PlaylistsActivity", "--ez", "glint_open_active", "true")
        time.sleep(14)
        # Keys only on Glint Home: never on the playlists page or another app.
        top = adb(serial, "shell", "dumpsys", "window").stdout or ""
        focus = " ".join(l for l in top.splitlines() if "mCurrentFocus" in l)   # (one line per screen: the emulator can list an empty one first)
        if PKG + "/com.osama.xtreamtv.HomeActivity" not in focus:
            print("STOPPED: Glint Home is not in front after the start, no key is pressed")
            return 1
        # The hero: rest on each of the next titles along a row. One row down first: the first row
        # can be Continue watching with one or two cards (2026-11-16: then only one move was a real
        # one, and the hero's first showing behind the start screen was counted as a move).
        # Down only when the first row is Continue watching (its title shows in the hero's reason);
        # otherwise Down can land on the Top 10 switch, where Right moves no hero (20 Nov).
        ui = adb(serial, "exec-out", "uiautomator", "dump", "/dev/tty").stdout or ""
        if "Continue watching" in ui:
            adb(serial, "shell", "input", "keyevent", "20")
            time.sleep(2.5)
        for _ in range(4):
            adb(serial, "shell", "input", "keyevent", "22")
            time.sleep(1.5)
        shown = False
        for line in speed_lines(serial):
            m = re.match(r"home (\d+) (.*)", line)
            if m:
                homes.append(int(m.group(1)))
                print(f"   start {n + 1}: Home whole after {m.group(1)} ms ({m.group(2)})")
            if m:
                shown = True
            m = re.match(r"hero (\d+) (\S+)", line)
            # Only the changes after Home was shown: the first title comes in behind the start screen.
            if m and shown:
                heroes.append(int(m.group(1)))
            m = re.match(r"handoff glide (\d+) ms, (\d+) frames", line)
            if m:
                glides.append(int(m.group(2)) * 1000 / max(1, int(m.group(1))))
            m = re.match(r"handoff lift (\d+) ms, (\d+) frames", line)
            if m:
                lifts.append(int(m.group(2)) * 1000 / max(1, int(m.group(1))))
    # The hero on every kind of move (owner, 20 Nov): Right and Left along a row, Down and Up
    # between rows. One key at a time, the time of the hero change it caused (none when the
    # highlight landed on something that is not a title, such as the Top 10 switch).
    by_move = {}
    focus = adb(serial, "shell", "dumpsys", "window").stdout or ""
    if PKG + "/com.osama.xtreamtv.HomeActivity" in " ".join(l for l in focus.splitlines() if "mCurrentFocus" in l):
        for name, code, times in (("Right", "22", 4), ("Left", "21", 4), ("Down", "20", 5), ("Up", "19", 5)):
            for _ in range(times):
                adb(serial, "logcat", "-c")
                adb(serial, "shell", "input", "keyevent", code)
                time.sleep(2.5)
                for line in speed_lines(serial):
                    m = re.match(r"hero (\d+) (\S+)", line)
                    if m:
                        by_move.setdefault(name, []).append(int(m.group(1)))
                        break
    else:
        print("   the hero on every move: skipped, Glint Home is not in front")

    # Home drawn whole (a full-screen fade or movement costs this on every frame). Right after a
    # key, so no trailer preview is loading behind it.
    adb(serial, "logcat", "-c")
    adb(serial, "shell", "input", "keyevent", "21")
    time.sleep(3)
    for _ in range(3):
        adb(serial, "shell", "am", "broadcast", "-a", PKG + ".DRAW")
        time.sleep(3)
    for line in speed_lines(serial):
        m = re.match(r"draw ([\d.]+) ms", line)
        if m:
            draws.append(float(m.group(1)))

    ok = True
    if homes:
        med = statistics.median(homes)
        line = f"Home shown whole: median {med:.0f} ms over {len(homes)} starts (target {HOME_TARGET_MS} ms)"
        print(("PASS " if med <= HOME_TARGET_MS else "FAIL ") + line)
        ok &= med <= HOME_TARGET_MS
    else:
        print("FAIL no Home timing seen (is the start screen on? is a playlist added?)")
        ok = False
    if heroes:
        med = statistics.median(heroes)
        line = f"Hero change: median {med:.0f} ms over {len(heroes)} moves (target {HERO_TARGET_MS} ms)"
        print(("PASS " if med <= HERO_TARGET_MS else "FAIL ") + line)
        ok &= med <= HERO_TARGET_MS
    else:
        print("FAIL no hero timing seen")
        ok = False
    for name in ("Right", "Left", "Down", "Up"):
        values = by_move.get(name, [])
        if values:
            med = statistics.median(values)
            line = f"Hero after {name}: median {med:.0f} ms, slowest {max(values)} ms, over {len(values)} changes (target {HERO_TARGET_MS} ms)"
            print(("PASS " if med <= HERO_TARGET_MS else "FAIL ") + line)
            ok &= med <= HERO_TARGET_MS
        else:
            print(f"WARN Hero after {name}: no change seen")
    for name, values in (("Hand-off glide", glides), ("Hand-off lift", lifts)):
        if values:
            med = statistics.median(values)
            line = f"{name}: median {med:.0f} frames a second over {len(values)} starts (target {SMOOTH_TARGET_FPS} or more)"
            print(("PASS " if med >= SMOOTH_TARGET_FPS else "FAIL ") + line)
            ok &= med >= SMOOTH_TARGET_FPS
        else:
            print(f"FAIL no timing seen for: {name}")
            ok = False
    if draws:
        med = statistics.median(draws)
        line = f"Home drawn whole: median {med:.1f} ms a frame over {len(draws)} runs (target {DRAW_TARGET_MS} ms)"
        print(("PASS " if med <= DRAW_TARGET_MS else "FAIL ") + line)
        ok &= med <= DRAW_TARGET_MS
    else:
        print("FAIL no draw timing seen")
        ok = False
    print(f"| speed | Home {statistics.median(homes) if homes else '-'} ms | hero {statistics.median(heroes) if heroes else '-'} ms |")
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
