"""The Glint player with remote keys on a device (the Glint test app): a film and a series.

    python scripts/uitest/glint_player_check.py [serial] ["Film name" ["Series name"]]

Film (default Interstellar): Play starts it with no error; Right with the controls hidden jumps and
lands on the second asked (exact seeking, within 1 s); Up shows the controls on Pause; Left reaches
"Audio and subtitles" and OK opens the Sound panel, Back closes it; Settings opens its list with
Subtitle style and Sound in step; the paused screen (test key F4) comes and Back leaves it; the end
screen (test key F11) comes and Back returns to the full video; Back leaves the player for the title
page and the player closes cleanly.
Series (default Breaking Bad): Play starts the episode; 70 s before the end (test key F12) the Next
episode card comes in its last minute and the episode counts as watched.

The series episode is put back too (Start over after the card undoes "watched"; one it had watched before
stays watched). Every OK is pressed only with the highlight confirmed by the player's own test note ("highlight: …").
Pictures go to .uitest/player-check/ to look at. Screen checks (cut text, overlaps, off screen) and
crashes count as failures; sound underruns and stops are listed as notes.
"""
import os
import re
import sys
import time

names = [a for a in sys.argv[1:] if not a.startswith("-") and not re.match(r"^(emulator-\d+|[\w.]+:\d+|\w{8,})$", a)]
FILM = names[0] if names else "Interstellar"
SERIES = names[1] if len(names) > 1 else "Breaking Bad"
sys.argv = sys.argv[:1] + [a for a in sys.argv[1:] if a not in names]

import glint_home_check as g  # noqa: E402
from glint_home_check import report, note, key, front, UP, DOWN, LEFT, RIGHT, OK, BACK  # noqa: E402
import glint_title_check as t  # noqa: E402

S = g.SLOW
F4, F9, F12 = 134, 139, 142
ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
PICS = os.path.join(ROOT, ".uitest", "player-check")
os.makedirs(PICS, exist_ok=True)


def log(tag="GlintPlayer"):
    return [l.split(tag + ":", 1)[-1].strip() for l in g.adb("logcat", "-d", "-s", tag + ":I").splitlines() if tag + ":" in l]


def clear():
    g.adb("logcat", "-c")


def where():
    """The last highlight the player reported, and whether the Sound panel is open."""
    for l in reversed(log()):
        m = re.search(r"highlight: (.*) \| panel open (\w+)", l)
        if m:
            return m.group(1), m.group(2) == "true"
    return None, False


def shot(name):
    g.adb("shell", "screencap", "-p", "/sdcard/glint_player.png")
    g.adb("pull", "/sdcard/glint_player.png", os.path.join(PICS, name + ".png"))


def playing():
    """The player's own media session says it is playing (state 3)."""
    out = g.adb("shell", "dumpsys", "media_session")
    m = re.findall(r"package=" + re.escape(g.PKG) + r"[\s\S]*?state=PlaybackState \{state=\w*\(?(\d+)", out)
    return bool(m) and m[0] == "3"


def in_player():
    return front() == "PlayerActivity"


def ok_on(expected, wait=1.5):
    """OK only when the player says the highlight is on [expected]."""
    w, _ = where()
    if w != expected:
        report(False, f"the highlight is on {w!r}, not {expected!r}: OK not pressed")
        return False
    key(OK, wait)
    return True


def move_to(name, direction, steps=8):
    w, _ = where()
    for _ in range(steps):
        if w == name:
            return True
        key(direction, 0.5)
        w, _ = where()
    return w == name


def wait_for(pattern, seconds):
    for _ in range(int(seconds * 2)):
        hit = [l for l in log() if re.search(pattern, l)]
        if hit:
            return hit[-1]
        time.sleep(0.5)
    return None


def watched_mark(press=None):
    """On a film's title page: opens More and returns "watched" / "not watched" (None if not found).
    With [press] = "Mark not watched", presses it (only with the highlight on it). Back returns to the buttons."""
    for _ in range(6):
        if "More" in t.on():
            break
        key(RIGHT, 0.6)
    if "More" not in t.on():
        return None
    key(OK, 1.5)
    state = None
    for _ in range(6):
        o = t.on()
        if "Mark not watched" in o:
            state = "watched"
            break
        if "Mark watched" in o:
            state = "not watched"
            break
        key(DOWN, 0.5)
    if press and press in t.on():
        key(OK, 1.5)
        return state
    key(BACK, 1.0)
    for _ in range(6):  # back to the main button
        if any(x == "Play" or x.startswith(("Play ", "Continue")) for x in t.on()):
            break
        key(LEFT, 0.5)
    return state


