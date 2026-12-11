# The data under Live TV (Foundations fd13)

Plan item: "One channel for all its qualities (was l3) and one guide store shared between
playlists (was l11)." Two new rules, built once, each with its test. No screen uses them yet:
this page lists every place that reads channels or the programme guide today, and the exact change
that moves it onto the new rules when Live TV is redesigned.

## The two rules

**`Channels.kt`: "the same channel".** A playlist lists one channel many times ("AR: MBC 1 HD",
"MBC 1 FHD", "MBC1 ᴴᴰ backup", "[AR] MBC 1 HEVC"). `Channels.read(name)` says what one copy's
name says:

| Fact | Words it reads | Example |
|---|---|---|
| key (the channel) | the name with everything below taken off, folded with `TextRules.fold`, numbers on their own ("MBC1", "MBC 01" are "mbc 1") | "AR: MBC 01 FHD 50FPS" -> `mbc 1` |
| name to show | the same, as written | "MBC 01" |
| quality | 4K, UHD, 2160, 8K / FHD, Full HD, 1080 / HD, 720 / SD, 480, 576 / LQ, low; raised letters too (ᴴᴰ, ᶠᴴᴰ, ᵁᴴᴰ) | 2160, 1080, 720, 480, 360 |
| HEVC | HEVC, H265, H.265, x265 | |
| 50 frames | 50FPS, 60FPS | |
| backup | backup, back up, bkp, bk, alt, yedek, احتياطي, (B), server 2 and up ("[S2]", "(Server 2)") | |
| raw | RAW | |
| timeshift | "+1", "+2", "(+1)", "+1h", "⁺¹" after a space: **a different channel**, and part of the key | "Film4 +1" -> `film 4 +1` |
| country or language | "AR:", "UK |", "[TR]", "(FR)", "|AR|", "AR - ", "beIN AR |", "(AR)" or " - TR" at the end, a code in capitals inside ("beIN Sports AR 1", "Sky News UK"), a flag picture | AR, UK, TR, KSA, UAE ... |
| taken off, nothing kept | numbering in front ("101 - ", "[205] ", "001 | "), VIP, HQ, H264, AC3, Multi-Audio, ★ ● ▶ and other signs | |

Kept apart because their own words stay: "MBC 1" / "MBC Masr" / "MBC Masr 2"; "beIN Sports 1" /
"beIN Sports 2" / "beIN Sports Premium 1" / "beIN Sports MAX 1"; "Canal+" / "Canal+ Sport";
"KSA Sports 1" (the first word is never taken for a country); "AL JAZEERA" ("AL" is only Albania
with a sign after it); "5 USA".

`Channels.group(list, canPlay)` gives one channel per key, in the order the list first has each.
Copies with one key but two different countries ("UK: Discovery", "DE: Discovery") are two
channels; a copy that names no country joins the country most of its copies name. Copies are
ordered best first (`Channels.order`): ones this TV can play (the app passes
`{ h, _ -> Versions.playable(h) }`, so 4K only with a 4K decoder), then main feeds before backups,
then the tallest picture (a name with no quality word counts between HD and SD), then 50 frames.
Otherwise the playlist's own order. Quality labels are `Versions.qualityLabel`.

`Channel.guideId`: the provider's `epg_channel_id` (trimmed, lower case) that most copies have, the
best copy's on a tie; with none, `name:<key>` (and `@<country>`), so every playlist's copies of one
channel still share one listing. Give `group` the copies of every playlist to merge channels across
playlists.

**`GuideStore.kt`: one programme guide for every playlist.** Its own small file `guide.db` (not
the ratings notebook). Listings are kept by guide id, not by playlist or stream number.

- `put(guideId, programmes)`: a server's answer replaces only the hours it covers; earlier and later
  programmes stay (the short "now and next" answer does not wipe the full guide).
- `listing(guideId, from, to)`, `nowNext(guideId)`: what is kept.
- `needsFetch(guideId, aheadHours)`: ask the server again when nothing was ever fetched; when it
  sent nothing and an hour has passed; when the listing is older than 6 hours; or when it ends
  within `aheadHours` (1 for the "now" line, 24 for the full guide).
