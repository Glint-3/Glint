#!/usr/bin/env python3
"""Build check: focus growth and clipping live in FocusFx.kt only (see the comment there).

One-off scaling or clip changes are how highlighted items kept getting cut off, so they fail CI.
"""
import glob
import os
import re
import sys

ROOT = os.path.join(os.path.dirname(__file__), '..', 'app', 'src', 'main', 'java', 'com', 'osama', 'xtreamtv')
ALLOWED = {'FocusFx.kt'}
# Not focus growth: the player's seek bar and thumb; the picture of the page left lifting away (page switch);
# the end screen's video moving into the corner (VideoCorner, 23 Nov).
# the library page's step marks popping in when a step is done (GlintLibraryActivity, 25 Nov; not focus growth).
# the thin line of time left under "OK to undo" (MessagePill, 3 Dec).
# the posters coming into the wall of the new-playlist page (GlintNewPlaylistActivity, 6 Dec; not focus growth).
ALLOWED_LINES = {'VodControls.kt', 'PageFade.kt', 'VideoCorner.kt', 'GlintLibraryActivity.kt', 'MessagePill.kt',
                 'GlintNewPlaylistActivity.kt'}
PATTERN = re.compile(r'\bclipChildren\s*=|\bclipToPadding\s*=|\.scaleX\(|\.scaleY\(')

problems = []
for path in sorted(glob.glob(os.path.join(ROOT, '*.kt'))):
    name = os.path.basename(path)
    if name in ALLOWED or name in ALLOWED_LINES:
        continue
    with open(path, encoding='utf-8') as f:
        for number, line in enumerate(f, 1):
            if PATTERN.search(line):
                problems.append(f'{name}:{number}: {line.strip()}')
if problems:
    print('Use FocusFx / FocusBox instead of these:')
    print('\n'.join(problems))
    sys.exit(1)

# One colour rule (owner, 27 Nov): every accent is the chosen colour (?attr/appAccent / R.attr.appAccent). Royal
# written out by hand stays only where it is the Royal choice itself: its style, its token, the Royal dot in
# Settings, and the sliding progress piece that is tinted with the accent where it is shown.
ROYAL = re.compile(r'2F5BD8|R\.color\.g_royal|@color/g_royal', re.IGNORECASE)
ROYAL_OK = {'glint_tokens.xml', 'themes_glint.xml', 'Appearance.kt', 'g_progress_slide.xml'}
ROYAL_OK_LINES = ('private fun accentColor(',)
MAIN = os.path.join(os.path.dirname(__file__), '..', 'app', 'src', 'main')
royal = []
for path in sorted(glob.glob(os.path.join(MAIN, 'java', '**', '*.kt'), recursive=True) + glob.glob(os.path.join(MAIN, 'res', '**', '*.xml'), recursive=True)):
    name = os.path.basename(path)
    if name in ROYAL_OK:
        continue
    with open(path, encoding='utf-8') as f:
        for number, line in enumerate(f, 1):
            if ROYAL.search(line) and not any(ok in line for ok in ROYAL_OK_LINES):
                royal.append(f'{name}:{number}: {line.strip()[:120]}')
if royal:
    print('Use the chosen colour (?attr/appAccent, themeColor(R.attr.appAccent)) instead of Royal written out:')
    print('\n'.join(royal))
    sys.exit(1)
print('Focus check passed.')
