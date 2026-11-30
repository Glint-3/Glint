#!/usr/bin/env python3
"""Golden set of live channel names (Foundations fd13). No TV, no emulator: unit tests on this computer.

  python scripts/test.py golden

Runs GoldenChannelsTest on every case in qa/golden/channels.json: what Channels.read says about a
channel name (its key, the name to show, quality, HEVC, 50 frames, backup, raw, timeshift, country),
which names Channels.group makes one channel, copies best first, and the guide id; and GuideRulesTest
(the shared guide's rules: base64 text, merging, freshness, size limit). Prints one PASS line per case
that is right and one FAIL line per case that is wrong. Cases marked "known" are counted, not failed.
"""
import os
import subprocess
import sys

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
RESULTS = os.path.join(ROOT, "app", "build", "golden", "channels.tsv")


def main():
    if os.path.exists(RESULTS):
        os.remove(RESULTS)
    gradlew = os.path.join(ROOT, "gradlew.bat" if os.name == "nt" else "gradlew")
    out = subprocess.run([gradlew, "-q", "testDebugUnitTest", "-PglintTest=1", "--tests", "*GoldenChannelsTest*", "--tests", "*GuideRulesTest*"],
                         cwd=ROOT, capture_output=True, text=True, encoding="utf-8", errors="replace")
    if not os.path.exists(RESULTS):
        print((out.stdout + out.stderr)[-3000:])
        sys.exit("The golden channels test did not run (see above).")
    rows = [l.rstrip("\n").split("\t") for l in open(RESULTS, encoding="utf-8")][1:]
    failed = known = 0
    fixed = []
    for id_, result, mark, raw, expected, answered, problems in rows:
        if result in ("PASS", "FIXED"):
            print(f"PASS {id_} {raw}")
            if result == "FIXED":
                fixed.append(id_)
        elif result == "KNOWN":
            known += 1
        else:
            failed += 1
            print(f'FAIL {id_} "{raw}": answered [{answered}], expected [{expected}]; {problems}')
    if fixed:
        print(f'saved: {len(fixed)} known mistakes are fixed now; remove their "known" mark in qa/golden/channels.json: {", ".join(fixed)}')
    print(f"Level golden (channels): {len(rows)} cases, {len(rows) - failed - known} right, {known} known mistakes, {failed} wrong")
    if out.returncode != 0 and not failed:
        print((out.stdout + out.stderr)[-3000:])
        sys.exit("GuideRulesTest failed (see above).")
    sys.exit(1 if failed else 0)


if __name__ == "__main__":
    main()
