#!/usr/bin/env python3
"""Glint Movies and Series pages with the remote keys, on any playlist (no genres needed).

    python scripts/uitest/glint_pages_check.py movies [serial]
    python scripts/uitest/glint_pages_check.py series [serial]

Written for GitHub (the Android TV emulator and the fake server's "big" playlist: 20,500 movies,
7,200 series), and it works on the owner's TV too. glint_catalog_check.py is the longer Movies walk
that needs genres (the owner's playlist with scores).

The walk, each line one PASS / FAIL:
  open        the page opens from Home's tile with the highlight on the first row
  along       Right along the first row and Left back to the same poster
  menu-out    the quick menu (INFO) away from "All ...": no Sort or Filter in it
  down        Down row by row to the "All movies" / "All series" section
  menu-in     the quick menu inside the section: Sort and Filter first; OK on Sort steps the order
              with the menu open (Recently added, Release date, Best rated, A to Z); Left closes it
  letters     Right at the end of a row: the letters strip, the sets, OK on a letter starts there
  sort        the section's own line: Sort steps through the orders, Right to Filter
  filter      the Filter panel: opens on the right, sections and choices, Back closes it
  back        Back level by level: deep in the section, its start, the page's first row, Home
  exit        on Home's first row Back says "Press Back again to exit" and stays on Home
  saved       after a restart the page opens with last time's rows at once (before the lists are read);
              today's rows then join, and the highlight stays on its card

After every key the same three looks (the UI/UX rules):
  - the highlight is on something you can see (not nothing, not off the screen)
  - no empty row on screen
  - the app is still in front (Back never leaves the app from inside a page)
A look that fails is one FAIL line, with a picture when GLINT_OUT is set.
GLINT_CHECK_SLOW=2 doubles every wait (the emulator draws slowly).
"""
import os
import re
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import glint_home_check as g  # noqa: E402  (adb, keys, Screen, cold_start, front)

KIND = next((a for a in sys.argv[1:] if a in ("movies", "series")), "movies")
g.serial = next((a for a in sys.argv[1:] if a not in ("movies", "series") and not a.startswith("--")), None)
TILE = "tile_" + KIND
ALL = "All movies" if KIND == "movies" else "All series"
OUT = os.environ.get("GLINT_OUT") or os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", ".uitest", "reports")
os.makedirs(OUT, exist_ok=True)
SLOW = g.SLOW
results = []
looks_failed = []
# The section's Sort button says the order alone (owner, 25 Nov: a calmer line).
ORDERS = ["A to Z", "Recently added", "Release date", "Best rated"]
SECTIONS = ["Watched", "Genre", "Year", "IMDb", "Tomatoes", "Awards", "Length"]


def report(ok, text):
    results.append(bool(ok))
    print(("PASS " if ok else "FAIL ") + text, flush=True)
    if not ok:
        shot("fail_%d" % len(results))
    return ok


def note(text):
    print("   " + text, flush=True)


def shot(name):
    if not os.environ.get("GLINT_OUT"):
        return
    path = os.path.join(OUT, "%s_%s.png" % (KIND, name))
    g.adb("shell", "screencap", "-p", "/sdcard/glint_walk.png")
    g.adb("pull", "/sdcard/glint_walk.png", path)


def box(n):
    m = re.match(r"\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]", (n.get("bounds") if n is not None else "") or "")
    return tuple(int(x) for x in m.groups()) if m else (0, 0, 0, 0)


def screen_size(s):
    first = s.root.find(".//node")
    x1, y1, x2, y2 = box(first)
    return (x2 or 1920, y2 or 1080)


def visible(s, n):
    """On screen and big enough to be seen (the page's 1-pixel resting spot does not count)."""
    if n is None:
        return False
    w, h = screen_size(s)
    x1, y1, x2, y2 = box(n)
    cx, cy = (x1 + x2) / 2, (y1 + y2) / 2
    return x2 - x1 > 6 and y2 - y1 > 6 and 0 <= cx <= w and 0 <= cy <= h


