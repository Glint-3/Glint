# Glint design guide

The one design of the app from 3.0 on. Every screen is built from the pieces below; when a
screen needs something new, it is added here first. Where things live:

| What | Where |
|---|---|
| Sizes, spacing, fixed colours, text styles | `app/src/main/res/values/glint_tokens.xml` |
| Looks, glass, highlight, accent | `app/src/main/res/values/themes_glint.xml`, applied by `Appearance.apply` |
| Pills, chips, score chips, loading shapes | `Glint.kt` |
| Symbols | `res/drawable/ic_g_*.xml`, made by `scripts/make_symbols.py` |
| Font | `res/font/glint_sans_*.ttf`, made by `scripts/make_fonts.py` (`licenses/README.md`) |
| Logo, icon, banner, wordmark | made by `scripts/make_brand.py` |
| Remote sounds | `GlintSound.kt` |
| Trailers inside the app | `TrailerView.kt` |
| See it all on a TV (debug builds) | `GlintGalleryActivity` (`app/src/debug`) |

## Brand

- **Name:** Glint. The app id stays `com.osama.xtreamtv`, so 3.0 installs over 2.x and keeps its data.
- **Logo:** a rounded play triangle, white running to Royal, with a bright sparkle on its tip and a soft glow.
- **Wordmark:** light "Glint" with the sparkle as the dot of the i.
- Test builds are a separate app, "Glint test" (`-PglintTest=N`), beside the normal one.

## Looks

One layout, three colour sets (Settings > Look):

| Look | Background | When |
|---|---|---|
| A, black and glass (default) | near-black `#07080B`, a navy glow `#141A2A` at the top centre | screens without artwork (start, Settings, Search, Guide); artwork screens show the film picture |
| B, pure black | `#000000` | OLED screens |
| C, coloured scene | the old Glass scenes | by choice |

The player always uses look A. The old themes move to the nearest look once (`Prefs.moveToGlint`).

## Colour

- **Royal `#2F5BD8`**, white text on it: only the screen's main button, the selected tab and progress on cards. Progress inside the player is white.
- **Text:** `#F2F4F8`, secondary `#9AA3B5`.
- **Scores and awards only:** IMDb yellow `#F5C518`, fresh tomato `#FF5A3C`, rotten green `#7CC46A`, award champagne `#D9C9A0`. A TMDB score waiting for IMDb is grey and labelled "TMDB".
- **TV guide edges:** sport teal, news amber, movie violet, kids pink (`g_guide_*`).
- Live is red `#E5484D`.
- **Top 10 marks** (owner, 2026-11-14): a small circle on the poster's corner, white symbol on it: a tick on green `#2E9E5B` (in your playlist), a cross on Live red `#E5484D` (not yet). Both see-through (65%) with a faint white edge, the white symbol solid. Top 10 has its own Movies / Series switch beside its title (a frosted capsule, the chosen one Royal, the highlighted one white). Rank changes since last week sit at the poster's bottom-left in a small dark pill: NEW (a little brighter), ▲N, ▼N or – (quiet grey); they start once a day of earlier places is kept. Nothing else on posters is coloured.
- **A title not in the playlist** (approved 2026-11-20, tp-not-in-playlist.png; `MissingTitleActivity`): opened from a Top 10 card marked "not yet" or a collection's film the playlist lacks. The same page as a title page, from TMDB by its id: the trail says why it is here ("Home › Top 10 this week · #1 in series"), the picture, name, scores, chips and story. Where Play would be, a quiet note with the `info` symbol, "Not in your playlist yet" (not a button); then Trailer (the Royal button) and "Watch for it" (`bell`; on: "Watching for it" with `check`). A title watched for stands first in "New since your last visit" for a week once it arrives. No copy choices, no My list, no More. Rows: Trailers & extras, Cast & crew, "Similar, in your playlist now" (OK opens and plays them today).
- No brand logos (IMDb, Rotten Tomatoes, Dolby, award statues): words and our own symbols.

## Type

Glint Sans = Outfit (Latin) + Tajawal (Arabic) in one family, so both work on every Android version.

| Style | Size | Weight | Use |
|---|---|---|---|
| `GText.Display` | 40sp | ExtraLight | hero and page titles |
| `GText.Title` | 24sp | Light | row titles, window titles |
| `GText.Body` | 16sp | Regular | story text, pills, list rows |
| `GText.Label` | 13sp | Regular, secondary colour | chips, hints, small lines |

