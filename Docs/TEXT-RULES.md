# Text rules (Foundations fd12)

One place for how names are compared, sorted and searched: `app/src/main/java/com/osama/xtreamtv/TextRules.kt`
(an `object`, no Android classes). Tests: `app/src/test/java/com/osama/xtreamtv/TextRulesTest.kt`
(`./gradlew testDebugUnitTest --tests "*TextRulesTest*" -PglintTest=1`).

No screen uses it yet. This page lists every place that handles text today, the one-line change that
moves it to `TextRules`, and what the owner would see change.

## What TextRules offers

| Call | What it gives |
|---|---|
| `fold(text)` | The form texts are compared in: lower case; accents removed (é to e, ş to s, ğ to g, ö to o); Turkish İ and ı as i; Arabic small marks and the stretch line removed, every alef as ا, ى as ي, ة as ه, Persian ک ی as ك ي, Arabic digits as 0 to 9; "&" as "and"; apostrophes dropped; every other sign one space. Unseen direction marks are dropped |
| `same(a, b)` | True when two texts fold to the same |
| `sortKey(name)`, `compare(a, b)`, `sorted(list) { name }` | A to Z: numbers first and by value (2, 10, 101), then A to Z, then Arabic. "The ", "A ", "An " and "ال" in front are not counted |
| `letterOf(name)` | The strip's letter: A to Z, one of the 28 Arabic letters, or "#". Always the first letter of `sortKey`, so strip and order agree. `LATIN_LETTERS`, `ARABIC_LETTERS`, `OTHER_LETTER` are the strip's sets |
| `query(typed)` | What was typed, folded once per search |
| `matches(query, name)` | Every typed word starts a word of the name, in any order. A word after "ال" counts as a start ("رسالة" finds "الرسالة") |
| `score(query, name[, otherName])` | `EXACT` 4, `STARTS` 3, `WORD` 2, `INSIDE` 1, `NONE` 0. The article in front is not counted for exact and starts-with |
| `search(list, typed, inside = true, name = {…}, otherName = {…})` | The matches, best level first, the list's own order kept inside a level |
| `cacheLimit`, `clearCache()`, `cached()` | Two bounded stores (folded names, sort keys), 40,000 names each, about 5 MB each when full. A full store empties and refills |

Always give it the **clean** name (`Versions.clean` or `Versions.shownName`): "[4K]" or "EN - " in
front of a provider's name is not removed by `TextRules`.

## Speed (this computer, 30,000 made-up names, a third each English, Arabic, Turkish)

| What | Time |
|---|---|
| Fold 30,000 names, the very first run after a start | 19.0 ms |
| Fold 30,000 new names | 6.4 ms |
| Fold 30,000 new names and keep them in memory | 11.1 ms |
| Fold the same 30,000 names again (from memory) | 1.1 ms |
| Sort key for 30,000 names (first time) | 57.9 ms |
| A to Z of the whole list, keys in memory | 20.6 ms |
| Strip letter for 30,000 names | 7.2 ms |
| One search over 30,000 names, names in memory | 16.9 ms (average of 5) |
| One search over 30,000 names, nothing in memory | 12.9 ms |

15 tests, all passing (run of 2026-11-18, debug variant).

The test also writes these lines to `app/build/reports/text-rules-timing.txt`. A TV is roughly 10 to
20 times slower than this computer, so the first fold of a whole library is the one cost to keep off
the screen's thread; after that a search reads from memory.

## Every place that handles text today

### Sorting and the letters strip

| # | Place | Today's rule | The change |
|---|---|---|---|
| 1 | `CatalogActivity.kt:152` `nameOf` (kept in `nameMemo`) | `Versions.clean(name, year).lowercase()` | Keep the clean name without `.lowercase()`: `nameMemo.getOrPut(key) { Versions.clean(item.name, item.year) }` (TextRules folds) |
| 2 | `CatalogActivity.kt:498-503` `sortAll`, A to Z | Lower-case clean name from its first letter or digit, plain character order; a name with any Arabic goes after all Latin ones, by `arabicKey` | `else -> TextRules.sorted(list) { cleanName(it) }` |
| 3 | `CatalogActivity.kt:509-522` `letterOf(item)` (kept in `letterMemo`) | First letter or digit of the clean name: a to z gives the letter, everything else "#"; Arabic by `arabicKey`, hamza and Persian forms mapped | `fun letterOf(item: StreamItem): String = TextRules.letterOf(cleanName(item))` (`letterMemo` can go) |
| 4 | `CatalogActivity.kt:525-529` `arabicKey` | From the first Arabic letter, "ال" dropped when more than 3 letters follow, alef forms as one | Delete; `TextRules.sortKey` does it |
| 5 | `CatalogActivity.kt:160` `ARABIC`, `:1002` the strip's sets | Own list of 28 letters; `('A'..'Z')` | `TextRules.ARABIC_LETTERS`, `TextRules.LATIN_LETTERS`, `TextRules.OTHER_LETTER` |
| 6 | `BrowseActivity.kt:1094` A to Z (the 2.x grid) | `sortedBy { it.name.lowercase() }` on the provider's raw name | `2 -> TextRules.sorted(list) { Versions.clean(it.name, it.year) }` |
| 7 | `PersonActivity.kt:255` A to Z on a person's page | `sortedBy { Versions.shownName(it).lowercase() }` | `3 -> TextRules.sorted(shown) { Versions.shownName(it) }` |
| 8 | `TitleFilter.kt:184` awards list | Winners first, then plain text order | Leave (fixed English words) |

