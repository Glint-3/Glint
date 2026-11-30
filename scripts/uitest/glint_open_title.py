"""Opens a title's page on the emulator (or the TV) by its name, through Search, and prints what
the page shows above its buttons; a picture of it is kept in .uitest/reports/ (never shared).

    python scripts/uitest/glint_open_title.py "Interstellar" [--restart] [--tv] [--series]

Fast on the emulator (owner, 20 Nov): the app is not restarted unless --restart is given (after
installing a new build), and the waits are halved there. Keys are pressed only while the Glint
test app is in front, and OK only with the highlight confirmed.
"""
import os
import re
import subprocess
import sys
import time

args = [a for a in sys.argv[1:] if not a.startswith("--")]
flags = [a for a in sys.argv[1:] if a.startswith("--")]
if not args:
    sys.exit(__doc__)
name = args[0]
on_tv = "--tv" in flags

if not on_tv:
    sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), ".."))
    import emu_fresh
    emu_fresh.fresh(restart=False)  # running; a restart only between pieces of work (owner, 21 Nov)

out = subprocess.run(["adb", "devices"], capture_output=True, text=True).stdout
devices = [l.split()[0] for l in out.splitlines()[1:] if l.strip().endswith("device")]
chosen = [d for d in devices if d.startswith("emulator-") != on_tv]
if not chosen:
    sys.exit("No %s connected." % ("TV" if on_tv else "emulator"))
os.environ["ANDROID_SERIAL"] = chosen[0]
if not on_tv:
    os.environ.setdefault("GLINT_CHECK_SLOW", "0.5")
sys.argv = sys.argv[:1]  # the checks' helper reads a device from the command line otherwise

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import glint_home_check as g  # noqa: E402

D = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", ".uitest", "reports")
S = g.SLOW

if "--restart" in flags or g.front() is None:
    g.cold_start(14)
# Back to Home from wherever the app is (a title page, Search, Movies).
for _ in range(5):
    if g.front() == "HomeActivity":
        break
    g.key(g.BACK, 1.2)
if g.front() != "HomeActivity":
    sys.exit("STOPPED: Home could not be reached (in front: %s)" % g.front())
for _ in range(6):
    s = g.Screen(); f = s.focused()
    if f is not None and s.rid(f).startswith("tile_"):
        break
    g.key(g.UP, 0.8)
for step in range(14):
    s = g.Screen(); f = s.focused()
    if f is not None and s.rid(f) == "tile_search":
        break
    # Right along the tabs; from the buttons past search (the profile, after a fresh start), Left.
    g.key(g.RIGHT if step < 7 else g.LEFT, 0.6)
s = g.Screen(); f = s.focused()
if f is None or s.rid(f) != "tile_search":
    sys.exit("STOPPED: the search button was not reached")
g.key(g.OK, 2.0)
g.adb("shell", "input", "text", name.replace(" ", "%s"))
time.sleep(2.5 * S)
g.adb("shell", "input", "keyevent", "66")
time.sleep(1.5 * S)
s = g.Screen(); f = s.focused()
# On the TV the highlight rests on the "All" tab above the results: down to the first result.
for _ in range(3):
    if f is not None and s.rid(f) != "search_query" and not any(re.match(r"^(All|Movies|Series|Live TV|People)\s*\W\s*\d+$", t.strip()) for t in s.texts(f)):
        break
    g.key(g.DOWN, 0.8)
    s = g.Screen(); f = s.focused()
if "--series" in flags:
    # The series of that name, not a film of it (20 Nov: "Game of Thrones" opened a film first).
    for _ in range(4):
        if f is not None and s.inside(f, "sec_series"):
            break
        g.key(g.DOWN, 0.8)
        s = g.Screen(); f = s.focused()
    if f is None or not s.inside(f, "sec_series"):
        sys.exit("STOPPED: no series result for %r" % name)
    # The series itself, not a talk show or clip about it: the card whose name is the whole name.
    def plain(t):
        import re
        return re.sub(r"[^a-z0-9]+", " ", re.sub(r"\(\d{4}\)", "", t.lower())).strip()
    # --nth=2: the second card of that exact name (two series can share one: the series and a talk show).
    nth = int(next((x.split("=")[1] for x in flags if x.startswith("--nth=")), "1"))
    seen = 0
    for _ in range(12):
        if any(plain(t) == plain(name) for t in s.texts(f)):
            seen += 1
            if seen >= nth:
                break
        g.key(g.RIGHT, 0.6)
        s = g.Screen(); f = s.focused()
    if f is None or not any(plain(t) == plain(name) for t in s.texts(f)):
        sys.exit("STOPPED: no series named exactly %r" % name)
first = name.split()[0]
if f is None or s.rid(f) == "search_query" or first.lower() not in " ".join(s.texts(f)).lower():
    sys.exit("STOPPED: the highlight is not on a result for %r" % name)
g.key(g.OK, 5.0)
if g.front() != "TitleActivity":
    sys.exit("The page did not open (in front: %s)" % g.front())
texts = [t for t in g.Screen().texts() if t]
print("above the buttons:", [t for t in texts if t.startswith(("Audio", "Quality", "Version", "Subtitles"))])
print("buttons:", [t for t in texts if t in ("Play", "Trailer", "My list", "In my list", "More") or t.startswith("Continue")])
shot = os.path.join(D, "title_%s.png" % "".join(c for c in name.lower() if c.isalnum())[:20])
g.adb("shell", "screencap", "-p", "/sdcard/x.png")
g.adb("pull", "/sdcard/x.png", shot)
print("picture:", os.path.relpath(shot))
