package com.osama.xtreamtv

/**
 * Which guide channel is which of our channels (TV guide plan, owner 27 Nov; rules measured in the
 * guide research of 27 Nov: exact names alone 17%, with these rules 31%, with the small alias list
 * 33%, about 1 in 10 rule matches wrong before the country and language checks; "close enough"
 * spelling was 1 in 4 wrong, so it is never used).
 *
 * In order, the first that gives an answer wins:
 * 1. Exact: the channel rule's key of a guide name ([Channels.read]) equals ours.
 * 2. Rules: looser forms on both sides: the guide id written as words ("AlJazeera.Arabic.net" is
 *    "al jazeera arabic"), a label in front dropped, filler words dropped (HD, TV, channel,
 *    Arabic...) and the words glued ("mbc1" = "mbc 1", "aljazeera" = "al jazeera"), "sport" = "sports".
 * 3. Aliases: a few hand rules for well-known names ([ALIASES]).
 * A timeshift copy ("MBC 1 +2") with no guide of its own takes its main channel's, moved by the hours.
 *
 * Every candidate must pass the country and language check: our channel's country or language
 * (from its name: "AR:", "UK |", "English") and the guide channel's (its name, else its id's ending:
 * ".ae", ".uk") must agree when both are known. Arabic countries count as one. A short list of
 * channels that are the same everywhere ([EVERYWHERE]) skips the country part.
 *
 * No Android classes: `GuideMatchTest` runs it anywhere.
 */
object GuideMatch {

    /** One of our channels: where its programmes are kept ([Channels.Channel.guideId]), its key and country. */
    data class Ours(val guideId: String, val key: String, val region: String?)

    /** One channel of a guide file. [source] is the address's place in the list (0 first: it wins a tie). */
    data class Theirs(val source: Int, val id: String, val names: List<String>)

    /** Programmes of guide channel [theirs] go to our [guideId], moved by [shiftSeconds] (a timeshift copy). */
    data class Link(val guideId: String, val shiftSeconds: Long, val how: How, val rank: Int = 0)

    enum class How { EXACT, RULES, ALIAS, TIMESHIFT, HAND }

    /** Words that never tell two channels apart. */
    private val DROP = setOf(
        "hd", "fhd", "uhd", "sd", "tv", "channel", "channels", "the", "digital", "mono", "qanat", "قناه", "قناة",
        "live", "hevc", "network", "official", "ch", "television", "tele", "ar", "arabic", "mena", "me", "hq", "fta",
    )
    private val SAME_WORD = mapOf("sport" to "sports", "spor" to "sports", "sporty" to "sports", "deportes" to "sports", "movie" to "movies")

    private val LEAD_LABEL = Regex("^\\s*[^:|]{1,20}[:|]\\s*")

    /** A few well-known names written differently by guides and providers (from the research's hand check). */
    private val ALIASES: List<Pair<Regex, String>> = listOf(
        Regex("^bein (alkass|al kass)") to "$1",
        Regex("quran kareem") to "holy quran",
        Regex("\\bsaudia\\b") to "saudi",
        // The Arabic name read word by word keeps the Arabic order: "القرآن الكريم السعودية" is "quran kareem saudi" (4 Dec).
        Regex("^quran kareem saudi$") to "saudi quran",
        Regex("^mbc masr 1$") to "mbc masr",
        Regex("\\bal kass\\b") to "alkass",
        Regex("\\bxtra hd (\\d)") to "xtra $1",
        Regex("\\bmasr\\b") to "misr",
        Regex("\\bmisr\\b") to "masr",
        Regex("^kids ") to "",
        Regex("abu dhabi sports?") to "ad sports",
        Regex("\\bmubasher\\b") to "mobasher",
        Regex("^bein xtra") to "bein sports xtra",
        Regex("^bein global$") to "bein sports global",
        Regex("\\biraqia\\b") to "iraqiya",
        Regex("^cartoon network arabia$") to "cartoon network arabic",
        // beIN's own schedule writes "beIN SPORTS EN 1" / "FR 1" where playlists write English / French.
        Regex("""\benglish\b""") to "en",
        Regex("""\bfrench\b""") to "fr",
    )

