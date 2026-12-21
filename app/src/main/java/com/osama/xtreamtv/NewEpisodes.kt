package com.osama.xtreamtv

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * "New episodes of your series" (approved 2026-11-17): the series in My list or in Continue
 * watching that have an episode the user has not seen, newest first. The app looks at the episode
 * lists of those series only (a handful) in the background, at most every [EVERY_MS], and keeps
 * the answer so the Series page shows it at once.
 *
 * New means: an episode that was not in the series' list at the previous look (or, the first time
 * a series is looked at, one the provider added in the last [FIRST_DAYS] days), and that is not
 * watched or started. It stays new for [KEEP_DAYS] days or until it is watched.
 */
object NewEpisodes {

    class Fresh(
        val seriesId: String,
        val name: String,
        val image: String?,
        val episodeId: String,
        val ext: String,
        val season: Int,
        val number: Int?,
        val title: String,
        val count: Int,
        /** When the newest one first appeared (ms). */
        val since: Long,
        /** Every new episode, oldest first (saved with the list; empty when read back). */
        val all: List<Ep> = emptyList(),
        /** The ids of the new episodes the card stands for (as read back by [cached]): what [hide] takes away. */
        val ids: List<String> = emptyList(),
    ) {
        val label get() = "S$season · E${number ?: "?"}"
    }

    class Ep(val id: String, val ext: String, val season: Int, val number: Int?, val title: String)

    private const val EVERY_MS = 2 * 3600_000L
    private const val FIRST_DAYS = 7
    private const val KEEP_DAYS = 14
    /** Series whose episode lists are asked for in one look. Ended series and second copies of a work do not count (17 Dec). */
    private const val MAX_SERIES = 40
    /** After a look where the provider did not answer for some series: the next look comes this soon. */
    private const val RETRY_MS = 20 * 60_000L

    /** Called (on any thread) when a look changed what the rows show: Home redraws its row at once (17 Dec). */
    @Volatile var onChanged: (() -> Unit)? = null

    /** How a look went, for the report: counts only. */
    internal fun lookLine(looked: Int, unanswered: Int, ended: Int, overLimit: Int, withNew: Int): String =
        "new episodes look: $looked series asked, $unanswered not answered, $ended ended (skipped), $overLimit over the limit, $withNew with new episodes"

    /** When the next look may come: at once when nothing answered, soon when some did not, else after the usual wait. */
    internal fun stampFor(now: Long, looked: Int, unanswered: Int, before: Long): Long = when {
        looked > 0 && unanswered == looked -> before
        unanswered > 0 -> now - EVERY_MS + RETRY_MS
        else -> now
    }

    private fun store(context: Context) = Stores.open(context, "new_episodes")

    /**
     * Test builds: show [name]'s episode [season]x[number] as new, so the rows can be seen on a
     * playlist where nothing is new today; [clear] puts the last real look back.
     */
    fun forTests(context: Context, api: XtreamApi, name: String, season: Int, number: Int, clear: Boolean) {
        val pl = Prefs(context).activeId ?: return
        val st = store(context)
        if (clear) { st.edit().remove("list_$pl").remove("at_$pl").apply(); return }
        val all = kotlinx.coroutines.runBlocking { Session.all(api, ContentType.SERIES) }
        fun say(w: String) { android.util.Log.i("GlintData", "new episodes for tests: $w") }
        say("${all.size} series, looking for \"$name\"")
        val hits = all.filter { Versions.shownName(it).equals(name, ignoreCase = true) || it.name.equals(name, ignoreCase = true) }
        val s = hits.firstOrNull { e -> runCatching { kotlinx.coroutines.runBlocking { api.seriesInfo(e.id) } }.getOrNull()?.seasons?.get(season)?.any { it.number == number } == true }
            ?: return say("no entry of \"$name\" with S${season}E$number (${hits.size} entries)")
        val info = runCatching { kotlinx.coroutines.runBlocking { api.seriesInfo(s.id) } }.getOrNull() ?: return say("no answer")
        val e = info.seasons[season]?.firstOrNull { it.number == number } ?: return say("no such episode")
        val a = JSONArray().put(JSONObject().put("sid", s.id).put("name", Versions.shownName(s)).put("image", s.image ?: "").put("ep", e.id)
            .put("ext", e.ext ?: "mp4").put("season", season).put("num", number).put("title", e.title ?: "").put("count", 2).put("since", System.currentTimeMillis() - 86_400_000L))
        st.edit().putString("list_$pl", a.toString()).putLong("at_$pl", System.currentTimeMillis()).apply()
        android.util.Log.i("GlintData", "new episodes for tests: ${Versions.shownName(s)} S${season}E$number")
    }