- `cleanUp()`: programmes that ended more than 7 days ago go; over 120,000 programmes (about
  20 MB), the channels looked at longest ago go first.
- `Guide.parse(json)` reads `get_short_epg` and `get_simple_data_table` answers; `Guide.text` is the
  one place the base64 titles and descriptions are read.

The rule parts (`Channels`, and `Guide` inside `GuideStore.kt`) use no Android classes and are tested
on the computer: `qa/golden/channels.json` (227 names in 114 channels, 7 orderings, 7 guide ids),
`GoldenChannelsTest`, `GuideRulesTest`; `python scripts/test.py golden` runs them.

## Every place today, and its change

| # | Place | Rule today | Change |
|---|---|---|---|
| 1 | `XtreamApi.parseItem`, LIVE | Reads `stream_id`, `name`, `stream_icon`, `category_id`, `num`, `tv_archive`. **`epg_channel_id` is not read.** | Add `epgId: String? = null` to `StreamItem`; set `epgId = o.str("epg_channel_id")`. Add `"epg"` to `StreamItem.toJson` / `streamItemFromJson` (Common.kt) so saved favourites keep it. A helper `fun StreamItem.source(playlist: String?) = Channels.Source(id, name, epgId, playlist)` in a new line of `Channels.kt` once the field exists. |
| 2 | `XtreamApi.shortEpg`, `fullEpg`, `decodeBase64` | Each builds its own entries; base64 read with `android.util.Base64` (bad text comes back as it is). | Both become `Guide.parse(root)` (then map to `EpgEntry` / `GuideEntry`, or use `Guide.Programme` directly); delete `decodeBase64`. One base64 rule left: `Guide.text`. |
| 3 | `BrowseActivity` Live list | One row per stream as the provider lists it (every quality and backup is its own row); `sorted()` leaves live untouched. | The list shows `Channels.group(streams, canPlay)`: one row per channel, the name from `Channel.name`. OK plays `Channel.best`; `Session.zapList` gets each channel's best copy. |
| 4 | `BrowseActivity.bindNowPlaying` | "Now: ..." per row from `api.shortEpg(stream id)`, kept in a map that lives only while the screen is open (asked again every time the screen opens), 4 at a time. | First `GuideStore.nowNext(channel.guideId)`; only when `needsFetch(guideId, 1)` ask the server (4 at a time as now) and `put` the answer. |
| 5 | `GuideActivity.selectChannel` | `api.fullEpg(stream id)` every time a channel is highlighted, nothing kept. | `listing(guideId, keepFrom, now + 2 days)` from the store at once; ask the server only when `needsFetch(guideId, 24)`, then `put` and show again. Catch-up rule (`canCatchUp`) unchanged. The channel column lists channels, not copies. |
| 6 | `PlayerActivity` overlay (`showOverlay`, about line 1001) | `api.shortEpg` 300 ms after every zap. | `GuideStore.nowNext(guideId)` at once; ask the server only when `needsFetch(guideId, 1)`. |
| 7 | `PlayerActivity` zapping, number entry, last channel | Up/Down move through `Session.zapList` (every copy); typed numbers look through all streams (`LIVE:__all__`). | `zapList` holds one copy per channel, so Up/Down skip the other qualities. Number entry unchanged (numbers belong to copies). |
| 8 | `PlayerActivity` errors | m3u8 then ts once, then an error message. | After the ts try, play the next copy of the same channel (`Channel.copies`) before showing the error. (Question 4.) |
| 9 | `PlayerActivity.showLiveQuality` | Its own height-to-label table. | `Versions.qualityLabel(h)`. |
| 10 | `ChannelPreview` | Previews the highlighted stream. | Previews `Channel.best`. |
| 11 | Favourites (`Prefs.favoriteIds`, `WorkKeys.workOf`) | A live favourite is one stream id; `workOf` is null for live, so another quality of the same channel is not a favourite. | `WorkKeys.workOf` for LIVE returns `"c:" + Channels.key(name)` (and `"@" + region` when named); favouriting any copy marks the channel. |
| 12 | `HomeActivity` Channels row, `openGuide`; `QuickMenu.openGuide` | Favourite streams / all streams as listed. | Group with `Channels.group` before showing / handing to the guide. |
| 13 | `SearchActivity` live results | Not grouped (`if (type == LIVE) return@mapValues list`). | `Channels.group(list, canPlay)` and show `Channel.name`. |
| 14 | `PhonePanel` live play | One stream. | Unchanged (plays the stream the phone picked). |
| 15 | `Versions.noteHeight` | Ignores live (`type == LIVE -> return`). | Unchanged for now (Question 5). |
| 16 | `CategoryMap` | Live category names (fd10). | Unchanged: it reads category names, `Channels` reads channel names. |
| 17 | Backup / moving between TVs | Not concerned. | `guide.db` is a copy of what servers send: not backed up, rebuilt by itself. |

