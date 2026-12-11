# Golden set of title names: what the app gets wrong today

Foundations fd2. `qa/golden/titles.json` holds 320 made-up provider spellings of well-known titles, each with the clean name the app must show and the work it belongs to. `GoldenTitlesTest` (run it with `python scripts/test.py golden`) asks `Versions.clean` and `Works.nameKey` for every one.

**Result on 2026-11-18: 219 right, 101 wrong** (320 cases, 125 works). No two different works were ever joined into one; every mistake is a wrong name on screen or a copy left outside its work.

The rules in `Versions.kt` and `Works.kt` were not changed. Each wrong case carries a `known` mark in the data file, so the check passes today and fails only when a name that worked goes wrong. When a rule is fixed, the check says which marks to remove.

Only names were checked. Matching by TMDB number (`Taste.refOf`) needs the app's database and was not part of this; a matched title is not affected by the "not joined" groups below.

| Kind of mistake | Cases |
|---|---|
| Format word not recognised | 10 |
| Edition words stay | 3 |
| Language tag in another shape | 9 |
| Language word not recognised | 6 |
| Start of the real name taken as a language prefix | 7 |
| Tag word inside a real name | 3 |
| Year left in the name | 4 |
| Underscores as spaces | 1 |
| Name that is a number keeps its year | 7 |
| Number that is part of the name dropped as the year | 2 |
| Number in front stays | 3 |
| فيلم or مسلسل in front | 3 |
| Same work, year field differs | 3 |
| Same work, punctuation differs | 10 |
| Same work, 2 or II or ٢ | 3 |
| Same work, accents and Turkish letters | 9 |
| Same work, Arabic spelling | 12 |
| Same season, written another way | 6 |

## The clean name is wrong

### Format word not recognised (10)

| Case | Provider name | Year | App answered | Expected |
|---|---|---|---|---|
| t016 | `Inception 4K HDR10` | 2010 | `Inception HDR10` | `Inception` |
| t017 | `Inception BluRay 1080p` | 2010 | `Inception BluRay` | `Inception` |
| t018 | `Inception WEB-DL 1080p` | 2010 | `Inception WEB-DL` | `Inception` |
| t019 | `Inception 4K Dolby Vision` | 2010 | `Inception Dolby Vision` | `Inception` |
| t020 | `Inception 1080p 60FPS` | 2010 | `Inception 60FPS` | `Inception` |
| t021 | `Inception HDRip` | 2010 | `Inception HDRip` | `Inception` |
| t022 | `Inception ᴴᴰ` | 2010 | `Inception ᴴᴰ` | `Inception` |
| t023 | `Inception H.265 10bit` | 2010 | `Inception 10bit` | `Inception` |
| t025 | `Oppenheimer IMAX 4K` | 2023 | `Oppenheimer IMAX` | `Oppenheimer` |
| t030 | `Oppenheimer ★ 4K` | 2023 | `Oppenheimer ★` | `Oppenheimer` |

**Recommended fix:** Add the missing words to the format list in `Versions.kt` (`OTHER`): BluRay, BRRip, WEB-DL, WEBRip, HDRip, DVDRip, HDTV, HDR10, HDR10+, Dolby Vision, Atmos, IMAX, 10bit, 60FPS, and the small raised letters ᴴᴰ ᶠᴴᴰ ᵁᴴᴰ ⁴ᴷ. Drop decoration symbols (★ ⭐ ● ♥) wherever they are.

### Edition words stay (3)

| Case | Provider name | Year | App answered | Expected |
|---|---|---|---|---|
| t230 | `The Lord of the Rings: The Fellowship of the Ring (Extended Edition)` | 2001 | `The Lord of the Rings: The Fellowship of the Ring (Extended Edition)` | `The Lord of the Rings: The Fellowship of the Ring` |
| t232 | `Kingdom of Heaven Director's Cut` | 2005 | `Kingdom of Heaven Director's Cut` | `Kingdom of Heaven` |
| t236 | `Spirited Away Dual Audio` | 2001 | `Spirited Away Dual Audio` | `Spirited Away` |

**Recommended fix:** Decide first: is an Extended Edition or Director's Cut a copy of the same film (recommended: yes, like a quality) or a title of its own? If a copy: strip "Extended (Edition)", "Director's Cut", "Unrated", "Remastered", "Dual Audio" at the end of a name and show the word as a chip on the copy.