    // ---- Taken off by hand (Hold OK on Home's row, owner 14 Dec) ----

    private const val HIDDEN_MAX = 400

    private fun hidden(context: Context, pl: String): Set<String> =
        store(context).getString("hidden_$pl", null)?.split(',')?.filter { it.isNotEmpty() }?.toSet().orEmpty()

    /**
     * These new episodes are shown as new no more (the viewer took their card off the row). Only these: an
     * episode that comes later is new again. The newest [HIDDEN_MAX] are remembered.
     */
    fun hide(context: Context, episodeIds: List<String>) {
        val pl = Prefs(context).activeId ?: return
        val now = (hidden(context, pl).toList() - episodeIds.toSet() + episodeIds).takeLast(HIDDEN_MAX)
        store(context).edit().putString("hidden_$pl", now.joinToString(",")).apply()
    }

    /** Undo of [hide]. */
    fun unhide(context: Context, episodeIds: List<String>) {
        val pl = Prefs(context).activeId ?: return
        store(context).edit().putString("hidden_$pl", (hidden(context, pl).toList() - episodeIds.toSet()).joinToString(",")).apply()
    }

    /** What the last look found, for the playlist in use; nothing watched or taken off since. */
    fun cached(context: Context): List<Fresh> {
        val pl = Prefs(context).activeId ?: return emptyList()
        val raw = store(context).getString("list_$pl", null) ?: return emptyList()
        val prefs = Prefs(context)
        val hidden = hidden(context, pl)
        return runCatching {
            val a = JSONArray(raw)
            (0 until a.length()).mapNotNull { i ->
                val o = a.getJSONObject(i)
                fun seen(id: String) = id in hidden || prefs.isWatched("ep_$id") || prefs.position("ep_$id") > 0
                val all = o.optJSONArray("all")
                if (all != null && all.length() > 0) {
                    // The new episodes not seen yet, oldest first: the card plays the first and counts them all.
                    val left = (0 until all.length()).map { all.getJSONObject(it) }.filter { !seen(it.getString("id")) }
                    val e = left.firstOrNull() ?: return@mapNotNull null
                    Fresh(o.getString("sid"), o.getString("name"), o.optString("image").ifEmpty { null }, e.getString("id"), e.optString("ext", "mp4"),
                        e.optInt("season"), e.optInt("num", -1).takeIf { it >= 0 }, e.optString("title"), left.size, o.optLong("since"), ids = left.map { it.getString("id") })
                } else {
                    val ep = o.getString("ep")
                    if (seen(ep)) null
                    else Fresh(o.getString("sid"), o.getString("name"), o.optString("image").ifEmpty { null }, ep, o.optString("ext", "mp4"),
                        o.optInt("season"), o.optInt("num", -1).takeIf { it >= 0 }, o.optString("title"), o.optInt("count", 1), o.optLong("since"), ids = listOf(ep))
                }
            }
        }.getOrDefault(emptyList())
    }

