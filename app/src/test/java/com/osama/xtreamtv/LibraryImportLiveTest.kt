package com.osama.xtreamtv

import org.json.JSONObject
import org.junit.Test
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.util.zip.GZIPInputStream

/**
 * The import's reading part on the real library and a real playlist, only when asked (counts and
 * times only; laptop speed, the TV is several times slower):
 *   GLINT_LIBRARY_DIR=.uitest/keeper/out/lib GLINT_BENCH_LISTS=.uitest/bench/bench-lists.jsonl
 */
class LibraryImportLiveTest {
    private fun lines(f: File) = BufferedReader(InputStreamReader(GZIPInputStream(f.inputStream().buffered(1 shl 16)), Charsets.UTF_8), 1 shl 16).lineSequence()

    @Test fun readTheLibraryAgainstEachPlaylist() {
        val dir = File(System.getenv("GLINT_LIBRARY_DIR") ?: return)
        val lists = File(System.getenv("GLINT_BENCH_LISTS") ?: return)
        val m = LibraryFetch.parseManifest(File(dir, "manifest.json").readText())
        val byPlaylist = HashMap<String, MutableList<StreamItem>>()
        lists.forEachLine { ln ->
            if (ln.isBlank()) return@forEachLine
            val o = JSONObject(ln)
            val pf = o.optString("pf").takeIf { it.isNotEmpty() }
            byPlaylist.getOrPut(o.getString("pl")) { ArrayList() }.add(StreamItem(ContentType.valueOf(o.getString("t")), o.getString("id"), o.getString("name"),
                pf?.let { "http://x/t/p/w500/$it.jpg" }, null, null, null, null, year = o.optString("year").takeIf { it.isNotEmpty() }))
        }
        for ((pl, items) in byPlaylist) {
            var t = System.currentTimeMillis()
            val keys = LibraryImport.keysOf(items)
            val tKeys = System.currentTimeMillis() - t; t = System.currentTimeMillis()
            val found = LibraryImport.Found()
            var lines = 0
            for (p in m.match) for (ln in lines(File(dir, p))) { lines++; LibraryImport.parseMatch(ln)?.let { LibraryImport.scan(it, keys, true, found) } }
            val tMatch = System.currentTimeMillis() - t; t = System.currentTimeMillis()
            var cards = 0
            for (p in m.show) for (ln in lines(File(dir, p))) { val id = LibraryImport.idOfLine(ln); if (id != null && id in found.ids) { LibraryImport.workOf(JSONObject(ln), LibraryImport.refOf(id)); LibraryImport.artOf(JSONObject(ln)); cards++ } }
            val tShow = System.currentTimeMillis() - t
            println("LibraryImportLive ${pl.take(8)}: ${items.size} titles, ${keys.names.values.sumOf { it.size }} keys, ${keys.posters.values.sumOf { it.size }} poster codes; " +
                "$lines cards read -> ${found.ids.size} films taken, ${found.names.size} name clues, ${found.posters.size} poster clues, $cards cards parsed; " +
                "keys $tKeys ms, match $tMatch ms, show $tShow ms; heap ${(Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / 1_048_576} MB")
        }
    }
}
