package com.osama.xtreamtv

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * The saved pages (step 3 piece 4, 25 Dec 2026): what the Movies page, the Series page and Search's first page showed
 * last time, per playlist, so the next opening draws at once (as Home does: [HomeSnapshot]). The whole list is read
 * and sorted behind it, and the page then changes in place. A few hundred cards, never the whole list.
 */
object PageSnapshot {

    data class Tile(val name: String, val sub: String, val item: StreamItem, val open: String, val faces: List<StreamItem>)

    class Row(
        val key: String, val name: String, val count: Int, val more: String?, val note: String?, val kind: Int,
        val items: List<StreamItem>, val tiles: List<Tile>,
    )

    /** One line of the categories panel. */
    data class Choice(val id: String, val name: String, val count: Int)

    /**
     * [guard]: what the pictures and rows depend on besides the lists (the posters setting); another one now and the
     * page is not used. [mine]: the favourites it was made with. [count]: how many titles the kind had.
     */
    class Page(val guard: String, val mine: Int, val count: Int, val rows: List<Row>, val choices: List<Choice>)

    /** A genre tile of Search's first page. */
    data class Genre(val name: String, val films: Int, val series: Int, val posters: List<String>)
    class Browse(val genres: List<Genre>, val channels: Int)

    /** Cards of one row and tiles of one row that are saved: more than a screen or two is never seen in the first seconds. */
    internal const val ROW_MAX = 30

    private const val FORMAT = 1
    private val lock = Any()
    private val cached = HashMap<String, Page>()
    /** What was last written to each file: the same page is not written again. */
    private val written = HashMap<String, Int>()

    private fun file(context: Context, pl: String, what: String) = File(context.filesDir, "page_${what}_${pl.filter { it.isLetterOrDigit() }}.json")

    // ---- Movies and Series ----

    fun save(context: Context, pl: String, type: ContentType, page: Page) = write(file(context, pl, type.name), encode(page).toString()).also {
        synchronized(lock) { cached.remove("${type.name}:$pl") }
    }

    /** The saved page, or null: none yet, or made under another [guard]. Off the screen's thread. */
    fun load(context: Context, pl: String, type: ContentType, guard: String): Page? {
        val key = "${type.name}:$pl"
        val page = synchronized(lock) {
            cached[key] ?: read(file(context, pl, type.name))?.let(::decode)?.also { cached[key] = it }
        }
        return page?.takeIf { it.guard == guard && it.rows.isNotEmpty() }
    }

    /** The page itself is in memory now: its saved copy is not needed there too. */
    fun release(type: ContentType? = null) = synchronized(lock) { if (type == null) cached.clear() else cached.keys.removeAll { it.startsWith("${type.name}:") } }

    fun forget(context: Context, pl: String) {
        release()
        for (what in listOf(ContentType.MOVIE.name, ContentType.SERIES.name, "SEARCH")) file(context, pl, what).let { synchronized(lock) { written.remove(it.path) }; it.delete() }
    }

    internal fun encode(p: Page): JSONObject = JSONObject().put("format", FORMAT).put("guard", p.guard).put("mine", p.mine).put("count", p.count)
        .put("rows", JSONArray().apply {
            for (r in p.rows) put(JSONObject().put("key", r.key).put("name", r.name).put("count", r.count).put("more", r.more).put("note", r.note).put("kind", r.kind)
                .put("items", cards(r.items.take(ROW_MAX)))
                .put("tiles", JSONArray().apply {
                    for (t in r.tiles.take(ROW_MAX)) put(JSONObject().put("name", t.name).put("sub", t.sub).put("item", HomeSnapshot.enc(t.item)).put("open", t.open).put("faces", cards(t.faces)))
                }))
        })
        .put("choices", JSONArray().apply { for (c in p.choices) put(JSONObject().put("id", c.id).put("name", c.name).put("count", c.count)) })

    internal fun decode(o: JSONObject): Page? = if (o.optInt("format") != FORMAT) null else Page(
        o.optString("guard"), o.optInt("mine"), o.optInt("count"),
        objects(o, "rows").mapNotNull { r ->
            Row(text(r, "key") ?: return@mapNotNull null, r.optString("name"), r.optInt("count"), text(r, "more"), text(r, "note"), r.optInt("kind"),
                objects(r, "items").mapNotNull(HomeSnapshot::get),
                objects(r, "tiles").mapNotNull { t ->
                    val item = t.optJSONObject("item")?.let(HomeSnapshot::get) ?: return@mapNotNull null
                    Tile(t.optString("name"), t.optString("sub"), item, t.optString("open"), objects(t, "faces").mapNotNull(HomeSnapshot::get))
                }).takeIf { it.items.isNotEmpty() || it.tiles.isNotEmpty() }
        },
        objects(o, "choices").map { Choice(it.optString("id"), it.optString("name"), it.optInt("count")) },
    )

    // ---- Search ----

    fun saveBrowse(context: Context, pl: String, b: Browse) = write(file(context, pl, "SEARCH"), encode(b).toString())
    fun browse(context: Context, pl: String): Browse? = read(file(context, pl, "SEARCH"))?.let(::decodeBrowse)?.takeIf { it.genres.isNotEmpty() }

    internal fun encode(b: Browse): JSONObject = JSONObject().put("format", FORMAT).put("channels", b.channels).put("genres", JSONArray().apply {
        for (g in b.genres) put(JSONObject().put("name", g.name).put("films", g.films).put("series", g.series).put("posters", JSONArray(g.posters)))
    })

    internal fun decodeBrowse(o: JSONObject): Browse? = if (o.optInt("format") != FORMAT) null else Browse(
        objects(o, "genres").map { g -> Genre(g.optString("name"), g.optInt("films"), g.optInt("series"), g.optJSONArray("posters")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()) },
        o.optInt("channels"),
    )

    // ---- Files ----

    private fun cards(list: List<StreamItem>) = JSONArray().apply { list.forEach { put(HomeSnapshot.enc(it)) } }
    private fun objects(o: JSONObject, name: String): List<JSONObject> = o.optJSONArray(name)?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }.orEmpty()
    private fun text(o: JSONObject, name: String) = o.optString(name).takeIf { it.isNotEmpty() && it != "null" }

    private fun read(f: File): JSONObject? = runCatching { if (f.exists()) JSONObject(f.readText()) else null }.getOrNull()

    private fun write(f: File, text: String) {
        synchronized(lock) {
            if (written[f.path] == text.hashCode() && f.exists()) return
            runCatching {
                val tmp = File(f.path + ".tmp")
                tmp.writeText(text)
                // (Windows, where the unit tests also run, does not rename over a file.)
                if (tmp.renameTo(f) || (f.delete() && tmp.renameTo(f))) written[f.path] = text.hashCode()
            }.onFailure { android.util.Log.w("PageSnapshot", "not saved", it) }
        }
    }
}
