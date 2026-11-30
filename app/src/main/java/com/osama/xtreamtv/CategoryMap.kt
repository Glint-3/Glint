package com.osama.xtreamtv

/**
 * One place that reads a provider's category name and says what it is (Foundations fd10).
 *
 * "EN | Comedy HD", "تركي مدبلج يعرض الان", "رمضان 2025", "Netflix Movies 4K": [read] gives the
 * name to show and what the name says (genres, origin, dubbed or subtitled, kinds such as Kids or
 * Ramadan, a streaming service, adult, the quality). [sameCategory] says when two categories are
 * one once their quality is off ("Action HD" and "Action 4K"), so one card can stand for both.
 *
 * Every word list is below, in English, Arabic and Turkish spellings; words are compared with
 * [TextRules.fold], so case, accents, hamza forms and ة/ه never matter. The golden set
 * (qa/golden/categories.json, `GoldenCategoriesTest`) holds the expected answer for every rule.
 *
 * No Android classes: the unit tests run it on any computer.
 */
object CategoryMap {

    /** What a category is besides its genres. */
    enum class Kind {
        KIDS, RAMADAN, ANIME, NOW_SHOWING, NEW, CLASSICS, POPULAR, SHOWS, PLAYS, COLLECTIONS, AWARDS, THREE_D
    }

    /**
     * What a category's name says.
     * - [name]: the name to show. Quality ("4K", "HD"), a language code in front ("EN |"), signs
     *   and brackets are off, and the page's own word ("Movies", "افلام" on Movies; "Series",
     *   "مسلسلات" on Series) unless nothing else is left. Words in capitals are written as names
     *   ("ACTION" -> "Action"); short ones ("OSN", "HBO") stay.
     * - [genres]: from our fixed list ([GENRES]), in English, in the order the name says them.
     * - [origin]: where the titles come from or their language ([ORIGINS]), or null.
     * - [dubbed], [subtitled]: the name says so ("مدبلج", "Dubbed", "Dublaj"; "مترجم", "Altyazılı").
     * - [kinds]: Kids, Ramadan, Anime, now showing, ...
     * - [year]: a year in the name; for Ramadan a Hijri year (1420-1450) is turned into its Gregorian one.
     * - [service]: a streaming service's name, as plain text ("Netflix"), never a logo.
     * - [adult]: an adults-only category. Shown by default; kept so a switch can hide them later.
     * - [quality]: the best quality the name says: "4K", "FHD", "HD", "SD", or null.
     * - [multi]: the name says its titles carry several sound languages in one file ("FILMS 2026
     *   MULTI FR": French beside the film's own; the provider's own label, 22 Nov: a third of that
     *   provider's files held several sounds, and its details answer says nothing).
     */
    data class Reading(
        val name: String,
        val genres: List<String>,
        val origin: String?,
        val dubbed: Boolean,
        val subtitled: Boolean,
        val kinds: Set<Kind>,
        val year: Int?,
        val service: String?,
        val adult: Boolean,
        val quality: String?,
        val multi: Boolean = false,
    ) {
        /**
         * Two categories with the same key are one (see [sameCategory]): the shown name, folded. A
         * language code that was taken off does not count (owner, 2026-11-18: "Comedy", "EN | Comedy"
         * and "AR | Comedy" are one card; the origin stays here for the Filter's Language section).
         */
        val key: String get() = TextRules.fold(name)
    }

    /** True when [a] and [b] are one category once quality and language codes are off: the same shown name, compared folded. */
    fun sameCategory(a: String, b: String, type: ContentType): Boolean = read(a, type).key == read(b, type).key

