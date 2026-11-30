#!/usr/bin/env python3
"""
A very large, made-up playlist for the Glint tests on GitHub (account "big" in fake_xtream.py).

Everything here is invented and generated from a fixed seed, so every run gets exactly the same
playlist and the numbers of two runs can be compared. Nothing comes from a real provider.

What it holds (defaults; BIG_MOVIES / BIG_SERIES / BIG_SEED change them):
  - 20,500 movies and 7,200 series in 48 + 30 categories (English, Arabic and Turkish names,
    categories like "Action HD" and "Action 4K" next to "أفلام أكشن")
  - years 1960-2025, "added" / "last_modified" dates spread over five years
  - about 400 films and 120 series with several copies: the same name and year with a quality tag
    (1080p, 4K, CAM, HD, FHD, MULTI) and numbered prefixes ("007_", "04. ", "|EN| ")
  - a poster address for each title, drawn by the fake server itself (/bigimg/...), 1 in 30 missing
  - ids sometimes as text and sometimes as numbers, ratings as numbers, text, empty or null
  - get_series_info: 1 to 7 seasons of 4 to 26 episodes; every other series sends its episodes
    as a list of lists instead of an object keyed by season (both shapes exist in real panels)

    python3 qa/server/big_playlist.py          prints the counts (a quick check, no server)
"""
import json
import os
import random
import struct
import zlib

SEED = int(os.environ.get("BIG_SEED", "2026"))
MOVIES = int(os.environ.get("BIG_MOVIES", "20500"))
SERIES = int(os.environ.get("BIG_SERIES", "7200"))
NOW = 1_795_000_000          # a fixed "today" (Nov 2026), so dates never change between runs
YEAR_S = 365 * 86400

EN_A = ["Desert", "Storm", "Night", "Falcon", "City", "Ocean", "Shadow", "Golden", "Last", "Silent", "Red", "Iron",
        "Lost", "Hidden", "Winter", "Fire", "Broken", "Wild", "Dark", "Bright", "Frozen", "Burning", "Secret",
        "Eternal", "Blue", "Black", "White", "Crimson", "Northern", "Southern", "Distant", "Final", "First",
        "Midnight", "Morning", "Rising", "Falling", "Quiet", "Loud", "Little", "Great", "Old", "New", "Endless"]
EN_B = ["Road", "Kingdom", "River", "Mountain", "Heart", "Promise", "Journey", "Garden", "Empire", "Mission",
        "Signal", "Harbor", "Bridge", "Island", "Station", "Letter", "Hunter", "Witness", "Escape", "Return",
        "Legacy", "Horizon", "Planet", "Circle", "Code", "Storm", "Valley", "Castle", "Detective", "Stranger",
        "Soldier", "Dream", "Game", "Line", "Point", "Edge", "Shore", "Sky", "Machine", "Voyage"]
EN_C = ["", "", "", "", "", " II", " III", ": The Beginning", ": Part Two", " Returns", " Reloaded", " Rising",
        " of the North", " in Paris", ": Origins", " Forever"]
AR_A = ["رحلة", "ليلة", "البحر", "الصقر", "مدينة", "حكاية", "سر", "طريق", "بيت", "قلب", "زمن", "أرض", "نجم", "صوت"]
AR_B = ["الصحراء", "الرياض", "الأحمر", "الذهبي", "القمر", "الأمل", "الحب", "الغريب", "الشمال", "الأبطال", "النهار", "الماضي"]
TR_A = ["Aşk", "Kara", "Gece", "Yol", "Deniz", "Ateş", "Sessiz", "Kayıp", "Güneş", "Rüzgar", "Yıldız", "Şehir", "Dağ", "Gölge"]
TR_B = ["Sevda", "Masalı", "Yolcusu", "Kalbi", "Sırrı", "Çiçeği", "Hikayesi", "Günleri", "Kuşu", "İzleri", "Ödülü", "Şarkısı"]
GENRES = ["Action", "Comedy", "Drama", "Thriller", "Horror", "Romance", "Animation", "Documentary", "Crime",
          "Science Fiction", "Adventure", "Family", "Fantasy", "War", "History", "Music", "Mystery", "Western"]
QUALITY = ["1080p", "4K", "CAM", "HD", "FHD", "MULTI", "720p", "HDR"]
PREFIXES = ["007_", "04. ", "|EN| ", "12 - ", "VIP ", "001. ", "|AR| ", "EN - "]

VOD_CATS = ([(str(1000 + i), "%s %s" % (g, q)) for i, (g, q) in enumerate(
    [(g, q) for g in GENRES[:12] for q in ("HD", "4K")])] +
    [(str(1100 + i), n) for i, n in enumerate([
        "أفلام أكشن", "أفلام عربية", "أفلام كوميدية", "أفلام رعب", "أفلام مدبلجة", "أفلام هندية",
        "Türk Filmleri", "Yerli Dram", "Aksiyon Filmleri", "Komedi Filmleri", "Animasyon", "Belgesel",
        "New releases", "Cinema CAM", "Kids movies", "Classics 60s-80s", "Box office 2025", "Oscar winners",
        "Bollywood", "Korean cinema", "French cinema", "Marvel and DC", "Christmas", "Multi audio"])])
