package com.osama.xtreamtv

/**
 * Foundations fd1 (approved 2026-11-17): one library of works. Every provider title belongs to one
 * work, a film or a series, and every copy of it (other qualities, languages, dubbed) belongs to
 * the same work. This is the one rule for "the same title" in the whole app: rows, pages, counts,
 * search and the filter all ask here.
 *
 * A work is known by its TMDB (or IMDb) number when the title is matched. A copy that is not
 * matched joins the work of a matched copy with the same cleaned name and year; with none, the
 * cleaned name and year are the work (so two unmatched copies of "12 Angry Men" are still one).
 */
object Works {

    private val nameKeys = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** What the answer depends on, and nothing else: the kind, the year the provider sends and the name. */
    private fun asked(item: StreamItem) = "${item.type.name}|${item.year.orEmpty()}|${item.name}"

    /** How many names were really cleaned (the rest came from memory or from [NameStore]); for the tests and the log. */
    internal val cleanedNow = java.util.concurrent.atomic.AtomicInteger()

    /** Per file: what it held when it was read (or last written). */
    private val loaded = java.util.concurrent.ConcurrentHashMap<String, Set<String>>()
    internal var playlistForTests: String? = null
    private fun playlist(): String? = playlistForTests ?: runCatching { Prefs(XtreamApp.context).activeId }.getOrNull()

    /** Tests: as after a new start. */
    internal fun forgetForTests() { nameKeys.clear(); whole.clear(); memo = null; loaded.clear(); cleanedNow.set(0) }

    /** The kept names of this playlist and kind, once a run. */
    private fun loadNames(type: ContentType) {
        val f = playlist()?.let { NameStore.file(it, type) } ?: return
        if (loaded.containsKey(f.path)) return
        val began = System.nanoTime()
        val kept = NameStore.read(f, BuildConfig.VERSION_CODE).orEmpty()
        for ((k, v) in kept) nameKeys.putIfAbsent(k, v)
        loaded[f.path] = kept.keys
        if (playlistForTests == null && BuildConfig.GLINT_TEST) android.util.Log.i("GlintSpeed", "names ${type.name}: ${kept.size} kept, read in ${(System.nanoTime() - began) / 1_000_000} ms")
    }

    /** Kept again when the list brought new or renamed titles, or some left; on a quiet thread. */
    private fun keepNames(type: ContentType, list: List<StreamItem>) {
        val f = playlist()?.let { NameStore.file(it, type) } ?: return
        val now = HashMap<String, String>(list.size * 4 / 3 + 16)
        for (item in list) { val k = asked(item); if (!NameStore.bad(k)) nameKeys[k]?.let { now[k] = it } }
        val before = loaded[f.path].orEmpty()
        if (before.size == now.size && before.containsAll(now.keys)) return
        loaded[f.path] = now.keys
        if (playlistForTests != null) { NameStore.write(f, BuildConfig.VERSION_CODE, now); return }
        Thread({
            val ok = NameStore.write(f, BuildConfig.VERSION_CODE, now)
            if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintSpeed", "names ${type.name}: ${now.size} kept again (${if (ok) f.length() / 1024 else -1} KB), ${cleanedNow.get()} cleaned so far")
        }, "names-keep").apply { priority = Thread.MIN_PRIORITY; isDaemon = true }.start()
    }

    /** The cleaned name and year of a title, its work when nothing better is known. */
    fun nameKey(item: StreamItem): String = nameKeys.getOrPut(asked(item)) {
        cleanedNow.incrementAndGet()
        val (clean, written) = Versions.cleaned(item.name, item.year)
        // The year written in the name wins over the provider's field (it is the one the provider
        // typed for this title; the field is often empty or a year off).
        val year = written?.toString() ?: item.year?.let { A_YEAR.find(it)?.value }.orEmpty()
        // A provider that lists each season as a title of its own: the season is part of the work,
        // however it is written ("S01", "Season 1", "1. Sezon", "الموسم الثاني", "ج2").
        var base = clean
        var season = ""
        for (rx in SEASONS) {
            val m = rx.find(base) ?: continue
            val number = m.groupValues.drop(1).firstOrNull { it.isNotEmpty() } ?: continue
            val n = ORDINALS[TextRules.fold(number)] ?: TextRules.fold(number).toIntOrNull() ?: continue
            val rest = base.removeRange(m.range).trim().trimEnd('-', '–', ':', ',', ' ')
            if (rest.length < 2) continue
            base = rest; season = "|s$n"
            break
        }
        // In the key only (never on screen): "II" as 2, and the text rules' folding, so accents,
        // Arabic spellings, punctuation and capitals never split a work.
        base = ROMAN.replace(base) { m -> ROMANS.getValue(m.value).toString() }
        "name:${item.type.name}:${TextRules.fold(base)}$season|$year"
    }

