package com.osama.xtreamtv

import org.json.JSONObject
import org.junit.Test
import java.io.File

/**
 * A measurement, not a build test (GLINT_BENCH=1): the playlist keys' size and what making them allocates, with the
 * bench's real playlist titles (.uitest/bench, never in git). TV check 28 Nov: heap 166 of 192 MB during "keys".
 */
class KeysMemoryBenchTest {
    @Test fun measure() {
        if (System.getenv("GLINT_BENCH") != "1") return
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null && !File(dir, ".uitest/bench/bench-lists.jsonl").exists()) dir = dir.parentFile
        val f = dir?.let { File(it, ".uitest/bench/bench-lists.jsonl") } ?: return
        val byPl = HashMap<String, MutableList<StreamItem>>()
        f.bufferedReader().forEachLine { line ->
            if (line.isBlank()) return@forEachLine
            val o = JSONObject(line)
            val t = ContentType.valueOf(o.getString("t"))
            if (t == ContentType.LIVE) return@forEachLine
            byPl.getOrPut(o.getString("pl")) { ArrayList() }.add(StreamItem(t, o.getString("id"), o.getString("name"), null, null, null, null, null, year = o.optString("year").takeIf { it.isNotEmpty() }))
        }
        val items = byPl.values.maxByOrNull { it.size } ?: return
        val rt = Runtime.getRuntime()
        fun used(): Long { repeat(3) { System.gc(); Thread.sleep(100) }; return rt.totalMemory() - rt.freeMemory() }
        val before = used()
        val t0 = System.nanoTime()
        val keys = LibraryImport.keysOf(items.filter { true })   // several threads: allocation of the others not counted here
        val ms = (System.nanoTime() - t0) / 1_000_000
        val after = used()
        val nameKeys = keys.names.values.sumOf { it.size }
        val readings = items.take(5000).sumOf { Versions.otherReadings(Versions.cleaned(it.name, it.year).first).size }
        println("KEYS BENCH: titles ${items.size}, name keys $nameKeys, poster codes ${keys.posters.values.sumOf { it.size }}, made in $ms ms")
        println("KEYS BENCH: kept after making ${(after - before) / 1_048_576} MB; readings per title (first 5,000) ${"%.1f".format(readings / 5000.0)}")
        val maxR = items.take(5000).maxOf { Versions.otherReadings(Versions.cleaned(it.name, it.year).first).size }
        println("KEYS BENCH: most readings for one title $maxR")
    }
}