    /**
     * The provider's categories as cards (owner, 2026-11-18): categories that are one once quality
     * and language codes are off ("Action HD", "Action 4K", "EN | Action") are one card, named
     * cleanly. Each: the ids of its categories with commas between (one id when it is alone), and
     * its name. In the order given: a card stands where its first category stood.
     */
    fun joined(categories: List<Category>, type: ContentType): List<Pair<String, String>> {
        val groups = LinkedHashMap<String, MutableList<Category>>()
        val names = HashMap<String, String>()
        for (cat in categories) {
            val r = read(cat.name, type)
            // A name that is nothing but tags ("4K") stays its own card under its own name.
            val key = r.key.ifBlank { "id:${cat.id}" }
            groups.getOrPut(key) { ArrayList() }.add(cat)
            names.putIfAbsent(key, r.name.ifBlank { cat.name })
        }
        return groups.map { (key, cats) -> cats.joinToString(",") { it.id } to names.getValue(key) }
    }

    /** What the category named [name] holds, on the page of [type]. */
    fun read(name: String, type: ContentType): Reading {
        cache["${type.ordinal}$name"]?.let { return it }
        val r = readNow(name, type)
        if (cache.size > 4000) cache.clear()
        cache["${type.ordinal}$name"] = r
        return r
    }

    // ---- The word lists -------------------------------------------------------------------------

    /** Our genres, as shown. A category name can only give one of these. */
    val GENRES = listOf("Action", "Adventure", "Animation", "Biography", "Comedy", "Crime", "Documentary", "Drama", "Family",
        "Fantasy", "History", "Horror", "Music", "Mystery", "News", "Religious", "Romance", "Sci-Fi", "Sport", "Thriller", "War", "Western")

    /** Our origins, as shown. */
    val ORIGINS = listOf("Arabic", "Egyptian", "Gulf", "Syrian/Lebanese", "Iraqi", "North African", "Jordanian", "Palestinian",
        "Turkish", "Indian", "Pakistani", "Korean", "Japanese", "Chinese", "Thai", "Asian", "Persian", "Kurdish", "English",
        "French", "German", "Italian", "Spanish/Latin", "Dutch", "Russian", "Foreign")

    private enum class Field { GENRE, ORIGIN, DUB, SUB, KIND, SERVICE, ADULT, QUALITY, STRIP, MOVIE_WORD, SERIES_WORD, PAGE_WORD }

    private class Entry(val words: List<String>, val effects: List<Pair<Field, String>>)

    private val entries = ArrayList<Entry>()

    private fun add(field: Field, value: String, vararg spellings: String) {
        for (s in spellings) entries.add(Entry(TextRules.fold(s).split(' ').filter { it.isNotEmpty() }, listOf(field to value)))
    }

    private fun addMany(effects: List<Pair<Field, String>>, vararg spellings: String) {
        for (s in spellings) entries.add(Entry(TextRules.fold(s).split(' ').filter { it.isNotEmpty() }, effects))
    }

