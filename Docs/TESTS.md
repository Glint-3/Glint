# Tests

Two places run tests. Both write a report in the same layout: a table of what passed and failed,
then the failures, then measurements and pictures.

## Where the tests stand (3.0, Glint)

**Which device (owner, 20 Nov 2026).** During a step, the screen checks run on the Android TV
emulator on this computer: `python scripts/test.py home --emulator` (and `movies --emulator`);
the speed check is skipped there, because the laptop is far faster than the TV. At a step's close,
and when a change touches the start or scrolling, the full checks with the speed check run on the
TV: `python scripts/test.py home` and `python scripts/test.py movies`. Every run names its device.

The 3.0 redesign replaces every screen, so the tests are rebuilt **screen by screen, as each step of
the plan closes**. Each closed screen gets one check that runs in both places: on the owner's TV
(`python scripts/test.py home`) and on GitHub after each push to `glint`.

| Step | Screen | Its check | On the TV | On GitHub |
|---|---|---|---|---|
| 2 | Home, quick menu | `glint_home_check.py`, `speed_check.py` | yes (26 checks) | yes (speed is TV only) |
| 3 | Movies and Series | `glint_pages_check.py movies` and `series` (`python scripts/test.py pages`); `glint_catalog_check.py` (`python scripts/test.py movies`, needs genres) | yes | yes: the Movies and Series walks, on a made-up playlist of 20,500 movies and 7,200 series |
| 3 | Speed on a huge playlist | `glint_perf_check.py` (`python scripts/test.py perf`) | yes | yes, same playlist |
| 4 | Title page | `glint_title_check.py` (`python scripts/test.py title`) | yes | not yet |
| 5 | Player | `glint_player_check.py` (`python scripts/test.py glint-player`) | at the step's close | not yet |
| 6+ | Live TV, Search, Settings | to write when each step closes | | |

The older checks below (levels `quick`, `push`, `look`, and the GitHub suite T01–T13) were written
for the 2.x screens. They still guard `main` (2.5.x) until 3.0 is released. On the `glint` branch
they are **retired**: not run, not updated, and removed in the clean-up before the release once
every screen has its new check.

## On GitHub (by itself)

| When | What | Report |
|---|---|---|
| Every night, if `Test` changed that day (`3 Night Tests`) | **Screens** and **Small TV** (1.5 GB of memory): Home, Movies and Series with the remote keys, then the **data check** (`qa/glint-on-emulator.sh screens`); about 25 min each | the run's Summary page |
| The same night | **Speed**: start, first rows, page switch, memory read all through with the screen it peaked on (`qa/glint-on-emulator.sh perf`); red on memory over 400 MB; frames are written down, never judged; about 12 min | the run's Summary page |
| The same night, last | **Long Run** (`glint_long_run.py`, 150 min, 2 GB of memory): the same round over and over; memory at rest, Movies' opening time and storage, last quarter against the first; trends are told, not red, until enough nights are known; nightly until one week after the first release | the run's Summary page |
| All four | Red on: a failed check, a check that did not run to its end, a crash, a freeze (not responding: the stall gate), or the TV closing the app while it is on screen | "Red: what needs fixing", first on the Summary page |
| After every push to `main` | Short list: data, Live TV, new features (T11, T12), Settings, old themes moving to Default, bad network, biggest sizes (`qa/shards.py`, `PUSH_SHARDS`) | branch `qa-report-push` |
| Wednesdays 02:00 Riyadh | Full suite T01–T13 (`app/src/androidTest/.../qa`) | branch `qa-report` |
| `[full qa]` in a push's commit message | The full suite right after the short list | branch `qa-report` |

Both Glint jobs use the fake server's **big** playlist (`qa/server/big_playlist.py`): 20,500 movies and
7,200 series, all made up from a fixed seed, so every run gets the same playlist and the numbers can
be compared run to run. It has what real playlists have: Arabic and Turkish names, a few hundred
films with several copies (1080p, 4K, CAM, "007_" in front), years, dates, seasons and episodes, a
picture for every title (drawn by the fake server), some missing. No real server, login or title.
Each job keeps its videos (the first 3 minutes of each walk), pictures of what failed and the log
for a week: the run's page, "Artifacts", `glint-screens` / `glint-perf`.

The emulator has no graphics card and shares a machine, so its speed numbers are slow and uneven:
they are for comparing one push with the last, not for judging the TV. Only gross problems turn
the speed job red.

It only warns: the APK is published whatever the tests find. Every push to `main` also publishes a
new APK, even when only tests changed.

## On this computer (the emulator), one command

```
python scripts/test.py <level>
```

