# Xtream TV Player — project brief

Android TV IPTV player that logs in with **Xtream Codes** (server URL + username + password).
The owner and the family install it on **Android TVs**. The repo is public; never commit credentials, keys or signing files.

## Build environment
- GitHub: account `Glint-3`, repository `Glint`, public. Two branches only: `Test` (the work being tested) and `Main` (the clean released app). Names on GitHub start each word with a capital letter. `GUIDE.md` explains the pages.
- Three workflows in `.github/workflows/`: `1 Check` (every push: nothing private, the highlight rule, unit tests), `2 Test Build` (every push to Test; the app file stays with the run, no release), `3 Night Tests` (once a night if Test changed: pretend TVs with the made-up playlist). A release is not a workflow: it is built and signed on the owner's computer with `python scripts/release.py <version>` (owner, 10 Dec), on the owner's word.
- Workflows never write to the repository (no bot commits, no report branches) and none publishes a release. No workflow starts another.
- Pushes only on the owner's "push"; releases only on the owner's "release". A few pushes a day at most.
- The signing keys are never in the project and never on GitHub: they and their passwords (`local.properties`) live on the owner's computer only. `app/glint.keystore` signs Glint 3.0 (`app.glint.tv`; made once with `scripts/make_key.py`), `app/release.keystore` signs the Glint test app (the key the TVs' test app was installed with). Without a key a build is signed with Android's debug key (enough for tests). `minifyEnabled false` for now.
- Commit the Gradle wrapper (`gradlew`, `gradle/wrapper/*`). `lint { checkReleaseBuilds = false; abortOnError = false }`.
- Local builds for a TV: `./gradlew assembleRelease -PglintTest=N -PbuildNumber=N`.

## Stack (keep conservative — must compile first time on CI)
- Kotlin, classic Android Views (RecyclerView + findViewById), AppCompat `Theme.AppCompat.NoActionBar`, dark UI.
- AGP 8.7.x, Kotlin 2.2.x, compileSdk 36 / targetSdk 35, **minSdk 23** (Android 6; owner, 2026-11-21: needed by Media3 1.9 and later).
- Media3 ExoPlayer **1.10.1** (`media3-exoplayer`, `media3-exoplayer-hls`, `media3-ui`, `media3-inspector`), Coil 2.x for images,
  - Not 1.11.x until checked again: its Matroska chapter reading refuses files whose chapter marks are malformed ("Element 128 must be in an EditionEntry"), which this provider's MKV files have (2026-11-21).
  coroutines + `lifecycleScope`, networking with `HttpURLConnection` + `org.json`.

## Manifest must-haves
- `android:usesCleartextTraffic="true"` — most Xtream servers are plain `http://`.
- `INTERNET` permission; `uses-feature android.software.leanback required=false`,
  `android.hardware.touchscreen required=false`.
- Launcher activity has both `LAUNCHER` and `LEANBACK_LAUNCHER` categories; provide `android:banner` (320x180 PNG) and an icon.

## Xtream Codes API
Base = `http(s)://host:port`. All calls: `{base}/player_api.php?username=U&password=P[&action=...]`
- no action → `user_info` (auth==1, status, exp_date unix ts or null, max_connections, active_cons, allowed_output_formats) + `server_info`
- `get_live_categories`, `get_live_streams[&category_id=]`
- `get_vod_categories`, `get_vod_streams[&category_id=]`, `get_vod_info&vod_id=`
- `get_series_categories`, `get_series[&category_id=]`, `get_series_info&series_id=`
  - `episodes` is usually an object keyed by season number (`{"1":[...]}`) but sometimes an array of arrays — handle both.
- `get_short_epg&stream_id=&limit=2` → `epg_listings[]`, `title`/`description` are **base64**.
Stream URLs (URL-encode user/pass path segments):
- Live: `{base}/live/U/P/{stream_id}.m3u8` (use `.ts` if `allowed_output_formats` lacks m3u8; on player error fall back m3u8 → ts once)
- Movie: `{base}/movie/U/P/{stream_id}.{container_extension}`
- Episode: `{base}/series/U/P/{episode_id}.{container_extension}`
JSON quirks: ids/numbers may arrive as strings or ints; fields may be null — parse defensively.
Login input: accept `host:port`, with/without scheme or trailing slash, and also a pasted
`get.php?username=..&password=..` M3U link (auto-extract username/password).

## Player
- `DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true)` + a custom user agent.
- Live: hide controller; D-pad Up/Down and CHANNEL_UP/DOWN zap through the current category;
  OK shows an overlay with channel name, logo, Now/Next EPG. Show a clear error message on failure.
- VOD/episodes: standard controller; save and resume playback position per item.

## Screens
1. Login (saved in SharedPreferences; skip if already logged in and still valid).
2. Home: Live TV / Movies / Series tiles + account info (status, expiry, connections) + Logout.
3. Browse (per type): categories column on the left (incl. "All" and "★ Favorites" for live),
   channel list or poster grid on the right, search box filtering the current list.
   Long-press OK on a channel toggles favorite.
4. Details: movie (poster, plot, rating, Play/Resume) and series (seasons → episodes).
5. Player as above.
All items must be focusable with a visible focus highlight (D-pad only, no touch).

## Design (3.0, "Glint")
- `Docs/DESIGN.md` is the design guide: looks, colours, type, spacing, pills, chips, symbols, highlight, loading shapes, sounds, trailers. Build screens from `Glint.kt` and the `GText.*` styles; add a new piece to the guide first.
- Work happens on the `Test` branch (30 Nov: a fresh start for the new GitHub account; the full earlier history is kept on this computer as the local branch `old-history`, and 2.5.x as `old-2.5`). `Main` receives `Test` only at a release.
- No emoji in app screens, no brand logos (IMDb, Rotten Tomatoes, Dolby, awards): words and `ic_g_*` symbols.

## Size rule (all themes)
- Interface size and text size multiply; `Look.wrap` limits the two together (`MAX_COMBINED_SIZE`). Layouts must fit at that limit.
- Anything holding text grows with it: use `minHeight`, not a fixed height, when a label can wrap to two lines.
- Short labels (names, buttons, tabs) always show in full: give them room or let the row scroll. "…" (the theme default) is only for long content titles.
- A row of choices fits on screen (use `FlowRow`: one row when it fits, a second only when needed): nothing is left half cut at the edge. A word never breaks in two.
- Debug builds log `SizeClip` for cut text. `python scripts/uitest/size_check.py` walks the screens at the biggest sizes, and `python scripts/test.py push` runs it too.

## Tests
- All tests and when they run: `Docs/TESTS.md`. On this computer, one command: `python scripts/test.py home` for Glint (3.0); the 2.x levels `quick|push|player|look` are retired. Each Glint screen gets its check when its step closes, run on the TV and, at night, on GitHub's pretend TVs (`Docs/TESTS.md`).
- A new feature's check joins a level in `scripts/test.py` and the list in `Docs/TESTS.md`, never a separate one-off script.
