package com.osama.xtreamtv

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.zip.GZIPInputStream

/**
 * The family library's title details (plan: side-session notes library-title-details-plan.md, reviewed by the main
 * session 27 Nov): a title page on a TV without its own TMDB key gets the full story, cast, directors, trailers,
 * More like this and the season lists from the library, as a TV with keys gets them from TMDB.
 *
 * Only the small group file of the opened title is fetched (pages/m/<n mod 4096>, pages/s/<n mod 2048>,
 * seasons/<n mod 2048>; ~22 titles a file). Each file is checked against the library's check list (groups index:
 * size + SHA-256; its own check sits in the signed manifest), so nothing unchecked reaches a page. Files are kept in
 * library-files/pages-cache/v<version>, at most 30 MB (10 MB when the TV has under 500 MB free), oldest used first.
 * The pages keep TMDB's field names: the app's own TMDB readers read them (TitleExtras.parse / parseSeason).
 * Never on the screen thread. Logs counts only.
 */
object LibraryPages {
    private const val MOVIE_GROUPS = 4096
    private const val SHOW_GROUPS = 2048
    private const val SEASON_GROUPS = 2048
    private const val CACHE_MAX = 30L * 1_048_576
    private const val CACHE_LOW = 10L * 1_048_576
    private const val LOW_FREE = 500L * 1_048_576
    private const val FILE_MAX = 5L * 1_048_576

    @Volatile private var index: Pair<Int, Map<String, Pair<Long, String>>>? = null

    /** The group file of [ref] ("tmdb/movie/603" -> "pages/m/603.jsonl.gz"). Plain; unit tested. */
    fun pagePath(ref: String): String? {
        val n = ref.substringAfterLast('/').toLongOrNull() ?: return null
        return when {
            ref.startsWith("tmdb/movie/") -> "pages/m/${n % MOVIE_GROUPS}.jsonl.gz"
            ref.startsWith("tmdb/show/") -> "pages/s/${n % SHOW_GROUPS}.jsonl.gz"
            else -> null
        }
    }

    fun seasonPath(ref: String): String? {
        if (!ref.startsWith("tmdb/show/")) return null
        val n = ref.substringAfterLast('/').toLongOrNull() ?: return null
        return "seasons/${n % SEASON_GROUPS}.jsonl.gz"
    }

    /** The library id of [ref] as the group files write it ("m603", "s1399"). */
    fun idOf(ref: String): String? = when {
        ref.startsWith("tmdb/movie/") -> "m" + ref.substringAfterLast('/')
        ref.startsWith("tmdb/show/") -> "s" + ref.substringAfterLast('/')
        else -> null
    }

    /** The line of [id] in a group file's text, or null (plain; unit tested): a line of another id never counts. */
    fun lineOf(lines: Sequence<String>, id: String): JSONObject? {
        val head = "{\"id\":\"$id\""
        for (ln in lines) {
            if (!ln.startsWith(head)) continue
            val o = runCatching { JSONObject(ln) }.getOrNull() ?: continue
            if (o.optString("id") == id) return o
        }
        return null
    }

    /** The check list's lines "path \t size \t sha256" (plain; unit tested). */
    fun parseIndex(text: String): Map<String, Pair<Long, String>> {
        val out = HashMap<String, Pair<Long, String>>()
        for (ln in text.lineSequence()) {
            val p = ln.split('\t')
            if (p.size != 3) continue
            val size = p[1].toLongOrNull() ?: continue
            if (p[2].length != 64 || !LibraryFetch.safePath(p[0])) continue
            out[p[0]] = size to p[2].lowercase()
        }
        return out
    }

    private fun prefs(c: Context) = c.getSharedPreferences("library", Context.MODE_PRIVATE)

    /** This TV takes title details: a family code and a library taken in. */
    fun available(c: Context): Boolean = LibraryCode.saved(c) != null && prefs(c).getInt("version", 0) > 0

    private fun gz(f: File): String = GZIPInputStream(f.inputStream().buffered(64 * 1024)).bufferedReader(Charsets.UTF_8).use { it.readText() }
    /** One title's line from a group file, read line by line (review 28 Nov: a big season file never whole in memory). */
    private fun lineIn(f: File, id: String): JSONObject? = GZIPInputStream(f.inputStream().buffered(64 * 1024)).bufferedReader(Charsets.UTF_8).useLines { lineOf(it, id) }