    init {
        val g = Field.GENRE
        add(g, "Action", "action", "aksiyon", "اكشن", "أكشن", "حركة", "حركه")
        add(g, "Adventure", "adventure", "adventures", "macera", "مغامرة", "مغامرات")
        add(g, "Comedy", "comedy", "comedies", "komedi", "كوميدي", "كوميديا", "كوميدية", "كوميدى")
        add(g, "Drama", "drama", "dramas", "dram", "دراما", "درامي")
        add(g, "Horror", "horror", "korku", "رعب")
        add(g, "Thriller", "thriller", "thrillers", "suspense", "gerilim", "إثارة", "اثاره", "تشويق")
        add(g, "Romance", "romance", "romantic", "romantik", "رومانسي", "رومانسية", "رومنسي", "رومانسى")
        add(g, "Sci-Fi", "sci-fi", "scifi", "sci fi", "science fiction", "bilim kurgu", "bilimkurgu", "خيال علمي")
        add(g, "Fantasy", "fantasy", "fantastik", "فانتازيا", "فانتازي", "خيال", "خيالي")
        add(g, "Family", "family", "aile", "عائلي", "عائلية", "أسري", "أسرية")
        add(g, "Animation", "animation", "animated", "animasyon", "انيميشن", "انميشن", "أنيميشن")
        add(g, "Documentary", "documentary", "documentaries", "docu", "docs", "belgesel", "وثائقي", "وثائقية", "وثائقيات")
        add(g, "Crime", "crime", "gangster", "polisiye", "suç", "جريمة", "جرائم", "بوليسي", "بوليسية")
        add(g, "War", "war", "savaş", "حرب", "حربي", "حربية", "حروب")
        add(g, "History", "history", "historical", "tarih", "tarihi", "تاريخ", "تاريخي", "تاريخية")
        add(g, "Music", "music", "musical", "müzik", "müzikal", "موسيقى", "موسيقي", "موسيقية", "غنائي")
        add(g, "Sport", "sport", "sports", "spor", "رياضة", "رياضي", "رياضية", "football", "soccer", "futbol", "كرة القدم",
            "wrestling", "wwe", "ufc", "boxing", "مصارعة", "ملاكمة")
        add(g, "Mystery", "mystery", "gizem", "غموض")
        add(g, "Western", "western", "westerns", "kovboy", "cowboy", "ويسترن", "كاوبوي")
        add(g, "Biography", "biography", "biographical", "biopic", "biyografi", "سيرة ذاتية", "سير ذاتية")
        add(g, "News", "news", "haber", "haberler", "أخبار", "اخبار", "إخبارية")
        add(g, "Religious", "religious", "islamic", "dini", "ديني", "دينية", "اسلامي", "إسلامي", "إسلامية", "quran", "قرآن", "قران")
        // Cartoons are animation for children; anime is animation with its own kind.
        addMany(listOf(g to "Animation", Field.KIND to "KIDS"), "cartoon", "cartoons", "çizgi film", "كرتون", "كارتون", "رسوم متحركة")
        addMany(listOf(g to "Animation", Field.KIND to "ANIME"), "anime", "animes", "انمي", "أنمي", "انيمي", "أنيمي")

        val o = Field.ORIGIN
        add(o, "Arabic", "arabic", "arab", "arb", "arabia", "arapça", "عربي", "عربية", "عربى", "عرب")
        add(o, "Egyptian", "egyptian", "egypt", "mısır", "مصري", "مصرية", "مصر", "مصرى")
        add(o, "Gulf", "gulf", "khaleeji", "khaliji", "خليجي", "خليجية", "خليجى", "سعودي", "سعودية", "كويتي", "كويتية",
            "إماراتي", "إماراتية", "بحريني", "قطري", "عماني")
        add(o, "Syrian/Lebanese", "syrian", "lebanese", "سوري", "سورية", "لبناني", "لبنانية", "شامي", "شامية")
        add(o, "Iraqi", "iraqi", "عراقي", "عراقية")
        add(o, "North African", "moroccan", "tunisian", "algerian", "مغربي", "مغربية", "تونسي", "تونسية", "جزائري", "جزائرية", "ليبي", "مغاربي")
        add(o, "Jordanian", "jordanian", "أردني", "أردنية")
        add(o, "Palestinian", "palestinian", "فلسطيني", "فلسطينية")
        add(o, "Turkish", "turkish", "turk", "türk", "türkiye", "yerli", "تركي", "تركية", "تركى")
        add(o, "Indian", "indian", "india", "hindi", "hint", "bollywood", "tamil", "هندي", "هندية", "هندى", "بوليوود")
        add(o, "Pakistani", "pakistani", "باكستاني")
        add(o, "Korean", "korean", "kore", "k-drama", "kdrama", "كوري", "كورية", "كورى", "كيدراما")
        add(o, "Japanese", "japanese", "japon", "ياباني", "يابانية")
        add(o, "Chinese", "chinese", "çin", "صيني", "صينية")
        add(o, "Thai", "thai", "تايلندي", "تايلاندي")
        add(o, "Asian", "asian", "asya", "آسيوي", "آسيوية")
        add(o, "Persian", "persian", "iranian", "farsi", "إيراني", "إيرانية", "فارسي")
        add(o, "Kurdish", "kurdish", "kürtçe", "كردي", "كردية")
        add(o, "English", "english", "ingilizce", "american", "british", "usa", "hollywood", "إنجليزي", "انجليزي", "أمريكي", "أمريكية", "امريكي", "بريطاني", "هوليوود")
        add(o, "French", "french", "fransız", "فرنسي", "فرنسية")
        add(o, "German", "german", "alman", "ألماني", "ألمانية")
        add(o, "Italian", "italian", "italyan", "إيطالي", "إيطالية")
        add(o, "Spanish/Latin", "spanish", "spain", "latino", "latin", "mexican", "ispanyol", "إسباني", "اسباني", "لاتيني", "مكسيكي", "مكسيكية")
        add(o, "Russian", "russian", "rus", "روسي", "روسية")
        add(o, "Foreign", "foreign", "international", "yabancı", "أجنبي", "أجنبية", "اجنبى")

        // Dubbed and subtitled. The dub is Arabic unless it says otherwise: "Hindi Dubbed" and "Korean
        // Dubbed" are Indian and Korean titles dubbed into Arabic (owner, 2026-11-18), so a named
        // language there is the origin. Arabic or Turkish written right next to the word is the
        // language of the dub or the subtitles, not where the titles come from ("مدبلج عربي",
        // "Arabic Dubbed", "Türkçe Dublaj": no origin).
        add(Field.DUB, "", "dubbed", "dub", "dublaj", "dublajlı", "مدبلج", "مدبلجة", "مدبلجه",
            "مدبلج عربي", "مدبلجة عربي", "مدبلج بالعربي", "مدبلجة بالعربي", "مدبلج للعربية", "عربي مدبلج", "arabic dubbed", "arabic dub",
            "türkçe dublaj", "tr dublaj", "نسخة مدبلجة")
        add(Field.SUB, "", "subbed", "sub", "subs", "subtitled", "altyazı", "altyazılı", "vostfr", "مترجم", "مترجمة",
            "مترجم عربي", "مترجمة عربي", "مترجم بالعربي", "arabic sub", "arabic subbed", "türkçe altyazılı", "tr altyazılı", "نسخة مترجمة")

        val k = Field.KIND
        add(k, "KIDS", "kids", "kid", "children", "child", "çocuk", "çocuklar", "أطفال", "الاطفال", "طفل")
        add(k, "RAMADAN", "ramadan", "ramazan", "رمضان", "رمضانية")
        add(k, "NOW_SHOWING", "now showing", "now airing", "airing", "currently airing", "on air", "ongoing", "yayında",
            "يعرض الآن", "تعرض الآن", "يعرض حاليا", "تعرض حاليا", "جاري العرض", "قيد العرض", "يعرض", "تعرض")
        add(k, "NEW", "new", "new releases", "latest", "recently added", "yeni", "جديد", "جديدة", "أحدث", "حديثة")
        add(k, "CLASSICS", "classic", "classics", "klasik", "old", "black and white", "black white", "كلاسيك", "كلاسيكي", "كلاسيكية",
            "قديم", "قديمة", "زمن الفن الجميل", "الزمن الجميل", "أبيض وأسود", "أبيض و أسود", "ابيض واسود")
        add(k, "POPULAR", "trending", "popular", "most watched", "top 10", "الأكثر مشاهدة", "رائج", "popüler")
        add(k, "SHOWS", "tv shows", "shows", "programs", "programmes", "reality", "talk show", "programlar", "برامج", "برنامج", "تلفزيون الواقع")
        add(k, "PLAYS", "plays", "theatre", "theater", "tiyatro", "مسرحيات", "مسرحية", "مسرح")
        add(k, "COLLECTIONS", "collection", "collections", "saga", "box set", "سلاسل", "سلسلة", "koleksiyon")
        add(k, "AWARDS", "oscar", "oscars", "awards", "award winning", "أوسكار")
        add(k, "THREE_D", "3d")

        val s = Field.SERVICE
        add(s, "Netflix", "netflix", "نتفلكس", "نتفليكس")
        add(s, "Shahid", "shahid", "شاهد")
        add(s, "OSN+", "osn", "osn+")
        add(s, "Disney+", "disney", "disney+", "ديزني")
        add(s, "Apple TV+", "apple tv", "apple tv+", "apple")
        add(s, "Prime Video", "amazon", "amazon prime", "prime video", "prime")
        add(s, "HBO", "hbo", "hbo max")
        add(s, "Hulu", "hulu")
        add(s, "Starz", "starz")
        add(s, "Paramount+", "paramount", "paramount+")
        add(s, "Peacock", "peacock")
        add(s, "BluTV", "blutv", "blu tv")
        add(s, "Exxen", "exxen")
        add(s, "Gain", "gain")
        add(s, "Yango Play", "yango", "yango play")
        add(s, "Watch It", "watch it", "watchit", "واتش ات")
        add(s, "Viu", "viu")
        add(s, "iQIYI", "iqiyi")
        add(s, "Crunchyroll", "crunchyroll")

        add(Field.ADULT, "", "adult", "adults", "adults only", "xxx", "porn", "porno", "erotic", "erotik", "yetişkin",
            "للكبار", "للكبار فقط", "كبار فقط")

        val q = Field.QUALITY
        add(q, "4K", "4k", "uhd", "ultra hd", "2160p", "2160", "8k")
        add(q, "FHD", "fhd", "full hd", "1080p", "1080")
        add(q, "HD", "hd", "720p", "720")
        add(q, "SD", "sd", "480p", "480")
        add(Field.STRIP, "", "hevc", "h265", "h 265", "x265", "hdr", "hdr10", "60fps", "vip")

        add(Field.MOVIE_WORD, "", "movies", "movie", "films", "film", "filmler", "filmleri", "أفلام", "افلام", "فيلم", "فلم")
        add(Field.SERIES_WORD, "", "series", "serie", "tv series", "diziler", "dizileri", "dizi", "مسلسلات", "مسلسل")
        add(Field.PAGE_WORD, "", "vod")
    }

