package com.osama.xtreamtv

import org.json.JSONArray
import org.json.JSONObject

/**
 * The Glint person page's data and rules (approved drawing tp-person.png, 20 Nov), apart from the
 * screen so they are unit tested: reading TMDB's answer for a person (their details and every film
 * and series they took part in), the compact form kept in the library (table `person_page`), the
 * known-for line, the born line, the short bio, the tabs, the order of their titles and the line
 * under each card.
 */
object PersonPage {

    /** One film or series of theirs: our reference ("tmdb/movie/13"), what they were in it. */
    class Credit(
        val ref: String,
        val title: String,
        val year: Int,
        /** The character they play, or their job ("Director", "Producer"); may be empty. */
        val part: String,
        val acting: Boolean,
        /** How many people voted on TMDB: how well known the title is. */
        val votes: Int,
        val backdrop: String?,
    ) {
        val isSeries get() = ref.startsWith("tmdb/show/")
    }

    class Person(
        val id: String,
        val name: String,
        val photo: String?,
        val bio: String?,
        val birthday: String?,
        val deathday: String?,
        val place: String?,
        /** TMDB's "known for" department ("Acting", "Directing"). */
        val department: String?,
        val credits: List<Credit>,
        /** When TMDB was asked (ms). */
        val at: Long,
        /** Their Wikidata entry ("Q2263"), for their awards ([PersonAwards]); null when TMDB has none. */
        val wikidata: String? = null,
        /** False for a page kept before the Wikidata id was asked for: asked once more. */
        val wikidataAsked: Boolean = true,
    )

    /** Asked again after this long (a person's film list changes slowly). */
    const val KEEP_MS = 30L * 86_400_000L

    fun fresh(p: Person, now: Long) = now - p.at in 0 until KEEP_MS && p.wikidataAsked

    // ---- TMDB's answers ----

    private fun JSONObject.text(key: String): String? = optString(key).trim().takeIf { it.isNotEmpty() && it != "null" }

    /** The last part of a picture's path or address ("/abc.jpg"), to compare photos. */
    private fun file(path: String?): String? = path?.substringBefore('?')?.substringAfterLast('/')?.takeIf { it.isNotEmpty() }

    /**
     * Which person of TMDB's search answer is the one on the card: same name (letters folded) and
     * the same photo when the card has one; else the first with the same name (TMDB lists the best
     * known first). Null when nobody has that name.
     */
    fun pickPerson(searchBody: String, name: String, photo: String?): String? {
        val results = runCatching { JSONObject(searchBody).optJSONArray("results") }.getOrNull() ?: return null
        val wanted = TextRules.fold(name)
        val same = (0 until minOf(results.length(), 20)).mapNotNull { results.optJSONObject(it) }
            .filter { TextRules.fold(it.optString("name")) == wanted }
        val photoFile = file(photo)
        val pick = same.firstOrNull { photoFile != null && file(it.text("profile_path")) == photoFile } ?: same.firstOrNull()
        return pick?.opt("id")?.toString()?.takeIf { it.isNotEmpty() && it != "null" }
    }

    /** "Self", "Himself", "Herself - Host": talk shows and award nights are not their titles. */
    fun isSelf(character: String?): Boolean {
        val c = character?.trim()?.lowercase() ?: return false
        return c == "self" || c.startsWith("self ") || c.startsWith("self -") || c.startsWith("self (") ||
            c.startsWith("himself") || c.startsWith("herself") || c.startsWith("themselves")
    }

    /** Crew jobs worth a line, best first; other jobs (grip, catering) are not shown. */
    private val JOBS = listOf("Director", "Creator", "Screenplay", "Writer", "Novel", "Producer", "Executive Producer", "Original Music Composer", "Director of Photography")

    /** TMDB talk-show and news genres: never their titles. */
    private val TALK = setOf(10767, 10763)

