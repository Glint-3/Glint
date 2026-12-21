#!/usr/bin/env python3
"""All the tests on this computer. Glint (3.0): "home" and "movies" run on the TV (with the speed
check, at a step's close) or, with --emulator, on the emulator here (screen checks during a step).
The 2.x levels below are retired on the glint branch. Pick the one that matches the change:

  python scripts/test.py quick home-tabs settings-look   only the screens a change touched, plus ratings (3-4 min)
  python scripts/test.py push                            before a push: every screen, focus, sizes,
                                                         contrast, Home switches (about 15 min)
  python scripts/test.py player                          seeking, the bubble, OK, resume, tracks (about 8 min)
  python scripts/test.py look                            themes, backgrounds, colours, scrolling speed (about 15 min)
  python scripts/test.py golden                          title names (clean names, "the same title", 320 cases) and
                                                         category names (what each says, 200 cases), the backup
                                                         file for moving to 3.0, no TV or emulator (about 1 min)
  python scripts/test.py glint-player                    the Glint player: a film and a series, jumps, panels, the
                                                         paused and end screens, the Next episode card (about 5 min)
  python scripts/test.py data                            what is wrong in the library, in counts, on the connected
                                                         device with the Glint test app (about 2 min)

  python scripts/test.py list                            every check, the level that runs it, its last result
  python scripts/test.py stop                            stop a run and put the emulator back

Each level runs the checks listed in TESTS.md (repository root) one after another and writes one
report in the same layout as GitHub's: .uitest/reports/<date>-<level>.md (the full output of every
check next to it). It never reads the real login: the checks use a fake playlist (mock_server.py)
and put the owner's settings and playlists back at the end.

GitHub runs its own two levels by itself: a short test after each push to main and the full test
on Wednesdays ([full qa] in a commit message runs the full one right after a push).
"""
import datetime
import json
import os
import re
import subprocess
import sys
import time

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
UITEST = os.path.join(ROOT, "scripts", "uitest")
REPORTS = os.path.join(ROOT, ".uitest", "reports")
STATUS = os.path.join(REPORTS, "status.json")