    private val byFirst: Map<String, List<Entry>> = entries.groupBy { it.words.first() }
        .mapValues { (_, list) -> list.sortedByDescending { it.words.size } }

    /** Language codes, read only when they stand apart ("EN | Comedy", "Kids [AR]", "|TR| Dizi"). */
    private val CODES = mapOf(
        "en" to "English", "us" to "English", "uk" to "English", "gb" to "English", "ar" to "Arabic", "tr" to "Turkish",
        "in" to "Indian", "hi" to "Indian", "ind" to "Indian", "kr" to "Korean", "ko" to "Korean", "fr" to "French",
        "de" to "German", "es" to "Spanish/Latin", "lat" to "Spanish/Latin", "it" to "Italian", "jp" to "Japanese", "ja" to "Japanese",
        "cn" to "Chinese", "zh" to "Chinese", "ru" to "Russian", "ir" to "Persian", "fa" to "Persian", "pk" to "Pakistani",
        "ku" to "Kurdish", "eg" to "Egyptian", "ksa" to "Gulf", "nl" to "Dutch")

    /**
     * Codes read at the very end of a name written all in capitals ("FILMS POUR ENFANTS FR"), with
     * no sign beside them. Only the ones seen meaning a language there: a short word such as "DE",
     * "ES", "IT", "EN" or "IN" closes too many names in other languages to be trusted alone.
     */
    private val END_CODES = setOf("fr", "nl")