def empty_rows(s):
    """Rows on screen with nothing in them (the walk of 2026-11-16 found some)."""
    w, h = screen_size(s)
    out = []
    for n in s.nodes():
        if "RecyclerView" in (n.get("class") or "") and s.inside(n, "home_rows"):
            x1, y1, x2, y2 = box(n)
            if y2 - y1 > 120 and y1 < h - 80 and y2 > 200 and len(list(n)) == 0:
                out.append((y1, y2))
    return out


def rows_of(s):
    """The page's rows, top to bottom (RecyclerViews right inside the page's column)."""
    return [n for n in s.nodes() if "RecyclerView" in (n.get("class") or "") and s.inside(n, "home_rows") and
            not any("RecyclerView" in (p.get("class") or "") for p in ancestors(s, n))]


def ancestors(s, n):
    out = []
    p = s.parent.get(n)
    while p is not None:
        out.append(p)
        p = s.parent.get(p)
    return out


def row_of(s, n):
    for p in [n] + ancestors(s, n):
        if "RecyclerView" in (p.get("class") or "") and s.inside(p, "home_rows") and \
                not any("RecyclerView" in (q.get("class") or "") for q in ancestors(s, p)):
            return p
    return None


def look(step, want=None):
    """The three looks after a key, plus what this step expects ([want] gets the screen and says
    what is wrong, or None). Returns the screen; s.ok says whether it all held (a FAIL is printed if not)."""
    s = None
    for attempt in range(2):
        s = g.Screen()
        f = s.focused()
        front = g.front()
        problems = []
        if front is None:
            problems.append("the app is not in front any more")
        if not s.read:
            problems.append("the screen could not be read")
        elif not visible(s, f):
            problems.append("nothing visible has the highlight" + (" (it is on %s)" % f.get("bounds") if f is not None else ""))
        empty = empty_rows(s) if s.read else []
        if empty:
            problems.append("empty row on screen at %s" % empty)
        extra = None
        if not problems and want is not None:
            extra = want(s)
            if extra:
                problems.append(extra)
        if not problems:
            s.ok = True
            return s
        if attempt == 0:
            time.sleep(2.0 * SLOW)  # the emulator may still be drawing: one more look
    report(False, "%s: %s" % (step, "; ".join(problems)))
    looks_failed.append(step)
    s.ok = False
    return s


def step(name, code, wait, want=None):
    """One key, then the looks; one PASS or FAIL line."""
    g.key(code, wait)
    s = look(name, want)
    if s.ok:
        report(True, name)
    return s


def in_rows(s):
    f = s.focused()
    return None if f is not None and s.inside(f, "home_rows") and row_of(s, f) is not None else "the highlight is not on a poster (on: %s)" % (s.focus_text() if f is not None else None)


def has_order(s):
    """The section's own Sort button is on screen (it says the order alone)."""
    return any(t in ORDERS for t in s.texts())


def menu_has_sort(s):
    # The menu's line says "Sort"; the section's own button says the order alone.
    return any(t == "Sort" for t in s.texts())


def in_section(s):
    """The section's own line is on screen above the highlight, or pinned at the top."""
    f = s.focused()
    heads = [n for n in s.nodes() if (n.get("text") or "").startswith(ALL)]
    return f is not None and bool(heads) and box(heads[0])[1] <= box(f)[1]


def to_tile():
    for _ in range(8):
        s = g.Screen()
        f = s.focused()
        if f is not None and s.rid(f).startswith("tile_"):
            break
        g.key(g.UP, 0.8)
    for _ in range(6):
        s = g.Screen()
        f = s.focused()
        if f is not None and s.rid(f) == TILE:
            return True
        g.key(g.RIGHT, 0.8)  # Live TV, Movies, Series from left to right
    return False


def first_row_ms():
    out = g.adb("logcat", "-d", "-s", "GlintSpeed:I")
    want = "MOVIE" if KIND == "movies" else "SERIES"
    found = re.findall(r"catalog %s highlight on the first row (\d+) ms" % want, out)
    return int(found[-1]) if found else None


