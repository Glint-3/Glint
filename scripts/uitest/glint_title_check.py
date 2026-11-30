"""The Glint title page with remote keys on a device (the Glint test app): a film and a series.

    python scripts/uitest/glint_title_check.py ["Film name" ["Series name" ["Series with several copies"]]]

Film (default Interstellar): the highlight opens on Play, the choices say one thing each (Audio,
Quality), Down folds the top and lands a row whole (nothing of the row above under the small top),
Back returns to Play, the More menu opens as one panel and closes.
Series (default Breaking Bad): the main button names the episode, the season tabs and five whole
episode cards, Down from a button lands on the season shown, Right at the row's end turns five or
stays, Left on the first card opens the seasons list and Back returns there.

A series with several copies (default Game of Thrones): the one pill of sound and subtitles closes
the buttons row, Right from the last button reaches it, OK opens its panel with the Sound list,
the arrows stay inside it, Back closes it onto the pill. Skipped with a note when the playlist's
title has nothing to choose.

Keys are pressed only while the Glint test app is in front; OK only with the highlight confirmed.
The titles are opened through Search by their exact name; one the playlist lacks is skipped.
"""
import re
import sys
import time

names = [a for a in sys.argv[1:] if not a.startswith("-")]
FILM = names[0] if names else "Interstellar"
SERIES = names[1] if len(names) > 1 else "Breaking Bad"
COPIES = names[2] if len(names) > 2 else "Game of Thrones"
sys.argv = sys.argv[:1]

import glint_home_check as g  # noqa: E402
from glint_home_check import report, note, key, front, Screen, UP, DOWN, LEFT, RIGHT, OK, BACK  # noqa: E402

S = g.SLOW


def plain(t):
    return re.sub(r"[^a-z0-9]+", " ", re.sub(r"\(\d{4}\)", "", t.lower())).strip()


def on():
    s = Screen()
    f = s.focused()
    return s.texts(f) if f is not None else []


def bounds(node):
    m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", node.get("bounds", ""))
    return tuple(int(x) for x in m.groups()) if m else None


def to_home():
    for _ in range(6):
        if front() == "HomeActivity":
            return True
        key(BACK, 1.2)
    return front() == "HomeActivity"


def open_title_direct(name, series, nth=0):
    """Straight to the title page (Glint test builds: the OPENTITLE signal), without Search; ~10-15 s faster.
    Checks that are about Search keep open_title()."""
    if not to_home():
        return False
    g.adb("shell", "am", "broadcast", "-a", "com.osama.xtreamtv.glinttest.OPENTITLE", "-p", g.PKG,
          "--es", "name", '"%s"' % name, "--es", "kind", "series" if series else "movie", "--ei", "nth", str(nth))
    # After a fresh start the app first reads the whole list (~21,000 films): up to 30 s.
    for _ in range(60):
        time.sleep(0.5)
        if front() == "TitleActivity":
            time.sleep(1.5 * S)
            return True
    return False


def open_title(name, series, nth=0):
    """Through Search, the card named exactly [name] (in the series results for a series); [nth]: which one of them, when several cards carry that name."""
    if not to_home():
        return False
    for _ in range(6):
        s = Screen(); f = s.focused()
        if f is not None and s.rid(f).startswith("tile_"):
            break
        key(UP, 0.8)
    for step in range(14):
        s = Screen(); f = s.focused()
        if f is not None and s.rid(f) == "tile_search":
            break
        key(RIGHT if step < 7 else LEFT, 0.6)
    s = Screen(); f = s.focused()
    if f is None or s.rid(f) != "tile_search":
        return False
    key(OK, 2.0)
    g.adb("shell", "input", "text", name.replace(" ", "%s"))
    time.sleep(2.5 * S)
    g.adb("shell", "input", "keyevent", "66")
    time.sleep(1.5 * S)
    s = Screen(); f = s.focused()
    # On the TV the highlight rests on the "All" tab above the results: down to the first result.
    for _ in range(3):
        if f is not None and s.rid(f) != "search_query" and not any(re.match(r"^(All|Movies|Series|Live TV|People)\s*\W\s*\d+$", t.strip()) for t in s.texts(f)):
            break
        key(DOWN, 0.8)
        s = Screen(); f = s.focused()
    if series:
        for _ in range(4):
            if f is not None and s.inside(f, "sec_series"):
                break
            key(DOWN, 0.8)
            s = Screen(); f = s.focused()
        if f is None or not s.inside(f, "sec_series"):
            return False
    seen = 0
    for _ in range(14):
        if f is not None and any(plain(t) == plain(name) for t in s.texts(f)):
            if seen == nth:
                break
            seen += 1
        before = f.get("bounds") if f is not None else None
        key(RIGHT, 0.6)
        s = Screen(); f = s.focused()
        # The row's end: no further card.
        if f is not None and f.get("bounds") == before:
            return False
    if f is None or seen != nth or not any(plain(t) == plain(name) for t in s.texts(f)):
        return False
    key(OK, 6.0)
    return front() == "TitleActivity"


