# Moving to 3.0 (Foundations fd15)

What the owner's 2.5 data becomes in 3.0, what Backup and "Send to another TV" carry, and how the
library filled in the Glint test app gets into the released Glint. Built 2026-11-18 on branch
`glint-moving`.

## The owner's steps at the release (same TV)

1. Update Glint (the normal app) to 3.0 the usual way. Playlists, favourites, Continue watching,
   where you stopped, watched marks, settings and the app's own library come over by themselves.
2. In Glint: **Settings → Ratings → Library data → Restore → From Glint test on this TV**. Wait for
   "Library data restored" (it can take a minute or two). Then close and open Glint once.
3. That's it. Glint test can be removed later, once Glint looks right.

Safety copy when the fill is done (before the release): in **Glint test**, Settings → Ratings →
Library data → Back up → Save to this TV / USB. That file can be restored in Glint the same way
("From this TV / USB") if step 2 is not possible.

Other ways still work: Library data → Back up → **Send to another TV** in one app and **Receive from
another TV** in the other now also works on the same TV (the sending app looks on its own TV first).

## What there is, and where it goes

"Before" is what 2.5 (and 3.0 before this change) does; "now" is after fd15. Backup = the backup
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

## What changed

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

## First start of 3.0 over 2.5 (same app, an update)

In order:

1. App start (`XtreamApp`): `WorkKeys.init`, then `Ratings.init` reads the library on a background
   thread. The first open of `titles.db` calls `RatingsDb.keepCopyBeforeUpgrade` (copies the file to
   `titles-before-v9.db`), then the upgrade 8 → 9 runs: it only adds tables and columns.
2. `pinSettings` writes down every setting's current value once, so 3.0's defaults never change what
   the owner had.
3. The first screen: `moveToGlint` picks the Glint look from the old theme, once.
4. Home, after 2.5 s of rest: `Prefs.backfillWorkKeys` adds work keys to the watched marks and
   places of the playlist in use (only adds; nothing happens until the library is in memory and a
   title is matched; it runs again later). Favourites need no backfill: "the same film" is worked
   out each time from the library.

What could lose data, and what was done:

| Risk | Status |
|---|---|
| A watched mark made or removed while the backfill ran was overwritten by the backfill's older copy | fixed here (`Prefs`, a lock) |
| The safety copy before the upgrade skips `titles.db-journal`: if 2.5 was stopped in the middle of a write, the copy may be half a write behind (the live file itself is fine: SQLite finishes or undoes the write when it opens) | main session: hook line 1 |
| `titles-before-v9.db` is never deleted (as big as the library, about 100 MB) | not a loss; main session: hook line 2 (clean-up r13) |
| After a library restore, pictures remembered as "none" for a title stay "none" until the app is opened again | main session: hook line 3; owner step 2 says to reopen |
| Other playlists' old marks get work keys only once that playlist is opened | not a loss: the copy keys still work |
| A 2.5 safety copy (library Undo, restore Undo) used after the update | works: the old database is brought up to version 9 when opened; the old restore Undo file is still read |
| The 3.0 fill starts before the owner brings the library from Glint test | not a loss: restore only adds; a title this TV already answered keeps its answer, newer scores win. Doing step 2 first saves MDBList's daily limit. |
| A library file made by a Glint test app from before this change (unpacked, episodes not per fingerprint) | still restores; its episodes are skipped (they are read again by themselves) |

## Not tested on a device

Nothing here was run on a TV or the emulator (rule for this work). Untested:

- The whole Backup, Restore, Send to another TV, Send to my phone and From my phone flows with the
  new files (and with a real 30–40 MB library: how long making and opening it takes on the TV).
- "From Glint test on this TV": the provider, the signature check, Android's package visibility on
  the TV, and how long the test app takes to make its file (expected 30–90 s).
- Send to another TV between the two apps on the same TV (the receiving app is in the background
  while the other one sends).
- A 3.0 backup restored on a real 2.5 install (worked out from 2.5's code, which is the same as
  `main`, and checked in `BackupFormatTest`).
- The first start over a real 2.5 install.
- Library restore SQL was run against made-up databases with the computer's SQLite (a 2.5-style
  file and a 3.0 file), not Android's.

## Hook lines for the main session

These files belong to the main session; the exact lines:

1. `RatingsDb.keepCopyBeforeUpgrade`, copy the journal with the file:
   ```kotlin
   if (!copy.exists()) runCatching {
       file.copyTo(copy)
       java.io.File(file.path + "-journal").takeIf { it.exists() }?.copyTo(java.io.File(copy.path + "-journal"), overwrite = true)
   }.onSuccess { Diag.log("library", "copy kept before the upgrade from version $now") }
   ```
2. Clean-up (r13), at the end of `keepCopyBeforeUpgrade` (or any start-up step): drop the old copy after 30 days:
   ```kotlin
   java.io.File(context.filesDir, "titles-before-v$VERSION.db").let { if (it.exists() && System.currentTimeMillis() - it.lastModified() > 30L * 86_400_000) { it.delete(); java.io.File(it.path + "-journal").delete() } }
   ```
3. `GlintArt`, so a restored library's pictures show at once:
   ```kotlin
   /** After a library restore: what was remembered as "no pictures" is looked up again. */
   fun forget() = synchronized(memory) { memory.clear() }
   ```
   and in `Library.importDb`, right after `Ratings.reload()`: `runCatching { GlintArt.forget() }`.
4. Any new SharedPreferences store that belongs to the person (not a cache, not this TV's own) joins
   `BackupFormat.EXTRA_STORES`; a new `titles.db` table is carried by `Library.importDb` only when it
   is added there (columns of existing tables are carried by themselves).
