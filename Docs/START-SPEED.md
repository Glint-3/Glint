# Start speed: from the app's start to "Home shown whole"

Foundations fd9, "Kept between starts". Written 2026-11-19 from the code and the `GlintSpeed`
log points; the numbers in brackets are earlier measurements on the owner's TV (memory 290 MB),
not new ones. Target: Home whole within 5.0 s of Home starting (`scripts/uitest/speed_check.py`,
the `GlintSpeed: home <ms>` line). Measured this week: median 5.4 s.

"Saved" in the last column means the step can come from what the TV kept from the last run.

## The steps today (a normal start: one playlist, its Home saved before)

| # | Step | Where | Screen's thread? | Waits for | From saved state? |
|---|------|-------|------------------|-----------|-------------------|
| 1 | Android starts the process, makes `XtreamApp` | `XtreamApp.onCreate` | yes | - | - |
| 2 | Diagnostics, background queue, start-up profile check (30 s later), work keys, ratings store (read on its own thread), phone panel, idle watcher, listeners | `XtreamApp.onCreate` | yes, short each | nothing | - |
| 3 | Picture store index opened | thread `picture-store` | no | disk | saved (Coil disk cache) |
| 4 | Start screen: is there a saved account check that has not run out? | `PlaylistsActivity.openAtOnce` | yes | prefs | **saved** (`Prefs.savedInfo`): no server question |
| 5 | Glint word drawn; Home started **1.5 s later** on a cold start (0 s otherwise), so the word's drawing is done | `PlaylistsActivity.openAtOnce` | animation on the drawing thread | the delay (by design) | - |
| 6 | Home built: layout, rows, hero, idle | `HomeActivity.onCreate` | yes [first frame about 1.9 s after Home starts] | - | - |
| 7 | Home's saved picture read (JSON, a few hundred cards) - **twice** | `HomeSnapshot.load` in `onCreate` and `applySnapshot` | **yes** | disk | **saved** |
| 8 | Every row drawn from the saved picture | `applySnapshot` | yes | step 7 | **saved** |
| 9 | Cover (Glint word) over Home, checks every 100-300 ms | `coverWhileLoading`, `checkLoaded` | yes | step 10-13 | - |
| 10 | Posters of the rows on screen | Coil | no | picture store, network for new ones | mostly saved (disk cache) |
| 11 | Hero picture settled | `HomeHero` | partly | picture | mostly saved |
| 12 | The three whole lists read: channels, movies, series | `Session.all` -> `XtreamApi.streams` | no (Default/IO) | **saved copy on the TV**: compact `.bin` copy when it is current, else the JSON text [movies 6 s as text, 21,900 titles] | **saved** (`cacheDir/lists/<account>/`) |
| 13 | Rows made again from the lists: counts (`Works.count`), Recently added, New episodes, Top rated, suggestions (`Taste.cards`) | `loadCounts`, `recentRow`, `topRow`, `loadNewEpisodes`, `loadSuggestions` | no, but CPU | step 12 | - |
| 14 | "Still": no row changed for 0.7 s (`STILL_MS`), and all rows built | `checkLoaded` | yes | step 13 | - |
| 15 | **Home shown whole** -> `GlintSpeed: home <ms>`; 1.2 s hand-off; Movies and Series prepared behind (`CatalogActivity.warm`) | `checkLoaded`, `handOff` | yes | 10, 11, 14 or 8 s limit | - |
| 16 | `onResume`: saved lists older than 3 h checked with the provider behind the screen | `XtreamApi.refreshOldLists` -> `refreshInBackground` | no | network | - |
| 17 | `onResume` + 1.5 s: lists sorted into categories for Movies, Series, Live | `prepareSections` -> `Session.prepare` | no, but CPU and memory | step 12 | - |
| 18 | Account checked with the provider; message only if it changed | `onResume` | no | network | saved check used until then |

