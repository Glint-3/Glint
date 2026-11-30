# Category names: one rule (Foundations fd10)

`CategoryMap` (app/src/main/java/com/osama/xtreamtv/CategoryMap.kt) reads a provider's category
name once and says what it is. Nothing uses it yet: this page is for the main session, with the
exact change for each place that reads category names today, and the questions the owner must answer.

## What it gives

`CategoryMap.read(name, type)` returns a `Reading`:

| Field | What | Example |
|---|---|---|
| `name` | The name to show: quality ("4K", "HD", "1080p", "HEVC", "VIP"), a language code standing apart ("EN \|", "[AR]"), signs and brackets off; the page's own word off ("Movies", "Films", "افلام", "Filmler" on Movies; "Series", "مسلسلات", "Dizi" on Series; "VOD" on both) unless nothing else is left; words in capitals of 4 letters or more written as names ("ACTION" -> "Action") | "EN \| COMEDY 4K" -> "Comedy"; "افلام هندي مترجم" -> "هندي مترجم" |
| `genres` | From our fixed list of 22 (`CategoryMap.GENRES`), in English | "جريمة وغموض" -> Crime, Mystery |
| `origin` | One of 25 (`CategoryMap.ORIGINS`): Arabic, Egyptian, Gulf, Syrian/Lebanese, Iraqi, North African, Turkish, Indian, Korean, English, Foreign ("أجنبي", "Yabancı"), ... Words first, a language code as a fallback | "Yerli Diziler" -> Turkish |
| `dubbed`, `subtitled` | "مدبلج", "Dubbed", "Dublaj"; "مترجم", "Subbed", "Altyazılı". A dub is into Arabic unless it says otherwise, so a named language is the origin ("Hindi Dubbed": Indian, dubbed into Arabic). Arabic or Turkish written right next to the word is the dub's language, not the origin ("هندية مدبلجة عربي" is Indian; "Arabic Dubbed" has no origin) | |
| `kinds` | Kids, Ramadan, Anime, now showing ("يعرض الان"), new, classics, popular, TV shows / programmes, plays (مسرحيات), collections, awards, 3D | |
| `year` | A year in the name; for Ramadan a Hijri year 1420-1450 becomes the Gregorian one ("رمضان 1446" -> 2025) | |
| `service` | A streaming service as plain text, never a logo: Netflix, Shahid, OSN+, Disney+, Apple TV+, Prime Video, HBO, BluTV, Exxen, Watch It, ... | "مسلسلات نتفليكس" -> Netflix |
| `adult` | Adults only ("XXX", "+18", "للكبار"). Shown by default; the flag is kept so a Settings switch can hide them later | |
| `quality` | The best the name says: 4K, FHD, HD, SD | |

`CategoryMap.sameCategory(a, b, type)`: true when the two are one once quality and language codes
are off: the same shown name, compared with `TextRules.fold`. "Action HD", "Action 4K", "ACTION FHD",
"Action Movies", "EN | Action 4K" are one "Action"; "Comedy", "EN | Comedy" and "AR | Comedy" are one
"Comedy". The origin stays in each `Reading` for the Filter's Language section. Dubbed and
subtitled categories stay apart because their shown names say so ("تركية مدبلجة" vs "تركية مترجمة").

Golden set: `qa/golden/categories.json`, 207 made-up names (Arabic, English, Turkish; Movies,
Series and Live TV), all 207 pass (`GoldenCategoriesTest`, `python scripts/test.py golden`).

## Where category names are read today, and the change for each

### 1. `Versions.noteCategories` (Versions.kt, called from `XtreamApi.categories`)
**Today:** a category whose name matches `DUB` or has "مدبلج" marks its titles dubbed; `SUB` or
"مترجم" marks them subtitled. Dubbed is checked first, so a name with both is dubbed.
**Change:**
```kotlin
for (c in categories) {
    val r = CategoryMap.read(c.name, type)
    val lang = when { r.dubbed -> Lang.DUBBED; r.subtitled -> Lang.SUBTITLED; else -> null }
    if (lang != null) found["${type.name}:${c.id}"] = lang
}
```
**For the user:** the same for the owner's names. New: Turkish "Dublajlı", "Altyazılı" alone,
"Subtitled", "vostfr" also count. The `DUB`/`SUB` regexes stay for title names (they read copies,
not categories).