| Level | When | Checks it runs | Time |
|---|---|---|---|
| `quick <screens…>` | While working on one change | screens-few, contrast, ratings | 3–4 min |
| `push` | Before a push | screens (with contrast and sizes), focus, home-rows, speed | about 16 min |
| `player` | Player changes (2.x, retired on glint) | player | about 8 min |
| `glint-player` | Glint player (3.0): a film and a series (default Interstellar and Breaking Bad; other names after the level), on the connected device with the Glint test app | player-glint | about 5 min |
| `look` | Colours, themes, backgrounds, scrolling | contrast, colours, themes, backgrounds, scrolling, episodes | about 15 min |
| `movies` | Glint Movies page (3.0), on the connected device with the Glint test app | movies-glint | about 5 min |
| `title` | Glint title page (3.0): a film and a series opened through Search (default Interstellar and Breaking Bad), and the one pill of sound and subtitles with its panel on a series that has several copies (default Game of Thrones; skipped with a note when it has nothing to choose); other names after the level, on the connected device with the Glint test app | title-glint | about 5 min |
| `home` | Glint Home (3.0), on the connected device with the Glint test app | home-glint, speed | about 6 min |
| `pages` | Glint Home, Movies and Series walks (the ones GitHub runs), on the connected device | home-glint, movies-walk, series-walk | about 20 min |
| `perf` | Glint speed, smoothness and memory, on the connected device | perf | about 8 min |
| `data` | Data check (Foundations fd14), on the connected device with the Glint test app: counts of what is wrong in the library (not matched, suspected duplicates, no poster, backdrop, logo, score or year, series with no episodes read, failing picture servers), each against a limit kept at the top of `glint_data_check.py`; warns only. What each number means: `DATA-CHECK.md` | data | about 2 min |
| `golden` | Title-name, category-name and channel-name rules (Foundations fd2, fd10, fd13): 320 tricky names in `qa/golden/titles.json`, the clean name and "the same title" for each; no TV or emulator. Mistakes already known are in `qa/golden/REPORT.md` and do not fail it; a name that worked and went wrong does. Category names: 200 made-up names in `qa/golden/categories.json`, what `CategoryMap` reads from each (the name to show, genres, origin, dubbed or subtitled, kinds, adult, quality) and which are one category; all must pass. Live channel names (fd13): 227 made-up names in `qa/golden/channels.json`, what `Channels` reads from each (key, name to show, quality, backup, timeshift, country), which are one channel, copies best first and the guide id, plus the shared guide's rules (`GuideRulesTest`); Moving to 3.0 (fd15): `BackupFormatTest`, 18 made-up cases: a 2.5 backup opens, a 3.0 one without the library stays readable by 2.5, one with the library (in pieces) opens whole and refuses a wrong code or a cut-short file (`MOVING-TO-3.md`) | golden, golden-categories, golden-channels, moving | about 1 min |

**speed** (`scripts/uitest/speed_check.py [serial]`): three cold starts of the Glint test app, then
four moves along the first row. Warns when Home takes longer than 5 s to be shown whole after it
starts, or the hero longer than 0.9 s to show the next title (both tuned on the owner's TV,
2026-11-14). It reads the app's `GlintSpeed` lines and touches only the Glint test app. Since 2026-11-15 it also
guards smoothness: the start screen's hand-off (glide and lift) must draw 45 frames a second or more,
and Home drawn whole must take 18.5 ms a frame or less (the test app's `DRAW` broadcast; add
`--es hide <view ids>`, `--ez scale true` or `--ez veil true` to see what a part costs).

`python scripts/test.py list` shows every check with its last result. `python scripts/test.py stop`
stops a run and puts the emulator back. Reports: `.uitest/reports/<date>-<level>.md` (never committed).

When the owner says "push", they choose: no tests, `quick`, `push`, `player` or `look`.

## Every check

