package com.osama.xtreamtv

import android.content.Context
import java.util.Locale

/**
 * One card per title (package 2, item 2, approved 2026-11-12).
 *
 * The provider lists every quality and every dub as a title of its own ("Beast 2022 4k", "Beast HD",
 * "Beast مدبلج"), each with one picture quality inside (measured on the owner's playlists). Here:
 * - [clean]: the name shown on cards, pages and the player, without quality and language words;
 * - [copy]: what a copy's name says about it (quality, language);
 * - [group]: copies the notebook knows are the same work become one card, its best copy in front;
 * - [best]: the copy that plays when a title is opened fresh: its original language first, then the
 *   highest quality this TV can play. (Resume plays the copy that was being watched.)
 * Nothing is grouped by name alone: two different films with the same name never merge.
 */
object Versions {

    enum class Lang { ORIGINAL, DUBBED, SUBTITLED, MULTI }

    /** What a copy's name says about it. [height]: 2160, 1080, 720, 480, 1 for CAM, 0 when nothing is said. */
    class Copy(
        val item: StreamItem,
        val height: Int,
        val lang: Lang,
        /**
         * The other language the provider's category names (fd32): for a dubbed copy the dub's
         * language when it is not Arabic ("Italian"); for a copy with several languages, the one
         * beside the film's own ("MULTI FR": French).
         */
        val dubIn: String? = null,
    )

