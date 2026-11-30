"""Glint Movies page with the remote keys, on the connected device (the Glint test app, with a
playlist that has genres: the owner's TV). At every step: the highlight is where it should be and
no row on screen is empty.

  1. the main page: opens on its first row, down to its last section and back in two Backs
  2. the list of categories (Left): its groups, and closing returns to the same poster
  3. a genre page: its "All of ..." section, the letters (English set first), a letter
  4. Sort and Filter on the section's line
  4b. the quick menu from deep in the section (Sort first; Left closes)
  5. leaving: Back to the genre page's first row, Back to the main page at the poster it left

  python scripts/uitest/glint_catalog_check.py [serial]
"""
import os
import re
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import glint_home_check as g

D = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", ".uitest", "reports")
os.makedirs(D, exist_ok=True)
fails = []


def to_movies():
    g.cold_start(13)
    for _ in range(6):
        s = g.Screen()
        f = s.focused()
        if f is not None and s.rid(f).startswith('tile_'):
            break
        g.key(g.UP, 0.8)
    for _ in range(4):
        s = g.Screen()
        f = s.focused()
        if f is not None and s.rid(f) == 'tile_movies':
            break
        g.key(g.RIGHT, 0.8)
    # OK only on the Movies tab itself: the highlight is checked first, always.
    s = g.Screen()
    f = s.focused()
    if f is None or s.rid(f) != 'tile_movies':
        print("STOPPED: the highlight is not on the Movies tab, OK is not pressed", flush=True)
        sys.exit(3)
    g.key(g.OK, 1.2)

def shot(n):
    g.adb('shell', 'screencap', '-p', '/sdcard/x.png')
    g.adb('pull', '/sdcard/x.png', os.path.join(D, 'catalog_' + n + '.png'))


def box(n):
    m = re.match(r'\[(\d+),(\d+)\]\[(\d+),(\d+)\]', n.get('bounds') or '')
    return tuple(int(x) for x in m.groups()) if m else (0, 0, 0, 0)


def state():
    s = g.Screen()
    f = s.focused()
    empty = []
    for n in s.nodes():
        if 'RecyclerView' in (n.get('class') or '') and s.inside(n, 'home_rows'):
            x1, y1, x2, y2 = box(n)
            if y2 - y1 > 120 and y1 < 1000 and y2 > 200 and len(list(n)) == 0:
                empty.append((y1, y2))
    where = 'none'
    if f is not None:
        t = s.focus_text() or ''
        if s.inside(f, 'home_rows'):
            # (Sort shows only its order since 25 Nov, "A to Z": the calmer All line.)
            where = 'pill:' + ('Sort  ·  ' + t if t in ORDERS else t) if t.startswith(('Sort', 'Filter', 'All categories')) or t in ORDERS or (f.get('class') or '').endswith('TextView') and t else 'rows'
        elif s.inside(f, 'top_bar'):
            where = 'topbar:' + t
        else:
            where = 'other:' + t
    return s, f, where, empty


ORDERS = ('A to Z', 'Recently added', 'Release date', 'Best rated')


def same(f, bounds):
    # The same card: its middle in the same place (a card under the highlight is a little bigger).
    if f is None or not bounds:
        return False
    a = box(f)
    m = re.match(r'\[(\d+),(\d+)\]\[(\d+),(\d+)\]', bounds)
    b = tuple(int(x) for x in m.groups())
    return abs((a[0] + a[2]) - (b[0] + b[2])) < 40 and abs((a[1] + a[3]) - (b[1] + b[3])) < 40


def check(name, ok, detail=''):
    print(('PASS ' if ok else 'FAIL ') + name + ('  [' + detail + ']' if detail else ''), flush=True)
    if not ok:
        fails.append(name)
        shot('fail_' + str(len(fails)))


def step(name, key, wait, want):
    g.key(key, wait)
    s, f, where, empty = state()
    ok = (want(where, s) if callable(want) else where.startswith(want)) and not empty
    check(name, ok, where + (' EMPTY ROWS ' + str(empty) if empty else ''))
    return s, f, where


# ---- 1. the main page, down to its end and back ----
to_movies()
time.sleep(26)
s, f, where, empty = state()
check('open: highlight on a poster of the first row', where == 'rows' and not empty, where)
first = f.get('bounds') if f is not None else None
for i in range(13):
    step('down %d: highlight in the rows, no empty row on screen' % (i + 1), g.DOWN, 1.3, 'rows')
step('Back: to the start of the All section', g.BACK, 2.5, 'rows')
step('Back again: to the first row', g.BACK, 2.5, 'rows')
s, f, where, empty = state()
check('Back: it is the first poster again', same(f, first), str(f.get('bounds') if f is not None else None))