### Searching

| # | Place | Today's rule | The change |
|---|---|---|---|
| 9 | `Versions.kt:108-114` `matcher(text)` (used by 10, 11, 12) | The typed text anywhere inside the provider's name or the TMDB English name, ignoring case only | `val q = TextRules.query(text); return { item -> TextRules.score(q, item.name, english?.invoke(item.type, item.ratingId ?: item.id)) > TextRules.NONE }` (use `>= TextRules.WORD` for word starts only) |
| 10 | `SearchActivity.kt:320-321` the Search screen | `matcher`, then names starting with the typed text first (raw provider name, ignoring case) | `val byType = TextRules.search(all, text, name = { it.name }, otherName = { english(it) }).groupBy { it.type }` (one pass: match and order) |
| 11 | `BrowseActivity.kt:948` and `:1015` the box above a list | `allItems.filter(Versions.matcher(query))` | No change once 9 is moved; or `TextRules.search(allItems, query, name = { it.name })` to get the best first |
| 12 | `PhonePanel.kt:226` the phone page's index | Key is `shown.lowercase()` plus `"|" + name.lowercase()` | Drop the key: `Entry(s, shown)`; TextRules keeps the folded names |
| 13 | `PhonePanel.kt:240-247` the phone page's search | `key.contains(q)` (lower case only), names starting with the text first, then by score; one card per `type:name.lowercase()` | `.filter { TextRules.score(q, it.name, it.item.name) > 0 }` with `val q = TextRules.query(text)`; order by `TextRules.score` then the rating; `.distinctBy { "${it.first.item.type}:${TextRules.fold(it.first.name)}" }` |
| 14 | `SearchActivity.kt:330` joining copies with the same name | `Versions.shownName(s).lowercase()` | `TextRules.fold(runCatching { Versions.shownName(s) }.getOrDefault(s.name))` |
| 15 | `RatingsDb.kt:775-781` `searchPeople` | SQL `LIKE 'q%' OR LIKE '% q%'`: a word start, but SQLite ignores case for English letters only, no accents, no Arabic forms | Needs a folded column: add `people.fold` (filled with `TextRules.fold(name)` when a person is saved, a database version step), then `p.fold LIKE ? OR p.fold LIKE ?` with `TextRules.fold(q)`. More than one line: its own small task |
| 16 | `XtreamApp.kt:114, 129, 162` debug commands (test app only) | `name.contains(…, ignoreCase = true)` | Leave |

### Deciding two names are the same title

