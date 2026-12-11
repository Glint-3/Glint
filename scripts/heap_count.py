#!/usr/bin/env python3
"""Counts what is in a memory picture of the Glint test app, by kind of object.

    adb shell am broadcast -a com.osama.xtreamtv.glinttest.HEAP      (wait for GlintData "heap done")
    adb pull /sdcard/Android/data/com.osama.xtreamtv.glinttest/files/glint.hprof <folder outside the project>
    python scripts/heap_count.py <that file> [how many lines]

Prints counts and sizes by class only, never the contents: the file itself holds names and logins,
so keep it outside the project and delete it (and the copy on the device) when done.
"""
import mmap
import struct
import sys
from collections import defaultdict

SIZES = {2: None, 4: 1, 5: 2, 6: 4, 7: 8, 8: 1, 9: 2, 10: 4, 11: 8}
PRIM = {4: "boolean[]", 5: "char[]", 6: "float[]", 7: "double[]", 8: "byte[]", 9: "short[]", 10: "int[]", 11: "long[]"}


def main():
    path = sys.argv[1]
    top = int(sys.argv[2]) if len(sys.argv) > 2 else 45
    f = open(path, "rb")
    m = mmap.mmap(f.fileno(), 0, access=mmap.ACCESS_READ)
    p = m.find(b"\0") + 1
    ids = struct.unpack_from(">I", m, p)[0]
    p += 12
    idf = ">I" if ids == 4 else ">Q"
    SIZES[2] = ids
    strings, class_name, inst_size = {}, {}, {}
    count, size = defaultdict(int), defaultdict(int)
    arr_by_len = defaultdict(lambda: [0, 0])  # byte[]/char[] in buckets
    end = len(m)

    def rid(q):
        return struct.unpack_from(idf, m, q)[0]

    while p < end:
        tag = m[p]
        ln = struct.unpack_from(">I", m, p + 5)[0]
        body = p + 9
        if tag == 0x01:
            strings[rid(body)] = bytes(m[body + ids:body + ln])
        elif tag == 0x02:
            class_name[rid(body + 4)] = rid(body + 4 + ids + 4)
        elif tag in (0x0C, 0x1C):
            q, stop = body, body + ln
            while q < stop:
                t = m[q]
                q += 1
                if t in (0xFF, 0x05, 0x07, 0x89, 0x8A, 0x8B, 0x8D, 0x90):
                    q += ids
                elif t == 0x01:
                    q += 2 * ids
                elif t in (0x02, 0x03, 0x08, 0x8E):
                    q += ids + 8
                elif t in (0x04, 0x06):
                    q += ids + 4
                elif t == 0xFE:
                    q += 4 + ids
                elif t == 0x20:
                    cid = rid(q)
                    q += ids + 4 + 6 * ids
                    inst_size[cid] = struct.unpack_from(">I", m, q)[0]
                    q += 4
                    n = struct.unpack_from(">H", m, q)[0]
                    q += 2
                    for _ in range(n):
                        q += 2
                        q += 1 + SIZES[m[q]]
                    n = struct.unpack_from(">H", m, q)[0]
                    q += 2
                    for _ in range(n):
                        q += ids
                        q += 1 + SIZES[m[q]]
                    n = struct.unpack_from(">H", m, q)[0]
                    q += 2 + n * (ids + 1)
                elif t == 0x21:
                    cid = rid(q + ids + 4)
                    nb = struct.unpack_from(">I", m, q + 2 * ids + 4)[0]
                    count[cid] += 1
                    size[cid] += nb + 8
                    q += 2 * ids + 8 + nb
                elif t == 0x22:
                    n = struct.unpack_from(">I", m, q + ids + 4)[0]
                    cid = rid(q + ids + 8)
                    count[cid] += 1
                    size[cid] += 16 + n * ids
                    q += 2 * ids + 8 + n * ids
                elif t == 0x23:
                    n = struct.unpack_from(">I", m, q + ids + 4)[0]
                    et = m[q + ids + 8]
                    b = 16 + n * SIZES[et]
                    count[PRIM[et]] += 1
                    size[PRIM[et]] += b
                    if et in (5, 8):
                        bucket = "under 64" if n < 64 else "64 to 255" if n < 256 else "256 to 4095" if n < 4096 else "4 KB to 1 MB" if n < 1 << 20 else "over 1 MB"
                        arr_by_len[(PRIM[et], bucket)][0] += 1
                        arr_by_len[(PRIM[et], bucket)][1] += b
                    q += ids + 9 + n * SIZES[et]
                elif t == 0xC3:
                    q += ids + 9
                else:
                    sys.exit("unknown part 0x%02x at %d" % (t, q))
        p = body + ln

    def name(k):
        if isinstance(k, str):
            return k
        return strings.get(class_name.get(k), b"?").decode("utf-8", "replace")

    total = sum(size.values())
    print("Total counted: %.1f MB in %d objects" % (total / 1048576, sum(count.values())))
    print("%10s %10s  %s" % ("MB", "objects", "kind"))
    for k, b in sorted(size.items(), key=lambda kv: -kv[1])[:top]:
        print("%10.2f %10d  %s" % (b / 1048576, count[k], name(k)))
    print("\nText and byte arrays by length:")
    for (kind, bucket), (n, b) in sorted(arr_by_len.items(), key=lambda kv: -kv[1][1]):
        print("%10.2f %10d  %s, %s" % (b / 1048576, n, kind, bucket))
    ours = [(b, k) for k, b in size.items() if name(k).startswith("com.osama.")]
    print("\nGlint's own classes:")
    for b, k in sorted(ours, reverse=True)[:25]:
        print("%10.2f %10d  %s" % (b / 1048576, count[k], name(k)))


if __name__ == "__main__":
    main()
