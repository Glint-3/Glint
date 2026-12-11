package com.osama.xtreamtv

/**
 * Live TV's "Your categories", merged where the provider splits one group by quality or server
 * (owner, 27 Nov: "beIN Sports" four times, "beIN Sports Vega", "beIN Sports Low", "beIN SPORT FHD / HD /
 * SD / HEVC"): categories whose names differ only by such words become one, holding every channel of
 * them once. Names with words of their own stay apart ("beIN Sports English", "beIN Sports Xtra",
 * "beIN Media").
 *
 * No Android classes: `LiveCategoriesTest` runs it anywhere.
 */
object LiveCategories {

    /** Words that only say a quality, a format or the provider's server, never what is in the category. */
    private val QUALITY = Regex("(?i)(?<![\\p{L}\\p{N}])(fhd|uhd|hd|sd|hq|lq|4k|8k|hevc|h\\.?265|h\\.?264|x265|low|vega|backup|bk|raw|vip|fps|50fps|60fps|1080p?|720p?|2160p?)(?![\\p{L}\\p{N}])")
    private val SPACES = Regex("\\s+")
    private val EDGES = Regex("^[\\s\\-–|:.,/&]+|[\\s\\-–|:.,/&]+$")

    /** The name without its quality / server words ("beIN SPORT FHD" -> "beIN SPORT"); the name itself when nothing is left. */
    fun cleanName(name: String): String {
        val c = name.replace(QUALITY, " ").replace(SPACES, " ").replace(EDGES, "").trim()
        return c.ifEmpty { name.trim() }
    }

    /** What two categories must share to be one: the clean name, folded, "sport" = "sports". */
    fun mergeKey(name: String): String =
        TextRules.fold(cleanName(name)).lowercase()
            .split(' ').filter { it.isNotEmpty() }
            .joinToString(" ") { if (it == "sport") "sports" else it }

    /**
     * Merge [cats] (id, shown name, its channels, in the provider's order) by [mergeKey]: the first of a group
     * gives the id and the place, the shown name is the clean one, channels keep their order with each once.
     */
    fun <T> merge(cats: List<Triple<String, String, List<T>>>): List<Triple<String, String, List<T>>> {
        val groups = LinkedHashMap<String, Triple<String, String, LinkedHashSet<T>>>()
        for ((id, name, channels) in cats) {
            val k = mergeKey(name)
            val g = groups.getOrPut(k) { Triple(id, cleanName(name), LinkedHashSet()) }
            g.third.addAll(channels)
        }
        return groups.values.map { (id, name, set) -> Triple(id, name, set.toList()) }
    }

    /** A country code in front and the country's name in words, with the stems that already say it in a name. */
    private class Country(val word: String?, vararg val stems: String)

