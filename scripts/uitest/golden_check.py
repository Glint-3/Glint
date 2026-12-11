#!/usr/bin/env python3
"""Golden set of title names (Foundations fd2). No TV, no emulator: a unit test on this computer.

  python scripts/test.py golden

Runs GoldenTitlesTest on every case in qa/golden/titles.json: the clean name (Versions.clean) and
which cases are the same work (Works.nameKey). Prints one PASS line per case that is right, one
FAIL line per case that worked and is now wrong, and a table of the mistakes already known
(qa/golden/REPORT.md), which do not fail the check.
"""
import collections
import os
import subprocess
import sys

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
RESULTS = os.path.join(ROOT, "app", "build", "golden", "results.tsv")


def main():
    if os.path.exists(RESULTS):
        os.remove(RESULTS)
    gradlew = os.path.join(ROOT, "gradlew.bat" if os.name == "nt" else "gradlew")
    out = subprocess.run([gradlew, "-q", "testDebugUnitTest", "-PglintTest=1", "--tests", "*GoldenTitlesTest*"],
                         cwd=ROOT, capture_output=True, text=True, encoding="utf-8", errors="replace")
    if not os.path.exists(RESULTS):
        print((out.stdout + out.stderr)[-3000:])
        sys.exit("The golden test did not run (see above).")
    rows = [l.rstrip("\n").split("\t") for l in open(RESULTS, encoding="utf-8")][1:]
    known = collections.Counter()
    fixed = []
    failed = 0
    for id_, result, kind, mark, raw, year, expected, answered, key, problems in rows:
        if result == "PASS":
            print(f"PASS {id_} {raw}")
        elif result == "FIXED":
            print(f"PASS {id_} {raw}")
            fixed.append(id_)
        elif result == "KNOWN":
            known[mark] += 1
        else:
            failed += 1
            print(f'FAIL {id_} "{raw}" ({year}): answered "{answered}", expected "{expected}"; {problems}')
    if known:
        print("| Known mistake (qa/golden/REPORT.md) | Cases |")
        print("|---|---|")
        for mark, n in known.most_common():
            print(f"| {mark} | {n} |")
    if fixed:
        print(f'saved: {len(fixed)} known mistakes are fixed now; remove their "known" mark in qa/golden/titles.json: {", ".join(fixed)}')
    print(f"Level golden: {len(rows)} cases, {len(rows) - failed - sum(known.values())} right, {sum(known.values())} known mistakes, {failed} newly wrong")
    sys.exit(1 if failed else 0)


if __name__ == "__main__":
    main()
