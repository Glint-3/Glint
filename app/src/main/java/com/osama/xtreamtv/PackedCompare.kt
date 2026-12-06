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
        if (Format2Store.clues(db) == null) return log("no list")
        val pl = Prefs(app).activeId ?: return log("no playlist")
        for (type in listOf(ContentType.MOVIE, ContentType.SERIES)) {
            val list = Session.streamCache["${type.name}:__all__"].orEmpty()
            if (list.isEmpty()) { log("${type.name}: no titles loaded yet (open Movies/Series first)"); continue }
            fun hintOf(item: StreamItem) = item.categoryIds.firstNotNullOfOrNull { Versions.categoryYearOf["${type.name}:$it"] }
            fun decideWith(src: ClueSource, item: StreamItem) = runCatching {
                Harvest.decide(type, item.name, item.year, Harvest.posterFileOf(item.image), hintOf(item), src::poster, src::names, Harvest.providerRating(item.rating))
            }.getOrNull()
            // 1. Answers: today's rows against the packed list with the TV's own clues beside it (what the switch would use).
            val packed = Format2Store.clues(db)!!
            val combined = CombinedClues(packed)
            var same = 0; var onlyRows = 0; var onlyNew = 0; var differ = 0; var keptAgree = 0; var keptDiffer = 0; var rowsKeptDiffer = 0
            val onlyRowsSamples = ArrayList<String>(); val differSamples = ArrayList<String>()
            val ruleCount = HashMap<String, Int>()
            val t0 = System.nanoTime()
            for (item in list) {
                val a = decideWith(RowClues, item)
                val b = decideWith(combined, item)
                b?.second?.let { ruleCount[it] = (ruleCount[it] ?: 0) + 1 }
                val kept = Ratings.fillState("$pl:${type.name}:${item.id}").second?.takeIf { !it.startsWith("local/") }
                if (kept != null && b != null) { if (kept == b.first) keptAgree++ else keptDiffer++ }
                if (kept != null && a != null && kept != a.first) rowsKeptDiffer++
                val line = { "'${item.name}' (${item.year ?: "-"}) rows ${a?.second ?: "-"} ${a?.first ?: "-"}; new ${b?.second ?: "-"} ${b?.first ?: "-"}; kept ${kept ?: "-"}" }
                when {
                    a?.first == b?.first -> same++
                    a == null -> onlyNew++
                    b == null -> { onlyRows++; if (onlyRowsSamples.size < 15) onlyRowsSamples.add(line()) }
                    else -> { differ++; if (differSamples.size < 15) differSamples.add(line()) }
                }
            }
            val both = (System.nanoTime() - t0) / 1_000_000
            log("${type.name}: ${list.size} titles; same answer $same, only today's rows $onlyRows, only the new list $onlyNew, different film $differ")
            log("${type.name}: TV's kept link: new list agrees $keptAgree, differs $keptDiffer (today's rows differ $rowsKeptDiffer)")
            log("${type.name}: new list by rule: " + ruleCount.entries.sortedBy { it.key }.joinToString("; ") { "${it.key} ${it.value}" })
            log("${type.name}: both ways ${both} ms; groups unpacked ${packed.misses.joinToString("/")} (names/posters/facts/plain) in ${packed.missNanos / 1_000_000} ms")
            onlyRowsSamples.forEach { log("${type.name}: only rows: $it") }
            differSamples.forEach { log("${type.name}: different: $it") }
            // 2. Speed: the new list alone, with a bigger cache, titles in name-group order.
            for (cache in listOf(96, 2048)) {
                System.gc()
                val rt = Runtime.getRuntime(); val before = rt.totalMemory() - rt.freeMemory()
                val p2 = Format2Store.clues(db, cache)!!
                val c2 = CombinedClues(p2)
                val sorted = list.sortedBy { Harvest.nameKey(type.name, it.name)?.let(Format2::group) ?: -1 }
                val s0 = System.nanoTime()
                for (item in sorted) decideWith(c2, item)
                val ms = (System.nanoTime() - s0) / 1_000_000
                val after = rt.totalMemory() - rt.freeMemory()
                log("${type.name}: speed, cache $cache, sorted: $ms ms (${"%.2f".format(ms.toDouble() / list.size)} ms a title); unpacked ${p2.misses.joinToString("/")} in ${p2.missNanos / 1_000_000} ms; memory +${(after - before) / 1_048_576} MB")
            }
        }
        log("done")
    }
}
