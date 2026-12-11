"""The films read in advance, as a library file the TV takes in (plan y19).

Reads  .uitest/bench/pack-names.tsv, pack-posters.tsv   (written by MatchBenchTest.pack with the app's own name rule)
       .uitest/bench/bench-library.db                   (only for the library's table layout and its two "what am I" lines)
Writes .uitest/bench/library-to-add.glintlib            (a library file holding clues only: no titles, no personal data)

    python scripts/advance_pack.py
"""
import io
import os
import sqlite3
import subprocess
import sys
import time

HERE = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
BENCH = os.path.join(HERE, ".uitest", "bench")


def main():
    gradle = os.path.join(HERE, "gradlew.bat" if os.name == "nt" else "gradlew")
    subprocess.check_call([gradle, "testReleaseUnitTest", "-PglintTest=1", "-q", "--rerun", "--tests", "com.osama.xtreamtv.MatchBenchTest.pack"], cwd=HERE, env=dict(os.environ, GLINT_BENCH="1"))
    out = os.path.join(BENCH, "library-to-add.glintlib")
    if os.path.exists(out):
        os.remove(out)
    src = sqlite3.connect(os.path.join(BENCH, "bench-library.db"))
    db = sqlite3.connect(out)
    # The same tables as any library file, empty: only the clues are filled.
    for (sql,) in src.execute("SELECT sql FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' AND name != 'android_metadata'"):
        db.execute(sql)
    # The film's average score beside each name (library version 15), when the layout copied is older.
    if "rating" not in [r[1] for r in db.execute("PRAGMA table_info(name_clue)")]:
        db.execute("ALTER TABLE name_clue ADD COLUMN rating INTEGER NOT NULL DEFAULT 0")
    for k, v in src.execute("SELECT k, v FROM meta WHERE k IN ('library', 'schema')"):
        db.execute("INSERT OR REPLACE INTO meta (k, v) VALUES (?, ?)", (k, v))
    db.execute("INSERT OR REPLACE INTO meta (k, v) VALUES ('made_at', ?)", (str(int(time.time() * 1000)),))
    db.execute("PRAGMA user_version = %d" % src.execute("PRAGMA user_version").fetchone()[0])
    names = 0
    with io.open(os.path.join(BENCH, "pack-names.tsv"), encoding="utf-8") as f:
        rows = (line.rstrip("\n").split("\t") for line in f if line.strip())
        for k, ref, year, sure, rating in rows:
            db.execute("INSERT OR IGNORE INTO name_clue (k, ref, year, sure, rating) VALUES (?, ?, ?, ?, ?)", (k, ref, int(year), int(sure), int(rating)))
            names += 1
    posters = 0
    with io.open(os.path.join(BENCH, "pack-posters.tsv"), encoding="utf-8") as f:
        for line in f:
            if not line.strip():
                continue
            file, ref, sure = line.rstrip("\n").split("\t")
            db.execute("INSERT OR IGNORE INTO poster_clue (file, ref, sure) VALUES (?, ?, ?)", (file, ref, int(sure)))
            posters += 1
    db.commit()
    db.execute("VACUUM")
    db.close()
    print(f"library-to-add.glintlib: {names} names, {posters} posters, {os.path.getsize(out) / 1e6:.1f} MB")


if __name__ == "__main__":
    main()
