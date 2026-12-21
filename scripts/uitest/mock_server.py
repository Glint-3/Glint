#!/usr/bin/env python3
"""Fake Xtream Codes server for the screen tests: instant, always the same data, no real account.

The account here is fake and only exists on this machine. Posters are generated locally, so every
screen looks the same on every run. Video is the small test clip in qa/server/media.
"""
import json
import os
import struct
import sys
import zlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse

USER, PASS = "uitest", "uitest"
PORT = 8090
MP4 = "https://filesamples.com/samples/video/mp4/sample_640x360.mp4"
EXPIRES = 1830000000  # Fixed, so the expiry line never changes between runs.
BASE = f"http://127.0.0.1:{PORT}"
HLS_DIR = os.path.join(os.path.dirname(__file__), "..", "..", "qa", "server", "media", "hls")
VIDEO = os.path.join(os.path.dirname(__file__), "..", "..", "qa", "server", "media", "movie.mp4")


def img(seed):
    return f"{BASE}/img/{seed}.png"


LONG = "A Very Long Title That Has To Be Cut Off Somewhere On The Card"
# MOCK_BIG: as many items as a real playlist, so counts on Home are as wide as on a real TV.
BIG = bool(os.environ.get("MOCK_BIG"))
live_cats = [{"category_id": str(i), "category_name": f"Live group {i}"} for i in range(1, 15)]
live = [{"num": i + 1, "name": LONG if i == 3 else f"Channel {i + 1}", "stream_type": "live", "stream_id": 100 + i,
         "stream_icon": img(f"ch{i % 7}"), "category_id": str(i % 14 + 1)} for i in range(5537 if BIG else 140)]
vod_cats = [{"category_id": str(i), "category_name": f"Movie group {i}"} for i in range(20, 34)]
vod = [{"num": i, "name": LONG if i == 2 else f"Movie {i}", "stream_type": "movie", "stream_id": str(500 + i),
        "stream_icon": img(f"mv{i % 11}"), "rating": str(5 + i % 5), "category_id": str(20 + i % 14),
        "added": str(1800000000 - i), "container_extension": "mp4"} for i in range(21790 if BIG else 280)]
series_cats = [{"category_id": str(i), "category_name": f"Series group {i}"} for i in range(40, 50)]
series = [{"num": i, "name": LONG if i == 1 else f"Show {i}", "series_id": 900 + i, "cover": img(f"sr{i % 9}"),
           "rating": "8", "category_id": str(40 + i % 10), "last_modified": str(1800000000 - i * 7)}
          for i in range(6525 if BIG else 120)]


# "/new/901" on this server gives series 901 one more episode from then on: a provider adding a new one.
came = set()


def with_new(sid, seasons):
    if sid not in came:
        return seasons
    last = max(seasons, key=int)
    row = dict(seasons[last][-1])
    row["episode_num"] = int(row["episode_num"]) + 1
    row["id"] = str(int(row["id"]) + 5000000)
    row["title"] = f"Episode {row['episode_num']}"
    return {**seasons, last: seasons[last] + [row]}


def episodes(sid):
    if BIG:
        # Like the longest real series (daily shows): one season of 300 episodes, each with its own still.
        return {"1": [{"id": str(sid * 1000 + e), "episode_num": e, "title": f"Episode {e}",
                       "container_extension": "mp4", "season": 1,
                       "info": {"plot": "Something happens.", "duration": "00:42:00",
                                "movie_image": img(f"ep{sid}_{e}")}} for e in range(1, 301)]}
    return {str(s): [{"id": str(sid * 100 + s * 10 + e), "episode_num": e, "title": f"Episode {e}",
                      "container_extension": "mp4", "season": s,
                      "info": {"plot": "Something happens.", "duration": "00:42:00"}} for e in range(1, 13)]
            for s in range(1, 9)}


# A made-up family library's catch-up (21 Dec): 128 small files, as the real one has, to check that a TV used in short
# sessions, or only for watching, still gets all of it. No real title, nothing signed; the app's test builds only.
steps = {}
pack = {"n": 0}


def make_steps():
    import gzip, hashlib, random
    if steps:
        return
    r = random.Random(7)
    for n in range(128):
        lines = []
        for k in range(170):
            i = r.randrange(280)
            lines.append(json.dumps({"card": {"id": f"m{900000 + n * 1000 + k}", "n": [f"Movie {i}" if k % 5 == 0 else f"Unknown {n} {k}"], "y": 1950 + r.randrange(75),
                                              "o": "%0600x" % r.getrandbits(2400)}}))
        data = gzip.compress("\n".join(lines).encode(), mtime=0)
        steps[n] = (data, hashlib.sha256(data).hexdigest())


# A made-up family dashboard (21 Dec): takes a TV's reports and answers with the switches and the request set on it
# ("/dash?set=light_mode,pause_background&ask=a1"); "/dash" alone says what came. The words are those agreed with the
# family library (keeper/FORMAT.md). Test builds only.
dash = {"set": [], "ask": None, "seen": [], "full": []}


