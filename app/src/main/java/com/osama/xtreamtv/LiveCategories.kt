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