SERIES_CATS = ([(str(3000 + i), n) for i, n in enumerate([
    "Drama series", "Comedy series", "Crime series", "Kids series", "Anime", "Documentary series",
    "Netflix series", "Apple TV series", "HBO series", "Reality TV", "Sci-Fi series", "Mini series",
    "مسلسلات عربية", "مسلسلات رمضان 2025", "مسلسلات خليجية", "مسلسلات مصرية", "مسلسلات سورية", "مسلسلات تركية مدبلجة",
    "Türk Dizileri", "Yeni Diziler", "Tarihi Diziler", "Komedi Dizileri", "Polisiye", "Gençlik Dizileri",
    "Korean drama", "Indian series", "Spanish series", "British series", "Daily shows", "Classic TV"])])


def _title(rnd, n):
    """An invented name, in English (most), Arabic or Turkish."""
    pick = n % 20
    if pick in (3, 11, 17):
        return "%s %s" % (rnd.choice(AR_A), rnd.choice(AR_B))
    if pick in (5, 14):
        return "%s %s" % (rnd.choice(TR_A), rnd.choice(TR_B))
    return "%s %s%s" % (rnd.choice(EN_A), rnd.choice(EN_B), rnd.choice(EN_C))


def _rating(rnd):
    r = rnd.random()
    if r < 0.08:
        return None
    if r < 0.15:
        return ""
    if r < 0.2:
        return "0"
    v = round(rnd.uniform(3.5, 9.4), 1)
    return v if r < 0.6 else str(v)


def _img(public, kind, i, rnd):
    if rnd.random() < 1 / 30:
        return "" if rnd.random() < 0.5 else "%s/bigimg/missing_%d.png" % (public, i)  # none, or an address that 404s
    return "%s/bigimg/%s_%d.png" % (public, kind, i)


def movies(public):
    rnd = random.Random(SEED)
    out = []
    n = 0
    sid = 200000
    while len(out) < MOVIES:
        n += 1
        name = _title(rnd, n)
        year = rnd.randint(1960, 2025)
        cat_id, _ = VOD_CATS[rnd.randrange(len(VOD_CATS))]
        added = NOW - int(rnd.random() ** 2 * 5 * YEAR_S)
        copies = 1
        if n % 50 == 7:
            copies = rnd.choice([2, 2, 3, 4])     # about 400 films with several copies
        for c in range(copies):
            sid += 1
            shown = name
            if copies > 1:
                q = QUALITY[(n + c) % len(QUALITY)]
                shown = "%s (%d) %s" % (name, year, q) if c % 2 == 0 else "%s %s (%d)" % (name, q, year)
                if c == 2:
                    shown = PREFIXES[n % len(PREFIXES)] + shown
            elif n % 97 == 0:
                shown = PREFIXES[n % len(PREFIXES)] + name
            elif n % 6 == 0:
                shown = "%s (%d)" % (name, year)
            out.append({
                "num": len(out) + 1,
                "name": shown,
                "stream_type": "movie",
                "stream_id": sid if sid % 3 else str(sid),
                "stream_icon": _img(public, "m", sid, rnd),
                "rating": _rating(rnd),
                "rating_5based": 0,
                "added": str(added - c * 3600),
                "category_id": cat_id,
                "category_ids": [int(cat_id)] + ([int(VOD_CATS[n % len(VOD_CATS)][0])] if n % 9 == 0 else []),
                "container_extension": "mkv" if sid % 5 == 0 else "mp4",
                "custom_sid": None,
                "direct_source": "",
                "genre": ", ".join(sorted({GENRES[n % len(GENRES)], GENRES[(n * 7) % len(GENRES)]})),
                "year": str(year) if n % 4 else None,
            })
            if len(out) >= MOVIES:
                break
    return out


def series(public):
    rnd = random.Random(SEED + 1)
    out = []
    n = 0
    sid = 600000
    while len(out) < SERIES:
        n += 1
        name = _title(rnd, n + 3)
        year = rnd.randint(1985, 2025)
        cat_id, _ = SERIES_CATS[rnd.randrange(len(SERIES_CATS))]
        modified = NOW - int(rnd.random() ** 3 * 4 * YEAR_S)
        copies = rnd.choice([2, 3]) if n % 60 == 11 else 1   # about 120 series with several copies
        for c in range(copies):
            sid += 1
            shown = name if copies == 1 else ("%s (%d) %s" % (name, year, QUALITY[(n + c) % len(QUALITY)]) if c else "%s (%d)" % (name, year))
            if c == 2:
                shown = PREFIXES[n % len(PREFIXES)] + shown
            out.append({
                "num": len(out) + 1,
                "name": shown,
                "series_id": sid if sid % 4 else str(sid),
                "cover": _img(public, "s", sid, rnd),
                "plot": "An invented series used by the tests.",
                "cast": "Actor One, Actor Two",
                "director": "Director",
                "genre": GENRES[n % len(GENRES)],
                "releaseDate": "%d-%02d-01" % (year, 1 + n % 12) if n % 5 else None,
                "last_modified": str(modified - c * 600),
                "rating": _rating(rnd),
                "backdrop_path": [],
                "youtube_trailer": "",
                "category_id": cat_id,
                "category_ids": [int(cat_id)],
            })
            if len(out) >= SERIES:
                break
    return out