def long_film():
    """The eight test segments again and again: a film of about 40 minutes."""
    import re
    text = open(os.path.join(HLS_DIR, "full.m3u8"), encoding="utf-8").read()
    segs = re.findall(r"#EXTINF:([\d.]+),[^\n]*\n([^#\s]+)", text)
    secs = sum(float(d) for d, _ in segs)
    out = ["#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:12", "#EXT-X-PLAYLIST-TYPE:VOD"]
    for _ in range(int(2400 / max(secs, 1)) + 1):
        out.append("#EXT-X-DISCONTINUITY")
        for d, name in segs:
            out += [f"#EXTINF:{d},", f"{BASE}/hls/{name}"]
    return "\n".join(out + ["#EXT-X-ENDLIST", ""])


def poster(seed):
    """A small, fixed gradient picture for this seed."""
    w, h = 120, 180
    n = zlib.crc32(seed.encode())
    a, b, c = n & 255, (n >> 8) & 255, (n >> 16) & 255
    rows = b"".join(b"\0" + bytes((a * y // h) if i % 3 == 0 else (b * (h - y) // h) if i % 3 == 1 else c for i in range(w * 3))
                    for y in range(h))
    def chunk(kind, data):
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(rows, 1)) + chunk(b"IEND", b""))


class Handler(BaseHTTPRequestHandler):
    def send_body(self, body, kind):
        self.send_response(200)
        self.send_header("Content-Type", kind)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def send_json(self, obj):
        self.send_body(json.dumps(obj).encode(), "application/json")

    def send_hls(self, name):
        """A 10 minute stream with two audio tracks and two subtitle tracks (MOCK_TRACKS)."""
        base = f"{BASE}/hls/"
        text = None
        if name == "master.m3u8":
            text = ("#EXTM3U\n"
                    f'#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",NAME="English",LANGUAGE="en",DEFAULT=YES,AUTOSELECT=YES,URI="{base}video.m3u8"\n'
                    f'#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",NAME="Arabic",LANGUAGE="ar",AUTOSELECT=YES,URI="{base}video.m3u8"\n'
                    f'#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="s",NAME="English",LANGUAGE="en",AUTOSELECT=YES,URI="{base}subs_en.m3u8"\n'
                    f'#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="s",NAME="Arabic",LANGUAGE="ar",AUTOSELECT=YES,URI="{base}subs_ar.m3u8"\n'
                    f'#EXT-X-STREAM-INF:BANDWIDTH=800000,AUDIO="a",SUBTITLES="s"\n{base}video.m3u8\n')
        elif name == "video.m3u8":
            segments = sorted(f for f in os.listdir(HLS_DIR) if f.endswith(".ts"))
            lines = ["#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:4", "#EXT-X-MEDIA-SEQUENCE:0", "#EXT-X-PLAYLIST-TYPE:VOD"]
            for i in range(150):
                if i and i % len(segments) == 0:
                    lines.append("#EXT-X-DISCONTINUITY")
                lines += ["#EXTINF:4.0,", base + segments[i % len(segments)]]
            text = "\n".join(lines + ["#EXT-X-ENDLIST", ""])
        elif name.startswith("subs_") and name.endswith(".m3u8"):
            text = ("#EXTM3U\n#EXT-X-TARGETDURATION:600\n#EXT-X-MEDIA-SEQUENCE:0\n#EXT-X-PLAYLIST-TYPE:VOD\n"
                    f"#EXTINF:600.0,\n{base}{name[:-5]}.vtt\n#EXT-X-ENDLIST\n")
        elif name.endswith(".vtt"):
            word = "ENGLISH TEST SUBTITLE" if "en" in name else "ARABIC TEST SUBTITLE"
            text = "WEBVTT\n\n00:00:00.000 --> 00:10:00.000\n" + word + "\n"
            return self.send_body(text.encode(), "text/vtt")
        if text is not None:
            return self.send_body(text.encode(), "application/vnd.apple.mpegurl")
        with open(os.path.join(HLS_DIR, os.path.basename(name)), "rb") as f:
            return self.send_body(f.read(), "video/mp2t")

    def do_POST(self):
        u = urlparse(self.path)
        body = self.rfile.read(int(self.headers.get("Content-Length", "0")))
        if u.query == "full=1":
            import gzip
            ask = self.headers.get("X-Glint-Ask", "")
            detailed = any(s["name"] == "detailed_reports" for s in dash["set"])
            if not (ask == dash["ask"] or ask == "update" or (ask == "daily" and detailed)):
                self.send_response(409); self.send_header("Content-Length", "0"); return self.end_headers()
            dash["full"].append({"ask": ask, "app": self.headers.get("X-Glint-App"), "packed": len(body), "text": gzip.decompress(body).decode()})
            if ask == dash["ask"]:
                dash["ask"] = None
            return self.send_body(b"ok", "text/plain")
        o = json.loads(body or b"{}")
        dash["seen"].append({k: o.get(k) for k in ("kind", "day", "counts", "health", "sw", "setup", "sd", "so") if k in o} | {"app": o.get("app") or (o.get("tv") or {}).get("app")})
        if "sw" not in o:
            return self.send_body(b"ok", "text/plain")
        self.send_json({"ok": True, "set": dash["set"], "ask": dash["ask"]})

    def do_GET(self):
        u = urlparse(self.path)
        q = {k: v[0] for k, v in parse_qs(u.query).items()}
        parts = u.path.strip("/").split("/")
        if parts[0] == "img" and len(parts) == 2:
            # MOCK_IMG_DELAY: seconds per poster, like a real server over the internet.
            __import__("time").sleep(float(os.environ.get("MOCK_IMG_DELAY") or 0))
            return self.send_body(poster(parts[1]), "image/png")
        if parts[0] == "hls":
            return self.send_hls(parts[1])
        if parts[0] == "dash":
            q = {k: v[0] for k, v in parse_qs(u.query, keep_blank_values=True).items()}
            if "set" in q:
                dash["set"] = [{"name": n} for n in q["set"].split(",") if n]
            if "ask" in q:
                dash["ask"] = q["ask"] or None
            if "forget" in q:
                dash["seen"], dash["full"] = [], []
            return self.send_json({"set": dash["set"], "ask": dash["ask"], "seen": dash["seen"],
                                   "full": [{k: v for k, v in f.items() if k != "text"} for f in dash["full"]]})
        if parts[0] == "dash-full":
            return self.send_body((dash["full"][-1]["text"] if dash["full"] else "").encode(), "text/plain; charset=utf-8")
        if parts[0] == "steps.json":
            make_steps()
            # Packed again under a new day at every ask, as the real one is every day: the old paths are gone.
            pack["n"] += 1
            return self.send_json([{"path": f"updates/delta/2027-01-{pack['n']:02d}/{k}.gz", "size": len(d), "sha": h} for k, (d, h) in steps.items()])
        if parts[0] == "lib" and len(parts) > 3:
            make_steps()
            here = parts[-2] == f"2027-01-{pack['n']:02d}"
            got = steps.get(int(parts[-1].split(".")[0])) if here else None
            if got:
                return self.send_body(got[0], "application/octet-stream")
            self.send_response(404)
            return self.end_headers()
        if parts[0] in ("movie", "series") and len(parts) == 4 and os.environ.get("MOCK_LONG"):
            return self.send_body(long_film().encode(), "application/vnd.apple.mpegurl")
        if parts[0] == "new" and len(parts) == 2 and parts[1].isdigit():
            came.add(int(parts[1]))
            return self.send_json({"new": sorted(came)})
        if parts[0] in ("movie", "series") and len(parts) == 4 and os.environ.get("MOCK_TRACKS"):
            return self.send_hls("video.m3u8" if os.environ["MOCK_TRACKS"] == "plain" else "master.m3u8")
        if parts[0] in ("live", "movie", "series") and len(parts) == 4:
            if os.path.exists(VIDEO):
                with open(VIDEO, "rb") as f:
                    return self.send_body(f.read(), "video/mp4")
            self.send_response(302)
            self.send_header("Location", MP4)
            self.end_headers()
            return
        if u.path != "/player_api.php":
            self.send_response(404)
            self.end_headers()
            return
        if q.get("username") != USER or q.get("password") != PASS:
            return self.send_json({"user_info": {"auth": 0}})
        action = q.get("action")
        cat = q.get("category_id")
        def filtered(items):
            return [x for x in items if cat is None or str(x["category_id"]) == cat]
        if action is None:
            return self.send_json({"user_info": {"username": USER, "auth": 1, "status": "Active", "exp_date": str(EXPIRES),
                                                 "max_connections": "1", "active_cons": "0",
                                                 "allowed_output_formats": ["m3u8", "ts"]},
                                   "server_info": {"url": "127.0.0.1", "port": str(PORT)}})
        tables = {"get_live_categories": live_cats, "get_vod_categories": vod_cats, "get_series_categories": series_cats}
        if action in tables:
            return self.send_json(tables[action])
        lists = {"get_live_streams": live, "get_vod_streams": vod, "get_series": series}
        if action in lists:
            return self.send_json(filtered(lists[action]))
        if action == "get_vod_info":
            return self.send_json({"info": {"plot": "A test movie plot.", "rating": "7.5", "genre": "Action",
                                            "releasedate": "2021-05-01", "duration": "01:40:00",
                                            "director": "Someone", "cast": "A, B, C"},
                                   "movie_data": {"stream_id": q.get("vod_id"), "name": "Movie",
                                                  "container_extension": "mp4"}})
        if action == "get_series_info":
            return self.send_json({"info": {"plot": "A test series.", "genre": "Drama", "rating": "8"},
                                   "episodes": with_new(int(q.get("series_id", "0")), episodes(int(q.get("series_id", "0"))))})
        self.send_json({"epg_listings": []} if action == "get_short_epg" else [])

    def log_message(self, fmt, *args):
        pass


def serve():
    return ThreadingHTTPServer(("127.0.0.1", PORT), Handler)


if __name__ == "__main__":
    print(f"Fake Xtream server on {BASE}", file=sys.stderr)
    serve().serve_forever()