def leave_to_title():
    """Back until the title page, one Back at a time: only while the player is really in front (a screen
    still switching reads as no screen; another Back then walked out to the TV's launcher, 24 Nov)."""
    for _ in range(6):
        f = front()
        for _ in range(8):  # switching: wait for it to settle
            if f is not None:
                break
            time.sleep(0.5)
            f = front()
        if f != "PlayerActivity":
            return
        key(BACK, 0.5)
        # Android can still name the player for a moment after it closed: wait for the change before
        # deciding on another Back (24 Nov: a second Back closed the title page too).
        for _ in range(10):
            if front() != "PlayerActivity":
                break
            time.sleep(0.5)
        time.sleep(1.0)


def play_from_title(what):
    """On the title page: OK on Play or Continue (confirmed) and wait for the player."""
    o = t.on()
    for _ in range(3):  # a page's preview can hide the highlight from the reading: Left stops it
        if o:
            break
        key(LEFT, 0.8)
        o = t.on()
    main = next((x for x in o if x == "Play" or x.startswith(("Play ", "Continue"))), None)
    if not main:
        report(False, f"{what}: the main button is highlighted on the title page ({o})")
        return False
    clear()
    key(OK, 2.0)
    for _ in range(30):
        if in_player():
            break
        time.sleep(0.5)
    started = wait_for(r"^start:", 25 * S)
    errors = [l for l in log() if l.startswith("error ")]
    report(in_player() and started is not None and not errors, f"{what}: Play starts it with no error ({(started or 'no start note')[:90]}{'; ' + errors[0][:80] if errors else ''})")
    return in_player()


def open_title(name, series):
    """Straight to the title page; on the TV the first reading of the whole list can take over 30 s
    after a fresh start, so a second try follows a short wait."""
    if t.open_title_direct(name, series=series):
        return True
    time.sleep(15 * S)
    return t.open_title_direct(name, series=series)


def film():
    if not open_title(FILM, series=False):
        note(f"{FILM!r} could not be opened: the film checks are skipped")
        return
    time.sleep(6 * S)
    before = watched_mark()
    note(f"film before the check: {before}")
    if not play_from_title("film"):
        return
    time.sleep(5 * S)
    # Exact seeking: three jumps with the controls hidden, then the landing is read from the player.
    clear()
    for _ in range(3):
        key(RIGHT, 0.3)
    seek = wait_for(r"seek ready in", 15 * S)
    m = re.search(r"asked (\d+) ms, landed (\d+) ms", seek or "")
    if m:
        asked, landed = int(m.group(1)), int(m.group(2))
        report(abs(landed - asked) <= 1000, f"film: three jumps land on the second asked (asked {asked // 1000} s, landed {landed / 1000:.1f} s)")
    else:
        report(False, f"film: three jumps land on the second asked (no seek note: {seek})")
    time.sleep(2 * S)
    # Controls and the Sound panel.
    clear()
    key(UP, 1.2)
    w, _ = where()
    report(w == "Pause", f"film: Up shows the controls with the highlight on Pause ({w!r})")
    if move_to("Audio and subtitles", LEFT):
        if ok_on("Audio and subtitles", 1.5):
            _, panel = where()
            report(panel, "film: OK on Audio and subtitles opens the Sound panel")
            shot("film_sound_panel")
            key(BACK, 1.0)
            _, panel = where()
            report(not panel and in_player(), "film: Back closes the Sound panel and stays in the player")
    else:
        note("film: this copy has nothing to choose (no Audio and subtitles button): the Sound panel is skipped")
    # Settings.
    if not g.ours_in_front() or not in_player():
        return
    if front() == "PlayerActivity" and where()[0] is None:
        key(UP, 1.0)
    if move_to("Settings", RIGHT, 10) and ok_on("Settings", 1.5):
        seen = set()
        for _ in range(8):
            w, _ = where()
            if w:
                seen.add(w)
            key(DOWN, 0.4)
        w, _ = where()
        if w:
            seen.add(w)
        shot("film_settings")
        report({"Subtitle style", "Sound in step"} <= seen, f"film: Settings lists Subtitle style and Sound in step ({sorted(seen)})")
        # The paused screen never covers the open list (review 24 Nov: OK pressed a hidden line).
        key(F4, 2.5)
        words = [x for x in g.Screen().texts() if x]
        report("You're watching" not in words, "film: the paused screen waits while the settings list is open")
        key(BACK, 1.0)
    else:
        report(False, f"film: the Settings button is reached ({where()[0]!r})")
    time.sleep(7 * S)  # the controls hide by themselves (a second Back could leave the player)
    # The paused screen (test key F4) and Back out of it.
    key(F4, 4.0)
    words = [x for x in g.Screen().texts() if x]
    shot("film_paused")
    report("You're watching" in words and any(" left" in x for x in words), f"film: the paused screen comes, with what is playing and the time left ({[x for x in words if 'watching' in x or ' left' in x]})")
    key(BACK, 1.5)
    report(in_player(), "film: Back leaves the paused screen and stays in the player")
    # The end screen while the credits still play (test key F9: the last 25 s), and Back to the full
    # video (approved 23 Nov: Back grows the video back while it plays; after the real end it leaves).
    if not playing():  # the paused screen left the film paused: the remote's Play key (never OK here)
        key(126, 1.5)
    report(playing(), "film: the Play key plays it again after the paused screen")
    clear()
    key(F9, 1.0)
    end = wait_for(r"^end screen: film", 15 * S)
    time.sleep(1.5)
    shot("film_end_screen")
    report(end is not None, f"film: the end screen comes in the last seconds ({(end or 'no note')[:80]})")
    key(BACK, 2.0)
    report(in_player(), "film: Back on the end screen returns to the full video while it still plays")
    shot("film_after_end_back")
    # Leaving: Back until the title page, and the player closes cleanly.
    clear()
    leave_to_title()
    closed = wait_for(r"^close:", 10 * S)
    if closed is None:
        note("last player notes: " + " / ".join(log()[-5:])[:400])
    report(front() == "TitleActivity", f"film: Back leaves the player for the title page ({front()})")
    report(closed is not None, f"film: the player closes cleanly ({(closed or 'no close note')[:80]})")
    # Put the film back as it was (the jump to its end counted it as watched).
    if front() == "TitleActivity" and before == "not watched":
        time.sleep(3 * S)
        after = watched_mark(press="Mark not watched")
        time.sleep(2 * S)
        now = watched_mark()
        report(now == "not watched", f"film: put back as not watched (was {before}, after the check {after}, now {now})")


