"""The matching bench, "reading in advance" (plan y19): how many films must the library know
before a playlist is added, for most of that playlist's films to be in it already?

Asks TMDB which films and series are the best known of each year and of some languages (lists of
numbers only, kept in .uitest/bench/discover/), then counts, for each playlist's titles whose film
the provider itself names: is the film in the other playlist's films, or in the best known N?

The TMDB key is read from a file outside the project (GLINT_TMDB_KEY_FILE, default
~/glint-keys/tmdb.txt). It is never printed and never written anywhere.

    python scripts/bench_advance.py
"""
import concurrent.futures
import io
import json
import os
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

HERE = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
BENCH = os.path.join(HERE, ".uitest", "bench")
CACHE = os.path.join(BENCH, "discover")
LANGS = ["ar", "tr", "hi", "fr", "es", "ko", "ja", "ta", "te", "ml", "zh", "de", "it", "fa", "ur", "ru", "pt"]


def key():
    path = os.environ.get("GLINT_TMDB_KEY_FILE") or os.path.join(os.path.expanduser("~"), "glint-keys", "tmdb.txt")
    if not os.path.exists(path):
        sys.exit("No TMDB key file (expected ~/glint-keys/tmdb.txt).")
    k = io.open(path, encoding="utf-8-sig").read().strip()
    if not k:
        sys.exit("The TMDB key file is empty.")
    return k


def ask(k, path, params):
    """One question to TMDB; the answer as a dict, or None. Waits and retries on 429."""
    bearer = len(k) > 60  # a long key is the "read access token", a short one the "API key"
    q = dict(params)
    if not bearer:
        q["api_key"] = k
    url = "https://api.themoviedb.org/3" + path + "?" + urllib.parse.urlencode(q)
    for attempt in range(5):
        req = urllib.request.Request(url, headers={"Accept": "application/json", "User-Agent": "GlintBench/1"})
        if bearer:
            req.add_header("Authorization", "Bearer " + k)
        try:
            with urllib.request.urlopen(req, timeout=30) as r:
                return json.loads(r.read().decode("utf-8"))
        except urllib.error.HTTPError as e:
            if e.code == 429:
                time.sleep(2 + attempt * 2)
                continue
            if e.code == 401:
                raise SystemExit("TMDB did not accept the key (401).")
            return None
        except Exception:
            time.sleep(1 + attempt)
    return None


def listing(k, name, kind, params, pages):
    """The ids of one list, best known first; kept on disk."""
    path = os.path.join(CACHE, name + ".v3.json")
    if os.path.exists(path):
        return json.load(io.open(path, encoding="utf-8"))
    ids = []
    for page in range(1, pages + 1):
        p = dict(params)
        p["page"] = page
        p["include_adult"] = "false"
        a = ask(k, "/discover/" + kind, p)
        if not a:
            break
        # What the list itself says of each film: enough for a first try of the matching.
        for r in a.get("results", []):
            date = r.get("release_date") or r.get("first_air_date") or ""
            poster = r.get("poster_path") or ""
            ids.append([r["id"], r.get("title") or r.get("name") or "", r.get("original_title") or r.get("original_name") or "",
                        int(date[:4]) if date[:4].isdigit() else 0, poster.rsplit("/", 1)[-1].rsplit(".", 1)[0], r.get("original_language") or "", r.get("vote_count") or 0, r.get("vote_average") or 0])
        if page >= a.get("total_pages", 0):
            break
    json.dump(ids, io.open(path, "w", encoding="utf-8"))
    return ids


def gather(k):
    os.makedirs(CACHE, exist_ok=True)
    jobs = []
    # Deep for the recent years (most of a playlist's films are recent), shallower before.
    for y in range(1930, 2027):
        pages = 150 if y >= 2010 else 75 if y >= 2000 else 40 if y >= 1990 else 15 if y >= 1960 else 5
        jobs.append((f"movie-year-{y}-p{pages}", "movie", {"sort_by": "vote_count.desc", "primary_release_year": y}, pages))
    for y in range(1960, 2027):
        pages = 60 if y >= 2010 else 30 if y >= 2000 else 8
        jobs.append((f"tv-year-{y}-p{pages}", "tv", {"sort_by": "vote_count.desc", "first_air_date_year": y}, pages))
    for lang in LANGS:
        jobs.append((f"movie-lang-{lang}", "movie", {"sort_by": "vote_count.desc", "with_original_language": lang}, 150))
        jobs.append((f"tv-lang-{lang}", "tv", {"sort_by": "vote_count.desc", "with_original_language": lang}, 100))
    out = {}
    with concurrent.futures.ThreadPoolExecutor(max_workers=8) as pool:
        futures = {pool.submit(listing, k, name, kind, params, pages): name for name, kind, params, pages in jobs}
        for f in concurrent.futures.as_completed(futures):
            out[futures[f]] = f.result()
    return out


