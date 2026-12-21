package com.osama.xtreamtv

import android.net.Uri
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
import java.io.IOException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

const val USER_AGENT = "XtreamTvPlayer/1.0 (Linux; Android TV) ExoPlayerLib"

enum class ContentType { LIVE, MOVIE, SERIES }

data class Account(val base: String, val username: String, val password: String)

data class Category(val id: String, val name: String)

/**
 * Memory (5 Dec): repeated texts of the title lists and the library are kept once and shared.
 * Test builds can switch it off to measure what it costs at a start on the TV:
 * `adb shell setprop debug.glint.noshare 1` (then start the app again; `setprop debug.glint.noshare 0` to undo).
 */
internal object TextShare {
    val on: Boolean = !BuildConfig.GLINT_TEST || runCatching {
        Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, "debug.glint.noshare") != "1"
    }.getOrDefault(true)
    init { if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintSpeed", "text sharing ${if (on) "on" else "off"}") }

    /*
     * The app's own table, not String.intern(): on the TV (build 338, 5 Dec) intern() made reading the
     * 48,500 saved scores 3 s longer (10 s against 7 s). Emptied when the TV is short of memory
     * ([clear]); texts still in use stay where they are.
     */
    private val pool = java.util.concurrent.ConcurrentHashMap<String, String>(1 shl 16)
    fun one(s: String): String = if (!on) s else pool.putIfAbsent(s, s) ?: s
    fun clear() = pool.clear()
}

/** This text kept once for the whole app (see [TextShare]). */
internal fun String.shared(): String = TextShare.one(this)

data class StreamItem(
    val type: ContentType,
    val id: String,
    val name: String,
    val image: String?,
    val categoryId: String?,
    val ext: String?,
    val num: String?,
    val rating: String?,
    /** Extra line shown instead of the rating, e.g. resume progress. */
    val note: String? = null,
    /** Live channels: days of catch-up (tv_archive) the server keeps; 0 = none. */
    val archiveDays: Int = 0,
    /** Movies/series: when the provider added it (unix seconds), for "Recently added". */
    val added: Long = 0,
    /** Every category the item is in (newer panels list several in "category_ids"). */
    val categoryIds: List<String> = listOfNotNull(categoryId),
    /** Shown in the info strip under the poster grid when the list provides them. */
    val genre: String? = null,
    val year: String? = null,
    val plot: String? = null,
    /** Continue watching: how far in (0..1), shown as a bar on the poster; -1 = no bar. */
    val progress: Float = -1f,
    /** The title's TMDB id, when the list gives it (ratings, 1.1E). */
    val tmdb: String? = null,
    /** Continue watching: the id whose scores the card shows (the movie, or the episode's series). */
    val ratingId: String? = null,
    /** Live channels: the provider's guide id (`epg_channel_id`), shared by a channel's copies (LIVE-DATA.md row 1). */
    val epgId: String? = null,
)

data class UserInfo(
    val auth: Boolean,
    val status: String?,
    val expDate: Long?,
    val maxConnections: String?,
    val activeCons: String?,
    val formats: List<String>,
)

data class EpgEntry(val title: String, val description: String, val start: Long?, val end: Long?)

/** One programme in the full guide. [startText] is the server-local "yyyy-MM-dd HH:mm:ss". */
data class GuideEntry(
    val title: String,
    val description: String,
    val start: Long,
    val end: Long,
    val startText: String?,
    val hasArchive: Boolean,
) {
}

data class VodInfo(
    val name: String?,
    val plot: String?,
    val rating: String?,
    val genre: String?,
    val releaseDate: String?,
    val duration: String?,
    val director: String?,
    val cast: String?,
    val cover: String?,
    val ext: String?,
    /** YouTube video id, when the provider has one. */
    val trailer: String? = null,
    val tmdb: String? = null,
    val imdb: String? = null,
    /** The original title ("o_name"), when the panel gives it. */
    val originalName: String? = null,
    /** The picture's height, when the panel says it ("video": {"height": 1080}); 0 otherwise. */
    val height: Int = 0,
    /** The sound's language by name ("English"), when the panel says it ("audio": {"tags": {"language": "eng"}}). */
    val sound: String? = null,
)

data class Episode(
    val id: String,
    val title: String,
    val season: Int,
    val number: Int?,
    val ext: String,
    val plot: String?,
    val duration: String?,
    /** The episode's own still (wide), when the provider has one. */
    val image: String? = null,
    /** The picture's height, when the panel says it; 0 otherwise. */
    val height: Int = 0,
    /** When the provider added it (unix seconds); 0 when not said. */
    val added: Long = 0,
    /** The sound's language by name ("English"), when the panel says it for this episode. */
    val sound: String? = null,
)

data class SeriesInfo(
    val plot: String?,
    val genre: String?,
    val rating: String?,
    val releaseDate: String?,
    val cover: String?,
    val seasons: Map<Int, List<Episode>>,
    val cast: String? = null,
    val trailer: String? = null,
    val tmdb: String? = null,
    val imdb: String? = null,
)

data class ServerInput(val base: String, val username: String?, val password: String?)

/** Defensive JSON readers: values may be strings, numbers, empty or null. */
internal fun JSONObject.str(key: String): String? {
    if (!has(key) || isNull(key)) return null
    val text = opt(key)?.toString()?.trim() ?: return null
    return if (text.isEmpty() || text == "null") null else text
}

internal fun JSONObject.int(key: String): Int? = str(key)?.toDoubleOrNull()?.toInt()

internal fun JSONObject.long(key: String): Long? = str(key)?.toDoubleOrNull()?.toLong()

/** "category_id" plus any extra ids in "category_ids" (as numbers or strings). */
internal fun JSONObject.categoryIds(): List<String> {
    val ids = LinkedHashSet<String>()
    str("category_id")?.let { ids.add(it) }
    optJSONArray("category_ids")?.let { arr ->
        for (i in 0 until arr.length()) arr.opt(i)?.toString()?.trim()?.takeIf { it.isNotEmpty() && it != "null" }?.let { ids.add(it) }
    }
    return ids.toList()
}

/** A TMDB id ("12345"), or null for the "0" and "" panels send when they have none. */
internal fun JSONObject.tmdbId(vararg keys: String): String? =
    keys.firstNotNullOfOrNull { k -> str(k)?.takeIf { v -> v.all(Char::isDigit) && v.trimStart('0').isNotEmpty() } }