| Check | What it checks | Review items | Script (`scripts/uitest/`) |
|---|---|---|---|
| screens | Every screen in Default and Glass: highlight cut off, crashes, changes from the saved pictures | 1.1C–1.1Z | `run.py push` |
| screens-few | Only the named screens, Glass with Lift | | `run.py quick` |
| sizes | Every screen at the biggest interface and text sizes: cut text | size rule | `size_check.py` |
| focus | Where the highlight lands on Home, Settings, Movies, the avatar picker | 1.1C, 1.1S–1.1Z | `focus_checks.py` |
| home-rows | Recently added switches in H1–H4, also after a restart | 1.1T(a) | `recent_rows.py` |
| ratings | Settings › Ratings before and after a key, the key window and phone page, a made-up key refused and not saved, scores on posters, no provider ★. The owner's key is put aside and brought back | 1.1E | `ratings_checks.py` |
| home-glint | Glint Home with remote keys on a device: Home in front after a cold start, no row moving after it is shown, the Top 10 Movies / Series switch (changes the row, lands on the tab that is on, also after a restart, Back goes to the first row), the quick menu (opens on its first option, Up to Resume, Down stays inside, Right and Back close, sleep timer steps), INFO on the Movies page. Only moves around; puts back what it changes | 3.0 Home | `glint_home_check.py` |
| movies-walk, series-walk | Glint Movies / Series page on any playlist: opens on its first row, along a row and back, the quick menu has Sort and Filter only inside "All …" (and Sort steps there with the menu open), row by row down to "All movies" / "All series", its line stays pinned, the letters strip and its sets, Sort on the line, the Filter panel (sections, choices, Back closes it), Back level by level to Home, "Press Back again to exit" on Home. After every key: a visible highlight, no empty row, still in the app | 3.0 Movies and Series | `glint_pages_check.py movies` / `series` |
| data | What is wrong in the library, in counts: titles and works per type, matched to TMDB or not, works with several copies, suspected duplicates, no poster after the whole chain, no backdrop, no logo, no score, no year, series with no episodes read yet, picture servers remembered as failing, how long it took. Limits in one table at the top of the script; warns only (`DATA-CHECK.md`) | fd14 | `glint_data_check.py` |
| player-glint | Glint player with remote keys, a film and a series: Play starts with no error; three jumps with the controls hidden land on the second asked (within 1 s); Up shows the controls on Pause; Audio and subtitles opens the Sound panel and Back closes it (skipped with a note when the copy has nothing to choose); Settings lists Subtitle style and Sound in step; the paused screen (test key F4) and Back; the end screen (F11) and Back to the full video; Back leaves for the title page and the player closes cleanly; on the series, 70 s before the end (F12) the Next episode card comes in the last minute and the episode counts as watched; no cut text, overlaps or crashes. Every OK only with the highlight confirmed by the player's test note. Pictures in `.uitest/player-check/`. It puts back what it marks: the film as not watched (if it was), the episode by Start over after the card; Continue watching may still move to the series' next episode, so on the TV pick a series the owner has finished or does not watch. Also: the paused screen waits while the settings list is open | 3.0 Player | `glint_player_check.py` |
| perf | First start, cold start to Home shown, Movies and Series first rows, page switch, 20 rows down and 20 posters along a row frame by frame (share of frames over 34 ms and 50 ms, frames over 100 ms), memory. Red only on a crash or memory over 400 MB | 3.0 motion | `glint_perf_check.py` |
| contrast | Text against what it sits on, every theme, at least 4.5:1 (no emulator) | 1.1R | `check_contrast.py` |
| colours | Colour table with contrast ratios, every theme (no emulator) | 1.1R | `colour_table.py` |
| player | Seeking and the bubble, OK, resume, screensaver, tracks, picture, login keyboard | 1.1I, 1.1J, 1.1M, 1.1P, 1.2A, 1.2B | `player_checks.py` |
| themes | Pictures: playlists, Home, Settings, player in 6 themes | 1.1R | `theme_matrix.py` |
| backgrounds | Pictures: Home with every Default background and colour | 1.1Y | `bg_grid.py` |
| scrolling | Holding Down through Movies and Series: frames, stutters, picture times | 1.1D | `scroll_perf.py` |
| episodes | Holding Right along a 300-episode row: frames, stutters, how far it got | 1.1F | `episode_perf.py` |

During the build: `scripts/check_focus.py` (focus growth only in FocusFx.kt) and the unit tests in
`app/src/test`: report cleaning (no addresses or logins in diagnostics reports) and clean titles
(the release year goes, a number that is part of the name stays).

Added 2026-11-20, all in `app/src/test`, all run with the unit tests (`./gradlew testReleaseUnitTest -PglintTest=1`):
- `LibraryUpgradeTest`: a library as 2.5.2 left it (version 8) is opened by today's app. Nothing 2.5.2
  saved may change, everything newer must be there, a second opening changes nothing, an upgraded
  library has the layout of a new one, and one copy only is kept before the upgrade. (Runs a real
  database on the computer through Robolectric; the first run downloads it.)
- `HarvestDecideTest`: the one function that matches a title against the library's clues: each
  rule, their order, and what must never match.
- `PersonPageTest`: the person page's rules on made-up TMDB answers: one credit per title (talk
  shows, news and minor jobs left out), the kept form, the known-for, born and bio lines, tabs only
  for the kinds they have, only their titles in the playlist, best known first, and which person
  of a search is the one on the card.
- `HarvestTest`, `AlternateNamesTest`: one answer of TMDB sorted onto the library's shelves; the
  other readings of a name and what a category says of the year.
- `TitlePlanTest`, `MissingTitleTest`: the title page's buttons and rows; the page of a title not in
  the playlist (its trail, chips, language name) and "Watch for it" (an arrived title stands first in
  "New since your last visit" for a week, then leaves the list).

The matching bench is a measurement, not a test of the build: `python scripts/bench.py` runs the
app's own matching on this computer against the film numbers the providers themselves give (catch
rate and wrong rate, a playlist "never seen"). Its data is copied from the TV by the BENCH test
broadcast into `.uitest/bench/` (never in git). `scripts/bench_advance.py`, `bench_read.py` and
`advance_pack.py` read the best known films from TMDB and pack them as a library file of clues;
the TMDB key is read from a file outside the project and is never printed.

## Rules for the checks

- They use the fake server (`mock_server.py`) and a fake playlist. The owner's real playlists are hidden
  while a check runs and put back after, so no server name or login ever appears in a picture or report.
- A new feature's check goes into the list above and into a level, not into a separate one-off script.
- When the app changes on purpose, the check changes in the same commit (an out-of-date check is a bug).