def main():
    if g.PKG not in g.adb("shell", "pm", "list", "packages", g.PKG):
        print("FAIL Glint test is not installed on this device")
        return 1
    started = time.time()

    # ---- open ----
    g.cold_start(16)
    if g.front() != "HomeActivity":
        time.sleep(20 * SLOW)
    report(g.front() == "HomeActivity", "home: Home is in front after a cold start")
    report(to_tile(), "open: the highlight reaches the %s tile on Home" % KIND.capitalize())
    g.adb("logcat", "-c")
    g.key(g.OK, 2.0)
    s = None
    for _ in range(30):  # the first opening of a list of 20,000 can take a while on the emulator
        s = g.Screen()
        f = s.focused()
        if g.front() == "CatalogActivity" and f is not None and s.inside(f, "home_rows") and row_of(s, f) is not None:
            break
        time.sleep(2 * SLOW)
    ms = first_row_ms()
    note("the highlight was on the first row %s ms after the page opened" % ms if ms is not None else "no GlintSpeed line for the first row")
    s = look("open: the page shows its rows with the highlight on a poster", in_rows)
    f = s.focused()
    rows = rows_of(s)
    report(f is not None and bool(rows) and row_of(s, f) is rows[0],
           "open: the highlight is on the first row (%d rows on screen)" % len(rows))
    first = f.get("bounds") if f is not None else None
    menu_closed = lambda s: "the quick menu is still open" if s.menu_open() else None

    # ---- along ----
    moved = 0
    last = first
    for i in range(6):
        s = step("along: Right %d on the first row" % (i + 1), g.RIGHT, 0.9, in_rows)
        now = s.focused().get("bounds") if s.focused() is not None else None
        if now != last:
            moved += 1
        last = now
    report(moved >= 3, "along: Right moved the highlight along the row (%d of 6 moves)" % moved)
    for i in range(moved):
        s = step("along: Left %d" % (i + 1), g.LEFT, 0.9, in_rows)
    f = s.focused()
    report(f is not None and f.get("bounds") == first, "along: Left brought the highlight back to the first poster")

    # ---- menu-out ----
    g.key(g.INFO, 2.0)
    s = g.Screen()
    report(s.menu_open(), "menu-out: INFO opens the quick menu on the page")
    report(not menu_has_sort(s), "menu-out: away from %s the menu has no Sort or Filter" % ALL)
    step("menu-out: Back closes the menu and stays on the page", g.BACK, 1.5,
         lambda s: menu_closed(s) or (None if g.front() == "CatalogActivity" else "left the page"))

    # ---- down ----
    reached = False
    for i in range(60):
        s = step("down %d: row by row" % (i + 1), g.DOWN, 1.4, in_rows)
        if in_section(s) and has_order(s):
            reached = True
            break
    report(reached, "down: the %s section is reached with Down (its line with the order is on screen)" % ALL)
    if not reached:
        note("the rest of the walk needs the section: it stops here")
        return finish(started)
    s = step("down into the section", g.DOWN, 1.5, in_rows)
    s = step("down again, deep in the section", g.DOWN, 1.5, in_rows)
    report(any((t or "").startswith(ALL) for t in s.texts()), "down: the section's line stays pinned at the top while deep in it")

    # ---- menu-in ----
    g.key(g.INFO, 2.0)
    s = g.Screen()
    report(s.menu_open() and s.focus_text() == "Sort", "menu-in: INFO inside the section opens the menu on Sort (on: %s)" % s.focus_text())
    report(menu_has_sort(s) and s.has("Filter"), "menu-in: Sort and Filter are in the menu")

    def menu_order():
        s2 = g.Screen()
        f2 = s2.focused()
        return [t for t in (s2.texts(f2) if f2 is not None else []) if t != "Sort"], s2.menu_open()
    orders = []
    for _ in range(4):
        g.key(g.OK, 3.0)
        o, still = menu_order()
        orders.append((o, still))
    report(all(st for _, st in orders), "menu-in: the menu stays open while Sort steps")
    seen = [o for o, _ in orders]
    report(seen and any("Recently added" in o for o in seen[0]) and any("Release date" in o for o in seen[1]) and any("Best rated" in o for o in seen[2]) and any("A to Z" in o for o in seen[3]),
           "menu-in: OK on Sort steps Recently added, Release date, Best rated, A to Z (%s)" % seen)
    step("menu-in: Left closes the menu, the highlight is back in the section", g.LEFT, 1.5,
         lambda s: menu_closed(s) or in_rows(s))

    # ---- letters ----
    def on_letters(s):
        f = s.focused()
        t = s.focus_text() or ""
        return f is not None and len(t) == 1 and not s.inside(f, "home_rows")

    def which_set(s):
        return next((x for x in s.texts() if re.fullmatch(r"\d/\d", x or "")), "1/1")
    entered = False
    for i in range(12):
        g.key(g.RIGHT, 0.7)
        s = g.Screen()
        if on_letters(s):
            entered = True
            break
    # The strip shows only for a list whose titles begin with three letters or more (a small made-up
    # playlist has two): the app's own line says which letters there are.
    kinds = re.findall(r"letters \S*: (.*)", g.adb("logcat", "-d", "-s", "GlintSpeed:I"))
    few = not entered and bool(kinds) and len(re.findall(r"\S\d+", kinds[-1])) < 3
    if few:
        note("fewer than three first letters in this list: no letters strip, as designed")
    else:
        report(entered, "letters: Right at the end of a row reaches the letters strip")
    if entered:
        look("letters: the highlight is on a letter")
        set1 = which_set(s)
        report(set1.startswith("1/"), "letters: the strip opens on the first set (%s)" % set1)
        if not set1.endswith("/1"):
            n = int(set1.split("/")[1])
            sets = [set1]
            for _ in range(n):
                g.key(g.RIGHT, 1.5)
                s = g.Screen()
                sets.append(which_set(s))
            report(on_letters(s) and sets[-1] == set1 and len(set(sets)) == n,
                   "letters: Right steps through the %d sets and round to the first (%s)" % (n, " ".join(sets)))
        g.key(g.DOWN, 0.6, times=3)
        s = g.Screen()
        pick = s.focus_text() or "?"
        step("letters: OK on %s starts the section there, highlight on its first poster" % pick, g.OK, 5.0,
             lambda s: in_rows(s) or (None if any(("from " + pick) in (t or "") for t in s.texts()) else "the line does not say 'from %s'" % pick))
    else:
        g.key(g.LEFT, 1.0)

    # ---- sort ----
    on = lambda prefix: (lambda s: None if (s.focus_text() or "").startswith(prefix) else "the highlight is on %r, not %s" % (s.focus_text(), prefix))
    for _ in range(4):  # up to the section's own line
        s = g.Screen()
        if (s.focus_text() or "") in ORDERS:
            break
        g.key(g.UP, 1.5)
    s = look("sort: Up reaches Sort on the section's line", on("A to Z"))
    step("sort: OK takes the next order", g.OK, 4.0, on("Recently added"))
    step("sort: OK again", g.OK, 4.0, on("Release date"))
    step("sort: OK again", g.OK, 4.0, on("Best rated"))
    step("sort: and back to A to Z", g.OK, 4.0, on("A to Z"))
    step("sort: Right reaches Filter", g.RIGHT, 1.2, on("Filter"))

    # ---- filter ----
    panel = lambda s: s.has("Back closes without changing") or s.has("Clear all")
    s = step("filter: OK opens the Filter panel", g.OK, 3.0,
             lambda s: None if panel(s) else "no Filter panel on screen")
    labels = [x for x in SECTIONS if s.has(x)]
    report(len(labels) >= 3, "filter: the panel lists its sections on the left (%s)" % ", ".join(labels))
    f = s.focused()
    w, _ = screen_size(s)
    report(f is not None and not s.inside(f, "home_rows") and box(f)[0] > w // 3, "filter: the highlight is inside the panel on the right (%s)" % s.focus_text())
    before = s.focus_text()
    s = step("filter: Down moves through the sections", g.DOWN, 1.0, lambda s: None if panel(s) else "the panel closed")
    report(s.focus_text() != before, "filter: Down moved the highlight (%s to %s)" % (before, s.focus_text()))
    step("filter: Right goes to the choices", g.RIGHT, 1.0, lambda s: None if panel(s) else "the panel closed")
    backs = 0
    for _ in range(3):
        g.key(g.BACK, 1.5)
        backs += 1
        s = g.Screen()
        if not panel(s):
            break
    report(not panel(s) and g.front() == "CatalogActivity", "filter: Back closes the panel and stays on the page (%d Back)" % backs)
    look("filter: after the panel the highlight is visible again")

    # ---- back ----
    for _ in range(3):
        s = g.Screen()
        if in_rows(s) is None:
            break
        g.key(g.DOWN, 1.5)
    for i in range(3):
        step("back: down %d in the section" % (i + 1), g.DOWN, 1.5, in_rows)
    s = step("back: Back goes to the start of the section", g.BACK, 3.0,
             lambda s: in_rows(s) or (None if in_section(s) else "not at the section's start"))
    s = step("back: Back again goes to the page's first row", g.BACK, 3.0, in_rows)
    f = s.focused()
    rows = rows_of(s)
    report(f is not None and bool(rows) and row_of(s, f) is rows[0], "back: it is the first row (the first poster: %s)" % (f.get("bounds") == first if f is not None else False))
    g.key(g.BACK, 4.0)
    report(g.front() == "HomeActivity", "back: Back on the first row goes to Home, not out of the app (in front: %s)" % g.front())
    look("back: Home has a visible highlight")

    # ---- exit ----
    # One Back at a time, read at once (the message shows for about 2 s), and then a pause longer
    # than the app's 2.5 s window: a second Back inside it would really close the app.
    said = False
    for _ in range(3):
        if g.front() != "HomeActivity":
            break
        g.adb("logcat", "-c")
        g.adb("shell", "input", "keyevent", str(g.BACK))
        time.sleep(0.8)
        # The app's own line: the message shows about 2 s, and reading the screen can take longer.
        if "exit message shown" in g.adb("logcat", "-d", "-s", "GlintSpeed:I"):
            said = True
            break
        time.sleep(3.5)
    report(said, "exit: on Home's first row Back says 'Press Back again to exit'")
    time.sleep(3.5)
    report(g.front() == "HomeActivity", "exit: one Back there leaves the app open, on Home (in front: %s)" % g.front())
    saved_page()
    return finish(started)


def saved_page():
    """The page saved last time (PageSnapshot): opened a moment after Home is there, before anything is prepared."""
    kind = "MOVIE" if KIND == "movies" else "SERIES"
    log = lambda: g.adb("logcat", "-d", "-s", "GlintSpeed:I")
    g.adb("shell", "am", "force-stop", g.PKG)
    g.adb("logcat", "-c")
    g.adb("shell", "am", "start", "-n", g.PKG + "/com.osama.xtreamtv.PlaylistsActivity", "--ez", "glint_open_active", "true")
    until = time.time() + 40 * SLOW
    while not re.search(r"GlintSpeed: home \d", log()) and time.time() < until:
        time.sleep(0.4)
    g.adb("shell", "am", "broadcast", "-a", g.PKG + ".OPENPAGE", "-p", g.PKG, "--es", "kind", KIND)
    until = time.time() + 60 * SLOW
    while "catalog %s today's rows join" % kind not in log() and time.time() < until:
        if g.front() == "CatalogActivity" and first_row_ms() is not None and "moved" not in saved_page.__dict__:
            saved_page.moved = True
            g.key(g.DOWN, 0.6)
            g.key(g.RIGHT, 0.6)
            f = g.Screen().focused()
            saved_page.at = f.get("bounds") if f is not None else None
        time.sleep(0.4)
    out = log()
    drawn = re.findall(r"catalog %s saved rows (\d+) ms" % kind, out)
    report(bool(drawn), "saved: the page opened with last time's rows (%s ms), the highlight on the first after %s ms" % (drawn[-1] if drawn else "none", first_row_ms()))
    report("catalog %s today's rows join" % kind in out, "saved: today's rows joined")
    time.sleep(3 * SLOW)
    s = look("saved: a visible highlight after today's rows came", in_rows)
    f = s.focused()
    now = f.get("bounds") if f is not None else None
    if getattr(saved_page, "at", None) and "in place" in out:
        report(now == saved_page.at, "saved: the highlight stayed on its card (%s, then %s)" % (saved_page.at, now))


def finish(started):
    g.adb("shell", "rm", "-f", "/sdcard/glint_check.xml", "/sdcard/glint_walk.png")
    passed = sum(results)
    print("| %s | %d passed | %d failed | %.1f min |" % (KIND, passed, len(results) - passed, (time.time() - started) / 60))
    return 0 if all(results) else 1


if __name__ == "__main__":
    sys.exit(main())