    private val A_YEAR = Rx("(19|20)\\d{2}")
    private val ROMANS = mapOf("II" to 2, "III" to 3, "IV" to 4, "V" to 5, "VI" to 6, "VII" to 7, "VIII" to 8, "IX" to 9, "X" to 10)
    // A Roman number as the last word or before ":" ("Rocky II", "Part II: ..."), never the only word.
    private val ROMAN = Rx("(?<=\\S\\s)(VIII|VII|III|II|IV|VI|IX|V|X)(?=\\s*(:|$))")
    private const val AR_ORDINAL = "الأول|الاول|الثاني|الثانى|الثالث|الرابع|الخامس|السادس|السابع|الثامن|التاسع|العاشر"
    private val ORDINALS = listOf("الاول", "الثاني", "الثالث", "الرابع", "الخامس", "السادس", "السابع", "الثامن", "التاسع", "العاشر")
        .withIndex().associate { (i, w) -> TextRules.fold(w) to i + 1 }
    private val SEASONS = listOf(
        Rx("(?i)[\\s\\-–:,]+(?:season|saison|staffel)\\s*(\\d{1,2})\\s*$"),
        Rx("(?i)[\\s\\-–:,]+(\\d{1,2})\\s*\\.\\s*sezon\\s*$"),
        Rx("(?i)[\\s\\-–:,]+sezon\\s*(\\d{1,2})\\s*$"),
        Rx("[\\s\\-–:,]+[Ss](\\d{1,2})\\s*$"),
        Rx("[\\s\\-–:,]+(?:الموسم|الجزء)\\s+($AR_ORDINAL|[0-9٠-٩]{1,2})\\s*$"),
        Rx("[\\s\\-–:,]+[جم]\\s*([0-9٠-٩]{1,2})\\s*$"),
    )

    /** The work of one title, alone (no other copies to learn from). */
    internal fun key(item: StreamItem, d: RatingsDb.TasteData?): String = Taste.refOf(d, item) ?: nameKey(item)

    /**
     * The works of a list: for each title its work, an unmatched copy joining a matched one of the
     * same name and year. Made once per list and kept while the list and the matches stay the same.
     */
    class Index(val keyOf: Map<StreamItem, String>, val copies: Map<String, List<StreamItem>>) {
        fun key(item: StreamItem): String = keyOf[item] ?: nameKey(item)
        val count get() = copies.size
    }

    @Volatile private var memo: Triple<List<StreamItem>, RatingsDb.TasteData?, Index>? = null
    /** A whole list's index, one per kind (a small list made between two askings no longer takes its place). */
    private val whole = java.util.concurrent.ConcurrentHashMap<ContentType, Triple<List<StreamItem>, RatingsDb.TasteData?, Index>>()
    private val turns = ContentType.values().associateWith { Any() }
    private const val WHOLE = 3_000

    /**
     * The index of [list], kept. A whole list is worked out by one thread at a time: at a start the count, Top rated and
     * Recently added asked at the same moment, and each went through all the names (memory hunt, 2 Dec).
     */
    internal fun index(list: List<StreamItem>, d: RatingsDb.TasteData?): Index {
        val type = list.firstOrNull()?.type
        if (type == null || list.size < WHOLE) return memo?.takeIf { it.first === list && it.second === d }?.third ?: made(list, d).also { if (list.size > 200) memo = Triple(list, d, it) }
        fun kept() = whole[type]?.takeIf { it.first === list && it.second === d }?.third
        return kept() ?: synchronized(turns.getValue(type)) {
            kept() ?: run {
                loadNames(type)
                made(list, d).also { whole[type] = Triple(list, d, it); keepNames(type, list) }
            }
        }
    }

    private fun made(list: List<StreamItem>, d: RatingsDb.TasteData?): Index {
        val nameToRef = HashMap<String, String>()
        val refs = java.util.IdentityHashMap<StreamItem, String?>()
        for (item in list) {
            val ref = Taste.refOf(d, item)
            refs[item] = ref
            if (ref != null) {
                val key = nameKey(item)
                nameToRef.putIfAbsent(key, ref)
                // The provider's list carries no year, so a matched copy is often filed under its name
                // alone while another copy says "(2020)": the matched work's own year (from TMDB) joins
                // them (2026-11-19: about 320 of the 348 suspected duplicates).
                val year = (d?.works?.get(ref)?.year ?: runCatching { Ratings.knownYear(item.type, item.ratingId ?: item.id) }.getOrNull())?.takeIf { it > 0 }
                if (year != null) nameToRef.putIfAbsent(key.substringBeforeLast('|') + "|" + year, ref)
            }
        }
        val keyOf = java.util.IdentityHashMap<StreamItem, String>()
        val copies = LinkedHashMap<String, MutableList<StreamItem>>()
        for (item in list) {
            val k = refs[item] ?: nameToRef[nameKey(item)] ?: nameKey(item)
            keyOf[item] = k
            copies.getOrPut(k) { ArrayList(1) }.add(item)
        }
        @Suppress("UNCHECKED_CAST")
        return Index(keyOf, copies as Map<String, List<StreamItem>>)
    }

    /** One title per work, in the list's order (the first copy met stands for the work). */
    internal fun distinct(list: List<StreamItem>, d: RatingsDb.TasteData?): List<StreamItem> {
        val ix = index(list, d)
        val seen = HashSet<String>()
        return list.filter { seen.add(ix.key(it)) }
    }

    /** How many works a list holds (Home's "21,868 movies" counted copies). */
    internal fun count(list: List<StreamItem>, d: RatingsDb.TasteData?): Int = index(list, d).count
}
