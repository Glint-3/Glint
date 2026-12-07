package com.osama.xtreamtv

import android.content.Context
import android.os.SystemClock
import org.json.JSONObject
import java.util.zip.GZIPInputStream

/**
 * Film details by number (6 Dec 2026, plan "the app is the worker", step 3): the TV asks the family library for the
 * cards of the films ITS playlists need, [Format2Store.Manifest.cardsMax] (50) a request, 4 at a time.
 *
 * Checking without a signature per card: a base card's line must give the check value the signed list keeps for
 * that film (facts CARD = first 8 bytes of SHA-256 of the line). A newer card ({"card":{...}}, changed after the list
 * was made) is not taken here: it is the very line of a signed day file, which the daily update takes for the films
 * the playlist needs. Anything that matches nothing is dropped and asked again another day.
 *
 * Logs counts and times only, never the code, the folder, an address or a film.
 */
object LibraryCards {
    private const val TAG = "GlintLibrary"
    const val PARALLEL = 4

    class Result(
        val asked: Int, val taken: Int, val newer: Int, val gone: Int, val mismatched: Int, val unknown: Int,
        val requests: Int, val bytes: Long, val ms: Long, val stopped: Boolean, val answers: String = "",
    ) {
        override fun toString() = "asked $asked, taken $taken, newer (daily files) $newer, gone $gone, mismatched $mismatched, not known $unknown; $requests requests $answers, ${bytes / 1024} KB, $ms ms" + (if (stopped) ", stopped early" else "")
    }

    /** One reply's lines (all gzip members as one text). Plain; unit tested. */
    fun linesOf(gz: ByteArray): List<String> =
        if (gz.isEmpty()) emptyList() else GZIPInputStream(gz.inputStream()).bufferedReader(Charsets.UTF_8).readLines().filter { it.isNotEmpty() }

    sealed class Verdict {
        class Base(val id: String, val card: JSONObject) : Verdict()
        class Newer(val id: String) : Verdict()
        class Gone(val id: String) : Verdict()
        object Mismatched : Verdict()
        object Broken : Verdict()
    }

    /** One line of a reply, checked against the signed list's check value ([checkOf]: film id -> CARD). Plain; unit tested. */
    fun verdict(line: String, checkOf: (String) -> String?): Verdict {
        val o = runCatching { JSONObject(line) }.getOrNull() ?: return Verdict.Broken
        o.optJSONObject("card")?.let { c -> return c.optString("id").takeIf(::isId)?.let { Verdict.Newer(it) } ?: Verdict.Broken }
        val id = o.optString("id").takeIf(::isId) ?: return Verdict.Broken
        if (o.has("gone")) return Verdict.Gone(id)
        val want = checkOf(id) ?: return Verdict.Mismatched
        return if (Format2.cardCheck(line) == want) Verdict.Base(id, o) else Verdict.Mismatched
    }

    /** The card's own names (`n`) as name rows (sure as the list's main names). Plain. */
    internal fun namesOf(id: String, ref: String, card: JSONObject): List<RatingsDb.LibraryName> {
        val kind = LibraryImport.kindName(id[0])
        val out = LinkedHashMap<String, RatingsDb.LibraryName>()
        card.optJSONArray("n")?.let { a ->
            for (i in 0 until a.length()) Harvest.nameKey(kind, a.optString(i))?.let { k -> out.getOrPut(k) { RatingsDb.LibraryName(k, ref, card.optInt("y"), 0) } }
        }
        return out.values.toList()
    }

    private fun isId(s: String) = s.length > 1 && (s[0] == 'm' || s[0] == 's') && s.drop(1).all(Char::isDigit)

    /**
     * The films [items] need, decided here against the matching in use ([Clues]: the complete list once it is in), and
     * the links the TV already keeps for them (a provider's number, a Wrong title, an earlier answer).
     */
    fun neededRefs(items: Collection<StreamItem>, playlistId: String?, src: ClueSource? = null): Set<String> {
        val out = HashSet<String>()
        for (item in items) {
            val type = item.type
            if (type != ContentType.MOVIE && type != ContentType.SERIES) continue
            playlistId?.let { pl -> Ratings.fillState("$pl:${type.name}:${item.id}").second?.takeIf { it.startsWith("tmdb/") }?.let { out.add(it) } }
            val hint = item.categoryIds.firstNotNullOfOrNull { Versions.categoryYearOf["${type.name}:$it"] }
            runCatching {
                if (src != null) Harvest.decide(type, item.name, item.year, Harvest.posterFileOf(item.image), hint, src::poster, src::names, Harvest.providerRating(item.rating))
                else Harvest.decide(type, item.name, item.year, Harvest.posterFileOf(item.image), hint, Clues::poster, Clues::names, Harvest.providerRating(item.rating))
            }
                .getOrNull()?.let { out.add(it.first) }
        }
        return out
    }