    /** The check list of the TV's library version: kept on the TV, fetched once (through the signed manifest). */
    @Volatile private var otherLibraryAt = 0L

    @Synchronized private fun index(app: Context): Map<String, Pair<Long, String>>? {
        val version = prefs(app).getInt("version", 0)
        index?.let { (v, m) -> if (v == version) return m }
        // R10: the address holds another library than the TV's: asked again after an hour, not on every page.
        if (System.currentTimeMillis() - otherLibraryAt < 3_600_000L) return null
        val code = LibraryCode.saved(app) ?: return null
        val server = LibraryCode.server(app)
        val m = LibraryFetch.manifest(server, code, version, prefs(app).getString("folder", null))
        if (m.version != version) { otherLibraryAt = System.currentTimeMillis(); return null }   // another library than the one taken in: no details until it is
        val name = m.groupsIndex ?: return null
        val (size, sha) = m.sizes[name] ?: return null
        val out = File(LibraryFetch.dir(app.filesDir), name)
        LibraryFetch.dailyPart(server, code, LibraryFetch.DailyPart(name, size, sha, 0), out, { false }, { false })
        val map = parseIndex(gz(out))
        index = version to map
        return map
    }

    private fun cacheDir(app: Context) = File(LibraryFetch.dir(app.filesDir), "pages-cache/v" + prefs(app).getInt("version", 0))

    /** One group file, checked against the list: kept, or fetched and checked. Null when not listed or not fetched. */
    private fun group(app: Context, path: String): File? {
        val idx = index(app) ?: return null
        val (size, sha) = idx[path] ?: return null
        if (size > FILE_MAX) return null
        val out = File(cacheDir(app), path)
        if (!(out.isFile && out.length() == size)) {
            LibraryFetch.dailyPart(LibraryCode.server(app), LibraryCode.saved(app) ?: return null, LibraryFetch.DailyPart(path, size, sha, 0), out, { false }, { false })
            trim(app)
        }
        out.setLastModified(System.currentTimeMillis())   // the oldest used go first
        return out
    }

    /** The kept files stay under 30 MB (10 MB on a nearly full TV); other library versions' files go. */
    private fun trim(app: Context) {
        val root = File(LibraryFetch.dir(app.filesDir), "pages-cache")
        val mine = cacheDir(app)
        root.listFiles()?.forEach { if (it != mine) it.deleteRecursively() }
        val max = if (LibraryFetch.dir(app.filesDir).usableSpace < LOW_FREE) CACHE_LOW else CACHE_MAX
        val files = mine.walkTopDown().filter { it.isFile && !it.name.endsWith(".part") }.sortedBy { it.lastModified() }.toMutableList()
        var total = files.sumOf { it.length() }
        while (total > max && files.isNotEmpty()) { val f = files.removeAt(0); total -= f.length(); f.delete() }
    }

    /**
     * A fresh row from the keeper (overlay), checked (plain; unit tested): signed by a DAILY key over the gzip body,
     * a whole gzip, JSON whose "id" is [id] (and whose "season" is [season] when asked). Null otherwise.
     */
    fun overlayRow(body: ByteArray?, sig: ByteArray?, id: String, season: Int? = null, keys: List<String> = LibraryFetch.DAILY_KEYS): JSONObject? {
        if (body == null || sig == null || body.size > FILE_MAX) return null
        if (!LibraryFetch.signedByKeeper(body, sig, keys)) return null
        val o = runCatching { JSONObject(GZIPInputStream(body.inputStream()).bufferedReader(Charsets.UTF_8).use { it.readText() }) }.getOrNull() ?: return null
        if (o.optString("id") != id) return null
        if (season != null && o.optInt("season", -1) != season) return null
        return o
    }

    /** The keeper's fresh row for [path] ("details/m603", "details/s1399/season/2"), checked; null on a 404 or a bad answer. */
    private fun overlay(app: Context, path: String, id: String, season: Int?, ask: Boolean = false): JSONObject? {
        val code = LibraryCode.saved(app) ?: return null
        val (status, body, sig) = LibraryFetch.details(LibraryCode.server(app), code, path + if (ask) "?ask=1" else "")
        if (status != 200) return null
        return overlayRow(body, sig, id, season).also { if (it == null) Diag.log("library", "title details: a fresh row failed its check") }
    }