    private val QUALITY_RANK = listOf("SD", "HD", "FHD", "4K")
    private val SEPARATORS = "|:-–—[]()┃▎│¦/•·«»"
    private val TOKEN = Regex("(?:\\+(?=\\p{N}))?[\\p{L}\\p{M}\\p{N}]+(?:['’][\\p{L}\\p{M}]+)*\\+?|&")
    private val ADULT_SIGN = Regex("(?<![0-9٠-٩])(\\+\\s?(18|٨١|١٨|21)|(18|١٨|21)\\s?\\+)(?![0-9٠-٩])")
    private val YEAR = Regex("^(19|20)\\d\\d$")
    private val HIJRI = Regex("^14[2-5]\\d$")
    private val ARABIC_PREFIXES = listOf("وال", "بال", "لل", "ال", "و", "ب", "ل")
    private val cache = java.util.concurrent.ConcurrentHashMap<String, Reading>()

    private class Token(val raw: String, val folded: String, val start: Int, val end: Int) {
        var field: Field? = null
        var drop = false
    }

    /** [word] and its forms without an Arabic "ال", "و", "بال", "لل" in front. */
    private fun forms(word: String): List<String> {
        if (word.isEmpty() || word[0] !in '؀'..'ۿ') return listOf(word)
        val out = arrayListOf(word)
        for (p in ARABIC_PREFIXES) if (word.startsWith(p) && word.length - p.length >= 3) out.add(word.substring(p.length))
        return out
    }