- Thin weights only at large sizes. Small text is Regular; "bold" is Medium, never thick.
- **The 10-foot rule:** nothing is smaller than Label.
- **Titles and names are never cut.** A long "Name: subtitle" title splits in two (name small on top, subtitle large below), then goes one size smaller. "…" only for long content titles on small cards.
- Arabic titles keep their own direction inside the left-to-right layout; Arabic story text lines up on the right.
- One spelling: "Favourites".

## Space and shape

- Spacing in steps of 8 (`g_s1` 8 … `g_s6` 48). The screen edge is 48 (`g_edge`): everything important stays inside it.
- Corners: pills are fully round, cards and posters 12, panels and windows 24.
- Layouts are flexible: rows wrap (`FlowRow`), text holders grow (`minHeight`, never a fixed height), nothing overlaps at any text size. See the size rule in `CLAUDE.md`.

## Glass

- Panels: about 9% white with a soft 1dp edge (`bg_g_panel`). No top light edge.
- Pills and buttons: about 12% white (`bg_g_pill`).
- Weak TVs (Performance): the same shapes, not see-through.
- **Over video** (player, trailers, cards on top of video): dark glass `g_video_glass`, plus a dark fade at the top and bottom while controls show and a thin dark edge on the white timeline. Readable on snow and on night scenes alike.

## The highlight

One highlight everywhere (`Focus.Glint`):

- Pills, buttons and list rows turn **white with dark text**.
- The main (Royal) button keeps its colour and gains a white ring.
- Cards and posters grow a little, with a white ring and a soft glow; a thin dark gap inside the ring keeps it visible on white posters.
- Growth and clipping live in `FocusFx.kt` only (`scripts/check_focus.py`).

## Home

