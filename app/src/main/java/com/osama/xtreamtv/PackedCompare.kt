package com.osama.xtreamtv

import android.content.Context
import java.io.File

/**
 * Test builds only (6 Dec 2026): today's rows against the complete packed list, on this TV's own titles, before
 * the app ever switches. Nothing the app shows changes: the packed list is only read here.
 *
 *   adb push <index2>/. /sdcard/Android/data/com.osama.xtreamtv.glinttest/files/format2/
 *   adb shell am broadcast -a com.osama.xtreamtv.glinttest.LIBRARY --ez packed_compare true
 *
 * The answer each way is set against the provider's own film number where the playlist gives one (right / wrong /
 * none), and against the link the TV already keeps. Logs under GlintPacked.
 */
object PackedCompare {
    private const val TAG = "GlintPacked"
    @Volatile private var running = false

    private class Tally { var right = 0; var wrong = 0; var none = 0 }

    fun start(app: Context) {
        if (!BuildConfig.GLINT_TEST || running) return
        running = true
        Thread({ try { run(app) } catch (e: Throwable) { android.util.Log.w(TAG, "stopped: $e") } finally { running = false } }, "packed-compare").apply { isDaemon = true; start() }
    }

    fun clear() { if (BuildConfig.GLINT_TEST) runCatching { Format2Store.clear(Ratings.db.writableDatabase) }.onSuccess { android.util.Log.i(TAG, "packed list removed") } }

    private fun log(s: String) { android.util.Log.i(TAG, s) }

    private fun run(app: Context) {
        val db = Ratings.db.writableDatabase
        val dir = File(app.getExternalFilesDir(null), "format2")
        val m = Format2Store.parseManifest(File(dir, "manifest2.json").readText())
        val have = db.rawQuery("SELECT v FROM meta WHERE k = 'packed_version'", null).use { c -> if (c.moveToFirst()) c.getString(0) else null }
        if (!Format2Store.ready(db) || have != m.version.toString()) {
            val t0 = android.os.SystemClock.elapsedRealtime()
            val n = Format2Store.install(db, dir, m)
            log("taken in: $n groups in ${android.os.SystemClock.elapsedRealtime() - t0} ms")
        }
        val packed = Format2Store.clues(db) ?: return log("no list")
        val pl = Prefs(app).activeId ?: return log("no playlist")
        for (type in listOf(ContentType.MOVIE, ContentType.SERIES)) {
            val list = Session.streamCache["${type.name}:__all__"].orEmpty()
            if (list.isEmpty()) { log("${type.name}: no titles loaded yet (open Movies/Series first)"); continue }
            val kind = if (type == ContentType.MOVIE) "movie" else "show"
            val rows = Tally(); val pk = Tally()
            var same = 0; var onlyRows = 0; var onlyPacked = 0; var differ = 0; var keptAgree = 0; var keptDiffer = 0
            val how = HashMap<String, IntArray>()  // packed rule -> [right, wrong]
            val samples = ArrayList<String>()
            var packedNs = 0L
            for (item in list) {
                val hint = item.categoryIds.firstNotNullOfOrNull { Versions.categoryYearOf["${type.name}:$it"] }
                val file = Harvest.posterFileOf(item.image)
                val rating = Harvest.providerRating(item.rating)
                val a = runCatching { Harvest.decide(type, item.name, item.year, file, hint, RowClues::poster, RowClues::names, rating) }.getOrNull()
                val t0 = System.nanoTime()
                val b = runCatching { Harvest.decide(type, item.name, item.year, file, hint, packed::poster, packed::names, rating) }.getOrNull()
                packedNs += System.nanoTime() - t0
                when {
                    a?.first == b?.first -> same++
                    a == null -> onlyPacked++
                    b == null -> onlyRows++
                    else -> differ++
                }
                val truth = item.tmdb?.trim()?.takeIf { t -> t.toLongOrNull()?.let { it > 0 } == true }?.let { "tmdb/$kind/$it" }
                if (truth != null) {
                    fun count(t: Tally, got: String?) { when (got) { null -> t.none++; truth -> t.right++; else -> t.wrong++ } }
                    count(rows, a?.first); count(pk, b?.first)
                    b?.let { (ref, h) -> how.getOrPut(h) { IntArray(2) }[if (ref == truth) 0 else 1]++ }
                    if (b != null && b.first != truth && a?.first == truth && samples.size < 12) samples.add("now wrong: '${item.name}' (${item.year ?: "-"}) ${b.second} -> ${b.first}, provider ${truth}")
                } else if (b != null) {
                    val kept = Ratings.fillState("$pl:${type.name}:${item.id}").second
                    if (kept != null && !kept.startsWith("local/")) { if (kept == b.first) keptAgree++ else keptDiffer++ }
                }
            }
            val withNumber = rows.right + rows.wrong + rows.none
            fun pct(n: Int) = if (withNumber == 0) "-" else "%.1f%%".format(100.0 * n / withNumber)
            log("${type.name}: ${list.size} titles; same answer $same, only today's rows $onlyRows, only the complete list $onlyPacked, different film $differ")
            log("${type.name}: $withNumber with the provider's film number. Today's rows: right ${rows.right} (${pct(rows.right)}), wrong ${rows.wrong} (${pct(rows.wrong)}), none ${rows.none} (${pct(rows.none)})")
            log("${type.name}: complete list: right ${pk.right} (${pct(pk.right)}), wrong ${pk.wrong} (${pct(pk.wrong)}), none ${pk.none} (${pct(pk.none)})")
            log("${type.name}: complete list by rule: " + how.entries.sortedBy { it.key }.joinToString("; ") { "${it.key} ${it.value[0]} right / ${it.value[1]} wrong" })
            log("${type.name}: no provider number: complete list agrees with the TV's kept link $keptAgree, differs $keptDiffer")
            log("${type.name}: complete list decide: ${packedNs / 1_000_000} ms for ${list.size} titles")
            samples.forEach { log("${type.name}: $it") }
        }
        log("done")
    }
}