    private fun readNow(raw: String, type: ContentType): Reading {
        val tokens = TOKEN.findAll(raw).map { m -> Token(m.value, TextRules.fold(m.value).replace(" ", ""), m.range.first, m.range.last + 1) }
            .filter { it.folded.isNotEmpty() || it.raw == "&" }.toList()
        val folded = tokens.map { if (it.raw == "&") "and" else it.folded }

        var codeOrigin: String? = null
        // A language code standing apart: the text on each side is the edge or holds a separator, at least one a separator.
        for ((i, t) in tokens.withIndex()) {
            val code = CODES[folded[i]] ?: continue
            if (t.raw.length > 3) continue
            val before = raw.substring(if (i == 0) 0 else tokens[i - 1].end, t.start)
            val after = raw.substring(t.end, if (i == tokens.size - 1) raw.length else tokens[i + 1].start)
            val sepBefore = before.any { it in SEPARATORS }
            val sepAfter = after.any { it in SEPARATORS }
            val edgeBefore = i == 0 && before.isBlank()
            val edgeAfter = i == tokens.size - 1 && after.isBlank()
            if ((sepBefore || edgeBefore) && (sepAfter || edgeAfter) && (sepBefore || sepAfter)) {
                if (codeOrigin == null) codeOrigin = code
                t.field = Field.ORIGIN
                t.drop = true
                continue
            }
            // Beside "MULTI" ("MULTI FR", "NL MULTI"), or closing a name in capitals ("... ENFANTS FR"):
            // the language is read, the name stays as the provider wrote it (22 Nov).
            val besideMulti = folded.getOrNull(i - 1) == "multi" || folded.getOrNull(i + 1) == "multi"
            val closesCapitals = i == tokens.size - 1 && i > 0 && folded[i] in END_CODES && raw.none { it.isLowerCase() }
            if ((besideMulti || closesCapitals) && t.raw == t.raw.uppercase() && codeOrigin == null) codeOrigin = code
        }
        val multi = folded.any { it == "multi" }

        val genres = ArrayList<String>()
        val origins = ArrayList<String>()
        var dubbed = false
        var subtitled = false
        val kinds = java.util.EnumSet.noneOf(Kind::class.java)
        var service: String? = null
        var adult = ADULT_SIGN.containsMatchIn(raw)
        var quality: String? = null

        var i = 0
        while (i < tokens.size) {
            if (tokens[i].field != null) { i++; continue }
            var hit: Entry? = null
            search@ for (f in forms(folded[i])) {
                for (e in byFirst[f].orEmpty()) {
                    if (i + e.words.size > tokens.size) continue
                    var ok = true
                    for (j in 1 until e.words.size) {
                        if (tokens[i + j].field != null || e.words[j] !in forms(folded[i + j])) { ok = false; break }
                    }
                    if (ok && (hit == null || e.words.size > hit.words.size)) hit = e
                }
            }
            if (hit == null) { i++; continue }
            for (j in 0 until hit.words.size) tokens[i + j].field = hit.effects.first().first
            for ((field, value) in hit.effects) when (field) {
                Field.GENRE -> if (value !in genres) genres.add(value)
                Field.ORIGIN -> origins.add(value)
                Field.DUB -> dubbed = true
                Field.SUB -> subtitled = true
                Field.KIND -> kinds.add(Kind.valueOf(value))
                Field.SERVICE -> if (service == null) service = value
                Field.ADULT -> adult = true
                Field.QUALITY -> if (quality == null || QUALITY_RANK.indexOf(value) > QUALITY_RANK.indexOf(quality)) quality = value
                Field.STRIP, Field.PAGE_WORD, Field.MOVIE_WORD, Field.SERIES_WORD -> {}
            }
            // Quality and signs like "HEVC" never stay in the name; the page's own word ("Movies" on Movies) goes too.
            val drop = when (hit.effects.first().first) {
                Field.QUALITY, Field.STRIP -> true
                Field.PAGE_WORD -> type != ContentType.LIVE
                Field.MOVIE_WORD -> type == ContentType.MOVIE
                Field.SERIES_WORD -> type == ContentType.SERIES
                else -> false
            }
            if (drop) for (j in 0 until hit.words.size) tokens[i + j].drop = true
            i += hit.words.size
        }

        // Where the titles come from: the words first, the code as a fallback. Next to a dub, Arabic
        // is the dub's language when another origin is named ("تركي مدبلج عربي" is Turkish).
        val origin = when {
            origins.isEmpty() -> codeOrigin
            dubbed && origins.size > 1 && origins.first() == "Arabic" -> origins.first { it != "Arabic" }
            else -> origins.first()
        }

        var year: Int? = null
        for (f in folded) {
            if (YEAR.matches(f)) { year = f.toInt(); break }
            if (Kind.RAMADAN in kinds && HIJRI.matches(f)) {
                val h = f.toInt()
                if (h in 1420..1450) { year = h + 579; break }
            }
        }

        val shown = build(raw, tokens) { it.drop }.ifEmpty {
            build(raw, tokens) { it.drop && it.field != Field.MOVIE_WORD && it.field != Field.SERIES_WORD }
        }.ifEmpty { build(raw, tokens) { false } }.ifEmpty { raw.trim() }

        return Reading(shown, genres, origin, dubbed, subtitled, kinds, year, service, adult, quality, multi)
    }

