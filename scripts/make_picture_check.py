"""Makes the small test videos of the Picture check (app/src/main/res/raw/check_*.mp4).

Edge on this computer encodes them (WebCodecs, the exact video levels are given and read back), this script puts
them in MP4 files with exact sound (PCM). Nothing is downloaded. Run: python scripts/make_picture_check.py
"""
import http.server, json, math, os, shutil, struct, subprocess, sys, tempfile, threading, urllib.parse

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
EDGE = "C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe"
RATE = 24000


def box(kind, *parts):
    b = b"".join(parts)
    return struct.pack(">I", 8 + len(b)) + kind + b


def full(kind, flags, *parts):
    return box(kind, struct.pack(">I", flags), *parts)


MATRIX = struct.pack(">9i", 0x10000, 0, 0, 0, 0x10000, 0, 0, 0, 0x40000000)


def track(tid, handler, scale, dur, movie_dur, w, h, head, entry, stts, sizes, offsets, stsc, sync):
    tkhd = full(b"tkhd", 7, struct.pack(">IIIII", 0, 0, tid, 0, movie_dur), bytes(8),
                struct.pack(">hhhh", 0, 0, 0 if w else 0x100, 0), MATRIX, struct.pack(">II", w << 16, h << 16))
    mdhd = full(b"mdhd", 0, struct.pack(">IIIIHH", 0, 0, scale, dur, 0x55C4, 0))
    hdlr = full(b"hdlr", 0, struct.pack(">I", 0), handler, bytes(12), b"check\0")
    dinf = box(b"dinf", full(b"dref", 0, struct.pack(">I", 1), full(b"url ", 1)))
    tables = [full(b"stsd", 0, struct.pack(">I", 1), entry),
              full(b"stts", 0, struct.pack(">III", 1, *stts)),
              full(b"stsc", 0, struct.pack(">IIII", 1, 1, stsc, 1)),
              full(b"stsz", 0, sizes),
              full(b"stco", 0, struct.pack(">I", len(offsets)), *[struct.pack(">I", o) for o in offsets])]
    if sync:
        tables.append(full(b"stss", 0, struct.pack(">I", len(sync)), *[struct.pack(">I", s) for s in sync]))
    return box(b"trak", tkhd, box(b"mdia", mdhd, hdlr, box(b"minf", head, dinf, box(b"stbl", *tables))))


def sound(kind):
    """kind 1: one beep at second 1 of 2, one channel. kind 2: left, then right, of 4 seconds."""
    if kind == 1:
        n = 2 * RATE
        out = [0] * n
        for i in range(int(.08 * RATE)):
            out[RATE + i] = int(14000 * math.sin(2 * math.pi * 1000 * i / RATE))
        return 1, struct.pack("<%dh" % n, *out)
    n = 4 * RATE
    out = [0] * (2 * n)
    for ch, start in ((0, .25), (1, 2.25)):
        m = int(1.25 * RATE)
        for i in range(m):
            fade = min(1, i / 600, (m - i) / 600)
            out[2 * (int(start * RATE) + i) + ch] = int(9000 * fade * math.sin(2 * math.pi * (440 + 110 * ch) * i / RATE))
    return 2, struct.pack("<%dh" % (2 * n), *out)


def mp4(info, data):
    w, h, fps, meta = info["w"], info["h"], info["fps"], info["meta"]
    n = len(meta)
    scale, step = 24000, 24000 // fps
    movie = n * 1000 // fps
    colr = box(b"colr", b"nclx", struct.pack(">HHHB", 1, 1, 1, 0))
    avc1 = box(b"avc1", bytes(6), struct.pack(">H", 1), bytes(16), struct.pack(">HHIIIH", w, h, 0x480000, 0x480000, 0, 1), bytes(32),
               struct.pack(">Hh", 24, -1), box(b"avcC", bytes(info["avcc"])), colr)
    ftyp = box(b"ftyp", b"isom", struct.pack(">I", 512), b"isomiso2avc1mp41")
    pcm, ch = b"", 0
    if info["sound"]:
        ch, pcm = sound(info["sound"])
    frames = len(pcm) // (2 * ch) if ch else 0
    chunk = RATE // 2

    def moov(base):
        voff, o = [], base
        for m in meta:
            voff.append(o)
            o += m["n"]
        traks = [track(1, b"vide", scale, n * step, movie, w, h, full(b"vmhd", 1, bytes(8)), avc1, (n, step),
                       struct.pack(">II", 0, n) + b"".join(struct.pack(">I", m["n"]) for m in meta), voff, 1,
                       [i + 1 for i, m in enumerate(meta) if m["key"]])]
        if ch:
            sowt = box(b"sowt", bytes(6), struct.pack(">H", 1), bytes(8), struct.pack(">HHHHI", ch, 16, 0, 0, RATE << 16))
            aoff = [o + i * 2 * ch for i in range(0, frames, chunk)]
            traks.append(track(2, b"soun", RATE, frames, movie, 0, 0, full(b"smhd", 0, bytes(4)), sowt, (frames, 1),
                               struct.pack(">II", 2 * ch, frames), aoff, chunk, None))
        mvhd = full(b"mvhd", 0, struct.pack(">IIIIIH", 0, 0, 1000, movie, 0x10000, 0x100), bytes(10), MATRIX, bytes(24), struct.pack(">I", 3))
        return box(b"moov", mvhd, *traks)

    size = len(ftyp) + len(moov(0)) + 8
    return ftyp + moov(size) + box(b"mdat", data, pcm)


def main():
    tmp = tempfile.mkdtemp()
    shutil.copy(os.path.join(ROOT, "scripts", "picture_check", "make.html"), tmp)
    shutil.copy(os.path.join(ROOT, "app", "src", "main", "res", "font", "glint_sans_regular.ttf"), os.path.join(tmp, "font.ttf"))
    done = threading.Event()

    class Handler(http.server.SimpleHTTPRequestHandler):
        def __init__(self, *a):
            super().__init__(*a, directory=tmp)

        def do_POST(self):
            name = os.path.basename(urllib.parse.parse_qs(urllib.parse.urlparse(self.path).query)["n"][0])
            with open(os.path.join(tmp, name), "wb") as f:
                f.write(self.rfile.read(int(self.headers["content-length"])))
            self.send_response(200)
            self.end_headers()
            if name == "done":
                done.set()

        def log_message(self, *a):
            pass

    srv = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    p = subprocess.Popen([EDGE, "--headless=new", "--no-first-run", "--user-data-dir=" + os.path.join(tmp, "prof"),
                          "http://127.0.0.1:%d/make.html" % srv.server_address[1]])
    ok = done.wait(400)
    p.kill()
    if not ok:
        sys.exit("No answer from Edge")
    report = open(os.path.join(tmp, "done"), encoding="utf-8").read()
    print(report)
    if report.startswith("ERR"):
        sys.exit(1)
    raw = os.path.join(ROOT, "app", "src", "main", "res", "raw")
    os.makedirs(raw, exist_ok=True)
    for name in json.loads(report):
        info = json.load(open(os.path.join(tmp, name + ".json")))
        out = mp4(info, open(os.path.join(tmp, name + ".bin"), "rb").read())
        open(os.path.join(raw, "check_%s.mp4" % name), "wb").write(out)
        print(name, len(out))
    print("pictures:", tmp)


if __name__ == "__main__":
    main()