Start-up: call `GuideStore.get(context).cleanUp()` once a day off the screen's thread (for example
where `RatingsFill` runs its daily work).

## What the owner would notice

- Live TV shows each channel once: "MBC 1" instead of "MBC 1 HD", "MBC 1 FHD", "MBC 1 SD",
  "MBC 1 backup". It plays the best copy this TV can show.
- Names are shown without the provider's tags: "beIN Sports 1", not "AR: beIN Sports 1 FHD".
- "+1" channels stay separate channels, named "Film4 +1".
- Up/Down in the player moves to the next channel, not to the next quality of the same one.
- "Now: ..." and the guide appear at once on a second visit, also after switching playlist, and the
  app asks the servers less often.
- A favourite channel stays a favourite whichever quality is played, and in the other playlist.

## Owner's answers (2026-11-18)

All seven as recommended: 1 yes (AR: MBC 1 = MBC 1; UK and DE Discovery stay two); 2 yes (the Arabic feed is its own channel); 3 yes (other spellings join only with the same guide id); 4 yes (a failing copy: the next copy is tried by itself before an error); 5 yes (no RAW preference; a channel remembers the copy that last played well); 6 yes ("Canal+1" is a channel, "Canal+ +1" a timeshift); 7 yes (7 days of past guide, about 20 MB). Items 4 and 5 are player work for the Live TV step.

## Questions for the owner (answered above)

1. **Countries.** "UK: Discovery" and "DE: Discovery" are kept as two channels, and "Discovery"
   with no tag joins the one most copies name. "AR: MBC 1" and "MBC 1" are one. Is that right?
2. **Language written as a word at the end.** "Cartoon Network - Arabic" (with a dash) is read as
   "Cartoon Network" tagged Arabic, so it joins "Cartoon Network"; "Cartoon Network Arabic" (no dash)
   stays its own channel. Should the Arabic feed always be a different channel from the English one?
3. **Spellings.** "Alhurra" / "Al Hurra", "BFMTV" / "BFM TV", "AD Sports 1" / "Abu Dhabi Sports 1",
   and Arabic-written names ("ام بي سي 1") vs Latin ("MBC 1") are different channels today. Join
   them only when they share a guide id?
4. **When a copy fails** in the player, try the next copy of the same channel by itself before
   showing an error?
5. **Best copy.** Today: playable, main before backup, tallest picture, then 50 frames. Should
   "RAW" copies come first, last, or as now (no preference)? Should a channel remember the copy that
   last played well (`Versions.noteHeight` is off for live)?
6. **"Canal+1"** (no space) is read as a channel named "Canal+1", not Canal+ an hour later; only
   "Canal+ +1" with a space is a timeshift. Right?
7. **Guide kept for 7 days** of past programmes (catch-up), at most about 20 MB. Enough?

## Not done here

No screen changed. `XtreamApi`, `StreamItem` and the screens above are untouched; the changes in the
table are for the Live TV redesign step.
