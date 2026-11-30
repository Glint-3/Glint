"""Settings: every setting the page changes is read somewhere else in the app (otherwise it does nothing).

    python scripts/settings_scan.py

Reads SettingsActivity.kt for what each line writes (prefs.x = ..., Ratings.x = ..., Diag.x = ..., and the
set...() helpers it calls), then looks for a reader in the other app files. Prints one line per setting.
"""
import os, re, sys
ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "app", "src", "main", "java", "com", "osama", "xtreamtv")
src = open(os.path.join(ROOT, "SettingsActivity.kt"), encoding="utf-8").read()
others = {}
for f in os.listdir(ROOT):
    # 2.x pages Glint no longer opens: a setting read only there does nothing in 3.0 (27 Nov: the Live TV
    # preview switch was read only by the old list).
    if f.endswith(".kt") and f not in ("SettingsActivity.kt", "BrowseActivity.kt", "DetailsActivity.kt"):
        others[f] = open(os.path.join(ROOT, f), encoding="utf-8").read()
written = set(re.findall(r"\b(prefs|Ratings|Diag)\.(\w+)\s*=(?!=)", src))
# The set...() helpers: their getter is the thing to find a reader for.
helpers = {"GuideSources.setArabicTitles": "GuideSources.arabicTitles", "GuideSources.setOffsetHours": "GuideSources.offsetHours",
           "LibraryUpdate.setShare": "LibraryUpdate.shareOn", "LibraryUpdate.setNick": "LibraryUpdate.nick"}
bad = 0
rows = []
for owner, name in sorted(written):
    pat = re.compile(r"\." + re.escape(name) + r"\b(?!\s*=[^=])")
    readers = []
    for f, text in others.items():
        if f == "Common.kt" and owner == "prefs":
            # The definition itself does not count; another use inside Common.kt does.
            uses = [m for m in pat.finditer(text) if not re.search(r"(var|val)\s+" + re.escape(name) + r"\b", text[max(0, m.start() - 20):m.end()])]
            if len(uses) > 0: readers.append(f)
            continue
        if f in ("Ratings.kt", "Diag.kt") and owner in ("Ratings", "Diag") and f.startswith(owner):
            # Inside its own object a property is read without its name in front.
            if re.search(r"(?<![\w.])" + re.escape(name) + r"\b(?!\s*[:=(])", text.split("var " + name, 1)[-1]): readers.append(f)
            continue
        if pat.search(text): readers.append(f)
    ok = bool(readers)
    bad += 0 if ok else 1
    rows.append(("OK  " if ok else "NONE") + f"  {owner}.{name}" + (f"  read in {', '.join(sorted(readers)[:4])}" if ok else "  is read nowhere else: the setting does nothing"))
for call, getter in helpers.items():
    if call in src:
        g_owner, g_name = getter.split(".")
        # In its own file the definition does not count; a second use there does.
        readers = [f for f, t in others.items() if len(re.findall(r"\b" + re.escape(g_name) + r"\(", t)) > (1 if f == g_owner + ".kt" else 0)]
        ok = bool(readers)
        bad += 0 if ok else 1
        rows.append(("OK  " if ok else "NONE") + f"  {getter}" + (f"  read in {', '.join(sorted(readers)[:4])}" if ok else "  is read nowhere else"))
print("\n".join(rows))
print(f"\n{len(rows)} settings checked, {bad} read nowhere")
sys.exit(1 if bad else 0)