    /** The series to look at, in the order that decides which version of one series counts: watched last first, then My list.
     *  A look asks for [MAX_SERIES] at most: long watched ones give their places to My list's, down to half of them. Plain; unit tested. */
    internal fun followed(watched: List<Prefs.WatchedSeries>, myList: List<Prefs.WatchedSeries>): LinkedHashMap<String, Pair<String, String?>> {
        val out = LinkedHashMap<String, Pair<String, String?>>()
        val seen = watched.sortedByDescending { it.at }.distinctBy { it.seriesId }
        val listed = myList.count { m -> seen.none { it.seriesId == m.seriesId } }
        for (s in seen.take(maxOf(MAX_SERIES / 2, MAX_SERIES - listed)) + myList) out.putIfAbsent(s.seriesId, s.title to s.image)
        return out
    }

    /** Back on Home after watching: another series or version than at the last look is looked at now, in its turn. */
    fun lookIfMoved(context: Context, api: XtreamApi) {
        val app = context.applicationContext
        val prefs = Prefs(app)
        val pl = prefs.activeId ?: return
        val newest = prefs.watchedSeries().firstOrNull()?.seriesId ?: return
        if (store(app).getLong("at_$pl", 0) == 0L || newest == store(app).getString("newest_$pl", "")) return
        Jobs.launch("new episodes look", Jobs.Priority.REST, kotlinx.coroutines.Dispatchers.IO, Jobs.Service.PROVIDER) {
            kotlinx.coroutines.delay(5_000)
            runCatching { refresh(app, api) }
        }
    }

    /**
     * Once per playlist: series finished before Glint kept them ([Prefs.watchedSeries], 21 Dec) come back. They are
     * known from the earlier looks ("known2_<playlist>_<series>") and from the watched marks of their episodes.
     */
    private suspend fun recall(prefs: Prefs, api: XtreamApi, st: android.content.SharedPreferences, pl: String) {
        if (st.getBoolean("recalled_$pl", false)) return
        val refs = Taste.refs(pl)?.refOf ?: return
        val shows = prefs.watchedKeys().mapNotNull { showOf(it) }.toSet()
        val head = "known2_${pl}_"
        val looked = st.all.keys.filter { it.startsWith(head) }.map { it.removePrefix(head) }
        val all = runCatching { Session.all(api, ContentType.SERIES) }.getOrNull()?.takeIf { it.isNotEmpty() } ?: return
        val byId = all.associateBy { it.id }
        val have = (prefs.watchedSeries().map { it.seriesId } + prefs.continueWatching(ContentType.SERIES).mapNotNull { it.seriesId } + prefs.favorites(ContentType.SERIES).map { it.id })
            .mapNotNull { refs["${ContentType.SERIES.name}:$it"] }.toHashSet()
        var back = 0
        for (sid in looked) {
            val ref = refs["${ContentType.SERIES.name}:$sid"] ?: continue
            val item = byId[sid] ?: continue
            if (ref !in shows || !have.add(ref)) continue
            prefs.noteWatchedSeries(Prefs.WatchedSeries(sid, item.name, item.image, 1L))
            back++
        }
        st.edit().putBoolean("recalled_$pl", true).apply()
        Diag.log("lists", "new episodes: $back finished series followed again")
    }

    /** The show of a watched episode's work key: "w:tmdb/show/1399:s2:e6" -> "tmdb/show/1399". Plain; unit tested. */
    internal fun showOf(key: String): String? = Regex("^w:(.+):s\\d+:e\\d+$").find(key)?.groupValues?.get(1)

