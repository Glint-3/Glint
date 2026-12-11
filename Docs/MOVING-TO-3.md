# Moving to Glint 3.0

Glint 3.0 is a **new app** (`app.glint.tv`, its own signing key), not an update of the 2.5 app or of
the Glint test app. It installs beside them and starts empty. Nothing moves over by itself: the
person's data is carried by a backup file, and the library comes from the family library code.
(Corrected 11 Dec 2026. The first version of this page, 18 Nov, described 2.5 updating in place;
that plan was dropped on 29 Nov.)

## Steps on a TV that has the old app (2.5) or Glint test

1. In the old app: Settings → Playlists and backup → Back up or move to another TV. Tick the
   playlists, choose **Save to this TV / USB** (or Send to my phone), and write the code down.
   On a TV with little free room, untick **Include library data**: the file is then a few KB, and
   the library is not needed (step 4). From 3.0.0 the app says so before it starts when there is
   not enough room.
2. Install Glint 3.0 and open it.
3. On its first page choose **Restore a backup**, pick the file (or From my phone) and type the code.
   Playlists and their logins, favourites, My list, Continue watching, where you stopped, watched
   marks and settings come back.
4. Type the **family library code** when Glint asks. Posters, names, scores and matches arrive in
   a few minutes, with no keys. (11 Dec, a new-user run on the test TV: a playlist of 23,656 movies
   and 7,016 series had 87% and 79% matched one minute after Home first opened; the library was
   22 MB.)
5. The old app can be removed once Glint looks right.

Not carried by a backup without the library data: "Wrong title" choices and matches picked by hand.
They travel only inside the library data (a backup with "Include library data", or Settings →
Library and ratings → Back up).

Ways that do **not** work between the old apps and Glint 3.0:

- "From Glint test on this TV" (Library and ratings → Restore): only apps signed with the same key
  may ask each other, and Glint 3.0 has its own key. The line is only shown where it can work.
- Updating in place: the app ID is different, so Android treats Glint 3.0 as another app.

Between two TVs that both run Glint 3.0, **Send to another TV** and **Receive from another TV** work
as before (backup, and library data alone).

## What there is, and where it goes

What a backup file carries. "Before" is what 2.5 does; "now" is Glint 3.0. Backup = the backup
file (Playlists → Backup); Transfer = Send to another TV / to the phone (it sends the same file).

| Piece of data | Where it lives | In backup before | In transfer before | Needed in 3.0 | Now |
|---|---|---|---|---|---|
| Playlists and their logins, which one opens first | settings file `xtream` | yes | yes | yes | yes |
| Settings from 2.x (player, subtitles, theme, sizes…) | `xtream` | yes | yes | yes (the old theme picks the Glint look once) | yes |
| Glint settings (look, sounds, accent, Home rows, quick menu, trailers, Top 10 and Picked kinds) | `xtream` | yes (same file) | yes | yes | yes |
| Playlist avatars | `xtream` `avatar_*` | yes | yes | yes | yes |
| Problem report notes, TV home-screen entries, "settings pinned" mark | `xtream` `diag_*`, `watch_next_*`, `settings_pinned_for` | no (this TV's own) | no | no | no |
| Favourites | `playlist_<id>` `favorites_*` | yes | yes | yes; "the same film in another copy" is worked out from the library | yes |
| Continue watching | `playlist_<id>` `continue` | yes | yes | yes | yes |
| Where you stopped, by copy and by work (`pos_movie_1`, `pos_w:tmdb/movie/603`) | `playlist_<id>` | yes | yes | yes | yes |
| Watched marks, by copy and by work (`w:` keys) | `playlist_<id>` `watched` | yes | yes | yes | yes |
| Hidden, ordered and pinned categories, Not interested, series seen, stream type learned | `playlist_<id>` | yes (pinned categories were missed for the oldest single login: fixed) | yes | yes | yes |
| Which episode of which series an episode is (watched by work, fd4) | store `episode_works` (3.0) | no | no | yes | **yes** |
| New episodes already seen | store `new_episodes` (3.0) | no | no | yes | **yes** |
| Dubbed copies found in the playlist | store `glint_dubbed_refs` (3.0) | no | no | rebuilt from the playlist by itself | no |
| Picked for you, Top 10, likeness copy | `taste_picks`, `trending`, `taste_*.bin` | no | no | caches, made again | no |
| Old picture store | `glint_art_v7` | no | no | replaced by the library's `art` table | no |
| MDBList and TMDB keys | `ratings` | no (on purpose) | no | yes, but typed on each TV | no (on purpose) |
| Fill progress, joined phones, start-up timings, ambient | `ratings_fill`, `phone_panel`, `start_speed`, `ambient` | no | no | this TV's own | no |
| Library: matches (which title is which work) | `titles.db` `titles` | yes, if ticked | yes | yes | yes |
| Library: scores, year, length, trailer, poster, story, language | `works` | yes | yes | yes | yes |
| Library: film series, TMDB name, a series' status, seasons, next and last episode, English name (versions 7–9) | `works` | in the file, **not read** on restore | same | yes | **yes** |
| Library: the owner's "Wrong title" choice, sure matches, picture height, cleaned name, language, CAM, failures (versions 6–9) | `titles` | in the file, **not read** (a newer score could even wipe this TV's own language and film series) | same | yes | **yes**, and this TV's own parts are kept |
| Library: cast, directors, genres, keywords, season years, people's photos | `people`, `work_*` | yes | yes | yes | yes |
| Library: people's film lists | `person_works`, `person_asked` | in the file, not read | same | yes | **yes** |
| Library: pictures chosen per work (backdrop, logo, poster, story) | `art` (3.0) | in the file, not read | same | yes | **yes** (a newer art rule wins) |
| Library: each series' episodes and when each first appeared | `episodes` (3.0) | in the file under this TV's playlist id (unusable elsewhere), not read | same | yes | **yes** (playlists as fingerprints, like titles) |
| Library: picture servers failing lately | `picture_health` (3.0) | in the file | same | no: only the last six hours count, and it can name the provider's own server | left out |
| Library: what it knows about itself (upgrade date, fill progress) | `meta` (3.0) | in the file | same | no | only the file's own facts |

