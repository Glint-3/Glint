#!/usr/bin/env python3
"""Moving to 3.0 (Foundations fd15). No TV, no emulator: a unit test on this computer.

  python scripts/test.py golden

Runs BackupFormatTest: a 2.5 backup still opens, a 3.0 backup without the library is one 2.5 can
read, one with the library (written in pieces) opens whole and refuses a wrong code, a cut-short or
damaged file, 2.5 refuses it cleanly, and what goes into a backup (the 3.0 stores in, keys and this
TV's own notes out). Made-up data only (MOVING-TO-3.md).
"""
import glob
import os
import re
import subprocess
import sys

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
RESULTS = os.path.join(ROOT, "app", "build", "test-results", "testDebugUnitTest")


def main():
    for f in glob.glob(os.path.join(RESULTS, "TEST-*BackupFormatTest.xml")):
        os.remove(f)
    gradlew = os.path.join(ROOT, "gradlew.bat" if os.name == "nt" else "gradlew")
    out = subprocess.run([gradlew, "-q", "testDebugUnitTest", "-PglintTest=1", "--tests", "*BackupFormatTest*"],
                         cwd=ROOT, capture_output=True, text=True, encoding="utf-8", errors="replace")
    files = glob.glob(os.path.join(RESULTS, "TEST-*BackupFormatTest.xml"))
    if not files:
        print((out.stdout + out.stderr)[-3000:])
        sys.exit("The moving-to-3.0 test did not run (see above).")
    xml = open(files[0], encoding="utf-8").read()
    for name, body in re.findall(r'<testcase name="([^"]+)"[^>]*?(?:/>|>(.*?)</testcase>)', xml, re.S):
        print(("FAIL " if "<failure" in body or "<error" in body else "PASS ") + name)
    head = re.search(r'tests="(\d+)" skipped="(\d+)" failures="(\d+)" errors="(\d+)"', xml)
    tests, _, failures, errors = (int(x) for x in head.groups())
    bad = failures + errors
    print(f"Level golden (moving to 3.0): {tests} checks, {tests - bad} right, {bad} wrong")
    sys.exit(1 if bad else 0)


if __name__ == "__main__":
    main()