def choices():
    """The one pill of sound and subtitles (22 Nov), as its words; none when there is nothing to choose."""
    out = []
    for n in Screen().nodes():
        d = n.get("content-desc", "")
        if d.startswith("Audio and subtitles: "):
            out.append(d[len("Audio and subtitles: "):])
    return out


def nothing_under_small_top(what):
    """In the rows: the first text under the small top is a row's title, not a card's second line."""
    s = Screen()
    rows = s.by_id("home_scroll")
    top = bounds(rows[0])[1] if rows else 0
    below = []
    for n in s.nodes():
        t = n.get("text", "")
        b = bounds(n)
        if t and b and b[1] >= top - 2:
            below.append((b[1], t))
    below.sort()
    first = below[0][1] if below else ""
    report(bool(first) and not re.search(r"^\d+ ?(h|min)|^(Trailer|Teaser|Clip|Featurette)$", first), f"{what}: the row lands whole under the small top (first words: {first[:40]!r})")


def film():
    if not open_title(FILM, series=False):
        note(f"{FILM!r} could not be opened from Search: the film checks are skipped")
        return
    time.sleep(8 * S)
    t = on()
    report(any(x == "Play" or x.startswith("Continue") for x in t), f"film: the highlight opens on the main button ({t})")
    c = choices()
    report(len(c) <= 1 and not any(" & " in x or "," in x for x in c), f"film: one pill at most, and it says one sound ({c})")
    report(not any("Unknown" in x or x.startswith("Original") for x in c), "film: no Unknown or bare Original on the pill")
    key(DOWN, 2.0)
    report(front() == "TitleActivity" and on() != t and bool(on()), f"film: Down goes to the first row ({on()[:2]})")
    key(DOWN, 2.2)
    nothing_under_small_top("film")
    key(BACK, 2.0)
    t2 = on()
    report(front() == "TitleActivity" and any(x == "Play" or x.startswith("Continue") for x in t2), "film: Back from the rows returns to the main button")
    for _ in range(5):
        if "More" in on():
            break
        key(RIGHT, 0.6)
    if "More" in on():
        key(OK, 1.5)
        report(any(x in ("Find this title", "Start over", "Mark watched", "Mark not watched") for x in on()), f"film: More opens its list ({on()})")
        key(BACK, 1.2)
        report("More" in on(), "film: Back closes the list onto More")
        key(RIGHT, 0.8)
        if choices():
            # A film with something to choose: the pill of sound and subtitles closes the row.
            report(on_pill(), f"film: Right from More reaches the sound pill ({on()})")
            key(RIGHT, 0.8)
            report(on_pill(), "film: Right at the end of the buttons stays")
        else:
            report("More" in on(), "film: Right at the end of the buttons stays")
    else:
        report(False, "film: the More button is reached")


def series():
    if not open_title(SERIES, series=True):
        note(f"{SERIES!r} could not be opened from Search: the series checks are skipped")
        return
    time.sleep(9 * S)
    t = on()
    report(any(re.search(r"^(Play|Continue) S\d+ . E\d+", x) for x in t), f"series: the main button names the episode ({t})")
    s = Screen()
    tabs = [x for x in s.texts() if re.match(r"^Season \d+", x or "")]
    report(len(tabs) >= 1, f"series: the seasons show ({tabs[:6]})")
    key(RIGHT, 0.8)
    key(DOWN, 1.5)
    report(any(re.match(r"^Season \d+", x) for x in on()) or len(tabs) == 1, f"series: Down from a button lands on the season shown ({on()})")
    if any(re.match(r"^Season \d+", x) for x in on()):
        key(DOWN, 1.5)
    first = on()
    report(front() == "TitleActivity" and bool(first) and not any(re.match(r"^Season \d+", x) for x in first), f"series: Down reaches the episodes ({first})")
    report(not any(re.search(r"(?i)s\d{1,2}\s*e\d{1,3}|\|[A-Z]{2}\|", x) for x in first), "series: an episode's name is not a file's name")
    for _ in range(4):
        key(RIGHT, 0.5)
    last5 = on()
    key(RIGHT, 1.2)
    after = on()
    counter = [x for x in Screen().texts() if x and " of " in x]
    report(front() == "TitleActivity" and bool(after), f"series: Right at the fifth card turns the row or stays ({last5[:1]} -> {after[:1]}, {counter})")
    for _ in range(12):
        key(LEFT, 0.5)
        if "Seasons" in [x for x in Screen().texts() if x]:
            break
    panel = "Seasons" in [x for x in Screen().texts() if x]
    if len(tabs) > 1:
        report(panel and any(re.match(r"^Season \d+", x) for x in on()), f"series: Left on the first card opens the seasons list ({on()})")
        key(BACK, 1.5)
        report("Seasons" not in [x for x in Screen().texts() if x] and front() == "TitleActivity" and bool(on()), f"series: Back closes it and the highlight returns ({on()[:1]})")
    else:
        report(not panel, "series: one season has no seasons list")
    key(DOWN, 2.2)
    key(DOWN, 2.2)
    nothing_under_small_top("series")
    key(UP, 1.6)
    key(UP, 1.6)