- **Top bar:** the mark and the date and time on the left; the tabs (Home, Movies, Series, Live TV) in a frosted capsule floating in the middle; search, menu, settings and the playlist avatar on the right.
- **Provider note** (owner, 3 Dec; `ProviderNote`): right of the date and clock on every page with the top bar, and on the guide. A thin divider, then two lines: 13 sp grey ("Provider isn't answering", "No internet") and 15 sp with a small amber dot ("Showing what's saved"). Back: "Your provider" or "Internet", a green dot and "Connected again" for 2 s, then it fades. Never takes the highlight, never moves the tabs, not shown when there is no room. The rule is `ProviderState`.
- **Quick menu** (☰ in the top bar, or INFO on any page; `QuickMenu`; this shape approved 2026-11-16): a column on the right, under the menu button, about a quarter of the screen wide. No panel, no lines, no band: the whole screen darkens as one quiet tone that grows deeper in a long soft edge towards the column, to the very top; the top bar's buttons stay bright on it and the menu button is lit. First "Continue watching" with "1 of N" and one card (the title's wide picture, its logo or name, the episode, the time left, a thin white progress line; Left and Right go through what is being watched). Then at most eight lines in three groups parted by space alone: what this page offers (Movies and Series: Sort, Filter, acting on the page's "All of ..." section wherever the highlight is), now (sleep timer, TV guide, search, playlist), upkeep (refresh, updates, mark a problem, settings, share). A line is a thin symbol, a name, and on the right what it stands at ("A to Z", "None", "Off", "3 h ago"); the highlighted one turns white (no glow). It always opens on its first line; Up reaches the card. Back, Left, the menu button or INFO again closes it; it slides in from the right. Sleep timer steps with each OK (Off, 30, 60, 90, 120 min) and, while it runs, a moon and the minutes left stand beside the clock. Refresh lists works in place (the line says "Refreshing…", then "Just now"). On a title's page "Mark a problem" reads "Problem with this title". Which lines and their order inside a group: Settings > Home layout > Arrange the quick menu.
- **Row switches** (owner, 2026-11-16): Top 10 and Favourites carry the same Movies / Series switch beside the title, same look, same behaviour (from outside only the tab that is on can be reached; Back goes to the first row; no trailer while on it). Favourites shows the switch only when it has both kinds.
- **Language chip** (owner, 2026-11-16): one rule for every title. The title's own language first, then what else the playlist has ("English", "English · Arabic dubbed"). Nothing only while the language isn't known. "Subtitles" is said only where the provider says so.
- **Arrange Home rows preview:** drawn to scale (hero, poster and channel card sizes are Home's own, times the preview's width over the screen's).
- **Hero:** information only (reason line, logo or name, chips, two lines of story), with the picture showing in the rest of it. One fixed, generous height: it never grows, shrinks or jumps. No buttons: OK on a poster opens the title, OK on a Continue watching card resumes it.
- Below the hero: one row and the top of the next (the peek). The highlight starts on the first poster of the first row; deeper, the row under the remote takes that place.
- A trailer preview plays in the hero; the rows step down a little while it does.

## Movies and Series (`CatalogActivity.kt`)
- **The rows page** (3.0 step 3, first part built 2026-11-16): Home's top bar (`view_g_top_bar.xml`, one file for every page) and hero, the page's buttons, then rows: Recently added, Top rated, one row per real genre with its count ("Drama  1,535 movies", best first, the provider's split categories merged), then the provider's own categories in the user's order. A row's last card ("See all") opens the whole of it as a grid.
- **Moving** (2026-11-17): Up and Down go to the very next row, at the card nearest under the one left (a short row is never passed over). The page moves in one glide of its own (`FocusScrollView.glideTo`, 260 ms), never two scrolls at once. A page opens with the highlight on its first row. Deep in "All of ..." the section's line stays in view with Sort and Filter shown on it (to see, not to stand on: they are used at the section's start, where Back goes, or from the quick menu). On the letters, Right shows the next set; the first Right from the posters lands on the set of that row's letter. In the section, posters stand 12 apart side by side and 20 one above the other.
- **Ready before it is opened** (2026-11-17): once Home is whole, the Movies page and the Series page are worked out on one quiet thread (`CatalogActivity.warm`) and kept while the lists, scores, favourites and pins stay the same. While a page's last section is still being put in order, the end of the rows says "Putting N movies in order…".
- **Poster marks** (plan m7, built 2026-11-17; `CatalogActivity.mark`): one quiet mark at most on a poster of these pages. Watched (a film): the poster steps back under a dark veil with a small tick in a dark circle at its lower right. Started: the thin progress line at its foot. New (not in the playlist at your last visit, the same as Home's "New since your last visit"; 2026-11-17): a small white dot at its upper left, not shown in a row that is all new titles. None on Continue watching or a "See all" card.
- **Surprise me** (plan m9, built 2026-11-17): a pill beside the page's button. One title of this page (its genre, category or language, and its filter) with IMDb 7 or more, not watched and not started: the hero runs through a few for a second, stops on one, and its page opens. Back returns to the pill, so OK again is another one. ("Another one" on the title page itself comes with the title page, step 4.)
- **Opening** (2026-11-17): while the first rows are on their way the highlight is held out of sight and then goes straight to the first row; it never shows on the page's button first. Deep in "All of ..." the rows end at a clean edge just under the section's line: a row going up never passes behind Sort and Filter.
- **Polish approved 2026-11-17** (mock-ups `.uitest/reports/polish-*.gif`, `polish-still-changes.png`):
  - *The highlight glides* (`FocusGlide`): one white ring travels from the card left to the card reached in 220 ms (following it if the row or page moves) while that card's own ring is held back; cards of the rows only. Also on Home.
  - *A page opens softly*: Movies, Series and their pages fade in over the page before (220 ms, `g_page_in`), fade out on Back (180 ms), and the first rows rise 14dp into place.
  - *The hero changes once* (`HomeHero.showPicture`): the picture on screen stays until the new title's own picture is ready, then one soft fade. Only when that picture is 0.9 s late, or there is none, does the title's blurred poster come in; a title with no picture at all gets a quiet dark backdrop of its own tone. The hero is never left on the picture of the title before.
  - *A title with no poster* (`NamePoster`): its name set like a title card on a dark tone of its own (the same title always the same tone), Glint's sparkle small at the foot. Before that, the card takes TMDB's poster when TMDB knows the title. Never a flat grey box.
  - *Letters strip*: inside the screen's safe margin, letters 14.5sp in 26x20dp cells; the section's posters are drawn 4.5% smaller to make the room.
  - *The section's line* stands in the same place pinned or not; the small hero says where you are ("Movies › All movies"); a title with no logo is set in the medium weight; My list with fewer than five titles is the second row.
  - A number the provider puts in front of a name ("007_Dr. No", "04.USA Vs Wales") is not part of the name (`Versions.clean`).
- Loading shapes at once, the first two rows within a second, the rest behind them; rows are built a few at a time as the highlight goes down. One card per title everywhere.
- **Categories panel** (owner, 2026-11-16): Left pressed (not held) on a row's first card slides in every category from the left, the quick menu's frosted panel but narrower (310dp): All, Favourites, Top rated, then the provider's categories with their counts, names in one straight column. OK opens one as a grid; Right or Back closes it.
- Rows are kept ready four below the highlight, built one per frame after the page has stopped moving; cards are shared between rows.
- Back from a tab's page lands on Home's first poster of the first row, not on the tab.
- Back deep in the rows goes to the first row; from there it leaves. Another tab replaces the page, so Back always leads to Home.

## Person page (`GlintPersonActivity.kt`, rules in `PersonPage.kt`; drawing tp-person.png, built 2026-11-20)
- OK on a Cast & crew card of a title page opens it. A page you go into: the page bar (mark, Glint, date), the trail "Forrest Gump  ›  Cast & crew", INFO opens the quick menu, Back returns to the title page with the highlight on the card it came from.
- The picture behind is the title they came from, darker (from elsewhere: their best-known title's picture). Their round photo stands where a title's logo sits (initials on the calm dark circle until it comes), the name beside it in Display.
- Chips (a `FlowRow`): what they are known for ("Actor · Producer": their TMDB department, then what else they did twice or more, three words at most), "3 titles in your playlist", "Born 9 July 1956, Concord, California" (the country goes when the place has three parts), "Died …" when TMDB says so. Then a short bio: whole sentences of the first paragraph that fit two lines.
- Tabs only for the kinds they have: both -> All, Movies, Series with counts; one kind -> that one alone. Category chips' look (the chosen one Royal).
- One row of their titles that are in the playlist (matched through the library, and the provider's own TMDB numbers), one card per title, Home's poster size, best known first; under each the name and the part they play ("Forrest") or their job ("Producer"). The highlight opens on the first. OK opens that title's page.
- Data: TMDB's person details and credits in one request, kept in the library (`person_page`) a month; their film list also goes to `person_works`.
- Not built yet: the drawing's Follow button (tell me when a new title with them reaches my playlist).

## Pieces (`Glint.kt`)

- `Glint.pill(context, "Play", R.drawable.ic_g_play_fill, main = true)`: a frosted pill, optional symbol. One `main` pill per screen. `on = Glint.On.VIDEO` for dark glass.
- `Glint.symbolPill(...)`: a round pill with only a symbol (always give the label for TalkBack).
- Quiet button (`bg_g_quiet`, `g_quiet_text`; owner, 25 Nov): a section's Sort and Filter beside its name. Symbol and word only, no outline at rest, white with dark text under the highlight like every pill, Royal light (`#8AA8FF`) while it is on (a filter is on). Sort shows only the order ("A to Z"); the count shows only the number ("18,870", or "1,204 of 18,870" with a filter). The letters strip stands faint beside the line before you go in, and marks the letter of the row you are on in bright white with no fill (`bg_g_letter`, `g_letter_text`; owner, 26 Nov: a filled mark looked like the remote was there); the other letters are grey and only the letter the remote is on is filled white.
- `Glint.chip(context, "2016")`: a fact, never a button. `bright = true` for the best value (4K, Movie/Series).
- `Glint.imdbChip`, `Glint.tmdbChip`, `Glint.tomatoChip(percent, certified)`, `Glint.awardChip`.
- `Glint.skeleton(view)` / `Glint.clearSkeleton(view)`: a loading shape.
- `GlintList` (`GlintList.kt`): every list that opens from a button (quick choices, More, and the lists of the Player, Live TV, Search and Settings), in the quick menu's style: one solid dark panel, plain lines, the white highlight only on the line you are on, a symbol or a tick on the left, quiet words on the right; whole lines only, a soft fade where more follow. One list open at a time; leaving it closes it. Never a column of glass pills (owner, 20 Nov: it reads as the old app).

## Symbols

Fine lines: a 24 x 24 box, 1.3 stroke, round ends, no fill (a few are solid: `play_fill`, `heart_fill`, `more`). White, tinted by whatever shows them. **No emoji anywhere in the app's screens** (playlist avatars keep the emoji the user chose). Add a symbol in `scripts/make_symbols.py`, never by hand.

## Loading, empty, offline

- **Skeletons** hold the place of what is coming, at the same size, so nothing jumps and the highlight never shifts. A slow soft light passes over them; still shapes on weak TVs. Used for posters, rows, the hero, title pages, the guide, search results.
- **Show saved, refresh behind:** a screen draws what it has at once and updates quietly in place. No screen opens empty waiting for the internet.
- A poster that fails to load is a quiet dark tile that retries; no name card.
- Empty states are invitations with one action. Empty rows are not drawn.

## Pictures

- TMDB first: logo, backdrop, poster. The logo's language: the title's own language first, then English (a Turkish series shows its Turkish logo); Arabic for an Arabic show and for a dubbed copy. A copy named in Arabic beside a copy marked dubbed (in its name or its category) is the original. No logo: the title in Display. No backdrop: the poster, blurred and darkened.
- Provider pictures in the wrong shape: fill and trim, never stretch.
- The dark fade behind text gets stronger only when the picture is bright.
- Each screen asks for the size it shows; big pictures load small first, then sharp. Saved pictures are capped at about 500 MB, oldest unseen first out.

## Behaviour

- **Instant actions:** the screen changes at once, the saving happens behind; on failure it switches back with a message.
- **Preparing ahead:** when the highlight rests on a title for about half a second, its page details and backdrop are fetched (TMDB and pictures only, never a provider stream).
- **Every key answers within a tenth of a second**, even while something loads.
- **Only what is on screen is drawn**, pictures at the size shown.
- **Remember your place:** Back returns to the same poster, scroll and highlight.
- **Hold OK** keeps each screen's own action, with a confirmation.
- The same remote habits: Back, OK, the red button marks a problem, hold Info opens the filter.

## Motion

The numbers live in `GlintMotion.kt` (one place for every motion of the app; owner, 25 Nov).

Tuned on the owner's TV (2026-11-14). Every screen uses these, so the app moves as one.

- **Follow after a rest:** a big area that follows the highlight (Home's hero, a page's backdrop) changes only once the highlight has rested **0.25 s**; moving fast through a row changes nothing.
- **One movement:** words and picture change together. Old words fade out in **0.14 s**; the new words and picture fade in together in **0.3 s**.
- **The picture is never late:** words wait at most **0.18 s** for the picture. A picture not ready yet is replaced by the title's own poster, blurred and darker, which comes in with the words; the sharp picture then glides in over it in **0.6 s**. Never the previous title's picture behind new words.
- **Prepared ahead:** 0.25 s after the highlight stops, the next two titles and the one just left get their logo and picture ready in memory.
- **The remote wins:** a key during a fade moves on at once; nothing waits for an animation.
- **Start screen:** the Glint word is drawn letter by letter (traced, then filled) in about **2.2 s** (it must end before Home's own start screen takes over, about 3 s after the start), the sparkle drops last; its glow pulses while Home finishes behind it. It leaves when every row is built and its posters are in (at most 8 s), with the **logo hand-off** (1.2 s, real time whatever the TV's animation speed): it waits until the TV draws smoothly (at most 0.5 s), then the word glides and shrinks onto Home's mark at the top left (0.8 s, gentle start and landing, over the still dark so it stays smooth) and fades into it; as it lands the dark lifts (0.6 s) and Home settles from 1.04 to its size. Nothing else is built during it (no row filling, no spare cards). The first-run screen's steps fade first (0.3 s).
- **Progress lines** (first-run screen): always fill forwards at their own steady pace; they glide to each new value, creep on while waiting, and never jump or go back. A step with no measure (Pictures and scores for Home) shows a short piece sliding along its line. That piece is an animated vector (`g_progress_slide`), so it stays smooth while Home is built.
- **Back from another app** (Glint stayed open behind): the Glint word shows (0.7 s), then the same hand-off.
- **Home stays still once seen:** from the start until Home is first left, a row change that would move what is on screen waits and is made when Home is left.
- **Idle:** a trailer shows 4 s (real time) after it starts, once YouTube's name and pause sign have gone, and only with a few seconds loaded; when it stops to load (YouTube's circle or pause sign), the picture shows softly until it moves again. A trailer that ends stops before YouTube's end cards (15 s before the end of a long video); the ambient frame then fades in over it (2.2 s). No trailer: the picture moves slowly closer and sideways and the rows step down, as for a trailer.
- **Loading shapes** in a row still loading; posters take exactly their places.
- The owner's TV runs animations at 0.6 speed; the lengths above were judged on it.

## Sound (`GlintSound.kt`)

Glint's own "Glass" sounds: Move, OK, Back, End of row. Soft, on by default (Settings: on/off, volume). Quieter and fewer while a key is held. Silent in the player, during trailers, ambient mode and the sleep fade (`GlintSound.muted`). Made from plain tones in code; nothing copied.

## Trailers (`TrailerView.kt`)

YouTube's official embedded player only; nothing is extracted or blocked.

- **Preview** (idle, muted): TMDB official trailer, then the provider's trailer link, then moving pictures (TMDB stills, slow zoom and crossfade). A preview that doesn't reach the trailer in 8 seconds (an ad, a refusal) switches by itself.
- **Pressed trailer** (with sound): in the middle of the screen, the page blurred behind, the other videos in a row below. TMDB list, next video if one refuses, the provider's link; the YouTube app only as the very last choice.
- Never during the TV's screensaver, with the screen off, when Glint is not in front, in ambient mode or with a window open.

## Video

The video goes straight to the TV untouched (a `SurfaceView`, which keeps HDR correct). Never a `TextureView`, never a filter. Night comfort is the one optional layer, off by default.
