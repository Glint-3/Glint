package com.osama.xtreamtv

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Foundations fd13: the golden set of live channel names (qa/golden/channels.json).
 * - every case: [Channels.read] gives its key, name, height, HEVC, 50 frames, backup, raw,
 *   timeshift and country;
 * - [Channels.group] over the whole list: cases of one group are one channel, cases of two groups never;
 * - "order": copies best first for a TV that can or cannot play 4K;
 * - "guide": the guide id a channel's copies give.
 *
 * A case marked "known" is one the app gets wrong today: listed, not failed. Every answer is written
 * to app/build/golden/channels.tsv (python scripts/test.py golden reads it).
 */
class GoldenChannelsTest {

    private class Case(val id: String, val raw: String, val expected: Channels.Facts, val group: String, val known: String?)

    private fun root(): File {
        var dir: File? = File(System.getProperty("user.dir")!!).absoluteFile
        while (dir != null && !File(dir, "qa/golden/channels.json").exists()) dir = dir.parentFile
        return dir ?: error("qa/golden/channels.json not found above ${System.getProperty("user.dir")}")
    }

    private fun text(o: JSONObject, key: String): String? = if (o.has(key) && !o.isNull(key)) o.getString(key) else null
    private fun strings(a: JSONArray): List<String> = (0 until a.length()).map { a.getString(it) }

    private fun cases(json: JSONObject): List<Case> {
        val arr = json.getJSONArray("cases")
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            Case(
                o.getString("id"), o.getString("raw"),
                Channels.Facts(
                    key = o.getString("key"), name = o.getString("name"), height = o.optInt("height", 0),
                    hevc = o.optBoolean("hevc"), fps50 = o.optBoolean("fps50"), backup = o.optBoolean("backup"),
                    raw = o.optBoolean("rawFeed"), timeshift = o.optInt("timeshift", 0), region = text(o, "region"),
                ),
                text(o, "group") ?: o.getString("id"), text(o, "known"),
            )
        }
    }

    private fun differences(want: Channels.Facts, got: Channels.Facts): List<String> = listOfNotNull(
        "key".takeIf { want.key != got.key }, "name".takeIf { want.name != got.name },
        "height".takeIf { want.height != got.height }, "hevc".takeIf { want.hevc != got.hevc },
        "fps50".takeIf { want.fps50 != got.fps50 }, "backup".takeIf { want.backup != got.backup },
        "raw".takeIf { want.raw != got.raw }, "timeshift".takeIf { want.timeshift != got.timeshift },
        "region".takeIf { want.region != got.region },
    )

    private fun show(f: Channels.Facts): String = listOfNotNull(
        "key=${f.key}", "name=${f.name}", f.height.takeIf { it > 0 }?.let { "height=$it" }, "hevc".takeIf { f.hevc },
        "50fps".takeIf { f.fps50 }, "backup".takeIf { f.backup }, "raw".takeIf { f.raw },
        f.timeshift.takeIf { it > 0 }?.let { "+$it" }, f.region?.let { "region=$it" },
    ).joinToString(" ")

    private fun canPlay(can4k: Boolean) = Channels.CanPlay { h, _ -> h < 2000 || can4k }

    @Test
    fun everyCase() {
        val root = root()
        val json = JSONObject(File(root, "qa/golden/channels.json").readText(Charsets.UTF_8))
        val cases = cases(json)
        assertTrue("The golden set has ${cases.size} cases; at least 150 are expected", cases.size >= 150)
        assertTrue("Two cases share an id", cases.map { it.id }.toSet().size == cases.size)

        // One channel per group, over the whole list.
        val sources = cases.map { Channels.Source(it.id, it.raw) }
        val channels = Channels.group(sources, canPlay(true))
        val channelOf = HashMap<String, Int>()
        channels.forEachIndexed { i, ch -> ch.copies.forEach { channelOf[it.id] = i } }
        val byId = cases.associateBy { it.id }

        val lines = ArrayList<String>()
        lines.add(listOf("id", "result", "known", "raw", "expected", "answered", "problems").joinToString("\t"))
        val broken = ArrayList<String>()
        var fixed = 0
        for (c in cases) {
            val answer = Channels.read(c.raw)
            val problems = ArrayList(differences(c.expected, answer))
            val mine = channels[channelOf.getValue(c.id)].copies.map { byId.getValue(it.id) }
            mine.filter { it.group != c.group }.forEach { problems.add("one channel with ${it.id}") }
            cases.filter { it.group == c.group && it !in mine }.forEach { problems.add("not one channel with ${it.id}") }
            val result = when {
                problems.isEmpty() && c.known == null -> "PASS"
                problems.isEmpty() -> { fixed++; "FIXED" }
                c.known != null -> "KNOWN"
                else -> "FAIL"
            }
            if (result == "FAIL") broken.add("${c.id} \"${c.raw}\": answered [${show(answer)}], expected [${show(c.expected)}]; ${problems.joinToString("; ")}")
            lines.add(listOf(c.id, result, c.known.orEmpty(), c.raw, show(c.expected), show(answer), problems.joinToString("; "))
                .joinToString("\t") { it.replace('\t', ' ') })
        }

        // Copies best first.
        val order = json.optJSONArray("order") ?: JSONArray()
        for (i in 0 until order.length()) {
            val o = order.getJSONObject(i)
            val names = strings(o.getJSONArray("names"))
            val want = strings(o.getJSONArray("expected"))
            val got = Channels.order(names.mapIndexed { j, n -> Channels.Source("o$j", n) }, canPlay(o.getBoolean("can4k"))).map { it.name }
            val id = "order${i + 1}"
            val ok = got == want
            if (!ok) broken.add("$id: answered $got, expected $want")
            lines.add(listOf(id, if (ok) "PASS" else "FAIL", "", names.joinToString(" / "), want.joinToString(" / "), got.joinToString(" / "), if (ok) "" else "order")
                .joinToString("\t"))
        }

        // The guide id.
        val guide = json.optJSONArray("guide") ?: JSONArray()
        for (i in 0 until guide.length()) {
            val o = guide.getJSONObject(i)
            val copies = o.getJSONArray("copies")
            val list = (0 until copies.length()).map { j ->
                val pair = copies.getJSONArray(j)
                Channels.Source("g$j", pair.getString(0), if (pair.isNull(1)) null else pair.getString(1))
            }
            val made = Channels.group(list, canPlay(true))
            val want = o.getString("expected")
            val got = made.joinToString(" | ") { it.guideId }
            val id = "guide${i + 1}"
            val ok = made.size == 1 && got == want
            if (!ok) broken.add("$id: answered $got (${made.size} channels), expected $want")
            lines.add(listOf(id, if (ok) "PASS" else "FAIL", "", list.joinToString(" / ") { "${it.name}=${it.epgId}" }, want, got, if (ok) "" else "guide id")
                .joinToString("\t"))
        }

        val out = File(root, "app/build/golden/channels.tsv")
        out.parentFile.mkdirs()
        out.writeText(lines.joinToString("\n") + "\n", Charsets.UTF_8)
        println("Golden channels: ${cases.size} names in ${channels.size} channels, ${order.length()} order and ${guide.length()} guide cases; " +
            "${lines.count { it.contains("\tPASS\t") }} pass, ${lines.count { it.contains("\tKNOWN\t") }} known mistakes, $fixed fixed (remove their \"known\" mark), ${broken.size} wrong")
        assertTrue("${broken.size} golden channel case(s) wrong:\n" + broken.joinToString("\n"), broken.isEmpty())
    }
}