    /** Channels that are the same programme everywhere: no country check (a language check still applies). */
    private val EVERYWHERE = Regex("jazeera|bbc world|\\bdw\\b|cnn international|france 24|euronews|bloomberg|trt world|\\brt\\b|arabiya|mbc|rotana|i24|hurra|sky news arabia|asharq|araby|mayadeen|iqraa|resalah|fashion tv|mezzo")

    private val ARAB = setOf("AR", "KSA", "UAE", "EG", "MA", "DZ", "TN", "LB", "IQ", "KW", "QA", "JO", "SY", "OM", "BH", "PS", "YE", "LY")
    private val ENGLISH = setOf("EN", "UK", "US", "CA", "AU")

    /** A guide id's last part as a country: "MBC1.ae" is Arabic, "BBCOne.uk" British; ".net", ".com", ".tv" say nothing. */
    private val ID_COUNTRY = buildMap {
        for (c in listOf("ae", "sa", "eg", "qa", "kw", "lb", "jo", "ma", "iq", "bh", "om", "dz", "tn", "sy", "ps", "ly", "sd", "ye")) put(c, "AR")
        put("uk", "UK"); put("gb", "UK"); put("us", "US"); put("ca", "CA"); put("au", "AU")
        put("fr", "FR"); put("de", "DE"); put("tr", "TR"); put("in", "IN"); put("es", "ES"); put("pt", "PT"); put("it", "IT")
        put("nl", "NL"); put("br", "BR"); put("pl", "PL"); put("gr", "GR"); put("ru", "RU"); put("be", "BE"); put("al", "AL")
        // epgshare01's beIN file ids end in ".bein" with no country: it is beIN MENA (Arabic), not the Turkish or French beIN.
        put("bein", "AR")
    }

    private fun group(region: String?): String? = when (region) {
        null -> null
        in ARAB -> "AR"
        in ENGLISH -> "EN"
        else -> region
    }

    private val LEADING_AL = Regex("^(al|el)(?=[a-z])")

    /** The looser form of a key: filler words out, the rest glued ("al jazeera" = "aljazeera"), a leading "al"/"el" dropped. */
    fun compact(key: String): String {
        val words = key.split(' ').filter { it.isNotEmpty() && it !in DROP }.map { SAME_WORD[it] ?: it }
        var s = if (words.isNotEmpty()) words.joinToString("") else key.replace(" ", "")
        s = s.replace("plus", "+")
        s = s.replace(LEADING_AL, "")
        return s
    }

    /**
     * Names some guides write like file names (epgshare01's beIN file, 27 Nov: "logos-_beINSPORTS8_AR",
     * "beIN_SPORTS6_DIGITAL_Mono-d-1_AR", "NEW_beIN-SPORTS-MAX-05_AR", "beIN_SPORTS_XTRA_04_bein.com_AR"):
     * the file words go, the rest is the channel ("beIN SPORTS 8 AR"). The ending _AR / _EN stays: it says the
     * language of the titles, and Arabic titles fit our Arabic channels first.
     */
    fun tidyName(n: String): String = n
        .replace(Regex("(?i)^(logos-?_*|new_+)"), "")
        .replace(Regex("""(?i)[_ -]*bein\.com"""), "")
        .replace(Regex("""(?i)[_ -]?mono-d-1|[_ -]?mono-\d+|_digital|_mono"""), "")
        .replace(Regex("""(?i)(?<=sports)(?=\d)|(?<=xtra)(?=\d)|(?<=max)(?=\d)"""), " ")
        .replace('_', ' ').replace('-', ' ')
        .replace(Regex("""\s+"""), " ").trim()
        // The ending AR / EN is the titles' language (kept apart: titlesArabic), not part of the channel's name.
        .replace(Regex("""(?i)\s(ar|en)$"""), "")