    /** The name from the tokens [drop] keeps: the text between two kept neighbours stays (signs off), anything else is one space. */
    private fun build(raw: String, tokens: List<Token>, drop: (Token) -> Boolean): String {
        val sb = StringBuilder()
        var last = -1
        for ((i, t) in tokens.withIndex()) {
            if (drop(t)) continue
            if (sb.isNotEmpty()) {
                if (last == i - 1) {
                    val between = raw.substring(tokens[last].end, t.start).map { if (it in " -:,.'’!/" ) it else ' ' }.joinToString("")
                    val cleaned = between.replace(Regex("\\s+"), " ")
                    sb.append(if (cleaned.isBlank() || cleaned.trim() == "/") " " else cleaned)
                } else sb.append(' ')
            }
            sb.append(caps(t.raw))
            last = i
        }
        return sb.toString().replace(Regex("\\s+"), " ").trim(' ', '-', ':', ',', '.', '/', '’', '\'')
    }

    /** A word all in capitals, four letters or more, written as a name ("ACTION" -> "Action", "AKSİYON" -> "Aksiyon"). */
    private fun caps(word: String): String {
        val letters = word.filter { it.isLetter() }
        if (letters.length < 4 || letters.any { !it.isUpperCase() } || letters.any { it in '؀'..'ۿ' }) return word
        val low = word.replace('İ', 'i').lowercase(java.util.Locale.ROOT)
        return low.replaceFirstChar { it.titlecase(java.util.Locale.ROOT) }
    }
}