# Every check: name, what it covers, the command (in scripts/uitest), review items.
CHECKS = {
    "screens":     ("Every screen in Default and Glass: highlight cut off, crashes, changes from the saved pictures, text contrast",
                    ["run.py", "push"], "1.1C-1.1Z"),
    "screens-few": ("The named screens only, Glass with Lift", ["run.py", "quick"], ""),
    "sizes":       ("Every screen at the one size Glint uses: cut text", ["size_check.py"], "size rule"),
    "focus":       ("Where the highlight lands on Home, Settings, Movies and the avatar picker", ["focus_checks.py"], "1.1C, 1.1S-1.1Z"),
    "home-rows":   ("Recently added switches: one case per Home layout and the Settings switch", ["recent_rows.py", "--short"], "1.1T(a)"),
    "home-rows-all": ("Recently added switches: every combination in H1-H4, also after a restart", ["recent_rows.py"], "1.1T(a)"),
    "ratings":     ("Ratings: Settings before and after a key, the key window and phone page, a made-up key refused, scores on posters, no provider ★",
                    ["ratings_checks.py"], "1.1E"),
    "contrast":    ("Text against what it sits on, every theme, at least 4.5:1 (no emulator)", ["check_contrast.py"], "1.1R"),
    "player":      ("Seeking and the bubble, OK, resume, screensaver, tracks, picture, login keyboard", ["player_checks.py"], "1.1I, 1.1J, 1.1M, 1.1P, 1.2A, 1.2B"),
    "themes":      ("Pictures: playlists, Home, Settings and the player in 7 themes", ["theme_matrix.py"], "1.1R"),
    "backgrounds": ("Pictures: Home with every Default background and colour", ["bg_grid.py", "latest"], "1.1Y"),
    "colours":     ("Colour table with contrast ratios for every theme (no emulator)", ["colour_table.py"], "1.1R"),
    "scrolling":   ("Holding Down through Movies and Series: frames, stutters, picture times", ["scroll_perf.py"], "1.1D"),
    "episodes":    ("Holding Right along a 300-episode row: frames, stutters, how far it got", ["episode_perf.py"], "1.1F"),
    "home-glint":  ("Glint Home with remote keys on a device: the start, rows that stay still, the Top 10 switch, the quick menu, INFO on every page (Glint test app)",
                    ["glint_home_check.py"], "3.0 Home"),
    "movies-glint": ("Glint Movies page with remote keys on a device: lands on its first row, row by row down, the list of categories, a genre page, letters, Sort, the quick menu, Back in steps (Glint test app)",
                    ["glint_catalog_check.py"], "3.0 Movies and Series"),
    "title-glint": ("Glint title page with remote keys on a device, a film and a series: opens on the main button, the choices say one thing each, rows land whole under the small top, More, the episode named on the button, season tabs, five episodes at a time, the seasons list, Back in steps (Glint test app)",
                    ["glint_title_check.py"], "3.0 Title pages"),
    "player-glint": ("Glint player with remote keys on a device, a film and a series: Play starts with no error, jumps land on the second asked, the controls, the Sound panel, Settings (Subtitle style, Sound in step), the paused screen, the end screen and Back to the video, leaving cleanly; the Next episode card in the last minute and watched (Glint test app)",
                    ["glint_player_check.py"], "3.0 Player"),
    "movies-walk": ("Glint Movies page on any playlist: first row, along a row, the quick menu outside and inside All movies, row by row down, letters, Sort, the Filter panel, Back in steps; after every key a visible highlight, no empty row, still in the app (Glint test app; GitHub too)",
                    ["glint_pages_check.py", "movies"], "3.0 Movies and Series"),
    "series-walk": ("Glint Series page, the same walk as movies-walk (Glint test app; GitHub too)",
                    ["glint_pages_check.py", "series"], "3.0 Movies and Series"),
    "live-walk":   ("Glint Live TV page on any playlist: opens from the top bar, Down the categories, Right into the channels, Back to Home, no crash (Glint test app; GitHub too)",
                    ["glint_more_check.py", "live"], "3.0 Live TV"),
    "tablet":      ("Glint on a tablet, with taps and swipes: full screen, Home rests on a whole row, Live TV chooses then plays, the player answers a tap, the tablet's words, and a TV gets none of it (a pretend tablet with the Glint test app; GitHub too)",
                    ["glint_tablet_check.py"], "Tablet"),
    "search-walk": ("Glint Search on any playlist: opens from the top bar, three letters typed, results arrive, Down into them, Back to Home, no crash (Glint test app; GitHub too)",
                    ["glint_more_check.py", "search"], "3.0 Search"),
    "settings-walk": ("Glint Settings: opens from the top bar, Down the list with the highlight in sight, Back to Home, no crash; OK is never pressed inside (Glint test app; GitHub too)",
                    ["glint_more_check.py", "settings"], "3.0 Settings"),
    "reads":       ("The screen's thread only draws: Home, Movies, Series, two title pages and the quick menu walked with the app's detector on; every place where the screen's thread read or wrote storage is one line, and any place not on the check's short list fails (Glint test app, Android 9 or later)",
                    ["glint_reads_check.py"], "Smooth screen"),
    "short":       ("Open and watch: a TV used only in short sessions (open, play within about 10 seconds, watch, off) takes its whole library in, step by step, and the film never stops for it (Glint test app, made-up playlist and library)",
                    ["glint_short_sessions_check.py"], "Smooth screen"),
    "family":      ("The family dashboard: a TV's daily numbers arrive, its switches act and go off again, and the full report it is asked for is the Share report, with no login in it (Glint test app, made-up dashboard)",
                    ["glint_family_check.py"], "Device health"),
    "perf":        ("Glint speed and smoothness: cold start, Movies and Series first rows, page switch, 20 rows down and along a row frame by frame, memory (Glint test app; GitHub uses the big playlist)",
                    ["glint_perf_check.py"], "3.0 motion"),
    "speed":       ("Glint Home: shown whole after a cold start, and the hero's change of title, against the targets (Glint test app)",
                    ["speed_check.py"], "3.0 motion"),
    "golden":      ("Golden set of title names (qa/golden/titles.json): the clean name and which copies are the same work, for every case (no TV, no emulator)",
                    ["golden_check.py"], "fd2"),
    "data":        ("Data check: titles and works, matches, copies, suspected duplicates, no poster / backdrop / logo / score / year, series with no episodes, failing picture servers, against the limits in the script (Glint test app; GitHub too; warns only)",
                    ["glint_data_check.py"], "fd14"),
    "golden-categories": ("Golden set of category names (qa/golden/categories.json): the name to show, genres, origin, dubbed or subtitled, kinds, adult, quality, and which categories are one (no TV, no emulator)",
                    ["golden_categories_check.py"], "fd10"),
    "golden-channels": ("Golden set of live channel names (qa/golden/channels.json): the key, the name to show, quality, backup, timeshift and country of each name, which names are one channel, copies best first, the guide id; and the shared guide's rules (no TV, no emulator)",
                    ["golden_channels_check.py"], "fd13"),
    "moving":      ("Moving to 3.0 (BackupFormatTest): a 2.5 backup opens, 3.0 without the library stays readable by 2.5, with the library in pieces it opens whole and refuses a wrong code, a cut-short or damaged file; what goes into a backup (no TV, no emulator)",
                    ["moving_check.py"], "fd15"),
}