def series():
    if not open_title(SERIES, series=True):
        note(f"{SERIES!r} could not be opened: the series checks are skipped")
        return
    time.sleep(7 * S)
    if not play_from_title("series"):
        return
    time.sleep(6 * S)
    clear()
    key(F12, 1.0)  # 70 s before the end
    card = wait_for(r"^next card:.*card Next episode", 30 * S)
    m = re.search(r"left (\d+) s", card or "")
    # Back at once: the card's 10 s ring moves on to the next episode by itself (on the TV the notes are
    # read slowly enough for that to happen first; a picture takes seconds there, so none is taken here).
    if card:
        key(BACK, 1.2)
    report(m is not None and 40 <= int(m.group(1)) <= 62, f"series: the Next episode card comes in the last minute ({(card or 'no card note')[:60]})")
    watched = wait_for(r"^counted as watched", 5 * S)
    report(watched is not None, "series: the episode counts as watched when the card comes")
    # Start over from the settings list: it no longer counts as watched (review 24 Nov). This also puts
    # the episode back as it was.
    if not in_player():
        report(False, f"series: still in the player after Back on the card ({front()})")
    else:
        clear()
        key(UP, 1.2)
        if move_to("Settings", RIGHT, 10) and ok_on("Settings", 1.5):
            if where()[0] != "Start over":
                move_to("Start over", UP, 8)
            if ok_on("Start over", 2.0):
                un = wait_for(r"no longer counted as watched", 8 * S)
                report(un is not None, "series: Start over after the card: the episode no longer counts as watched")
        else:
            report(False, f"series: the Settings button is reached ({where()[0]!r})")
    leave_to_title()
    report(front() == "TitleActivity", f"series: Back leaves the player for the title page ({front()})")


def problems():
    found = set()
    for tag in ("SizeClip", "FocusClip", "UiCheck"):
        for l in g.adb("logcat", "-d", "-s", tag + ":W").splitlines():
            if tag + ":" in l:
                found.add(tag + ": " + l.split(tag + ":", 1)[-1].strip()[:150])
    crashes = [l for l in g.adb("logcat", "-d", "-s", "AndroidRuntime:E").splitlines() if "FATAL" in l]
    return sorted(found), crashes


def main():
    if g.PKG not in g.adb("shell", "pm", "list", "packages", g.PKG):
        print("FAIL Glint test is not installed on this device")
        return 1
    g.cold_start()
    g.adb("logcat", "-b", "all", "-c")
    film()
    found, crashes = problems()
    g.adb("logcat", "-b", "all", "-c")
    series()
    f2, c2 = problems()
    found, crashes = sorted(set(found) | set(f2)), crashes + c2
    report(not found, f"screen checks (cut text, overlaps, off screen): {len(found)} found")
    for l in found:
        note(l)
    report(not crashes, f"crashes: {len(crashes)}")
    t.to_home()
    note(f"pictures: {os.path.relpath(PICS, ROOT)}")
    r = g.results
    print(f"| player | {sum(r)} passed | {len(r) - sum(r)} failed |")
    return 0 if all(r) else 1


if __name__ == "__main__":
    sys.exit(main())