# ---- 2. the list ----
step('Left: the list opens', g.LEFT, 2.5, lambda w, s: s.has('Mine') and s.has('Genres') and w.startswith('other:All movies'))
step('Right: Genres', g.RIGHT, 2.0, lambda w, s: w.startswith('other:Drama'))
# Which genre comes second depends on the playlist (22 Nov: "Comedy" on one, "Thriller" on the other):
# any other genre's line, not the first one again and not out of the list.
step('Down: next genre', g.DOWN, 1.0, lambda w, s: w.startswith('other:') and not w.startswith('other:Drama') and not w.startswith('other:All movies'))
step('Left: back to Mine', g.LEFT, 2.0, lambda w, s: w.startswith('other:All movies'))
step('Back: the list closes, highlight where it was', g.BACK, 2.0, 'rows')
s, f, where, empty = state()
check('after the list: same poster', same(f, first))

# ---- 3. a genre page, its end, the letters ----
g.key(g.LEFT, 2.5)
g.key(g.RIGHT, 2.0)
g.key(g.DOWN, 1.0)
g.key(g.OK, 8)
s, f, where, empty = state()
check('Comedy opens with the highlight on a poster', where == 'rows' and not empty, where)
found = False
for i in range(24):  # (with keys a genre page has more rows above its All section)
    s, f, where, empty = state()
    if any((t or '').startswith('All of') for t in s.texts()) and any((t or '') in ORDERS or (t or '').startswith('Sort') for t in s.texts()):
        found = True
        break
    step('genre page down %d' % (i + 1), g.DOWN, 1.3, 'rows')
check('the All section is reached', found)
step('down into the section', g.DOWN, 1.5, 'rows')
step('down again', g.DOWN, 1.5, 'rows')
def on_letters(w):
    return w.startswith('other:') and len(w) == 7


def which_set(s):
    return next((x for x in s.texts() if re.fullmatch(r'\d/\d', x or '')), '1/1')


# Right along the row until the highlight is on the letters (the row may be entered at any poster).
entered = False
for i in range(10):
    g.key(g.RIGHT, 0.6)
    s, f, where, empty = state()
    if on_letters(where):
        entered = True
        break
check('Right at the last poster: the letters', entered, where)
set1 = which_set(s)
check('the letters open on the English set (one Right, not two)', set1.startswith('1/'), set1)
if set1.endswith('/1'):
    print('   one set of letters only in this list: the set steps are skipped')
else:
    step('Right again: the next set of letters', g.RIGHT, 1.5, lambda w, s: on_letters(w) and which_set(s) != set1)
    step('Right again: round to the first set shown', g.RIGHT, 1.5, lambda w, s: on_letters(w) and which_set(s) == set1)
g.key(g.DOWN, 0.6, times=3)
s, f, where, empty = state()
pick = where[-1]
step('OK on a letter: the section starts there, highlight on its first poster', g.OK, 4.0, lambda w, s: w == 'rows' and any(('from ' + pick) in (t or '') for t in s.texts()))

# ---- 4. sort ----
step('Up: onto Sort', g.UP, 1.5, 'pill:Sort')
step('OK: next order', g.OK, 4.0, 'pill:Sort  \u00b7  Recently added')
step('Down from Sort: a poster', g.DOWN, 2.0, 'rows')
step('Down again', g.DOWN, 1.5, 'rows')
step('Up', g.UP, 1.5, 'rows')
step('Up: Sort', g.UP, 1.5, 'pill:Sort')
g.key(g.OK, 4.0)
g.key(g.OK, 4.0)
step('back to A to Z', g.OK, 4.0, 'pill:Sort  \u00b7  A to Z')
step('Right: Filter', g.RIGHT, 1.2, 'pill:Filter')
step('Down from Filter: a poster', g.DOWN, 2.0, 'rows')

# ---- 4b. the quick menu, from deep in the section ----
g.key(165, 0)
time.sleep(2.0)
s, f, where, empty = state()
check('INFO: the menu opens on Sort', where.startswith('other:Sort') or (s.has('Sort') and s.has('Filter') and s.has('Settings')), where)
step('Down in the menu: Filter', g.DOWN, 1.0, lambda w, s: w.startswith('other:Filter'))
step('Left: the menu closes, highlight back on the poster', g.LEFT, 1.5, 'rows')

# ---- 5. leaving ----
step('Back: first row of the genre page', g.BACK, 2.5, 'rows')
g.key(g.BACK, 3.5)
s, f, where, empty = state()
check('Back: the main page, highlight on the poster it left', where == 'rows' and not empty and same(f, first), where)
g.adb('shell', 'rm', '/sdcard/x.png')
print('| glint movies | %d failed |' % len(fails))
sys.exit(1 if fails else 0)
