#!/usr/bin/env python3
"""The data check (Foundations fd14): what is wrong in the library, in counts.

    python scripts/uitest/glint_data_check.py [serial] [--examples]

Asks the Glint test app to count (its test-only broadcast com.osama.xtreamtv.glinttest.DATACHECK),
reads the JSON it writes back with adb and prints one line per number against the limits in
LIMITS below: PASS within the limit, WARN over it, or a plain line for numbers with no limit.
FAIL only when the app gave no report at all. What each number means: DATA-CHECK.md.

Uses the Glint test app only and changes nothing in it. It starts the app when it is not running
(the broadcast needs it). Prints counts only; --examples adds up to 5 example names per line
(never use it on the owner's playlist when the output is shared). The JSON is saved next to the
report (data_check.json) only on GitHub (GLINT_OUT set, the made-up playlist); on this computer
it is saved without the example names.

On GitHub (qa/glint-on-emulator.sh screens, after the screens) it runs on the fake server's made-up
"big" playlist. GLINT_CHECK_SLOW=2 doubles every wait. Writes data.md (a table for the run's
Summary page) into GLINT_OUT.
"""
import json
import os
import re
import subprocess
import sys
import time

PKG = "com.osama.xtreamtv.glinttest"
ACTION = "com.osama.xtreamtv.glinttest.DATACHECK"
FILE = "data_check.json"

# The limits, in one table. Each: (kind, number, the most allowed as a share of the titles in %,
# or of the works for "duplicates" and "no_episodes", and what happens over it). Start: warnings
# only. None = printed, never judged (on GitHub there is no TMDB or MDBList key, so nothing is
# matched, scored or given a backdrop or logo, and nothing reads episodes into the library yet).
# Set 2026-11-18 by reading qa/server/big_playlist.py (1 poster in 30 missing, half of them with no
# address at all; a quarter of the movies with no year field, most of those with no year in the
# name either): tune after the first run on GitHub.
LIMITS = [
    ("movies", "unmatched",   None, "warn"),
    ("movies", "duplicates",  2.0,  "warn"),
    ("movies", "no_poster",   3.0,  "warn"),
    ("movies", "no_backdrop", None, "warn"),
    ("movies", "no_logo",     None, "warn"),
    ("movies", "no_score",    None, "warn"),
    ("movies", "no_year",     25.0, "warn"),
    ("series", "unmatched",   None, "warn"),
    ("series", "duplicates",  2.0,  "warn"),
    ("series", "no_poster",   3.0,  "warn"),
    ("series", "no_backdrop", None, "warn"),
    ("series", "no_logo",     None, "warn"),
    ("series", "no_score",    None, "warn"),
    ("series", "no_year",     30.0, "warn"),
    ("series", "no_episodes", None, "warn"),
]
# Whole-library limits: picture servers remembered as failing (a number, not a share), seconds the
# check may take (the emulator is slow: generous).
SERVERS_FAILING_MAX = 0
# The library file (titles.db) on the made-up playlist (7 Dec: watched so a TV does not quietly fill up). Generous:
# a WARN means it grew far past what the made-up playlist needs.
LIBRARY_MB_MAX = 400
SECONDS_MAX = 60
LABELS = {
    "unmatched": "not matched", "duplicates": "suspected duplicate works", "no_poster": "no poster after the whole chain",
    "no_backdrop": "no backdrop", "no_logo": "no logo", "no_score": "no score", "no_year": "no year",
    "no_episodes": "with no episodes read yet",
}

args = [a for a in sys.argv[1:] if not a.startswith("--")]
serial = args[0] if args else None
EXAMPLES = "--examples" in sys.argv
SLOW = float(os.environ.get("GLINT_CHECK_SLOW", "1") or 1)
OUT = os.environ.get("GLINT_OUT") or os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", ".uitest", "reports")
os.makedirs(OUT, exist_ok=True)
results = []


def adb(*a):
    cmd = ["adb"] + (["-s", serial] if serial else []) + list(a)
    return subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8", errors="replace").stdout


def line(word, text):
    results.append(word)
    print("%s %s" % (word, text), flush=True)


def note(text):
    print("   " + text, flush=True)


def running():
    return bool(adb("shell", "pidof", PKG).strip())


def read_json():
    """The app's own files (debug builds), else its external files folder (builds run-as can't open)."""
    for cmd in (["exec-out", "run-as", PKG, "cat", "files/" + FILE],
                ["exec-out", "cat", "/sdcard/Android/data/%s/files/%s" % (PKG, FILE)]):
        text = adb(*cmd).strip()
        if text.startswith("{"):
            try:
                return json.loads(text)
            except ValueError:
                pass
    return None


