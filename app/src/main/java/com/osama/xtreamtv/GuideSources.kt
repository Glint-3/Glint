package com.osama.xtreamtv

import android.content.Context
import java.io.BufferedInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream
import org.json.JSONArray
import org.json.JSONObject

/**
 * TV guides from guide addresses (TV guide plan, owner 27 Nov): like TiviMate, the TV itself downloads
 * each XMLTV address it was given, links the guide's channels to ours ([GuideMatch]) and keeps the
 * coming days in [GuideStore] under each channel's own guide id, so Live TV, the preview and the
 * full-screen panel show them with no change of their own.
 *
 * - Addresses: the ones added on this TV (Settings, later step) and, later, the family library's list.
 *   An address with a login in it never leaves this TV (the family list only takes public ones).
 * - When: at most every [EVERY_HOURS] hours, from the app's start (after a minute) and when Live TV opens;
 *   unchanged files are not downloaded again (the server's ETag / Last-Modified).
 * - One file after another, read as it arrives (never all in memory), on a background thread.
 *   An earlier address wins a channel both have.
 * - Safety: http(s) only, at most [MAX_BYTES] packed and [MAX_CHARS] read; [XmlTv] follows nothing outside
 *   the file; only programmes from 6 hours ago to [DAYS_AHEAD] days ahead are kept.
 *
 * Test builds log counts only (never an address): GlintGuide.
 */
object GuideSources {

    const val EVERY_HOURS = 12
    private const val DAYS_AHEAD = 3
    private const val MAX_BYTES = 60L * 1024 * 1024
    private const val MAX_CHARS = 400_000_000L
    private const val MAX_PER_CHANNEL = 600
    private const val START_DELAY_MS = 60_000L
    /** All addresses failed: the next try. */
    private const val RETRY_MS = 30 * 60_000L
    /** An unchanged file is still read in full once a day (only three days of it are kept). */
    private const val FULL_EVERY_MS = 24 * 3_600_000L

    @Volatile private var running = false
    /** Asked again while a run was going (an address added meanwhile): one more run right after it. */
    @Volatile private var again = false

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("guide_sources", Context.MODE_PRIVATE)

    // ---- The addresses ----

    /**
     * Every guide address in use, in order (the first wins a channel two guides have): the family library's list
     * first ([LibraryGuides], the owner's order on the dashboard), then this TV's own; a copy is kept once.
     */
    fun addresses(c: Context): List<String> {
        val family = runCatching { LibraryGuides.addresses(c) }.getOrDefault(emptyList())
        val own = ownAddresses(c)
        return (family + own).distinctBy { it.lowercase() }
    }

    /** The addresses added on this TV (Settings), in their order. */
    fun ownAddresses(c: Context): List<String> =
        runCatching { JSONArray(prefs(c).getString("addresses", "[]")).let { a -> (0 until a.length()).map { a.getString(it) } } }.getOrDefault(emptyList())

    /** True when [url] comes from the family library's list (removed and reordered only on the dashboard). */
    fun isFamily(c: Context, url: String): Boolean =
        runCatching { LibraryGuides.addresses(c).any { it.equals(url, ignoreCase = true) } }.getOrDefault(false)

    /** The short name to show: the family list's own name when it has one, else [label]. */
    fun nameOf(c: Context, url: String): String =
        runCatching { LibraryGuides.guides(c).firstOrNull { it.url.equals(url, ignoreCase = true) }?.name }.getOrNull()?.takeIf { it.isNotBlank() } ?: label(url)

    /** Add [url] at the end (a copy of one already there is ignored). False when it is not an http(s) address. */
    fun add(c: Context, url: String): Boolean {
        val u = url.trim()
        if (!isAddress(u)) return false
        if (addresses(c).any { it.equals(u, ignoreCase = true) }) return true
        save(c, ownAddresses(c) + u)
        // A public address is offered to the family list (the owner approves it on the dashboard); one with a login never leaves this TV.
        if (!hasLogin(u)) runCatching { LibraryGuides.offer(c, u) }
        return true
    }