def on_pill():
    s = Screen()
    f = s.focused()
    return f is not None and f.get("content-desc", "").startswith("Audio and subtitles: ")


def pill():
    """The one pill of sound and subtitles, on a title that has several copies (22 Nov)."""
    # Several cards may carry the name (copies not seen as one title, or another title of that
    # name): each is tried until one has something to choose (22 Nov: the first card was a wrongly
    # matched copy with no pill, and the check said "nothing to choose" for the whole playlist).
    c = []
    for nth in range(3):
        if not open_title(COPIES, series=True, nth=nth):
            if nth == 0:
                note(f"{COPIES!r} could not be opened from Search: the pill checks are skipped")
                return
            break
        time.sleep(10 * S)
        c = choices()
        note(f"{COPIES!r}, card {nth + 1} with that name: " + (f"the pill says {c}" if c else "no pill"))
        if c:
            break
    if not c:
        note(f"{COPIES!r} has nothing to choose on any card of that name on this playlist: the pill checks are skipped")
        return
    report(len(c) == 1 and "Unknown" not in c[0], f"pill: one pill, saying what plays ({c})")
    for _ in range(6):
        if on_pill():
            break
        key(RIGHT, 0.8)
    if not on_pill():
        report(False, f"pill: Right from the buttons reaches it ({on()})")
        return
    report(True, "pill: Right from the buttons reaches it")
    key(RIGHT, 0.8)
    report(on_pill(), "pill: Right on it stays")
    key(OK, 2.0)
    texts = [t for t in Screen().texts() if t]
    first = on()
    report("Sound" in texts and bool(first) and not on_pill(), f"pill: OK opens the panel on a line of the Sound list ({first})")
    if "Sound" not in texts:
        return
    whole = [t for t in texts if t.endswith("\u2026") or t.endswith("...")]
    # Only the panel's own short labels: an episode's long name below may end in dots.
    lines = [t for t in whole if len(t) < 24]
    report(not lines, f"pill: no line of the panel is cut ({lines})")
    # Every direction, also past the lists' ends and along the Quality line (the app stopped here on 22 Nov).
    for k in (DOWN, RIGHT, RIGHT, DOWN, DOWN, RIGHT, DOWN, LEFT, LEFT, UP, UP, UP, LEFT, DOWN):
        key(k, 0.6)
    report(front() == "TitleActivity" and "Sound" in [t for t in Screen().texts() if t] and bool(on()), f"pill: the arrows stay inside the panel ({on()})")
    key(BACK, 1.5)
    report(front() == "TitleActivity" and on_pill() and "Sound" not in [t for t in Screen().texts() if t], "pill: Back closes the panel onto the pill")
    key(LEFT, 0.8)
    report(not on_pill() and bool(on()), f"pill: Left returns to the buttons ({on()})")


def main():
    if g.PKG not in g.adb("shell", "pm", "list", "packages", g.PKG):
        print("FAIL Glint test is not installed on this device")
        return 1
    g.cold_start()
    if front() != "HomeActivity":
        print(f"FAIL the app did not open on Home ({front()})")
        return 1
    film()
    series()
    pill()
    to_home()
    r = g.results
    print(f"| title | {sum(r)} passed | {len(r) - sum(r)} failed |")
    return 0 if all(r) else 1


if __name__ == "__main__":
    sys.exit(main())