LEVELS = {
    "quick":  ["screens-few", "contrast", "ratings"],
    "push":   ["screens", "focus", "home-rows", "speed"],  # "screens" at this level also runs contrast and sizes
    "player": ["player"],
    "look":   ["contrast", "colours", "themes", "backgrounds", "home-rows-all", "scrolling", "episodes"],
    # Glint (3.0): on the device that is connected (the owner's TV), with the Glint test app already on it.
    "home":   ["home-glint", "speed"],
    "movies": ["movies-glint"],
    "title":  ["title-glint"],
    # The 2.x "player" level is retired on glint; this is the Glint player (3.0 Player step).
    "glint-player": ["player-glint"],
    # The same three walks GitHub runs after each push to glint (there on the big made-up playlist).
    "pages":  ["home-glint", "movies-walk", "series-walk", "live-walk", "search-walk", "settings-walk"],
    # The three short walks alone: Live TV, Search, Settings.
    "more":   ["live-walk", "search-walk", "settings-walk"],
    # On a tablet (a pretend one): the touch layer, and that a TV gets none of it.
    "tablet": ["tablet"],
    "perf":   ["perf"],
    # The plan's rule "the screen's thread only draws" (17 Dec): storage read on the screen's thread, named place by place.
    "reads":  ["reads"],
    # Open and watch (21 Dec): Glint's own work never needs the app left open and idle.
    "short":  ["short"],
    # Step 2 (21 Dec): what the family dashboard gets from a TV and may ask of it.
    "family": ["family"],
    # Foundations: the name rules, as a unit test on this computer (no device).
    "golden": ["golden", "golden-categories", "golden-channels", "moving"],
    # Foundations fd14: what is wrong in the library, counted by the app on the connected device.
    "data":   ["data"],
}
MINUTES = {"quick": "3-4", "push": "about 16", "player": "about 8", "look": "about 15", "home": "about 6", "movies": "about 5", "title": "about 5", "glint-player": "about 5",
           "pages": "about 26", "more": "about 6", "perf": "about 8", "golden": "about 1", "data": "about 2", "tablet": "about 5", "reads": "about 4", "short": "about 8", "family": "about 4"}


def version():
    gradle = open(os.path.join(ROOT, "app", "build.gradle.kts"), encoding="utf-8").read()
    name = re.search(r'versionName = "([^"]+)"', gradle)
    sha = subprocess.run(["git", "rev-parse", "--short", "HEAD"], cwd=ROOT, capture_output=True, text=True).stdout.strip()
    dirty = subprocess.run(["git", "status", "--porcelain", "--", "app"], cwd=ROOT, capture_output=True, text=True).stdout.strip()
    return f"{name.group(1) if name else '?'} · {sha}{' + changes not committed yet' if dirty else ''}"