### Language tag in another shape (9)

| Case | Provider name | Year | App answered | Expected |
|---|---|---|---|---|
| t043 | `[TR] The Matrix` | 1999 | `[TR] The Matrix` | `The Matrix` |
| t045 | `The Matrix [EN]` | 1999 | `The Matrix [EN]` | `The Matrix` |
| t046 | `The Matrix (AR)` | 1999 | `The Matrix (AR)` | `The Matrix` |
| t047 | `\|EN\| The Matrix` | 1999 | `EN\| The Matrix` | `The Matrix` |
| t051 | `AR-The Matrix` | 1999 | `AR-The Matrix` | `The Matrix` |
| t052 | `EN ┃ The Matrix` | 1999 | `EN ┃ The Matrix` | `The Matrix` |
| t054 | `4K \| EN \| The Matrix` | 1999 | `EN \| The Matrix` | `The Matrix` |
| t062 | `The Matrix [Multi-Sub]` | 1999 | `The Matrix [ - ]` | `The Matrix` |
| t070 | `AMZN - Dark` | 2017 | `AMZN - Dark` | `Dark` |

**Recommended fix:** Read a language tag in every shape, from one list of known codes (AR, EN, ENG, TR, FR, DE, IT, ES, HI, KR, NF, AMZN, ...): in square or round brackets at the start or the end, between bars (`|EN|`), glued with a dash (`AR-Name`), with the tall bars providers use (┃ ▎ │), and after a quality tag (`4K | EN | Name`: take off tags from the front until none is left).

### Language word not recognised (6)

| Case | Provider name | Year | App answered | Expected |
|---|---|---|---|---|
| t059 | `The Matrix - مدبلج عربي` | 1999 | `The Matrix - عربي` | `The Matrix` |
| t063 | `The Matrix نسخة مدبلجة` | 1999 | `The Matrix نسخة ة` | `The Matrix` |
| t064 | `The Matrix Türkçe Dublaj` | 1999 | `The Matrix Türkçe Dublaj` | `The Matrix` |
| t065 | `The Matrix TR Altyazılı` | 1999 | `The Matrix TR Altyazılı` | `The Matrix` |
| t066 | `FR - The Matrix VOSTFR` | 1999 | `The Matrix VOSTFR` | `The Matrix` |
| t186 | `Frozen [Arabic Dub]` | 2013 | `Frozen [Arabic ]` | `Frozen` |

**Recommended fix:** Add the words: Arabic feminine forms (مدبلجة, مدبلجه, مترجمة, مترجمه, نسخة), عربي after مدبلج, "Arabic" before Dub/Sub, Turkish (Türkçe Dublaj, Dublaj, Altyazılı, TR), French (VOSTFR, VF, VO). After a language word goes, drop a bracket left with only a dash or a space in it (`[ - ]`).

### Start of the real name taken as a language prefix (7)

| Case | Provider name | Year | App answered | Expected |
|---|---|---|---|---|
| t071 | `It: Chapter Two` | 2019 | `Chapter Two` | `It: Chapter Two` |
| t072 | `It: Chapter Two 4K` | 2019 | `Chapter Two` | `It: Chapter Two` |
| t073 | `xXx: Return of Xander Cage` | 2017 | `Return of Xander Cage` | `xXx: Return of Xander Cage` |
| t074 | `Ali: Fear Eats the Soul` | 1974 | `Fear Eats the Soul` | `Ali: Fear Eats the Soul` |
| t075 | `الهيبة - العودة` | 2018 | `العودة` | `الهيبة - العودة` |
| t082 | `Up - 2009` | 2009 | `2009` | `Up` |
| t084 | `عمر - 2013` | 2013 | `2013` | `عمر` |

**Recommended fix:** The most harmful group: the film loses its name ("It: Chapter Two" becomes "Chapter Two", "Up - 2009" becomes "2009"). Fix in `PREFIX`: take off a prefix only when it is in the list of known language codes and written in capitals ("EN - ", "AR | "), never any 2 or 3 letters; for Arabic only a list of known words (عربي, اجنبي, تركي, هندي, مترجم, مدبلج, كرتون), never any Arabic word. And never when what is left is only a year.

### Tag word inside a real name (3)