    /**
     * Reads TMDB's `/person/{id}?append_to_response=combined_credits`. One credit per title: the
     * part they play when they act in it, else their most important job.
     */
    fun parse(body: String, now: Long): Person? {
        val o = runCatching { JSONObject(body) }.getOrNull() ?: return null
        val id = o.opt("id")?.toString()?.takeIf { it.isNotEmpty() && it != "null" } ?: return null
        val name = o.text("name") ?: return null
        val byRef = LinkedHashMap<String, Credit>()
        val credits = o.optJSONObject("combined_credits")
        fun refOf(w: JSONObject): String? {
            val kind = when (w.optString("media_type")) { "movie" -> "movie"; "tv" -> "show"; else -> return null }
            val wid = w.opt("id")?.toString()?.takeIf { it.isNotEmpty() && it != "null" } ?: return null
            val genres = w.optJSONArray("genre_ids")
            if (genres != null && (0 until genres.length()).any { genres.optInt(it) in TALK }) return null
            return "tmdb/$kind/$wid"
        }
        fun year(w: JSONObject) = (w.text("release_date") ?: w.text("first_air_date"))?.take(4)?.toIntOrNull() ?: 0
        fun title(w: JSONObject) = w.text("title") ?: w.text("name") ?: ""
        credits?.optJSONArray("cast")?.let { a ->
            for (i in 0 until a.length()) {
                val w = a.optJSONObject(i) ?: continue
                val ref = refOf(w) ?: continue
                val character = w.text("character")
                if (isSelf(character)) continue
                if (byRef[ref]?.acting == true) continue
                byRef[ref] = Credit(ref, title(w), year(w), character?.substringBefore(" / ")?.trim().orEmpty(), true, w.optInt("vote_count"), w.text("backdrop_path"))
            }
        }
        credits?.optJSONArray("crew")?.let { a ->
            for (i in 0 until a.length()) {
                val w = a.optJSONObject(i) ?: continue
                val ref = refOf(w) ?: continue
                val job = w.text("job") ?: continue
                val rank = JOBS.indexOf(job).takeIf { it >= 0 } ?: continue
                val had = byRef[ref]
                if (had != null && (had.acting || JOBS.indexOf(had.part).let { it in 0..rank })) continue
                byRef[ref] = Credit(ref, title(w), year(w), job, false, w.optInt("vote_count"), w.text("backdrop_path"))
            }
        }
        return Person(id, name, o.text("profile_path"), o.text("biography"), o.text("birthday"), o.text("deathday"),
            o.text("place_of_birth"), o.text("known_for_department"), byRef.values.toList(), now,
            o.optJSONObject("external_ids")?.text("wikidata_id"), o.has("external_ids"))
    }

    // ---- Kept in the library ----

    fun toJson(p: Person): String = JSONObject()
        .put("id", p.id).put("n", p.name).put("p", p.photo ?: "").put("b", p.bio ?: "")
        .put("born", p.birthday ?: "").put("died", p.deathday ?: "").put("place", p.place ?: "")
        .put("dep", p.department ?: "").put("at", p.at).apply { if (p.wikidataAsked) put("wd", p.wikidata ?: "") }
        .put("c", JSONArray().apply {
            p.credits.forEach { c ->
                put(JSONObject().put("r", c.ref).put("t", c.title).put("y", c.year).put("p", c.part)
                    .put("a", if (c.acting) 1 else 0).put("v", c.votes).put("bd", c.backdrop ?: ""))
            }
        }).toString()

    fun fromJson(s: String): Person? = runCatching {
        val o = JSONObject(s)
        val list = ArrayList<Credit>()
        o.optJSONArray("c")?.let { a ->
            for (i in 0 until a.length()) {
                val c = a.optJSONObject(i) ?: continue
                list.add(Credit(c.optString("r"), c.optString("t"), c.optInt("y"), c.optString("p"), c.optInt("a") == 1, c.optInt("v"), c.text("bd")))
            }
        }
        Person(o.getString("id"), o.getString("n"), o.text("p"), o.text("b"), o.text("born"), o.text("died"), o.text("place"), o.text("dep"), list, o.optLong("at"), o.text("wd"), o.has("wd"))
    }.getOrNull()

    /** Their film list as the library's `person_works` keeps it (ref to role), so counts elsewhere see it too. */
    fun works(p: Person): List<Pair<String, Int>> = p.credits.mapNotNull { c ->
        when {
            c.acting -> c.ref to RatingsDb.Detail.ACTOR
            c.part == "Director" || c.part == "Creator" -> c.ref to RatingsDb.Detail.DIRECTOR
            else -> null
        }
    }

    // ---- What the page says ----

    private val DEPARTMENT_WORD = linkedMapOf(
        "Acting" to "Actor", "Directing" to "Director", "Writing" to "Writer", "Production" to "Producer",
        "Sound" to "Composer", "Camera" to "Cinematographer", "Creator" to "Creator",
    )

    private fun wordOf(c: Credit): String? = when {
        c.acting -> "Actor"
        c.part == "Director" -> "Director"
        c.part == "Creator" -> "Creator"
        c.part in setOf("Screenplay", "Writer", "Novel") -> "Writer"
        c.part in setOf("Producer", "Executive Producer") -> "Producer"
        c.part == "Original Music Composer" -> "Composer"
        c.part == "Director of Photography" -> "Cinematographer"
        else -> null
    }