Never in any file: the MDBList and TMDB keys, problem reports. In the library file: no playlist
names, logins or server addresses (a playlist is a one-way fingerprint).

## What changed in the code (18 Nov, fd15)

- **`BackupFormat.kt`** (new, no Android in it, so the computer can test it): how a backup is
  locked and laid out.
  - Without the library a backup is written exactly as 2.5 writes it (one locked piece, "v2"), plus
    the two 3.0 stores. 2.5 can restore it.
  - With the library it is "v3": locked in pieces of 1 MB, each tied to its place and to "the last
    piece", so the TV never holds the whole library in memory, and a copy that stopped early or a
    damaged file is noticed (not taken for a wrong code).
- **`Backup.kt`**: makes and opens files instead of byte arrays (`write`, `openFile`,
  `openLibrary`); carries `episode_works` and `new_episodes` (restore only adds what the TV lacks).
- **`Library.kt`**: the library file is packed (gzip) and leaves out indexes it doesn't need; the
  episodes become per-fingerprint; failing picture servers and the fill's notes are left out.
  Restore reads every part both versions know (works, titles, art, episodes, people's film lists),
  keeps this TV's own parts of a work when the file has newer scores, and still reads 2.5 files.
- **`Transfer.kt`**: what is sent and received goes from a file to a file; the sending app looks
  on its own TV first (Glint test ↔ Glint).
- **`LibraryShare.kt`** (new) and the manifest: the released Glint asks Glint test on the same TV
  for its library. Only an app signed with the same key may ask (checked on each request).
- **`BackupUi.kt`**: every path uses files; "From Glint test on this TV" in Library data → Restore
  (only in the released app, only when Glint test is installed).
- **`PlaylistsActivity.kt`, `SettingsActivity.kt`**: save and open through files, off the screen's
  thread; library files are written packed.
- **`Common.kt`** (`Prefs`): the work-key backfill and a watched mark made on screen take turns
  (before, a mark made or removed while the backfill ran could be lost).
- **`XtreamApp.kt`**: tells `LibraryShare` when the library can be opened.
- Tests: `BackupFormatTest` (18 checks, made-up data), `scripts/uitest/moving_check.py` in level
  `golden`, one line in `TESTS.md`.

### Size (about 28,000 titles)

Measured on a made-up library built to be on the heavy side (28,355 titles of one playlist, every
one matched and complete: story, 12 cast, 8 keywords, pictures, and 25 episodes for each of 7,855
series): the database is about **118 MB** on the TV; the library file is now about **37 MB**
(34 MB without episodes). Two such playlists: about 152 MB → about 46 MB. A real library is smaller
(real names and stories pack better than the made-up ones).

Before, a backup with the library put the whole database in memory as text (for this size about
160 MB of text, several copies at once): likely to run out of memory on the TV. Now it is read and
written 64 KB at a time, locked 1 MB at a time.

### 3.0 files on 2.5

| What | On 2.5 |
|---|---|
| 3.0 backup without the library | restores: playlists, favourites, progress, settings. 2.5 skips the 3.0 stores and the work keys (`w:`), and keeps the Glint settings unused. |
| 3.0 backup with the library | "This backup is from a newer version of the app"; nothing changes. Untick "Include library data" to make one 2.5 can read. |
| 3.0 library file (.xtlib) | "This is not a library data file"; nothing changes. |
| 3.0 TV sends to a 2.5 TV | a backup without the library is accepted; with the library, or library data alone, the 2.5 TV refuses it ("didn't accept it"). |
| 2.5 to 3.0 | everything is accepted: 2.5 backups (with their library), 2.5 library files, 2.5 TVs sending. |