def build():
    """A fresh debug build of the code as it is now (the checks install it)."""
    print("Building the app…", flush=True)
    gradlew = os.path.join(ROOT, "gradlew.bat" if os.name == "nt" else "gradlew")
    out = subprocess.run([gradlew, "-q", "assembleDebug", "-PbuildNumber=99"], cwd=ROOT, capture_output=True, text=True)
    if out.returncode != 0:
        sys.exit("The build failed:\n" + (out.stdout + out.stderr)[-3000:])


def run_check(name, extra, folder):
    """Runs one check; returns (passed, failed, status, minutes, failures, notes)."""
    _, cmd, _ = CHECKS[name]
    args = [sys.executable, os.path.join(UITEST, cmd[0])] + cmd[1:] + extra
    print(f"\n── {name}: {' '.join(cmd + extra)}", flush=True)
    started = time.time()
    env = dict(os.environ, PYTHONIOENCODING="utf-8")
    proc = subprocess.Popen(args, cwd=ROOT, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, encoding="utf-8", errors="replace", env=env)
    lines = []
    for line in proc.stdout:
        lines.append(line.rstrip("\n"))
        print("   " + line.rstrip("\n"), flush=True)
    code = proc.wait()
    minutes = (time.time() - started) / 60
    with open(os.path.join(folder, f"{name}.log"), "w", encoding="utf-8") as f:
        f.write("\n".join(lines) + "\n")
    passes = [l for l in lines if l.startswith("PASS")]
    fails = [l[5:].strip() for l in lines if l.startswith("FAIL")]
    notes = []
    # Results some checks print in their own words.
    for l in lines:
        if re.match(r"\s*(Highlight cut off|Crashes or problems|Text contrast below|Different from baseline): [1-9]", l):
            fails.append(l.strip())
        m = re.match(r"\s*(\d+) below 4\.5:1", l)
        if m:
            fails.append(f"{m.group(1)} texts below 4.5:1 contrast")
        if l.startswith("| ") and "---" not in l:
            notes.append(l)
        if re.match(r"\s*(saved|Level \w+:|\d+ problems in)", l):
            notes.append(l.strip())
    if code != 0 and not fails:
        tail = [l for l in lines if l.strip()][-3:]
        fails.append(f"stopped with an error: {' / '.join(tail)[:300]}")
    status = "passed" if code == 0 and not fails else "failed"
    return len(passes), len(fails), status, minutes, fails, notes


def save_status(results):
    os.makedirs(REPORTS, exist_ok=True)
    try:
        status = json.load(open(STATUS, encoding="utf-8"))
    except Exception:
        status = {}
    stamp = datetime.datetime.now().strftime("%Y-%m-%d %H:%M")
    for name, (p, f, st, mins, _, _) in results.items():
        status[name] = {"when": stamp, "status": st, "passed": p, "failed": f}
    json.dump(status, open(STATUS, "w", encoding="utf-8"), indent=1)


def write_report(level, results, started, folder):
    when = datetime.datetime.now().strftime("%Y-%m-%d %H:%M")
    total_p = sum(r[0] for r in results.values())
    total_f = sum(r[1] for r in results.values())
    out = [f"## Tests on this computer — {level} — {when}", "",
           f"Version {version()} · {(time.time() - started) / 60:.0f} min", "",
           "| Check | Passed | Failed | Result | Minutes |", "|---|---|---|---|---|"]
    for name, (p, f, st, mins, _, _) in results.items():
        out.append(f"| {name} | {p} | {f} | {'✅' if st == 'passed' else '❌'} {st} | {mins:.1f} |")
    out.append(f"| **all** | **{total_p}** | **{total_f}** | {'✅ passed' if total_f == 0 else '❌ failed'} | |")
    failed = [(n, x) for n, r in results.items() for x in r[4]]
    if failed:
        out += ["", "### Failed"] + [f"- **{n}** — {x}" for n, x in failed]
    notes = [(n, x) for n, r in results.items() for x in r[5]]
    if notes:
        out += ["", "### Measurements and pictures"]
        for n, x in notes:
            out.append(x if x.startswith("|") else f"- **{n}** — {x}")
    out += ["", f"Full output of every check: .uitest/reports/{os.path.basename(folder)}/", ""]
    path = folder + ".md"
    open(path, "w", encoding="utf-8").write("\n".join(out))
    return path, total_f


