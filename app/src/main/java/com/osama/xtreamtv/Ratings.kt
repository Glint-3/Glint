package com.osama.xtreamtv

import android.app.Application
import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder

/**
 * Review item 1.1E: real IMDb and Rotten Tomatoes scores from MDBList, with the owner's own free key.
 *
 * - A title is found by its TMDB or IMDb id when the playlist gives one. Without an id (and with
 *   "Find by name" on) it is searched by its name and year, and accepted only when MDBList returns
 *   exactly one title with that name and its poster is the same picture as the playlist's.
 * - Scores are kept 7 days (this year's and last year's titles) or 30 days (older); the matched id is
 *   kept for good, so a refresh never searches again.
 * - "Mark wrong match" puts a title on a never-match list.
 * - Posters only show scores already known; lookups come from the screen showing that title.
 *
 * Never logged or reported: the key, titles, ids, addresses. Diagnostics get only how a title matched.
 * The key lives in its own preferences file, so backups and the settings log never see it.
 */
object Ratings {
    private const val BASE = "https://api.mdblist.com"
    private const val WEEK_MS = 7L * 24 * 60 * 60 * 1000
    private const val MONTH_MS = 30L * 24 * 60 * 60 * 1000

    /**
     * How long a saved answer is trusted: a week for titles from this year or last (their scores still
     * move) and for "not found"; 30 days for older titles, whose scores hardly change.
     */
    private fun isFresh(e: Entry): Boolean {
        val thisYear = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)
        // A film with IMDb but no critics score is asked again within a week (MDBList sometimes
        // leaves it out); films that are not on Rotten Tomatoes simply stay without one.
        val keep = if (e.how != How.NONE && e.year in 1900..(thisYear - 2) && !(e.imdb != null && e.tomatoes == null)) MONTH_MS else WEEK_MS
        return System.currentTimeMillis() - e.at < keep
    }
    /** Below this many lookups left today, only the title on screen is looked up. */
    private const val KEEP_FOR_SCREEN = 100

    private lateinit var app: Application
    /** The app, for parts that have no screen at hand (the title details from the family library). */
    val appContext: android.content.Context get() = app
    private val sp by lazy { app.getSharedPreferences("ratings", Context.MODE_PRIVATE) }
    private val cacheFile by lazy { File(app.filesDir, "ratings-cache.json") }

    fun init(application: Application) {
        app = application
        RatingsExtras.init(application)
        Tmdb.init(application)
        // The saved scores are read (and, once, moved out of the old file) before a screen asks for them.
        saver.execute {
            // Low priority (27 Nov): 48,000 answers took about 7 s on the TV, side by side with Home
            // building its rows, and Home waited for the processor. Cards ask one by one meanwhile.
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            runCatching { cache.size; buildBest() }
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DEFAULT)
            loaded = true
            early.clear()
            earlyNone.clear()
            main.launch { for (r in onLoaded) r() }
        }
        RatingsFill.init(application)
        // The family library's daily updates: open-app checks and the sleeping-TV job (LibraryUpdate).
        LibraryUpdate.init(application)
    }

    /**
     * The saved scores are in memory. Until then, posters draw without them (they are filled in
     * place once ready) instead of waiting: the read takes over a second on the TV and held Home's
     * first picture back (2026-11-14).
     */
    @Volatile var loaded = false
        private set
    val onLoaded = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()

    /** Test builds: a stand-in MDBList on this device (the stress test). Never set in a release build. */
    @Volatile internal var baseForTests: String? = null

    /** Whole-playlist fill (work list, Section 5): on by default once a key works. */
    var fillWhole: Boolean
        get() = sp.getBoolean("fill_whole", true)
        set(value) = sp.edit().putBoolean("fill_whole", value).apply()

    /** Off: the fill waits while a video plays. */
    var fillDuringPlayback: Boolean
        get() = sp.getBoolean("fill_playing", true)
        set(value) = sp.edit().putBoolean("fill_playing", value).apply()

    /**
     * The fill may ask the provider for a movie's details when its id is not known any other way
     * (one every 5 s). Off: only TMDB is used, and what it can't name is left to the title's page.
     */
    /** The fill goes on under the TV's screensaver (never with the screen off or another app in front). */
    /**
     * "Fill at full speed" (owner, 2026-11-18: "can we force the fill rather than waiting"): the fill
     * does not wait for the TV to be left alone and asks the provider twice a second. Off unless
     * switched on in Settings (owner: most people will not need it); it switches itself off again
     * when the library is filled.
     */
    var fillFast: Boolean
        get() = sp.getBoolean("fill_fast", false)
        set(value) = sp.edit().putBoolean("fill_fast", value).apply()

    var fillWhenIdle: Boolean
        get() = sp.getBoolean("fill_idle", true)
        set(value) = sp.edit().putBoolean("fill_idle", value).apply()

    var askProvider: Boolean
        get() = sp.getBoolean("fill_provider", true)
        set(value) = sp.edit().putBoolean("fill_provider", value).apply()

    /** Goes up whenever a saved score changes (Home's Top rated rows read it). */
    val version: Long get() = scoresVersion

    // ---- Settings ----

    /** Test builds only: the app acts as on a TV with a library code and no keys (the saved keys are never touched). */
    var keysIgnoredForTests: Boolean
        get() = BuildConfig.GLINT_TEST && sp.getBoolean("test_code_only", false)
        set(value) { if (BuildConfig.GLINT_TEST) sp.edit().putBoolean("test_code_only", value).apply() }

    var key: String?
        get() = if (BuildConfig.GLINT_TEST && keysIgnoredForTests) null else sp.getString("key", null)
        set(value) {
            sp.edit().putString("key", value?.trim()?.takeIf { it.isNotEmpty() }).apply()
        }

    val hasKey get() = key != null

    /** Show ratings: the main switch (the key and saved scores stay when it is off). */
    var enabled: Boolean
        get() = sp.getBoolean("enabled", true)
        set(value) = sp.edit().putBoolean("enabled", value).apply()

    /** On, with a key: scores are shown and asked for. */
    private val active get() = hasKey && enabled

    /** Ratings are on (a key, and Show ratings on). */
    val isOn get() = active

    /**
     * A family library is on this TV: a code saved and a library taken in (library by code, 26 Nov: a TV
     * with a code and no keys gets the library's matches, scores and the provider's own answers).
     */
    val libraryOn: Boolean get() = runCatching {
        LibraryCode.saved(app) != null && app.getSharedPreferences("library", android.content.Context.MODE_PRIVATE).getInt("version", 0) > 0
    }.getOrDefault(false)

    /** MDBList can be asked: a key that works, and Show ratings on. */
    val mdbListOn get() = active && keyWorks

    /** Scores are shown: the owner's Show ratings switch, with a key or a family library. */
    val showScores get() = enabled && (hasKey || libraryOn)

    /** The fill runs: Fill the whole library on, with MDBList or with a family library (keys or not). */
    val fillOn get() = fillWhole && (mdbListOn || libraryOn)

    /** The key's last 4 characters, to tell keys apart on screen. */
    val keyEnd get() = key?.takeLast(4)

    /** False once MDBList refused the key (401); true after a test or an answer that worked. */
    val keyWorks get() = sp.getBoolean("key_ok", true)

    /**
     * Scores on posters: always, in Glint 3.0. (2.x had a switch; a TV restored from a 2.x backup with it off
     * would hide every score with no screen to bring them back: owner, 11 Dec.)
     */
    val showOnPosters: Boolean get() = true

    var findByName: Boolean
        get() = sp.getBoolean("by_name", true)
        set(value) = sp.edit().putBoolean("by_name", value).apply()

    /** A key typed or pasted: letters, digits, - and _. */
    fun looksLikeKey(text: String): Boolean = text.trim().length in 10..80 && text.trim().all { it.isLetterOrDigit() || it == '-' || it == '_' }

    /** A playlist was removed: its titles leave the library (behind the screen), and the memory is read again. */
    fun forgetPlaylist(id: String) {
        saver.execute { runCatching { db.forgetPlaylist(id) }; reload() }
    }

    /** Remove key: ratings off, the key and every saved score gone. */
    fun removeKey(keepTmdb: Boolean = false) {
        // Both keys live in this file: the TMDB key is put back when only the MDBList key goes.
        val tmdb = if (keepTmdb) Tmdb.key else null
        val tmdbOk = Tmdb.keyWorks
        sp.edit().clear().apply()
        if (tmdb != null) sp.edit().putString("tmdb_key", tmdb).putBoolean("tmdb_ok", tmdbOk).apply()
        synchronized(cache) { cache.clear(); dirty.clear(); nextBest = null; best = ScoreKeep.Best() }
        scoresVersion++
        cacheFile.delete()
        // Read again after: the marks the owner made by hand are still in the library.
        saver.execute { runCatching { db.clearRatings() }; reload() }
        RatingsFill.reset()
        RatingsExtras.clear()
    }

    // ---- Today's usage (from MDBList's own counters) ----

    class Usage(val used: Int, val limit: Int, val resetsAt: Long)

    fun usage(): Usage? {
        val limit = sp.getInt("u_limit", 0)
        if (limit <= 0) return null
        val resetsAt = sp.getLong("u_reset", 0L)
        val used = if (resetsAt in 1..System.currentTimeMillis()) 0 else sp.getInt("u_used", 0)
        // MDBList's day ends at 00:00 UTC.
        val next = if (resetsAt > System.currentTimeMillis()) resetsAt else nextUtcMidnight()
        return Usage(used, limit, next)
    }

    private fun nextUtcMidnight(): Long {
        val day = 24L * 60 * 60 * 1000
        return (System.currentTimeMillis() / day + 1) * day
    }

    private fun saveUsage(used: Int, limit: Int, resetsAt: Long?) {
        sp.edit().putInt("u_used", used).putInt("u_limit", limit).putLong("u_reset", resetsAt ?: nextUtcMidnight()).apply()
    }

    internal fun left(): Int {
        val u = usage() ?: return Int.MAX_VALUE
        return u.limit - u.used
    }

    /** Daily limit reached (429): nothing more until MDBList's day ends. */
    internal fun blockedUntil() = sp.getLong("blocked_until", 0L)

    // ---- Saved scores ----

    /** How a title was matched. */
    enum class How {
        ID, NAME, NONE, WRONG,
        /** Recognised by TMDB from its name, year and poster (2.2.1: counted apart from the provider's own ids). */
        TMDB,
        /** The owner chose which title it is (Wrong title, 2026-11-12): sure, and kept. */
        CHOSEN,
    }

    class Entry(
        val imdb: String?, val tomatoes: Int?, val at: Long, val how: How, val ref: String?,
        val trailer: String? = null,
        /** False for titles saved before trailers were kept (no answer about a trailer yet). */
        val trailerChecked: Boolean = true,
        /** The title's year from MDBList (how long the scores are kept); 0 when unknown. */
        val year: Int = 0,
        /** Its award ("Oscar winner", …), from the same answer; null when none. */
        val award: String? = null,
        /** False for titles saved before awards were kept: posters ask once more (in a group). */
        val awardChecked: Boolean = true,
        /** MDBList's poster link, for titles the provider gives no picture (or a dead one). */
        val poster: String? = null,
        /** False for titles saved before posters were kept: asked once more when the list has no picture. */
        val posterChecked: Boolean = true,
    ) {
        val scores get() = RatingBadges.Scores(imdb, tomatoes).takeIf { !it.isEmpty }
        fun toJson() = JSONObject().put("i", imdb).put("t", tomatoes).put("a", at).put("h", how.name).put("r", ref)
            .apply { if (trailerChecked) put("v", trailer ?: "") }
            .apply { if (year > 0) put("y", year) }
            .apply { if (awardChecked) put("w", award ?: "") }
            .apply { if (posterChecked) put("ps", poster ?: "") }
    }

    internal val db by lazy { RatingsDb.keepCopyBeforeUpgrade(app); RatingsDb(app) }

    /**
     * Every saved answer, in memory (screens read from here, never from the database). Read from the
     * database; the first time after the update, the old file is moved into it and deleted.
     */
    /*
     * A map that can be read while another thread changes it: a card asking for its title's year or
     * scores never waits behind the background work that walks the whole map (building Top rated,
     * saving). Before, those waits added up to more than a second of a start (2026-11-15).
     * Changes still take turns (synchronized(cache)).
     */
    private val cache: java.util.concurrent.ConcurrentHashMap<String, Entry> by lazy {
        val readFrom = android.os.SystemClock.uptimeMillis()
        val map = java.util.concurrent.ConcurrentHashMap<String, Entry>(runCatching { db.loadRatings() }.getOrElse { HashMap() })
        android.util.Log.i("GlintSpeed", "start saved answers read: ${map.size} in ${android.os.SystemClock.uptimeMillis() - readFrom} ms")
        if (cacheFile.exists()) {
            val old = readOldFile()
            val moved = runCatching { db.writeRatings(old.filterKeys { !map.containsKey(it) }) }.isSuccess
            for ((k, e) in old) if (!map.containsKey(k)) map[k] = e
            // Kept when the move failed: tried again at the next start, nothing lost.
            if (moved) { cacheFile.delete(); Diag.log("ratings", "saved scores moved to the database: ${old.size}") }
        }
        map
    }

    private fun readOldFile(): HashMap<String, Entry> {
        val map = HashMap<String, Entry>()
        runCatching {
            val o = JSONObject(cacheFile.readText())
            for (k in o.keys()) {
                val e = o.getJSONObject(k)
                map[k] = Entry(
                    e.optString("i").takeIf { it.isNotEmpty() && it != "null" },
                    if (e.isNull("t") || !e.has("t")) null else e.optInt("t"),
                    e.optLong("a"),
                    runCatching { How.valueOf(e.optString("h")) }.getOrDefault(How.NONE),
                    e.optString("r").takeIf { it.isNotEmpty() && it != "null" },
                    e.optString("v").takeIf { it.isNotEmpty() && it != "null" },
                    e.has("v"),
                    e.optInt("y", 0),
                    e.optString("w").takeIf { it.isNotEmpty() && it != "null" },
                    e.has("w"),
                    e.optString("ps").takeIf { it.isNotEmpty() && it != "null" },
                    e.has("ps"),
                )
            }
        }
        return map
    }

    /** Everything changed so far is written before this returns (the library backup copies the database). */
    internal fun flush() {
        save()
        runCatching { saver.submit { }.get() }
    }

    /** "pl:TYPE:id" -> TMDB's name (titles that aren't Arabic); read in the background, refreshed now and then. */
    @Volatile private var tmdbNameMap: Map<String, String> = emptyMap()
    @Volatile private var tmdbNamesAt = 0L

    /**
     * TMDB's name for a title whose provider name is Arabic but which isn't an Arabic show (owner,
     * 2026-11-13); null when not known. Never reads the database on the caller's thread.
     */
    fun tmdbName(type: ContentType, id: String): String? {
        val now = System.currentTimeMillis()
        // Not before the saved answers are in memory: both are long reads of the library, and the
        // saved answers come first at start (20 Nov: read side by side, each took twice as long).
        if (loaded && now - tmdbNamesAt > 5 * 60_000L) {
            tmdbNamesAt = now
            Thread {
                runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) }
                runCatching { db.tmdbNames() }.getOrNull()?.let { tmdbNameMap = it }
                runCatching { db.otherLanguageTitles() }.getOrNull()?.let { otherLanguage = it }
                runCatching { db.originalNames() }.getOrNull()?.let { originalMap = it }
            }.start()
        }
        return tmdbNameMap[cacheKey(type, id)]
    }

    /** Titles made in a language other than Arabic, English or Turkish; read with the names above. */
    @Volatile private var otherLanguage: Set<String> = emptySet()

    /** True for a title made in another language than Arabic, English or Turkish: its English name is shown. */
    fun inOtherLanguage(type: ContentType, id: String): Boolean = cacheKey(type, id) in otherLanguage

    /** The names read now, when they haven't been yet (for search; off the screen's thread). */
    fun tmdbNamesNow() {
        if (tmdbNameMap.isNotEmpty()) return
        runCatching { db.tmdbNames() }.getOrNull()?.let { tmdbNameMap = it; tmdbNamesAt = System.currentTimeMillis() }
        runCatching { db.otherLanguageTitles() }.getOrNull()?.let { otherLanguage = it }
        runCatching { db.originalNames() }.getOrNull()?.let { originalMap = it }
    }

    /** "pl:TYPE:id" -> the name in its own language, for Turkish and Arabic works (owner, 28 Nov). */
    @Volatile private var originalMap: Map<String, String> = emptyMap()

    /** A Turkish or Arabic work's name in its own language; null when not known (then the English one is shown). */
    fun originalName(type: ContentType, id: String): String? {
        tmdbName(type, id)
        return originalMap[cacheKey(type, id)]
    }

    /** TMDB's names for many titles at once (search): the playlist is looked up once, not for each title. */
    fun tmdbNameLookup(): (ContentType, String) -> String? {
        // Not read yet: asked for now (in the background), there from the next search on.
        if (tmdbNameMap.isEmpty()) tmdbName(ContentType.MOVIE, "")
        val names = tmdbNameMap
        val prefix = "${Prefs.activeIdNow(app) ?: "legacy"}:"
        return { type, id -> names[prefix + type.name + ":" + id] }
    }

    /** The database changed underneath (a restore, a clear, an undo): memory is read again from it. */
    internal fun reload() {
        val fresh = runCatching { db.loadRatings() }.getOrElse { return }
        // Answers put in memory but not written yet stay (and stay to be written): a fill answer that
        // arrives while the library is taken in is never lost (main session's review, 25 Nov).
        synchronized(cache) { mergeAfterReload(cache, fresh, dirty); nextBest = null; best = null }
        buildBest()
        refIndex = null
        Clues.refresh()   // a restore or Undo may bring a name list in, or take one away
        scoresVersion++
        synchronized(topLock) { topMemo = null }
    }

    /** Memory read again from the database, keeping the entries still waiting to be written ([pending]). Plain; unit tested. */
    internal fun mergeAfterReload(cache: MutableMap<String, Entry>, fresh: Map<String, Entry>, pending: Set<String>) {
        val waiting = pending.associateWith { cache[it] }
        cache.clear()
        cache.putAll(fresh)
        for ((k, e) in waiting) if (e != null) cache[k] = e else cache.remove(k)
    }

    /** Titles changed (or removed) since the last save. Guarded by [cache]. */
    private val dirty = HashSet<String>()

    /**
     * Saves the changed titles soon, on one background thread: changes made close together are written
     * in one go, only the rows that changed (the old file was rewritten whole each time).
     */
    private fun save() {
        if (!saveQueued.compareAndSet(false, true)) return
        saver.execute {
            Thread.sleep(400)
            saveQueued.set(false)
            val rows = synchronized(cache) {
                val m = HashMap<String, Entry?>(dirty.size * 2)
                for (k in dirty) m[k] = cache[k]
                dirty.clear()
                m
            }
            if (rows.isEmpty()) return@execute
            runCatching { db.writeRatings(rows) }.onFailure {
                // Not written: kept for the next save.
                synchronized(cache) { dirty.addAll(rows.keys) }
                Diag.log("ratings", "save failed: ${it.javaClass.simpleName}")
            }
        }
    }

    private val saveQueued = java.util.concurrent.atomic.AtomicBoolean(false)

    /** The one thread that writes the ratings' files ([RatingsExtras] too). */
    internal val saver: java.util.concurrent.ExecutorService = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, SAVER_NAME) }

    /** One title of one playlist. */
    private fun cacheKey(type: ContentType, id: String) = "${Prefs.activeIdNow(app) ?: "legacy"}:${type.name}:$id"

    /** The key a title is saved under (this playlist, type, id); shared with [RatingsExtras]. */
    fun keyOf(type: ContentType, id: String) = cacheKey(type, id)

    // ---- Lists built from saved scores ----

    /** A title's saved IMDb score as a number (0 when none): sorting and Top rated. */
    fun scoreOf(item: StreamItem): Double = known(item.type, item.ratingId ?: item.id)?.imdb?.toDoubleOrNull() ?: 0.0

    /** Bumped whenever saved scores change: lists made from them are made again. */
    @Volatile private var scoresVersion = 0L

    /**
     * Each item's IMDb score and Rotten Tomatoes score (0 when none) in one pass, with no lock and the
     * open playlist read once. Looking titles up one by one inside a sort read the playlist and made a
     * new name for every comparison: hundreds of thousands for 21,815 movies, which froze a TV that was
     * short of memory for 22 s (diagnostics report, 2026-11-07).
     */
    private fun scoreArrays(items: List<StreamItem>): Pair<DoubleArray, IntArray> {
        val imdb = DoubleArray(items.size)
        val rt = IntArray(items.size)
        if (!showScores) return imdb to rt
        val prefix = "${Prefs.activeIdNow(app) ?: "legacy"}:"
        for (i in items.indices) {
            val it = items[i]
            val e = cache[prefix + it.type.name + ":" + (it.ratingId ?: it.id)] ?: continue
            imdb[i] = e.imdb?.toDoubleOrNull() ?: 0.0
            rt[i] = e.tomatoes ?: 0
        }
        return imdb to rt
    }

    /** The last Top rated list made: made again only for another list, playlist or new scores. */
    private var topMemo: Triple<List<StreamItem>, String, List<StreamItem>>? = null
    private val topLock = Any()

    /**
     * Top rated: IMDb 7.5 and up among [all], best first (ties: Rotten Tomatoes). Saved scores only.
     * Can take a moment on a big playlist: call it off the main thread.
     */
    fun topRated(all: List<StreamItem>, limit: Int = Int.MAX_VALUE): List<StreamItem> {
        if (!showScores) return emptyList()
        val stamp = "${Prefs.activeIdNow(app)}:$scoresVersion"
        synchronized(topLock) { topMemo?.takeIf { it.first === all && it.second == stamp }?.let { return it.third.take(limit) } }
        val (imdb, rt) = scoreArrays(all)
        val seen = HashSet<String>()
        val result = all.indices
            .filter { all[it].type != ContentType.LIVE && imdb[it] >= 7.5 && seen.add("${all[it].type.name}:${all[it].id}") }
            .sortedWith(compareByDescending<Int> { imdb[it] }.thenByDescending { rt[it] })
            .map { all[it] }
        synchronized(topLock) { topMemo = Triple(all, stamp, result) }
        return result.take(limit)
    }

    /** The TV is short of memory: let go of what can be made again (the name index, Top rated). */
    fun trimMemory() {
        synchronized(nameIndexLock) { nameIndex = null }
        synchronized(topLock) { topMemo = null }
    }

    /**
     * The full MDBList answer for a title already matched (its saved id), with recommendations, for
     * [RatingsExtras]; also refreshes the title's scores. Null when not matched, no lookups left or offline.
     */
    internal suspend fun fullAnswer(type: ContentType, id: String): JSONObject? {
        val k = key ?: return null
        if (!active || System.currentTimeMillis() < blockedUntil() || left() < 1) return null
        val e = entry(type, id) ?: return null
        val ref = e.ref ?: return null
        if (e.how == How.WRONG) return null
        return lock.withLock {
            withContext(Dispatchers.IO) {
                val (code, body) = runCatching { get("/$ref", k, "append_to_response" to "recommendations") }.getOrDefault(-1 to null)
                if (code != 200 || body == null) return@withContext null
                // An unexpected answer (an error page, an outage) is "nothing new", never a crash.
                val media = runCatching { JSONObject(body) }.getOrNull() ?: return@withContext null
                put(type, id, entryFrom(media, e.how, ref))
                media
            }
        }
    }

    /**
     * A title's saved answer. On the screen's thread before the saved answers are in memory: none
     * (yet), never a wait (20 Nov: the hero's first title waited about 8 s here on the TV, the
     * screen frozen, while every saved answer of two playlists was read). [onLoaded] tells when.
     */
    private fun entry(type: ContentType, id: String): Entry? {
        if (!loaded && android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            // The titles on screen read their own answer at once (the hero's chips and the cards'
            // scores: 20 Nov, they waited 6-9 s), each once, kept until everything is in memory.
            val key = cacheKey(type, id)
            early[key]?.let { return it }
            if (key in earlyNone) return null
            if (early.size + earlyNone.size >= EARLY_MAX) return null
            // Read on its own thread and waited for a moment only: the screen never stands behind a busy library
            // (21 Dec). Late: not known yet, and remembered for the next ask.
            if (earlyLate?.isDone == false) return null
            val asked = runCatching {
                earlyReader.submit(java.util.concurrent.Callable { db.loadOne(key).also { e -> if (e != null) early[key] = e else earlyNone.add(key) } })
            }.getOrNull() ?: return null
            return try {
                asked.get(EARLY_WAIT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
            } catch (e: java.util.concurrent.TimeoutException) { earlyLate = asked; null } catch (e: Exception) { null }
        }
        return cache[cacheKey(type, id)]
    }

    /** At most this many titles read alone before [loaded]: the hero and what is on screen, never a whole grid. */
    private const val EARLY_MAX = 240

    /** Of those, what [readAhead] may read: the rest is kept for what the screen asks for itself. */
    private const val AHEAD_MAX = 160

    /**
     * The saved answers of the titles Home's saved page will show, read one by one before everything is in
     * memory, off the screen's thread: the cards then find them here instead of each reading the library
     * itself while it is drawn (17 Dec: the detector named this read first, at every start).
     */
    fun readAhead(items: List<StreamItem>) {
        val t0 = android.os.SystemClock.elapsedRealtime()
        var read = 0
        var met = 0
        for (item in items) {
            if (loaded || early.size + earlyNone.size >= AHEAD_MAX) break
            if (item.type == ContentType.LIVE) continue
            val key = cacheKey(item.type, item.ratingId ?: item.id)
            if (early.containsKey(key) || key in earlyNone) { met++; continue }
            val e = runCatching { db.loadOne(key) }.getOrNull()
            if (e != null) early[key] = e else earlyNone.add(key)
            read++
        }
        if (BuildConfig.GLINT_TEST && read > 0) android.util.Log.i("GlintSpeed", "cards ahead: $read read, $met already there, of ${items.size} asked, in ${android.os.SystemClock.elapsedRealtime() - t0} ms${if (loaded) " (everything was in memory first)" else ""}")
    }

    /** Answers read one by one before [loaded] (dropped once everything is in memory). */
    private val early = java.util.concurrent.ConcurrentHashMap<String, Entry>()
    private const val EARLY_WAIT_MS = 120L
    @Volatile private var earlyLate: java.util.concurrent.Future<*>? = null
    private val earlyReader = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "answer-early").apply { isDaemon = true } }
    private val earlyNone: MutableSet<String> = java.util.Collections.synchronizedSet(HashSet())

    /** The title's official poster (TMDB's picture, as the scores service gives it), or null. */
    fun officialPoster(type: ContentType, id: String): String? = entry(type, id)?.poster?.takeIf { it.startsWith("http") }

    /** The title's year as the scores service knows it (for clean names when the provider gives none). */
    fun knownYear(type: ContentType, id: String): Int? = if (!loaded) null else entry(type, id)?.year?.takeIf { it > 0 }

    private fun put(type: ContentType, id: String, e: Entry) {
        synchronized(cache) { val k = cacheKey(type, id); val kept = keepKnown(cache[k], e); cache[k] = kept; dirty.add(k); noteBest(kept) }
        scoresVersion++
        save()
    }

    private fun putAll(rows: Map<String, Entry>) {
        if (rows.isEmpty()) return
        synchronized(cache) {
            for ((k, e) in rows) { val kept = keepKnown(cache[k], e); cache[k] = kept; noteBest(kept) }
            dirty.addAll(rows.keys)
        }
        scoresVersion++
        save()
    }

    /** A new answer keeps each score the saved one had for the same work and the answer lacks ([ScoreKeep], 24 Nov). */
    private fun keepKnown(old: Entry?, e: Entry): Entry {
        if (old == null || e.how == How.WRONG) return e
        val (imdb, critics) = ScoreKeep.keep(old.ref, old.imdb, old.tomatoes, e.ref, e.imdb, e.tomatoes)
        if (imdb == e.imdb && critics == e.tomatoes) return e
        return Entry(imdb, critics, e.at, e.how, e.ref, e.trailer, e.trailerChecked, e.year, e.award, e.awardChecked, e.poster, e.posterChecked)
    }

    /**
     * What all copies of one work know together: built off the screen's thread after the answers are read,
     * published whole; null until then. Read without a lock (3 Dec: a poster waited 2.5 s for a walk of the map).
     */
    @Volatile private var best: ScoreKeep.Best? = null
    /** The one being built: a change made meanwhile is noted in it too. Guarded by [cache]. */
    private var nextBest: ScoreKeep.Best? = null

    /** A change, noted at once (the caller holds [cache]'s lock). */
    private fun noteBest(e: Entry) {
        best?.note(e.ref, e.imdb, e.tomatoes)
        nextBest?.note(e.ref, e.imdb, e.tomatoes)
    }

    /** Off the screen's thread. The walk holds no lock; an entry changed during it was noted by its change. */
    private fun buildBest() {
        val b = ScoreKeep.Best()
        synchronized(cache) { nextBest = b }
        for (v in cache.values) b.fill(v.ref, v.imdb, v.tomatoes)
        synchronized(cache) { if (nextBest === b) { nextBest = null; best = b } }
    }

    /** [e]'s scores, completed from the other copies of the same work (24 Nov: one version showed the critics score, another not). */
    private fun completed(e: Entry): RatingBadges.Scores? {
        if (e.ref == null || (e.imdb != null && e.tomatoes != null) || !loaded) return e.scores
        val (imdb, critics) = (best ?: return e.scores).complete(e.ref, e.imdb, e.tomatoes)
        return RatingBadges.Scores(imdb, critics).takeIf { !it.isEmpty }
    }

    // ---- The whole-playlist fill's side ([RatingsFill]) ----

    /** For the fill's queue: 0 = nothing saved, 1 = saved but old, 2 = fresh or a wrong match (skip); and the saved reference. */
    internal fun fillState(key: String): Triple<Int, String?, Boolean> {
        val e = cache[key] ?: return Triple(0, null, false)
        return Triple(if (e.how == How.WRONG || isFresh(e)) 2 else 1, e.ref, e.scores != null)
    }

    /** Every fresh answer by its MDBList reference ("tmdb/movie/123"), from all playlists: for [sameTitle]. */
    internal fun freshByRef(): HashMap<String, Entry> {
        val map = HashMap<String, Entry>()
        for (e in cache.values) if (e.ref != null && (e.how == How.ID || e.how == How.NAME || e.how == How.TMDB) && isFresh(e)) map[e.ref] = e
        return map
    }

    /**
     * The saved answer for the same title in another playlist (or another copy in this one), to use
     * instead of asking MDBList again; null when there is none, or the list's year says the id is
     * another film's.
     */
    internal fun sameTitle(index: Map<String, Entry>, type: ContentType, ref: String, listYear: String?, how: How = How.ID): Entry? {
        val e = index[ref] ?: return null
        if (contradictsYear(type, listYear, e.year)) return null
        return Entry(e.imdb, e.tomatoes, e.at, how, e.ref, e.trailer, e.trailerChecked, e.year, e.award, e.awardChecked, e.poster, e.posterChecked)
    }

    /** Test builds: the database's size in counts ("titles, works, people, genres"), never its contents. */
    fun dbCountsForTests(): String = runCatching { db.counts().joinToString(", ") }.getOrDefault("unreadable")

    private var refIndex: Pair<Long, HashMap<String, Entry>>? = null

    /** [freshByRef], made again at most once a minute (the fill's id steps ask every 5 s). */
    internal fun freshByRefCached(): HashMap<String, Entry> {
        val now = android.os.SystemClock.uptimeMillis()
        refIndex?.let { if (now - it.first < 60_000) return it.second }
        return freshByRef().also { refIndex = now to it }
    }

    /**
     * TMDB has named this title: remembered at once, with no answer yet (the fill asks MDBList for its
     * scores next), so it is counted as found through TMDB and its page uses the id straight away.
     */
    internal fun noteTmdb(key: String, ref: String) {
        // Scores the work already has (the shared library brings them for most titles): shown at once,
        // and dated as read, so the normal refresh applies instead of asking MDBList for every title
        // matched from the library (main session's review, 25 Nov).
        synchronized(cache) { val have = cache[key]; if (have != null && have.how != How.NONE) return }
        val known = runCatching { db.workEntry(ref, How.TMDB) }.getOrNull()
        synchronized(cache) {
            val have = cache[key]
            if (have != null && have.how != How.NONE) return
            cache[key] = known ?: Entry(null, null, 0L, How.TMDB, ref)
            dirty.add(key)
        }
        save()
    }

    /**
     * The provider's own film number says a title matched on its name alone is another film: the
     * link is replaced (the earlier one is kept beside it, as when the owner chooses), and its
     * scores are asked again for the right film.
     */
    internal fun correctRef(key: String, ref: String) {
        synchronized(cache) {
            cache[key] = Entry(null, null, 0L, How.ID, ref)
            dirty.add(key)
        }
        scoresVersion++
        runCatching { db.chooseRef(key, ref) }
        save()
    }

    /** How a title was matched (full key), or null. */
    internal fun howAt(key: String): How? = cache[key]?.how

    /** Saves answers taken from [sameTitle] (full keys: playlist:TYPE:id). */
    internal fun adopt(rows: Map<String, Entry>) = putAll(rows)

    /** What one group request of the fill did. [code]: MDBList's answer (200 = fine), -1 = no connection. */
    internal class Batch(val code: Int, val found: Int, val changed: Set<String>, val badIds: List<String>)

    /**
     * The fill's group lookup: titles of one [type] and one id family ("tmdb/…" or "imdb/…"), each as
     * (provider id, MDBList reference, the list's year), in ONE request. Sent: the ids, the media type
     * and the key, nothing else. Old scores stay until new ones arrive: a title MDBList no longer
     * answers for keeps what it had.
     */
    internal fun fillBatch(playlist: String, type: ContentType, titles: List<Triple<String, String, String?>>): Batch {
        val none = Batch(0, 0, emptySet(), emptyList())
        val k = key ?: return none
        if (titles.isEmpty()) return none
        val kind = mediaType(type)
        val family = titles.first().second.substringBefore('/')
        val byRef = LinkedHashMap<String, ArrayList<Triple<String, String, String?>>>()
        for (t in titles) if (t.second.startsWith("$family/")) byRef.getOrPut(t.second.substringAfterLast('/')) { ArrayList() }.add(t)
        val ids = JSONArray()
        for (x in byRef.keys) if (family == "tmdb") x.toLongOrNull()?.let { ids.put(it) } else ids.put(x)
        val body = JSONObject().put("ids", ids).toString()
        val (code, text) = kotlinx.coroutines.runBlocking {
            lock.withLock { runCatching { request("/$family/$kind", k, body) }.getOrDefault(-1 to null) }
        }
        if (code != 200 || text == null) return Batch(code, 0, emptySet(), emptyList())
        val answers = runCatching { JSONArray(text) }.getOrNull() ?: return Batch(-2, 0, emptySet(), emptyList())
        val rows = HashMap<String, Entry>()
        val changed = HashSet<String>()
        val bad = ArrayList<String>()
        val found = HashSet<String>()
        for (i in 0 until answers.length()) {
            val media = answers.optJSONObject(i) ?: continue
            val idsObj = media.optJSONObject("ids")
            val ext = (if (family == "tmdb") listOf(idsObj?.opt("tmdb"), idsObj?.opt("tmdbid"), media.opt("tmdb_id"), media.opt("tmdbid"))
            else listOf(idsObj?.opt("imdb"), idsObj?.opt("imdbid"), media.opt("imdb_id"), media.opt("imdbid")))
                .firstNotNullOfOrNull { v -> v?.toString()?.takeIf { it.isNotEmpty() && it != "null" && it != "0" } } ?: continue
            val group = byRef[ext] ?: continue
            found.add(ext)
            for (t in group) {
                val key = "$playlist:${type.name}:${t.first}"
                val saved = cache[key]
                if (saved?.how == How.WRONG) continue
                // An id that belongs to a title of another year: left to the title's page (a name search).
                if (saved?.ref == null && contradictsYear(type, t.third, media.optInt("year", 0))) { bad.add(t.first); continue }
                rows[key] = entryFrom(media, if (saved?.how == How.NAME || saved?.how == How.TMDB) saved.how else How.ID, t.second)
                changed.add("${type.name}:${t.first}")
            }
        }
        val now = System.currentTimeMillis()
        for ((ext, group) in byRef) if (ext !in found) for (t in group) {
            val key = "$playlist:${type.name}:${t.first}"
            val saved = cache[key]
            if (saved?.how == How.WRONG) continue
            rows[key] = if (saved != null && saved.scores != null) Entry(saved.imdb, saved.tomatoes, now, saved.how, saved.ref, saved.trailer, saved.trailerChecked, saved.year, saved.award, saved.awardChecked, saved.poster, saved.posterChecked)
            else Entry(null, null, now, How.NONE, t.second)
        }
        putAll(rows)
        return Batch(200, found.size, changed, bad)
    }

    /** Posters on screen, told which titles ("TYPE:id") got new scores from the fill. */
    private val watchers = java.util.concurrent.CopyOnWriteArrayList<(Set<String>) -> Unit>()

    internal fun announce(changed: Set<String>) {
        if (changed.isEmpty() || watchers.isEmpty()) return
        main.launch { for (w in watchers) w(changed) }
    }

    /** Scores already known for a title (any age), or null. */
    fun known(type: ContentType, id: String): RatingBadges.Scores? = if (showScores) entry(type, id)?.let(::completed) else null
    /** Test builds: the whole kept record of a title (its scores, when kept, how matched). */
    fun entryForTests(type: ContentType, id: String): Entry? = if (BuildConfig.GLINT_TEST) entry(type, id) else null

    /** The title's saved id ("tmdb/movie/603", "imdb/movie/tt…"), when it was matched and not marked wrong. */
    fun refOf(type: ContentType, id: String): String? {
        // Before every saved answer is in memory, on the screen's thread: this one title is read
        // alone (a quick look, between the pages of the big read), so the hero's logo and picture
        // come at once (20 Nov: they waited for the whole read, 6-9 s).
        return entry(type, id)?.takeIf { it.how != How.WRONG }?.ref
    }

    fun how(type: ContentType, id: String): How? = if (active) entry(type, id)?.how else null

    /** MDBList's trailer link for a title, for when the provider has none. */
    fun trailer(type: ContentType, id: String): String? = if (showScores) entry(type, id)?.takeIf { it.how != How.WRONG }?.trailer else null

    /** A title found before awards were kept, by its TMDB id: its poster asks once more, in a group. */
    private fun needsAward(type: ContentType, id: String): Boolean =
        active && entry(type, id)?.let { !it.awardChecked && it.how != How.WRONG && it.ref?.startsWith("tmdb/") == true } == true

    /** A title with no picture from the provider, found before posters were kept: asked once more, in a group. */
    private fun needsPoster(item: StreamItem): Boolean =
        active && item.image.isNullOrBlank() &&
            entry(item.type, item.ratingId ?: item.id)?.let { !it.posterChecked && it.how != How.WRONG && it.ref?.startsWith("tmdb/") == true } == true

    /** MDBList's poster for a title whose own picture is missing or doesn't load; null when not known. */
    private val TMDB_SIZE = Regex("/t/p/(original|w[0-9]+)/")

    /**
     * The picture a card or page shows: with Settings > Posters on "Official (TMDB) when known", the
     * official poster for matched titles (at [width] pixels when it is a TMDB picture); else the provider's.
     */
    fun shownPoster(item: StreamItem, width: Int = 342): String? {
        val own = item.image?.takeIf { it.isNotBlank() }
        if (item.type == ContentType.LIVE || !Prefs.officialPostersNow(app)) return own
        val official = posterFor(item)?.replace(TMDB_SIZE, "/t/p/w$width/")
        return official ?: own
    }

    fun posterFor(item: StreamItem): String? {
        if (!active || item.type == ContentType.LIVE) return null
        // Before everything is in memory, a card on the screen reads its own answer alone, as its score does
        // ([entry]): Home's first cards drew the provider's poster and changed to the official one a moment
        // later, at every start (TV 11 Dec). Off the screen's thread there is no such quick look: none yet.
        if (!loaded && android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) return null
        val id = item.ratingId ?: item.id
        val e = entry(item.type, id)?.takeIf { it.how != How.WRONG } ?: return null
        // From the saved scores, or from the title's page (for titles saved before posters were kept).
        return e.poster ?: if (loaded) RatingsExtras.saved(item.type, id)?.poster else null
    }

    /** True when a lookup would ask MDBList (no saved answer still fresh: see isFresh), so it's worth getting the title's ids. */
    fun needsLookup(type: ContentType, id: String): Boolean {
        if (!active || System.currentTimeMillis() < blockedUntil()) return false
        val e = entry(type, id) ?: return true
        return e.how != How.WRONG && !isFresh(e)
    }

    /** A screen showing a list item (Home banner, info strip): its scores, asking MDBList when needed. */
    suspend fun lookupItem(api: XtreamApi, item: StreamItem, onScreen: Boolean): RatingBadges.Scores? {
        if (item.type == ContentType.LIVE || !active) return null
        if (!needsLookup(item.type, item.id)) return known(item.type, item.id)
        if (!onScreen && left() < KEEP_FOR_SCREEN) return known(item.type, item.id)
        return lookup(titleFor(api, item), onScreen)
    }

    /**
     * A poster's award ribbon: winners only, when scores show on posters. From the saved scores, or the
     * title's page extras for titles saved before awards were kept.
     */
    fun awardFor(item: StreamItem): AwardArt.Kind? {
        if (!loaded || !active || !showOnPosters || item.type == ContentType.LIVE) return null
        val id = item.ratingId ?: item.id
        val e = entry(item.type, id)?.takeIf { it.how != How.WRONG } ?: return null
        val badge = e.award ?: RatingsExtras.saved(item.type, id)?.awards?.let { RatingsExtras.awardBadge(it) }
        return AwardArt.parse(badge)?.takeIf { it.winner }?.kind
    }

    /** For posters: known scores when "Show on posters" is on (test builds: sample scores). */
    fun forPoster(context: Context, item: StreamItem): RatingBadges.Scores? {
        RatingBadges.sample(context, item.id)?.let { return it }
        if (!showOnPosters || !loaded) return null
        return known(item.type, item.ratingId ?: item.id)
    }

    /** Test builds: the shape of a full MDBList answer (field names, short values), to "RatingsMatch". */
    fun probeForTests(path: String) {
        if (!BuildConfig.DEBUG) return
        val k = key ?: return
        Thread {
            runCatching {
                val (code, body) = get(path, k, "append_to_response" to "recommendations")
                trace("probe $path -> $code")
                val o = JSONObject(body ?: return@runCatching)
                for (name in o.keys()) {
                    val v = o.opt(name)
                    val text = when (v) {
                        is JSONArray -> "[${v.length()}] " + (v.opt(0)?.let { f -> if (f is JSONObject) "{" + f.keys().asSequence().joinToString(",") + "} " + f.toString().take(160) else f.toString().take(80) } ?: "")
                        is JSONObject -> v.toString().take(220)
                        else -> v.toString().take(90)
                    }
                    trace("  $name = $text")
                }
            }.onFailure { trace("probe failed: ${it.javaClass.simpleName}") }
        }.start()
    }

    /**
     * Test builds (work list, Section 1): the largest group MDBList's batch lookup accepts, and what
     * each size costs from the day's allowance. One request per size, each with ids not asked before
     * in this probe; stops at the first refusal, a short answer, or a size that costs more than one
     * request. Logs counts only ("BatchProbe"): never ids, titles or the key.
     *   adb shell am broadcast -a com.osama.xtreamtv.debug.BATCH
     */
    fun batchProbeForTests(sizes: IntArray, kind: String = "movie") {
        if (!BuildConfig.DEBUG) return
        val k = key ?: return android.util.Log.d("BatchProbe", "no key").let { }
        Thread {
            val saved = cache.values.mapNotNull { it.ref?.takeIf { r -> r.startsWith("tmdb/$kind/") }?.substringAfterLast('/')?.toLongOrNull() }
            val pool = (saved + (550L..2500L)).distinct()
            var offset = 0
            fun remaining() = sp.getInt("u_limit", 0) - sp.getInt("u_used", 0)
            var last = -1
            for (n in intArrayOf(1) + sizes) {
                val ids = pool.drop(offset).take(n)
                offset += n
                val body = JSONObject().put("ids", JSONArray(ids)).toString()
                val started = System.currentTimeMillis()
                val (code, text) = runCatching { request("/tmdb/$kind", k, body) }.getOrElse { -1 to it.javaClass.simpleName }
                val ms = System.currentTimeMillis() - started
                val now = remaining()
                val cost = if (last >= 0) last - now else -1
                last = now
                val count = runCatching { JSONArray(text).length() }.getOrDefault(-1)
                android.util.Log.d("BatchProbe", "$kind · sent $n ids -> answer $code · ${if (count >= 0) "$count titles" else "not a list"} · " +
                    "${text?.length ?: 0} bytes · $ms ms · cost ${if (cost >= 0) "$cost request(s)" else "baseline"} · $now left today")
                if (code != 200 || count < 0) break
                if (cost > 1) { android.util.Log.d("BatchProbe", "stopped: a batch costs more than one request"); break }
                Thread.sleep(1500)
            }
            android.util.Log.d("BatchProbe", "done")
        }.start()
    }

    /** Test builds: "SERIES:123" of the titles that found nothing. */
    fun notFoundIdsForTests(): Set<String> = cache.filterValues { it.how == How.NONE }.keys.map { it.substringAfter(':') }.toSet()

    /** Test builds: forget the answers that found nothing, so the sample can try them again. */
    fun forgetNotFoundForTests(): Int {
        if (!BuildConfig.DEBUG) return 0
        val n = synchronized(cache) {
            val gone = cache.filterValues { it.how == How.NONE }.keys
            gone.forEach { cache.remove(it) }
            dirty.addAll(gone)
            gone.size
        }
        scoresVersion++
        save()
        return n
    }

    /** The owner chose which title this is: its scores, cast and story follow that title from now on. */
    fun chooseMatch(type: ContentType, id: String, ref: String) {
        val key = cacheKey(type, id)
        synchronized(cache) {
            cache[key] = Entry(null, null, 0L, How.CHOSEN, ref)
            dirty.add(key)
        }
        scoresVersion++
        runCatching { db.chooseRef(key, ref) }
        save()
        Diag.log("ratings", "a title's match was chosen by hand")
    }

    /** The match a title had before the owner chose another (to offer it again), or null. */
    fun originalMatch(type: ContentType, id: String): String? = runCatching { db.origRef(cacheKey(type, id)) }.getOrNull()

    /** The title's current match ("tmdb/movie/603"), or null. */
    fun matchOf(type: ContentType, id: String): String? = entry(type, id)?.ref

    /** Mark wrong match: no scores for this title, and never matched again. */
    fun markWrong(type: ContentType, id: String) {
        put(type, id, Entry(null, null, System.currentTimeMillis(), How.WRONG, null))
        Diag.log("ratings", "marked a wrong match")
    }

    /** Refresh saved scores: every title is asked again the next time it is shown (matches are kept). */
    fun refreshAll() {
        // One short turn each: the walk itself holds no lock.
        for (k in cache.keys) synchronized(cache) {
            val e = cache[k]
            if (e != null && e.how != How.WRONG) cache[k] = Entry(e.imdb, e.tomatoes, 0L, e.how, e.ref, e.trailer, e.trailerChecked, e.year, e.award, e.awardChecked, e.poster, e.posterChecked)
        }
        saver.execute { runCatching { db.expireRatings() } }
        RatingsFill.rebuild()
    }

    class Matching(val byId: Int, val byName: Int, val notFound: Int, val wrong: Int, val byTmdb: Int = 0)

    /** Check matching: the titles of the open playlist, by how they were matched. */
    fun matching(): Matching {
        val prefix = "${Prefs.activeIdNow(app) ?: "legacy"}:"
        // pp9 (TV, 9 Dec): Settings asked this at each step down its list, every title read each time (up to 0.35 s on
        // the screen's thread). The same titles and scores give the same answer.
        val key = "$prefix${cache.size}:$version"
        matchingMemo?.takeIf { it.first == key }?.let { return it.second }
        val list = cache.filterKeys { it.startsWith(prefix) }.values.toList()
        // A title TMDB has named but MDBList has not answered for yet is not counted: it has no answer.
        return Matching(list.count { it.how == How.ID }, list.count { it.how == How.NAME }, list.count { it.how == How.NONE }, list.count { it.how == How.WRONG },
            list.count { it.how == How.TMDB && it.at > 0 }).also { matchingMemo = key to it }
    }

    @Volatile private var matchingMemo: Pair<String, Matching>? = null

    // ---- Posters on screen ----

    // A failure while filling posters is logged, never a crash.
    private val main = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + Dispatchers.Main +
            kotlinx.coroutines.CoroutineExceptionHandler { _, e -> Diag.log("ratings", "posters: ${e.javaClass.simpleName}") },
    )

    /** Titles whose details had no id this session (not read again until the app restarts). */
    private val noId = java.util.Collections.synchronizedSet(HashSet<String>())

    /** Titles whose list id belongs to a film of another year: not asked in poster groups again this session. */
    private val wrongListId = java.util.Collections.synchronizedSet(HashSet<String>())

    /**
     * A poster list fills in the scores of the posters on screen by itself: their ids (from the list
     * when it has them, else from the title's details, read once: tmdb_id, then the backdrop number),
     * then one MDBList request for the whole group.
     * Titles without an id are left to the highlight and the details page (a name search each).
     */
    fun attachPosters(rv: androidx.recyclerview.widget.RecyclerView, adapter: ItemAdapter) {
        var job: kotlinx.coroutines.Job? = null
        var again = false
        fun schedule() {
            if (!active || !showOnPosters) return
            if (job?.isActive == true) { again = true; return }
            job = main.launch {
                kotlinx.coroutines.delay(800)
                if (!rv.isAttachedToWindow) return@launch
                val lm = rv.layoutManager as? androidx.recyclerview.widget.LinearLayoutManager ?: return@launch
                val first = lm.findFirstVisibleItemPosition()
                val last = lm.findLastVisibleItemPosition()
                if (first < 0 || last < first) return@launch
                val end = minOf(adapter.items.size, last + 1 + 8)
                val shown = adapter.items.subList(first, end).toList()
                val api = Session.api(rv.context) ?: return@launch
                val changed = fill(api, shown)
                if (changed.isNotEmpty() && rv.isAttachedToWindow) {
                    adapter.items.forEachIndexed { i, item -> if ("${item.type.name}:${item.ratingId ?: item.id}" in changed) adapter.notifyItemChanged(i, "scores") }
                }
            }
            job?.invokeOnCompletion { if (again) { again = false; main.launch { schedule() } } }
        }
        rv.addOnScrollListener(object : androidx.recyclerview.widget.RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: androidx.recyclerview.widget.RecyclerView, newState: Int) {
                if (newState == androidx.recyclerview.widget.RecyclerView.SCROLL_STATE_IDLE) schedule()
            }
        })
        adapter.registerAdapterDataObserver(object : androidx.recyclerview.widget.RecyclerView.AdapterDataObserver() {
            override fun onChanged() = schedule()
        })
        rv.post { schedule() }
        // The whole-playlist fill: only the cards on screen that got new scores are refreshed, in
        // place (the highlight stays where it is; nothing else is redrawn).
        val watcher: (Set<String>) -> Unit = watcher@{ changed ->
            if (!showOnPosters || !rv.isAttachedToWindow || rv.isComputingLayout) return@watcher
            val lm = rv.layoutManager as? androidx.recyclerview.widget.LinearLayoutManager ?: return@watcher
            val first = lm.findFirstVisibleItemPosition()
            val last = minOf(lm.findLastVisibleItemPosition(), adapter.items.size - 1)
            if (first < 0) return@watcher
            for (i in first..last) {
                val item = adapter.items[i]
                if ("${item.type.name}:${item.ratingId ?: item.id}" in changed) adapter.notifyItemChanged(i, "scores")
            }
        }
        rv.addOnAttachStateChangeListener(object : android.view.View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: android.view.View) { if (watcher !in watchers) watchers.add(watcher) }
            override fun onViewDetachedFromWindow(v: android.view.View) { watchers.remove(watcher) }
        })
        if (rv.isAttachedToWindow) watchers.add(watcher)
    }

    /** "TYPE:id" of the titles whose scores changed. */
    private suspend fun fill(api: XtreamApi, shown: List<StreamItem>): Set<String> = withContext(Dispatchers.IO) {
        val k = key ?: return@withContext emptySet()
        if (!active || left() < KEEP_FOR_SCREEN || System.currentTimeMillis() < blockedUntil()) return@withContext emptySet()
        fun rid(it: StreamItem) = it.ratingId ?: it.id
        val need = shown.filter { it.type != ContentType.LIVE && (it.note == null || it.ratingId != null) && "${it.type.name}:${rid(it)}" !in wrongListId && (needsLookup(it.type, rid(it)) || needsAward(it.type, rid(it)) || needsPoster(it)) }
            .distinctBy { "${it.type.name}:${rid(it)}" }.take(40)
        if (need.isEmpty()) return@withContext emptySet()
        // Each title's TMDB id: the list's, a saved one, or (movies) its details, read once.
        // Details are read 5 at a time (one after another took about 10 s for a screen of movies).
        val gate = kotlinx.coroutines.sync.Semaphore(5)
        val withIds = kotlinx.coroutines.coroutineScope {
            need.map { item ->
                async {
                    val id = rid(item)
                    val saved = entry(item.type, id)?.ref?.takeIf { it.startsWith("tmdb/") }?.substringAfterLast('/')
                    val key = "${item.type.name}:$id"
                    // A Continue watching card: the id from the full list, when it is loaded.
                    val listed = item.tmdb ?: if (item.ratingId != null) Session.streamCache["${item.type.name}:__all__"]?.firstOrNull { it.id == id }?.tmdb else null
                    val tmdb = listed ?: saved ?: if (key !in noId) {
                        gate.withPermit {
                            runCatching { if (item.type == ContentType.MOVIE) api.vodInfo(id).tmdb else api.seriesInfo(id).tmdb }.getOrNull()
                        }.also { if (it == null) noId.add(key) }
                    } else null
                    item to tmdb
                }
            }.map { it.await() }
        }
        val ids = HashMap<ContentType, LinkedHashMap<String, StreamItem>>()
        for ((item, tmdb) in withIds) if (tmdb != null) ids.getOrPut(item.type) { LinkedHashMap() }[tmdb] = item
        trace("posters: ${shown.size} on screen (${shown.count { it.note != null }} with a note), ${need.size} to look up, ${ids.values.sumOf { it.size }} with an id")
        val changed = HashSet<String>()
        lock.withLock {
            for ((type, group) in ids) {
                val kind = mediaType(type)
                // Same group size as the background fill: one request for everything on screen (owner, 2026-11-12).
                for (chunk in group.keys.toList().chunked(RatingsFill.BATCH)) {
                    val numbers = chunk.mapNotNull { it.toLongOrNull() }
                    if (numbers.isEmpty()) continue
                    val body = JSONObject().put("ids", JSONArray(numbers)).toString()
                    val (code, text) = runCatching { request("/tmdb/$kind", k, body) }.getOrDefault(-1 to null)
                    if (code != 200 || text == null) {
                        trace("posters: group of ${chunk.size} ${type.name} -> answer $code")
                        if (code == 429 || code == 401) return@withLock
                        continue
                    }
                    val answers = runCatching { JSONArray(text) }.getOrNull() ?: run {
                        trace("posters: group answer was not a list")
                        null
                    } ?: continue
                    if (answers.length() > 0) trace("  group answer fields: ${answers.optJSONObject(0)?.keys()?.asSequence()?.toList()} · ids: ${answers.optJSONObject(0)?.optJSONObject("ids")}")
                    val found = HashSet<String>()
                    for (i in 0 until answers.length()) {
                        val media = answers.optJSONObject(i) ?: continue
                        val idsObj = media.optJSONObject("ids")
                        val tmdb = listOf(idsObj?.opt("tmdb"), idsObj?.opt("tmdbid"), media.opt("tmdb_id"), media.opt("tmdbid"))
                            .firstNotNullOfOrNull { v -> v?.toString()?.takeIf { it.isNotEmpty() && it != "null" && it != "0" } } ?: continue
                        val item = group[tmdb] ?: continue
                        found.add(tmdb)
                        val id = rid(item)
                        // The list's id points at a film of another year: left to the title's page,
                        // which searches by name (see ask).
                        if (entry(item.type, id)?.ref == null && contradictsYear(item.type, item.year, media.optInt("year", 0))) {
                            wrongListId.add("${item.type.name}:$id")
                            continue
                        }
                        val how = entry(item.type, id)?.how?.takeIf { it == How.NAME || it == How.TMDB } ?: How.ID
                        val e = entryFrom(media, how, "tmdb/$kind/$tmdb")
                        put(item.type, id, e)
                        changed.add("${item.type.name}:$id")
                    }
                    // Ids MDBList doesn't know: nothing to show for a week (the saved id stays).
                    for (tmdb in chunk) if (tmdb !in found) group[tmdb]?.let { item ->
                        put(item.type, rid(item), Entry(null, null, System.currentTimeMillis(), How.NONE, "tmdb/$kind/$tmdb"))
                    }
                    trace("posters: group of ${chunk.size} ${type.name} -> ${found.size} found")
                }
            }
        }
        if (changed.isNotEmpty()) Diag.log("ratings", "posters: ${changed.size} found by id in a group")
        changed
    }

    // ---- Looking up ----

    /** What the lookup knows about a title. */
    class Title(
        val type: ContentType,
        val id: String,
        val name: String,
        val year: String?,
        val tmdb: String?,
        val imdb: String?,
        val poster: String?,
        /** The provider's original name, when it differs (movies: "o_name"). */
        val originalName: String? = null,
    )

    /** A title from the list, with its ids from its details when the list has none. */
    suspend fun titleFor(api: XtreamApi, item: StreamItem): Title {
        if (item.tmdb != null) return Title(item.type, item.id, item.name, item.year, item.tmdb, null, item.image)
        return if (item.type == ContentType.MOVIE) {
            val info = runCatching { api.vodInfo(item.id) }.getOrNull()
            Title(item.type, item.id, info?.name ?: item.name, item.year ?: info?.releaseDate?.let(::yearOf), info?.tmdb, info?.imdb, item.image ?: info?.cover,
                info?.originalName?.takeIf { it != (info.name ?: item.name) })
        } else {
            val info = runCatching { api.seriesInfo(item.id) }.getOrNull()
            Title(item.type, item.id, item.name, item.year ?: info?.releaseDate?.let(::yearOf), info?.tmdb, info?.imdb, item.image ?: info?.cover)
        }
    }

    private fun yearOf(text: String) = Regex("(19|20)\\d{2}").find(text)?.value

    private val lock = Mutex()

    /**
     * The title's scores: saved ones while still fresh (7 or 30 days), else asked from MDBList. [onScreen]:
     * the title is being shown now (details page, Home banner), so it may use the last lookups of the day.
     */
    suspend fun lookup(title: Title, onScreen: Boolean, fresh: Boolean = false): RatingBadges.Scores? {
        val k = key ?: return null
        if (!enabled) return null
        val saved = entry(title.type, title.id)
        if (saved != null && (saved.how == How.WRONG || (!fresh && isFresh(saved)))) return saved.scores
        if (System.currentTimeMillis() < blockedUntil()) return saved?.scores
        if (left() < (if (onScreen) 1 else KEEP_FOR_SCREEN)) return saved?.scores
        return lock.withLock {
            withContext(Dispatchers.IO) {
                // Another screen may have asked while this one waited.
                if (!fresh) entry(title.type, title.id)?.takeIf { isFresh(it) }?.let { return@withContext it.scores }
                val known = saved?.ref ?: runCatching { db.refOf(cacheKey(title.type, title.id)) }.getOrNull()
                val result = runCatching { ask(k, title, known) }.getOrNull() ?: return@withContext saved?.scores
                put(title.type, title.id, result)
                Diag.log("ratings", when (result.how) {
                    How.ID -> "found by id"
                    How.NAME -> "found by name and year"
                    How.TMDB -> "found through TMDB"
                    else -> "not found"
                })
                result.scores
            }
        }
    }

    private fun mediaType(type: ContentType) = if (type == ContentType.MOVIE) "movie" else "show"

    /**
     * Test builds only: how each title was matched, to the emulator's own log ("RatingsMatch"). Titles
     * and poster file names, never the key, addresses or whole links. Never in diagnostics reports.
     */
    private fun trace(text: String) {
        if (BuildConfig.DEBUG) android.util.Log.d("RatingsMatch", text)
    }

    /** Null when MDBList couldn't be asked (no network, limit, bad key): try again later. */
    private fun ask(key: String, t: Title, ref: String?): Entry? {
        val kind = mediaType(t.type)
        val label = "${t.type.name} \"${t.name}\""
        // No id anywhere, and a TMDB key: TMDB recognises it by name, year and poster (the same rule
        // as the whole-playlist fill), before MDBList's own name search is tried.
        val fromTmdb = if (ref == null && t.tmdb == null && t.imdb == null) tmdbRef(t, kind, label) else null
        val idRef = ref ?: t.tmdb?.let { "tmdb/$kind/$it" } ?: t.imdb?.let { "imdb/$kind/$it" } ?: fromTmdb
        if (idRef != null) {
            val (code, body) = get("/$idRef", key)
            if (code == 200 && body != null) {
                val media = JSONObject(body)
                // The provider's id is checked against the title's year (a saved match is not): an id
                // pointing at another film ("Blade Runner 2049" carrying the 1982 film's id) is replaced
                // by a search by name.
                if (ref == null && contradictsYear(t.type, t.year, media.optInt("year", 0))) {
                    trace("$label · by id $idRef -> year ${media.optInt("year")} isn't ${t.year}: searched by name instead")
                    return if (findByName) byName(key, t) else Entry(null, null, System.currentTimeMillis(), How.NONE, null)
                }
                val how = when {
                    fromTmdb != null -> How.TMDB
                    ref != null && t.tmdb == null && t.imdb == null -> entry(t.type, t.id)?.how?.takeIf { it == How.TMDB || it == How.CHOSEN } ?: How.NAME
                    else -> How.ID
                }
                return entryFrom(media, how, idRef)
                    .also { trace("$label · by id $idRef -> imdb ${it.imdb ?: "-"} · rt ${it.tomatoes ?: "-"}") }
            }
            trace("$label · by id $idRef -> answer $code")
            if (code != 404) return null
            if (ref != null || !findByName) return Entry(null, null, System.currentTimeMillis(), How.NONE, null)
        }
        if (!findByName) return Entry(null, null, System.currentTimeMillis(), How.NONE, null).also { trace("$label · no id, Find by name off") }
        return byName(key, t) ?: return null
    }

    /** A title's page asking TMDB which movie or series it is; what TMDB says about it is kept. Null when not recognised. */
    private fun tmdbRef(t: Title, kind: String, label: String): String? {
        if (!Tmdb.usable || !Tmdb.canTry(t.name, t.year, t.poster)) return null
        val f = Tmdb.lookup(t.type, t.name, t.year, t.poster).found ?: return null.also { trace("$label · no id: TMDB by name -> not recognised") }
        runCatching {
            db.putDetail(cacheKey(t.type, t.id), f.toDetail())
            if (f.sure) db.markSure(cacheKey(t.type, t.id))
        }
        trace("$label · no id: TMDB by name -> recognised")
        Diag.log("ratings", "recognised by TMDB")
        return "tmdb/$kind/${f.id}"
    }

    /**
     * By name, safest first. Names tried in order, each only when the one before found nothing:
     * 1. the name cleaned as before (what matched until 2026-11-06 still matches the same way);
     * 2. the name cleaned further (a bare year at the end, "Multi"/"VF"/… tags, dots between words);
     * 3. movies: the original name the provider gives ("o_name": "La Guerre des étoiles" -> "Star Wars").
     * With a year: exactly one MDBList title with the same name and year (a year either side only when
     * none has the exact year); the poster needn't be the same (a series has several official posters).
     * Without a year: the same name and the identical poster file (2026-11-06, a provider that leaves
     * series years empty but uses TMDB's own posters). At most 6 MDBList requests for one title.
     */
    private fun byName(key: String, t: Title): Entry? {
        val none = Entry(null, null, System.currentTimeMillis(), How.NONE, null)
        val posterFile = fileName(t.poster)
        val kind = mediaType(t.type)
        var asked = 0
        val tried = HashSet<String>()
        val names = buildList {
            add(cleanName(t.name))
            add(cleanFurther(t.name))
            t.originalName?.let { add(cleanName(it)); add(cleanFurther(it)) }
        }
        for ((name, nameYear) in names) {
            // Exactly the same text tried already (not "the same once punctuation is dropped":
            // "Glass.Heart" and "Glass Heart" are different searches).
            if (name.length < 2 || !tried.add(name.lowercase())) continue
            val year = t.year ?: nameYear
            val label = "${t.type.name} \"${t.name}\" -> searched \"$name\""
            if (year == null && posterFile == null) { trace("$label · no year and no poster: not searched"); continue }
            if (asked >= 6) break
            val params = if (year != null) arrayOf("query" to name, "year" to year, "limit" to "10") else arrayOf("query" to name, "limit" to "10")
            val (code, body) = get("/search/$kind", key, *params)
            asked++
            if (code != 200 || body == null) {
                trace("$label ${year ?: "(no year)"} · search answer $code")
                if (code == 404) continue else return null
            }
            val results = JSONObject(body).optJSONArray("search") ?: JSONArray()
            val all = (0 until results.length()).mapNotNull { results.optJSONObject(it) }
            trace("$label ${year ?: "(no year)"} · ${all.size} results: " + all.take(6).joinToString(" | ") { "${it.optString("title")} (${it.optString("year")})" })
            val sameName = all.filter { r -> normal(r.optString("title")) == normal(name) }
            if (year != null) {
                val y = year.toInt()
                val exact = sameName.filter { it.optInt("year") == y }
                val same = exact.ifEmpty { sameName.filter { kotlin.math.abs(it.optInt("year") - y) == 1 } }
                if (same.size != 1) { trace("  -> ${same.size} with that name and year"); continue }
                val idRef = idRefOf(same[0], kind) ?: run { trace("  -> one match but no id in it"); null } ?: continue
                val (c2, b2) = get("/$idRef", key)
                asked++
                if (c2 != 200 || b2 == null) { trace("  -> title answer $c2"); if (c2 == 404) continue else return null }
                val media = JSONObject(b2)
                val poster = if (posterFile != null && fileName(media.optString("poster")) == posterFile) "same poster" else "other poster"
                return entryFrom(media, How.NAME, idRef).also { trace("  -> MATCHED $idRef ($poster, year ${same[0].optInt("year")}) · imdb ${it.imdb ?: "-"} · rt ${it.tomatoes ?: "-"}") }
            }
            // No year: each title with exactly this name, until one has the identical poster file.
            if (sameName.isEmpty()) { trace("  -> none with that name"); continue }
            for (hit in sameName.take(3)) {
                if (asked >= 6) break
                val idRef = idRefOf(hit, kind) ?: continue
                val (c2, b2) = get("/$idRef", key)
                asked++
                if (c2 != 200 || b2 == null) { if (c2 == 404) continue else return null }
                val media = JSONObject(b2)
                val theirs = fileName(media.optString("poster"))
                if (theirs == posterFile) {
                    return entryFrom(media, How.NAME, idRef).also { trace("  -> MATCHED $idRef (no year, same poster, year ${hit.optInt("year")}) · imdb ${it.imdb ?: "-"} · rt ${it.tomatoes ?: "-"}") }
                }
                trace("  -> ${hit.optString("title")} (${hit.optInt("year")}): poster differs (ours $posterFile · theirs $theirs)")
            }
        }
        return none.also { trace("${t.type.name} \"${t.name}\" -> not matched") }
    }

    /**
     * True when the provider's year and MDBList's year clearly disagree: more than a year apart for a
     * film; for a series only when MDBList's is later (providers often give the latest season's year,
     * MDBList the first). Unknown years never disagree.
     */
    private fun contradictsYear(type: ContentType, providerYear: String?, theirs: Int): Boolean {
        val ours = providerYear?.toIntOrNull() ?: return false
        if (theirs <= 0) return false
        return if (type == ContentType.MOVIE) kotlin.math.abs(theirs - ours) > 1 else theirs > ours + 1
    }

    private fun idRefOf(hit: JSONObject, kind: String): String? {
        val ids = hit.optJSONObject("ids")
        val tmdb = ids?.optString("tmdb")?.takeIf { it.isNotEmpty() && it != "null" } ?: ids?.optString("tmdbid")?.takeIf { it.isNotEmpty() && it != "null" }
        val imdb = ids?.optString("imdb")?.takeIf { it.startsWith("tt") } ?: ids?.optString("imdbid")?.takeIf { it.startsWith("tt") }
        return tmdb?.let { "tmdb/$kind/$it" } ?: imdb?.let { "imdb/$kind/$it" }
    }

    /**
     * The second try (only when [cleanName] found nothing): "Monster Hunter 2020 Multi" -> ("Monster
     * Hunter", "2020"); "Glass.Heart" -> "Glass Heart"; language and version tags removed. "S.W.A.T."
     * and "Mr. Robot" keep their dots; "Blade Runner 2049" was already tried whole by [cleanName].
     */
    fun cleanFurther(raw: String): Pair<String, String?> {
        val (first, year0) = cleanName(raw)
        var s = first
        // A language tag joined with an underscore: "EN_The Hateful Eight".
        s = s.replace(RX_UNDERSCORE_TAG, "")
        s = s.replace(RX_VERSION_TAGS, " ")
        // Dots between two words of 2+ letters: "Glass.Heart" (not "S.W.A.T.", not "Mr. Robot").
        s = s.replace(RX_WORD_DOT, " ")
        s = s.replace(RX_SPACES, " ").trim()
        var year = year0
        // A bare year at the end: "Monster Hunter 2020".
        RX_TRAILING_YEAR.find(s)?.let { m ->
            if (year == null) year = m.groupValues[2]
            s = m.groupValues[1]
        }
        s = s.replace(RX_SPACES, " ").trim(' ', '-', '|', ':')
        return (if (s.isEmpty()) first else s) to year
    }

    /**
     * Trending titles that are not in the playlist (Package 3): IMDb, Tomatoes and the trailer for
     * these TMDB ids, in one batch request per kind. Nothing is saved to the notebook. Off the main thread.
     */
    fun scoresForTmdb(type: ContentType, tmdbIds: List<String>): Map<String, Entry> {
        val k = key ?: return emptyMap()
        if (!active || tmdbIds.isEmpty()) return emptyMap()
        val kind = mediaType(type)
        val numbers = tmdbIds.mapNotNull { it.toLongOrNull() }.take(RatingsFill.BATCH)
        val body = JSONObject().put("ids", JSONArray(numbers)).toString()
        val (code, text) = runCatching { request("/tmdb/$kind", k, body) }.getOrDefault(-1 to null)
        if (code != 200 || text == null) return emptyMap()
        val answers = runCatching { JSONArray(text) }.getOrNull() ?: return emptyMap()
        val out = HashMap<String, Entry>()
        for (i in 0 until answers.length()) {
            val media = answers.optJSONObject(i) ?: continue
            val idsObj = media.optJSONObject("ids")
            val tmdb = listOf(idsObj?.opt("tmdb"), idsObj?.opt("tmdbid"), media.opt("tmdb_id"), media.opt("tmdbid"))
                .firstNotNullOfOrNull { v -> v?.toString()?.takeIf { it.isNotEmpty() && it != "null" && it != "0" } } ?: continue
            out[tmdb] = entryFrom(media, How.ID, "tmdb/$kind/$tmdb")
        }
        return out
    }

    private fun entryFrom(media: JSONObject, how: How, ref: String): Entry {
        var imdb: String? = null
        var tomatoes: Int? = null
        val ratings = media.optJSONArray("ratings") ?: JSONArray()
        for (i in 0 until ratings.length()) {
            val r = ratings.optJSONObject(i) ?: continue
            val source = r.optString("source")
            // MDBList sometimes leaves a critics "value" empty while its "score" (0-100, the same
            // percent for Rotten Tomatoes) is there (20 Nov: Interstellar came with IMDb and no critics).
            val value = (if (r.isNull("value")) Double.NaN else r.optDouble("value", Double.NaN)).let { v ->
                if (v.isNaN() && source == "tomatoes" && !r.isNull("score")) r.optDouble("score", Double.NaN) else v
            }
            if (value.isNaN() || value <= 0.0) continue
            when (source) {
                "imdb" -> imdb = "%.1f".format(java.util.Locale.US, value)
                "tomatoes" -> tomatoes = value.toInt().coerceIn(0, 100)
            }
        }
        // The trailer comes in the same answer: a YouTube link (used when the provider has none).
        val trailer = media.optString("trailer").takeIf { it.startsWith("http") && ("youtube" in it || "youtu.be" in it) }
        return Entry(imdb, tomatoes, System.currentTimeMillis(), how, ref, trailer, year = media.optInt("year", 0),
            award = RatingsExtras.awardBadge(media.optString("awards").takeIf { it.isNotBlank() && it != "null" }),
            // The poster the language rule chose stays (6 Dec): MDBList's is an English one.
            poster = runCatching { db.rulePoster(ref) }.getOrNull() ?: media.optString("poster").takeIf { it.startsWith("http") })
    }

    /** "EN - The Matrix (1999) 4K" -> ("The Matrix", "1999"). */
    fun cleanName(raw: String): Pair<String, String?> {
        var s = raw.trim()
        val year = RX_BRACKET_YEAR.find(s)?.groupValues?.get(1)
        s = s.replace(RX_BRACKETS, " ")
        // A language or quality tag in front: "EN - ", "|AR| ", "4K - " (a colon is left: "IT: Chapter Two").
        s = s.replace(RX_FRONT_TAG, "")
        s = s.replace(RX_QUALITY_TAGS, " ")
        s = s.replace(RX_ARABIC_TAGS, " ")
        // "Bayoumi Afandi بيومي افندي": the same name twice; MDBList knows the English one.
        val latin = s.count { it in 'A'..'Z' || it in 'a'..'z' }
        val arabic = s.count { it in '\u0600'..'\u06FF' }
        if (latin >= 3 && arabic > 0) s = s.replace(RX_ARABIC_WORDS, " ")
        s = s.replace(RX_SPACES, " ").trim(' ', '-', '|', ':')
        return s to year
    }

    private fun normal(s: String) = s.lowercase().replace("&", "and").replace(RX_NOT_LETTERS, "")

    // The name-cleaning patterns, made once. Made again for every name, cleaning a 21,815-movie list for
    // More like this kept two threads busy for over a minute and filled the memory with throwaway
    // objects (2026-11-07: the row never appeared on the TV).
    private val RX_UNDERSCORE_TAG = Regex("^(?:[A-Z]{2,3})_+")
    private val RX_VERSION_TAGS = Regex("\\b(MULTI|VFF|VFQ|VF|VOSTFR|VOST|TRUEFRENCH|SUBFRENCH|FRENCH|DUAL|LATINO|CASTELLANO)\\b", RegexOption.IGNORE_CASE)
    private val RX_WORD_DOT = Regex("(?<=\\p{L}{2})\\.(?=\\p{L}{2})")
    private val RX_SPACES = Regex("\\s+")
    private val RX_TRAILING_YEAR = Regex("^(.*\\S)\\s+((?:19|20)\\d{2})$")
    private val RX_BRACKET_YEAR = Regex("[(\\[]((?:19|20)\\d{2})[)\\]]")
    private val RX_BRACKETS = Regex("[(\\[][^)\\]]*[)\\]]")
    private val RX_FRONT_TAG = Regex("^\\s*\\|?\\s*(?:[A-Z]{2,3}|4K|UHD|FHD|HD)\\s*[-|]\\s*")
    private val RX_QUALITY_TAGS = Regex("\\b(4K|UHD|FHD|HD|SD|HEVC|H265|MULTI[- ]?SUB|VOSTFR|DUBBED|SUBBED|V\\.?[0-9]{1,2})\\b", RegexOption.IGNORE_CASE)
    private val RX_ARABIC_TAGS = Regex("(مدبلج|مدبلجة|مترجم|مترجمة)")
    private val RX_ARABIC_WORDS = Regex("[\\u0600-\\u06FF]+")
    private val RX_NOT_LETTERS = Regex("[^\\p{L}\\p{N}]+")

    /** A name to compare titles by: tags, years and punctuation left out ("The Matrix (1999) 4K" -> "thematrix"). */
    fun nameKey(name: String) = normal(cleanFurther(name).first)

    /**
     * Name -> title for a whole list, made once per list (cleaning 20,000 names took seconds per page).
     * Only the list in use is kept (found by the list itself, not by comparing 20,000 items): keeping
     * several 20,000-title lists in memory was too much for TV sticks.
     */
    private var nameIndex: Pair<List<StreamItem>, Map<String, StreamItem>>? = null
    private val nameIndexLock = Any()

    /** Only one index is made at a time: a second asker waits for it instead of making it again. */
    private val nameIndexBuild = Any()

    fun nameIndex(all: List<StreamItem>): Map<String, StreamItem> {
        synchronized(nameIndexLock) { nameIndex?.takeIf { it.first === all }?.let { return it.second } }
        synchronized(nameIndexBuild) {
            synchronized(nameIndexLock) { nameIndex?.takeIf { it.first === all }?.let { return it.second } }
            val map = HashMap<String, StreamItem>(all.size * 2)
            for (s in all) nameKey(s.name).takeIf { it.length >= 3 }?.let { map.putIfAbsent(it, s) }
            synchronized(nameIndexLock) { nameIndex = all to map }
            return map
        }
    }

    /** "https://image.tmdb.org/t/p/w600/AbC123.jpg" -> "abc123"; null for none or too short to trust. */
    private fun fileName(url: String?): String? {
        val path = url?.substringBefore('?')?.trimEnd('/') ?: return null
        val name = path.substringAfterLast('/').substringBeforeLast('.').lowercase()
            .replace(Regex("[_-](big|small|medium|large|original|thumb|w\\d+|\\d+x\\d+)$"), "")
        return name.takeIf { it.length >= 10 }
    }

    /** Test the key: true when it works (and today's usage is saved), false when refused, null when unreachable. */
    suspend fun test(candidate: String): Boolean? = withContext(Dispatchers.IO) {
        runCatching {
            val (code, body) = get("/user", candidate.trim())
            when {
                code == 200 && body != null -> {
                    val o = JSONObject(body)
                    val limit = o.optInt("api_requests", 0)
                    if (limit > 0) saveUsage(o.optInt("api_requests_count", 0), limit, null)
                    sp.edit().putBoolean("key_ok", true).apply()
                    true
                }
                code == 401 || code == 403 -> false
                else -> null
            }
        }.getOrNull()
    }

    /** GET on MDBList. The key goes in the address MDBList asks for; it is never logged. */
    private fun get(path: String, key: String, vararg params: Pair<String, String>): Pair<Int, String?> = request(path, key, null, *params)

    /** GET, or POST with a JSON [body] (the batch lookup, which MDBList counts as one read). */
    private fun request(path: String, key: String, body: String?, vararg params: Pair<String, String>): Pair<Int, String?> {
        val query = (params.toList() + ("apikey" to key)).joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }
        val base = if (BuildConfig.DEBUG) baseForTests ?: BASE else BASE
        val builder = okhttp3.Request.Builder().url("$base$path?$query")
            .header("User-Agent", "XtreamTV/${BuildConfig.VERSION_NAME}")
            .header("Accept", "application/json")
        if (body != null) builder.post(body.toByteArray(Charsets.UTF_8).toRequestBody("application/json".toMediaType()))
        // The shared connection pool (Http, fd18).
        Http.mdblist.newCall(builder.build()).execute().use { response ->
            val code = response.code
            // The saved key refused (changed or deleted on mdblist.com): Settings shows it.
            if (code == 401 && key == Ratings.key) sp.edit().putBoolean("key_ok", false).apply()
            val limit = response.header("X-RateLimit-Limit")?.toIntOrNull()
            val remaining = response.header("X-RateLimit-Remaining")?.toIntOrNull()
            val reset = response.header("X-RateLimit-Reset")?.toLongOrNull()?.times(1000)
            if (limit != null && remaining != null && code != 429) saveUsage(limit - remaining, limit, reset)
            if (code == 429) {
                val wait = response.header("Retry-After")?.toLongOrNull()?.times(1000) ?: 60_000L
                sp.edit().putLong("blocked_until", System.currentTimeMillis() + wait).apply()
                Diag.log("ratings", "MDBList limit reached")
                return code to null
            }
            val text = if (code in 200..299) Http.text(response) else null
            return code to text
        }
    }
}