    /** Move [url] one place up or down (the order decides which guide wins a channel two have). */
    fun move(c: Context, url: String, up: Boolean) {
        val list = ownAddresses(c).toMutableList()
        val i = list.indexOf(url)
        val j = if (up) i - 1 else i + 1
        if (i < 0 || j !in list.indices) return
        list[i] = list[j].also { list[j] = list[i] }
        save(c, list)
    }

    /** Hours to move every guide's times by, for a guide that is early or late ("Times are off by"). */
    fun offsetHours(c: Context): Int = prefs(c).getInt("offset_h", 0)

    fun setOffsetHours(c: Context, h: Int) { prefs(c).edit().putInt("offset_h", h.coerceIn(-12, 12)).putLong("last_run", 0L).apply() }

    /** Programme names on Arabic channels: Arabic when the guide has both (owner, 27 Nov: Arabic, a choice in TV guide). */
    fun arabicTitles(c: Context): Boolean = prefs(c).getBoolean("arabic_titles", true)

    fun setArabicTitles(c: Context, on: Boolean) { prefs(c).edit().putBoolean("arabic_titles", on).putLong("last_run", 0L).apply() }

    /** Fetch now (Settings' "Update now"); an address added meanwhile gets its turn right after. */
    fun runNow(c: Context) = start(c.applicationContext, "settings")

    val isRunning get() = running

    /** When the guides were last fetched (ms), 0 for never. */
    fun lastRun(c: Context): Long = prefs(c).getLong("last_run", 0L)

    /** Our guide ids that [url] gave programmes at its last good read ("Show its channels"). */
    fun linkedIds(c: Context, url: String): Set<String> = linkedBefore(c, url)

    /** Short words for an address ("epgshare01 · Arabic"): its site, and its file in plain words. */
    fun label(url: String): String {
        val u = runCatching { URL(url) }.getOrNull() ?: return url
        val parts = u.host.split('.').filter { it.isNotEmpty() && it != "www" }
        val site = if (parts.size >= 2) parts[parts.size - 2] else parts.firstOrNull() ?: u.host
        var file = u.path.substringAfterLast('/').substringBefore('?')
        for (ext in listOf(".gz", ".xml", ".xmltv", ".php")) file = file.removeSuffix(ext)
        file = file.removePrefix("epg_ripper_").removePrefix("epg-").removePrefix("epg_")
        val known = KNOWN_FILES[file.uppercase()]
        val words = known ?: file.replace('_', ' ').replace('-', ' ').trim()
        return if (words.isEmpty() || words.equals(site, true)) site else "$site  ·  $words"
    }

    /** Plain words for well-known guide files (epgshare01's codes). */
    private val KNOWN_FILES = mapOf(
        "AE1" to "Arabic", "BEIN1" to "beIN Sports", "ALJAZEERA1" to "Al Jazeera", "SA1" to "Saudi", "SA2" to "Saudi",
        "UK1" to "UK", "US1" to "USA", "US2" to "USA", "FR1" to "France", "TR1" to "Turkey", "IN1" to "India", "DE1" to "Germany",
    )

    fun remove(c: Context, url: String) { prefs(c).edit().remove("ids:$url").apply(); GuideFixes.removeCatalog(c, url); save(c, ownAddresses(c).filterNot { it == url }) }

    private fun save(c: Context, list: List<String>) {
        prefs(c).edit().putString("addresses", JSONArray(list).toString()).putLong("last_run", 0L).apply()
    }

    /** An http or https address with a host. */
    fun isAddress(u: String): Boolean = runCatching {
        val url = URL(u)
        (url.protocol == "http" || url.protocol == "https") && !url.host.isNullOrBlank()
    }.getOrDefault(false)

    /**
     * True when [u] carries a login or a key (a provider's `xmltv.php?username=...&password=...`): such an
     * address stays on this TV and is never offered to the family library.
     */
    private val LOGIN_NAME = Regex("""(^|&)([^=&]*(user|pass|pwd|token|key|auth|sig|secret|login|session)[^=&]*|u|p|pw)=""")

