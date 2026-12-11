# Data check (Foundations fd14)

"Surprises found by the test, not by you." The app counts what is wrong in its library (the movie
and series lists plus what it has learned about each title) and says it in numbers. Counts first,
then at most five example names per problem.

The counting is in `app/src/main/java/com/osama/xtreamtv/DataCheck.kt`; its unit tests in
`app/src/test/java/com/osama/xtreamtv/DataCheckTest.kt` (a small made-up library, no TV needed).

## Where you see it

| Where | How |
|---|---|
| The diagnostics report the TV shares over Wi-Fi | a block "Data check" after the Summary. It uses the lists the app has already read since it started (it never downloads a playlist just for a report): open Movies and Series once before sharing. Example names appear only when the report includes titles |
| The Glint test app | `adb shell am broadcast -a com.osama.xtreamtv.glinttest.DATACHECK`: counts, writes `files/data_check.json` (and the same file in the app's external files folder), logs one line under `GlintData` |
| This computer, on the connected device | `python scripts/test.py data` (runs `scripts/uitest/glint_data_check.py`) |
| GitHub, after each push to `glint` | after the screens walks; its table is on the run's Summary page |

## What each number means

Per type (movies, series):

| Number | In plain words |
|---|---|
| titles | every entry the provider lists, copies included |
| works | the films or series those entries are, after joining copies (the one rule in `Works.kt`) |
| matched to TMDB | entries the app has tied to a TMDB number: they can get scores, a backdrop, a logo, a story |
| matched another way | tied to something else (an IMDb number only) |
| not matched | tied to nothing yet: no scores or official pictures for them |
| works with more than one copy | the film exists in several entries (HD, 4K, dubbed, ...); "largest" shows the ones with the most |
| suspected duplicate works | two works that are probably one film: the same cleaned name and the same year or one year apart, but kept apart (one is matched and the other not, or the years differ). The count is of works caught in such a pair |
| no poster after the whole chain | no picture to try at all, or only pictures on a picture server remembered as failing. A picture address that exists but does not load is not caught here (the app only learns that when it shows it) |
| no backdrop / no logo | no wide picture / no title logo. "Not asked yet" are the ones TMDB was never asked about (not matched, or not shown yet); the rest TMDB answered with none. The examples show those answered first |
| no score | no IMDb or Tomatoes score saved. With no MDBList key ("scores off" in the heading) this is every title |
| no year | no year in the name, the provider's field or the scores service |
| with no episodes read yet (series) | series with no episode saved in the library's episode table. Nothing fills that table yet (fd4 / fd7), so for now this is every series |

For the whole library:

| Number | In plain words |
|---|---|
| picture servers failing | picture servers the app remembers as failing more recently than working, of all it remembers. Never their names |
| took | how long the count took on the TV |

## Limits

The device check (`glint_data_check.py`) compares each number with a limit kept in one table at
the top of the script (`LIMITS`), as a share of the titles (of the works for duplicates and
episodes). Over a limit is a warning (WARN), never a failure: the only FAIL is when the app gave no
report at all. Numbers with no limit (`None`) are printed only: on GitHub there is no TMDB or
MDBList key, so matches, scores, backdrops and logos are always missing there. The first limits
were set by reading `qa/server/big_playlist.py`; tune them after the first run on GitHub.

The script prints counts only. `--examples` adds up to five names per line: do not use it on the
owner's playlist when the output is shared. On this computer the saved `data_check.json` has its
example names removed.

## Hook lines (already in this branch)

Two one-line hooks outside the new files, both in files the main session was not editing:

- `XtreamApp.kt`, in `onCreate` after `Ratings.init(this)`:
  `DataCheck.listenForTests(this)` (does nothing outside Glint test builds)
- `Diag.kt`, in `report()` right after the Summary line:
  `out.append(DataCheck.diagSection(app, includeTitles))`

## Not tested

- Nothing ran on a device: not the broadcast, not reading the JSON back with adb, not the script
  against a real app, not the GitHub step, not the diagnostics block. Only the counting is tested
  (unit tests) and the app builds (`assembleRelease -PglintTest=1`). The script's judging and table
  were tried on a made-up report on this computer.
- The broadcast reaches the app only while it is running (the script starts it when it is not).
- Reading the JSON back: `run-as` works on debug builds (GitHub); on the TV's release test build the
  script reads the app's external files folder instead, which needs Android 10 or older or a shell
  allowed into `Android/data`.
- The diagnostics block counts on the report's own thread: on a 27,000-title playlist it may add a
  few seconds to sending a report (not measured).
