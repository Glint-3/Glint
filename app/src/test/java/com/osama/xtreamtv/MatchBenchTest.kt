package com.osama.xtreamtv

import org.json.JSONObject
import org.junit.Test
import java.io.File

/**
 * The matching test bench (2026-11-20; the owner's goal: 80% of a playlist the library has never
 * seen matched at once, at most 1 wrong in 100).
 *
 * Not a test of the build: it does nothing unless the bench's data is on this computer
 * (`.uitest/bench/`, copied from the TV by the BENCH test broadcast and `scripts/bench_prepare.py`;
 * never in git). With the data, it plays "this playlist was never seen": the library knows only
 * what the OTHER playlist taught it (and, in the second half, the films read in advance), and
 * every title whose film the provider itself names (the known right answer) is put through
 * [Harvest.decide], the very code the app runs. For each way of matching: how many titles it
 * catches, and how many it gets wrong. The report goes to `.uitest/bench/report.txt`.
 *
 * Run: `python scripts/bench.py`.
 */
class MatchBenchTest {

    private class Title(val pl: String, val type: ContentType, val id: String, val name: String, val year: String?, val cat: String?, val file: String?, val img: Int, val added: Long, val rating: Double, val ratingText: String?)
    private class Work(val year: Int, val lang: String, val name: String)
    /** A film read in advance (scripts/bench_read.py): every name it is known by, its year, its posters, how well known. */
    private class Advance(val year: Int, val names: List<String>, val posters: List<String>, val votes: Int, val main: Int = 2, val minutes: Int = 0)

