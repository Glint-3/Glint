"""The matching bench, "reading in advance", step 2: the best known films are read from TMDB on
this computer, as the library would read them: every name each is known by, its year, its main
poster. (Names and one poster only: a few kB a film. The full set of posters is asked for only
with --posters, which is about ten times the data.)

    python scripts/bench_read.py --year 200 --lang 1000 [--posters]

Reads the lists made by scripts/bench_advance.py, writes .uitest/bench/advance.jsonl (kept; a film
already there is not asked again). The TMDB key comes from a file outside the project and is
never printed.
"""
import argparse
import concurrent.futures
import gzip
import io
import json
import os
import sys
import threading
import time
import urllib.error
import urllib.parse
import urllib.request

HERE = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
BENCH = os.path.join(HERE, ".uitest", "bench")
CACHE = os.path.join(BENCH, "discover")
OUT = os.path.join(BENCH, "advance.jsonl")

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from bench_advance import key  # noqa: E402

received = 0
lock = threading.Lock()


def ask(k, path, params):
    global received
    q = dict(params)
    bearer = len(k) > 60
    if not bearer:
        q["api_key"] = k
    url = "https://api.themoviedb.org/3" + path + "?" + urllib.parse.urlencode(q)
    for attempt in range(6):
        req = urllib.request.Request(url, headers={"Accept": "application/json", "Accept-Encoding": "gzip", "User-Agent": "GlintBench/1"})
        if bearer:
            req.add_header("Authorization", "Bearer " + k)
        try:
            with urllib.request.urlopen(req, timeout=30) as r:
                raw = r.read()
                with lock:
                    received += len(raw)
                if r.headers.get("Content-Encoding") == "gzip":
                    raw = gzip.decompress(raw)
                return json.loads(raw.decode("utf-8"))
        except urllib.error.HTTPError as e:
            if e.code == 429:
                time.sleep(2 + attempt * 2)
                continue
            if e.code == 404:
                return {}
            if e.code == 401:
                raise SystemExit("TMDB did not accept the key (401).")
            return None
        except Exception:
            time.sleep(1 + attempt)
    return None


def read(k, kind, tid, posters):
    append = "translations,alternative_titles" + (",images" if posters else "")
    a = ask(k, f"/{kind}/{tid}", {"append_to_response": append})
    if a is None:
        return None
    ref = ("tmdb/movie/" if kind == "movie" else "tmdb/show/") + str(tid)
    if not a.get("id"):
        return {"ref": ref, "gone": 1}
    names = []

    def add(n):
        n = (n or "").strip()
        if len(n) >= 2 and n not in names:
            names.append(n)

    add(a.get("title")); add(a.get("name")); add(a.get("original_title")); add(a.get("original_name"))
    for t in (a.get("translations") or {}).get("translations", []):
        d = t.get("data") or {}
        add(d.get("title") or d.get("name"))
    alt = a.get("alternative_titles") or {}
    for t in (alt.get("titles") or []) + (alt.get("results") or []):
        add(t.get("title"))
    date = a.get("release_date") or a.get("first_air_date") or ""

    def file(p):
        return p.rsplit("/", 1)[-1].rsplit(".", 1)[0] if p else None

    files = [file(a.get("poster_path"))] if a.get("poster_path") else []
    if posters:
        for p in (a.get("images") or {}).get("posters", []):
            f = file(p.get("file_path"))
            if f and f not in files:
                files.append(f)
    return {"ref": ref, "year": int(date[:4]) if date[:4].isdigit() else 0, "lang": a.get("original_language") or "",
            "votes": a.get("vote_count") or 0, "pop": a.get("popularity") or 0, "names": names, "posters": files, "all": 1 if posters else 0}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--year", type=int, default=200, help="the best known N films of each year")
    ap.add_argument("--lang", type=int, default=1000, help="the best known N films of each language")
    ap.add_argument("--posters", action="store_true", help="every poster of each film too (much more data)")
    args = ap.parse_args()
    k = key()
    want = []
    seen = set()
    for name in sorted(x for x in os.listdir(CACHE) if x.endswith(".v3.json")):
        kind = "movie" if name.startswith("movie-") else "tv"
        n = args.year if "-year-" in name else args.lang
        for tid in (e[0] for e in json.load(io.open(os.path.join(CACHE, name), encoding="utf-8"))[:n]):
            if (kind, tid) not in seen:
                seen.add((kind, tid)); want.append((kind, tid))
    have = {}
    if os.path.exists(OUT):
        for line in io.open(OUT, encoding="utf-8"):
            o = json.loads(line)
            have[o["ref"]] = o.get("all", 0)
    todo = [(kind, tid) for kind, tid in want
            if have.get(("tmdb/movie/" if kind == "movie" else "tmdb/show/") + str(tid), -1) < (1 if args.posters else 0)]
    print(f"wanted {len(want)}, already read {len(want) - len(todo)}, to read {len(todo)}")
    started = time.time()
    done = 0
    with io.open(OUT, "a", encoding="utf-8", newline="\n") as f, concurrent.futures.ThreadPoolExecutor(max_workers=24) as pool:
        for r in pool.map(lambda j: read(k, j[0], j[1], args.posters), todo):
            if r is not None:
                f.write(json.dumps(r, ensure_ascii=False) + "\n")
            done += 1
            if done % 2000 == 0:
                print(f"   {done} read, {received / 1e6:.0f} MB received, {time.time() - started:.0f} s")
    print(f"read {done} in {time.time() - started:.0f} s, {received / 1e6:.0f} MB received")


if __name__ == "__main__":
    main()