def write_lite(lists, per_year, per_lang):
    """advance.jsonl from the lists alone: each film's title, original title, year and main poster."""
    seen = set()
    n = 0
    with io.open(os.path.join(BENCH, "advance.jsonl"), "w", encoding="utf-8", newline="\n") as f:
        for name in sorted(lists):
            kind = "movie" if name.startswith("movie-") else "tv"
            top = per_year if "-year-" in name else per_lang
            for tid, title, original, year, poster, lang, votes, *rest in lists[name][:top]:
                ref = ("tmdb/movie/" if kind == "movie" else "tmdb/show/") + str(tid)
                if ref in seen:
                    continue
                seen.add(ref)
                names = [x for x in dict.fromkeys([title, original]) if x and len(x) >= 2]
                f.write(json.dumps({"ref": ref, "year": year, "lang": lang, "votes": votes, "names": names, "posters": [poster] if poster else [], "all": -1}, ensure_ascii=False) + "\n")
                n += 1
    print(f"advance.jsonl: {n} films from the lists (title, original title, year, main poster)")


def main():
    k = key()
    if ask(k, "/configuration", {}) is None:
        sys.exit("TMDB did not answer; check the internet and the key.")
    started = time.time()
    lists = gather(k)
    total = sum(len(v) for v in lists.values())
    if len(sys.argv) >= 2 and sys.argv[1] == "--ratings":
        # Each film's average score at TMDB (a provider's own rating is often a copy of it).
        seen = {}
        for name, entries in lists.items():
            kind = "tmdb/movie/" if name.startswith("movie-") else "tmdb/show/"
            for e in entries:
                if len(e) > 7 and e[7]:
                    seen[kind + str(e[0])] = e[7]
        with io.open(os.path.join(BENCH, "ratings.tsv"), "w", encoding="utf-8", newline=chr(10)) as f:
            for ref, avg in seen.items():
                f.write(ref + chr(9) + str(avg) + chr(10))
        print(f"ratings.tsv: {len(seen)} films")
        return
    if len(sys.argv) >= 4 and sys.argv[1] == "--lite":
        write_lite(lists, int(sys.argv[2]), int(sys.argv[3]))
        return
    print(f"lists read: {len(lists)}, {total} entries, {time.time() - started:.0f} s")

    truth = {}
    for line in io.open(os.path.join(BENCH, "truth.tsv"), encoding="utf-8"):
        pl, typ, tid, ref, how = (line.rstrip("\n").split("\t") + [""])[:5]
        truth.setdefault((pl, typ), []).append((ref, how))
    playlists = sorted({pl for pl, _ in truth})

    def ranked(kind, per_year, per_lang):
        s = set()
        for name, ids in lists.items():
            if name.startswith(kind + "-year-"):
                s.update(e[0] for e in ids[:per_year])
            elif name.startswith(kind + "-lang-"):
                s.update(e[0] for e in ids[:per_lang])
        return s

    for typ, kind, ref_kind in (("MOVIE", "movie", "tmdb/movie/"), ("SERIES", "tv", "tmdb/show/")):
        for b in playlists:
            asked = [r for r, how in truth.get((b, typ), []) if how == "ID" and r.startswith(ref_kind)]
            if not asked:
                continue
            others = set()
            for a in playlists:
                if a != b:
                    others.update(r for r, _ in truth.get((a, typ), []))
            base = sum(r in others for r in asked)
            print(f"\n{typ} of playlist {b[:8]} never seen: {len(asked)} titles with the provider's film number")
            print(f"   the other playlist alone knows the film of {100.0 * base / len(asked):.1f}%")
            for per_year, per_lang in ((200, 1000), (500, 3000), (1000, 3000), (1500, 3000), (2000, 3000), (3000, 3000)):
                known = {ref_kind + str(i) for i in ranked(kind, per_year, per_lang)}
                alone = sum(r in known for r in asked)
                both = sum((r in known) or (r in others) for r in asked)
                print(f"   best known {per_year:>3} of each year + {per_lang:>4} of each of {len(LANGS)} languages = {len(known):>6} films: "
                      f"alone {100.0 * alone / len(asked):5.1f}%, with the other playlist {100.0 * both / len(asked):5.1f}%")


if __name__ == "__main__":
    main()