    /** Looks again when the last look is old enough. Off the screen's thread. */
    suspend fun refresh(context: Context, api: XtreamApi, force: Boolean = false) {
        val prefs = Prefs(context)
        val pl = prefs.activeId ?: return
        val st = store(context)
        val now = System.currentTimeMillis()
        recall(prefs, api, st, pl)
        val watchedList = prefs.watchedSeries()
        // Another version watched since the last look: the row must change to it now, not two hours later (21 Dec).
        val newest = watchedList.firstOrNull()?.seriesId.orEmpty()
        if (!force && now - st.getLong("at_$pl", 0) < EVERY_MS && newest == st.getString("newest_$pl", "")) return
        // The user's series: what is watched (the version watched last first, also when all of it is seen), then My list.
        val watchedHere = watchedList +
            prefs.continueWatching(ContentType.SERIES).mapNotNull { e -> e.seriesId?.let { Prefs.WatchedSeries(it, e.title, e.image, e.updated) } }
        val mine = followed(watchedHere, prefs.favorites(ContentType.SERIES).map { Prefs.WatchedSeries(it.id, it.name, it.image, 0L) })
        val found = ArrayList<Fresh>()
        // One card per series: two entries of one work (an English and a French copy) are one series
        // (owner, 4 Dec: Game of Thrones and Chernobyl each twice on Home).
        val refs = Taste.refs(pl)
        val works = HashSet<String>()
        val watching = watchedHere.map { it.seriesId }.toSet()
        // The last look's cards, kept for a series the provider does not answer for this time (17 Dec: a look
        // while the provider was busy took the card away and waited two hours to look again).
        val last = HashMap<String, JSONObject>()
        runCatching { JSONArray(st.getString("list_$pl", "[]")).let { a -> for (i in 0 until a.length()) a.getJSONObject(i).let { last[it.getString("sid")] = it } } }
        val carried = ArrayList<JSONObject>()
        var looked = 0; var unanswered = 0; var ended = 0; var overLimit = 0
        for ((listed, info) in mine.entries) {
            val work = refs?.refOf?.get("${ContentType.SERIES.name}:$listed")
            if (work != null && !works.add(work)) continue
            // The version the viewer watches (owner, 14 Dec: a series in Turkish and dubbed shows the new episode of
            // the one watched last). Being watched: that entry is the newest of its work in [mine] already. Only in
            // My list: the version chosen on the series' page, when it is still a copy of this work.
            val sid = if (work == null || listed in watching) listed
                else prefs.chosenCopy(StreamItem(ContentType.SERIES, listed, info.first, null, null, null, null, null))
                    ?.takeIf { it != listed && refs?.refOf?.get("${ContentType.SERIES.name}:$it") == work } ?: listed
            // A series that has ended has no new episodes (owner, 4 Dec): what the provider adds to it is an upload.
            if (work != null && Ratings.db.workStatus(work).let { it == "Ended" || it == "Canceled" }) { ended++; continue }
            if (looked >= MAX_SERIES) { overLimit++; last[sid]?.let { carried += it }; continue }
            looked++
            // Background work: it waits for the screen at the provider's door (ProviderGate).
            val series = runCatching { kotlinx.coroutines.withContext(ProviderGate.Background) { api.seriesInfo(sid) } }.getOrNull()
            if (series == null) { unanswered++; last[sid]?.let { carried += it }; continue }
            WorkKeys.rememberEpisodes(sid, series.seasons)
            // Each episode once, known by its season and number, not by the provider's id: a provider that
            // uploads a series again gives every episode a new id (owner, 4 Dec: "299 new episodes" of a
            // series with 73), and a series listing each episode in two languages has it twice.
            val episodes = series.seasons.values.flatten().distinctBy { place(it) }
            if (episodes.isEmpty()) continue
            val key = "${pl}_$sid"
            val knownRaw = st.getString("known2_$key", null)
            val known = knownRaw?.split(',')?.toHashSet()
            val first = runCatching { JSONObject(st.getString("first2_$key", "{}") ?: "{}") }.getOrDefault(JSONObject())
            val before = first.keys().asSequence().associateWith { first.optLong(it) }
            val after = reupload(firstSeen(episodes.map { place(it) to it.added }, known, before, now), before, episodes.associate { place(it) to it.season })
            for (k in before.keys) if (k !in after) first.remove(k)
            for ((k, at) in after) first.put(k, at)
            st.edit().putString("known2_$key", episodes.joinToString(",") { place(it) }).putString("first2_$key", first.toString())
                .remove("known_$key").remove("first_$key").apply()
            val fresh = episodes.filter { first.has(place(it)) && !prefs.isWatched("ep_${it.id}") && prefs.position("ep_${it.id}") <= 0 }
            if (fresh.isEmpty()) continue
            // OK plays the oldest new episode, and the card stays until every new one is seen (review
            // 24 Nov, approved: "2 new episodes" played the newest and skipped the one before it).
            val inOrder = fresh.sortedWith(compareBy<Episode>({ it.season }, { it.number ?: 0 }))
            val oldest = inOrder.first()
            found += Fresh(sid, info.first, series.cover ?: info.second, oldest.id, oldest.ext, oldest.season, oldest.number, oldest.title,
                fresh.size, fresh.maxOf { first.optLong(place(it)) }, inOrder.map { Ep(it.id, it.ext, it.season, it.number, it.title) })
        }
        found.sortByDescending { it.since }
        val a = JSONArray()
        for (f in found) a.put(JSONObject().put("sid", f.seriesId).put("name", f.name).put("image", f.image ?: "").put("ep", f.episodeId)
            .put("ext", f.ext).put("season", f.season).put("num", f.number ?: -1).put("title", f.title).put("count", f.count).put("since", f.since)
            .put("all", JSONArray().apply { f.all.forEach { e -> put(JSONObject().put("id", e.id).put("ext", e.ext).put("season", e.season).put("num", e.number ?: -1).put("title", e.title)) } }))
        for (o in carried) a.put(o)
        val text = a.toString()
        val changed = text != st.getString("list_$pl", null)
        st.edit().putString("list_$pl", text).putLong("at_$pl", stampFor(now, looked, unanswered, st.getLong("at_$pl", 0)))
            .putString("newest_$pl", newest).apply()
        android.util.Log.i("GlintSpeed", "new episodes: ${found.size} of ${mine.size} series")
        Diag.log("lists", lookLine(looked, unanswered, ended, overLimit, found.size))
        if (changed) runCatching { onChanged?.invoke() }
    }

