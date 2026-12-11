package com.osama.xtreamtv

/**
 * One place for "the same live channel" (Foundations fd13, was l3).
 *
 * Providers list one channel many times: "AR: MBC 1 HD", "MBC 1 FHD", "MBC 1 ᴴᴰ backup",
 * "[AR] MBC1 HEVC". Here:
 * - [read]: what one copy's name says: the channel's key, the name to show, its quality, HEVC,
 *   50 frames, "backup", "raw", a timeshift ("+1", a different channel) and its country or language.
 * - [group]: one channel per key, its copies ordered best first for this TV ([order]).
 * - [guideId]: the guide id the channel's programmes are kept under ([GuideStore]): the provider's
 *   `epg_channel_id` when a copy has one.
 *
 * The key: the name without quality words, country or language tags, decorations and numbering,
 * folded with [TextRules.fold], numbers written alone ("MBC1" and "MBC 01" are "mbc 1"). Regional
 * channels stay apart because their own words stay: "MBC 1" and "MBC Masr", "beIN Sports 1" and
 * "beIN Sports 2". A timeshift stays in the key: "Film4 +1" is "film 4 +1".
 *
 * Copies with one key but two different countries ("UK: Discovery" and "DE: Discovery") are two
 * channels; a copy that names no country joins the country most of its copies name.
 *
 * No Android classes: the unit tests run it on any computer (`GoldenChannelsTest`).
 */