    private val QUALITY = listOf(
        2160 to Rx("(?i)(?<![a-z0-9])(4k|uhd|2160p?)(?![a-z0-9])"),
        1080 to Rx("(?i)(?<![a-z0-9])(fhd|full\\s*hd|1080p?)(?![a-z0-9])"),
        720 to Rx("(?i)(?<![a-z0-9])(hd|720p?)(?![a-z0-9])"),
        480 to Rx("(?i)(?<![a-z0-9])(sd|480p?)(?![a-z0-9])"),
        1 to Rx("(?i)(?<![a-z0-9])(c[ .]?a[ .]?m|hdcam|hdts|telesync)(?![a-z0-9])"),
    )
    // The Arabic words only as whole words: "المترجم" is a film's own name (golden set, 2026-11-18).
    private val DUB = Rx("(?iu)((?<![\\u0600-\\u06FF])(نسخ[ةه]\\s+)?مدبلج[ةه]?(\\s+(عربي|بالعربي))?(?![\\u0600-\\u06FF])|(arabic\\s+)?dubbed|(?<![a-z])(arabic\\s+)?dub(?![a-z])|(t[üu]rk[çc]e\\s+)?dublaj)")
    private val SUB = Rx("(?iu)((?<![\\u0600-\\u06FF])(نسخ[ةه]\\s+)?مترجم[ةه]?(\\s+(عربي|بالعربي))?(?![\\u0600-\\u06FF])|(arabic\\s+)?subbed|(?<![a-z])(arabic\\s+)?sub(?![a-z])|((?<![a-z])tr\\s+)?altyaz[ıi]l[ıi]|(?<![a-z])vostfr(?![a-z]))")
    private val MULTI = Rx("(?i)(?<![a-z])multi(?![a-z])")
    private val SCENE_TAIL = Rx("(?i)^(.*?\\S)\\s+[\\[(]?((?:19|20)\\d{2})[\\])]?\\s+(?:multi|vf[fqi]?|vo|vostfr|vost|truefrench|french|fansub|doc|[0-9]{3,4}p|4k|uhd|web|web[- ]?dl|webrip|blu-?ray|bdrip|brrip|hdrip|dvdrip|hdtv|hdcam|hdts|cam|hdlight|4klight|remux|x26[45]|h\\.?26[45]|hevc|av1|proper|repack|custom|final|integrale|extended|remastered|unrated)(?![a-z0-9]).*$")
    /** "نسخة مؤقتة" (a temporary copy), "نسخة كاملة", "نسخة أصلية", "نسخة سينما": what the copy is, not the name. */
    private val COPY_AR = Rx("(?<![\\u0600-\\u06FF])نسخ[ةه]\\s+(مؤقت[ةه]|كامل[ةه]|[أا]صلي[ةه]|سينما(ئي[ةه])?|واضح[ةه]|جيد[ةه])(?![\\u0600-\\u06FF])")
    private val THIS_YEAR = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)
    /** Words only a release line has (never a film's own name after its year). */
    private val LINE_WORD = Rx("(?i)(?<![a-z0-9])(multi|vf[fqi]?|vostfr|vost|truefrench|fansub)(?![a-z0-9])")
    private val RELEASE_WORD = Rx("(?i)(?<![a-z0-9])(multi|vf[fqi]?|vo|vostfr|vost|truefrench|french|fansub|doc|[0-9]{3,4}p|4k|uhd|web|web[- ]?dl|webrip|blu-?ray|bdrip|brrip|hdrip|dvdrip|hdtv|hdcam|hdts|cam|hdlight|4klight|remux|x26[45]|h\\.?26[45]|hevc|av1|proper|repack|custom|final|integrale|extended|remastered|unrated)(?![a-z0-9])")
    private val AMP_WORD = Rx("\\s{2,}amp\\s+")
    /** "بالمصرى": dubbed in Egyptian Arabic. */
    private val DUB_EG = Rx("(?<![\\u0600-\\u06FF])بالمصر[يى](?![\\u0600-\\u06FF])")
    private val TAIL_CODE = Rx("\\s+(EG|AR|ARA|EN|ENG|TR|FR)\\s*$")
    private val BARE_YEAR_END = Regex("^(.+\\S)\\s+((?:19|20)\\d{2})$")
    private val ONE_END = Regex("^(.+\\S)\\s+1$")
    private val CATEGORY_YEAR = Regex("(?<![0-9])((?:19|20)\\d{2})(?![0-9])")

    /**
     * Other ways a cleaned name may be read when it finds nothing as it is (TV, 2026-11-20), each
     * a name and, when the reading gives one, its year:
     * - a year left at its end is the film's year ("Enemy 2013"; the clean name keeps it, since
     *   "Blade Runner 2049" is a name);
     * - a "1" at its end is the provider's way of saying the first film ("Escape Plan 1");
     * - the forms of [alternates].
     */
    fun otherReadings(clean: String): List<Pair<String, Int?>> {
        val out = ArrayList<Pair<String, Int?>>()
        fun add(n: String) {
            val bare = BARE_YEAR_END.find(n)
            if (bare != null && bare.groupValues[1].count { it.isLetter() } >= 2) out.add(bare.groupValues[1] to bare.groupValues[2].toInt())
            ONE_END.find(n)?.let { m -> if (m.groupValues[1].count { it.isLetter() } >= 3) out.add(m.groupValues[1] to null) }
        }
        add(clean)
        for (a in alternates(clean)) { out.add(a to null); add(a) }
        return out.distinct().filter { it.first != clean || it.second != null }
    }

    /**
     * The years a category's name states ("FILMS 2024-2023", "Ramadan 2025"), or null when it states
     * none or too wide a span to help ("FILMS 1900-2022").
     */
    fun categoryYears(name: String?): IntRange? {
        val ys = CATEGORY_YEAR.findAll(name ?: return null).map { it.groupValues[1].toInt() }.toList()
        if (ys.isEmpty()) return null
        val r = ys.min()..ys.max()
        return if (r.last - r.first <= 3) r else null
    }

    /** "TYPE:categoryId" -> the years its name states ([categoryYears]); filled as categories load. */
    @Volatile var categoryYearOf: Map<String, IntRange> = emptyMap()
        private set

    private val LANG_FRONT = Regex("(?i)^(fr|sp|it|de|nl|en|ar|tr|es|pt|vo|vf|voge|voal|vost|vff|vfq)\\s+(?=\\S{2,})")
    private val ARTICLE_END = Regex("(?i)^(.+\\S)\\s+(the|a|an|le|la|les|el|los|las|der|die|das)$")

    /**
     * Other forms a cleaned name may be asked under, when the name itself finds nothing (TV,
     * 2026-11-20): without a language word in front ("Fr Once Upon A Time In Hollywood", "Sp Cruella"),
     * and with an article put last moved back to the front ("Dude In Me The"). Never part of the clean
     * name itself: "It Follows" and "De Palma" are names.
     */
    fun alternates(clean: String): List<String> {
        val out = ArrayList<String>()
        fun article(n: String) = ARTICLE_END.find(n)?.let { it.groupValues[2] + " " + it.groupValues[1] }
        article(clean)?.let { out.add(it) }
        LANG_FRONT.find(clean)?.let { m ->
            val rest = clean.substring(m.range.last + 1).trim()
            if (rest.count { it.isLetter() } >= 3) { out.add(rest); article(rest)?.let { out.add(it) } }
        }
        return out.distinct().filter { it != clean }
    }
    private val OTHER = Rx("(?i)(?<![a-z0-9])(hevc|h\\.?265|x265|h\\.?264|x264|3d|hdr10\\+?|hdr|dv|dolby\\s+vision|atmos|imax|blu-?ray|brrip|bdrip|web[- ]?dl|webrip|hdrip|dvdrip|hdtv|hdcam|hdts|hdlight|truefrench|fansub|vfq|vff|vfi|remux|10bit|60fps|v\\.?[0-9]{1,2})(?![a-z0-9])")

    // One list of the tags providers put around a name for its language or its source. In capitals
    // only, so a film's own first word is never taken for one ("It: Chapter Two", "Ali: ...").
    private const val CODES = "AR|ARA|EN|ENG|TR|FR|DE|GER|IT|ES|HI|KR|KO|JP|RU|NL|PT|BR|PL|SE|NF|AMZN|DSNP|HBO|ATVP|OSN|VIP"
    private val FRONT = listOf(
        Rx("^\\s*($CODES)\\s*[-|:]\\s*(?=\\S)"),
        Rx("^\\s*[\\[(]\\s*($CODES)\\s*[\\])]\\s*[-|:]?\\s*"),
        Rx("^\\s*\\|\\s*($CODES)\\s*\\|\\s*"),
        // "IFRI House of the Dragon" (seen 5 Dec): the bars around the code written as capital I's.
        Rx("^\\s*I($CODES)I\\s+(?=\\S)"),
        Rx("(?i)^\\s*(4k|uhd|fhd|hd|sd)\\s*\\|\\s*"),
        Rx("^\\s*(عربي|اجنبي|أجنبي|تركي|هندي|مترجم|مدبلج|كرتون)\\s*[-|:]\\s+"),
        // A number the provider puts in front: "007_Dr. No", "04.USA Vs Wales", "02 - Heat", "[05] Heat",
        // "05. 12 Angry Men". Never "9-1-1" or "2 Fast 2 Furious".
        Rx("^\\s*\\d{1,3}\\s*[_.]\\s*(?=\\p{L})"),
        Rx("^\\s*0\\d{1,2}\\s*-\\s+(?=\\S)"),
        Rx("^\\s*\\[\\d{1,3}\\]\\s*"),
        Rx("^\\s*0\\d\\.\\s+(?=\\d)"),
        // "فيلم ..." (film) and "مسلسل ..." (series) said in front of the name.
        Rx("^\\s*(فيلم|مسلسل)\\s+(?=\\S)"),
    )
    private val CODE_AT_END = Rx("\\s*[\\[(]\\s*($CODES)\\s*[\\])]\\s*$")
    private val CODE_IN_BARS = Rx("\\|\\s*($CODES)\\s*(?=\\||$)")
    private val ONLY_A_YEAR = Rx("^\\s*(19|20)\\d{2}\\s*$")
    private val DECORATION = Rx("[★☆⭐●♥✦•\\u1D2C-\\u1D6A\\u1D9B-\\u1DBF\\u2070-\\u207F]+")
    private val TALL_BARS = Rx("[┃▎│¦ǀ∣｜丨]")
    private val EDITION = Rx("(?i)[\\s\\-–:,]*[\\[(]?\\s*(?<![a-z])(extended(\\s+(edition|cut|version))?|director[’']?s\\s+cut|unrated|remastered|theatrical(\\s+cut)?|dual\\s+audio)\\s*[\\])]?\\s*$")
    private val YEAR_IN_BARS = Rx("\\|\\s*((?:19|20)\\d{2})\\s*(?=\\||$)")
    private val YEAR_IN_MIDDLE = Rx("[\\[(]\\s*((?:19|20)\\d{2})\\s*[\\])](?=\\s*\\S)")

    /**
     * What a category's name says about its titles' language: "TYPE:categoryId" -> dubbed or
     * subtitled. Some providers say it only there (owner's playlist, 2026-11-15: a Turkish series
     * as "تحت الارض" in "تركي يعرض الان" and as "فى الظل" in "تركي مدبلج يعرض الان": neither name
     * says dubbed, so both were taken as the dub). Filled whenever the categories are read.
     */
    @Volatile private var categoryLangs: Map<String, Lang> = emptyMap()

    /** The picture a category's own name promises, when it is Full HD or 4K ("FILMS 4K", "Netflix FHD"). */
    @Volatile private var categoryHeights: Map<String, Int> = emptyMap()
    private val SAYS_720 = Regex("(?i)(?<![a-z0-9])720p?(?![a-z0-9])")

    /** The language a category stands for, when it is one that dubs films ("Italian"; see [DUB_LANGUAGES]). */
    @Volatile private var categoryDubs: Map<String, String> = emptyMap()

    /**
     * Categories of these languages hold films dubbed in them when the film is from elsewhere
     * (owner, 20 Nov: The Lord of the Rings in "FILMS ITALIAN" is the Italian copy). English and
     * Arabic are not here: English categories often keep the original sound, and Arabic dubs are
     * read from their own words.
     */
    private val DUB_LANGUAGES = mapOf("French" to "French", "German" to "German", "Italian" to "Italian", "Spanish/Latin" to "Spanish", "Russian" to "Russian", "Turkish" to "Turkish", "Dutch" to "Dutch")

    /** The categories whose name says several sound languages in one file ("FILMS 2026 MULTI FR"). */
    @Volatile private var categoryMulti: Set<String> = emptySet()

    @Synchronized fun noteCategories(type: ContentType, categories: List<Category>) {
        val found = HashMap(categoryLangs.filterKeys { !it.startsWith(type.name + ":") })
        for (c in categories) {
            // The categories map reads the name (fd10): one rule for what a category says.
            val r = CategoryMap.read(c.name, type)
            val lang = when { r.dubbed -> Lang.DUBBED; r.subtitled -> Lang.SUBTITLED; else -> null }
            if (lang != null) found["${type.name}:${c.id}"] = lang
        }
        categoryLangs = found
        val heights = HashMap(categoryHeights.filterKeys { !it.startsWith(type.name + ":") })
        for (c in categories) when (CategoryMap.read(c.name, type).quality) { "4K" -> heights["${type.name}:${c.id}"] = 2160; "FHD" -> heights["${type.name}:${c.id}"] = 1080 }
        categoryHeights = heights
        val dubs = HashMap(categoryDubs.filterKeys { !it.startsWith(type.name + ":") })
        for (c in categories) CategoryMap.read(c.name, type).origin?.let { DUB_LANGUAGES[it] }?.let { dubs["${type.name}:${c.id}"] = it }
        categoryDubs = dubs
        categoryMulti = categoryMulti.filterNot { it.startsWith(type.name + ":") }.toSet() +
            categories.filter { CategoryMap.read(it.name, type).multi }.map { "${type.name}:${it.id}" }
        val years = HashMap(categoryYearOf.filterKeys { !it.startsWith(type.name + ":") })
        for (c in categories) categoryYears(c.name)?.let { years["${type.name}:${c.id}"] = it }
        categoryYearOf = years
    }

    /**
     * The works that have a copy marked dubbed (by its name or its category), by ref: an unmarked
     * copy of one of them is its original (see GlintArt). Found in the background from the whole
     * lists ([learnDubbed]) and kept between runs.
     */
    @Volatile var dubbedBeside: Set<String> = emptySet()
        private set

    /**
     * The copies marked dubbed themselves, "TYPE:id". A card that isn't from the lists (Continue
     * watching) has no category to read: it is looked up here by the copy's id.
     */
    @Volatile var dubbedCopies: Set<String> = emptySet()
        private set

    private const val DUBBED_STORE = "glint_dubbed_refs"

    /** Reads the saved set at once (so the first Home already knows), for [context]'s playlist. */
    fun loadDubbed(context: Context) {
        val pl = Prefs(context).activeId ?: return
        val store = Stores.open(context, DUBBED_STORE)
        dubbedBeside = store.getStringSet(pl, emptySet())!!.toSet()
        dubbedCopies = store.getStringSet("$pl:copies", emptySet())!!.toSet()
    }

    /** Off the screen's thread: every work of the playlist with a copy marked dubbed. */
    suspend fun learnDubbed(context: Context, api: XtreamApi) {
        val pl = Prefs(context).activeId ?: return
        val found = HashSet<String>()
        val copies = HashSet<String>()
        for (type in listOf(ContentType.MOVIE, ContentType.SERIES)) {
            if (categoriesRead.add(type)) runCatching { api.categories(type) }.onFailure { categoriesRead.remove(type) }
            val facts = TitleFilter.facts(context)
            for (i in runCatching { Session.all(api, type) }.getOrDefault(emptyList())) {
                if (copy(i).lang == Lang.DUBBED) { copies.add("${i.type.name}:${i.id}"); facts["${i.type.name}:${i.id}"]?.ref?.let { found.add(it) } }
            }
        }
        if (found != dubbedBeside || copies != dubbedCopies) {
            dubbedBeside = found
            dubbedCopies = copies
            Stores.open(context, DUBBED_STORE).edit().putStringSet(pl, found).putStringSet("$pl:copies", copies).apply()
        }
    }

    /**
     * True when [text] is in the title's name: the provider's name, or TMDB's (English) name of the
     * same title, so a title named in Arabic by the provider is found by its English name too
     * (owner, 2026-11-15). Call off the screen's thread the first time (the names are read once).
     */
    fun matcher(text: String): (StreamItem) -> Boolean {
        val english = runCatching { Ratings.tmdbNameLookup() }.getOrNull()
        // The text rules (fd12): accents, Turkish and Arabic letter forms, words in any order.
        val q = TextRules.query(text)
        return { item ->
            TextRules.score(q, item.name, if (item.type == ContentType.LIVE) null else english?.invoke(item.type, item.ratingId ?: item.id)) > TextRules.NONE
        }
    }

    /** True once the categories of [type] have been read in this run (see [of]). */
    private val categoriesRead = java.util.Collections.synchronizedSet(HashSet<ContentType>())

    private fun categoryLang(item: StreamItem): Lang? {
        val langs = categoryLangs
        if (langs.isEmpty()) return null
        return item.categoryIds.firstNotNullOfOrNull { langs["${item.type.name}:$it"] }
    }

    /** True when a copy's own name or its category says its language (not just "no word about it"). */
    private fun says(item: StreamItem): Boolean =
        DUB.containsMatchIn(item.name) || SUB.containsMatchIn(item.name) || MULTI.containsMatchIn(item.name) || categoryLang(item) != null

    fun copy(item: StreamItem): Copy {
        val n = item.name
        val named = QUALITY.firstOrNull { it.second.containsMatchIn(n) }?.first ?: 0
        // Its category promises Full HD or 4K: believed where the name says nothing, and over a bare
        // "HD" in the name, which providers write for "high definition" in general (22 Nov catalogue:
        // "HD" on titles of 1080 categories was read as 720p). A name that says 720 keeps it.
        val promised = item.categoryIds.firstNotNullOfOrNull { categoryHeights["${item.type.name}:$it"] }
        val h = if (promised != null && (named == 0 || (named == 720 && !SAYS_720.containsMatchIn(n)))) promised else named
        val lang = when {
            DUB.containsMatchIn(n) -> Lang.DUBBED
            SUB.containsMatchIn(n) -> Lang.SUBTITLED
            MULTI.containsMatchIn(n) -> Lang.MULTI
            // The name says nothing: its category may ("... مدبلج", "... مترجم").
            else -> categoryLang(item) ?: Lang.ORIGINAL
        }
        return Copy(item, h, lang)
    }

    /**
     * The name without quality, format and language words, language prefixes ("EN - "), dots used as
     * spaces and stray punctuation. A name that would come out too short stays as it is.
     *
     * The release year at the end goes too (owner, 2026-11-12: it has its own chip): only when it is
     * the title's [year] (one either way), or in brackets when the year isn't known. A number that is
     * part of the name stays: "Blade Runner 2049" (2017), "Wonder Woman 1984" (2020), "1917".
     */
    fun clean(name: String, year: String? = null): String = cleaned(name, year).first

    /**
     * [clean], and the year that was written in the name and taken off (null when none was): the
     * works' rule uses it when the provider sends no year, or one that is a year off.
     * Every rule here is checked by the golden set (qa/golden/titles.json, `python scripts/test.py golden`).
     */
    fun cleaned(name: String, year: String? = null): Pair<String, Int?> {
        val key = if (year == null) name else "$name\u0000$year"
        cleanedSeen[key]?.let { return it }
        val got = if (nothingToTidy(name)) name to null else cleanedNow(name, year)
        if (cleanedSeen.size >= 60_000) cleanedSeen.clear()
        cleanedSeen[key] = got
        return got
    }

    // Remembered: the new playlist's matching tidies each name three times (sorting, the name, the name's key),
    // and the rules are the same for the same name and year (TV 7 Dec: 23 s of tidying for 29,000 titles).
    private val cleanedSeen = java.util.concurrent.ConcurrentHashMap<String, Pair<String, Int?>>()

    /** Words and codes the rules below look for (lower case); a name with one of them goes through the rules. */
    private val TAG_WORDS = ("sub uhd fhd hd sd c ca cam hdcam hdts telesync multi hevc hdr dv dolby atmos imax blu bluray brrip bdrip web webdl " +
        "webrip hdrip dvdrip hdtv hdlight truefrench fansub vfq vff vfi remux extended cut unrated remastered theatrical audio amp " +
        "eg $CODES").lowercase().replace('|', ' ').split(' ').toHashSet()
    private val TAG_PARTS = listOf("dub", "subbed", "altyaz", "vost")
    private val TAG_PARTS_AR = listOf("مدبلج", "مترجم", "نسخ", "بالمصر", "فيلم", "مسلسل")

    /**
     * True only when no rule of [cleanedNow] can change [name]: plain words with one space between them, none of them a tag,
     * no number, no bracket or bar. Most names are like that, and the rules are some thirty patterns, each run over the
     * whole name (25 Dec: half the work of a library day). In doubt it says false. (CleanTitleTest compares the two.)
     */
    internal fun nothingToTidy(name: String): Boolean {
        val n = name.length
        if (n < 2) return false
        var word = 0          // where the present run of a-z began
        var arabic = false; var cutter = false; var letters = 0
        for (i in 0..n) {
            val c = if (i < n) name[i] else ' '
            val latin = c in 'a'..'z' || c in 'A'..'Z'
            if (latin) { letters++; continue }
            if (i > word) {
                val len = i - word
                if (len <= 10 && name.substring(word, i).lowercase(java.util.Locale.ROOT) in TAG_WORDS) return false
                // "IFRI House of the Dragon": a code between two capital I's.
                if (word == 0 && len > 2 && name[0] == 'I' && name[i - 1] == 'I') return false
            }
            word = i + 1
            if (i == n) break
            when {
                c == ' ' -> if (i == 0 || i == n - 1 || name[i - 1] == ' ') return false
                c in 'À'..'ÿ' && c != 'ß' && c != '×' && c != '÷' -> letters++
                c in 'ء'..'غ' || c in 'ف'..'ي' -> { arabic = true; letters++ }
                c == '\'' || c == '!' || c == '?' -> {}
                c == '-' || c == ':' || c == ',' -> { cutter = true; if (i == 0 || i == n - 1) return false }
                else -> return false
            }
        }
        if (letters < 2 || arabic && (cutter || TAG_PARTS_AR.any { it in name })) return false
        return TAG_PARTS.none { name.contains(it, ignoreCase = true) }
    }

    internal fun cleanedNow(name: String, year: String?): Pair<String, Int?> {
        val known = year?.let { A_YEAR.find(it)?.value?.toInt() }
        var written: Int? = null
        fun ours(y: Int) = known == null || kotlin.math.abs(y - known) <= 1
        // "Pam &amp; Tommy", "Pam  amp Tommy": an "&" the provider's list broke.
        var n = name.replace("&amp;", "&").replace(AMP_WORD, " & ").replace(DECORATION, " ").replace(TALL_BARS, "|")
        // "The.Island.2005", "The_Dark_Knight_2008": dots or underscores standing for spaces.
        if (n.count { it == '.' } >= 2 && !n.contains(' ')) n = n.replace('.', ' ')
        if (n.count { it == '_' } >= 2 && !n.contains(' ')) n = n.replace('_', ' ')
        // Tags in front, one after another ("4K | EN | Name"), never down to nothing or to a year alone.
        var again = true
        while (again) {
            again = false
            for (rx in FRONT) {
                val m = rx.find(n) ?: continue
                val rest = n.substring(m.range.last + 1)
                if (rest.isBlank() || ONLY_A_YEAR.matches(rest)) continue
                n = rest; again = true
            }
        }
        // A release line ("Shelby Oaks 2024 Multi Vfq 1080p Web Dl H265 Sla"): everything after the
        // year goes, when what follows the year is a release word (the group's name comes last).
        // (The year is put in brackets: with a release word after it, it is the title's year, not part of its name.)
        // Only when it is one: a year that agrees with the title's own, or a year no later than next
        // year followed by a word of a release line ("Multi", "Vfq", "Vostfr") or by two release words.
        // One picture word after a number is not enough: "Blade Runner 2049 4K", "Wonder Woman 1984
        // 1080p" and "Cherry 2000 720p" are names (code check, 2026-11-20).
        SCENE_TAIL.find(n)?.let { m ->
            val y = m.groupValues[2].toInt()
            val tail = n.substring(m.groups[2]!!.range.last + 1)
            val sure = known != null && kotlin.math.abs(y - known) <= 1
            val plausible = y <= THIS_YEAR + 1 && (LINE_WORD.containsMatchIn(tail) || RELEASE_WORD.count(tail) >= 2)
            if (sure || plausible) n = m.groupValues[1] + " (" + m.groupValues[2] + ")"
        }
        n = n.replace(COPY_AR, " ").replace(DUB_EG, " ")
        n = n.replace(CODE_IN_BARS, " ").replace(CODE_AT_END, " ")
        for ((_, rx) in QUALITY) n = n.replace(rx, " ")
        n = n.replace(DUB, " ").replace(SUB, " ").replace(MULTI, " ").replace(OTHER, " ")
        // The title's year between bars or in brackets in the middle ("Name | 2023 | 4K", "Name (2011) S01").
        for (rx in listOf(YEAR_IN_BARS, YEAR_IN_MIDDLE)) {
            n = rx.replace(n) { m -> val y = m.groupValues[1].toInt(); if (ours(y)) { written = y; " " } else m.value }
        }
        n = n.replace(EMPTY_BRACKETS, " ")
        fun tidy(s: String) = s.replace(SPACES, " ").trim().trim('.', '-', '–', '|', ':', ',', ' ', '_')
        n = tidy(n)
        n = tidy(n.replace(EDITION, " "))
        // A country or language code left at the very end, in capitals ("Zootopia 2 EG").
        TAIL_CODE.find(n)?.let { m -> val rest = tidy(n.substring(0, m.range.first)); if (rest.count { it.isLetter() } >= 2) n = rest }
        // A name that is itself a tag word ("Cam HD"): its first word is the name.
        if (n.isEmpty()) return (tidy(name).split(' ').firstOrNull { it.any(Char::isLetterOrDigit) } ?: name.trim()) to null
        if (n.length < 2 && name.trim().length > 3 && !name.contains('(') && !name.contains('[')) return name.trim() to null
        val (dropped, y) = dropYear(n, known)
        if (y != null) {
            written = y
            // The same year written twice ("Oppenheimer 2023 (2023)"), or an edition before the year.
            n = tidy(dropped.replace(EDITION, " ")).ifEmpty { dropped }
            val (twice, y2) = dropYear(n, y)
            if (y2 == y) n = twice
        }
        return n to written
    }

    // Made once: a name is cleaned for every card that comes on screen, and making these patterns
    // anew each time showed in the work done at every move (measured on the TV, 2026-11-17).
    private val EMPTY_BRACKETS = Rx("[\\[(][\\s\\-–|]*[\\])]")
    private val SPACES = Rx("\\s+")
    private val A_YEAR = Rx("(19|20)\\d{2}")
    private val NOT_WORDS = Regex("[^\\p{L}\\p{N}]+")

    private val END_YEAR = Rx("^(.*?\\S)([\\s\\-–:,]*)([\\[(]\\s*)?((?:19|20)\\d{2})(\\s*[\\])])?$")

    /** [n] without the release year at its end, and that year; (n, null) when the number stays. */
    private fun dropYear(n: String, year: Int?): Pair<String, Int?> {
        val m = END_YEAR.find(n) ?: return n to null
        val rest = m.groupValues[1].trim().trimEnd('-', '–', ':', ',', ' ')
        val y = m.groupValues[4].toInt()
        val bracketed = m.groupValues[3].isNotEmpty() && m.groupValues[5].isNotEmpty()
        val dashed = m.groupValues[2].any { it == '-' || it == '–' }
        if (rest.isEmpty()) return n to null
        // A name that is a number or one letter ("1917", "2012", "300", "M") gives its year up only
        // when the year is in brackets or is exactly the title's year: "1917 (2019)", "2012 2009".
        if ((rest.length < 2 || rest.all { it.isDigit() }) && !(bracketed || (year != null && y == year && rest != y.toString()))) return n to null
        val drop = if (year != null) kotlin.math.abs(y - year) <= 1 else bracketed || dashed
        return if (drop) rest to y else n to null
    }

    /** For cards: movies and series only (live channels keep their names). */
    private val shownNames = android.util.LruCache<String, String>(4000)
    @Volatile private var shownNamesFor = -1L
    @Volatile private var shownNamesEmptied = 0L

    fun shownName(item: StreamItem): String {
        if (item.type == ContentType.LIVE) return item.name
        // Kept while the scores (and with them the official names) stay the same.
        val v = Ratings.version.toLong()
        // (Not at every change: while the library fills, the scores change every few seconds, and emptying
        // this each time made every card on screen work its name out again on the screen's thread. A name is
        // kept only once its official name is known, so what is kept rarely changes: once a minute is enough.)
        if (shownNamesFor != v) {
            val now = android.os.SystemClock.elapsedRealtime()
            if (shownNamesFor < 0 || now - shownNamesEmptied >= 60_000L) { shownNames.evictAll(); shownNamesEmptied = now; shownNamesFor = v }
        }
        val key = item.type.name + ":" + item.id + ":" + item.name
        shownNames.get(key)?.let { return it }
        // (Kept only once the title's official name is known: before that the answer can still change.)
        return shownNameNow(item).also { if (runCatching { Ratings.tmdbName(item.type, item.ratingId ?: item.id) }.getOrNull() != null) shownNames.put(key, it) }
    }

    private fun shownNameNow(item: StreamItem): String {
        val year = item.year ?: runCatching { Ratings.knownYear(item.type, item.ratingId ?: item.id)?.toString() }.getOrNull()
        val own by lazy(LazyThreadSafetyMode.NONE) { clean(item.name, year) }
        // Owner, 28 Nov: an English, Turkish or Arabic work always under its own name, whatever a copy is called
        // (an Arabic-named dubbed copy of a Turkish series showed the English name); English when it is not known.
        runCatching { Ratings.originalName(item.type, item.ratingId ?: item.id) }.getOrNull()?.let { return clean(it, year) }
        val official = runCatching { Ratings.tmdbName(item.type, item.ratingId ?: item.id) }.getOrNull()
        // TMDB's name for an Arabic provider name of a show that isn't Arabic, or for a name the provider
        // cut short ("The Lord of the Rings" for The Rings of Power) (owner, 2026-11-13).
        // And for a title made in another language than Arabic, English or Turkish (a German or Korean
        // film under its own name): the English name (owner, 2026-11-16).
        if (official != null && (hasArabic(item.name) || cutShort(own, official) || Ratings.inOtherLanguage(item.type, item.ratingId ?: item.id))) return clean(official, year)
        return own
    }

    /** [own] is the start of [official], which says more ("The Lord of the Rings" -> "…: The Two Towers"). */
    fun cutShort(own: String, official: String): Boolean {
        fun plain(s: String) = TextRules.fold(s)
        val a = plain(own)
        val b = plain(official)
        return a.length >= 3 && b.length > a.length + 2 && b.startsWith("$a ")
    }

    fun hasArabic(s: String) = s.any { it in '\u0600'..'\u06FF' }

    // ---- What this TV can play ----

    @Volatile private var maxHevc = -1

    /** The tallest HEVC picture this TV decodes (4K copies are HEVC on the owner's playlists). */
    private fun hevcHeight(): Int {
        if (maxHevc >= 0) return maxHevc
        maxHevc = runCatching {
            android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS).codecInfos
                .filter { !it.isEncoder && it.supportedTypes.any { t -> t.equals("video/hevc", true) } }
                .maxOfOrNull { info -> info.getCapabilitiesForType("video/hevc").videoCapabilities.supportedHeights.upper } ?: 0
        }.getOrDefault(0)
        return maxHevc
    }

    /** False for a copy this TV cannot show (a 4K copy without a 4K HEVC decoder). */
    fun playable(height: Int): Boolean = height < 2000 || hevcHeight() >= 2000

    /** A copy's height: what playing it showed (saved), else what its name says. */
    fun height(copy: Copy, learned: Map<String, Int>): Int = learned["${copy.item.type.name}:${copy.item.id}"]?.takeIf { it > 0 } ?: copy.height

    // ---- Heights learned by playing, kept in memory ----

    @Volatile private var learnedMap: Map<String, Int> = emptyMap()
    @Volatile private var learnedFor = ""
    @Volatile private var learnedDirty = true

    /** "TYPE:id" -> the height a copy showed when it played (active playlist). Off the screen's thread. */
    fun learned(context: Context): Map<String, Int> {
        val pl = Prefs(context).activeId ?: return emptyMap()
        if (!learnedDirty && learnedFor == pl) return learnedMap
        // Once (owner, 4 Dec: "Yes, clear them"): heights the player saved by height alone before 4 Dec (a wide
        // 1280 x 640 film kept as 640, read "576p") are forgotten, and learned again from the provider's details or the next play.
        val sp = context.getSharedPreferences("glint_fixes", Context.MODE_PRIVATE)
        if (!sp.getBoolean("wide_heights_v1", false)) {
            runCatching { Ratings.db.forgetOddHeights() }
            sp.edit().putBoolean("wide_heights_v1", true).apply()
        }
        learnedMap = runCatching { Ratings.db.learnedHeights(pl) }.getOrDefault(learnedMap)
        learnedFor = pl; learnedDirty = false
        return learnedMap
    }

    /** The player saw a copy's real picture height: saved, and the cards take it into account. */
    fun noteHeight(context: Context, type: ContentType, id: String, height: Int) {
        if (height <= 0 || type == ContentType.LIVE) return
        val pl = Prefs(context).activeId ?: return
        if (learnedFor == pl && learnedMap["${type.name}:$id"] == height) return
        Ratings.saver.execute {
            runCatching { Ratings.db.saveHeight("$pl:${type.name}:$id", height) }
            learnedDirty = true
        }
    }

    // ---- Groups ----

    /**
     * Copies ordered as they are chosen (owner, 20 Nov): the film's own language first, then its
     * own sound with Arabic subtitles, then several languages, then the Arabic dub, then other dubs;
     * within each, the tallest picture this TV plays.
     */
    fun order(copies: List<Copy>, learned: Map<String, Int>): List<Copy> = copies.sortedWith(
        compareBy<Copy>({ languageRank(it) },
            { if (playable(height(it, learned))) 0 else 1 },
            // A copy whose quality is not known yet comes before CAM (CAM is always the weakest).
            { -rank(height(it, learned)) }),
    )

    private fun rank(h: Int) = when (h) { 1 -> -1; 0 -> 400; else -> h }

    private fun languageRank(c: Copy) = when (c.lang) {
        Lang.ORIGINAL -> 0
        Lang.SUBTITLED -> 1
        Lang.MULTI -> 2
        Lang.DUBBED -> if (c.dubIn == null) 3 else 4
    }

    /** The copy to play when a title is opened fresh. */
    fun best(copies: List<Copy>, learned: Map<String, Int>): Copy? = order(copies, learned).firstOrNull()

    /**
     * One card per work: copies with the same notebook work (and so the same year) are one, its best
     * copy in front, in the place of the first copy of the list. Titles without a known work stay single.
     */
    fun group(items: List<StreamItem>, refOf: (StreamItem) -> String?, learned: Map<String, Int>): List<StreamItem> {
        if (items.size < 2) return items
        val byRef = HashMap<String, ArrayList<StreamItem>>()
        for (i in items) refOf(i)?.let { byRef.getOrPut(it) { ArrayList() }.add(i) }
        if (byRef.values.none { it.size > 1 }) return items
        val out = ArrayList<StreamItem>(items.size)
        val placed = HashSet<String>()
        for (i in items) {
            val ref = refOf(i)
            val same = ref?.let { byRef[it] }
            if (same == null || same.size < 2) { out.add(i); continue }
            if (!placed.add(ref)) continue
            out.add(represent(same, learned) ?: i)
        }
        return out
    }

    /**
     * The card for copies of one title: the best copy; when the copies are in different languages
     * (original and dubbed), it shows the official poster instead of the provider's (owner, 2026-11-13:
     * a dubbed copy's poster is in another language).
     */
    fun represent(copies: List<StreamItem>, learned: Map<String, Int>): StreamItem? {
        val list = copies.map(::copy)
        val chosen = best(list, learned)?.item ?: return null
        if (list.map { it.lang }.distinct().size < 2) return chosen
        val official = copies.firstNotNullOfOrNull { runCatching { Ratings.officialPoster(it.type, it.ratingId ?: it.id) }.getOrNull() }
        return if (official != null) chosen.copy(image = official) else chosen
    }

    // ---- Languages, for the title page and the player ----

    /** "English" from TMDB's "en"; null when unknown. */
    fun languageName(code: String?): String? = code?.takeIf { it.length in 2..3 }?.let {
        Locale(it).getDisplayLanguage(Locale.ENGLISH).takeIf { n -> n.isNotBlank() && !n.equals(it, true) }
    }

    /**
     * The languages a title has, for the hero. One rule for every title (owner, 2026-11-16: the chip
     * showed on some titles and not on others): its own language, then what else the playlist has
     * ("English", "English · Arabic dubbed", "Turkish · Arabic subtitles", "Arabic dubbed" when that
     * is all there is). Nothing only when the title's own language isn't known yet.
     * "Subtitles" is said only where the provider says so (a copy's name or category): the app does
     * not look inside the video, so subtitles drawn into the picture are not known.
     */
    fun languagesLine(set: CopySet, audio: (Copy) -> List<String> = { emptyList() }): String? {
        val ordered = order(set.copies, set.learned)
        if (ordered.isEmpty()) return null
        // What a copy's file says it is heard in ([audio], from CopyTracks) comes before the words of
        // its name: "English · French", not "English · Several languages" (the TV check, 21 Nov).
        val heard = ordered.map { c -> c to audio(c) }
        if (heard.all { it.second.isEmpty() } && ordered.all { it.lang == Lang.ORIGINAL }) return set.original
        // A two-language copy ("English & French") counts as its two languages, so none is said twice
        // ("English, English & French" on the TV, 4 Dec, reads "English, French").
        val all = heard.flatMap { (c, a) -> if (a.isNotEmpty()) a else labelOf(c, set.original).split(" & ") }.distinct()
            .sortedBy { if (it == set.original) 0 else 1 }
        if (all.isEmpty()) return set.original
        // A copy not read yet whose name only says "several": left out when real languages are known.
        val real = all.filter { it != languageLabel(Lang.MULTI, set.original) }.ifEmpty { all }
        return if (real.size <= 3) real.joinToString("  ·  ") else real.take(2).joinToString("  ·  ") + "  +${real.size - 2}"
    }

    /** How one copy's language reads: as [languageLabel], with the dub's own language ("Italian dubbed"). */
    fun labelOf(c: Copy, original: String?, audio: List<String> = emptyList()): String = when {
        // What the file itself says wins over every word of the provider (CopyTracks).
        audio.size == 1 -> audio[0]
        // The film's own language first, then the others in alphabetical order: one pair reads one way.
        audio.size > 1 -> audio.sortedWith(compareBy<String>({ it != original }, { it })).joinToString(" & ")
        c.lang == Lang.DUBBED && c.dubIn != null -> "${c.dubIn} dubbed"
        c.lang == Lang.MULTI && c.dubIn != null -> "${original ?: "Original"} & ${c.dubIn}"
        else -> languageLabel(c.lang, original)
    }

    /** How a copy's language reads: "English", "Arabic dubbed", "Arabic subtitles", "Several languages". */
    fun languageLabel(lang: Lang, original: String?): String = when (lang) {
        Lang.ORIGINAL -> original ?: "Original"
        Lang.DUBBED -> "Arabic dubbed"
        Lang.SUBTITLED -> "Arabic subtitles"
        Lang.MULTI -> "Several languages"
    }

    private val EDITIONS = listOf(
        "Director's cut" to Regex("(?i)director'?s[ ._-]*cut"),
        "Final cut" to Regex("(?i)(?<![a-z])final[ ._-]*cut"),
        "Extended" to Regex("(?i)(?<![a-z])extended(?![a-z])"),
        "Unrated" to Regex("(?i)(?<![a-z])unrated(?![a-z])"),
        "Uncut" to Regex("(?i)(?<![a-z])uncut(?![a-z])"),
        "IMAX" to Regex("(?i)(?<![a-z])imax(?![a-z])"),
        "Remastered" to Regex("(?i)(?<![a-z])remaster(ed)?(?![a-z])"),
        "Theatrical" to Regex("(?i)(?<![a-z])theatrical(?![a-z])"),
        "Special edition" to Regex("(?i)special[ ._-]*edition"),
        "Ultimate" to Regex("(?i)(?<![a-z])ultimate[ ._-]*(cut|edition)"),
    )

    /** The edition a copy's name says ("Director's cut", "Extended", "IMAX"…), or null for none. */
    fun edition(item: StreamItem): String? = EDITIONS.firstOrNull { it.second.containsMatchIn(item.name) }?.first

    /** "4K", "Full HD", "HD", "SD", "CAM"; null when unknown. */
    /**
     * The height a picture counts as. A wide cinema picture is full width and short (1920 x 800,
     * 1280 x 536): by its height alone it read "544p" for a film that is 720p or 1080p in every
     * other way (the sample of 22 Nov: about one film in five). Its width decides then.
     */
    fun pictureHeight(width: Int, height: Int): Int = if (width <= 0) height else maxOf(height, (width * 9 + 8) / 16)

    /**
     * A film's or episode's quality as it really is (owner, 4 Dec): "4K", "1080p", "720p", "576p", "480p", "CAM";
     * null when unknown. Live TV keeps the plain words ([liveQualityLabel]).
     */
    fun qualityLabel(height: Int): String? = when {
        height >= 2000 -> "4K"
        height >= 1000 -> "1080p"
        height >= 700 -> "720p"
        height >= 560 -> "576p"
        height >= 400 -> "480p"
        height == 1 -> "CAM"
        else -> null
    }

    /** Live TV only (owner, 4 Dec: acceptable there): "4K", "Full HD", "HD", "SD". */
    fun liveQualityLabel(height: Int): String? = when {
        height >= 2000 -> "4K"
        height >= 1000 -> "Full HD"
        height >= 700 -> "HD"
        height >= 400 -> "SD"
        else -> null
    }

    /** A quality saved as a word for a while (4 Dec: "Full HD", "HD", "SD") is read as its real form again. */
    fun qualityWord(saved: String?): String? = when (saved) {
        null -> null
        "Full HD" -> "1080p"
        "HD" -> "720p"
        "SD" -> "480p"
        else -> saved
    }

    // ---- Copies of one title, for its page and the player ----

    class CopySet(val copies: List<Copy>, val original: String?, val learned: Map<String, Int>)

    /**
     * Every copy of [item] in its whole list (the active playlist), with what playing them has shown.
     * Call off the screen's thread. A title with no known work has itself only.
     */
    suspend fun of(context: Context, api: XtreamApi, item: StreamItem): CopySet {
        val facts = TitleFilter.facts(context)
        // A Continue watching card carries its title's own id beside its resume key.
        val ref = (facts["${item.type.name}:${item.id}"] ?: item.ratingId?.let { facts["${item.type.name}:$it"] })?.ref
        val all = if (ref == null) emptyList() else runCatching { Session.all(api, item.type) }.getOrDefault(emptyList())
        val same = if (ref == null) listOf(item) else all.filter { facts["${it.type.name}:${it.id}"]?.ref == ref }.ifEmpty { listOf(item) }
        val learned = learned(context)
        // The categories' names are needed once (they say which copies are dubbed).
        if (categoriesRead.add(item.type)) runCatching { api.categories(item.type) }.onFailure { categoriesRead.remove(item.type) }
        val lang = ref?.let { runCatching { Ratings.db.originalLanguage(it) }.getOrNull() }
        // A copy named in Arabic of a show that isn't Arabic is the Arabic dub, even when its name
        // doesn't say so (owner, 2026-11-14: Avatar, named in Arabic only, plays Arabic dubbed).
        // Not when another copy of the same title is marked (by its name or its category): then the
        // unmarked one is the original, whatever language its name is written in.
        val someSay = same.any(::says)
        val filmLanguage = languageName(lang)
        val dubs = categoryDubs
        val copies = same.map(::copy).map { c ->
            // In a category of another language than the film's (and nothing else said): that language's dub (fd32).
            val other = c.item.categoryIds.firstNotNullOfOrNull { dubs["${item.type.name}:$it"] }?.takeIf { it != filmLanguage }
            val dubIn = if (c.lang == Lang.ORIGINAL && filmLanguage != null) other else null
            val inMulti = c.item.categoryIds.any { "${item.type.name}:$it" in categoryMulti }
            when {
                // A category of several languages that names one: the film's own and that one, in one
                // file, not that language's dub alone ("FILMS 2026 MULTI FR": English and French).
                inMulti && other != null && (c.lang == Lang.ORIGINAL || c.lang == Lang.MULTI) -> Copy(c.item, c.height, Lang.MULTI, other)
                dubIn != null -> Copy(c.item, c.height, Lang.DUBBED, dubIn)
                // Several languages, the category naming one: the film's own and that one ("English & French").
                c.lang == Lang.MULTI && other != null -> Copy(c.item, c.height, Lang.MULTI, other)
                !someSay && c.lang == Lang.ORIGINAL && hasArabic(c.item.name) && lang != null && lang != "ar" -> Copy(c.item, c.height, Lang.DUBBED)
                else -> c
            }
        }
        return CopySet(copies, languageName(lang), learned)
    }
}