def series_info(public, series_id):
    """Seasons and episodes of one series: the same for the same id on every run."""
    sid = int(series_id)
    rnd = random.Random(SEED * 1000003 + sid)
    seasons = 1 + rnd.randrange(7)
    per = 4 + rnd.randrange(23)
    eps = {}
    eid = sid * 100
    for s in range(1, seasons + 1):
        eps[str(s)] = []
        for e in range(1, per + 1):
            eid += 1
            eps[str(s)].append({
                "id": str(eid), "episode_num": e if e % 7 else str(e), "season": s,
                "title": "S%02dE%02d - Episode %d" % (s, e, e) if e % 5 else "S%02dE%02d - حلقة %d" % (s, e, e),
                "container_extension": "mp4", "added": str(NOW - (seasons - s) * 90 * 86400 - (per - e) * 86400),
                "info": {"plot": "An invented episode.", "duration": "00:42:00", "duration_secs": 2520,
                         "movie_image": "%s/bigimg/e_%d.png" % (public, eid) if e % 3 else ""},
            })
    info = {"name": "Series %d" % sid, "cover": "%s/bigimg/s_%d.png" % (public, sid), "plot": "An invented series used by the tests.",
            "cast": "Actor One, Actor Two", "director": "Director", "genre": GENRES[sid % len(GENRES)],
            "releaseDate": "2019-03-01", "rating": "7.6", "backdrop_path": [], "youtube_trailer": ""}
    return {"seasons": [{"season_number": int(k), "name": "Season " + k, "episode_count": len(v)} for k, v in eps.items()],
            "info": info, "episodes": list(eps.values()) if sid % 2 == 0 else eps}


def vod_info(public, vod_id):
    vid = int(vod_id)
    rnd = random.Random(SEED * 7 + vid)
    return {"info": {"movie_image": "%s/bigimg/m_%d.png" % (public, vid), "cover_big": "%s/bigimg/m_%d.png" % (public, vid),
                     "backdrop_path": [], "plot": "An invented film used by the tests.", "cast": "Actor One, Actor Two",
                     "director": "Director", "genre": GENRES[vid % len(GENRES)], "releasedate": "%d-06-01" % rnd.randint(1960, 2025),
                     "duration": "01:%02d:00" % rnd.randint(20, 59), "rating": str(round(rnd.uniform(4, 9), 1)), "youtube_trailer": ""},
            "movie_data": {"stream_id": vid, "name": "Movie %d" % vid, "container_extension": "mp4"}}


def poster(name, w=160, h=240):
    """A small picture for one title: a two-colour gradient picked from its name (always the same)."""
    n = zlib.crc32(name.encode())
    a, b, c = 40 + (n & 127), 40 + ((n >> 8) & 127), 40 + ((n >> 16) & 127)
    line = bytearray()
    rows = []
    for y in range(h):
        t = y * 255 // h
        line = bytes(((a * (255 - t) + b * t) // 255, (b * (255 - t) + c * t) // 255, (c * (255 - t) + a * t) // 255)) * w
        rows.append(b"\0" + line)

    def chunk(kind, data):
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(b"".join(rows), 6)) + chunk(b"IEND", b""))


def counts(mv, sr):
    """What the playlist holds, for the quick check and the job's summary."""
    def base(name):
        import re
        s = re.sub(r"^(\d+[._ -]+|\|\w+\| |VIP |EN - )", "", name)
        s = re.sub(r"\s*\(\d{4}\)\s*", " ", s)
        s = re.sub(r"\s(%s)\b" % "|".join(QUALITY), "", s)
        return s.strip()
    groups = {}
    for m in mv:
        groups.setdefault(base(m["name"]), []).append(m)
    arabic = sum(1 for m in mv if any("؀" <= ch <= "ۿ" for ch in m["name"]))
    turkish = sum(1 for m in mv if any(ch in "şğıİçöüŞĞÇÖÜ" for ch in m["name"]))
    tagged = sum(1 for m in mv if any(q in m["name"] for q in QUALITY))
    return {"movies": len(mv), "series": len(sr), "vod_categories": len(VOD_CATS), "series_categories": len(SERIES_CATS),
            "movie_copies_with_quality_tag": tagged, "arabic_movie_names": arabic, "turkish_movie_names": turkish}


if __name__ == "__main__":
    mv, sr = movies("http://x"), series("http://x")
    print(json.dumps(counts(mv, sr), indent=1))
