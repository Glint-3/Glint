package com.osama.xtreamtv

import android.content.Context
import kotlinx.coroutines.CompletableDeferred
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Live TV's channels, grouped once (owner, 26 Nov: the page took 9.6 s to open; grouping 9,000
 * copies alone took about 5 s on the TV).
 *
 * - When the app has read a playlist's live list (at start, [Session.all]), the copies are grouped
 *   behind the screen, a little after Home is up, on a quiet thread ([warm]).
 * - The grouping is kept in memory and in a small file per playlist, with a mark of the list it
 *   came from: the next start reads it instead of grouping again, until the provider's list changes.
 * - The Live TV page asks [grouped]: ready at once when warmed; else it waits for the grouping
 *   under way, or groups now.
 */
object LiveChannels {

    // 3: "Vega" read as a server label (27 Nov): saved groupings made before are made again.
    // 5: a quality mark glued to a channel number ("SD1", 4 Dec): saved groupings are made again.
    // 6: a provider's short mark in front ("L: Roya", 4 Dec) is no longer part of the name.
    // 7: every provider mark in front ("Local:", "Ps|", "Kids | VIP:"), more countries, smileys (4 Dec).
    // 8: a country added to tell channels apart is a word ("Travel Channel Africa", not "... AF") (4 Dec).
    private const val FORMAT = 8   // 4: tagged and untagged copies apart, glued quality marks, clean names (27 Nov)
    private const val WARM_AFTER_MS = 4_000L

    private var app: Context? = null
    private val lock = Any()
    private var kept: Triple<String, Long, List<Channels.Channel>>? = null
    private var running: Pair<String, CompletableDeferred<List<Channels.Channel>>>? = null

    fun init(context: Context) { app = context.applicationContext }

    /** Every copy of the channel [id] is one of, best first, from the grouping in memory (empty when not grouped yet). */
    fun copiesOf(id: String): List<Channels.Source> =
        synchronized(lock) { kept?.third }?.firstOrNull { ch -> ch.copies.any { it.id == id } }?.copies.orEmpty()

    /** The channels already grouped for [playlist], from memory only (never groups: safe on the screen's thread). */
    fun cachedOnly(playlist: String): List<Channels.Channel>? = synchronized(lock) { kept?.takeIf { it.first == playlist }?.third }

    /** A mark of the list: its size and every copy's id and name (a change in either groups again). */
    fun mark(all: List<StreamItem>): Long {
        var h = all.size.toLong()
        for (s in all) h = h * 31 + s.id.hashCode() * 7L + s.name.hashCode() + (s.epgId?.hashCode() ?: 0)
        return h
    }

    /** Called when a live list is in memory: group it behind the screen, a little later, on a quiet thread. */
    fun warm(all: List<StreamItem>) {
        val playlist = app?.let { Prefs(it).activeId } ?: return
        if (all.isEmpty()) return
        Thread({
            runCatching {
                Thread.sleep(WARM_AFTER_MS)
                kotlinx.coroutines.runBlocking { grouped(playlist, all) }
                // The guides can be linked now (GuideSources waits for the grouped channels).
                app?.let { GuideSources.maybe(it, "channels ready") }
            }
        }, "live-group").apply { priority = Thread.MIN_PRIORITY; isDaemon = true }.start()
    }

    /** The channels of [all], from memory, the saved file, the grouping under way, or grouped now. */
    suspend fun grouped(playlist: String, all: List<StreamItem>): List<Channels.Channel> {
        val m = mark(all)
        val mine = CompletableDeferred<List<Channels.Channel>>()
        var other: CompletableDeferred<List<Channels.Channel>>? = null
        synchronized(lock) {
            kept?.let { if (it.first == playlist && it.second == m) return it.third }
            val r = running
            if (r != null && r.first == "$playlist:$m") other = r.second else running = "$playlist:$m" to mine
        }
        other?.let { return it.await() }
        val began = android.os.SystemClock.uptimeMillis()
        var from = "file"
        val list = try {
            runCatching { read(playlist, m, all) }.getOrNull() ?: run {
                from = "grouped"
                group(all).also { g -> runCatching { write(playlist, m, g) } }
            }
        } catch (e: Throwable) {
            // Review 10 Dec: a failed grouping left everyone who waited for it waiting for ever.
            synchronized(lock) { if (running?.second === mine) running = null }
            mine.completeExceptionally(e)
            throw e
        }
        synchronized(lock) {
            kept = Triple(playlist, m, list)
            if (running?.second === mine) running = null
        }
        mine.complete(list)
        if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintSpeed", "live channels: ${list.size} from ${all.size} copies, $from in ${android.os.SystemClock.uptimeMillis() - began} ms")
        return list
    }

    /** Group now, every name read on all the TV's cores (one after another: about 10 s for 9,000). */
    private fun group(all: List<StreamItem>): List<Channels.Channel> {
        val sources = all.map { Channels.source(it) }
        val cores = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
        val parts = sources.chunked((sources.size + cores - 1) / cores)
        val threads = parts.map { part -> Thread { part.forEach { it.facts } }.apply { start() } }
        threads.forEach { it.join() }
        return Channels.group(sources) { h, _ -> Versions.playable(h) }
    }

    private fun file(playlist: String): File? {
        val dir = app?.filesDir ?: return null
        return File(dir, "live_channels_" + playlist.replace(Regex("[^A-Za-z0-9_-]"), "_") + ".tsv")
    }

    /**
     * One line per channel, fields apart by tabs: key, name, country, guide id, copy ids (commas).
     * (The first form was JSON: reading it back took 4 s on the TV; plain lines are read in a moment.)
     */
    private fun write(playlist: String, mark: Long, list: List<Channels.Channel>) {
        val f = file(playlist) ?: return
        fun clean(s: String?) = s.orEmpty().replace('\t', ' ').replace('\n', ' ')
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.bufferedWriter().use { w ->
            w.write("$FORMAT\t$mark\n")
            for (ch in list) {
                w.write(clean(ch.key)); w.write("\t"); w.write(clean(ch.name)); w.write("\t"); w.write(clean(ch.region)); w.write("\t")
                w.write(clean(ch.guideId)); w.write("\t"); w.write(ch.copies.joinToString(",") { it.id }); w.write("\n")
            }
        }
        tmp.renameTo(f)
    }

    /** The saved grouping, when it was made from this very list; null otherwise. */
    private fun read(playlist: String, mark: Long, all: List<StreamItem>): List<Channels.Channel>? {
        val f = file(playlist)?.takeIf { it.exists() } ?: return null
        val byId = all.associateBy { it.id }
        val out = ArrayList<Channels.Channel>()
        f.bufferedReader().use { r ->
            val head = r.readLine()?.split('\t') ?: return null
            if (head.getOrNull(0) != FORMAT.toString() || head.getOrNull(1) != mark.toString()) return null
            while (true) {
                val line = r.readLine() ?: break
                val p = line.split('\t')
                if (p.size < 5) return null
                val copies = p[4].split(',').mapNotNull { id -> byId[id]?.let { Channels.source(it) } }
                if (copies.isEmpty()) return null
                out += Channels.Channel(p[0], p[1], p[2].ifEmpty { null }, copies, p[3])
            }
        }
        return out
    }
}
