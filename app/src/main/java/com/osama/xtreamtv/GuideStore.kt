package com.osama.xtreamtv

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject

/**
 * One store of programme listings for every playlist (Foundations fd13, was l11).
 *
 * Listings are kept by the channel's guide id ([Channels.guideId]: the provider's `epg_channel_id`),
 * not by playlist or stream number, so a channel that two playlists both have is read once and
 * shown the same in both. Its own small file (`guide.db`), apart from the ratings notebook.
 *
 * - [put]: a channel's programmes as a server sent them (the short guide's "now and next", or the
 *   full guide). They replace what was kept for the same hours; the rest stays.
 * - [listing], [nowNext]: what is kept, oldest first.
 * - [needsFetch]: whether to ask the server again ([Guide.needsFetch] has the rule).
 * - [cleanUp]: programmes that ended more than [Guide.KEEP_PAST_DAYS] days ago go; over
 *   [Guide.MAX_PROGRAMMES], the channels looked at longest ago go first.
 *
 * The rule parts (reading the server's answer, the text in base64, merging, freshness) are in
 * [Guide], with no Android classes, so the unit tests run them on any computer (`GuideRulesTest`).
 */
class GuideStore private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "guide.db", null, 1) {

    companion object {
        @Volatile private var instance: GuideStore? = null
        fun get(context: Context): GuideStore =
            instance ?: synchronized(this) { instance ?: GuideStore(context).also { instance = it } }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE programme (guide_id TEXT NOT NULL, start INTEGER NOT NULL, stop INTEGER NOT NULL, title TEXT NOT NULL, description TEXT NOT NULL, start_text TEXT, archive INTEGER NOT NULL DEFAULT 0, PRIMARY KEY (guide_id, start))")
        db.execSQL("CREATE INDEX programme_stop ON programme (stop)")
        db.execSQL("CREATE TABLE channel (guide_id TEXT PRIMARY KEY, fetched_at INTEGER NOT NULL, covers_until INTEGER NOT NULL, used_at INTEGER NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // A guide is only a copy of what servers send: start again.
        db.execSQL("DROP TABLE IF EXISTS programme")
        db.execSQL("DROP TABLE IF EXISTS channel")
        onCreate(db)
    }

    private val lock = Any()
    private val usedNoted = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** Keep [programmes] for [guideId], fetched at [now] (unix seconds). An empty answer is remembered too. */
    fun put(guideId: String, programmes: List<Guide.Programme>, now: Long = Guide.now()) = synchronized(lock) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val clean = Guide.tidy(programmes)
            if (clean.isNotEmpty()) {
                // The hours the new answer covers are replaced; earlier and later programmes stay.
                db.delete("programme", "guide_id = ? AND start < ? AND stop > ?",
                    arrayOf(guideId, clean.last().end.toString(), clean.first().start.toString()))
                for (p in clean) {
                    db.insertWithOnConflict("programme", null, ContentValues().apply {
                        put("guide_id", guideId); put("start", p.start); put("stop", p.end)
                        put("title", p.title); put("description", p.description)
                        put("start_text", p.startText); put("archive", if (p.archive) 1 else 0)
                    }, SQLiteDatabase.CONFLICT_REPLACE)
                }
            }
            val covers = maxOf(clean.lastOrNull()?.end ?: 0L, coversUntil(db, guideId)?.takeIf { clean.isNotEmpty() } ?: 0L)
            db.insertWithOnConflict("channel", null, ContentValues().apply {
                put("guide_id", guideId); put("fetched_at", now); put("covers_until", covers); put("used_at", now)
            }, SQLiteDatabase.CONFLICT_REPLACE)
            usedNoted[guideId] = now
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** Forget every programme of [guideId] (a channel given "no guide" by hand). */
    fun clear(guideId: String) = synchronized(lock) {
        writableDatabase.delete("programme", "guide_id = ?", arrayOf(guideId))
        writableDatabase.delete("channel", "guide_id = ?", arrayOf(guideId))
    }

    /** [clear] for many channels in one write (one by one took about a minute for 214 on the TV, 4 Dec). Returns how many had any. */
    fun clearAll(guideIds: Collection<String>): Int = synchronized(lock) {
        if (guideIds.isEmpty()) return 0
        val db = writableDatabase
        var had = 0
        db.beginTransaction()
        try {
            for (id in guideIds) {
                if (db.delete("channel", "guide_id = ?", arrayOf(id)) > 0) had++
                db.delete("programme", "guide_id = ?", arrayOf(id))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        had
    }

    private fun coversUntil(db: SQLiteDatabase, guideId: String): Long? =
        db.rawQuery("SELECT covers_until FROM channel WHERE guide_id = ?", arrayOf(guideId)).use { c -> if (c.moveToFirst()) c.getLong(0) else null }

    /** The programmes kept for [guideId] that overlap [from]..[to], oldest first. */
    fun listing(guideId: String, from: Long, to: Long): List<Guide.Programme> {
        val out = ArrayList<Guide.Programme>()
        readableDatabase.rawQuery(
            "SELECT start, stop, title, description, start_text, archive FROM programme WHERE guide_id = ? AND stop > ? AND start < ? ORDER BY start",
            arrayOf(guideId, from.toString(), to.toString()),
        ).use { c ->
            while (c.moveToNext()) out.add(Guide.Programme(c.getLong(0), c.getLong(1), c.getString(2), c.getString(3), c.getString(4), c.getInt(5) == 1))
        }
        noteUsed(guideId)
        return out
    }

    /** What is on now and what comes next, from what is kept (either may be null). */
    /**
     * Find a show (Search, approved 27 Nov): programmes whose title holds [words] (any case), on now or starting
     * before [until], soonest first; with the guide id they belong to. The caller ranks them by its text rules.
     */
    fun find(words: String, now: Long = Guide.now(), until: Long = now + 7 * 86_400L, limit: Int = 2000): List<Pair<String, Guide.Programme>> = synchronized(lock) {
        val out = ArrayList<Pair<String, Guide.Programme>>()
        val like = "%" + words.trim().replace("%", "").replace("_", "") + "%"
        runCatching {
            readableDatabase.rawQuery(
                "SELECT guide_id, start, stop, title, description, start_text, archive FROM programme WHERE stop > ? AND start < ? AND title LIKE ? ORDER BY start LIMIT ?",
                arrayOf(now.toString(), until.toString(), like, limit.toString()),
            ).use { c ->
                while (c.moveToNext()) out += c.getString(0) to Guide.Programme(c.getLong(1), c.getLong(2), c.getString(3), c.getString(4), c.getString(5), c.getInt(6) != 0)
            }
        }
        out
    }

    /** Programmes on now and starting in the next [ahead] seconds, soonest first (Search opened from the guide). */
    fun around(now: Long = Guide.now(), ahead: Long = 3 * 3600L, limit: Int = 4000): List<Pair<String, Guide.Programme>> = synchronized(lock) {
        val out = ArrayList<Pair<String, Guide.Programme>>()
        runCatching {
            readableDatabase.rawQuery(
                "SELECT guide_id, start, stop, title, description, start_text, archive FROM programme WHERE stop > ? AND start < ? ORDER BY start LIMIT ?",
                arrayOf(now.toString(), (now + ahead).toString(), limit.toString()),
            ).use { c ->
                while (c.moveToNext()) out += c.getString(0) to Guide.Programme(c.getLong(1), c.getLong(2), c.getString(3), c.getString(4), c.getString(5), c.getInt(6) != 0)
            }
        }
        out
    }

    fun nowNext(guideId: String, now: Long = Guide.now()): Pair<Guide.Programme?, Guide.Programme?> =
        Guide.nowNext(listing(guideId, now, now + 2 * 86_400L), now)

    /** Every guide id with a programme on now, in one question (Live TV's "On now" order: not one question per channel). */
    fun onNow(now: Long = Guide.now()): Set<String> =
        readableDatabase.rawQuery("SELECT DISTINCT guide_id FROM programme WHERE start <= ? AND stop > ?", arrayOf(now.toString(), now.toString())).use { c ->
            val out = HashSet<String>(); while (c.moveToNext()) out.add(c.getString(0)); out
        }

    /** How fresh [guideId]'s listing is; null when nothing was ever fetched. */
    fun freshness(guideId: String): Guide.Freshness? =
        readableDatabase.rawQuery("SELECT fetched_at, covers_until FROM channel WHERE guide_id = ?", arrayOf(guideId)).use { c ->
            if (c.moveToFirst()) Guide.Freshness(c.getLong(0), c.getLong(1)) else null
        }

    /** True when the server should be asked for [guideId] again ([Guide.needsFetch]). */
    fun needsFetch(guideId: String, aheadHours: Int, now: Long = Guide.now()): Boolean =
        Guide.needsFetch(freshness(guideId), now, aheadHours)

    /** Old programmes go; over the limit, the channels looked at longest ago go first. Off the screen's thread. */
    fun cleanUp(now: Long = Guide.now()) = synchronized(lock) {
        val db = writableDatabase
        db.delete("programme", "stop < ?", arrayOf((now - Guide.KEEP_PAST_DAYS * 86_400L).toString()))
        val count = db.rawQuery("SELECT COUNT(*) FROM programme", null).use { c -> if (c.moveToFirst()) c.getLong(0) else 0L }
        if (count > Guide.MAX_PROGRAMMES) {
            val perChannel = LinkedHashMap<String, Long>()
            db.rawQuery("SELECT c.guide_id, COUNT(p.start) FROM channel c LEFT JOIN programme p ON p.guide_id = c.guide_id GROUP BY c.guide_id ORDER BY c.used_at", null).use { c ->
                while (c.moveToNext()) perChannel[c.getString(0)] = c.getLong(1)
            }
            for (id in Guide.dropFirst(perChannel, count)) {
                db.delete("programme", "guide_id = ?", arrayOf(id))
                db.delete("channel", "guide_id = ?", arrayOf(id))
            }
        }
        // Channels nobody has looked at for a long time, with nothing left.
        db.delete("channel", "used_at < ? AND guide_id NOT IN (SELECT DISTINCT guide_id FROM programme)", arrayOf((now - Guide.KEEP_PAST_DAYS * 86_400L).toString()))
    }

    /** Remember that [guideId] was looked at, at most once an hour (a write for every row shown would be too many). */
    private fun noteUsed(guideId: String) {
        val now = Guide.now()
        if (now - (usedNoted[guideId] ?: 0L) < 3600) return
        usedNoted[guideId] = now
        runCatching { synchronized(lock) { writableDatabase.execSQL("UPDATE channel SET used_at = ? WHERE guide_id = ?", arrayOf<Any>(now, guideId)) } }
    }
}

/** The rules of the programme guide, with no Android classes (`GuideRulesTest`). */
object Guide {
    /** The provider's words for "no story" (shown as nothing rather than as a message). */
    private val NO_STORY = Regex("""(?i)(no\s+des\w*\s+(is\s+)?available|n/?a|none|-+|\.+)\.?""")
    /** Marks a guide's text sometimes starts with (". A fast-paced...", 4 Dec): left out. */
    private val LEADING_MARKS = Regex("""^[\s.,;:\-–·]+(?=\S)""")

    /**
     * A programme type some guides put in front of the story with nothing between ("Religion A study of...",
     * 4 Dec on the TV): left out, only when a capital letter starts the next word and some story follows.
     */
    private val LEADING_TYPE = Regex(
        """^(Religion|Religious|News|Sport|Sports|Kids|Children|Documentary|Documentaries|Movie|Movies|Film|Series|""" +
            """Music|Drama|Comedy|Entertainment|Talk|Cooking|Cartoon|Cartoons|Education|Educational|Islamic|Quran|Investigation|Magazine|""" +
            """Report|Interview|Debate|Variety|Reality|Health|Science|Nature|Travel|Culture|Economy|Business|Politics|Lifestyle|Animation)\s+(?=\p{Lu}\S*\s+\S)""")

    /** A programme's story as shown on Live TV and in the guide: "" when there is none. */
    fun story(text: String?): String = text?.trim()?.takeUnless { it.isEmpty() || NO_STORY.matches(it) }
        ?.replace(LEADING_MARKS, "")?.replace(LEADING_TYPE, "").orEmpty()


    /** Programmes that ended longer ago than this are cleaned up (catch-up rarely goes further back). */
    const val KEEP_PAST_DAYS = 7
    /** The most programmes kept for all channels together (about 20 MB at most). */
    const val MAX_PROGRAMMES = 120_000L
    /** A listing older than this is asked for again. */
    const val MAX_AGE_SECONDS = 6 * 3600L
    /** A channel whose server sent nothing is not asked again before this. */
    const val EMPTY_RETRY_SECONDS = 3600L

    fun now(): Long = System.currentTimeMillis() / 1000

    /** One programme. [start] and [end] are unix seconds; [startText] the server's own "yyyy-MM-dd HH:mm:ss". */
    data class Programme(
        val start: Long,
        val end: Long,
        val title: String,
        val description: String = "",
        val startText: String? = null,
        val archive: Boolean = false,
    )

    /** When a channel's listing was fetched and until when it has programmes (0: the server sent none). */
    data class Freshness(val fetchedAt: Long, val coversUntil: Long)

    /**
     * Ask the server again when: nothing was ever fetched; or it sent nothing and an hour has passed;
     * or the listing is older than [MAX_AGE_SECONDS]; or it ends within [aheadHours] from now
     * (1 for the "now and next" line, 24 for the full guide).
     */
    fun needsFetch(f: Freshness?, now: Long, aheadHours: Int): Boolean = when {
        f == null -> true
        f.coversUntil == 0L -> now - f.fetchedAt >= EMPTY_RETRY_SECONDS
        now - f.fetchedAt >= MAX_AGE_SECONDS -> true
        else -> f.coversUntil < now + aheadHours * 3600L
    }

    /** Programmes sorted, one per start time, without ones that end before they start. */
    fun tidy(list: List<Programme>): List<Programme> =
        list.filter { it.end > it.start }.sortedBy { it.start }.distinctBy { it.start }

    /** [old] with [new] put in: the hours [new] covers are replaced, the rest of [old] stays. */
    fun merge(old: List<Programme>, new: List<Programme>): List<Programme> {
        val n = tidy(new)
        if (n.isEmpty()) return tidy(old)
        val from = n.first().start
        val to = n.last().end
        return tidy(old.filter { it.start >= to || it.end <= from } + n)
    }

    /** What is on at [now] and the programme after it, from a list sorted oldest first. */
    fun nowNext(list: List<Programme>, now: Long): Pair<Programme?, Programme?> {
        val i = list.indexOfFirst { it.end > now }
        if (i < 0) return null to null
        val first = list[i]
        return if (first.start <= now) first to list.getOrNull(i + 1) else null to first
    }

    /** Which channels to drop, from those looked at longest ago, to come back under 90% of [MAX_PROGRAMMES]. */
    fun dropFirst(countsOldestFirst: Map<String, Long>, total: Long, limit: Long = MAX_PROGRAMMES): List<String> {
        val target = limit * 9 / 10
        var left = total
        val out = ArrayList<String>()
        for ((id, n) in countsOldestFirst) {
            if (left <= target) break
            out.add(id); left -= n
        }
        return out
    }

    /**
     * The server's guide answer (`get_short_epg` or `get_simple_data_table`): its `epg_listings`,
     * titles and descriptions read from base64 ([text]).
     */
    fun parse(root: JSONObject?): List<Programme> {
        val arr = root?.opt("epg_listings")
        val objects = ArrayList<JSONObject>()
        when (arr) {
            is JSONArray -> for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { objects.add(it) }
            is JSONObject -> arr.keys().forEach { k -> arr.optJSONObject(k)?.let { objects.add(it) } }
        }
        return tidy(objects.mapNotNull { o ->
            val start = long(o, "start_timestamp") ?: return@mapNotNull null
            val end = long(o, "stop_timestamp") ?: long(o, "end_timestamp") ?: return@mapNotNull null
            Programme(start, end, text(str(o, "title")), text(str(o, "description")), str(o, "start"),
                str(o, "has_archive") == "1")
        })
    }

    private fun str(o: JSONObject, key: String): String? = if (!o.has(key) || o.isNull(key)) null else o.opt(key)?.toString()
    private fun long(o: JSONObject, key: String): Long? = str(o, key)?.trim()?.toDoubleOrNull()?.toLong()

    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

    /**
     * The one place the guide's base64 text is read. Takes the URL-safe letters too ("-" and "_"),
     * line breaks and missing "=" at the end. Text that is not base64 (spaces, other signs, a
     * length base64 never has) comes back as it is.
     */
    fun text(s: String?): String {
        if (s.isNullOrEmpty()) return ""
        var bits = 0
        var count = 0
        val out = java.io.ByteArrayOutputStream(s.length * 3 / 4 + 2)
        var ended = false
        for (c in s) {
            if (c == '\n' || c == '\r') continue
            if (c == '=') { ended = true; continue }
            if (ended) return s
            val v = when (c) { '-' -> 62; '_' -> 63; else -> ALPHABET.indexOf(c) }
            if (v < 0) return s
            bits = ((bits shl 6) or v) and 0xFFFF
            count += 6
            if (count >= 8) {
                count -= 8
                out.write((bits shr count) and 0xFF)
            }
        }
        if (count >= 6) return s   // one letter left over: not base64
        return String(out.toByteArray(), Charsets.UTF_8)
    }
}
