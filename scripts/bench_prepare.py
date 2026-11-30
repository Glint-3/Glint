"""The matching test bench, step 1: the library file copied from the TV becomes plain tables.

Reads  .uitest/bench/bench-library.db   (a library file: no personal data, playlists by fingerprint)
Writes .uitest/bench/truth.tsv          pl, type, id, ref, how   (how = ID: the provider's own film number)
       .uitest/bench/poster_clue.tsv    file, ref, sure
       .uitest/bench/name_clue.tsv      k, ref, year, sure
       .uitest/bench/works.tsv          ref, year, lang, name

Everything stays in .uitest/ (not in git). Then: python scripts/bench.py
"""
import io
import os
import sqlite3
import sys

HERE = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
BENCH = os.path.join(HERE, ".uitest", "bench")


def dump(db, name, sql):
    n = 0
    with io.open(os.path.join(BENCH, name), "w", encoding="utf-8", newline="\n") as f:
        for row in db.execute(sql):
            f.write("\t".join("" if v is None else str(v).replace("\t", " ").replace("\n", " ") for v in row) + "\n")
            n += 1
    print(f"{name}: {n}")


def main():
    path = os.path.join(BENCH, "bench-library.db")
    if not os.path.exists(path):
        sys.exit("No .uitest/bench/bench-library.db: export it from the TV first (the BENCH test broadcast).")
    db = sqlite3.connect(path)
    for table in ("store", "page_extras", "playlists", "picture_health"):
        left = db.execute(f"SELECT COUNT(*) FROM {table}").fetchone()[0]
        if left:
            sys.exit(f"The library file holds {left} rows in {table}: it is not a library file. Stopped.")
    dump(db, "truth.tsv", "SELECT pl, type, id, ref, COALESCE(how, '') FROM titles WHERE ref LIKE 'tmdb/%'")
    dump(db, "poster_clue.tsv", "SELECT file, ref, sure FROM poster_clue")
    dump(db, "name_clue.tsv", "SELECT k, ref, year, sure FROM name_clue")
    dump(db, "works.tsv", "SELECT ref, year, COALESCE(lang, ''), COALESCE(name, '') FROM works WHERE ref LIKE 'tmdb/%'")


if __name__ == "__main__":
    main()