def list_checks():
    try:
        status = json.load(open(STATUS, encoding="utf-8"))
    except Exception:
        status = {}
    level_of = {}
    for lv, names in LEVELS.items():
        for n in names:
            level_of.setdefault(n, []).append(lv)
    level_of.setdefault("sizes", []).append("push (with screens)")
    print(f"{'Check':13} {'Levels':22} {'Last result':28} What it checks")
    for name, (what, _, items) in CHECKS.items():
        s = status.get(name)
        last = f"{s['status']} {s['passed']}/{s['passed'] + s['failed']} ({s['when']})" if s else "not run yet"
        print(f"{name:13} {', '.join(level_of.get(name, ['-'])):22} {last:28} {what}" + (f"  [{items}]" if items else ""))


def pick_device(args):
    """The device every check talks to (ANDROID_SERIAL, which adb and the checks follow).

    --emulator: the Android TV emulator on this computer, for the screen checks during a step.
    Otherwise the TV (the one device that is not an emulator): the full checks and the speed
    check at a step's close (owner, 20 Nov: the emulator cannot show the TV's speed).
    """
    want_emulator = "--emulator" in args
    if want_emulator:
        sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
        import emu_fresh
        emu_fresh.fresh(restart=False)  # running; a restart only between pieces of work (owner, 21 Nov)
    out =subprocess.run(["adb", "devices"], capture_output=True, text=True).stdout
    devices = [l.split()[0] for l in out.splitlines()[1:] if l.strip().endswith("device")]
    chosen = [d for d in devices if d.startswith("emulator-") == want_emulator]
    if not chosen:
        sys.exit("No %s is connected (adb devices)." % ("emulator" if want_emulator else "TV"))
    os.environ["ANDROID_SERIAL"] = chosen[0]
    print("Device: %s" % ("the emulator on this computer" if want_emulator else "the TV"))
    return want_emulator


def main():
    # A background run writes to a file in the Windows code page: the line-drawing characters need UTF-8.
    for stream in (sys.stdout, sys.stderr):
        try:
            stream.reconfigure(encoding="utf-8", errors="replace")
        except Exception:
            pass
    args = [a for a in sys.argv[1:] if a not in ("--emulator", "--tv")]
    on_emulator = pick_device(sys.argv[1:]) if (sys.argv[1:2] and sys.argv[1] not in ("list", "stop", "golden")) else False
    level = args[0] if args else ""
    if level == "list":
        return list_checks()
    if level == "stop":
        return subprocess.run([sys.executable, os.path.join(UITEST, "run.py"), "stop"]).returncode
    if level not in LEVELS:
        sys.exit(__doc__)
    if level == "quick" and len(args) < 2:
        sys.exit("quick needs the screens to check, for example: python scripts/test.py quick home-tabs settings-look")
    started = time.time()
    stamp = datetime.datetime.now().strftime("%Y-%m-%d_%H%M")
    folder = os.path.join(REPORTS, f"{stamp}-{level}")
    os.makedirs(folder, exist_ok=True)
    print(f"Level {level} ({MINUTES[level]} min): {', '.join(LEVELS[level])}")
    if level in ("quick", "push", "look"):
        print("NOTE: this level was written for the 2.x screens and is retired on the glint branch (TESTS.md). "
              "For Glint use: python scripts/test.py home")
    # "home" checks the Glint test app as it is on the device: nothing is built or installed.
    if level not in ("home", "movies", "title", "glint-player", "pages", "perf", "golden", "data", "reads", "short", "family"):
        build()
    results = {}
    for name in LEVELS[level]:
        if on_emulator and name == "speed":
            print("\n── speed: skipped on the emulator (the laptop is much faster than the TV: speed is checked on the TV at a step's close)")
            continue
        extra = args[1:] if name == "screens-few" else []
        results[name] = run_check(name, extra, folder)
    save_status(results)
    path, failed = write_report(level, results, started, folder)
    print("\n" + open(path, encoding="utf-8").read())
    print(f"Report: {os.path.relpath(path, ROOT)}")
    sys.exit(1 if failed else 0)


if __name__ == "__main__":
    main()