| # | Place | Today's rule | The change |
|---|---|---|---|
| 17 | `Works.kt:20` `nameKey` (a title's "work" when nothing better is known) | `Versions.clean(…).lowercase()` plus the year | `TextRules.fold(Versions.clean(item.name, item.year))`. **Changes saved keys** (`name:MOVIE:…`): do it together with a step that rebuilds them, or leave |
| 18 | `Taste.kt:122-129` a copy of the open title | First word found in the raw name ignoring case, then clean names equal in lower case | `val myName = TextRules.fold(Versions.clean(me.name, me.year))` and compare `TextRules.fold(Versions.clean(s.name, s.year)) == myName`; the quick first-word test becomes `TextRules.fold(s.name).contains(myHead)` |
| 19 | `Versions.kt:212` `cutShort` | Lower case, signs to spaces | `fun plain(s: String) = TextRules.fold(s)` |
| 20 | `Ratings.kt:1294` `normal` (used at `:1157` and `nameKey` `:1313`) | Lower case, "&" as "and", every sign and space removed | `private fun normal(s: String) = TextRules.fold(s).replace(" ", "")`. Used to match MDBList answers and kept keys: test on the golden set first |
| 21 | `Ratings.kt:1142` names already searched | `name.lowercase()` on purpose ("Glass.Heart" and "Glass Heart" are different searches) | Leave, as its comment says |
| 22 | `Tmdb.kt:464` a person's exact name | Accents removed with `Normalizer`, lower case | `fun plain(s: String) = TextRules.fold(s)` |
| 23 | `CatalogActivity.kt:464` `seriesName`, the words films share | Word by word, lower case | `words.map { TextRules.fold(it[n]) }` |
| 24 | `DetailsActivity.kt:583-584`, `Taste.kt:97`, `TitleFilter.kt:113`, `RatingsDb.kt:605` genres and keywords | `trim().lowercase()` | `TextRules.fold(it)` would also join "Sci-Fi" and "sci fi"; `TitleFilter.normaliseGenres` already has its own table. Leave for the genres rule (not names) |

### Not names (no change)

`Appearance.kt:124`, `AvatarPicker.kt:47/68`, `NamesUi.kt:72`, `PersonActivity.kt:78`,
`SearchActivity.kt:512` (the first letter shown in a round picture: it must stay as written, only
upper case); `Backup.kt`, `Library.kt:50/59`, `PlaylistsActivity.kt:309`, `PhonePage.kt`,
`RatingsUi.kt:312`, `Transfer.kt:74`, `XtreamApi.kt`, `Redact.kt`, `Diag.kt`, `GlintSound.kt`,
`PlayerActivity.kt:3032`, `Common.kt:942`, `RatingsExtras.kt:176`, `Ratings.kt:1340`,
`Tmdb.kt:488` (codes, headers, addresses, file names, status words). Every other `sortedBy` in the
app orders by date, score, count or position, not by text. `Versions.hasArabic` and the same test
written out in `GlintArt.kt:51`, `TitleFilter.kt:119`, `Tmdb.kt:133/317` ask "is this Arabic?",
which is a language question, not a comparing one.

## What the owner would see change

1. **"The", "A", "An" are not counted in A to Z and on the strip.** "The Godfather" moves from T to
   G, "A Beautiful Mind" from A to B. The T and A letters get much shorter. (Arabic "ال" was already
   not counted.) This is the biggest visible change: confirm with the owner before moving rows 2 and 3.
2. **Accented and Turkish first letters get a letter instead of "#".** "Çukur" under C, "İstanbul"
   under I, "Şahsiyet" under S, "Öyle…" under O, "Éternité" under E. Today they are all under "#"
   and sorted after Z.
3. **Numbers in order of value.** "Rocky 2" before "Rocky 10"; "2 Fast…" before "10 Things…" before
   "101 Dalmatians". Today "10" comes before "2".
4. **Arabic order joins more forms.** ى with ي and ة with ه, small marks ignored; "الله" (4 letters)
   now loses its "ال" for filing (today the rule is "more than 3 letters in the whole name").
5. **Search finds more.** "istanbul" finds "İstanbul", "isik" finds "Işık", "amelie" finds "Amélie",
   "احمد" finds "أحمد", "رسالة" finds "الرسالة", "oceans" finds "Ocean's", "fast and furious" finds
   "Fast & Furious", "way spider" finds "Spider-Man: No Way Home" (words in any order). Today each
   of these finds nothing.
6. **Search order.** Exact name, then names starting with the text, then word starts, then the text
   inside a word. Today: starts-with first, everything else in list order.
7. **One thing search would lose with `inside = false`** (word starts only, as the task describes
   `matches`): "father" no longer finds "The Godfather". With `inside = true` (the default of
   `search` and of `score > NONE`) nothing found today is lost; those results only come last.
   Suggested: keep `inside = true`.
8. **A typed text with a sign in it** ("spider-man", "s.w.a.t") is read as words, so it still
   matches; today it must be typed exactly as the provider wrote it.
9. **The old Movies/Series grid (row 6)** would sort by the clean name instead of the provider's
   raw name, so "[4K] Avatar" files under A.
10. **People search (row 15)** stays as it is until its own small task.

## Open choices for the main session

- A name with Latin first and Arabic after ("Bayoumi Afandi بيومي افندي") is filed under its Arabic
  letter, because the strip does that today. If names should go by their first letter instead, it
  is one loop in `sortKeyNow` (the search for the first Arabic letter).
- "A" in front is dropped for every language: "À bout de souffle" files under B.
- ؤ and ئ are kept as they are for searching (only filed under و and ي on the strip). Folding them
  too is two lines in `foldChar`.
- `nameMemo` and `letterMemo` in `CatalogActivity` and the phone page's key overlap with TextRules'
  stores: drop them when moving rows 1, 3 and 12, or memory is held twice.
- Call `TextRules.clearCache()` when the playlist changes (and from `onTrimMemory` if wanted).
- `TESTS.md` (the unit tests' sentence at "During the build") should name the text rules when this
  is merged: not edited here, to keep this branch to new files only.