    private fun benchDir(): File? {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null && !File(dir, ".uitest/bench/bench-lists.jsonl").exists()) dir = dir.parentFile
        return dir?.let { File(it, ".uitest/bench") }?.takeIf { File(it, "truth.tsv").exists() }
    }

    private fun rows(file: File): Sequence<List<String>> = file.bufferedReader(Charsets.UTF_8).lineSequence().filter { it.isNotEmpty() }.map { it.split('\t') }

    private val titles = ArrayList<Title>()
    private val truth = HashMap<String, Pair<String, String>>()
    private val tmdbPosters = HashMap<String, String>()
    private val tmdbNames = HashMap<String, MutableList<Harvest.NameHit>>()
    private val works = HashMap<String, Work>()
    private val advance = HashMap<String, Advance>()
    /** Each film's average score at TMDB (scripts/bench_advance.py --ratings). */
    private val average = HashMap<String, Double>()

    /**
     * The hold-out (main session's review, 25 Nov): rules are tuned on 70% of each playlist's titles and
     * checked on the other 30%, never looked at while tuning. GLINT_BENCH_PART = "tune" | "hold" | unset (all).
     * A title's part is fixed by its id, so it never moves between runs.
     */
    private val part: String? = System.getenv("GLINT_BENCH_PART")?.takeIf { it == "tune" || it == "hold" }
    private fun inPart(t: Title): Boolean {
        if (part == null) return true
        val hold = (("${t.pl}|${t.id}").hashCode() and 0x7fffffff) % 10 < 3
        return if (part == "hold") hold else !hold
    }

    @Test
    fun bench() {
        // Only when asked for (scripts/bench.py sets it): the bench is a measurement, not one of the build's tests.
        if (System.getenv("GLINT_BENCH") != "1") return
        val dir = benchDir() ?: return
        File(dir, "bench-lists.jsonl").bufferedReader(Charsets.UTF_8).forEachLine { line ->
            if (line.isBlank()) return@forEachLine
            val o = JSONObject(line)
            titles.add(Title(o.getString("pl"), ContentType.valueOf(o.getString("t")), o.getString("id"), o.getString("name"),
                o.optString("year").takeIf { it.isNotEmpty() }, o.optString("cat").takeIf { it.isNotEmpty() }, o.optString("pf").takeIf { it.isNotEmpty() }, o.optInt("img"), o.optLong("added"), o.optString("rating").toDoubleOrNull() ?: 0.0, o.optString("rating").takeIf { it.isNotEmpty() }))
        }
        for (r in rows(File(dir, "truth.tsv"))) truth["${r[0]}|${r[1]}|${r[2]}"] = r[3] to r.getOrElse(4) { "" }
        for (r in rows(File(dir, "poster_clue.tsv"))) if (r[2] == "3") tmdbPosters[r[0]] = r[1]
        for (r in rows(File(dir, "name_clue.tsv"))) if (r[3] == "3") tmdbNames.getOrPut(r[0]) { ArrayList(1) }.add(Harvest.NameHit(r[1], r[2].toIntOrNull() ?: 0, 3))
        for (r in rows(File(dir, "works.tsv"))) works[r[0]] = Work(r[1].toIntOrNull() ?: 0, r.getOrElse(2) { "" }, r.getOrElse(3) { "" })
        File(dir, "ratings.tsv").takeIf { it.exists() }?.let { f -> for (r in rows(f)) r[1].toDoubleOrNull()?.let { average[r[0]] = it } }
        var allNames = 0
        File(dir, "advance.jsonl").takeIf { it.exists() }?.bufferedReader(Charsets.UTF_8)?.forEachLine { line ->
            if (line.isBlank()) return@forEachLine
            // (The file may be growing while this runs: a line not whole yet is passed over.)
            val o = runCatching { JSONObject(line) }.getOrNull() ?: return@forEachLine
            if (o.optInt("gone") == 1) return@forEachLine
            val n = o.optJSONArray("names"); val ps = o.optJSONArray("posters")
            if (o.optInt("all") >= 0) allNames++
            advance[o.getString("ref")] = Advance(o.optInt("year"), (0 until (n?.length() ?: 0)).map { n!!.getString(it) }, (0 until (ps?.length() ?: 0)).map { ps!!.getString(it) }, o.optInt("votes"), o.optInt("main", 2), o.optInt("min"))
            works.putIfAbsent(o.getString("ref"), Work(o.optInt("year"), o.optString("lang"), n?.optString(0).orEmpty()))
        }

        File(dir, "probe-durations.tsv").takeIf { it.exists() }?.let { f -> for (r in rows(f)) r.getOrNull(1)?.toLongOrNull()?.let { if (it > 0) secsOf[r[0]] = it } }
        val out = StringBuilder()
        val playlists = titles.map { it.pl }.distinct()
        out.append(when (part) { "tune" -> "[TUNING PART: 70% of titles]\n"; "hold" -> "[HOLD-OUT PART: 30% of titles, never tuned on]\n"; else -> "" })
        out.append("Matching bench: ${titles.size} titles of ${playlists.size} playlists, ${truth.size} identified · read in advance: ${advance.size} films ($allNames with every name)\n")
        out.append("Each line: a playlist never seen. right = matched to the film the provider itself names; wrong = matched to another film.\n")
        for (b in playlists) for (a in playlists) if (a != b) for (type in listOf(ContentType.MOVIE, ContentType.SERIES)) {
            out.append("\n== ${type.name.lowercase()} of playlist ${b.take(8)}, the library taught by ${a.take(8)} ==\n")
            scenario(out, a, b, type, false, 0, true, "the other playlist only")
            if (advance.isNotEmpty()) {
                scenario(out, a, b, type, true, 0, true, "+ advance films, every name sure")
                scenario(out, a, b, type, true, 20, true, "+ advance films, a name alone needs 20 votes")
                scenario(out, a, b, type, true, 100, true, "+ advance films, a name alone needs 100 votes")
                scenario(out, a, b, type, true, 300, true, "+ advance films, a name alone needs 300 votes")
                scenario(out, a, b, type, true, 100, false, "   the same (100 votes) without the category's year")
                detail(out, a, b, type, 100)
            }
        }
        File(dir, "report.txt").writeText(out.toString(), Charsets.UTF_8)
        File(dir, "probe-ids.tsv").writeText(probeIds.joinToString("\n"), Charsets.UTF_8)
        File(dir, "wrongs${part?.let { "-$it" }.orEmpty()}.tsv").writeText(
            "playlist\tkind\trule\ttitle\tyear\tcategory\tprovider rating\tours ref\tours name\tours year\tprovider ref\tprovider name\tprovider year\n" + wrongs.joinToString("\n"), Charsets.UTF_8)
        println(out)
    }

    /**
     * The films read in advance, as the library keeps them: each name's key (made by the app's own
     * rule) with the film, its year and how sure; each poster file with the film. Written as plain
     * tables for scripts/advance_pack.py, which makes the library file the TV takes in.
     * A name alone is sure from 20 votes (bench, 2026-11-20). Names in scripts no provider of ours
     * writes in (neither Latin nor Arabic letters) are left out: they would only take room.
     */
    @Test
    fun pack() {
        if (System.getenv("GLINT_BENCH") != "1") return
        val dir = benchDir() ?: return
        val file = File(dir, "advance.jsonl").takeIf { it.exists() } ?: return
        File(dir, "ratings.tsv").takeIf { it.exists() }?.let { f -> for (r in rows(f)) r[1].toDoubleOrNull()?.let { average[r[0]] = it } }
        var films = 0; var names = 0; var left = 0; var posters = 0
        File(dir, "pack-names.tsv").bufferedWriter(Charsets.UTF_8).use { wn ->
            File(dir, "pack-posters.tsv").bufferedWriter(Charsets.UTF_8).use { wp ->
                val seen = HashSet<String>()
                file.bufferedReader(Charsets.UTF_8).forEachLine { line ->
                    if (line.isBlank()) return@forEachLine
                    val o = runCatching { JSONObject(line) }.getOrNull() ?: return@forEachLine
                    if (o.optInt("gone") == 1) return@forEachLine
                    val ref = o.getString("ref")
                    val kind = Harvest.kindOf(ref)
                    val sure = if (o.optInt("votes") >= 20) 3 else 2
                    val year = o.optInt("year")
                    val avg = average[ref]?.let { Math.round(it * 10).toInt() } ?: 0
                    val n = o.optJSONArray("names"); val ps = o.optJSONArray("posters")
                    // The file holds a film twice when it was read again with every name: the keys are written once.
                    val first = seen.add(ref)
                    if (first) films++
                    for (i in 0 until (n?.length() ?: 0)) {
                        val key = Harvest.nameKey(kind, n!!.getString(i)) ?: continue
                        val body = key.substringAfter('|')
                        val ours = body.all { it.code < 0x250 || it in '؀'..'ۿ' || it in 'Ḁ'..'ỿ' }
                        if (!ours) { left++; continue }
                        if (seen.add("$ref|$key")) { wn.write("$key\t$ref\t$year\t$sure\t$avg\n"); names++ }
                    }
                    for (i in 0 until (ps?.length() ?: 0)) {
                        val f = ps!!.getString(i)
                        if (f.length in 20..40 && seen.add("p|$f")) { wp.write("$f\t$ref\t3\n"); posters++ }
                    }
                }
            }
        }
        println("pack: $films films, $names names kept, $left names in other scripts left out, $posters posters")
    }

    private class Library(val films: HashSet<String>, val posters: HashMap<String, String>, val names: HashMap<String, MutableList<Harvest.NameHit>>)

    /** What playlist [a] taught the library, and (with [ahead]) the films read in advance; a name alone is sure from [votes] votes. */
    private fun library(a: String, type: ContentType, ahead: Boolean, votes: Int): Library {
        val kind = type.name
        val films = HashSet<String>()
        for (t in titles) if (t.pl == a && t.type == type) truth["${t.pl}|$kind|${t.id}"]?.let { films.add(it.first) }
        val posters = HashMap<String, String>()
        for ((f, r) in tmdbPosters) if (r in films) posters[f] = r
        val names = HashMap<String, MutableList<Harvest.NameHit>>()
        // A film some playlist has is sure by that alone; one only read in advance, from [votes] votes.
        val had = HashSet(films)
        fun sure(ref: String) = if (votes <= 0 || ref in had || (advance[ref]?.votes ?: -1) >= votes) 3 else 2
        fun put(key: String, ref: String, year: Int, s: Int) {
            val list = names.getOrPut(key) { ArrayList(1) }
            val i = list.indexOfFirst { it.ref == ref }
            val avg = average[ref]?.let { Math.round(it * 10).toInt() } ?: 0
            if (i < 0) list.add(Harvest.NameHit(ref, year, s, avg)) else if (list[i].sure < s) list[i] = Harvest.NameHit(ref, year, s, avg)
        }
        for ((k, list) in tmdbNames) if (k.startsWith("$kind|")) for (c in list) if (c.ref in films) put(k, c.ref, c.year, sure(c.ref))
        val aYear = Regex("(19|20)[0-9]{2}")
        for (t in titles) {
            if (t.pl != a || t.type != type) continue
            val ref = truth["${t.pl}|$kind|${t.id}"]?.first ?: continue
            t.file?.let { posters.putIfAbsent(it, ref) }
            val (clean, written) = Versions.cleaned(t.name, t.year)
            val key = Harvest.nameKey(kind, clean) ?: continue
            put(key, ref, written ?: t.year?.let { aYear.find(it)?.value?.toInt() } ?: 0, 1)
        }
        if (ahead) {
            val prefix = if (type == ContentType.MOVIE) "tmdb/movie/" else "tmdb/show/"
            for ((ref, adv) in advance) {
                if (!ref.startsWith(prefix)) continue
                films.add(ref)
                for (f in adv.posters) posters.putIfAbsent(f, ref)
                val s = sure(ref)
                // As the TV takes them in (LibraryImport.scan): a translated title in Latin letters helps with a year only.
                val mainKeys = adv.names.take(adv.main).mapNotNull { Harvest.nameKey(kind, it) }.toSet()
                for ((i, n) in adv.names.withIndex()) Harvest.nameKey(kind, n)?.let { k ->
                    val translatedLatin = LATIN_NT_RULE && i >= adv.main && k !in mainKeys && LibraryImport.latinOnly(k)
                    put(k, ref, adv.year, if (translatedLatin) minOf(s, 2) else s)
                }
            }
        }
        return Library(films, posters, names)
    }

    private fun pct(n: Int, of: Int) = if (of == 0) "0%" else "${"%.1f".format(java.util.Locale.US, 100.0 * n / of)}%"

    private fun scenario(out: StringBuilder, a: String, b: String, type: ContentType, ahead: Boolean, votes: Int, hints: Boolean, label: String) {
        val kind = type.name
        val lib = library(a, type, ahead, votes)
        val asked = titles.filter { it.pl == b && it.type == type && inPart(it) }
        val newest = asked.maxOfOrNull { it.added } ?: 0L
        var known = 0; var covered = 0; var recent = 0; var recentRight = 0
        val right = HashMap<String, Int>(); val wrong = HashMap<String, Int>()
        // To try: the provider's own rating, often a copy of TMDB's average, to tell films of one name apart
        // (within [first] of it, and every other film of that name at least [second] away), and to refuse a
        // name-alone match whose film's average is far from it.
        val grid = listOf(0.15 to 0.6, 0.3 to 0.8, 0.3 to 1.2, 0.5 to 1.5)
        val pickRight = IntArray(grid.size); val pickWrong = IntArray(grid.size)
        var vetoRight = 0; var vetoWrong = 0; var rated = 0
        // To try (plan change 2): a name-alone match refused when the title was added lately and its one
        // film is old: (added within [days] of the newest title, film older than [years] before that).
        val ageGrid = listOf(90 to 2, 90 to 5, 90 to 10, 365 to 2, 365 to 5, 365 to 10)
        val ageRight = IntArray(ageGrid.size); val ageWrong = IntArray(ageGrid.size)
        // To try: a name-alone match through a name that is not one of the film's first two names (its
        // title and original title come first in advance.jsonl; the rest are translated titles).
        val byIndex = HashMap<String, IntArray>()
        // To try: a name-alone match refused when the category names an origin and the film's language is not one of it.
        val byOrigin = HashMap<String, IntArray>()
        // To try: copies of one film in this playlist share a picture file; a copy WITH the provider's number
        // teaches the others (never the title itself). On the TV this comes from the details read so far.
        val byFile = HashMap<String, MutableList<Pair<String, String>>>()
        for (o in asked) { val f = o.file ?: continue; val r = truth["${o.pl}|$kind|${o.id}"]?.takeIf { it.second == "ID" }?.first ?: continue; byFile.getOrPut(f) { ArrayList(2) }.add(o.id to r) }
        // To try (running time): a name-alone match against the provider's running time; and several films of
        // one name told apart by it (the one within 5 minutes, every other 15 or more away).
        val minRight = IntArray(4); val minWrong = IntArray(4)   // within 5, 5-15, over 15, film's minutes unknown
        var probed = 0
        val minGrid = listOf(5.0 to 15.0, 3.0 to 15.0, 3.0 to 20.0, 2.0 to 25.0, 5.0 to 30.0)
        val gridR = IntArray(minGrid.size); val gridW = IntArray(minGrid.size)
        val pickWrongEx = ArrayList<String>()
        var copyFix = 0; var copyBreak = 0; var copySame = 0; var copyNew = 0; var copyNewWrong = 0
        val newestYear = if (newest > 0) java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC")).apply { timeInMillis = newest * 1000 }.get(java.util.Calendar.YEAR) else 0
        for (t in asked) {
            val (truthRef, how) = truth["${t.pl}|$kind|${t.id}"] ?: continue
            if (how != "ID") continue
            known++
            if (truthRef in lib.films) covered++
            val isRecent = newest > 0 && t.added > newest - 90L * 86_400
            if (isRecent) recent++
            val got = Harvest.decide(type, t.name, t.year, t.file, if (hints) Versions.categoryYears(t.cat) else null, { lib.posters[it] }, { lib.names[it].orEmpty() },
                Harvest.providerRating(t.ratingText))
            if (t.rating > 0) rated++
            if (got == null && t.rating > 0 && average.isNotEmpty()) {
                val refs = Harvest.nameKey(kind, Versions.cleaned(t.name, t.year).first)?.let { lib.names[it] }.orEmpty().map { it.ref }.distinct()
                if (refs.size > 1) for ((i, g) in grid.withIndex()) {
                    val near = refs.filter { r -> average[r]?.let { kotlin.math.abs(it - t.rating) <= g.first } == true }
                    val far = refs.all { r -> r in near || average[r]?.let { kotlin.math.abs(it - t.rating) >= g.second } == true }
                    if (near.size == 1 && far) { if (near[0] == truthRef) pickRight[i]++ else pickWrong[i]++ }
                }
            }
            if (got != null && got.second == "name" && t.rating > 0) average[got.first]?.let { a ->
                if (kotlin.math.abs(a - t.rating) > 1.5) { if (got.first == truthRef) vetoRight++ else vetoWrong++ }
            }
            if (got != null && got.second == "name" && newest > 0) {
                val fy = works[got.first]?.year ?: 0
                for ((i, g) in ageGrid.withIndex()) if (fy > 0 && t.added > newest - g.first * 86_400L && fy < newestYear - g.second) {
                    if (got.first == truthRef) ageRight[i]++ else ageWrong[i]++
                }
            }
            if (got != null && got.second == "name") {
                val key = Harvest.nameKey(kind, Versions.cleaned(t.name, t.year).first)
                val names = advance[got.first]?.names.orEmpty()
                val i = names.indexOfFirst { Harvest.nameKey(kind, it) == key }
                val bucket = when { i < 0 -> "not in its advance names (taught by a playlist)"; i < (advance[got.first]?.main ?: 2) -> "its title or original title"; else -> if (key.orEmpty().any { it in '؀'..'ۿ' }) "a translated title in Arabic letters" else "a translated title in Latin letters" }
                val c = byIndex.getOrPut(bucket) { IntArray(2) }
                if (got.first == truthRef) c[0]++ else c[1]++
            }
            if (got != null && got.second == "name" && t.cat != null) {
                val origin = CategoryMap.read(t.cat, type).origin
                val langs = origin?.let { ORIGIN_LANGS[it] }
                val fl = works[got.first]?.lang.orEmpty()
                if (langs != null && fl.isNotEmpty()) {
                    val fits = if (origin == "Foreign") fl != "en" else fl in langs
                    if (!fits) { val c = byOrigin.getOrPut(origin) { IntArray(2) }; if (got.first == truthRef) c[0]++ else c[1]++ }
                }
            }
            run {
                val taught = t.file?.let { f -> byFile[f]?.filter { it.first != t.id }?.map { it.second }?.distinct() }.orEmpty()
                if (taught.size == 1) {
                    val c = taught[0]
                    if (got == null) { copyNew++; if (c != truthRef) copyNewWrong++ }
                    else if (got.second != "poster") { if (c == got.first) copySame++ else if (c == truthRef) copyFix++ else if (got.first == truthRef) copyBreak++ }
                }
            }
            val secs = if (t.pl.startsWith("fp:eba7b")) secsOf[t.id] else null  // the probe read playlist A only
            if (secs != null && votes == 0 && ahead) {
                probed++
                val pm = secs / 60.0
                if (got != null && got.second == "name") {
                    val fm = advance[got.first]?.minutes ?: 0
                    val i = if (fm <= 0) 3 else { val d = kotlin.math.abs(pm - fm); if (d <= 5) 0 else if (d <= 15) 1 else 2 }
                    if (got.first == truthRef) minRight[i]++ else minWrong[i]++
                }
                if (got == null) {
                    val refs = Harvest.nameKey(kind, Versions.cleaned(t.name, t.year).first)?.let { lib.names[it] }.orEmpty().map { it.ref }.distinct()
                    if (refs.size > 1) {
                        for ((gi, g) in minGrid.withIndex()) {
                            val near = refs.filter { r -> (advance[r]?.minutes ?: 0).let { it > 0 && kotlin.math.abs(pm - it) <= g.first } }
                            val far = refs.all { r -> r in near || (advance[r]?.minutes ?: 0).let { it > 0 && kotlin.math.abs(pm - it) >= g.second } }
                            if (near.size == 1 && far) { if (near[0] == truthRef) gridR[gi]++ else { gridW[gi]++
                                if (gi == 1) { val g2 = works[near[0]]; val w2 = works[truthRef]
                                    pickWrongEx.add("${t.name} (${t.cat}) · provider ${"%.0f".format(pm)} min · ours ${g2?.name} (${g2?.year}, ${advance[near[0]]?.minutes} min) · provider's number ${w2?.name} (${w2?.year}, ${advance[truthRef]?.minutes ?: "?"} min) · films of that name: " +
                                        refs.joinToString(", ") { r -> "${works[r]?.year}/${advance[r]?.minutes}m" }) } } }
                        }
                    }
                }
            }
            if (got == null) continue
            if (got.first == truthRef) { right[got.second] = (right[got.second] ?: 0) + 1; if (isRecent) recentRight++ } else wrong[got.second] = (wrong[got.second] ?: 0) + 1
        }
        if (known == 0) return
        val r = right.values.sum(); val w = wrong.values.sum()
        val ways = listOf("poster", "name and year", "name and category", "name", "name and rating").joinToString(", ") { "$it ${right[it] ?: 0}/${wrong[it] ?: 0}" }
        if (ahead && votes == 0 && hints && average.isNotEmpty()) {
            out.append("   (of these titles $rated carry a provider rating) refusing a name-alone match whose film's average is over 1.5 away: would drop $vetoWrong wrong and $vetoRight right\n")
            if (probed > 0) {
                out.append("   running time (probed $probed titles), name-alone matches by the gap to the film's minutes: " +
                    "within 5: ${minRight[0]} right/${minWrong[0]} wrong · 5-15: ${minRight[1]}/${minWrong[1]} · over 15: ${minRight[2]}/${minWrong[2]} · film's minutes unknown: ${minRight[3]}/${minWrong[3]}\n")
                for (e in pickWrongEx) out.append("      wrong pick (3/15): $e\n")
                for ((gi, g) in minGrid.withIndex()) out.append("   several films of one name, the one within ${g.first.toInt()} minutes and the others ${g.second.toInt()} or more away: +${gridR[gi]} right, +${gridW[gi]} wrong\n")
            }
            out.append("   a copy with the same picture file and the provider's number decides: agrees $copySame · fixes $copyFix wrong · breaks $copyBreak right · new matches $copyNew (of which wrong $copyNewWrong)\n")
            if (byOrigin.isNotEmpty()) out.append("   name alone whose film's language is not the category's origin (would be refused): " +
                byOrigin.entries.sortedByDescending { it.value[0] + it.value[1] }.joinToString(" · ") { "${it.key} ${it.value[0]} right/${it.value[1]} wrong" } +
                " · all ${byOrigin.values.sumOf { it[0] }} right/${byOrigin.values.sumOf { it[1] }} wrong\n")
            for ((b2, c) in byIndex) out.append("   name alone through $b2: right ${c[0]}, wrong ${c[1]}\n")
            for ((i, g) in ageGrid.withIndex()) out.append("   name alone refused when added in the last ${g.first} days and the film is over ${g.second} years older: would drop ${ageWrong[i]} wrong and ${ageRight[i]} right\n")
            for ((i, g) in grid.withIndex()) out.append("   several films of one name, the one within ${g.first} of the provider's rating, the others ${g.second} away or more: +${pickRight[i]} right, +${pickWrong[i]} wrong\n")
        }
        out.append("${label.padEnd(52)} knows ${pct(covered, known).padStart(6)} · RIGHT ${pct(r, known).padStart(6)} · WRONG ${pct(w, r + w).padStart(5)} · added in the last 90 days: ${pct(recentRight, recent)} of $recent · right/wrong by $ways\n")
    }

    /** Why titles were not matched though the library has their film, and the wrong ones, with examples. */
    private fun detail(out: StringBuilder, a: String, b: String, type: ContentType, votes: Int) {
        val kind = type.name
        val lib = library(a, type, true, votes)
        var noName = 0; var shared = 0; var unsure = 0; var other = 0
        val noNameEx = ArrayList<String>(); val wrongEx = ArrayList<String>(); val sharedEx = ArrayList<String>()
        for (t in titles) {
            if (t.pl != b || t.type != type || !inPart(t)) continue
            val (truthRef, how) = truth["${t.pl}|$kind|${t.id}"] ?: continue
            if (how != "ID") continue
            val got = Harvest.decide(type, t.name, t.year, t.file, Versions.categoryYears(t.cat), { lib.posters[it] }, { lib.names[it].orEmpty() }, Harvest.providerRating(t.ratingText))
            val w = works[truthRef]
            if (got != null && got.second == "name" && type == ContentType.MOVIE) probeIds.add("$b	${t.id}")
            if (got != null) {
                if (got.first != truthRef && wrongEx.size < 14) wrongEx.add("${got.second}: ${t.name.take(40)} -> ${works[got.first]?.name?.take(28)} (${works[got.first]?.year}); right: ${w?.name?.take(28)} (${w?.year})")
                continue
            }
            if (truthRef !in lib.films) continue
            val (clean, _) = Versions.cleaned(t.name, t.year)
            val hits = Harvest.nameKey(kind, clean)?.let { lib.names[it] }.orEmpty()
            val refs = hits.map { it.ref }.distinct()
            when {
                truthRef !in refs -> { noName++; if (noName % 37 == 1 && noNameEx.size < 26) noNameEx.add("${t.name.take(44)}  =>  \"${clean.take(40)}\"  |  TMDB: ${w?.name?.take(30)} (${w?.year}, ${w?.lang})") }
                refs.size > 1 -> { if (type == ContentType.MOVIE) probeIds.add("$b	${t.id}"); shared++; if (shared % 41 == 1 && sharedEx.size < 8) sharedEx.add("${t.name.take(40)}: ${refs.size} films of that name") }
                hits.none { it.sure >= 3 } -> unsure++
                else -> other++
            }
        }
        out.append("   not matched though the library has the film (100 votes): the name is not among the film's names $noName · several films share the name $shared · one film has the name but it is not well known $unsure · other $other\n")
        if (noNameEx.isNotEmpty()) out.append("   examples, name not among the film's names (title => cleaned | TMDB):\n" + noNameEx.joinToString("\n") { "      $it" } + "\n")
        if (sharedEx.isNotEmpty()) out.append("   examples, a shared name: " + sharedEx.joinToString(" | ") + "\n")
        if (wrongEx.isNotEmpty()) out.append("   examples of wrong matches:\n" + wrongEx.joinToString("\n") { "      $it" } + "\n")
        // Every wrong match of the rule the app uses (every name sure), for a hand check of
        // "wrong by us" against "the provider's own wrong number" (main session's review, 25 Nov).
        val lib0 = library(a, type, true, 0)
        for (t in titles) {
            if (t.pl != b || t.type != type || !inPart(t)) continue
            val (truthRef, how) = truth["${t.pl}|$kind|${t.id}"] ?: continue
            if (how != "ID") continue
            val got = Harvest.decide(type, t.name, t.year, t.file, Versions.categoryYears(t.cat), { lib0.posters[it] }, { lib0.names[it].orEmpty() }, Harvest.providerRating(t.ratingText)) ?: continue
            if (got.first == truthRef) continue
            val g = works[got.first]; val w = works[truthRef]
            wrongs.add(listOf(b.take(8), kind, got.second, t.name, t.year.orEmpty(), t.cat.orEmpty(), t.ratingText.orEmpty(), got.first, g?.name.orEmpty(), (g?.year ?: 0).toString(), truthRef, w?.name.orEmpty(), (w?.year ?: 0).toString())
                .joinToString("\t") { it.replace('\t', ' ').replace('\n', ' ') })
        }
    }

    private val wrongs = ArrayList<String>()
    /** The provider's running time of a film (its id), from the duration probe (seconds). */
    private val secsOf = HashMap<String, Long>()
    /** Films whose running time would decide (name alone, or several films of one name): for the duration probe. */
    private val probeIds = LinkedHashSet<String>()

    private val ORIGIN_LANGS = mapOf(
        "Arabic" to setOf("ar"), "Egyptian" to setOf("ar"), "Gulf" to setOf("ar"), "Syrian/Lebanese" to setOf("ar"), "Iraqi" to setOf("ar"),
        "North African" to setOf("ar", "fr"), "Jordanian" to setOf("ar"), "Palestinian" to setOf("ar"), "Turkish" to setOf("tr"),
        "Indian" to setOf("hi", "ta", "te", "ml", "kn", "bn", "mr", "pa", "gu", "or", "ur"), "Pakistani" to setOf("ur", "pa"),
        "Korean" to setOf("ko"), "Japanese" to setOf("ja"), "Chinese" to setOf("zh", "cn"), "Thai" to setOf("th"),
        "Asian" to setOf("ko", "ja", "zh", "cn", "th", "id", "tl", "vi", "ms", "hi", "ta", "te", "ml"), "Persian" to setOf("fa"), "Kurdish" to setOf("ku"),
        "English" to setOf("en"), "French" to setOf("fr"), "German" to setOf("de"), "Italian" to setOf("it"),
        "Spanish/Latin" to setOf("es", "pt"), "Dutch" to setOf("nl"), "Russian" to setOf("ru"), "Foreign" to emptySet())

    /** The rule of 25 Nov (translated titles in Latin letters never decide alone); GLINT_BENCH_LATIN_NT=0 measures without it. */
    private val LATIN_NT_RULE = System.getenv("GLINT_BENCH_LATIN_NT") != "0"
}
