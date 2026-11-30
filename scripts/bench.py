"""The matching test bench: runs the app's own name and clue rules on this computer.

Needs the bench's data in .uitest/bench/ (copied from the TV with the BENCH test broadcast; see
MatchBenchTest). Prepares the tables when they are older than the library file, runs the bench,
and prints .uitest/bench/report.txt.

    python scripts/bench.py
"""
import io
import os
import subprocess
import sys

HERE = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
BENCH = os.path.join(HERE, ".uitest", "bench")


def main():
    db = os.path.join(BENCH, "bench-library.db")
    truth = os.path.join(BENCH, "truth.tsv")
    if not os.path.exists(db):
        sys.exit("No .uitest/bench/bench-library.db: export it from the TV first (the BENCH test broadcast).")
    if not os.path.exists(truth) or os.path.getmtime(truth) < os.path.getmtime(db):
        subprocess.check_call([sys.executable, os.path.join(HERE, "scripts", "bench_prepare.py")])
    report = os.path.join(BENCH, "report.txt")
    if os.path.exists(report):
        os.remove(report)
    gradle = os.path.join(HERE, "gradlew.bat" if os.name == "nt" else "gradlew")
    env = dict(os.environ, GLINT_BENCH="1")
    code = subprocess.call([gradle, "testReleaseUnitTest", "-PglintTest=1", "-q", "--rerun", "--tests", "com.osama.xtreamtv.MatchBenchTest.bench"], cwd=HERE, env=env)
    if not os.path.exists(report):
        sys.exit(f"The bench wrote no report (gradle exit {code}).")
    sys.stdout.write(io.open(report, encoding="utf-8").read())


if __name__ == "__main__":
    main()