    /**
     * Asks for [refs]' cards and writes the base cards as works and pictures (as the first import does), in pieces on
     * the TV's one writer. [packed]: the list the check values come from. Off the screen's thread.
     */
    fun take(
        app: Context, server: String, code: String, refs: Collection<String>, packed: PackedClues, perRequest: Int,
        cancelled: () -> Boolean = { false }, progress: (Int, Int) -> Unit = { _, _ -> },
        poster: (String) -> Unit = {},
    ): Result {
        val t0 = SystemClock.uptimeMillis()
        val ids = refs.mapNotNull(Format2::idOf).distinct()
        val batches = ids.chunked(perRequest.coerceIn(1, 50))
        var taken = 0; var newer = 0; var gone = 0; var mismatched = 0; var requests = 0; var bytes = 0L
        val tooMany = java.util.concurrent.atomic.AtomicBoolean(false)
        val answered = HashSet<String>()
        val statuses = java.util.TreeMap<Int, Int>()
        val works = ArrayList<RatingsDb.LibraryWork>(2000)
        val art = ArrayList<Pair<String, RatingsDb.ArtRow>>(4000)
        // The film's own names (the card's `n`) for Search: once the old library rows are gone (LibraryMoveOver), a film
        // that joins the playlists later has its names from here (Search's index reads name_clue).
        val names = ArrayList<RatingsDb.LibraryName>(4000)
        val db = Ratings.db
        fun flush() {
            if (works.isEmpty()) return
            while (RatingsFill.videoBusy() && !cancelled()) Thread.sleep(500)
            val w = ArrayList(works); val a = ArrayList(art); val n = ArrayList(names)
            RatingsFill.exclusive { Ratings.saver.submit { db.putLibraryWorks(w, a); if (n.isNotEmpty()) db.putLibraryClues(n, emptyList()) }.get() }
            works.clear(); art.clear(); names.clear()
        }
        val pool = java.util.concurrent.Executors.newFixedThreadPool(PARALLEL) { r -> Thread(r, "library-cards").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }
        try {
            // In order, PARALLEL in flight: replies are checked and written on this thread as they come.
            val pending = java.util.ArrayDeque<java.util.concurrent.Future<Pair<Int, ByteArray?>>>()
            var next = 0
            fun submit() {
                val b = batches[next++]
                pending.add(pool.submit<Pair<Int, ByteArray?>> {
                    var tries = 0
                    while (true) {
                        if (cancelled() || tooMany.get()) return@submit 0 to null
                        while (RatingsFill.videoBusy() && !cancelled()) Thread.sleep(500)
                        val r = LibraryFetch.cards(server, code, b)
                        if (!(r.first == 0 || r.first >= 500) || ++tries >= 3) return@submit r
                        Thread.sleep(1000L shl tries)
                    }
                    @Suppress("UNREACHABLE_CODE")
                    0 to null
                })
            }
            while (next < batches.size && pending.size < PARALLEL) submit()
            var done = 0
            while (pending.isNotEmpty()) {
                val (status, gz) = try { pending.removeFirst().get() } catch (e: java.util.concurrent.ExecutionException) { 0 to null }
                if (next < batches.size && !cancelled()) submit()
                done++
                statuses[status] = (statuses[status] ?: 0) + 1
                if (BuildConfig.GLINT_TEST && (done == 1 || done % 50 == 0)) android.util.Log.i(TAG, "film details: $done of ${batches.size} requests, answers $statuses")
                // Not this library's way (an old keeper, the address not reaching it): stop, never hammer it.
                if (done >= 8 && (statuses[200] ?: 0) == 0) { tooMany.set(true); pending.forEach { it.cancel(true) }; pending.clear(); break }
                when (status) {
                    200 -> {
                        requests++; bytes += gz?.size ?: 0
                        for (ln in runCatching { linesOf(gz ?: ByteArray(0)) }.getOrDefault(emptyList())) {
                            when (val v = verdict(ln) { id -> packed.facts(id)?.card?.takeIf { it.length == 16 } }) {
                                is Verdict.Base -> {
                                    if (!answered.add(v.id)) continue
                                    val ref = Format2.refOf(v.id) ?: continue
                                    works.add(LibraryImport.workOf(v.card, ref))
                                    namesOf(v.id, ref, v.card).let(names::addAll)
                                    val (plain, ar) = LibraryImport.artOf(v.card)
                                    art.add(ref to plain); art.add("$ref|ar" to ar)
                                    plain.poster?.let(poster)
                                    taken++
                                    if (works.size >= 2000) flush()
                                }
                                is Verdict.Newer -> if (answered.add(v.id)) newer++
                                is Verdict.Gone -> if (answered.add(v.id)) gone++
                                else -> mismatched++
                            }
                        }
                    }
                    429 -> { requests++; tooMany.set(true) }
                    else -> requests++
                }
                progress(done, batches.size)
            }
            flush()
        } finally {
            pool.shutdownNow()
        }
        val unknown = ids.size - answered.size - mismatched
        val r = Result(ids.size, taken, newer, gone, mismatched, unknown.coerceAtLeast(0), requests, bytes, SystemClock.uptimeMillis() - t0, tooMany.get(), statuses.toString())
        Diag.log("library", "film details: $r")
        if (BuildConfig.GLINT_TEST) android.util.Log.i(TAG, "film details: $r")
        return r
    }
}
