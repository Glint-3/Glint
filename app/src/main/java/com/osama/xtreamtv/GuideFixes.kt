package com.osama.xtreamtv

import android.content.Context
import java.io.File
import org.json.JSONObject

/**
 * Hand fixes for the TV guide ("Choose guide" on Live TV; owner, 27 Nov): a channel of ours given its
 * guide channel by hand, or "no guide". A fix wins over the automatic matching and is kept until changed.
 * Later the family library shares them (a scrambled channel key, never a readable name).
 *
 * Also each guide address's channel list ([catalog]), kept when the address is read, so the chooser can
 * offer its channels, best suggestions first ([suggest]).
 */
object GuideFixes {

    /** "No guide for this channel": the channel shows no programmes, whatever the matching finds. */
    const val NONE = "none"

    /** One guide channel in an address's list: its id, its names, and how many programmes it had. */
    data class GuideChannel(val url: String, val id: String, val names: List<String>, val programmes: Int)

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("guide_sources", Context.MODE_PRIVATE)

    /** Every fix: our guide id -> "address\tguide channel id", or [NONE]. */
    fun all(c: Context): Map<String, String> = runCatching {
        val o = JSONObject(prefs(c).getString("fixes", "{}"))
        o.keys().asSequence().associateWith { o.getString(it) }
    }.getOrDefault(emptyMap())

    /** Give our channel [guideId] the guide channel [channelId] of [url]; null for both: remove the fix. */
    fun set(c: Context, guideId: String, url: String?, channelId: String?) {
        val o = runCatching { JSONObject(prefs(c).getString("fixes", "{}")) }.getOrDefault(JSONObject())
        when {
            url == null && channelId == null -> o.remove(guideId)
            url == null -> o.put(guideId, NONE)
            else -> o.put(guideId, "$url\t$channelId")
        }
        prefs(c).edit().putString("fixes", o.toString()).putLong("last_run", 0L).apply()
    }

    /**
     * Every fix to use: this TV's own, plus the family's shared ones ([LibraryGuides.fixes], matched by the
     * scrambled key of our guide id) for channels with no fix of their own. [guideIds]: our channels.
     */
    fun effective(c: Context, guideIds: Collection<String>): Map<String, String> {
        val own = all(c)
        val family = runCatching { LibraryGuides.fixes(c) }.getOrDefault(emptyList()).associateBy { it.k }
        if (family.isEmpty()) return own
        val out = HashMap(own)
        for (gid in guideIds) {
            if (gid in out) continue
            val f = family[LibraryGuides.keyOf(c, gid) ?: continue] ?: continue
            out[gid] = if (f.url == null || f.id == null) NONE else "${f.url}\t${f.id}"
        }
        return out
    }

    /** The fix of [guideId]: (address, guide channel id), ("", NONE) for "no guide", or null. */
    fun of(c: Context, guideId: String): Pair<String, String>? = all(c)[guideId]?.let { v ->
        if (v == NONE) "" to NONE else v.substringBefore('\t') to v.substringAfter('\t')
    }

    /** A short mark of all fixes: a guide is read again in full when they change. */
    fun mark(c: Context): Int = prefs(c).getString("fixes", "{}").hashCode() * 31 +
        runCatching { LibraryGuides.fixes(c).joinToString { "${it.k}${it.url}${it.id}" }.hashCode() }.getOrDefault(0)

    // ---- Each address's channel list ----

    private fun catalogFile(c: Context, url: String) =
        File(File(c.applicationContext.filesDir, "guide_catalog").apply { mkdirs() }, "%08x.tsv".format(url.hashCode()))

    /** Keep [url]'s channel list (written after each full read). */
    fun saveCatalog(c: Context, url: String, channels: List<XmlTv.Channel>, programmes: Map<String, Int>) {
        runCatching {
            catalogFile(c, url).bufferedWriter().use { w ->
                for (ch in channels) {
                    w.write(ch.id.replace('\t', ' ')); w.write("\t")
                    w.write(ch.names.joinToString(" | ") { it.replace('\t', ' ').replace('\n', ' ') }); w.write("\t")
                    w.write((programmes[ch.id] ?: 0).toString()); w.write("\n")
                }
            }
        }
    }