    private val COUNTRIES: Map<String, Country> = mapOf(
        "AR" to Country(null), "ARB" to Country(null), "ARA" to Country(null),
        "AE" to Country(null), "AF" to Country("Africa", "afric"), "AL" to Country("Albania", "alban"), "AM" to Country("Armenia", "armen"),
        "BE" to Country("Belgium", "belg"), "BS" to Country("Bosnia", "bosn"), "BA" to Country("Bosnia", "bosn"),
        "CA" to Country("Canada", "canad"), "CAN" to Country("Canada", "canad"), "CZ" to Country("Czech", "czech", "cz ", "slovak"),
        "DE" to Country("Germany", "germ", "deutsch"), "DK" to Country("Denmark", "denm", "danish"), "ES" to Country("Spain", "spain", "spanish", "espa"),
        "FR" to Country("France", "fran", "french"), "GR" to Country("Greece", "greec", "greek"), "HR" to Country("Croatia", "croat"),
        "IL" to Country("Israel", "israel"), "IT" to Country("Italy", "ital"), "IN" to Country("India", "india", "hindi"),
        "MK" to Country("Macedonia", "maced"), "NL" to Country("Netherlands", "netherl", "dutch", "holland"), "NO" to Country("Norway", "norw"),
        "PL" to Country("Poland", "pola", "polsk"), "PT" to Country("Portugal", "portug"), "RO" to Country("Romania", "roman"),
        "RU" to Country("Russia", "russ"), "SR" to Country("Serbia", "serb"), "RS" to Country("Serbia", "serb"),
        "SW" to Country("Switzerland", "switz", "swiss"), "CH" to Country("Switzerland", "switz", "swiss"), "SE" to Country("Sweden", "swed"),
        "TR" to Country("Turkey", "turk"), "UA" to Country("Ukraine", "ukrain"), "UK" to Country("UK", "uk ", "united kingdom", "british", "england"),
        "US" to Country("USA", "usa", "united states", "america"), "USA" to Country("USA", "usa", "united states", "america"),
        "KU" to Country("Kurdish", "kurd"), "IR" to Country("Iran", "iran", "persian"), "PK" to Country("Pakistan", "pakist"),
        "EXYU" to Country("Ex-Yu", "yu"),
    )
    private val FRONT_CODE = Regex("""^\s*\|?\s*([A-Za-z]{2,4})\s*\|\s*""")
    private val GLUED_TV = Regex("""(?<=\p{L}{3})(TV)\b""")
    private val SIGNS = Regex("""[\p{So}\p{Sk}\p{Cs}]+""")

    /**
     * A Live TV category's name as shown (owner, 4 Dec: "AF Africa TV", "AL Albania Films", "UK| SPORTS"
     * read "Sports"): the provider's code in front goes; when the rest does not say the country, the
     * country's name comes back as a word ("AF| DSTV" -> "Africa DSTV", "UK| SPORTS" -> "UK SPORTS");
     * further "|" become spaces, quality words go. [read] writes the result as a name (capitals, signs).
     */
    fun shownName(raw: String, read: (String) -> String): String {
        var s = SIGNS.replace(raw, " ").trim()
        var word: String? = null
        FRONT_CODE.find(s)?.let { m ->
            val code = m.groupValues[1].uppercase()
            val rest = s.substring(m.range.last + 1)
            if (rest.isNotBlank()) {
                val c = COUNTRIES[code]
                val low = " " + rest.lowercase() + " "
                if (c?.word != null && c.stems.none { low.contains(it) || low.contains(" $it") }) word = c.word
                s = rest
            }
        }
        s = s.replace('|', ' ')
        s = GLUED_TV.replace(s, " TV")
        s = cleanName(s)
        val named = runCatching { read(s) }.getOrNull()?.takeIf { it.isNotBlank() } ?: s
        val out = cleanName(named)
        return if (word != null) "$word $out" else out
    }

    private val PIECES = Regex("""\d+|\D+""")

    /**
     * A to Z by the shown name (owner, 4 Dec: "why the live categories not organised alphabet"): case and
     * accents ignored, numbers as numbers ("Sports 2" before "Sports 10"), Latin names before other scripts.
     */
    fun aToZ(names: List<String>): List<Int> {
        fun pieces(s: String) = PIECES.findAll(TextRules.fold(s).lowercase().trim()).map { it.value }.toList()
        val keys = names.map { pieces(it) }
        val order = Comparator<List<String>> { a, b ->
            for (i in 0 until minOf(a.size, b.size)) {
                val x = a[i]; val y = b[i]
                val c = if (x[0].isDigit() && y[0].isDigit()) {
                    val nx = x.trimStart('0'); val ny = y.trimStart('0')
                    if (nx.length != ny.length) nx.length - ny.length else nx.compareTo(ny)
                } else x.compareTo(y)
                if (c != 0) return@Comparator c
            }
            a.size - b.size
        }
        return names.indices.sortedWith { i, j -> order.compare(keys[i], keys[j]).takeIf { it != 0 } ?: (i - j) }
    }

    /** [cats] in [aToZ] order of their shown names. */
    fun <T> sorted(cats: List<Triple<String, String, List<T>>>): List<Triple<String, String, List<T>>> =
        aToZ(cats.map { it.second }).map { cats[it] }
}