    /**
     * Channel names some guides write only in Arabic letters (epgshare01's AE1: about 115, e.g. "روتانا سينما",
     * "سبيستون", "أبوظبي الرياضية 1"; owner, 27 Nov), read in English letters word by word so they meet the
     * playlist's names ("Rotana Cinema", "Spacetoon", "AD Sports 1"). Only when every word is known (numbers
     * pass as they are); otherwise nothing, never a guess.
     */
    private val ARABIC_WORDS: Map<String, String> = mapOf(
        "روتانا" to "rotana", "سينما" to "cinema", "مصر" to "masr", "كلاسيك" to "classic", "كوميدي" to "comedy",
        "خليجية" to "khalijiah", "دراما" to "drama", "موسيقى" to "music", "السعودية" to "saudi", "زمان" to "zaman",
        "سبيستون" to "spacetoon", "ماجد" to "majid", "كرتون" to "cartoon", "نتورك" to "network", "بالعربية" to "arabic",
        "جونيور" to "junior", "إي" to "e", "فرانس" to "france", "العربية" to "arabic", "عربية" to "arabia",
        "الفرنسية" to "french", "سكاي" to "sky", "نيوز" to "news", "مباشر" to "mubasher", "الجزيرة" to "aljazeera",
        "الحدث" to "alhadath", "أبوظبي" to "abu dhabi", "ابوظبي" to "abu dhabi", "الرياضية" to "sports", "رياضية" to "sports",
        "بريميوم" to "premium", "دبي" to "dubai", "الشارقة" to "sharjah", "عجمان" to "ajman", "الإمارات" to "emirates",
        "الامارات" to "emirates", "القرآن" to "quran", "الكريم" to "kareem", "بينونة" to "baynounah", "ناشيونال" to "national",
        "جيوغرافيك" to "geographic", "ستارز" to "starz", "ستارزبلاي" to "starzplay", "بلاي" to "play", "سبورتس" to "sports",
        "أكشن" to "action", "سيريز" to "series", "موفيز" to "movies", "أفلام" to "aflam", "افلام" to "aflam", "ألوان" to "alwan",
        "زي" to "zee", "ستار" to "star", "بلس" to "plus", "غولد" to "gold", "ماكس" to "max", "سوني" to "sony", "تي" to "t",
        "في" to "v", "إم" to "m", "بي" to "b", "سي" to "c", "إن" to "n", "إنترناشيونال" to "international",
        "الدولية" to "international", "إتش" to "h", "دي" to "d", "كلرز" to "colors", "كولورز" to "colors", "قناة" to "",
        "قناه" to "", "إم بي سي" to "mbc", "ام" to "m", "وناسة" to "wanasah", "بوليوود" to "bollywood", "عالم" to "alam",
        "الأولى" to "1", "الثانية" to "2", "مسلسلات" to "series", "وثائقية" to "documentary", "الوثائقية" to "documentary",
        "الأطفال" to "kids", "أطفال" to "kids", "النيل" to "nile", "الحياة" to "alhayat", "المحور" to "almehwar",
        "صدى" to "sada", "البلد" to "elbalad", "الكويت" to "kuwait", "قطر" to "qatar", "عمان" to "oman", "البحرين" to "bahrain",
        "الأردن" to "jordan", "اليمن" to "yemen", "العراقية" to "iraqiya", "الرابعة" to "4", "الثالثة" to "3",
        "ياس" to "yas", "كلباء" to "kalba", "الوسطى" to "wusta", "دوري" to "league", "الدوري" to "league", "الإيطالي" to "italian",
        "كارتون" to "cartoon", "تونز" to "toons", "إكسترا" to "extra", "ميوزيك" to "music", "تلفزيون" to "tv", "نت" to "net",
        "آسيا" to "asia", "إنديا" to "india", "تشاينا" to "china", "إف" to "f", "آر" to "r", "أل" to "al", "واي" to "y",
        "دبليو" to "w", "ان" to "n", "فيفا+" to "fifa+", "فيفا" to "fifa", "عناوين" to "anaween", "كريكبز" to "cricbuzz",
        "ترافل" to "travel", "ستريم" to "stream", "آسيانت" to "asianet", "آسيانيت" to "asianet", "كيوريوسيتي" to "curiosity",
        "مسالا" to "masala", "كاريم" to "kareem", "فايت" to "fight", "ريبابليك" to "republic", "ساب" to "sab", "سات" to "sat",
        "كنال" to "canal", "بانغلا" to "bangla", "بنغلا" to "bangla", "تاميل" to "tamil", "كانادا" to "canada", "البث" to "live",
        "المباشر" to "live", "كونشيرتو" to "concerto", "سنافر" to "smurfs", "مانوراما" to "manorama", "كيرالا" to "kerala",
    )