    /**
     * "Actor · Producer": what they are known for first, then what else they did at least twice
     * (most first); three words at most.
     */
    fun knownFor(p: Person): String {
        val counts = p.credits.mapNotNull { wordOf(it) }.groupingBy { it }.eachCount()
        val first = p.department?.let { DEPARTMENT_WORD[it] } ?: counts.maxByOrNull { it.value }?.key
        val rest = counts.filter { it.key != first && it.value >= 2 }.entries.sortedByDescending { it.value }.map { it.key }
        return (listOfNotNull(first) + rest).distinct().take(3).joinToString(" · ")
    }

    private val MONTHS = listOf("January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December")

    /** "1956-07-09" -> "9 July 1956"; a year alone stays a year. */
    fun date(iso: String?): String? {
        val parts = iso?.trim()?.split('-') ?: return null
        val y = parts.getOrNull(0)?.toIntOrNull() ?: return null
        val m = parts.getOrNull(1)?.toIntOrNull()
        val d = parts.getOrNull(2)?.toIntOrNull()
        if (m == null || m !in 1..12) return "$y"
        return if (d == null || d !in 1..31) "${MONTHS[m - 1]} $y" else "$d ${MONTHS[m - 1]} $y"
    }

    /** "Concord, California, USA" -> "Concord, California": with three parts or more, the country goes. */
    fun place(place: String?): String? {
        val parts = place?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: return null
        if (parts.isEmpty()) return null
        return (if (parts.size >= 3) parts.dropLast(1) else parts).joinToString(", ")
    }

    /** "Born 9 July 1956, Concord, California"; null when TMDB knows neither. */
    fun born(p: Person): String? {
        val d = date(p.birthday)
        val where = place(p.place)
        if (d == null && where == null) return null
        return "Born " + listOfNotNull(d, where).joinToString(", ")
    }

    /** "Died 2 May 2020", or null. */
    fun died(p: Person): String? = date(p.deathday)?.let { "Died $it" }

    /**
     * The short bio of the drawing: the first paragraph's first sentences, as many as fit in [max]
     * letters (two lines on the TV). A first sentence longer than that is cut at a word, with "…".
     */
    fun shortBio(bio: String?, max: Int = 230): String? {
        val para = bio?.trim()?.split(Regex("\\n\\s*\\n|\\n"))?.firstOrNull { it.isNotBlank() }?.trim() ?: return null
        // Sentences end with . ! ? before a space and a capital letter ("Jr. was" stays one sentence).
        val sentences = para.split(Regex("(?<=[.!?])\\s+(?=[A-Z\"(])"))
        val out = StringBuilder()
        for (s in sentences) {
            if (out.isEmpty()) {
                out.append(s)
            } else if (out.length + 1 + s.length <= max) {
                out.append(' ').append(s)
            } else {
                break
            }
        }
        if (out.length <= max) return out.toString()
        val cut = out.substring(0, max)
        val at = cut.lastIndexOf(' ').takeIf { it > max / 2 } ?: max
        return cut.substring(0, at).trimEnd(',', ';', ':', ' ') + "…"
    }

    /** "3 titles in your playlist". */
    fun countLine(n: Int) = if (n == 1) "1 title in your playlist" else "$n titles in your playlist"

    /** A tab over their titles: null kind is All. */
    class Tab(val series: Boolean?, val label: String, val count: Int)

    /**
     * Only the kinds they have (owner's rule): both -> All, Movies, Series; one kind -> that one
     * alone; none -> no tabs.
     */
    fun tabs(movies: Int, series: Int): List<Tab> = when {
        movies > 0 && series > 0 -> listOf(Tab(null, "All", movies + series), Tab(false, "Movies", movies), Tab(true, "Series", series))
        movies > 0 -> listOf(Tab(false, "Movies", movies))
        series > 0 -> listOf(Tab(true, "Series", series))
        else -> emptyList()
    }

    /** Their titles that are in the playlist ([have]: refs), best known first; the newest first among equals. */
    fun inPlaylist(p: Person, have: Set<String>): List<Credit> =
        p.credits.filter { it.ref in have }.sortedWith(compareByDescending<Credit> { it.votes }.thenByDescending { it.year })

    /** The second line under a card: the character ("Forrest"), else the job ("Producer"). */
    fun cardLine(c: Credit): String = c.part.ifBlank { if (c.acting) "" else "Crew" }

    /** The picture when the page is not opened from a title (Search): their best-known title's. */
    fun bestKnownBackdrop(p: Person): String? = p.credits.filter { it.backdrop != null }.maxByOrNull { it.votes }?.backdrop

    /** The trail under the bar: "Forrest Gump  ›  Cast & crew", or "People" when opened from elsewhere. */
    fun trail(fromTitle: String?): String = if (fromTitle.isNullOrBlank()) "People" else "$fromTitle  ›  Cast & crew"
}