| Case | Provider name | Year | App answered | Expected |
|---|---|---|---|---|
| t032 | `Cam HD` | 2018 | `Cam HD` | `Cam` |
| t076 | `المترجم` | 2020 | `ال` | `المترجم` |
| t077 | `المترجم HD` | 2020 | `المترجم HD` | `المترجم` |

**Recommended fix:** Arabic مترجم and مدبلج are taken out even inside a longer word ("المترجم", a film's own name, becomes "ال"): match them as whole words only. "Cam HD": the safety rule "too little left, keep the whole name" puts the tags back; when the whole name is one tag word plus other tags, keep the first word and still drop the rest.

### Year left in the name (4)

| Case | Provider name | Year | App answered | Expected |
|---|---|---|---|---|
| t027 | `Oppenheimer \| 2023 \| 4K` | 2023 | `Oppenheimer \|` | `Oppenheimer` |
| t029 | `Oppenheimer 2023 (2023)` | 2023 | `Oppenheimer 2023` | `Oppenheimer` |
| t097 | `Dune - 2021` | - | `Dune - 2021` | `Dune` |
| t310 | `Game of Thrones (2011) S01 1080p` | 2011 | `Game of Thrones (2011) S01` | `Game of Thrones S01` |

**Recommended fix:** Take the year off when it is the title's year and (a) stands between bars (`Name | 2023 | 4K`), (b) is written twice (`Name 2023 (2023)`), (c) is in brackets in the middle, before a season tag (`Name (2011) S01`), or (d) comes after a dash with no year field (`Name - 2021`: a dash before a year at the end is as clear as brackets).

### Underscores as spaces (1)

| Case | Provider name | Year | App answered | Expected |
|---|---|---|---|---|
| t197 | `The_Dark_Knight_2008` | 2008 | `The_Dark_Knight_` | `The Dark Knight` |

**Recommended fix:** Like dots: when a name has two or more underscores and no space, read them as spaces before anything else.

### Name that is a number keeps its year (7)

| Case | Provider name | Year | App answered | Expected |
|---|---|---|---|---|
| t124 | `1917 (2019)` | 2019 | `1917 (2019)` | `1917` |
| t127 | `2012 (2009) FHD` | 2009 | `2012 (2009)` | `2012` |
| t128 | `2012 2009` | 2009 | `2012 2009` | `2012` |
| t130 | `300 (2006) 4K` | 2006 | `300 (2006)` | `300` |
| t137 | `M (1931)` | 1931 | `M (1931)` | `M` |
| t151 | `24 (2001)` | 2001 | `24 (2001)` | `24` |
| t153 | `1923 2022 HD` | 2022 | `1923 2022` | `1923` |

**Recommended fix:** `dropYear` refuses when what is left is only digits, to protect "1917" and "2012". Keep that for a bare second number with no year field, but allow it when the year is in brackets ("1917 (2019)", "300 (2006)", "24 (2001)"), or equals the title's year field ("2012 2009" with year 2009). Same for one-letter names ("M (1931)").

### Number that is part of the name dropped as the year (2)

| Case | Provider name | Year | App answered | Expected |
|---|---|---|---|---|
| t120 | `Airport 1975` | 1974 | `Airport` | `Airport 1975` |
| t121 | `Dracula 2000` | 2000 | `Dracula` | `Dracula 2000` |

**Recommended fix:** "Airport 1975" (made in 1974) and "Dracula 2000" (made in 2000) lose their number because it is the release year or one off. No name rule can tell these from "Dune 2021". Recommended: leave the rule, and let the matched TMDB name win when it ends in the same number the rule took off. Until then these two stay known.

### Number in front stays (3)

| Case | Provider name | Year | App answered | Expected |
|---|---|---|---|---|
| t142 | `05. 12 Angry Men` | 1957 | `05. 12 Angry Men` | `12 Angry Men` |
| t158 | `02 - Heat` | 1995 | `02 - Heat` | `Heat` |
| t161 | `[05] Heat` | 1995 | `[05] Heat` | `Heat` |

**Recommended fix:** `NUMBER_IN_FRONT` accepts only `_` and `.` after the number, and only a letter after that. Also accept a number with a zero in front followed by a dash ("02 - Heat"), a number in square brackets ("[05] Heat"), and a name that itself starts with a number after "05. " ("05. 12 Angry Men"). Never a number without a zero and a dash alone ("9-1-1", "2 Fast 2 Furious" must stay).

### فيلم or مسلسل in front (3)

| Case | Provider name | Year | App answered | Expected |
|---|---|---|---|---|
| t241 | `فيلم الفيل الأزرق` | 2014 | `فيلم الفيل الأزرق` | `الفيل الأزرق` |
| t247 | `فيلم الممر 2019 HD` | 2019 | `فيلم الممر` | `الممر` |
| t257 | `مسلسل الهيبة` | 2017 | `مسلسل الهيبة` | `الهيبة` |

**Recommended fix:** Drop "فيلم" (film) and "مسلسل" (series) as the first word when at least one more word follows.

## The clean name is right, but the copy is not joined to its work

### Same work, year field differs (3)

| Case | Provider name | Year | Should join | App's key | Key of its work |
|---|---|---|---|---|---|
| t096 | `Dune (2021)` | - | `Dune` (t088) | `name:MOVIE:dune\|` | `name:MOVIE:dune\|2021` |
| t103 | `Tenet (2020)` | empty | `Tenet` (t102) | `name:MOVIE:tenet\|` | `name:MOVIE:tenet\|2020` |
| t105 | `Parasite 2019 4K` | 2020 | `Parasite (2019)` (t104) | `name:MOVIE:parasite\|2020` | `name:MOVIE:parasite\|2019` |

**Recommended fix:** `Works.nameKey` takes the year only from the year field. When the field is empty, use the year written in the name ("Dune (2021)"); when both are there and one apart, use the one in the name. Then a copy with no year field joins its work.

### Same work, punctuation differs (10)

| Case | Provider name | Year | Should join | App's key | Key of its work |
|---|---|---|---|---|---|
| t101 | `Dune Part Two (2024)` | 2024 | `Dune: Part Two` (t100) | `name:MOVIE:dune part two\|2024` | `name:MOVIE:dune: part two\|2024` |
| t139 | `2001 A Space Odyssey (1968)` | 1968 | `2001: A Space Odyssey` (t138) | `name:MOVIE:2001 a space odyssey\|1968` | `name:MOVIE:2001: a space odyssey\|1968` |
| t176 | `The Godfather: Part II` | 1974 | `The Godfather Part II` (t175) | `name:MOVIE:the godfather: part ii\|1974` | `name:MOVIE:the godfather part ii\|1974` |
| t178 | `Terminator 2 - Judgment Day (1991) 1080p` | 1991 | `Terminator 2: Judgment Day` (t177) | `name:MOVIE:terminator 2 - judgment day\|1991` | `name:MOVIE:terminator 2: judgment day\|1991` |
| t180 | `John Wick Chapter 4 4K` | 2023 | `John Wick: Chapter 4` (t179) | `name:MOVIE:john wick chapter 4\|2023` | `name:MOVIE:john wick: chapter 4\|2023` |
| t182 | `Fast and Furious 6` | 2013 | `Fast & Furious 6` (t181) | `name:MOVIE:fast and furious 6\|2013` | `name:MOVIE:fast & furious 6\|2013` |
| t217 | `Spider Man No Way Home` | 2021 | `Spider-Man: No Way Home` (t216) | `name:MOVIE:spider man no way home\|2021` | `name:MOVIE:spider-man: no way home\|2021` |
| t219 | `Ocean’s Eleven` | 2001 | `Ocean's Eleven` (t218) | `name:MOVIE:ocean’s eleven\|2001` | `name:MOVIE:ocean's eleven\|2001` |
| t221 | `WALL-E` | 2008 | `WALL·E` (t220) | `name:MOVIE:wall-e\|2008` | `name:MOVIE:wall·e\|2008` |
| t223 | `Mad Max Fury Road (2015) HDR` | 2015 | `Mad Max: Fury Road` (t222) | `name:MOVIE:mad max fury road\|2015` | `name:MOVIE:mad max: fury road\|2015` |

**Recommended fix:** In the key only (not on screen): turn everything that is not a letter or a digit into one space, read "&" as "and", drop apostrophes. "Spider-Man: No Way Home" and "Spider Man No Way Home" then get one key. `Versions.kt` already has this pattern (`NOT_WORDS`).

### Same work, 2 or II or ٢ (3)

| Case | Provider name | Year | Should join | App's key | Key of its work |
|---|---|---|---|---|---|
| t169 | `Rocky 2` | 1979 | `Rocky II` (t168) | `name:MOVIE:rocky 2\|1979` | `name:MOVIE:rocky ii\|1979` |
| t188 | `Frozen 2 مدبلج` | 2019 | `Frozen II` (t187) | `name:MOVIE:frozen 2\|2019` | `name:MOVIE:frozen ii\|2019` |
| t244 | `الفيل الأزرق ٢` | 2019 | `الفيل الأزرق 2` (t243) | `name:MOVIE:الفيل الأزرق ٢\|2019` | `name:MOVIE:الفيل الأزرق 2\|2019` |

**Recommended fix:** In the key only: Arabic-Indic digits (٠-٩) become 0-9, and a Roman numeral II to X as the last word (or before ":") becomes its number. Not a lone "I", and not "V" or "X" as the only word.

### Same work, accents and Turkish letters (9)

| Case | Provider name | Year | Should join | App's key | Key of its work |
|---|---|---|---|---|---|
| t226 | `Amelie` | 2001 | `Amélie` (t225) | `name:MOVIE:amelie\|2001` | `name:MOVIE:amélie\|2001` |
| t228 | `Les Miserables (2012)` | 2012 | `Les Misérables` (t227) | `name:MOVIE:les miserables\|2012` | `name:MOVIE:les misérables\|2012` |
| t272 | `Dirilis Ertugrul` | 2014 | `Diriliş: Ertuğrul` (t271) | `name:SERIES:dirilis ertugrul\|2014` | `name:SERIES:diriliş: ertuğrul\|2014` |
| t273 | `DİRİLİŞ: ERTUĞRUL` | 2014 | `Diriliş: Ertuğrul` (t271) | `name:SERIES:di̇ri̇li̇ş: ertuğrul\|2014` | `name:SERIES:diriliş: ertuğrul\|2014` |
| t279 | `Cukur` | 2017 | `Çukur` (t278) | `name:SERIES:cukur\|2017` | `name:SERIES:çukur\|2017` |
| t282 | `Ask-i Memnu` | 2008 | `Aşk-ı Memnu` (t281) | `name:SERIES:ask-i memnu\|2008` | `name:SERIES:aşk-ı memnu\|2008` |
| t284 | `Kis Uykusu (2014)` | 2014 | `Kış Uykusu` (t283) | `name:MOVIE:kis uykusu\|2014` | `name:MOVIE:kış uykusu\|2014` |
| t287 | `Muslum 2018` | 2018 | `Müslüm` (t285) | `name:MOVIE:muslum\|2018` | `name:MOVIE:müslüm\|2018` |
| t291 | `Istanbul Kirmizisi` | 2017 | `İstanbul Kırmızısı` (t290) | `name:SERIES:istanbul kirmizisi\|2017` | `name:SERIES:i̇stanbul kırmızısı\|2017` |

**Recommended fix:** In the key only: take accents off (é to e, ü to u, ç to c, ş to s, ğ to g, ö to o) and fold the Turkish i letters (İ, I, ı all to i). Lowercase with a fixed locale: today "DİRİLİŞ" in capitals does not even match "Diriliş".

### Same work, Arabic spelling (12)

| Case | Provider name | Year | Should join | App's key | Key of its work |
|---|---|---|---|---|---|
| t238 | `الفيل الازرق` | 2014 | `الفيل الأزرق` (t237) | `name:MOVIE:الفيل الازرق\|2014` | `name:MOVIE:الفيل الأزرق\|2014` |
| t240 | `الْفِيلُ الأَزْرَق` | 2014 | `الفيل الأزرق` (t237) | `name:MOVIE:الْفِيلُ الأَزْرَق\|2014` | `name:MOVIE:الفيل الأزرق\|2014` |
| t249 | `كيره والجن` | 2022 | `كيرة والجن` (t248) | `name:MOVIE:كيره والجن\|2022` | `name:MOVIE:كيرة والجن\|2022` |
| t251 | `الرِّسَالَة` | 1976 | `الرسالة` (t250) | `name:MOVIE:الرِّسَالَة\|1976` | `name:MOVIE:الرسالة\|1976` |
| t252 | `الرساله` | 1976 | `الرسالة` (t250) | `name:MOVIE:الرساله\|1976` | `name:MOVIE:الرسالة\|1976` |
| t254 | `الهيبه` | 2017 | `الهيبة` (t253) | `name:SERIES:الهيبه\|2017` | `name:SERIES:الهيبة\|2017` |
| t255 | `الـهـيـبـة` | 2017 | `الهيبة` (t253) | `name:SERIES:الـهـيـبـة\|2017` | `name:SERIES:الهيبة\|2017` |
| t259 | `ليالى الحلمية` | 1987 | `ليالي الحلمية` (t258) | `name:SERIES:ليالى الحلمية\|1987` | `name:SERIES:ليالي الحلمية\|1987` |
| t261 | `الإختيار` | 2020 | `الاختيار` (t260) | `name:SERIES:الإختيار\|2020` | `name:SERIES:الاختيار\|2020` |
| t263 | `الانسة فرح` | 2019 | `الآنسة فرح` (t262) | `name:SERIES:الانسة فرح\|2019` | `name:SERIES:الآنسة فرح\|2019` |
| t265 | `مدرسه الروابي للبنات` | 2021 | `مدرسة الروابي للبنات` (t264) | `name:SERIES:مدرسه الروابي للبنات\|2021` | `name:SERIES:مدرسة الروابي للبنات\|2021` |
| t269 | `قيامة ارطغرل` | 2014 | `قيامة أرطغرل` (t267) | `name:SERIES:قيامة ارطغرل\|2014` | `name:SERIES:قيامة أرطغرل\|2014` |

**Recommended fix:** In the key only: drop the short-vowel marks and the stretch line (ـ), then أ إ آ ٱ to ا, ى to ي, ة to ه. The name on screen stays as the provider wrote it.

### Same season, written another way (6)

| Case | Provider name | Year | Should join | App's key | Key of its work |
|---|---|---|---|---|---|
| t306 | `Game of Thrones Season 1` | 2011 | `Game of Thrones S01` (t305) | `name:SERIES:game of thrones season 1\|2011` | `name:SERIES:game of thrones s01\|2011` |
| t307 | `Game of Thrones - Season 1` | 2011 | `Game of Thrones S01` (t305) | `name:SERIES:game of thrones - season 1\|2011` | `name:SERIES:game of thrones s01\|2011` |
| t308 | `Game of Thrones S1` | 2011 | `Game of Thrones S01` (t305) | `name:SERIES:game of thrones s1\|2011` | `name:SERIES:game of thrones s01\|2011` |
| t316 | `الهيبة الجزء الثاني` | 2018 | `الهيبة الموسم الثاني` (t315) | `name:SERIES:الهيبة الجزء الثاني\|2018` | `name:SERIES:الهيبة الموسم الثاني\|2018` |
| t317 | `الهيبة ج2` | 2018 | `الهيبة الموسم الثاني` (t315) | `name:SERIES:الهيبة ج2\|2018` | `name:SERIES:الهيبة الموسم الثاني\|2018` |
| t319 | `Kuruluş Osman S01` | 2019 | `Kuruluş Osman 1. Sezon` (t318) | `name:SERIES:kuruluş osman s01\|2019` | `name:SERIES:kuruluş osman 1. sezon\|2019` |

**Recommended fix:** Owner's decision first: a provider that lists each season as a title of its own ("Game of Thrones S01", "... S02"). The golden set expects seasons to stay apart (joining them by name would hide all but one), and "S01", "S1", "Season 1", "1. Sezon", "الموسم الثاني", "الجزء الثاني", "ج2" to be one and the same season. Recommended: read the season number out of the name into the key (name + season number), and later show such titles as seasons of one series.

## Suggested order

1. The language prefix that eats real names, and tag words inside a real name (10 cases): the only groups where a film shows under a wrong name that looks right.
2. One "key" form of the name in `Works.nameKey` (punctuation, accents, Turkish and Arabic letters, digits, year from the name): 37 cases with one small function, nothing changes on screen.
3. The word lists (formats, languages, editions, فيلم / مسلسل) and tag shapes: 31 cases.
4. Years and numbers (year left in, number names, numbers in front, underscores): 15 cases.
5. Seasons listed as titles: after the owner decides.