    fun latinOf(n: String): String? {
        val body = LEAD_LABEL.find(n)?.let { m -> n.substring(m.range.last + 1) } ?: n
        if (!Regex("[\\u0600-\\u06FF]").containsMatchIn(body)) return null
        val words = body.replace('.', ' ').replace('-', ' ').split(Regex("\\s+")).filter { it.isNotEmpty() }
        val out = ArrayList<String>()
        for (w in words) {
            when {
                w.all { it.isDigit() || it == '+' } -> out.add(w)
                w in ARABIC_WORDS -> ARABIC_WORDS.getValue(w).takeIf { it.isNotEmpty() }?.let { out.add(it) }
                else -> return null
            }
        }
        return out.joinToString(" ").takeIf { it.isNotBlank() }
    }

    /** Every name a guide channel can be known by: its names, each without a front label, and its id as words. */
    fun namesOf(t: Theirs): List<String> {
        val out = LinkedHashSet<String>()
        for (n in t.names) {
            out.add(n); out.add(n.replace('_', ' ')); out.add(tidyName(n))
            latinOf(n)?.let { out.add(it) }
            LEAD_LABEL.find(n)?.let { m -> if (n.length > m.range.last + 1) out.add(n.substring(m.range.last + 1)) }
        }
        out.add(idWords(t.id))
        return out.filter { it.isNotBlank() }
    }

    /** "AlJazeera.Arabic.net" -> "Al Jazeera Arabic"; "MBC1.ae@SD" -> "MBC1". */
    fun idWords(id: String): String {
        var base = id.substringBefore('@')
        if ('.' in base) base = base.replace(Regex("\\.[A-Za-z0-9]{2,6}$"), "")
        base = base.replace('.', ' ').replace('_', ' ')
        base = base.replace(Regex("(?<=[a-z])(?=[A-Z])"), " ")
        return base
    }

    /** Two-letter endings used as plain web names, not countries. */
    private val GENERIC = setOf("tv", "me", "io", "co", "fm", "am", "cc", "ws", "to", "ly")

    private fun idCountry(id: String): String? {
        val tail = id.substringBefore('@').substringAfterLast('.', "").lowercase()
        ID_COUNTRY[tail]?.let { return it }
        // Any other country ending ("MTV.ro", "Nova.cz") is that country: it fits only ours with no country or the same.
        return if (tail.length == 2 && tail.all { it in 'a'..'z' } && tail !in GENERIC) tail.uppercase() else null
    }

    /** [key] with each alias rule tried on it, one after another (the key itself not included). */
    private fun aliasesOf(key: String): Set<String> {
        var variants = setOf(key)
        for ((re, to) in ALIASES) variants = variants + variants.map { re.replace(it, to).trim() }
        return variants - key
    }

    /** A guide channel as matched: its country, and whether its titles are in Arabic (null: not said). */
    private class Entry(val t: Theirs, val region: String?, val arabicTitles: Boolean?, val regionFromId: Boolean = false)

    /** "beIN_SPORTS1_..._AR" / "_EN" and "ar: ..." say the language of the titles, not the channel's country. */
    private val TITLES_AR = Regex("""(?i)(^ar:|[_ ]ar$|\barabic\b)""")
    private val TITLES_EN = Regex("(?i)(^en:|[_ ]en$)")