def main():
    started = time.time()
    if not running():
        note("starting the Glint test app (the broadcast needs it running)")
        adb("shell", "monkey", "-p", PKG, "-c", "android.intent.category.LEANBACK_LAUNCHER", "1")
        time.sleep(15 * SLOW)
    adb("shell", "run-as", PKG, "rm", "-f", "files/" + FILE)
    adb("shell", "rm", "-f", "/sdcard/Android/data/%s/files/%s" % (PKG, FILE))
    # One argument, quoted: adb joins its arguments and the TV's shell split the time off (2026-11-18).
    since = adb("shell", "date '+%m-%d %H:%M:%S.000'").strip().splitlines()[-1:] or ['']
    since = since[0].strip()
    adb("shell", "am", "broadcast", "-a", ACTION)
    done = None
    for _ in range(int(90 * SLOW)):
        time.sleep(2)
        log = adb("logcat", "-d", "-T", since, "-s", "GlintData:*") if since else adb("logcat", "-d", "-s", "GlintData:*")
        m = re.search(r"GlintData: (done|failed)(.*)", log)
        if m:
            done = m.group(1), m.group(2).strip()
            f = re.search(r"GlintData: fill (.*)", log)
            if f:
                note("library fill: " + f.group(1).strip())
                mb = re.search(r"library (\d+) MB on disk", f.group(1))
                if mb:
                    size = int(mb.group(1))
                    line("PASS" if size <= LIBRARY_MB_MAX else "WARN", "library file: %d MB (limit %d MB)" % (size, LIBRARY_MB_MAX))
            break
    if done is None:
        line("FAIL", "data check: no answer from the app in %d s (is the Glint test build on the device?)" % (180 * SLOW))
        return finish(started)
    if done[0] == "failed":
        line("FAIL", "data check: the app could not count (%s)" % done[1])
        return finish(started)
    report = read_json()
    if report is None:
        line("FAIL", "data check: the app counted but its report could not be read back with adb")
        return finish(started)
    save(report)
    judge(report)
    return finish(started)


def save(report):
    keep = json.loads(json.dumps(report))
    if not os.environ.get("GLINT_OUT"):
        for kind in ("movies", "series"):
            k = keep.get(kind) or {}
            for p in (k.get("problems") or {}).values():
                p["examples"] = []
            for l in k.get("largest") or []:
                l["name"] = ""
    with open(os.path.join(OUT, FILE), "w", encoding="utf-8") as f:
        json.dump(keep, f, ensure_ascii=False, indent=1)


def judge(report):
    table = ["| | Titles | Works | TMDB | " + " | ".join(LABELS[k] for k in LABELS) + " |",
             "|---|---|---|---|" + "---|" * len(LABELS)]
    for kind in ("movies", "series"):
        k = report.get(kind)
        if not k:
            line("FAIL", "data check: no %s in the report" % kind)
            continue
        titles, works = k.get("titles", 0), k.get("works", 0)
        note("%s: %d titles, %d works, %d matched to TMDB, %d another way, %d works with more than one copy"
             % (kind, titles, works, k.get("tmdb", 0), k.get("other_match", 0), k.get("multi_copy_works", 0)))
        if titles == 0:
            line("WARN", "%s: the list is empty" % kind)
        cells = []
        problems = k.get("problems") or {}
        for key in LABELS:
            p = problems.get(key)
            if p is None:
                cells.append("–")
                continue
            count = p.get("count", 0)
            base = works if key in ("duplicates", "no_episodes") else titles
            share = 100.0 * count / base if base else 0.0
            cells.append("%d (%.1f%%)" % (count, share))
            text = "%s %s: %d of %d (%.1f%%)" % (kind, LABELS[key], count, base, share)
            if p.get("not_asked", -1) >= 0:
                text += ", %d not asked yet" % p["not_asked"]
            limit = next((l for l in LIMITS if l[0] == kind and l[1] == key), None)
            if EXAMPLES and p.get("examples"):
                text += " · e.g. " + ", ".join('"%s"' % e for e in p["examples"][:5])
            if limit is None or limit[2] is None:
                note(text)
            elif share <= limit[2]:
                line("PASS", text + ", limit %.1f%%" % limit[2])
            else:
                line("WARN" if limit[3] == "warn" else "FAIL", text + ", over the limit of %.1f%%" % limit[2])
        table.append("| %s | %d | %d | %d | %s |" % (kind, titles, works, k.get("tmdb", 0), " | ".join(cells)))
    failing, known = report.get("picture_servers_failing", 0), report.get("picture_servers_known", 0)
    text = "picture servers remembered as failing: %d of %d" % (failing, known)
    line("PASS" if failing <= SERVERS_FAILING_MAX else "WARN", text)
    seconds = report.get("ms", 0) / 1000.0
    line("PASS" if seconds <= SECONDS_MAX else "WARN", "the check took %.1f s (limit %d s)" % (seconds, SECONDS_MAX))
    with open(os.path.join(OUT, "data.md"), "w", encoding="utf-8") as f:
        f.write("## Data check (fd14)\n\n" + "\n".join(table) + "\n\n" +
                "Picture servers failing: %d of %d · took %.1f s · scores %s\n" % (failing, known, seconds, "on" if report.get("scores_on") else "off"))


def finish(started):
    passed = results.count("PASS")
    print("| data | %d passed | %d failed | %d warnings | %.1f min |" % (passed, results.count("FAIL"), results.count("WARN"), (time.time() - started) / 60))
    return 1 if "FAIL" in results else 0


if __name__ == "__main__":
    sys.exit(main())