    /** Every address's kept channel list, in the addresses' order. */
    fun catalog(c: Context): List<GuideChannel> {
        val out = ArrayList<GuideChannel>()
        for (url in GuideSources.addresses(c)) {
            val f = catalogFile(c, url)
            if (!f.exists()) continue
            runCatching {
                f.forEachLine { l ->
                    val p = l.split('\t')
                    if (p.size >= 3) out.add(GuideChannel(url, p[0], p[1].split(" | ").filter { it.isNotBlank() }, p[2].toIntOrNull() ?: 0))
                }
            }
        }
        return out
    }

    fun removeCatalog(c: Context, url: String) { runCatching { catalogFile(c, url).delete() } }

    // ---- Suggestions (no Android classes: GuideFixesTest) ----

    /** The words of a name the matching compares: the channel rule's key, tidied, read from Arabic letters. */
    fun words(name: String): Set<String> {
        val forms = listOfNotNull(name, GuideMatch.tidyName(name), GuideMatch.latinOf(name))
        return forms.flatMap { Channels.read(it).key.split(' ') }
            .filter { it.length > 1 || it.all { ch -> ch.isDigit() } }
            .filter { it !in setOf("hd", "fhd", "sd", "tv", "channel", "the", "ar", "en") }
            .map { SAME[it] ?: it }
            .toSet()
    }

    private val SAME = mapOf("sport" to "sports", "spor" to "sports", "movie" to "movies", "serie" to "series", "film" to "films")

    /**
     * Guide channels for our channel [name], best first: the most shared words (numbers must agree when both
     * have one), channels with programmes before empty ones. At most [limit].
     */
    fun suggest(name: String, all: List<GuideChannel>, limit: Int = 8): List<GuideChannel> {
        val mine = words(name)
        if (mine.isEmpty()) return emptyList()
        val myNumbers = mine.filter { it.all { ch -> ch.isDigit() } }.toSet()
        return all.asSequence()
            .map { g -> g to g.names.flatMap { words(it) }.toSet().plus(words(GuideMatch.idWords(g.id))) }
            .map { (g, w) ->
                val numbers = w.filter { it.all { ch -> ch.isDigit() } }.toSet()
                val clash = myNumbers.isNotEmpty() && numbers.isNotEmpty() && (myNumbers intersect numbers).isEmpty()
                // Shared words, the same number counting most (beIN Sport 2 Vega is beIN Sports 2, not beIN Sports HD).
                val shared = (mine intersect w).count { !it.all { ch -> ch.isDigit() } }
                val score = when {
                    clash || shared == 0 -> 0
                    myNumbers.isNotEmpty() && numbers.isNotEmpty() -> shared + 3
                    myNumbers.isNotEmpty() -> shared - 1
                    else -> shared
                }
                Triple(g, score, numbers)
            }
            .filter { it.second > 0 }
            .sortedWith(compareByDescending<Triple<GuideChannel, Int, Set<String>>> { it.second }.thenByDescending { it.first.programmes > 0 })
            .map { it.first }
            .distinctBy { it.url to it.id }
            .take(limit)
            .toList()
    }

    /** Guide channels whose names contain [text] (search in the chooser). */
    fun search(text: String, all: List<GuideChannel>, limit: Int = 30): List<GuideChannel> {
        val t = text.trim().lowercase()
        if (t.length < 2) return emptyList()
        return all.filter { g -> g.names.any { n -> n.lowercase().contains(t) || (GuideMatch.latinOf(n)?.contains(t) == true) } || g.id.lowercase().contains(t) }
            .sortedByDescending { it.programmes > 0 }
            .take(limit)
    }

    /** "Arabic titles" / "English titles" for the twins some guides list (the _AR / _EN endings, "ar:"), else null. */
    fun titlesNote(g: GuideChannel): String? {
        val n = g.names.firstOrNull()?.trim() ?: return null
        return when {
            Regex("(?i)(^ar:|[_ ]ar$)").containsMatchIn(n) || Regex("[؀-ۿ]").containsMatchIn(n) -> "Arabic titles"
            Regex("(?i)[_ ]en$").containsMatchIn(n) -> "English titles"
            else -> null
        }
    }

    /** The name to show for a guide channel: its first readable name, tidied. */
    fun shownName(g: GuideChannel): String {
        val n = g.names.firstOrNull() ?: g.id
        return GuideMatch.tidyName(n).ifEmpty { n }
    }
}