### 2. Category tiles and the list of categories (`CatalogActivity.categoryRows`, around line 474)
**Today:** every visible category is one tile and one line, with the provider's name as written
(`Tile(cat.name, ...)`, `Choice(cat.id, cat.name, ...)`).
**Change:** read each once; join the ones that are one; show the clean name. Adult ones stay
(owner: not hidden by default; a later Settings switch adds `&& !(hideAdult && readings.getValue(it.id).adult)`).
```kotlin
val readings = categories.associate { it.id to CategoryMap.read(it.name, type) }
val visible = categories.filter { it.id !in hidden }
// one card for "Action HD" + "Action 4K": group by the key, titles of all ids together
val groups = visible.groupBy { readings.getValue(it.id).key }
groups.values.forEach { cats ->
    val list = cats.flatMap { inCategory[it.id].orEmpty() }.distinctBy { it.id }   // titles of every joined category
    val shown = readings.getValue(cats.first().id).name
    lines += Choice(cats.joinToString(",") { it.id }, shown, list.size)
    tiles += Tile(shown, "%,d".format(list.size), list.firstOrNull { it.image != null } ?: list.first(), "more:cat:" + cats.joinToString(",") { it.id })
}
```
`Scope.cat` then holds a comma list of ids, and the filters at lines 383 and 2230
(`scope.cat in it.categoryIds`, `id in it.categoryIds`) become "any of these ids".
Pinned and hidden categories stay per id (`prefs.pinnedCategories`, `prefs.hiddenCategories`); a
joined card is pinned when its first id is.
**For the user:** "Action HD" and "Action 4K" become one "Action" card holding both; "Comedy",
"EN | Comedy" and "AR | Comedy" become one "Comedy" card; "Netflix Movies 4K" shows as "Netflix".

### 3. Names before the counts are ready (`CatalogActivity`, around line 2040)
**Today:** `Session.categoryCache[type]` names as written.
**Change:** `.map { Choice(it.id, CategoryMap.read(it.name, type).name, -1) }`
(and the same joining as in 2, so the list does not change shape when the counts arrive).

### 4. A category's page title (`CatalogActivity`, lines 1741, 2191, 2326: `catName = tile.name` / `c.name` / the cached name)
**Change:** take the name from `CategoryMap.read(...).name` (line 2326 reads the raw cached name today).
**For the user:** the page's title matches the card.

### 5. Genres and languages rows (`CatalogActivity.genreRows`, lines 298-341)
**Today:** genre and language tiles come from the saved facts (TMDB), not from category names.
**Change (owner: yes):** for a title TMDB has not matched yet, its categories' genres fill in
(`item.categoryIds.flatMap { readings[it].genres }.distinct()`); once TMDB answers, TMDB's genres win
and the category ones are no longer used for that title.

### 6. The 2.x Browse screen (`BrowseActivity.buildCategoryList`, line 662)
**Today:** names as written, hidden ones out. Retired on `glint`; leave it, or apply 3's change.

### Not reading names
`TitleFilter.kt` and `FilterUi.kt` never read category names (they filter by facts). `Taste.kt`,
`DetailsActivity.kt`, `RatingsFill.kt`, `Common.kt` use category ids only.

## The owner's answers (2026-11-18)

1, 2. **Join them.** "Comedy", "EN | Comedy" and "AR | Comedy" are one card "Comedy"
   (`sameCategory` true). The origin stays as data for the Filter's Language section. Built.
3. **Filter choices:** Kids, Anime, Plays (مسرحيات) and streaming services. **Ramadan** gets its own
   row during Ramadan. (Screens: main session.)
4. **Yes:** a category's genre fills in for titles TMDB has not matched yet; TMDB's genre wins once
   it answers. (Screens: main session; see place 5.)
5. **Yes:** cartoons ("كرتون", "Cartoon", "Çizgi Film") are Animation and Kids. As built.
6. **As built:** Arabic names stay Arabic; only the page's own word goes.
7. "Hindi Dubbed" is an Indian film dubbed into **Arabic** (the provider is Arabic); the same for
   "Turkish Dubbed", "Korean Dubbed": the named language is the origin. As built; golden cases
   c201-c204 added.
8. Not answered: regions stay as built.
9. **Yes:** "رمضان 1446" is read as 2025 and ordered as 2025; the name shows as written.
10. Adult categories are **not hidden** by default; the `adult` flag stays for a later switch.
11. **Yes:** "VIP" is taken off names.

## Known limits

- Words that are also ordinary words: "شاهد" (Shahid; also "watch"), "Prime", "Apple", "Old",
  "New", "طفل" are read when they stand alone as a word in a category name. Not seen wrong in
  the golden set; watch for them on real playlists.
- One origin per category (the first named). "عربي واجنبي" is Arabic.
- Years: 1900-2099 anywhere in the name; Hijri only next to Ramadan.