/**
 * The TMDB id hidden in a backdrop picture's file name: panels name TMDB backdrops "95171_tv_backdrop_0.jpg"
 * (checked on the owner's playlist 2026-11-06: the number is the series' TMDB id, Arabic ones too).
 */
internal fun JSONObject.backdropTmdb(kind: String): String? {
    if (!has("backdrop_path") && !has("backdrop")) return null
    val text = listOf("backdrop_path", "backdrop").joinToString(" ") { opt(it)?.toString() ?: "" }
    // The first one of this kind (the pattern is made once, not for every title of a list).
    return BACKDROP_ID.findAll(text).firstOrNull { it.groupValues[2] == kind }?.groupValues?.get(1)
}

private val BACKDROP_ID = Regex("(\\d{2,9})_([a-z]+)_backdrop")
private val YEAR = Regex("(19|20)\\d{2}")

/** The fields of a title in the whole lists that the app reads (see parseItem); the others are not kept. */
private val LIST_KEYS = setOf(
    "stream_id", "series_id", "name", "stream_icon", "cover", "category_id", "category_ids", "container_extension", "num",
    "rating", "tv_archive", "tv_archive_duration", "added", "last_modified", "genre", "year", "releasedate", "release_date",
    "releaseDate", "plot", "tmdb", "tmdb_id", "backdrop_path", "backdrop",
)

/** An IMDb id ("tt1234567"), or null. */
internal fun JSONObject.imdbId(vararg keys: String): String? =
    keys.firstNotNullOfOrNull { k -> str(k)?.let { Regex("tt\\d{5,10}").find(it)?.value } }

/** Panels send "0" for unrated items (treated as no rating) and values like "7.491" (shown as "7.5"). */
internal fun JSONObject.rating(key: String): String? {
    val raw = str(key) ?: return null
    val value = raw.toDoubleOrNull() ?: return raw
    if (value <= 0.0) return null
    val rounded = Math.round(value * 10) / 10.0
    return if (rounded % 1.0 == 0.0) rounded.toInt().toString() else rounded.toString()
}

/**
 * Accepts "host:port", with or without scheme/trailing slash, or a pasted
 * get.php / player_api.php link carrying username and password.
 */
fun parseServerInput(raw: String): ServerInput? {
    var text = raw.trim()
    if (text.isEmpty()) return null
    if (!text.contains("://")) text = "http://$text"
    val uri = Uri.parse(text)
    val host = uri.host ?: return null
    val scheme = uri.scheme ?: "http"
    val port = if (uri.port > 0) ":${uri.port}" else ""
    var path = uri.path ?: ""
    if (path.endsWith(".php")) path = path.substringBeforeLast('/')
    path = path.trimEnd('/')
    val user = try { uri.getQueryParameter("username") } catch (e: Exception) { null }
    val pass = try { uri.getQueryParameter("password") } catch (e: Exception) { null }
    return ServerInput("$scheme://$host$port$path", user, pass)
}

/** What a stream URL really returns: status, content type and the first bytes. */
data class StreamProbe(val code: Int, val contentType: String?, val head: String) {
    val isHls: Boolean
        get() = head.trimStart('\uFEFF', ' ', '\r', '\n').startsWith("#EXTM3U") ||
            contentType?.contains("mpegurl", ignoreCase = true) == true
    val isHtml: Boolean
        get() = contentType?.contains("html", ignoreCase = true) == true || head.trimStart().startsWith("<")

    /** Safe to log: URLs (which carry credentials) are removed. */
    fun summary(): String {
        val start = head.take(60).replace(Regex("https?://\\S+"), "<url>").replace(Regex("\\s+"), " ")
        return "HTTP $code, type=$contentType, starts=\"$start\""
    }
}

/** Same connection rules as the player (IPv4 first, redirects followed). */
suspend fun probeStream(start: String): StreamProbe? = withContext(Dispatchers.IO) {
    try {
        val request = okhttp3.Request.Builder().url(start).header("User-Agent", USER_AGENT).build()
        PlaybackTuning.probeClient.newCall(request).execute().use { r ->
            val bytes = ByteArray(512)
            val n = r.body?.byteStream()?.read(bytes)?.coerceAtLeast(0) ?: 0
            val head = String(bytes, 0, n, Charsets.ISO_8859_1).map { c -> if (c.code in 32..126 || c == '\n' || c == '\r') c else '.' }.joinToString("")
            StreamProbe(r.code, r.header("Content-Type"), head)
        }
    } catch (e: Exception) {
        null
    }
}

/**
 * [cacheDir]: where category and stream lists are kept between app launches so screens open
 * instantly; they are refreshed from the server after [LIST_CACHE_MS] (or with refreshLists()).
 */
class XtreamApi(val account: Account, private val cacheDir: File? = null) {