    private fun titlesArabic(t: Theirs): Boolean? = when {
        t.names.any { TITLES_AR.containsMatchIn(it.trim()) || Regex("[\u0600-\u06FF]").containsMatchIn(it) } -> true
        t.names.any { TITLES_EN.containsMatchIn(it.trim()) } -> false
        else -> null
    }

    /** "ar:" / "en:" in front of a guide's name is the titles' language, not the channel's country (4 Dec: "en: Abu Dhabi Sports 1" was English). */
    private fun nameRegion(t: Theirs): String? =
        t.names.firstNotNullOfOrNull { n -> Channels.read(n.trim().replace(Regex("""(?i)^(ar|en):\s*"""), "").replace(Regex("(?i)[_ ](ar|en)$"), "")).region }

    /**
     * Match [ours] against [theirs] (all guide files together). Returns, for each guide channel id
     * ("source|id"), where its programmes go: for each of ours the best guide channel ([Link.rank] 0) and up to
     * two others ([Link.rank] 1, 2) to use when the best one has no programmes (a twin listed but empty).
     * [preferArabic]: of two twins of one channel (English titles / Arabic titles), the Arabic one first
     * (owner, 27 Nov: Arabic titles on Arabic channels; a setting in TV guide).
     */
    fun match(ours: List<Ours>, theirs: List<Theirs>, preferArabic: Boolean = true): Map<String, List<Link>> {
        val exact = HashMap<String, MutableList<Entry>>()
        val loose = HashMap<String, MutableList<Entry>>()
        val aliased = HashMap<String, MutableList<Entry>>()
        for (t in theirs) {
            val named = nameRegion(t)
            val e = Entry(t, named ?: idCountry(t.id), titlesArabic(t), regionFromId = named == null)
            for (n in namesOf(t)) {
                val k = Channels.read(n).key
                if (k.isEmpty()) continue
                if (n in t.names) exact.getOrPut(k) { ArrayList() }.add(e)
                loose.getOrPut(compact(k)) { ArrayList() }.add(e)
                for (v in aliasesOf(k)) aliased.getOrPut(compact(v)) { ArrayList() }.add(e)
            }
        }
        val out = HashMap<String, MutableList<Link>>()
        fun ranked(o: Ours, list: List<Entry>?): List<Entry> {
            if (list.isNullOrEmpty()) return emptyList()
            val ok = list.filter { fits(o, it) }.distinctBy { it.t.source to it.t.id }
            // Same country first, then the titles' language as chosen, then the earliest address in the list.
            val mine = group(o.region)
            return ok.sortedWith(compareBy<Entry>(
                { if (mine != null && group(it.region) == mine) 0 else if (it.region == null) 1 else 2 },
                { when (it.arabicTitles) { null -> 1; preferArabic -> 0; else -> 2 } },
                { it.t.source },
            ))
        }
        fun find(o: Ours, key: String): Pair<List<Entry>, How>? {
            ranked(o, exact[key]).takeIf { it.isNotEmpty() }?.let { return it to How.EXACT }
            ranked(o, loose[compact(key)]).takeIf { it.isNotEmpty() }?.let { return it to How.RULES }
            // An alias on either side: ours written the guide's way, or the guide's written ours. Both sides are ranked
            // together, so an Arabic-titles twin found only one way still wins as the setting says (4 Dec: Saudia Quran).
            val mine = aliasesOf(key)
            val both = mine.flatMap { v -> loose[compact(v)].orEmpty() } + (mine + key).flatMap { v -> aliased[compact(v)].orEmpty() }
            return ranked(o, both).takeIf { it.isNotEmpty() }?.let { it to How.ALIAS }
        }
        for (o in ours) {
            if (o.key.isEmpty()) continue
            var shift = 0L
            var found = find(o, o.key)
            // "Al Kahera Wal Nas 1" where the guide has only "Al Kahera Wal Nas" (4 Dec): the first of a numbered set.
            if (found == null && o.key.endsWith(" 1")) found = find(o, o.key.dropLast(2))
            if (found == null) {
                // "mbc 1 +2": the main channel's guide, two hours later.
                val m = Regex("""^(.*) \+(\d{1,2})$""").find(o.key)
                if (m != null) {
                    find(o, m.groupValues[1])?.let { found = it.first to How.TIMESHIFT; shift = m.groupValues[2].toLong() * 3600 }
                }
            }
            val (list, how) = found ?: continue
            list.take(3).forEachIndexed { rank, e -> out.getOrPut(id(e.t)) { ArrayList() }.add(Link(o.guideId, shift, how, rank)) }
        }
        return out
    }