Nothing on this path waits for the provider: the account check, the lists and Home's rows all
come from the TV. The lists are only downloaded on the very first start of a playlist, after
Refresh lists, or when the saved file is missing.

## Where the 5 s goes

1. **Steps 12-14: Home waited for all three lists, every time.** The saved cards keep only what a
   card shows (and the poster it showed, `Ratings.shownPoster`); the rows made from the lists have
   the full titles (plot, categories, the provider's picture). `showRow` compared them with `!=`
   (every field), so every row "changed" when its list arrived, `lastRowChangeAt` moved, and the
   cover stayed up until the last list was read, the rows were made again and 0.7 s had passed.
   So the start was as slow as reading the movie list plus making the rows, though nothing on
   screen changed.
2. **The compact copies went stale after a "no change" check.** When the check behind the screen
   (step 16) found the same list, it touched the list file to mark it fresh; the compact copy was
   then older than the list, so the next start read that list as text again (seconds on the TV).
   This happens to every list older than 3 h: the most likely reason the start drifted up this week.
3. Step 7 on the screen's thread, twice (small; a few hundred cards).
4. Step 17 starting 1.5 s after `onResume`, which is still behind the start screen: it sorted the
   lists into categories while the posters and hero were still coming.
5. Step 16 downloaded each list whole as text and read the saved list whole as text to compare:
   two copies of a 20,000-title list in memory together, on a TV whose limit is 300 MB.

## What fd9 changes (branch `glint-start`)

| Change | Where | Effect |
|--------|-------|--------|
| A row counts as changed only when it **looks** different (another title or order, name, line under the name, progress, score; a channel's logo) | `RowLook.kt`, `HomeActivity.showRow` and `wouldMoveScreen` | Home no longer waits for the lists: it is shown when the saved rows' posters and the hero are in. A row that really changed while the cover is up is still waited for; one that changes after is held until Home is left, as before. |
| A "no change" check also keeps the compact copy current | `XtreamApi.checkList` | The next start reads the compact copies, not the text |
| Lists checked behind the screen: "only if changed" when the provider gives an ETag or Last-Modified (304: nothing downloaded); otherwise streamed into a file with its SHA-1 and compared with the saved list's (kept in `<list>.meta`) | `ListCheck.kt`, `XtreamApi.checkList` | No list downloaded when the provider can say it did not change; never two whole lists in memory |
| Home's saved picture read on a worker thread while the start screen shows, once | `HomeSnapshot.readAhead` (from `XtreamApp`), `HomeSnapshot.load` caches | Nothing read from disk on the screen's thread while Home is built |
| Sorting the lists into categories waits until Home is shown | `HomeActivity.prepareSections` | Less CPU taken from the posters and the hero behind the start screen |

Not changed: the 1.5 s start screen delay (the word's drawing, a design choice), the first start of
a playlist ("Getting Home ready", 64 s on the big test playlist: that is the download itself), the
cover's rules for posters and hero, what any screen shows.

## Log points (`adb logcat -s GlintSpeed:I`)

All "start" lines are on one time line: milliseconds since the app's process started.

    start app created at <ms>
    start app ready at <ms>                     XtreamApp.onCreate finished
    home snapshot read in <ms> ms on <thread> (<n> cards)   should say home-snapshot-read
    start home created at <ms>
    start home drawn from its saved rows at <ms>
    start list live|movie|series ready at <ms> (<n> titles, <ms> ms)
    home <ms> <why> (...)                       unchanged: what speed_check.py reads
    start home shown whole (lists in memory: movie,series|none) at <ms>
    list check <action>: no change|newer list saved|empty answer, old list kept in <ms> ms
    list <type> <n> titles read in <ms> ms     only when a list is read as text (compact copy missing or old)

Before fd9, `home <ms>` came after all three `start list ... ready` lines. After, it can come
before them ("lists in memory: none"), and `list <type> ... read in` should not appear on a
normal start.