    fun hasLogin(u: String): Boolean {
        val url = runCatching { URL(u) }.getOrNull() ?: return true
        if (!url.userInfo.isNullOrEmpty()) return true
        val q = url.query.orEmpty().lowercase()
        // Any query name holding a login word (u=, p= too), and the provider's own guide and list pages (review 27 Nov).
        if (LOGIN_NAME.containsMatchIn(q)) return true
        val path = url.path.orEmpty().lowercase()
        return path.endsWith("xmltv.php") || path.endsWith("get.php") || path.endsWith("player_api.php")
    }

    // ---- Status, for Settings (later) and the test logs ----

    data class Status(val at: Long, val ok: Boolean, val channels: Int, val linked: Int, val programmes: Int, val note: String)

    fun status(c: Context, url: String): Status? = runCatching {
        val o = JSONObject(prefs(c).getString("status", "{}")).optJSONObject(url) ?: return null
        Status(o.optLong("at"), o.optBoolean("ok"), o.optInt("channels"), o.optInt("linked"), o.optInt("programmes"), o.optString("note"))
    }.getOrNull()

    private fun saveStatus(c: Context, url: String, s: Status, etag: String?, modified: String?, full: Boolean = true) {
        val p = prefs(c)
        val all = runCatching { JSONObject(p.getString("status", "{}")) }.getOrDefault(JSONObject())
        val prev = all.optJSONObject(url)
        all.put(url, JSONObject().put("at", s.at).put("ok", s.ok).put("channels", s.channels).put("linked", s.linked)
            .put("programmes", s.programmes).put("note", s.note).put("offset", offsetHours(c)).put("arabic", arabicTitles(c)).put("fixes", GuideFixes.mark(c))
            .put("playlist", Prefs(c).activeId.orEmpty()).put("full_at", if (full && s.ok) s.at else prev?.optLong("full_at") ?: 0L)
            .put("chmark", if (full && s.ok) channelsMark else prev?.optLong("chmark") ?: 0L)
            // A failed read keeps no validator: the next run reads in full (review 27 Nov: a kept ETag answered 304 for ever).
            .put("etag", if (!s.ok) null else etag ?: prev?.optString("etag")).put("modified", if (!s.ok) null else modified ?: prev?.optString("modified")))
        // Addresses no longer in the list lose their status.
        val keep = addresses(c).toSet()
        all.keys().asSequence().toList().filter { it !in keep }.forEach { all.remove(it) }
        p.edit().putString("status", all.toString()).apply()
    }