    /**
     * Filler schedules (TV walk, 4 Dec): a guide file that copies one made-up schedule onto channels that are not the
     * same (Al Nas, Alfath TV and Misr Quran Kareem: the same 153 programmes; a dozen Quran channels: the same 83).
     * [lists]: for each guide channel ("source|id"), a fingerprint of its whole programme list and how many programmes.
     * Every channel of a group of identical lists ([FILLER_MIN] programmes or more) whose names are not all one channel
     * is filler: our channels do not take it ("No guide for this channel"). One channel listed twice ("MBC1.ae",
     * "MBC1.ae@SD") keeps its programmes.
     */
    fun fillers(theirs: List<Theirs>, lists: Map<String, Pair<Long, Int>>): Set<String> {
        val byList = HashMap<Pair<Long, Int>, MutableList<Theirs>>()
        for (t in theirs) {
            val l = lists[id(t)] ?: continue
            if (l.second < FILLER_MIN) continue
            byList.getOrPut(l) { ArrayList() }.add(t)
        }
        val out = HashSet<String>()
        for (group in byList.values) {
            if (group.size < 2) continue
            val channels = group.map { t -> compact(Channels.read(tidyName(t.names.firstOrNull() ?: idWords(t.id))).key).ifEmpty { compact(idWords(t.id).lowercase()) } }.toSet()
            if (channels.size >= 2) group.forEach { out += id(it) }
        }
        return out
    }

    /** Below this many programmes two equal lists may be chance ("Closed" all day): not called filler. */
    const val FILLER_MIN = 6

    /** The id a guide channel is known by across files: its address's place, then its id. */
    fun id(t: Theirs): String = "${t.source}|${t.id}"

    private fun fits(o: Ours, e: Entry): Boolean {
        val mine = group(o.region)
        val theirs = group(e.region)
        // Arabic programmes go to Arabic channels (4 Dec: "France 24 Arabic" and "RT Arabic" went to the French and Russian ones).
        if (e.arabicTitles == true && mine != null && mine != "AR") return false
        if (mine == null || theirs == null || mine == theirs) return true
        // An Arabic country read only from the id's ending is the guide file's, not the channel's (4 Dec: epgshare01's
        // Arabic file ends every id in ".ae", Indian channels and TRT World too). Only for what the Gulf really carries
        // with the same programmes: Indian and Pakistani channels, and those the same everywhere. Other countries stay
        // apart (Turkish NTV, Canadian CBC, French beIN are other channels), and so do other endings ("NickJr.ro").
        // Never with Arabic titles ("ar: France 24" is not the French France 24), never a name too short to tell ("one").
        if (e.regionFromId && theirs == "AR" && e.arabicTitles != true &&
            (o.region == "IN" || o.region == "PK" || EVERYWHERE.containsMatchIn(o.key)) && compact(o.key).length >= 4) return true
        // Same everywhere: only a clear language difference stops it (Arabic beIN is not English beIN).
        if (EVERYWHERE.containsMatchIn(o.key)) return !(isLanguage(o.region) && isLanguage(e.region))
        return false
    }

    private fun isLanguage(r: String?) = r == "AR" || r == "EN" || r == "FR" || r == "TR" || r == "DE" || r == "ES"
}