object Channels {
    /**
     * The channel number on a logo tile (none: no tag), on Live TV and the player's list. A long number
     * ("9137", 4 Dec on the TV) covered the letters: it is smaller, and the letters sit above it.
     */
    fun numberTag(v: android.widget.TextView, num: String?) {
        v.text = num.orEmpty()
        v.visibility = if (num.isNullOrBlank()) android.view.View.GONE else android.view.View.VISIBLE
        val long = (num?.trim()?.length ?: 0) >= 3
        v.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, if (long) 11f else 13f)
        (v.parent as? android.view.ViewGroup)?.findViewById<android.widget.TextView>(R.id.live_letter)
            ?.setPadding(0, 0, 0, if (long) (13 * v.resources.displayMetrics.density).toInt() else 0)
    }

    /**
     * The letters on a channel without a logo: the first letters of its first two words, a number kept
     * whole ("Channel 10" -> "C10", not "C1" like Channel 1: 4 Dec), at most three characters.
     */
    fun letters(name: String): String {
        val w = name.split(' ').filter { it.isNotBlank() }
        val out = when {
            w.size >= 2 && w[1].all { it.isDigit() } -> "${w[0].first()}${w[1]}"
            w.size >= 2 -> "${w[0].first()}${w[1].first()}"
            else -> name.trim().take(2)
        }
        return out.take(3).uppercase()
    }


    /** What one copy's name says. [height]: 2160, 1080, 720, 480, 360, 0 when the name says nothing. */
    data class Facts(
        val key: String,
        val name: String,
        val height: Int = 0,
        val hevc: Boolean = false,
        val fps50: Boolean = false,
        val backup: Boolean = false,
        val raw: Boolean = false,
        /** Hours behind the live channel ("+1" is 1); 0 for the live channel itself. Part of [key] and [name]. */
        val timeshift: Int = 0,
        /** The country or language the name is tagged with ("AR", "UK", "TR"), or null. Not part of [key]. */
        val region: String? = null,
    ) {
        /** "4K", "Full HD", "HD", "SD" ([Versions.liveQualityLabel]); null when the name says nothing. */
        val quality: String? get() = Versions.liveQualityLabel(height)
    }

    /** One copy as a playlist lists it. [epgId] is the provider's `epg_channel_id` (may be blank). */
    class Source(val id: String, val name: String, val epgId: String? = null, val playlist: String? = null) {
        val facts: Facts by lazy { read(name) }
    }

    /** One channel: its copies best first, the name to show and where its guide is kept. */
    class Channel(val key: String, val name: String, val region: String?, val copies: List<Source>, val guideId: String) {
        val best: Source get() = copies.first()
        val timeshift: Int get() = best.facts.timeshift
    }

    /**
     * What this TV can play: false for a copy it cannot show. The app passes
     * `{ h, _ -> Versions.playable(h) }` (a 4K copy needs a 4K HEVC decoder).
     */
    fun interface CanPlay { fun play(height: Int, hevc: Boolean): Boolean }

    // ---- One copy -------------------------------------------------------------------------------

    fun read(name: String): Facts {
        cache[name]?.let { return it }
        val f = readNow(name)
        if (cache.size > 20_000) cache.clear()
        cache[name] = f
        return f
    }

    /** The key alone: two names with one key (and no two different countries) are one channel. */
    fun key(name: String): String = read(name).key

    /** True when two names are one channel: one key, and not two different countries. */
    fun same(a: String, b: String): Boolean {
        val fa = read(a); val fb = read(b)
        return fa.key == fb.key && (fa.region == null || fb.region == null || fa.region == fb.region)
    }

    private val cache = java.util.concurrent.ConcurrentHashMap<String, Facts>()

    // Small raised letters some providers write ("MBC 1 ᴴᴰ", "ᶠᴴᴰ", "ᵁᴴᴰ", "⁴ᴷ", "⁺¹").
    private const val RAISED = "ᴬᴮᴰᴱᴳᴴᴵᴶᴷᴸᴹᴺᴼᴾᴿᵀᵁᵂᵃᵇᶜᵈᵉᶠᵍʰⁱʲᵏˡᵐⁿᵒᵖʳˢᵗᵘᵛʷˣʸᶻ⁰¹²³⁴⁵⁶⁷⁸⁹⁺"
    private const val PLAIN = "ABDEGHIJKLMNOPRTUWabcdefghijklmnoprstuvwxyz0123456789+"
    private val RAISED_RUN = Regex("[$RAISED]+")

    private const val B = "(?<![\\p{L}\\p{N}])"    // starts a word
    private const val E = "(?![\\p{L}\\p{N}])"     // ends a word

    private val QUALITY = listOf(
        2160 to Regex("(?i)$B(8k|4k|uhd|2160[pi]?|ultra\\s?hd)$E"),
        1080 to Regex("(?i)$B(fhd|full\\s?hd|1080[pi]?)$E"),
        720 to Regex("(?i)$B(hd|720[pi]?)$E"),
        480 to Regex("(?i)$B(sd|480[pi]?|576[pi]?)$E"),
        360 to Regex("(?i)$B(lq|low)$E"),
    )
    private val HEVC = Regex("(?i)$B(hevc|h\\.?265|x265)$E")
    private val FPS = Regex("(?i)$B(50|60)\\s?fps$E")
    private val BACKUP = Regex("(?i)$B(back\\s?up|bkp|bk|alt|alternative|yedek)(\\s*\\d)?$E|(?<![\\u0600-\\u06FF])احتياطي(?![\\u0600-\\u06FF])|[\\[(]\\s*b\\d?\\s*[\\])]")
    private val RAW = Regex("(?i)${B}raw$E")
    // The provider's own server number: "[S2]", "(Server 2)", "S2" at the end. Server 1 is the main feed, 2 and up a backup.
    private val SERVER = Regex("(?i)[\\[(]\\s*(?:s|srv|server)\\s?(\\d)\\s*[\\])]|\\s(?:srv|server)\\s?(\\d)$E|\\sS(\\d)$")
    private val NOISE = Regex("(?i)$B(vip|hq|h\\.?264|x264|avc|ac3|eac3|dolby|multi[\\s-]?audio|multi|vega)$E")   // "Vega": a provider's server label ("beIN Sport 2 Vega" is a copy; owner, 27 Nov)
    // "+1", "+2", "+1h", "(+1)": a space or a bracket before the plus ("Canal+1" is a name, not a timeshift).
    private val TIMESHIFT = Regex("(?i)(?:^|(?<=[\\s(\\[|]))\\+\\s?(\\d{1,2})\\s*(?:h|hr|hrs|hour|hours)?(?=$|[\\s)\\]|])")
    private val PLUS = Regex("\\+")
    // Quality marks glued to a number ("SPORTS2FHD", "1Xtra HD720"; 27 Nov).
    private val GLUED_BEFORE = Regex("""(?i)(?<=\d)(?=(?:fhd|uhd|hd|sd)(?!\p{L}))""")
    // Also before a channel number ("beIN Sport SD1", 4 Dec on the TV: SD and HD copies were two channels).
    private val GLUED_AFTER = Regex("""(?i)(?<!\p{L})(?:fhd|uhd|hd|sd)(?=\d{1,4}(?!\d))""")
    // Tags that mostly mean another commentary language of the same channel name (beIN's French and English feeds).
    private val LANGUAGE_FEEDS = setOf("FR", "EN", "TR", "DE", "ES", "IT", "PT", "NL", "RU")
    // "beIN Sport 1 Q": a lone Q after the number is a copy mark ("Canal Q" stays).
    private val TRAILING_Q = Regex("""(?<=\d)\s+[Qq]\s*$""")

    // The countries and languages providers tag a name with, and the one code each stands for.
    private val REGIONS: Map<String, String> = buildMap {
        fun tag(code: String, vararg words: String) { put(code, code); for (w in words) put(w, code) }
        tag("AR", "ARA", "ARAB", "ARABIC", "عربي", "العربية")
        tag("UK", "GB", "ENGLAND")
        tag("US", "USA")
        tag("CA", "CAN", "CANADA")
        tag("TR", "TUR", "TURK", "TURKISH", "TURKEY", "تركي")
        tag("FR", "FRA", "FRENCH", "FRANCE")
        tag("DE", "GER", "GERMAN", "GERMANY")
        tag("IT", "ITA", "ITALY", "ITALIAN")
        tag("ES", "ESP", "SPAIN", "SPANISH")
        tag("NL", "DUTCH")
        tag("PT", "POR", "PORTUGAL")
        tag("BR", "BRA", "BRAZIL")
        tag("EN", "ENG", "ENGLISH")
        tag("IN", "IND", "INDIA", "HINDI")
        tag("PK", "PAK", "PAKISTAN")
        tag("IR", "IRAN", "PERSIAN", "FARSI")
        tag("KU", "KURD", "KURDISH")
        tag("RU", "RUS", "RUSSIA")
        tag("PL", "POL", "POLAND")
        tag("GR", "GREECE", "GREEK")
        tag("AL", "ALB", "ALBANIA")
        tag("SE", "SWE", "SWEDEN")
        tag("NO", "NOR", "NORWAY")
        tag("DK", "DEN", "DENMARK")
        tag("BE", "BEL", "BELGIUM")
        tag("AU", "AUS", "AUSTRALIA")
        tag("KSA", "SA", "SAUDI")
        tag("UAE", "AE", "EMIRATES")
        tag("EG", "EGY", "EGYPT")
        tag("MA", "MAR", "MOROCCO")
        tag("DZ", "ALG", "ALGERIA")
        tag("TN", "TUN", "TUNISIA")
        tag("LB", "LEB", "LEBANON")
        tag("IQ", "IRQ", "IRAQ")
        tag("KW", "KUW", "KUWAIT")
        tag("QA", "QAT", "QATAR")
        tag("JO", "JOR", "JORDAN")
        tag("SY", "SYR", "SYRIA")
        tag("OM", "OMAN")
        tag("BH", "BAH", "BAHRAIN")
        tag("EXYU", "EX-YU", "YU")
        // Seen in the owner's playlist (4 Dec): "Ps| Nablus Live", "Ye| ...", "Ly| ...", "Ro: CNBC", "Hu: ...", "Mx: ...".
        tag("PS", "PAL", "PALESTINE")
        tag("YE", "YEM", "YEMEN")
        tag("LY", "LBY", "LIBYA")
        put("ARB", "AR")
        tag("RO", "ROU", "ROMANIA")
        tag("HU", "HUN", "HUNGARY")
        tag("IL", "ISR", "ISRAEL")
        tag("MX", "MEX", "MEXICO")
        tag("CZ", "CZE", "CZECH")
        tag("CO", "COL", "COLOMBIA")
        tag("UA", "UKR", "UKRAINE")
        tag("BA", "BIH", "BOSNIA")
        tag("MK", "MKD", "MACEDONIA")
        tag("AM", "ARM", "ARMENIA")
        tag("AZ", "AZE", "AZERBAIJAN")
        tag("BG", "BUL", "BU", "BULGARIA")
        tag("AF", "AFRICA")
        tag("AG", "ARG", "ARGENTINA")
    }
    // A code written in the middle or at the end with no sign around it: only these, only in capitals
    // ("AL JAZEERA", "NO SIGNAL" and "IN" are words of a name, not countries).
    private val BARE = setOf("AR", "UK", "US", "USA", "TR", "FR", "DE", "KSA", "UAE", "EG", "NL", "ES", "IT", "PT", "BR", "RU", "PL", "GR", "CA", "MA", "DZ", "TN", "LB", "IQ", "KW", "QA", "JO", "SY", "EXYU")

    private val WORD = Regex("[\\p{L}\\p{N}-]+")
    // A label in front ending in a sign: "AR: ", "UK | ", "[TR] ", "(FR) ", "|AR| ", "beIN AR | ", "AR - ".
    private val FRONT_LABEL = Regex("^\\s*([\\[(|]?)\\s*([^\\[\\]()|:]{1,24}?)\\s*([\\])|:]|\\s[-–]\\s)\\s*")
    // At the end: "(AR)", "[UK]", " - TR", " | FR", or a bare code in capitals.
    private val END_LABEL = Regex("\\s*(?:[\\[(]\\s*([^\\[\\]()]{1,12}?)\\s*[\\])]|\\s[-–|:]\\s*([\\p{L}-]{2,12}))\\s*$")
    // Numbering in front: "101 - MBC 1", "001 | beIN", "[101] MBC", "101. MBC", "12) MBC".
    private val NUMBERING = Regex("^\\s*(?:\\[\\d{1,4}]|\\d{1,4}\\s*(?:[.|:)]|\\s[-–])(?!\\d))\\s*")
    private val FLAG = Regex("[\\x{1F1E6}-\\x{1F1FF}]{2}")
    private val SYMBOLS = Regex("[\\p{So}\\p{Sk}\\p{Cs}\\p{Co}«»“”\"*~^#_=]+")
    private val EMPTY_BRACKETS = Regex("[\\[(][\\s\\-–|:.,/]*[\\])]")
    private val SPACES = Regex("\\s+")
    private val EDGE = Regex("^[\\s\\-–|:.,/]+|[\\s\\-–|:.,/]+$")
    private val LETTER_DIGIT = Regex("(?<=\\p{L})(?=\\p{N})|(?<=\\p{N})(?=\\p{L})")
    private val LEADING_ZEROS = Regex("(?<![\\p{N}])0+(?=\\d)")

    // A provider's own mark in front, not a country: one or two short words ("L", "Local", "Christ", "Kids", "VIP", "Ptt").
    private val SHORT_MARK = Regex("""[\p{L}][\p{L}\p{N}&'.-]{0,9}(?: [\p{L}][\p{L}\p{N}&'.-]{0,9})?""")
    private val HAS_LETTER = Regex("""\p{L}""")
    private val MARKS = Regex("""\p{M}""")
    // A smiley a provider puts at the end ("Arg: TELEMAX :)", 4 Dec).
    private val SMILEY = Regex("""\s*[:;]-?[)(D]\s*$""")

    private fun regionOf(word: String): String? = REGIONS[word.uppercase()] ?: REGIONS[word]

    private fun readNow(original: String): Facts {
        var s = RAISED_RUN.replace(original) { m -> " " + m.value.map { PLAIN[RAISED.indexOf(it)] }.joinToString("") + " " }
        var region: String? = null

        // A flag picture ("🇦🇪"): its two letters are the country.
        FLAG.find(s)?.let { m ->
            val code = String(charArrayOf('A' + (m.value.codePointAt(0) - 0x1F1E6), 'A' + (m.value.codePointAt(2) - 0x1F1E6)))
            region = REGIONS[code] ?: REGIONS[if (code == "GB") "UK" else code] ?: code
            s = s.replace(FLAG, " ")
        }
        s = SYMBOLS.replace(s, " ")

        // Glued quality marks apart first, so they are read as quality.
        s = GLUED_BEFORE.replace(s, " ")
        s = GLUED_AFTER.replace(s) { m -> m.value + " " }
        var height = 0
        for ((h, re) in QUALITY) if (re.containsMatchIn(s)) { height = maxOf(height, h); s = re.replace(s, " ") }
        val hevc = HEVC.containsMatchIn(s).also { if (it) s = HEVC.replace(s, " ") }
        val fps = FPS.containsMatchIn(s).also { if (it) s = FPS.replace(s, " ") }
        var backup = BACKUP.containsMatchIn(s).also { if (it) s = BACKUP.replace(s, " ") }
        SERVER.find(s.trimEnd())?.let { m ->
            if (m.groupValues.drop(1).first { it.isNotEmpty() }.toInt() >= 2) backup = true
            s = s.trimEnd().removeRange(m.range)
        }
        val raw = RAW.containsMatchIn(s).also { if (it) s = RAW.replace(s, " ") }
        s = NOISE.replace(s, " ")
        var timeshift = 0
        TIMESHIFT.find(s)?.let { m -> timeshift = m.groupValues[1].toInt(); s = s.removeRange(m.range) }
        s = EMPTY_BRACKETS.replace(s, " ")
        s = SMILEY.replace(s, "")

        // Labels in front (at most three: "001 | AR | beIN AR: ..."), numbering, labels at the end.
        repeat(3) {
            s = NUMBERING.replace(s, "")
            val m = FRONT_LABEL.find(s) ?: return@repeat
            // A stray accent inside a code ("Eُg|", 4 Dec) is not part of it.
            val label = m.groupValues[2].replace(MARKS, "")
            val rest = s.substring(m.range.last + 1)
            // The label is a country ("AR"), or a few words with a country in capitals ("beIN AR").
            val words = WORD.findAll(label).map { it.value }.toList()
            val code = regionOf(label.trim()) ?: words.takeIf { it.size in 2..3 }?.firstNotNullOfOrNull { w -> if (w == w.uppercase() && w in BARE) REGIONS[w] else null }
            if (rest.isBlank()) return@repeat
            // A provider's own mark ("L: Roya", "Local: ...", "Christ: ...", "Kids | VIP: ...", owner 4 Dec: no guide
            // because "l roya" never met "roya"): one or two short words before ":" or "|" go too, saying no country.
            if (code == null) {
                if (SHORT_MARK.matches(label.trim()) && (HAS_LETTER.containsMatchIn(rest) || label.trim().length <= 3) && m.groupValues[3].trim().let { it == ":" || it == "|" }) s = rest
                return@repeat
            }
            if (region == null) region = code
            s = rest
        }
        repeat(2) {
            val m = END_LABEL.find(s) ?: return@repeat
            val label = (m.groupValues[1].ifEmpty { m.groupValues[2] }).trim()
            val code = regionOf(label) ?: return@repeat
            if (s.substring(0, m.range.first).isBlank()) return@repeat
            if (region == null) region = code
            s = s.substring(0, m.range.first)
        }
        // A country in capitals standing alone in the middle or at the end ("beIN Sports AR 1", "Sky News UK").
        val words = WORD.findAll(s).toList()
        if (words.size >= 2) {
            // Only when a word with letters is left ("5 USA" stays as it is).
            val gone = words.drop(1).filter { it.value in BARE }
            val left = words.filter { it !in gone }
            for (w in (if (left.any { l -> l.value.any(Char::isLetter) }) gone else emptyList()).asReversed()) {
                run {
                    if (region == null) region = REGIONS[w.value]
                    s = s.removeRange(w.range)
                }
            }
        }
        s = EMPTY_BRACKETS.replace(s, " ")
        s = TRAILING_Q.replace(s, "")
        val shown = EDGE.replace(SPACES.replace(s, " "), "").ifBlank { EDGE.replace(SPACES.replace(SYMBOLS.replace(original, " "), " "), "") }

        val folded = TextRules.fold(PLUS.replace(shown, " plus "))
        val spaced = LEADING_ZEROS.replace(SPACES.replace(LETTER_DIGIT.replace(folded, " "), " ").trim(), "")
        val key = if (timeshift > 0) "$spaced +$timeshift" else spaced
        return Facts(key, if (timeshift > 0) "$shown +$timeshift" else shown, height, hevc, fps, backup, raw, timeshift, region)
    }

    // ---- One channel from many copies -----------------------------------------------------------

    /**
     * One channel per key, in the order the list first has each, its copies best first ([order]).
     * Works across playlists too: give it the copies of every playlist (each [Source.playlist] set).
     */
    fun group(list: List<Source>, canPlay: CanPlay): List<Channel> {
        val byKey = LinkedHashMap<String, MutableList<Source>>()
        for (s in list) byKey.getOrPut(s.facts.key) { ArrayList() }.add(s)
        // Where each channel goes in the list: its first copy's place.
        val out = ArrayList<Pair<Int, Channel>>()
        val firstAt = HashMap<Source, Int>(list.size * 2)
        list.forEachIndexed { i, s -> firstAt.putIfAbsent(s, i) }
        for ((key, copies) in byKey) {
            val parts = splitByRegion(copies)
            for (part in parts) {
                val ordered = order(part, canPlay)
                val region = part.firstNotNullOfOrNull { it.facts.region }
                // One name for two channels (Arabic and French beIN Sport 1): the country or language says which.
                var name = shownName(ordered)
                if (parts.size > 1 && region != null) regionWord(region).let { w -> if (!Regex("(?i)\\b${Regex.escape(w)}\\b").containsMatchIn(name)) name = "$name $w" }
                out.add(part.minOf { firstAt.getValue(it) } to Channel(key, name, region, ordered, guideId(ordered, key, region)))
            }
        }
        return out.sortedBy { it.first }.map { it.second }
    }

    /** Copies of one key: one part per country named; copies naming none join the most named. */
    private fun splitByRegion(copies: List<Source>): List<List<Source>> {
        val named = copies.mapNotNull { it.facts.region }
        if (named.isEmpty()) return listOf(copies)
        val unnamed = copies.size - named.size
        // Untagged copies that outnumber copies tagged with a language feed are their own channel (27 Nov: nine
        // "beIN Sport 1" were joined to two "beIN Sport 1 FR", the French commentary). A country tag ("AR: MBC 3",
        // "UK | ITV 1", "KSA: SSC 1") is the same channel: untagged copies join it, as before.
        val apart = unnamed > named.size && named.all { it in LANGUAGE_FEEDS }
        if (named.distinct().size < 2 && !apart) return listOf(copies)
        val counts = named.groupingBy { it }.eachCount()
        val top = named.distinct().maxByOrNull { counts.getValue(it) }!!
        val parts = LinkedHashMap<String, MutableList<Source>>()
        for (c in copies) parts.getOrPut(c.facts.region ?: if (apart) "" else top) { ArrayList() }.add(c)
        return parts.values.toList()
    }

    /**
     * Copies best first for this TV: ones it can play, then main feeds before "backup", then the
     * tallest picture (a copy whose name says nothing counts between HD and SD), then 50 frames a
     * second. Otherwise the list's own order.
     */
    fun order(copies: List<Source>, canPlay: CanPlay): List<Source> = copies.sortedWith(
        compareBy<Source>(
            { if (canPlay.play(it.facts.height, it.facts.hevc)) 0 else 1 },
            { if (it.facts.backup) 1 else 0 },
            { -rank(it.facts.height) },
            { if (it.facts.fps50) 0 else 1 },
        ),
    )

    private fun rank(h: Int) = if (h == 0) 600 else h

    /** The name to show: the best copy's, unless it is all in capitals and another copy's is not. */
    private fun shownName(ordered: List<Source>): String {
        val names = ordered.map { it.facts.name }
        return clean(names.firstOrNull { n -> n != n.uppercase() } ?: names.first())
    }

    /** Short words kept in capitals when a name shouts (the rest becomes "Sports", "Max", "Xtra"). */
    private val ACRONYMS = setOf("MBC", "KSA", "UAE", "OSN", "CNN", "BBC", "HBO", "TRT", "CBC", "DMC", "LBC", "MTV", "NBA", "AFC", "NFL",
        "UFC", "WWE", "ESPN", "SSC", "TNT", "AMC", "TLC", "CBS", "NBC", "ABC", "RTL", "ART", "ADTV", "ATV", "NTV", "BTV", "DMAX",
        "SKY", "BFM", "MBN", "CTV", "PTV", "DAZN", "VH1", "ZDF", "ARD", "RAI", "TVE", "ITV", "USA", "TOD", "OTV", "NRJ", "MCM")
    private val SPLIT_LETTER_DIGIT = Regex("""(?<=\p{L})(?=\d)|(?<=\d)(?=\p{L}{2,})""")
    private val XTRA_AFTER_NUMBER = Regex("""(?i)\b(\d{1,2})\s+(xtra)\b""")
    private val BEIN = Regex("""(?i)\bbein(?=\s|$)""")
    private val CAPS_WORD = Regex("""\b[A-Z]{3,}\b""")

    /**
     * A channel's name written cleanly (owner, 27 Nov: "BeIN SPORT Max5" looked odd): "beIN" as beIN writes it,
     * numbers apart from words ("Max5" -> "Max 5", "1Xtra" -> "Xtra 1"), shouting words in normal case
     * ("SPORTS" -> "Sports") except short known names (MBC, KSA, NBA...). "2M" and "4K" stay as they are.
     */
    fun clean(name: String): String {
        var s = SPLIT_LETTER_DIGIT.replace(name, " ")
        s = XTRA_AFTER_NUMBER.replace(s) { m -> m.groupValues[2] + " " + m.groupValues[1] }
        s = CAPS_WORD.replace(s) { m -> if (m.value in ACRONYMS) m.value else m.value[0] + m.value.substring(1).lowercase() }
        s = BEIN.replace(s, "beIN")
        return SPACES.replace(s, " ").trim()
    }

    /** A word for a channel's country or language, shown when two channels have one name ("beIN Sport 1 French"). */
    private fun regionWord(code: String): String = when (code) {
        "AR" -> "Arabic"; "EN" -> "English"; "FR" -> "French"; "TR" -> "Turkish"; "DE" -> "German"; "ES" -> "Spanish"
        "IT" -> "Italian"; "PT" -> "Portuguese"; "NL" -> "Dutch"; "RU" -> "Russian"; "IN" -> "India"; "PK" -> "Pakistan"
        "US" -> "USA"; "CA" -> "Canada"; "AU" -> "Australia"; "KSA" -> "Saudi"; "EG" -> "Egypt"
        // Owner, 4 Dec: "Travel Channel AF" read as a leftover mark; a country is written as a word.
        "UK" -> "UK"; "BR" -> "Brazil"; "EN" -> "English"; "IR" -> "Iran"; "KU" -> "Kurdish"; "PL" -> "Poland"
        "GR" -> "Greece"; "AL" -> "Albania"; "SE" -> "Sweden"; "NO" -> "Norway"; "DK" -> "Denmark"; "BE" -> "Belgium"
        "UAE" -> "UAE"; "MA" -> "Morocco"; "DZ" -> "Algeria"; "TN" -> "Tunisia"; "LB" -> "Lebanon"; "IQ" -> "Iraq"
        "KW" -> "Kuwait"; "QA" -> "Qatar"; "JO" -> "Jordan"; "SY" -> "Syria"; "OM" -> "Oman"; "BH" -> "Bahrain"
        "EXYU" -> "Ex-Yu"; "PS" -> "Palestine"; "YE" -> "Yemen"; "LY" -> "Libya"; "RO" -> "Romania"; "HU" -> "Hungary"
        "IL" -> "Israel"; "MX" -> "Mexico"; "CZ" -> "Czech"; "CO" -> "Colombia"; "UA" -> "Ukraine"; "BA" -> "Bosnia"
        "MK" -> "Macedonia"; "AM" -> "Armenia"; "AZ" -> "Azerbaijan"; "BG" -> "Bulgaria"; "AF" -> "Africa"; "AG" -> "Argentina"
        else -> code
    }

    /**
     * Where the channel's programmes are kept ([GuideStore]): the provider's `epg_channel_id` (lower
     * case) that most copies have, the best copy's when they tie; with none, "name:" and the key
     * (and "@" and the country when one is named), so every playlist's copies still share one listing.
     */
    fun guideId(ordered: List<Source>, key: String = ordered.first().facts.key, region: String? = ordered.firstNotNullOfOrNull { it.facts.region }): String {
        val ids = ordered.mapNotNull { epg(it.epgId) }
        if (ids.isNotEmpty()) {
            val counts = ids.groupingBy { it }.eachCount()
            val most = counts.values.max()
            return ids.first { counts.getValue(it) == most }
        }
        return "name:$key" + (region?.let { "@$it" } ?: "")
    }

    /** One playlist copy as the channel rule reads it (LIVE-DATA.md row 1). */
    fun source(item: StreamItem, playlist: String? = null) = Source(item.id, item.name, item.epgId, playlist)

    /** A provider's guide id as it is compared: trimmed, lower case; null when blank, "0" or "null". */
    fun epg(id: String?): String? = id?.trim()?.lowercase()?.takeIf { it.isNotEmpty() && it != "0" && it != "null" && it != "none" }
}
