package com.osama.xtreamtv

import android.content.Context
import org.json.JSONObject

/**
 * A person's big awards for their page (owner, 21 Nov: "like what we are doing on the movies and
 * series"): "Won 2 Oscars  ·  3 Golden Globes". TMDB and MDBList have no awards for people, so
 * Wikidata is asked (free, no key): the person's entry by the id TMDB gives, its "award received"
 * claims, and those awards' names. Only the person's public Wikidata id is sent. The line is kept
 * in the library ("person_awards", a month).
 */
object PersonAwards {

    private const val STORE = "person_awards"
    private const val KEEP_MS = 30L * 86_400_000L
    private const val API = "https://www.wikidata.org/w/api.php"

    /** The four families shown, in the order they are said. */
    private val FAMILIES = listOf("Oscar", "Golden Globe", "Emmy", "BAFTA")

    /** The family an award's English name belongs to, or null ("Academy Award for Best Actor": Oscar). */
    fun family(label: String): String? {
        val l = label.lowercase()
        return when {
            "nominat" in l -> null
            "bafta" in l || "british academy" in l -> "BAFTA"
            "academy award" in l || "academy honorary award" in l || "oscar" in l -> "Oscar"
            "golden globe" in l -> "Golden Globe"
            "emmy" in l -> "Emmy"
            else -> null
        }
    }

    /** "Won 2 Oscars  ·  3 Golden Globes" from the names of the awards received (one name per win); null for none of the four. */
    fun line(labels: List<String>): String? {
        val counts = labels.mapNotNull(::family).groupingBy { it }.eachCount()
        val parts = FAMILIES.mapNotNull { f -> counts[f]?.let { n -> "$n " + if (n == 1) f else if (f == "BAFTA") "BAFTAs" else "${f}s" } }
        return if (parts.isEmpty()) null else "Won " + parts.joinToString("  \u00b7  ")
    }

    /** The ids of the awards in an entity's "award received" (P166) claims, one per win. */
    fun awardIds(entityBody: String, qid: String): List<String> = runCatching {
        val claims = JSONObject(entityBody).getJSONObject("entities").getJSONObject(qid).optJSONObject("claims")?.optJSONArray("P166") ?: return emptyList()
        (0 until claims.length()).mapNotNull { i ->
            claims.getJSONObject(i).optJSONObject("mainsnak")?.optJSONObject("datavalue")?.optJSONObject("value")?.optString("id")?.takeIf { it.startsWith("Q") }
        }
    }.getOrDefault(emptyList())

    /** The English names of entities, by id. */
    fun labels(body: String): Map<String, String> = runCatching {
        val e = JSONObject(body).getJSONObject("entities")
        e.keys().asSequence().mapNotNull { id -> e.optJSONObject(id)?.optJSONObject("labels")?.optJSONObject("en")?.optString("value")?.takeIf { it.isNotBlank() }?.let { id to it } }.toMap()
    }.getOrDefault(emptyMap())

    private fun get(params: String): String? {
        val request = okhttp3.Request.Builder().url("$API?$params&format=json")
            .header("User-Agent", "GlintTV/${BuildConfig.VERSION_NAME}")
            .header("Accept", "application/json").build()
        return Http.tmdb.newCall(request).execute().use { r -> if (r.code in 200..299) Http.text(r) else null }
    }

    /** The line kept for [personId], or null when nothing is kept (or it is old). An empty string: asked, no big award. */
    fun kept(context: Context, personId: String): String? {
        val v = runCatching { Stores.open(context, STORE).getString(personId, null) }.getOrNull() ?: return null
        val at = v.substringBefore('\n').toLongOrNull() ?: return null
        return if (System.currentTimeMillis() - at < KEEP_MS) v.substringAfter('\n') else null
    }

    /** Asks Wikidata (off the main thread) and keeps the answer; null when it can't be asked now. */
    fun fetch(context: Context, personId: String, qid: String): String? {
        if (!Regex("Q\\d+").matches(qid)) return null
        val entity = runCatching { get("action=wbgetentities&ids=$qid&props=claims") }.getOrNull() ?: return null
        val ids = awardIds(entity, qid)
        val names = HashMap<String, String>()
        // Fifty names at a time (Wikidata's limit).
        for (chunk in ids.distinct().chunked(50)) {
            val body = runCatching { get("action=wbgetentities&ids=${chunk.joinToString("%7C")}&props=labels&languages=en") }.getOrNull() ?: return null
            names += labels(body)
        }
        val line = line(ids.mapNotNull { names[it] }).orEmpty()
        runCatching { Stores.open(context, STORE).edit().putString(personId, "${System.currentTimeMillis()}\n$line").apply() }
        return line
    }
}