    /** Our guide ids the address gave programmes to at its last good read. */
    private fun linkedBefore(c: Context, url: String): Set<String> = runCatching {
        JSONArray(prefs(c).getString("ids:$url", "[]")).let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }
    }.getOrDefault(emptySet())

    /** Test builds: the next run reads every address in full (GUIDERUN --ez full true). */
    @Volatile private var fullForTests = false

    private fun cached(c: Context, url: String): Pair<String?, String?> = runCatching {
        if (fullForTests) return null to null
        val o = JSONObject(prefs(c).getString("status", "{}")).optJSONObject(url)
        // Read again in full when the time shift changed since (the kept programmes carry the old one), or
        // when the channels it gave were never noted (Settings shows them).
        if (o != null && (o.optInt("offset", 0) != offsetHours(c) || o.optBoolean("arabic", true) != arabicTitles(c) || o.optInt("fixes", 0) != GuideFixes.mark(c))) return null to null
        if (!prefs(c).contains("ids:$url")) return null to null
        // Read in full after a failure, for another playlist (its channels were never linked), and once a day (only
        // three days are kept: an unchanged weekly file would otherwise run out).
        if (o == null || !o.optBoolean("ok") || o.optString("playlist") != Prefs(c).activeId.orEmpty()) return null to null
        if (System.currentTimeMillis() - o.optLong("full_at", 0L) > FULL_EVERY_MS) return null to null
        // Our channels changed since its last full read (4 Dec: names read better after an update; the links stayed old).
        if (o.optLong("chmark", 0L) != channelsMark) return null to null
        (o?.optString("etag")?.takeIf { it.isNotEmpty() && it != "null" }) to (o?.optString("modified")?.takeIf { it.isNotEmpty() && it != "null" })
    }.getOrDefault(null to null)

    // ---- When ----

    /** From the app's start: one look a minute later (never in the start's busy first minute). */
    fun atStart(c: Context) {
        val app = c.applicationContext
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ maybe(app, "start") }, START_DELAY_MS)
    }

    /** Fetch again when the guides are older than [EVERY_HOURS] hours (Live TV calls this when it opens). */
    fun maybe(c: Context, reason: String) {
        val app = c.applicationContext
        if (running || addresses(app).isEmpty()) return
        val last = prefs(app).getLong("last_run", 0L)
        if (System.currentTimeMillis() - last < EVERY_HOURS * 3_600_000L) return
        start(app, reason)
    }

    private fun start(app: Context, reason: String) {
        synchronized(this) { if (running) { again = true; return }; running = true; again = false }
        Thread({
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            var why = reason
            while (true) {
                // Throwable: a weak TV's OutOfMemoryError must end the run, not the app.
                try { HeavyGate.run("guide") { run(app, why) } } catch (e: Throwable) { log("run ($why) failed: ${e.javaClass.simpleName}") }
                synchronized(this) { if (!again) { running = false; return@Thread }; again = false }
                why = "again"
            }
        }, "guide-sources").apply { isDaemon = true }.start()
    }

    // ---- Channels the guide files speak for ----

    @Volatile private var owned: Set<String>? = null

    private fun saveOwned(c: Context, ids: Set<String>) {
        owned = ids
        prefs(c).edit().putString("owned", JSONArray(ids.toList()).toString()).apply()
    }

    /**
     * True when a guide file or a hand fix speaks for [guideId] (review 27 Nov: the provider's short guide, asked
     * an hour later, overwrote a guide chosen by hand, and filled a channel set to "no guide" again).
     */
    fun owns(c: Context, guideId: String): Boolean {
        val set = owned ?: runCatching {
            JSONArray(prefs(c).getString("owned", "[]")).let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }
        }.getOrDefault(emptySet()).also { owned = it }
        return guideId in set
    }

    /** Every listener (Live TV) told when new programmes were kept, on the main thread. */
    val watchers = java.util.concurrent.CopyOnWriteArraySet<() -> Unit>()

    // ---- One run ----

    /** A mark of our channels at this run (their guide ids and keys): a change links every file again. */
    @Volatile private var channelsMark = 0L

    private fun run(app: Context, reason: String) {
        val began = android.os.SystemClock.uptimeMillis()
        val playlist = Prefs(app).activeId ?: return log("run ($reason): no playlist")
        // Only the channels the app already has in memory: never a list read of its own (27 Nov: on a slow line
        // it waited minutes for the provider). Not ready yet: the run comes when Live TV's list is grouped.
        val channels = LiveChannels.cachedOnly(playlist) ?: return log("run ($reason): channels not ready, later")
        channelsMark = channels.fold(channels.size.toLong()) { h, ch -> h * 31 + ch.guideId.hashCode() * 7L + ch.key.hashCode() }
        // Hand fixes first (Choose guide): those channels skip the matching; "no guide" ones lose their programmes.
        val fixes = GuideFixes.effective(app, channels.map { it.guideId })
        for ((gid, v) in fixes) if (v == GuideFixes.NONE) runCatching { GuideStore.get(app).clear(gid) }
        val ours = channels.map { GuideMatch.Ours(it.guideId, it.key, it.region) }.filter { it.guideId !in fixes }
        val store = GuideStore.get(app)
        val taken = HashSet<String>()
        var kept = 0
        var anyAnswer = false
        for ((index, url) in addresses(app).withIndex()) {
            val left = ours.filter { it.guideId !in taken }
            val got = runCatching { one(app, store, index, url, left, fixes) }.getOrElse { e ->
                saveStatus(app, url, Status(System.currentTimeMillis(), false, 0, 0, 0, e.javaClass.simpleName), null, null)
                log("address ${index + 1}: failed (${e.javaClass.simpleName})")
                null
            } ?: continue
            anyAnswer = true
            taken += got
            kept += got.size
        }
        // Every address failed (no Wi-Fi yet after a start): another try in half an hour, not in 12 hours.
        val now = System.currentTimeMillis()
        prefs(app).edit().putLong("last_run", if (anyAnswer || addresses(app).isEmpty()) now else now - EVERY_HOURS * 3_600_000L + RETRY_MS).apply()
        // The channels the guide files and hand fixes speak for: the provider's own guide does not overwrite them.
        if (anyAnswer) saveOwned(app, taken + fixes.keys)
        log("run ($reason): ${channels.size} channels, $kept with a guide, ${android.os.SystemClock.uptimeMillis() - began} ms")
        // Always: a page waiting on "reading now…" must hear that an address could not be read too (review 10 Dec).
        android.os.Handler(android.os.Looper.getMainLooper()).post { watchers.forEach { it() } }
    }

    /** One address: download, read, link, keep. Returns our guide ids that got programmes (null: file unchanged). */
    private fun one(app: Context, store: GuideStore, index: Int, url: String, ours: List<GuideMatch.Ours>, fixes: Map<String, String>): Set<String>? {
        val began = android.os.SystemClock.uptimeMillis()
        val (etag, modified) = cached(app, url)
        val conn = open(url, etag, modified)
        try {
            val code = conn.responseCode
            if (code == HttpURLConnection.HTTP_NOT_MODIFIED) {
                log("address ${index + 1}: unchanged")
                // Unchanged since the last good read: what it gave is still kept (3 days ahead), and its channels
                // stay its own (a later address does not take them). Settings shows the time it was checked.
                val before = status(app, url)?.takeIf { it.ok } ?: return null
                saveStatus(app, url, before.copy(at = System.currentTimeMillis()), null, null, full = false)
                return linkedBefore(app, url)
            }
            if (code !in 200..299) {
                saveStatus(app, url, Status(System.currentTimeMillis(), false, 0, 0, 0, "answer $code"), null, null)
                log("address ${index + 1}: answer $code")
                return null
            }
            val counted = Counted(conn.inputStream, MAX_BYTES)
            val buffered = BufferedInputStream(counted, 65_536)
            buffered.mark(2)
            val gz = buffered.read() == 0x1f && buffered.read() == 0x8b
            buffered.reset()
            val input: InputStream = if (gz) GZIPInputStream(buffered, 65_536) else buffered
            val now = Guide.now()
            val offset = offsetHours(app) * 3600L
            val from = now - 6 * 3600
            val to = now + DAYS_AHEAD * 86_400L
            val theirs = ArrayList<GuideMatch.Theirs>()
            var links: Map<String, List<GuideMatch.Link>>? = null
            val arabic = arabicTitles(app)
            // Each candidate guide channel's programmes, as read (a channel of ours takes its best candidate that has some).
            val byGuide = HashMap<String, ArrayList<XmlTv.Programme>>()
            // Channels of ours fixed by hand to a channel of this address.
            val fixedHere = fixes.filterValues { it.startsWith("$url\t") }.mapValues { (_, v) -> "$index|" + v.substringAfter('\t') }
            val fixedKeys = fixedHere.values.toSet()
            val perChannel = HashMap<String, Int>()
            // Each guide channel's whole list as one number (start, end and title of every programme), to find filler.
            val prints = HashMap<String, Long>()
            val counts = XmlTv.read(InputStreamReader(input, Charsets.UTF_8), MAX_CHARS,
                onChannel = { ch -> if (links == null) theirs.add(GuideMatch.Theirs(index, ch.id, ch.names)) },
                onProgramme = { p ->
                    // The channels come first in a guide file: link them once, at the first programme.
                    val l = links ?: run {
                        val t0 = android.os.SystemClock.uptimeMillis()
                        GuideMatch.match(ours, theirs, arabic).also { links = it; log("address ${index + 1}: matched in ${android.os.SystemClock.uptimeMillis() - t0} ms") }
                    }
                    perChannel.merge(p.channel, 1, Int::plus)
                    prints[p.channel] = (prints[p.channel] ?: 17L) * 1_000_003L + (p.start * 31 + p.end) * 31 + p.title.hashCode()
                    val key = "$index|${p.channel}"
                    if (key !in l && key !in fixedKeys) return@read
                    if (p.end + 13 * 3600 <= from || p.start - 13 * 3600 >= to) return@read
                    val list = byGuide.getOrPut(key) { ArrayList() }
                    if (list.size < MAX_PER_CHANNEL) list.add(p)
                })
            val linked = links ?: GuideMatch.match(ours, theirs, arabic)
            // Guide channels sharing one made-up schedule with other channels: never taken (GuideMatch.fillers).
            val filler = GuideMatch.fillers(theirs, theirs.mapNotNull { t -> prints[t.id]?.let { "$index|${t.id}" to (it to (perChannel[t.id] ?: 0)) } }.toMap())
            if (BuildConfig.GLINT_TEST && filler.isNotEmpty()) log("address ${index + 1}: ${filler.size} guide channels share a filler schedule, not used")
            // For each channel of ours: the best-ranked candidate with programmes (a twin listed but empty is passed over).
            val choice = HashMap<String, Pair<String, GuideMatch.Link>>()
            for ((gid, link) in linked.flatMap { (id, ls) -> ls.map { it.guideId to (id to it) } }) {
                if (byGuide[link.first].isNullOrEmpty() || link.first in filler) continue
                val have = choice[gid]
                if (have == null || link.second.rank < have.second.rank) choice[gid] = link
            }
            for ((gid, key) in fixedHere) if (!byGuide[key].isNullOrEmpty()) choice[gid] = key to GuideMatch.Link(gid, 0, GuideMatch.How.HAND, 0)
            // Our channels whose only guide here is filler lose the programmes an earlier run kept for them (TV check,
            // 4 Dec: Al Nas and Alfath TV still showed the shared schedule after the filler rule, until it ran out).
            val fillerOnly = filler.flatMap { key -> linked[key].orEmpty().map { it.guideId } }.filter { it !in choice }.toSet()
            val t1 = android.os.SystemClock.uptimeMillis()
            val removed = store.clearAll(fillerOnly)
            if (BuildConfig.GLINT_TEST && fillerOnly.isNotEmpty()) log("address ${index + 1}: ${fillerOnly.size} of our channels have only filler, $removed had old programmes, removed in ${android.os.SystemClock.uptimeMillis() - t1} ms")
            // The address's channel list, for the chooser.
            GuideFixes.saveCatalog(app, url, theirs.map { XmlTv.Channel(it.id, it.names) }, perChannel)
            val lists = HashMap<String, ArrayList<Guide.Programme>>()
            for ((gid, pick) in choice) {
                val (gidSource, link) = pick
                val out = ArrayList<Guide.Programme>()
                for (p in byGuide[gidSource].orEmpty()) {
                    val s = p.start + link.shiftSeconds + offset
                    val e = p.end + link.shiftSeconds + offset
                    if (e <= from || s >= to) continue
                    out.add(Guide.Programme(s, e, p.title, p.description))
                }
                if (out.isNotEmpty()) lists[gid] = out
            }
            var programmes = 0
            for ((gid, list) in lists) { store.put(gid, list); programmes += list.size }
            val linkedOurs = linked.values.flatten().filter { it.rank == 0 }.size
            val note = if (counts.stoppedAtLimit) "stopped at the size limit" else ""
            saveStatus(app, url, Status(System.currentTimeMillis(), counts.channels > 0, counts.channels, linkedOurs, programmes, note),
                conn.getHeaderField("ETag"), conn.getHeaderField("Last-Modified"))
            if (BuildConfig.GLINT_TEST) runCatching {
                // Test builds: each guide channel (its place in the list, id, names, programmes, linked or not), to find
                // the ones a channel of ours should have taken (owner, 4 Dec). Names only, never the address; on the TV only.
                java.io.FileWriter(java.io.File(app.getExternalFilesDir(null), "guide_channels.tsv"), index > 0).buffered().use { w ->
                    for (t in theirs) w.write("${index + 1}\t${t.id}\t${t.names.joinToString(" || ")}\t${perChannel[t.id] ?: 0}\t${if ("$index|${t.id}" in linked) "linked" else ""}\n")
                }
            }
            if (BuildConfig.GLINT_TEST) {
                val how = linked.values.flatten().filter { it.rank == 0 }.groupingBy { it.how }.eachCount()
                log("address ${index + 1}: ${counted.count / 1024} KB${if (gz) " packed" else ""}, ${counts.channels} guide channels, ${counts.programmes} programmes, " +
                    "$linkedOurs of ours linked $how, ${lists.size} with programmes ahead ($programmes kept), ${android.os.SystemClock.uptimeMillis() - began} ms$note")
            }
            prefs(app).edit().putString("ids:$url", JSONArray(lists.keys.toList()).toString()).apply()
            return lists.keys
        } finally {
            conn.disconnect()
        }
    }

    /** Opens [url], following up to 3 moves (also http to https, which the system does not follow by itself). */
    private fun open(url: String, etag: String?, modified: String?): HttpURLConnection {
        var u = url
        repeat(4) {
            val conn = (URL(u).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000; readTimeout = 60_000; instanceFollowRedirects = false
                setRequestProperty("User-Agent", USER_AGENT)
                if (etag != null) setRequestProperty("If-None-Match", etag)
                if (modified != null) setRequestProperty("If-Modified-Since", modified)
            }
            val code = conn.responseCode
            if (code in 300..399 && code != HttpURLConnection.HTTP_NOT_MODIFIED) {
                val next = conn.getHeaderField("Location")
                conn.disconnect()
                if (next == null) throw java.io.IOException("move without address")
                u = URL(URL(u), next).toString()
                if (!isAddress(u)) throw java.io.IOException("moved to a non-web address")
                return@repeat
            }
            return conn
        }
        throw java.io.IOException("too many moves")
    }

    /** Counts what is read and stops at [max] bytes. */
    private class Counted(input: InputStream, private val max: Long) : java.io.FilterInputStream(input) {
        var count = 0L
        override fun read(): Int = super.read().also { if (it >= 0) { count++; check() } }
        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) { count += it; check() } }
        private fun check() { if (count > max) throw java.io.IOException("file over the size limit") }
    }

    /** Test builds' log, and the problem report (address numbers and counts only, never an address). */
    private fun log(text: String) {
        if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintGuide", text)
        Diag.log("guide", text)
    }

    // ---- Test builds ----

    /**
     * adb shell am broadcast -a com.osama.xtreamtv.glinttest.GUIDEADD --es url <address>   (add, then fetch now)
     * adb shell am broadcast -a com.osama.xtreamtv.glinttest.GUIDERUN [--ez full true]     (fetch now; full: every file read again)
     * adb shell am broadcast -a com.osama.xtreamtv.glinttest.GUIDECLEAR                   (remove every address)
     */
    fun listenForTests(app: android.app.Application) {
        if (!BuildConfig.GLINT_TEST) return
        fun receiver(block: (android.content.Intent) -> Unit) = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: android.content.Intent) = block(i)
        }
        val add = receiver { i -> val u = i.getStringExtra("url").orEmpty(); log("test: add ${if (add(app, u)) "ok" else "refused"} (${addresses(app).size} addresses)"); start(app, "test") }
        val run = receiver { i -> fullForTests = i.getBooleanExtra("full", false); start(app, "test") }
        val clear = receiver { save(app, emptyList()); log("test: addresses cleared") }
        val flags = if (android.os.Build.VERSION.SDK_INT >= 33) Context.RECEIVER_EXPORTED else 0
        for ((r, action) in listOf(add to "GUIDEADD", run to "GUIDERUN", clear to "GUIDECLEAR")) {
            val f = android.content.IntentFilter("com.osama.xtreamtv.glinttest.$action")
            @Suppress("UnspecifiedRegisterReceiverFlag")
            if (android.os.Build.VERSION.SDK_INT >= 33) app.registerReceiver(r, f, flags) else app.registerReceiver(r, f)
        }
    }
}