    /**
     * The title's page (TMDB's answer, trimmed; same field names), or null. Off the screen thread. The keeper's fresh
     * row first (refreshed titles); else the uploaded group file (checked by the signed list); a title in neither:
     * the keeper asks TMDB once and keeps it (main session's review, 27 Nov).
     */
    // R8 (review 28 Nov): a title page asks for its page up to three times (extras, story, recommendations): the
    // answer (also "none") is kept 10 minutes for the last 16 titles.
    private class Kept(val at: Long, val page: JSONObject?)
    private val kept = object : LinkedHashMap<String, Kept>(16, 0.75f, true) { override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Kept>?) = size > 16 }

    fun page(app: Context, ref: String): JSONObject? {
        val key = ref + "|" + prefs(app).getInt("version", 0)
        synchronized(kept) { kept[key]?.takeIf { System.currentTimeMillis() - it.at < 600_000L }?.let { return it.page } }
        val p = pageNow(app, ref)
        synchronized(kept) { kept[key] = Kept(System.currentTimeMillis(), p) }
        return p
    }

    private fun pageNow(app: Context, ref: String): JSONObject? = runCatching {
        if (!available(app)) return null
        val id = idOf(ref) ?: return null
        overlay(app, "details/$id", id, null)?.optJSONObject("page")?.let { return it }
        val path = pagePath(ref) ?: return null
        group(app, path)?.let { f -> lineIn(f, id)?.optJSONObject("page")?.let { return it } }
        overlay(app, "details/$id", id, null, ask = true)?.optJSONObject("page")
    }.onFailure { Diag.log("library", "title details: ${it.javaClass.simpleName}") }.getOrNull()

    /** One season of a series as TMDB's season answer ({"episodes":[...]}), or null. Off the screen thread. */
    fun season(app: Context, ref: String, season: Int): String? = runCatching {
        if (!available(app)) return null
        val id = idOf(ref) ?: return null
        overlay(app, "details/$id/season/$season", id, season)?.optJSONArray("episodes")?.let { return JSONObject().put("episodes", it).toString() }
        val path = seasonPath(ref) ?: return null
        var line = group(app, path)?.let { lineIn(it, id) }
            ?: return overlay(app, "details/$id/season/$season", id, season, ask = true)?.optJSONArray("episodes")?.let { JSONObject().put("episodes", it).toString() }
        // A series over 1 MB has its own file; its line in the group only says where.
        line.optString("big").takeIf { it.startsWith("seasons/big/") }?.let { big -> line = group(app, big)?.let { lineIn(it, id) } ?: return null }
        val eps = line.optJSONObject("seasons")?.optJSONObject(season.toString())?.optJSONArray("episodes") ?: return null
        JSONObject().put("episodes", eps).toString()
    }.onFailure { Diag.log("library", "season details: ${it.javaClass.simpleName}") }.getOrNull()

    /**
     * The page's story in the language the title page wants (plain; unit tested): Arabic when [arabic] and the page
     * has an Arabic one, else English (the pages keep Arabic and English stories only: main's review, 27 Nov).
     */
    fun story(page: JSONObject, arabic: Boolean): String? {
        fun of(lang: String): String? {
            val a = page.optJSONObject("translations")?.optJSONArray("translations") ?: return null
            for (i in 0 until a.length()) {
                val t = a.optJSONObject(i) ?: continue
                if (t.optString("iso_639_1") == lang) return t.optJSONObject("data")?.optString("overview")?.trim()?.takeIf { it.length > 20 }
            }
            return null
        }
        return (if (arabic) of("ar") else null) ?: page.optString("overview").trim().takeIf { it.length > 20 } ?: of("en")
    }

    /** The page's More like this as TMDB's recommendations answer ({"results":[...]}). Plain. */
    fun recommendations(page: JSONObject): String =
        JSONObject().put("results", page.optJSONObject("recommendations")?.optJSONArray("results") ?: JSONArray()).toString()
}
