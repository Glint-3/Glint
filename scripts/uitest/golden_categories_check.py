#!/usr/bin/env python3
"""Golden set of category names (Foundations fd10). No TV, no emulator: a unit test on this computer.

  python scripts/test.py golden

Runs GoldenCategoriesTest on every case in qa/golden/categories.json: what CategoryMap.read says
about a provider's category name (the name to show, genres, origin, dubbed or subtitled, kinds,
year, service, adult, quality) and which categories are one (CategoryMap.sameCategory). Prints one
PASS line per case that is right and one FAIL line per case that is wrong. Cases marked "known"
are counted, not failed.
"""
import os
import subprocess
import sys

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
RESULTS = os.path.join(ROOT, "app", "build", "golden", "categories.tsv")


def main():
    if os.path.exists(RESULTS):
        os.remove(RESULTS)
    gradlew = os.path.join(ROOT, "gradlew.bat" if os.name == "nt" else "gradlew")
    out = subprocess.run([gradlew, "-q", "testDebugUnitTest", "-PglintTest=1", "--tests", "*GoldenCategoriesTest*"],
                         cwd=ROOT, capture_output=True, text=True, encoding="utf-8", errors="replace")
    if not os.path.exists(RESULTS):
        print((out.stdout + out.stderr)[-3000:])
        sys.exit("The golden categories test did not run (see above).")
    rows = [l.rstrip("\n").split("\t") for l in open(RESULTS, encoding="utf-8")][1:]
    failed = known = 0
    fixed = []
    for id_, result, type_, mark, raw, expected, answered, problems in rows:
        if result in ("PASS", "FIXED"):
            print(f"PASS {id_} {type_} {raw}")
            if result == "FIXED":
                fixed.append(id_)
        elif result == "KNOWN":
            known += 1
        else:
            failed += 1
            print(f'FAIL {id_} {type_} "{raw}": answered [{answered}], expected [{expected}]; {problems}')
    if fixed:
        print(f'saved: {len(fixed)} known mistakes are fixed now; remove their "known" mark in qa/golden/categories.json: {", ".join(fixed)}')
    print(f"Level golden (categories): {len(rows)} cases, {len(rows) - failed - known} right, {known} known mistakes, {failed} wrong")
    sys.exit(1 if failed else 0)


if __name__ == "__main__":
    main()