    /**
     * When each new episode first appeared (ms): [episodes] are (id, added by the provider in seconds), [known] the ids
     * of the last look (null: the series is looked at for the first time), [before] what was noted until now.
     */
    internal fun firstSeen(episodes: List<Pair<String, Long>>, known: Set<String>?, before: Map<String, Long>, now: Long): Map<String, Long> {
        val out = HashMap(before)
        for ((id, added) in episodes) {
            if (id in out) continue
            // The first look at this series: only what the provider added lately.
            if (known == null) { if (added > 0 && now - added * 1000 < FIRST_DAYS * 86_400_000L) out[id] = added * 1000 }
            else if (id !in known) out[id] = now
        }
        // Forget what is old.
        return out.filterValues { now - it <= KEEP_DAYS * 86_400_000L }
    }

    /** An episode's place in its series: "s1e2" (its id when it has no number). */
    private fun place(e: Episode): String = e.number?.let { "s${e.season}e$it" } ?: e.id

    /**
     * Newly noted episodes in more than one season at once are the provider uploading the series again,
     * not new episodes (a real new season comes as one season): they are not new; so is more than half the series at once. [found] is [firstSeen]'s
     * answer, [before] what was noted until now, [seasonOf] each episode's season.
     */
    internal fun reupload(found: Map<String, Long>, before: Map<String, Long>, seasonOf: Map<String, Int>): Map<String, Long> {
        // More than half of the whole series new at once is an upload too (owner, 4 Dec: "72 new episodes" of
        // a series with 73, all in one list): nothing of it is new, also what an earlier look noted.
        if (found.size > 3 && found.size * 2 > seasonOf.size) return emptyMap()
        val added = found.keys - before.keys
        val seasons = added.mapNotNull { seasonOf[it] }.toSet()
        return if (seasons.size > 1) found - added else found
    }

    /** "New today", "New yesterday", "New this week", else the day. */
    fun whenText(since: Long): String {
        val days = ((System.currentTimeMillis() - since) / 86_400_000L).toInt()
        return when {
            days <= 0 -> "New today"
            days == 1 -> "New yesterday"
            days < 7 -> "New this week"
            else -> "New " + java.text.SimpleDateFormat("d MMM", java.util.Locale.getDefault()).format(java.util.Date(since))
        }
    }
}