    companion object {
        /** [listsSavedAt]'s last look: the account's folder, when, and the answer. */
        @Volatile private var savedAtSeen: Triple<String, Long, Long>? = null

        /**
         * A saved list younger than this is used as it is. An older one is still shown at once, and a
         * newer copy is fetched behind it; when that copy differs, [onListChanged] says so and the
         * screens take it (TV, 2026-11-12: a list fetched "for next time" left a new episode unseen
         * for a day).
         */
        private const val LIST_CACHE_MS = 3 * 60 * 60 * 1000L
        /** Lists being refreshed in the background (cache file names). */
        private val refreshing = HashSet<String>()
        /** A list is being read again behind the screen (the fill's minutes read waits meanwhile). */
        fun refreshingLists(): Boolean = synchronized(refreshing) { refreshing.isNotEmpty() }
        /** One background refresh at a time: two big answers held together are heavy for a small TV. */
        private val refreshLock = kotlinx.coroutines.sync.Mutex()
        /** After a failed refresh (the internet is often not ready when the TV wakes): wait, then try again. */
        private val RETRY_AFTER_MS = longArrayOf(15_000, 45_000, 120_000)
        /** A saved list was replaced by a different one from the server: (api, action). Any thread. */
        @Volatile var onListChanged: ((XtreamApi, String) -> Unit)? = null

        /**
         * How a whole list is coming along, for "Getting Home ready": (action, "download" with bytes so
         * far or "read" with titles so far, and the share done 0..1, or -1 when unknown). Any thread.
         */
        @Volatile var listProgress: ((String, String, Long, Float) -> Unit)? = null
        private val backgroundScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)
        private val CACHED_ACTIONS = setOf(
            "get_live_categories", "get_vod_categories", "get_series_categories",
            "get_live_streams", "get_vod_streams", "get_series",
        )
    }

    /** Drops this account's saved lists (a test tool's "real first run"; Refresh lists uses [refreshListsNow]). */
    fun clearListCache() {
        val dir = listCacheDir() ?: return
        dir.listFiles()?.forEach { it.delete() }
    }

    /**
     * Refresh lists: every saved list counts as old and is checked now. Each stays until its newer copy
     * is saved (review 10 Dec: they were deleted first, so with the provider down the app had nothing).
     */
    fun refreshListsNow() {
        backgroundScope.launch {
            listCacheDir()?.listFiles()?.forEach { if (it.name.endsWith(".json")) it.setLastModified(1L) }
            refreshOldLists()
        }
    }

    /**
     * A whole list as the TV last saved it. Never asks the provider: it is for a playlist that is
     * not the open one (its matched titles teach the library their posters and names). Null when
     * no list is saved.
     */
    fun savedList(type: ContentType): List<StreamItem>? {
        val action = when (type) {
            ContentType.MOVIE -> "get_vod_streams"
            ContentType.SERIES -> "get_series"
            else -> return null
        }
        val dir = listCacheDir() ?: return null
        val file = File(dir, md5("action=$action") + ".json")
        if (!file.exists() || file.length() == 0L) return null
        return readCompact(File(file.path + ".bin"), file, type) ?: readList(file, type)
    }

    /** When the saved lists were fetched (the oldest of them); 0 when none are saved. */
    fun listsSavedAt(): Long {
        // (Asked once per line while the quick menu is made, nine times in a row on the screen's thread: one look serves them all.)
        val now = android.os.SystemClock.elapsedRealtime()
        savedAtSeen?.let { (id, at, value) -> if (id == listId && now - at < 3_000L) return value }
        val value = runCatching { listCacheDir()?.listFiles()?.filter { it.isFile && it.length() > 0 }?.minOfOrNull { it.lastModified() } }.getOrNull() ?: 0L
        savedAtSeen = Triple(listId, now, value)
        return value
    }

    /** [listsSavedAt] as last looked at, without touching storage: for the screen's thread. Null when never looked. */
    fun listsSavedAtKnown(): Long? = savedAtSeen?.takeIf { it.first == listId }?.third

    /** The name of this account's folder of saved lists. */
    val listId: String get() = md5(account.base + "|" + account.username)

    private fun listCacheDir(): File? {
        val root = cacheDir ?: return null
        // ([listId]: one folder per account.)
        return File(root, "lists/$listId").apply { mkdirs() }
    }

    private fun md5(text: String): String =
        java.security.MessageDigest.getInstance("MD5").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    private val base = account.base.trimEnd('/')
    private val user = Uri.encode(account.username)
    private val pass = Uri.encode(account.password)

    fun liveUrl(streamId: String, ext: String) = "$base/live/$user/$pass/$streamId.$ext"

    fun movieUrl(streamId: String, ext: String?) = "$base/movie/$user/$pass/$streamId.${ext ?: "mp4"}"

    fun episodeUrl(episodeId: String, ext: String) = "$base/series/$user/$pass/$episodeId.$ext"

    /** Catch-up: [start] is "yyyy-MM-dd:HH-mm" in the server's time, [minutes] the programme length. */
    fun timeshiftUrl(streamId: String, start: String, minutes: Int) = "$base/timeshift/$user/$pass/$minutes/$start/$streamId.ts"

    /** Full guide for one channel (past and upcoming), oldest first. */
    suspend fun fullEpg(streamId: String): List<GuideEntry> {
        // The one guide rule (LIVE-DATA.md row 2): Guide.parse reads both answers and the base64 text.
        val root = call("action" to "get_simple_data_table", "stream_id" to streamId) as? JSONObject ?: return emptyList()
        return Guide.parse(root).map { GuideEntry(it.title, it.description, it.start, it.end, it.startText, it.archive) }
    }

    suspend fun userInfo(): UserInfo {
        val root = call() as? JSONObject ?: throw IOException("This doesn't look like an Xtream Codes server")
        val u = root.optJSONObject("user_info") ?: throw IOException("Wrong username or password")
        val formats = ArrayList<String>()
        u.optJSONArray("allowed_output_formats")?.let { a ->
            for (i in 0 until a.length()) formats.add(a.optString(i).lowercase())
        }
        return UserInfo(
            auth = u.int("auth") == 1,
            status = u.str("status"),
            expDate = u.long("exp_date")?.takeIf { it > 0 },
            maxConnections = u.str("max_connections"),
            activeCons = u.str("active_cons"),
            formats = formats,
        )
    }

    suspend fun categories(type: ContentType): List<Category> {
        val action = when (type) {
            ContentType.LIVE -> "get_live_categories"
            ContentType.MOVIE -> "get_vod_categories"
            ContentType.SERIES -> "get_series_categories"
        }
        val answer = call("action" to action)
        // Reading what each category name says takes up to 2 s on a big list (TV, 3 Dec): never on
        // the screen's thread, which called this.
        return withContext(Dispatchers.Default) {
            objects(answer).mapNotNull { o ->
                val id = o.str("category_id") ?: return@mapNotNull null
                Category(id, o.str("category_name") ?: "Category $id")
            }.also { Versions.noteCategories(type, it) }.let { all -> withoutAdult(type, all) }
        }
    }

    /** PIN lock (x5): adults-only categories leave the list while "Hide adult categories" is on. */
    private fun withoutAdult(type: ContentType, all: List<Category>): List<Category> {
        val adult = all.filter { runCatching { CategoryMap.read(it.name, type).adult }.getOrDefault(false) }.map { it.id }.toSet()
        PinLock.adultIds[type] = adult
        return if (adult.isNotEmpty() && PinLock.hideAdult(XtreamApp.context)) all.filter { it.id !in adult } else all
    }

    /** The titles of hidden adult categories leave the whole lists too. */
    private suspend fun adultFiltered(type: ContentType, list: List<StreamItem>): List<StreamItem> {
        if (!PinLock.hideAdult(XtreamApp.context)) return list
        val ids = PinLock.adultIds[type] ?: runCatching { categories(type); PinLock.adultIds[type] }.getOrNull() ?: return list
        return if (ids.isEmpty()) list else list.filter { it.categoryId !in ids }
    }

    suspend fun streams(type: ContentType, categoryId: String?): List<StreamItem> {
        val action = when (type) {
            ContentType.LIVE -> "get_live_streams"
            ContentType.MOVIE -> "get_vod_streams"
            ContentType.SERIES -> "get_series"
        }
        // Package 4, item 4 (2026-11-13): a whole list is read title by title from its saved file, so the
        // whole text and a tree of 20,000+ titles never sit in memory at once. Anything unusual (an
        // object instead of a list, a broken file): the old way below.
        if (categoryId == null) {
            val started = android.os.SystemClock.elapsedRealtime()
            val fast = runCatching {
                val file = withContext(Dispatchers.IO) { listFile("action" to action) } ?: return@runCatching null
                // The compact copy when it is as new as the saved list; else the list itself, and the
                // compact copy is written behind for next time (2026-11-14: reading the lists as text
                // took 5 to 10 s each on the TV at every start).
                val compact = File(file.path + ".bin")
                withContext(Dispatchers.IO) { readCompact(compact, file, type) }
                    ?: withContext(Dispatchers.Default) { readList(file, type) }?.also { list ->
                        backgroundScope.launch(Dispatchers.IO) { writeCompact(compact, list, type) }
                    }
            }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }.getOrNull()
            if (fast != null) {
                Diag.log("server", "$action · ${fast.size} items · read in ${"%.1f".format(java.util.Locale.US, (android.os.SystemClock.elapsedRealtime() - started) / 1000.0)} s")
                return adultFiltered(type, fast)
            }
        }
        val result = if (categoryId != null) call("action" to action, "category_id" to categoryId) else call("action" to action)
        val list = objects(result)
        return adultFiltered(type, withContext(Dispatchers.Default) { list.mapNotNull { parseItem(type, it) } })
    }

    /** The saved file of a whole list: fresh, or old (a newer one is fetched behind), or downloaded now. */
    private fun listFile(vararg params: Pair<String, String>): File? {
        val action = params.firstOrNull { it.first == "action" }?.second
        if (action !in CACHED_ACTIONS) return null
        val dir = listCacheDir() ?: return null
        val file = File(dir, md5(params.joinToString("&") { p -> p.first + "=" + p.second }) + ".json")
        dropRefusal(file)
        val url = StringBuilder(base).append("/player_api.php?username=").append(user).append("&password=").append(pass)
        for ((k, v) in params) url.append('&').append(k).append('=').append(Uri.encode(v))
        if (file.exists() && System.currentTimeMillis() - file.lastModified() < LIST_CACHE_MS) return file
        if (file.exists()) { refreshInBackground(url.toString(), file, action ?: ""); return file }
        return try {
            val body = httpGet(url.toString()) { bytes, share -> listProgress?.invoke(action ?: "", "download", bytes, share) }
            if (ListCheck.refused(body.take(ListCheck.HEAD))) throw IOException("The provider refused the list")
            writeWhole(file, body)
            metaFile(file).delete()
            file
        } catch (e: IOException) {
            if (file.exists()) file else throw e
        }
    }

    /** A refusal saved as a list by an earlier Glint (up to 3.1.2) goes, so the real list is asked for now, not hours later. */
    private fun dropRefusal(file: File) {
        if (!file.exists() || file.length() > ListCheck.HEAD) return
        if (runCatching { ListCheck.refused(file.readText()) }.getOrDefault(false)) {
            file.delete(); metaFile(file).delete()
            Diag.log("lists", "a saved refusal removed, the list is asked for again")
        }
    }

    /**
     * A saved answer is written beside its file and takes its name only when whole: a write cut
     * short (the TV full) never leaves half a list that then reads as "the list" for hours.
     */
    private fun writeWhole(file: File, body: String) {
        val part = File(file.path + ".part")
        try {
            part.writeText(body)
            if (!part.renameTo(file)) { file.delete(); if (!part.renameTo(file)) throw IOException("could not save") }
        } catch (e: Exception) {
            part.delete()
            throw if (e is IOException) e else IOException(e.javaClass.simpleName)
        }
    }

    /** Titles of a saved list, read one at a time; null when the file isn't a plain list of objects. */
    // ---- Compact copies of the whole lists ----

    private val COMPACT_MAGIC = 0x474C4E31 // "GLN1"; a change of format changes this, and old copies are read again from the lists

    /** The compact copy, when it is at least as new as [list] and of this format; null otherwise. */
    private fun readCompact(compact: File, list: File, type: ContentType): List<StreamItem>? = runCatching {
        if (!compact.exists() || compact.lastModified() < list.lastModified()) return null
        java.io.DataInputStream(java.io.BufferedInputStream(java.io.FileInputStream(compact), 64 * 1024)).use { d ->
            if (d.readInt() != COMPACT_MAGIC || d.readInt() != type.ordinal) return null
            val n = d.readInt()
            val buf = ByteArray(4096)
            fun str(): String? {
                val len = d.readInt()
                if (len < 0) return null
                val b = if (len <= buf.size) buf else ByteArray(len)
                d.readFully(b, 0, len)
                return String(b, 0, len, Charsets.UTF_8)
            }
            val out = ArrayList<StreamItem>(n)
            // Memory (5 Dec): 38,000 titles repeat the same few hundred category numbers, file kinds,
            // ratings, years and genre lines. Each is kept once and shared, not once per title.
            val one = HashMap<String, String>()
            fun same(s: String?): String? = if (s == null || !TextShare.on) s else one.getOrPut(s) { s }
            val lists = HashMap<List<String>, List<String>>()
            repeat(n) {
                val id = str() ?: ""
                val name = str() ?: ""
                val image = str(); val categoryId = same(str()); val ext = same(str()); val num = str(); val rating = same(str())
                val archiveDays = d.readInt()
                val added = d.readLong()
                val cats = List(d.readInt()) { same(str()) ?: "" }.let { l -> if (TextShare.on) lists.getOrPut(l) { l } else l }
                val genre = same(str()); val year = same(str()); val plot = str(); val tmdb = str()
                out.add(StreamItem(type, id, name, image, categoryId, ext, num, rating, archiveDays = archiveDays, added = added,
                    categoryIds = cats, genre = genre, year = year, plot = plot, tmdb = tmdb))
            }
            out
        }
    }.getOrNull()

    private fun writeCompact(compact: File, items: List<StreamItem>, type: ContentType) {
        val tmp = File(compact.path + ".tmp")
        runCatching {
            java.io.DataOutputStream(java.io.BufferedOutputStream(java.io.FileOutputStream(tmp), 64 * 1024)).use { d ->
                fun str(s: String?) {
                    if (s == null) { d.writeInt(-1); return }
                    val b = s.toByteArray(Charsets.UTF_8)
                    d.writeInt(b.size); d.write(b)
                }
                d.writeInt(COMPACT_MAGIC); d.writeInt(type.ordinal); d.writeInt(items.size)
                for (i in items) {
                    str(i.id); str(i.name); str(i.image); str(i.categoryId); str(i.ext); str(i.num); str(i.rating)
                    d.writeInt(i.archiveDays); d.writeLong(i.added)
                    d.writeInt(i.categoryIds.size); i.categoryIds.forEach { str(it) }
                    str(i.genre); str(i.year); str(i.plot); str(i.tmdb)
                }
            }
            if (!tmp.renameTo(compact)) { compact.delete(); tmp.renameTo(compact) }
        }.onFailure { tmp.delete(); compact.delete() }
    }

    private fun actionOf(type: ContentType) = when (type) {
        ContentType.LIVE -> "get_live_streams"
        ContentType.MOVIE -> "get_vod_streams"
        ContentType.SERIES -> "get_series"
    }

    private fun readList(file: File, type: ContentType): List<StreamItem>? {
        // How far through the file, for the progress line.
        val length = file.length().coerceAtLeast(1)
        val counted = object : java.io.FilterInputStream(java.io.FileInputStream(file)) {
            var at = 0L
            override fun read(): Int = super.read().also { if (it >= 0) at++ }
            override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) at += it }
        }
        val input = java.io.BufferedInputStream(counted, 64 * 1024)
        input.mark(4)
        // A byte-order mark at the start is skipped.
        val bom = ByteArray(3).also { input.read(it) }
        if (!(bom[0] == 0xEF.toByte() && bom[1] == 0xBB.toByte() && bom[2] == 0xBF.toByte())) input.reset()
        android.util.JsonReader(java.io.InputStreamReader(input, Charsets.UTF_8)).use { r ->
            r.isLenient = true
            if (r.peek() != android.util.JsonToken.BEGIN_ARRAY) return null
            val out = ArrayList<StreamItem>(8192)
            val one = HashMap<String, String>()
            fun same(t: String?): String? = if (t == null || !TextShare.on) t else one.getOrPut(t) { t }
            val lists = HashMap<List<String>, List<String>>()
            val began = android.os.SystemClock.uptimeMillis()
            r.beginArray()
            while (r.hasNext()) {
                if (r.peek() != android.util.JsonToken.BEGIN_OBJECT) { r.skipValue(); continue }
                val o = readObject(r, LIST_KEYS)
                // Shared texts here too (5 Dec), so a list fresh from the provider is as light as its saved copy.
                parseItem(type, o)?.let { i ->
                    out.add(i.copy(categoryId = same(i.categoryId), ext = same(i.ext), rating = same(i.rating), genre = same(i.genre), year = same(i.year),
                        categoryIds = i.categoryIds.map { same(it) ?: it }.let { l -> if (TextShare.on) lists.getOrPut(l) { l } else l }))
                }
                if (out.size % 500 == 0) listProgress?.invoke(actionOf(type), "read", out.size.toLong(), (counted.at.toFloat() / length).coerceIn(0f, 1f))
            }
            r.endArray()
            android.util.Log.i("GlintSpeed", "list ${type.name.lowercase()} ${out.size} titles read in ${android.os.SystemClock.uptimeMillis() - began} ms")
            return out
        }
    }

    /**
     * [keep]: for the whole lists, only the fields the app reads are kept; the rest are stepped over
     * (a provider sends many more for each title, and keeping them all was most of the reading time).
     */
    private fun readObject(r: android.util.JsonReader, keep: Set<String>? = null): JSONObject {
        val o = JSONObject()
        r.beginObject()
        while (r.hasNext()) {
            val name = r.nextName()
            if (keep != null && name !in keep) r.skipValue() else o.put(name, readValue(r))
        }
        r.endObject()
        return o
    }

    private fun readValue(r: android.util.JsonReader): Any = when (r.peek()) {
        android.util.JsonToken.BEGIN_OBJECT -> readObject(r)
        android.util.JsonToken.BEGIN_ARRAY -> JSONArray().also { a -> r.beginArray(); while (r.hasNext()) a.put(readValue(r)); r.endArray() }
        android.util.JsonToken.BOOLEAN -> r.nextBoolean()
        android.util.JsonToken.NULL -> { r.nextNull(); JSONObject.NULL }
        // Numbers stay as written ("123", "7.5"): the same as the old reader for ids and ratings.
        else -> r.nextString()
    }

    private fun parseItem(type: ContentType, o: JSONObject): StreamItem? = when (type) {
        ContentType.LIVE -> o.str("stream_id")?.let { id ->
            StreamItem(
                type, id, o.str("name") ?: "Channel $id", o.str("stream_icon"), o.str("category_id"), null, o.str("num"), null,
                archiveDays = if (o.int("tv_archive") == 1) o.int("tv_archive_duration")?.coerceAtLeast(1) ?: 1 else 0,
                categoryIds = o.categoryIds(),
                epgId = Channels.epg(o.str("epg_channel_id")),
            )
        }
        ContentType.MOVIE -> o.str("stream_id")?.let { id ->
            StreamItem(
                type, id, o.str("name") ?: "Movie $id", o.str("stream_icon"), o.str("category_id"), o.str("container_extension"), null, o.rating("rating"),
                added = o.long("added") ?: 0,
                categoryIds = o.categoryIds(),
                genre = o.str("genre")?.takeIf { it.isNotBlank() },
                year = (o.str("year") ?: o.str("releasedate") ?: o.str("release_date"))?.let { YEAR.find(it)?.value },
                plot = o.str("plot")?.takeIf { it.isNotBlank() },
                tmdb = o.tmdbId("tmdb", "tmdb_id"),
            )
        }
        ContentType.SERIES -> o.str("series_id")?.let { id ->
            StreamItem(
                type, id, o.str("name") ?: "Series $id", o.str("cover"), o.str("category_id"), null, null, o.rating("rating"),
                added = o.long("last_modified") ?: 0,
                categoryIds = o.categoryIds(),
                genre = o.str("genre")?.takeIf { it.isNotBlank() },
                year = (o.str("releaseDate") ?: o.str("release_date") ?: o.str("year"))?.let { YEAR.find(it)?.value },
                plot = o.str("plot")?.takeIf { it.isNotBlank() },
                tmdb = o.tmdbId("tmdb", "tmdb_id") ?: o.backdropTmdb("tv"),
            )
        }
    }

    suspend fun vodInfo(vodId: String): VodInfo {
        val root = call("action" to "get_vod_info", "vod_id" to vodId) as? JSONObject
            ?: throw IOException("No details available")
        val info = root.optJSONObject("info") ?: JSONObject()
        val data = root.optJSONObject("movie_data") ?: JSONObject()
        return VodInfo(
            name = data.str("name") ?: info.str("name"),
            plot = info.str("plot") ?: info.str("description"),
            rating = info.rating("rating"),
            genre = info.str("genre"),
            releaseDate = info.str("releasedate") ?: info.str("release_date"),
            // The file's own length in seconds first (the most exact), as "h:mm:ss"; else the panel's text.
            duration = info.optString("duration_secs").trim().toLongOrNull()?.takeIf { it > 0 }?.let { "%d:%02d:%02d".format(java.util.Locale.US, it / 3600, it % 3600 / 60, it % 60) }
                ?: info.str("duration"),
            director = info.str("director"),
            cast = info.str("cast") ?: info.str("actors"),
            cover = info.str("movie_image") ?: info.str("cover_big"),
            ext = data.str("container_extension"),
            trailer = info.str("youtube_trailer"),
            tmdb = info.tmdbId("tmdb_id", "tmdb") ?: data.tmdbId("tmdb_id", "tmdb") ?: info.backdropTmdb("movie"),
            imdb = info.imdbId("imdb_id", "imdb") ?: data.imdbId("imdb_id", "imdb"),
            originalName = info.str("o_name"),
            height = info.optJSONObject("video")?.let { Versions.pictureHeight(it.optInt("width"), it.optInt("height")) } ?: 0,
            sound = CopyTracks.languageName(info.optJSONObject("audio")?.optJSONObject("tags")?.optString("language")),
        )
    }

    suspend fun seriesInfo(seriesId: String): SeriesInfo {
        val root = call("action" to "get_series_info", "series_id" to seriesId) as? JSONObject
            ?: throw IOException("No details available")
        val info = root.optJSONObject("info") ?: JSONObject()
        val seasons = sortedMapOf<Int, MutableList<Episode>>()

        fun add(o: JSONObject, fallbackSeason: Int) {
            val id = o.str("id") ?: return
            val season = o.int("season") ?: fallbackSeason
            val number = o.int("episode_num")
            val epInfo = o.optJSONObject("info")
            val title = o.str("title") ?: (if (number != null) "Episode $number" else "Episode")
            val still = epInfo?.str("movie_image")?.takeIf { it.startsWith("http") }
            val ep = Episode(id, title, season, number, o.str("container_extension") ?: "mp4", epInfo?.str("plot"), epInfo?.str("duration"), still,
                epInfo?.optJSONObject("video")?.let { Versions.pictureHeight(it.optInt("width"), it.optInt("height")) } ?: 0, added = o.str("added")?.toLongOrNull() ?: 0,
                sound = CopyTracks.languageName(epInfo?.optJSONObject("audio")?.optJSONObject("tags")?.optString("language")))
            seasons.getOrPut(season) { ArrayList() }.add(ep)
        }

        // Usually {"1":[...], "2":[...]}, but some panels send an array of arrays.
        when (val eps = root.opt("episodes")) {
            is JSONObject -> {
                val keys = eps.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val fallback = key.toIntOrNull() ?: 0
                    when (val v = eps.opt(key)) {
                        is JSONArray -> for (i in 0 until v.length()) v.optJSONObject(i)?.let { add(it, fallback) }
                        is JSONObject -> add(v, fallback)
                        else -> {}
                    }
                }
            }
            is JSONArray -> {
                for (i in 0 until eps.length()) {
                    when (val v = eps.opt(i)) {
                        is JSONArray -> for (j in 0 until v.length()) v.optJSONObject(j)?.let { add(it, i + 1) }
                        is JSONObject -> add(v, i + 1)
                        else -> {}
                    }
                }
            }
            else -> {}
        }
        for (list in seasons.values) list.sortBy { it.number ?: Int.MAX_VALUE }
        return SeriesInfo(
            plot = info.str("plot"),
            genre = info.str("genre"),
            rating = info.rating("rating"),
            releaseDate = info.str("releaseDate") ?: info.str("release_date"),
            cover = info.str("cover"),
            seasons = seasons,
            cast = info.str("cast"),
            trailer = info.str("youtube_trailer"),
            tmdb = info.tmdbId("tmdb", "tmdb_id") ?: info.backdropTmdb("tv"),
            imdb = info.imdbId("imdb_id", "imdb"),
        )
    }

    suspend fun shortEpg(streamId: String): List<EpgEntry> {
        val root = call("action" to "get_short_epg", "stream_id" to streamId, "limit" to "2") as? JSONObject
            ?: return emptyList()
        return Guide.parse(root).map { EpgEntry(it.title, it.description, it.start, it.end) }
    }

    private fun objects(value: Any?): List<JSONObject> {
        val out = ArrayList<JSONObject>()
        when (value) {
            is JSONArray -> for (i in 0 until value.length()) value.optJSONObject(i)?.let { out.add(it) }
            is JSONObject -> {
                val keys = value.keys()
                while (keys.hasNext()) value.optJSONObject(keys.next())?.let { out.add(it) }
            }
            else -> {}
        }
        return out
    }

    /** Every request, timed for the diagnostics report (the action only: never the address). */
    /** Test builds only (review 1.1E coverage check): a raw answer, never shown or logged as is. */
    internal suspend fun debugRaw(vararg params: Pair<String, String>): Any? = if (BuildConfig.DEBUG) call(*params) else null

    /** Glint test builds only: a provider answer as it came (the provider field report). */
    suspend fun rawForTests(vararg params: Pair<String, String>): Any? = if (BuildConfig.GLINT_TEST) call(*params) else null

    private suspend fun call(vararg params: Pair<String, String>): Any? {
        val action = params.firstOrNull { it.first == "action" }?.second ?: "account info"
        val started = android.os.SystemClock.elapsedRealtime()
        fun secs() = "%.1f".format(java.util.Locale.US, (android.os.SystemClock.elapsedRealtime() - started) / 1000.0)
        // Test builds: each question to the provider by its kind only (never the address or the login), to count them.
        if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintNet", "ask $action")
        // A film's details and a series' episode list go through the one door (ProviderGate): one at a
        // time, the screen before background work, the same question not sent twice in a short while.
        val gated = action == "get_vod_info" || action == "get_series_info"
        val gateKey = if (gated) "${account.base.hashCode()}:${account.username.hashCode()}:" + params.joinToString("&") { "${it.first}=${it.second}" } else null
        return try {
            (if (gated) ProviderGate.pass(gateKey) { callInner(*params) } else callInner(*params)).also { result ->
                val size = when (result) {
                    is org.json.JSONArray -> "${result.length()} items"
                    else -> "answered"
                }
                Diag.log("server", "$action · $size · ${secs()} s")
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Diag.log("server", "$action failed after ${secs()} s: ${e.javaClass.simpleName} ${e.message ?: ""}")
            throw e
        }
    }

    private suspend fun callInner(vararg params: Pair<String, String>): Any? = withContext(Dispatchers.IO) {
        val url = StringBuilder(base)
            .append("/player_api.php?username=").append(user)
            .append("&password=").append(pass)
        for ((k, v) in params) url.append('&').append(k).append('=').append(Uri.encode(v))
        // Lists (categories, channels, movies, series) are cached on the device.
        val action = params.firstOrNull { it.first == "action" }?.second
        val cacheFile = if (action in CACHED_ACTIONS) {
            listCacheDir()?.let { File(it, md5(params.joinToString("&") { p -> p.first + "=" + p.second }) + ".json") }
        } else {
            null
        }
        cacheFile?.let { dropRefusal(it) }
        val fresh = cacheFile != null && cacheFile.exists() && System.currentTimeMillis() - cacheFile.lastModified() < LIST_CACHE_MS
        val text = if (fresh) {
            cacheFile!!.readText()
        } else if (cacheFile != null && cacheFile.exists()) {
            // Old list: show it straight away and fetch the new one in the background for next time.
            refreshInBackground(url.toString(), cacheFile, action ?: "")
            cacheFile.readText()
        } else {
            try {
                httpGet(url.toString()).also { body -> cacheFile?.let { f ->
                    if (ListCheck.refused(body.take(ListCheck.HEAD))) throw IOException("The provider refused the list")
                    runCatching { writeWhole(f, body); metaFile(f).delete() } } }
            } catch (e: IOException) {
                // Offline or server hiccup: an old list is better than none.
                if (cacheFile != null && cacheFile.exists()) cacheFile.readText() else throw e
            }
        }.trim().trimStart('\uFEFF')
        if (text.isEmpty()) {
            null
        } else {
            try {
                JSONTokener(text).nextValue()
            } catch (e: Exception) {
                throw IOException("Server returned an invalid response")
            }
        }
    }

    /**
     * The app is back after a while with its lists still in memory: fetch a newer copy of each saved
     * whole list that is older than [LIST_CACHE_MS]. Nothing on screen waits for this.
     */
    fun refreshOldLists() {
        backgroundScope.launch {
            // (Looked for here, off the screen's thread: StrictMode, 2 Dec.)
            val dir = listCacheDir() ?: return@launch
            for (action in listOf("get_series", "get_vod_streams", "get_live_streams", "get_series_categories", "get_vod_categories", "get_live_categories")) {
                val file = File(dir, md5("action=$action") + ".json")
                if (!file.exists() || System.currentTimeMillis() - file.lastModified() < LIST_CACHE_MS) continue
                refreshInBackground("$base/player_api.php?username=$user&password=$pass&action=$action", file, action)
            }
        }
    }

    private fun refreshInBackground(url: String, file: File, action: String) {
        synchronized(refreshing) { if (!refreshing.add(file.name)) return }
        backgroundScope.launch {
            try {
                for (attempt in 0..RETRY_AFTER_MS.size) {
                    val started = android.os.SystemClock.elapsedRealtime()
                    try {
                        // fd9: asked "only if changed" when the provider allows it; otherwise streamed into a
                        // file and compared by fingerprint (never two whole lists in memory).
                        var answer = ListCheck.Answer.KEEP_OLD
                        val changed = refreshLock.withLock {
                            answer = checkList(url, file)
                            answer == ListCheck.Answer.CHANGED
                        }
                        val secs = "%.1f".format(java.util.Locale.US, (android.os.SystemClock.elapsedRealtime() - started) / 1000.0)
                        val said = when (answer) { ListCheck.Answer.CHANGED -> "newer list saved"; ListCheck.Answer.UNCHANGED -> "no change"; ListCheck.Answer.KEEP_OLD -> "empty answer, old list kept" }
                        Diag.log("lists", "$action checked behind the screen · $said · $secs s")
                        android.util.Log.i("GlintSpeed", "list check $action: $said in ${android.os.SystemClock.elapsedRealtime() - started} ms")
                        if (changed) onListChanged?.invoke(this@XtreamApi, action)
                        break
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // Keep the old list. The address is never logged: the kind of failure only.
                        val wait = RETRY_AFTER_MS.getOrNull(attempt)
                        Diag.log("lists", "$action could not be checked (${e.javaClass.simpleName})" + if (wait != null) ", trying again in ${wait / 1000} s" else ", left for later")
                        if (wait == null) break
                        kotlinx.coroutines.delay(wait)
                    }
                }
            } finally {
                synchronized(refreshing) { refreshing.remove(file.name) }
            }
        }
    }

    // ---- fd9: is a saved list still the provider's? ----

    private fun metaFile(list: File) = File(list.parentFile, list.name + ".meta")

    /** The saved list's record (its fingerprint, the provider's validators); worked out once for an older list. */
    private fun savedRecord(list: File): ListCheck.Saved? {
        val meta = metaFile(list)
        ListCheck.decode(runCatching { meta.readText() }.getOrNull())?.takeIf { it.length == list.length() }?.let { return it }
        if (!list.exists()) return null
        return ListCheck.Saved(null, null, sha1Of(list), list.length())
    }

    private fun sha1Of(file: File): String? = runCatching {
        val md = java.security.MessageDigest.getInstance("SHA-1")
        java.io.FileInputStream(file).use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
        }
        ListCheck.hex(md.digest())
    }.getOrNull()

    /**
     * One check of a saved list (inside [refreshLock]). The saved list, its compact copy and its record
     * are only replaced when a different list came; the same list counts as fresh again, and so does
     * its compact copy when it was up to date (2026-11-19: touching only the list made the compact copy
     * look old, so the next start read the whole list as text again: seconds on the TV).
     */
    private fun checkList(url: String, file: File): ListCheck.Answer {
        val saved = savedRecord(file)
        val compact = File(file.path + ".bin")
        val compactWasCurrent = compact.exists() && file.exists() && compact.lastModified() >= file.lastModified()
        val tmp = File(file.parentFile, file.name + ".tmp")
        val start = url.toHttpUrlOrNull() ?: throw java.net.MalformedURLException("Not a web address")
        val request = okhttp3.Request.Builder().url(start)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json, */*")
            .apply { for ((k, v) in ListCheck.askHeaders(saved)) header(k, v) }
            .build()
        try {
            ask(request).use { response ->
                val code = response.code
                if (code == 401 || code == 403) throw IOException("Access denied by server (HTTP $code)")
                if (code != 304 && code !in 200..299) throw IOException("Server error (HTTP $code)")
                var sha1: String? = null
                var hasContent = false
                var length = 0L
                if (code != 304) {
                    val md = java.security.MessageDigest.getInstance("SHA-1")
                    val body = response.body ?: throw IOException("Empty answer")
                    body.byteStream().use { input ->
                        java.io.FileOutputStream(tmp).use { out ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                val n = input.read(buf)
                                if (n < 0) break
                                if (!hasContent) for (i in 0 until n) if (ListCheck.isContent(buf[i].toInt() and 0xFF)) { hasContent = true; break }
                                md.update(buf, 0, n)
                                out.write(buf, 0, n)
                                length += n
                            }
                        }
                    }
                    sha1 = ListCheck.hex(md.digest())
                    // Only a list may take a saved list's place: a refused login or an error page never does (21 Dec).
                    val head = ByteArray(ListCheck.HEAD)
                    val got = java.io.FileInputStream(tmp).use { it.read(head) }.coerceAtLeast(0)
                    if (ListCheck.notAList(String(head, 0, got, Charsets.UTF_8))) throw IOException("Not a list")
                }
                val answer = ListCheck.decide(code, saved?.sha1, sha1, hasContent)
                val etag = response.header("ETag")
                val lastModified = response.header("Last-Modified")
                val now = System.currentTimeMillis()
                when (answer) {
                    ListCheck.Answer.CHANGED -> {
                        if (!tmp.renameTo(file)) { file.delete(); if (!tmp.renameTo(file)) throw IOException("List not saved") }
                        runCatching { metaFile(file).writeText(ListCheck.encode(ListCheck.Saved(etag, lastModified, sha1, length))) }
                    }
                    ListCheck.Answer.UNCHANGED -> {
                        tmp.delete()
                        file.setLastModified(now)
                        if (compactWasCurrent) compact.setLastModified(now)
                        // Keep the validators the provider gave now (a 304 may leave them out: the old ones stay).
                        val record = ListCheck.Saved(etag ?: saved?.etag, lastModified ?: saved?.lastModified, saved?.sha1 ?: sha1, file.length())
                        runCatching { metaFile(file).writeText(ListCheck.encode(record)) }
                    }
                    ListCheck.Answer.KEEP_OLD -> tmp.delete()
                }
                return answer
            }
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    /** The provider asked; the note beside the clock hears whether it answered (never the address). */
    private fun ask(request: okhttp3.Request): okhttp3.Response = try {
        Http.provider.newCall(request).execute().also { ProviderNote.answered(account, it.code) }
    } catch (e: IOException) {
        ProviderNote.failed(account)
        throw e
    }

    private fun httpGet(start: String, progress: ((Long, Float) -> Unit)? = null): String {
        // The shared connection pool (Http, fd18). Redirects (also http <-> https) are followed by OkHttp.
        // A bad address is an IOException, as it was with URL(start).
        val url = start.toHttpUrlOrNull() ?: throw java.net.MalformedURLException("Not a web address")
        val request = okhttp3.Request.Builder().url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json, */*")
            .build()
        ask(request).use { response ->
            val code = response.code
            if (code == 401 || code == 403) throw IOException("Access denied by server (HTTP $code)")
            if (code !in 200..299) throw IOException("Server error (HTTP $code)")
            if (progress == null) return Http.text(response)
            val body = response.body ?: return ""
            // A whole list: how much has come so far, every quarter of a megabyte.
            val size = body.contentLength()
            fun share(b: Long) = if (size > 0) (b.toFloat() / size).coerceIn(0f, 1f) else -1f
            val counting = object : java.io.FilterInputStream(body.byteStream()) {
                var total = 0L
                var told = 0L
                private fun add(n: Int) { if (n > 0) { total += n; if (total - told >= 256 * 1024) { told = total; progress(total, share(total)) } } }
                override fun read(): Int = super.read().also { if (it >= 0) add(1) }
                override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { add(it) }
            }
            return counting.bufferedReader(Charsets.UTF_8).use { it.readText() }.also { progress(counting.total, 1f) }
        }
    }
}
