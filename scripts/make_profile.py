"""Start-up profile (Foundations fd16): writes the "Glint start" part of app/src/main/baseline-prof.txt.

The profile lists the code the TV prepares ahead of time (instead of while the app starts). The
first part of the file (the list views and the poster loader, from 1.1.0) is kept as it is; this
script rewrites only the part between the two "Glint start" lines: every class of the source files
used to start the app and show Home, with all their methods.

Run after a build, when the start path changes (new files used by the start screen or Home):
    ./gradlew assembleRelease -PglintTest=1
    python scripts/make_profile.py
Then build again: the APK carries the profile in assets/dexopt/baseline.prof.
"""
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
PROFILE = os.path.join(ROOT, "app", "src", "main", "baseline-prof.txt")
SRC = os.path.join(ROOT, "app", "src", "main", "java", "com", "osama", "xtreamtv")
CLASSES = os.path.join(ROOT, "app", "build", "tmp", "kotlin-classes", "release", "com", "osama", "xtreamtv")
PKG = "com/osama/xtreamtv/"

BEGIN = "# ---- Glint start (scripts/make_profile.py): the start screen, Home and what they use ----"
END = "# ---- end of Glint start ----"

# The source files on the way from the TV's launcher to a ready Home (start screen -> Home), and
# what the app sets up while that happens. A file not used at start only makes the profile bigger.
START_FILES = [
    # The app and its set-up (XtreamApp.onCreate).
    "XtreamApp", "Diag", "Redact", "WorkKeys", "Ratings", "RatingsDb", "RatingsFill", "RatingsExtras",
    "PhonePanel", "GlintIdle", "Jobs", "Http", "HangWatch", "StartSpeed", "Net", "MessagePill",
    "RemoteHold", "Updates",
    # Data the start and Home read.
    "Common", "XtreamApi", "Library", "Tmdb", "Taste", "Works", "Versions", "TitleFilter", "Trending",
    "NewEpisodes", "WatchNext", "HomeSnapshot",
    # The start screen and Home.
    "PlaylistsActivity", "HomeActivity", "HomeHero", "HomeIdle", "Appearance", "LookEffects",
    "Glint", "GlintViews", "GlintTopBar", "GlintSound", "GlintArt", "Posters", "PosterImageView",
    "NamePoster", "RatingBadges", "FlowRow", "FocusFx", "FocusGlide", "FocusMap", "PageFade",
    "MiniPlayerBar", "KeyboardGuard",
    # Movies and Series are prepared behind Home (CatalogActivity.warm).
    "CatalogActivity",
    # Added since 18 Nov and used by the start, Home or the catalog pages (5 Dec).
    "HeroArtView", "HeroFacts", "GlintMotion", "GlintState", "GlintWindow", "ContinueCard", "ContinueRow",
    "RowLook", "TitleArt", "TitleOpen", "LoadingLight", "LogoLight", "WatchedMarks", "NameFit", "NameStore",
    "TextRules", "Stores", "HeavyGate", "QuickMenu", "NightComfort", "ArabicLines", "LibraryNote", "TempFiles",
    "StallWatch", "MediaKeys", "Channels", "FamilyReports", "Problem",
]

DECL = re.compile(
    r"^(?:(?:private|internal|public|abstract|open|sealed|data|enum|inner|annotation|value|fun)\s+)*"
    r"(?:class|object|interface)\s+([A-Z][A-Za-z0-9_]*)", re.M)


def top_level_names(path):
    """Classes declared at the top of a source file (not nested: those come with their outer class)."""
    with open(path, encoding="utf-8") as f:
        text = f.read()
    names = set(DECL.findall(text))
    base = os.path.splitext(os.path.basename(path))[0]
    names.add(base + "Kt")  # The file's own functions.
    return names


def main():
    if not os.path.isdir(CLASSES):
        sys.exit("Build first: ./gradlew assembleRelease -PglintTest=1")
    wanted = set()
    for name in START_FILES:
        path = os.path.join(SRC, name + ".kt")
        if not os.path.exists(path):
            print(f"  (no {name}.kt, skipped)")
            continue
        wanted |= top_level_names(path)
    built = sorted(f[:-len(".class")] for f in os.listdir(CLASSES) if f.endswith(".class"))
    chosen = [c for c in built if c.split("$")[0] in wanted]
    lines = [BEGIN]
    for c in chosen:
        lines.append(f"HSPL{PKG}{c};->**(**)**")
        lines.append(f"L{PKG}{c};")
    lines.append(END)

    with open(PROFILE, encoding="utf-8") as f:
        text = f.read()
    if BEGIN in text:
        head = text[:text.index(BEGIN)]
        tail = text[text.index(END) + len(END):] if END in text else "\n"
    else:
        head = text if text.endswith("\n") else text + "\n"
        tail = "\n"
    with open(PROFILE, "w", encoding="utf-8", newline="\n") as f:
        f.write(head + "\n".join(lines) + tail)
    print(f"Glint start: {len(chosen)} classes from {len(START_FILES)} files written to baseline-prof.txt")


if __name__ == "__main__":
    main()
