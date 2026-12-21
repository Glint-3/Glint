package com.osama.xtreamtv

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicLong

/**
 * Getting the shared library's files (plan y17 stage two, keeper/FORMAT.md, slice A).
 *
 * - The manifest first: the format the app knows, the files of the first download with their size and
 *   SHA-256, the version of the name rule the keys were made with.
 * - Each file is written to "name.part" and checked while it streams (size and SHA-256); only a whole,
 *   right file is renamed into place. A wrong one is deleted and never used; the old library stays.
 * - A stopped download resumes where it stopped (HTTP Range), after a dropped hotspot or a restart.
 * - At most [PARALLEL] files at once (the TV's Wi-Fi is the limit, not the server).
 * - Never starts without room: the first download plus [ROOM_KEPT] must be free.
 * - Pauses while [paused] says so (a video playing) and retries a dropped
 *   connection with growing waits.
 * Logs counts and sizes only: never the code, the folder, the server or a file's address.
 */
object LibraryFetch {
    const val FORMAT = 1
    const val PARALLEL = 3
    const val ROOM_KEPT = 100L * 1_048_576
    private const val TRIES = 6

    class Manifest(
        val format: Int,
        val version: Int,
        val nameRule: Int,
        val match: List<String>,
        val show: List<String>,
        val scores: String?,
        val names: String?,
        val seasonsPopular: String?,
        /** Published path -> (bytes, SHA-256 in hex), for the files of the first download. */
        val sizes: Map<String, Pair<Long, String>>,
        val counts: Map<String, Long>,
        val scoresPublished: Boolean,
        /** When the keeper made this library (ms), 0 when unknown. */
        val madeMs: Long = 0L,
        /** The title details' check list (keeper/groups_index.py): every page and season group's size and SHA-256. Not in the first download. */
        val groupsIndex: String? = null,
    ) {
        /** Every file of the first download, in the order to fetch: match first (matching starts on it). */
        val firstDownload: List<String> get() = (match + show + listOfNotNull(scores, names, seasonsPopular)).filter { it in sizes }
        val firstBytes: Long get() = firstDownload.sumOf { sizes[it]?.first ?: 0L }
    }

    class Problem(val kind: Kind, message: String) : IOException(message) {
        enum class Kind { NOT_FOUND, NO_ROOM, NO_INTERNET, BROKEN, UNKNOWN_FORMAT }
    }

    /** Reads a manifest (plain; unit tested). Unknown keys are ignored; a format this app does not know is refused. */
    fun parseManifest(text: String): Manifest {
        val o = JSONObject(text)
        val format = o.optInt("format", -1)
        if (format != FORMAT) throw Problem(Problem.Kind.UNKNOWN_FORMAT, "library format $format")
        fun list(name: String): List<String> = o.optJSONArray(name)?.let { a -> (0 until a.length()).mapNotNull { a.optString(it).takeIf { s -> s.isNotEmpty() && s != "null" } } } ?: emptyList()
        fun str(name: String): String? = if (o.isNull(name)) null else o.optString(name).takeIf { it.isNotEmpty() && it != "null" }
        val sizes = HashMap<String, Pair<Long, String>>()
        o.optJSONObject("sizes")?.let { s ->
            for (k in s.keys()) {
                val a = s.optJSONArray(k) ?: continue
                val n = a.optLong(0, -1); val h = a.optString(1)
                if (n >= 0 && h.length == 64) sizes[k] = n to h.lowercase()
            }
        }
        val counts = HashMap<String, Long>()
        o.optJSONObject("counts")?.let { c -> for (k in c.keys()) counts[k] = c.optLong(k) }
        val rule = o.opt("name_rule")
        // Every file the TV will read must be listed with its size and check, under a plain path
        // (independent review, 25 Nov): else the import could read a file never fetched or checked.
        val listed = list("match") + list("show") + listOfNotNull(str("scores"), str("names"), str("seasons_popular"), str("groups_index"))
        if (listed.any { it !in sizes || !safePath(it) }) throw Problem(Problem.Kind.BROKEN, "manifest lists an unchecked file")
        val made = str("made")?.let { runCatching { java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.parse(it)?.time }.getOrNull() } ?: 0L
        return Manifest(
            format, o.optInt("version"), (rule as? Number)?.toInt() ?: rule?.toString()?.toIntOrNull() ?: -1,
            list("match"), list("show"), str("scores"), str("names"), str("seasons_popular"), sizes, counts,
            o.optBoolean("scores_published", false), made, str("groups_index"),
        )
    }

    /** A published path is plain: letters, digits, '.', '-', '_' and '/' only, never "..". */
    fun safePath(p: String): Boolean = p.isNotEmpty() && !p.contains("..") && !p.startsWith("/") && p.all { it.isLetterOrDigit() || it in "./-_" }

    /** Where a resumed download starts: what the ".part" already holds, unless it is longer than the file. */
    fun resumeFrom(partBytes: Long, total: Long): Long = if (partBytes in 1 until total) partBytes else 0L

    fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().buffered(64 * 1024).use { i -> val buf = ByteArray(64 * 1024); while (true) { val n = i.read(buf); if (n < 0) break; md.update(buf, 0, n) } }
        return hex(md.digest())
    }

    // The library's address trusts Let's Encrypt's newest roots on every Android (LibraryTrust).
    private val http by lazy { LibraryTrust.secure(Http.withTimeouts(15_000, 30_000)) }

    private fun url(server: String, folder: String, path: String) = "$server$folder/$path"

    /** The manifest of the library a code leads to. */
    /**
     * The library's manifest, checked: signed by the keeper ([PUBLIC_KEYS]) and not older than the one taken in
     * from this folder ([takenVersion], [takenFolder]). A failed check is a problem for this update only: the
     * library already on the TV is never touched by it (nothing is written before every check has passed).
     */
    fun manifest(server: String, code: String, takenVersion: Int = 0, takenFolder: String? = null): Manifest {
        if (server.isEmpty()) throw Problem(Problem.Kind.NO_INTERNET, "no library server")
        val folder = LibraryCode.folderOf(code)
        fun get(name: String, missing: Problem.Kind): ByteArray = try {
            http.newCall(Request.Builder().url(url(server, folder, name)).header("Cache-Control", "no-cache").build()).execute().use { r ->
                if (r.code == 404) throw Problem(missing, "$name not there")
                if (!r.isSuccessful) throw Problem(Problem.Kind.NO_INTERNET, "answer ${r.code}")
                capped(r.body)
            }
        } catch (e: Problem) { throw e } catch (e: IOException) {
            // Test builds: the kind of failure (never the address), to tell a refused certificate from no internet.
            if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintLibrary", "manifest fetch failed: ${e.javaClass.simpleName}" + (e.cause?.let { " / ${it.javaClass.simpleName}" } ?: ""))
            throw Problem(Problem.Kind.NO_INTERNET, "the library could not be reached")
        }
        val bytes = get("manifest.json", Problem.Kind.NOT_FOUND)
        // Signed by the keeper (keeper/sign.py): the manifest names every file's size and SHA-256, so this
        // one check covers the whole library. Anything else is refused, never taken in (owner, 26 Nov).
        val sig = get("manifest.sig", Problem.Kind.BROKEN)
        if (!signedByKeeper(bytes, sig)) throw Problem(Problem.Kind.BROKEN, "manifest not signed by the keeper")
        val m = parseManifest(String(bytes, Charsets.UTF_8))
        if (olderThanTaken(m.version, folder, takenVersion, takenFolder)) throw Problem(Problem.Kind.BROKEN, "an older library than the one taken in")
        return m
    }

    /**
     * The keeper's public keys (keeper/sign.py --public): ECDSA P-256, X.509 DER in base64. A LIST (main
     * session's review, 26 Nov): a new key ships in an app update first, the keeper switches to it after,
     * so a lost or changed key is never a dead end.
     */
    val PUBLIC_KEYS = listOf(
        "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEDjzxmsSzJx8JAHjczrW+mt6Vj4AzLQU2YT2vlPiEZcj9fuiP4teW6sP0sNyxK0fPGSPe6t+bwRS+hcI+jtOrKw==",
    )

    /**
     * The keeper's DAILY keys (keeper/daily: the daily index is signed on Cloudflare with its own key). Accepted
     * for the daily index ONLY, never for the manifest; the manifest keys are never accepted for the daily index
     * (main session's review, 26 Nov: a key kept on Cloudflare must not be able to sign a whole library).
     */
    val DAILY_KEYS = listOf(
        "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAE+URHm86dR/mqhkJiheN7uVWoGDqY4ccDXWfJgmUYSLiG7lGT9LUuBYRff7u9BqgBbLRHMpXE7Yx7M9ZJI4p8Rg==",
    )

    /** One day of daily updates: its parts (path under the family folder, size, SHA-256, titles). */
    class DailyPart(val path: String, val size: Long, val sha256: String, val titles: Int)
    /** [prev]: the keeper's previous packed day (a TV holding it misses nothing before [day]); null when not sent. */
    class DailyDay(val day: String, val parts: List<DailyPart>, val prev: String? = null)
    /** The signed daily index (keeper/daily writeIndex): the base library it builds on and the kept days, oldest first. */
    class DailyIndex(val format: Int, val baseVersion: Int, val baseDay: String?, val days: List<DailyDay>)

    private val DAY = Regex("^\\d{4}-\\d{2}-\\d{2}$")

    /** Plain; unit tested. Paths must stay under updates/ (safePath); unknown or broken entries are dropped. */
    fun parseDailyIndex(text: String): DailyIndex {
        val o = JSONObject(text)
        val days = ArrayList<DailyDay>()
        val arr = o.optJSONArray("days")
        if (arr != null) for (i in 0 until arr.length()) {
            val d = arr.optJSONObject(i) ?: continue
            val day = d.optString("day")
            if (!DAY.matches(day)) continue
            val parts = ArrayList<DailyPart>()
            val pa = d.optJSONArray("parts")
            if (pa != null) for (k in 0 until pa.length()) {
                val p = pa.optJSONObject(k) ?: continue
                val path = p.optString("path")
                val sha = p.optString("sha256")
                val size = p.optLong("size", -1)
                if (!path.startsWith("updates/") || !safePath(path) || sha.length != 64 || size <= 0) continue
                parts.add(DailyPart(path, size, sha, p.optInt("titles")))
            }
            days.add(DailyDay(day, parts, d.optString("prev").takeIf { DAY.matches(it) }))
        }
        days.sortBy { it.day }
        val baseDay = o.optString("base_day").takeIf { DAY.matches(it) }
        return DailyIndex(o.optInt("format"), o.optInt("base_version"), baseDay, days)
    }

    /**
     * The days a TV takes (plain; unit tested): every day after the last one it took ([lastTaken]); a TV new to
     * daily updates starts after the day its library was built ([DailyIndex.baseDay]), not with all kept days
     * (main session's review, 27 Nov: 30 days would weigh about as much as the whole library).
     */
    fun daysToTake(index: DailyIndex, lastTaken: String?): List<DailyDay> {
        val after = lastTaken ?: index.baseDay
        return index.days.filter { after == null || it.day > after }
    }

    /**
     * The catch-up (keeper/daily/src/delta.js, step C): the latest state of every title changed since the library was
     * built, as of [asOf], in bucket files. Taken once by a TV that is new or further behind than the kept days.
     */
    class DeltaIndex(val format: Int, val baseVersion: Int, val asOf: String, val buckets: List<DailyPart>)

    /** Plain; unit tested. Paths must stay under updates/delta/ (safePath); broken entries are dropped. */
    fun parseDeltaIndex(text: String): DeltaIndex {
        val o = JSONObject(text)
        val out = ArrayList<DailyPart>()
        val arr = o.optJSONArray("buckets")
        if (arr != null) for (i in 0 until arr.length()) {
            val p = arr.optJSONObject(i) ?: continue
            val path = p.optString("path")
            val sha = p.optString("sha256")
            val size = p.optLong("size", -1)
            if (!path.startsWith("updates/delta/") || !safePath(path) || sha.length != 64 || size <= 0) continue
            out.add(DailyPart(path, size, sha, p.optInt("titles")))
        }
        return DeltaIndex(o.optInt("format"), o.optInt("base_version"), o.optString("as_of").takeIf { DAY.matches(it) } ?: "", out)
    }

    /**
     * Does a TV whose last taken day is [after] (its daily_day, else the library's build day) need the catch-up?
     * Yes when the oldest kept day is more than one day after it: the days between are no longer kept (a TV off for
     * over 30 days, or a new TV once the library is older than 30 days). Plain; unit tested.
     */
    fun needsCatchUp(index: DailyIndex, after: String?): Boolean {
        val oldest = index.days.firstOrNull()?.day ?: return false
        if (after == null) return true
        val o = LibraryImport.dayMs(oldest) ?: return false
        val a = LibraryImport.dayMs(after) ?: return true
        return o - a > 86_400_000L   // no java.time on Android 6
    }

    /**
     * True when a TV that holds everything up to [after] can take [first] without missing anything: the keeper's
     * previous packed day ([DailyDay.prev]) is [after] or earlier (a quiet day between is no gap); without prev, the
     * dates must follow on. Plain; unit tested.
     */
    fun followsOn(after: String?, first: DailyDay): Boolean {
        if (after == null) return true
        first.prev?.let { return it <= after }
        return followsOn(after, first.day)
    }

    /** True when [first] is the day after [after] or earlier (no day missing between). Plain; unit tested. */
    fun followsOn(after: String?, first: String): Boolean {
        val a = LibraryImport.dayMs(after ?: return true) ?: return true
        val f = LibraryImport.dayMs(first) ?: return false
        return f - a <= 86_400_000L
    }

    /** The daily updates build on a newer library than the TV's ([version]): the TV takes that library first. */
    class NewerLibrary(val version: Int) : Exception("a newer family library")

    /** The signed catch-up index, checked like the daily index (DAILY keys only, format 1, this TV's library). */
    fun deltaIndex(server: String, code: String, takenVersion: Int): DeltaIndex {
        val folder = LibraryCode.folderOf(code)
        fun get(name: String): ByteArray = try {
            http.newCall(Request.Builder().url(url(server, folder, "updates/$name")).header("Cache-Control", "no-cache").build()).execute().use { r ->
                if (r.code == 404) throw Problem(Problem.Kind.NOT_FOUND, "no catch-up")
                if (!r.isSuccessful) throw Problem(Problem.Kind.NO_INTERNET, "answer ${r.code}")
                capped(r.body)
            }
        } catch (e: Problem) { throw e } catch (e: IOException) { throw Problem(Problem.Kind.NO_INTERNET, "the catch-up could not be reached") }
        val bytes = get("delta.json")
        val sig = get("delta.json.sig")
        if (!signedByKeeper(bytes, sig, DAILY_KEYS)) throw Problem(Problem.Kind.BROKEN, "catch-up not signed by the keeper")
        val idx = parseDeltaIndex(String(bytes, Charsets.UTF_8))
        if (rawCount(bytes, "buckets", null) != idx.buckets.size) throw Problem(Problem.Kind.BROKEN, "catch-up this TV cannot read whole")
        if (idx.format != 1 || idx.asOf.isEmpty()) throw Problem(Problem.Kind.BROKEN, "unknown catch-up index")
        if (takenVersion <= 0 || idx.baseVersion != takenVersion) throw Problem(Problem.Kind.BROKEN, "catch-up of another library")
        return idx
    }

    /**
     * The family TV guide list (keeper/daily/src/guides.js): its text, signed with a DAILY key, checked. Null when
     * there is none yet (404); a [Problem] when it cannot be reached or the seal is wrong.
     */
    fun guidesFile(server: String, code: String): String? {
        val folder = LibraryCode.folderOf(code)
        fun get(name: String): ByteArray? = try {
            http.newCall(Request.Builder().url(url(server, folder, "updates/$name")).header("Cache-Control", "no-cache").build()).execute().use { r ->
                if (r.code == 404) null else if (!r.isSuccessful) throw Problem(Problem.Kind.NO_INTERNET, "answer ${r.code}") else capped(r.body)
            }
        } catch (e: Problem) { throw e } catch (e: IOException) { throw Problem(Problem.Kind.NO_INTERNET, "the guide list could not be reached") }
        val bytes = get("guides.json") ?: return null
        val sig = get("guides.json.sig") ?: return null
        if (!signedByKeeper(bytes, sig, DAILY_KEYS)) throw Problem(Problem.Kind.BROKEN, "guide list not signed by the keeper")
        return String(bytes, Charsets.UTF_8)
    }

    /** The entries of a signed index as sent ([outer] array, or each element's [inner] array summed). Plain. */
    internal fun rawCount(bytes: ByteArray, outer: String, inner: String?): Int = runCatching {
        val a = JSONObject(String(bytes, Charsets.UTF_8)).optJSONArray(outer) ?: return 0
        if (inner == null) a.length() else (0 until a.length()).sumOf { a.optJSONObject(it)?.optJSONArray(inner)?.length() ?: 0 }
    }.getOrDefault(-1)

    /** A small answer read whole, at most [max] bytes (review 28 Nov: a server answer never fills the TV's memory). */
    internal fun capped(body: okhttp3.ResponseBody?, max: Int = 4 * 1024 * 1024): ByteArray {
        if (body == null) return ByteArray(0)
        if (body.contentLength() > max) throw Problem(Problem.Kind.BROKEN, "answer too big")
        val out = java.io.ByteArrayOutputStream()
        body.byteStream().use { i ->
            val b = ByteArray(16 * 1024)
            while (true) { val n = i.read(b); if (n < 0) break; out.write(b, 0, n); if (out.size() > max) throw Problem(Problem.Kind.BROKEN, "answer too big") }
        }
        return out.toByteArray()
    }

    /** A guide address offered ("guide-offer") or a channel fix shared ("guide-fix") (LibraryGuides). The answer's status, 0 when unreachable. */
    fun postGuideOffer(server: String, code: String, json: String, what: String = "guide-offer"): Int = try {
        require(what == "guide-offer" || what == "guide-fix")
        val body = json.toRequestBody("application/json".toMediaType())
        http.newCall(Request.Builder().url(url(server, LibraryCode.folderOf(code), "updates/$what")).post(body).build()).execute().use { it.code }
    } catch (e: IOException) { 0 }

    /**
     * The family's signed daily index, checked: signed with a DAILY key, format 1, on the library this TV holds
     * ([takenVersion]); anything else is a [Problem] (nothing is taken in).
     */
    fun dailyIndex(server: String, code: String, takenVersion: Int): DailyIndex {
        if (server.isEmpty()) throw Problem(Problem.Kind.NO_INTERNET, "no library server")
        val folder = LibraryCode.folderOf(code)
        fun get(name: String): ByteArray = try {
            http.newCall(Request.Builder().url(url(server, folder, "updates/$name")).header("Cache-Control", "no-cache").build()).execute().use { r ->
                if (r.code == 404) throw Problem(Problem.Kind.NOT_FOUND, "no daily updates")
                if (!r.isSuccessful) throw Problem(Problem.Kind.NO_INTERNET, "answer ${r.code}")
                capped(r.body)
            }
        } catch (e: Problem) { throw e } catch (e: IOException) { throw Problem(Problem.Kind.NO_INTERNET, "the daily updates could not be reached") }
        val bytes = get("index.json")
        val sig = get("index.json.sig")
        if (!signedByKeeper(bytes, sig, DAILY_KEYS)) throw Problem(Problem.Kind.BROKEN, "daily index not signed by the keeper")
        val idx = parseDailyIndex(String(bytes, Charsets.UTF_8))
        // Review 28 Nov: a part this TV cannot read (or a day without parts) must not let a day count as taken.
        if (rawCount(bytes, "days", "parts") != idx.days.sumOf { it.parts.size } || idx.days.any { it.parts.isEmpty() }) throw Problem(Problem.Kind.BROKEN, "daily index this TV cannot read whole")
        if (idx.format != 1) throw Problem(Problem.Kind.BROKEN, "unknown daily index")
        // R10 (review 28 Nov): a newer library on the address (a rebuild on the laptop): the TV takes it by itself.
        if (takenVersion > 0 && idx.baseVersion > takenVersion) throw NewerLibrary(idx.baseVersion)
        if (takenVersion <= 0 || idx.baseVersion != takenVersion) throw Problem(Problem.Kind.BROKEN, "daily updates of another library")
        return idx
    }

    /**
     * The TV's match counts for the family dashboard (LibraryUpdate.reportBody: counts only). Returns the answer's
     * status (200 ok, 429 already today, 400 refused, 410 this TV was removed on the dashboard), 0 when the library
     * could not be reached. Nothing is retried.
     */
    fun postReport(server: String, code: String, json: String, answer: ((String) -> Unit)? = null): Int = try {
        val body = json.toRequestBody("application/json".toMediaType())
        http.newCall(Request.Builder().url(url(server, LibraryCode.folderOf(code), "updates/report")).post(body).build()).execute().use { heard(it, answer) }
    } catch (e: IOException) { 0 }

    /**
     * Film details by number (keeper updates/cards): [ids] ("m603,s1399", at most the manifest's cards max) in the body.
     * (status, the gzip reply): 200 with the reply (empty when none known), 429 over the day's requests for all TVs,
     * 400 refused; 0 when the library could not be reached. Never throws. Small answers (~25 KB for 50 films): no resume.
     */
    fun cards(server: String, code: String, ids: List<String>): Pair<Int, ByteArray?> = try {
        val body = ids.joinToString(",").toRequestBody("text/plain".toMediaType())
        http.newCall(Request.Builder().url(url(server, LibraryCode.folderOf(code), "updates/cards")).post(body).build()).execute().use { r ->
            r.code to (if (r.isSuccessful) capped(r.body, 2 * 1024 * 1024) else null)
        }
    } catch (e: IOException) { 0 to null }

    /**
     * A problem report (FamilyReports, format v1). The answer's status (200 kept, 400 not this format, 413 too big,
     * 429 the day's 5 are used, 410 removed on the dashboard, 403 family full), 0 when the library could not be reached.
     */
    fun postProblem(server: String, code: String, json: String, answer: ((String) -> Unit)? = null): Int = try {
        val body = json.toRequestBody("application/json".toMediaType())
        http.newCall(Request.Builder().url(url(server, LibraryCode.folderOf(code), "updates/problem")).post(body).build()).execute().use { heard(it, answer) }
    } catch (e: IOException) { 0 }

    /** The answer's status; its text (the dashboard's switches, small) is handed on with 200 and 429 only. */
    private fun heard(r: okhttp3.Response, answer: ((String) -> Unit)?): Int {
        if (answer != null && (r.code == 200 || r.code == 429)) runCatching { String(capped(r.body, 16 * 1024), Charsets.UTF_8) }.getOrNull()?.let { text -> runCatching { answer(text) } }
        return r.code
    }

    /** The full report, packed ([FullReport]): 200 kept, 409 not asked for, 413 too big, 410 removed on the dashboard, 0 not reached. */
    fun postFullReport(server: String, code: String, gzip: ByteArray, tv: String, ask: String, app: String): Int = try {
        val body = gzip.toRequestBody("application/gzip".toMediaType())
        http.newCall(Request.Builder().url(url(server, LibraryCode.folderOf(code), "updates/problem?full=1")).post(body)
            .header("X-Glint-Tv", tv).header("X-Glint-Ask", ask).header("X-Glint-App", app).build()).execute().use { it.code }
    } catch (e: IOException) { 0 }

    /**
     * A title's fresh page or season from the keeper (details overlay): (status, gzip body, its signature).
     * 200 with a body signed by a DAILY key, 404 when the keeper has none (the uploaded group file answers then).
     * Small answers (~3 KB): no resume. Never throws: 0 when the library could not be reached.
     */
    fun details(server: String, code: String, path: String): Triple<Int, ByteArray?, ByteArray?> = try {
        http.newCall(Request.Builder().url(url(server, LibraryCode.folderOf(code), path)).header("Cache-Control", "no-cache").build()).execute().use { r ->
            val sig = r.header("x-sig")?.let { okio.ByteString.Companion.run { it.decodeBase64() }?.toByteArray() }
            Triple(r.code, if (r.isSuccessful) capped(r.body, 2 * 1024 * 1024) else null, sig)
        }
    } catch (e: IOException) { Triple(0, null, null) }

    /** One daily part into [out], resumed, size + SHA-256 checked (the first download's own downloader). */
    fun dailyPart(server: String, code: String, p: DailyPart, out: File, paused: () -> Boolean, cancelled: () -> Boolean) {
        if (out.isFile && out.length() == p.size && sha256(out) == p.sha256) return
        one(server, code, p.path, p.size, p.sha256, out, paused, cancelled) { }
    }

    /** [data] signed with the private key of one of [keys] (SHA256withECDSA, DER signature). Plain; unit tested. (okio's base64: java.util.Base64 needs Android 8.) */
    fun signedByKeeper(data: ByteArray, signature: ByteArray, keys: List<String> = PUBLIC_KEYS): Boolean = keys.any { publicKey ->
        runCatching {
            val key = java.security.KeyFactory.getInstance("EC").generatePublic(java.security.spec.X509EncodedKeySpec(okio.ByteString.Companion.run { publicKey.decodeBase64() }!!.toByteArray()))
            java.security.Signature.getInstance("SHA256withECDSA").run { initVerify(key); update(data); verify(signature) }
        }.getOrDefault(false)
    }

    /**
     * No going back (main session's review): a signed manifest older than the library this TV already took in
     * from the same folder is refused, so an old signed copy cannot be served again. Another family's library
     * (another folder) has its own versions. Plain; unit tested.
     */
    fun olderThanTaken(version: Int, folder: String, takenVersion: Int, takenFolder: String?): Boolean =
        takenFolder == folder && takenVersion > 0 && version < takenVersion

    /**
     * Files already checked: "path size mtime sha" lines in [dir]/verified.txt. A file whose size and
     * time are unchanged is not hashed again at the next start (56 MB of hashing is seconds on the TV).
     */
    private fun verified(dir: File): MutableMap<String, String> {
        val f = File(dir, "verified.txt")
        val out = HashMap<String, String>()
        if (f.isFile) f.readLines().forEach { ln -> val p = ln.split(' '); if (p.size == 4) out[p[0]] = "${p[1]} ${p[2]} ${p[3]}" }
        return out
    }

    @Synchronized private fun markVerified(dir: File, path: String, f: File, sha: String) {
        val m = verified(dir)
        m[path] = "${f.length()} ${f.lastModified()} $sha"
        File(dir, "verified.txt").writeText(m.entries.joinToString("\n") { "${it.key} ${it.value}" })
    }

    /** True when [f] is whole and right: checked before with the same size and time, else hashed now. */
    fun isWhole(dir: File, path: String, f: File, size: Long, sha: String): Boolean {
        if (!f.isFile || f.length() != size) return false
        if (verified(dir)[path] == "$size ${f.lastModified()} $sha") return true
        val ok = sha256(f) == sha
        if (ok) markVerified(dir, path, f, sha)
        return ok
    }

    /** The folder on this TV that holds the downloaded files. */
    fun dir(filesDir: File) = File(filesDir, "library-files")

    /** Removes ".part" leftovers of files no longer wanted, and files of an older manifest. */
    fun tidy(dir: File, keep: Set<String>) {
        dir.walkBottomUp().filter { it.isFile }.forEach { f ->
            val rel = f.relativeTo(dir).invariantSeparatorsPath
            val base = rel.removeSuffix(".part")
            if (base !in keep && rel != "manifest.json" && rel != "verified.txt") f.delete()
        }
    }

    /** What the first download needs free (besides [ROOM_KEPT]): its files plus about as much again for the database. */
    fun roomNeeded(m: Manifest): Long = m.firstBytes * 2

    /** Bytes free where the files go, compared with what the first download needs plus the room kept. */
    fun roomOk(dir: File, needed: Long): Boolean {
        dir.mkdirs()
        val have = dir.usableSpace
        val already = dir.walkBottomUp().filter { it.isFile }.sumOf { it.length() }
        return have + already >= needed + ROOM_KEPT
    }

    /**
     * Downloads the manifest's first download into [dir]. [progress] gets (bytes done, bytes in all) often,
     * [fileDone] each whole, checked file (not used yet: matching starts after the whole download), [paused] is asked between pieces.
     * Throws [Problem] (NO_ROOM, NO_INTERNET after the tries, BROKEN when a file stays wrong).
     */
    fun download(
        server: String, code: String, m: Manifest, dir: File,
        paused: () -> Boolean = { false }, cancelled: () -> Boolean = { false },
        progress: (Long, Long) -> Unit = { _, _ -> }, fileDone: (String, File) -> Unit = { _, _ -> },
    ) {
        val files = m.firstDownload
        require(files.all { safePath(it) }) { "bad path in manifest" }
        // TV check 28 Nov (a TV 93% full): room for the download AND for the library it adds to the database.
        if (!roomOk(dir, roomNeeded(m))) throw Problem(Problem.Kind.NO_ROOM, "needs ${roomNeeded(m) / 1_048_576} MB")
        downloadFiles(server, code, files, m.sizes, dir, paused, cancelled, progress, fileDone)
    }

    /**
     * [files] (each listed in [sizes]) into [dir], [PARALLEL] at a time, each checked; anything else in [dir] goes first.
     * Shared by the first download and the complete name list (format 2).
     */
    fun downloadFiles(
        server: String, code: String, files: List<String>, sizes: Map<String, Pair<Long, String>>, dir: File,
        paused: () -> Boolean = { false }, cancelled: () -> Boolean = { false },
        progress: (Long, Long) -> Unit = { _, _ -> }, fileDone: (String, File) -> Unit = { _, _ -> },
    ) {
        require(files.all { safePath(it) && it in sizes }) { "bad path in manifest" }
        tidy(dir, files.toSet())
        val total = files.sumOf { sizes.getValue(it).first }
        val done = AtomicLong(files.sumOf { p -> File(dir, p).let { if (it.isFile && it.length() == sizes[p]?.first) it.length() else File(dir, "$p.part").length().coerceAtMost(sizes[p]?.first ?: 0) } })
        progress(done.get(), total)
        val pool = Executors.newFixedThreadPool(PARALLEL) { r -> Thread(r, "library-fetch").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }
        try {
            val jobs: List<Future<*>> = files.map { p ->
                pool.submit {
                    val (size, sha) = sizes.getValue(p)
                    val out = File(dir, p)
                    if (isWhole(dir, p, out, size, sha)) { fileDone(p, out); return@submit }
                    one(server, code, p, size, sha, out, paused, cancelled) { n -> progress(done.addAndGet(n), total) }
                    markVerified(dir, p, out, sha)
                    fileDone(p, out)
                }
            }
            for (j in jobs) try { j.get() } catch (e: java.util.concurrent.ExecutionException) { throw (e.cause ?: e) }
        } finally {
            pool.shutdownNow()
        }
    }

    /**
     * The complete name list's manifest (format 2, beside manifest.json), checked like the library's: signed by the
     * keeper's MANIFEST keys, format 2's exact shape. A library without one answers [Problem.Kind.NOT_FOUND].
     */
    fun manifest2(server: String, code: String): Format2Store.Manifest {
        if (server.isEmpty()) throw Problem(Problem.Kind.NO_INTERNET, "no library server")
        val folder = LibraryCode.folderOf(code)
        fun get(name: String, missing: Problem.Kind): ByteArray = try {
            http.newCall(Request.Builder().url(url(server, folder, name)).header("Cache-Control", "no-cache").build()).execute().use { r ->
                if (r.code == 404) throw Problem(missing, "$name not there")
                if (!r.isSuccessful) throw Problem(Problem.Kind.NO_INTERNET, "answer ${r.code}")
                capped(r.body)
            }
        } catch (e: Problem) { throw e } catch (e: IOException) { throw Problem(Problem.Kind.NO_INTERNET, "the library could not be reached") }
        val bytes = get("manifest2.json", Problem.Kind.NOT_FOUND)
        val sig = get("manifest2.sig", Problem.Kind.BROKEN)
        if (!signedByKeeper(bytes, sig)) throw Problem(Problem.Kind.BROKEN, "list not signed by the keeper")
        return try { Format2Store.parseManifest(String(bytes, Charsets.UTF_8)) } catch (e: Format2Store.Problem) { throw Problem(Problem.Kind.UNKNOWN_FORMAT, "list: ${e.message}") }
    }

    /** One file: resume, stream with the check, rename when whole and right; retries with growing waits. */
    private fun one(server: String, code: String, path: String, size: Long, sha: String, out: File,
                    paused: () -> Boolean, cancelled: () -> Boolean, added: (Long) -> Unit) {
        out.parentFile?.mkdirs()
        val part = File(out.path + ".part")
        var wrongFile = false
        for (attempt in 0 until TRIES) {
            if (cancelled()) throw Problem(Problem.Kind.NO_INTERNET, "cancelled")
            while (paused() && !cancelled()) Thread.sleep(500)
            try {
                val from = resumeFrom(part.length(), size)
                if (from == 0L && part.exists()) { added(-part.length().coerceAtMost(size)); part.delete() }
                val md = MessageDigest.getInstance("SHA-256")
                if (from > 0) part.inputStream().buffered(64 * 1024).use { i -> val b = ByteArray(64 * 1024); while (true) { val n = i.read(b); if (n < 0) break; md.update(b, 0, n) } }
                val req = Request.Builder().url(url(server, LibraryCode.folderOf(code), path)).apply { if (from > 0) header("Range", "bytes=$from-") }.build()
                http.newCall(req).execute().use { r ->
                    if (r.code == 404) throw Problem(Problem.Kind.BROKEN, "a library file is missing")
                    if (!r.isSuccessful) throw IOException("answer ${r.code}")
                    val append = from > 0 && r.code == 206
                    if (from > 0 && !append) { added(-from); md.reset() }
                    val body = r.body ?: throw IOException("empty answer")
                    var got = if (append) from else 0L
                    FileOutputStream(part, append).buffered(64 * 1024).use { o ->
                        body.byteStream().use { i ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                if (cancelled()) throw Problem(Problem.Kind.NO_INTERNET, "cancelled")
                                while (paused() && !cancelled()) Thread.sleep(500)
                                val n = i.read(buf)
                                if (n < 0) break
                                got += n
                                if (got > size) throw IOException("longer than the signed size")   // review 28 Nov: never fill the TV
                                o.write(buf, 0, n); md.update(buf, 0, n); added(n.toLong())
                            }
                        }
                    }
                }
                if (part.length() != size || hex(md.digest()) != sha) {
                    added(-part.length())
                    part.delete()
                    wrongFile = true
                    throw IOException("wrong file")
                }
                if (out.exists()) out.delete()
                if (!part.renameTo(out)) throw IOException("could not keep a library file")
                return
            } catch (e: Problem) {
                throw e
            } catch (e: IOException) {
                // (Never the exception's own words: OkHttp's can name the server. Test builds log its kind.)
                if (BuildConfig.GLINT_TEST) android.util.Log.w("GlintLibrary", "fetch try ${attempt + 1} failed: ${e.javaClass.simpleName}, part ${part.length()} of $size")
                Thread.sleep(minOf(30_000L, 1_000L shl attempt))
            }
        }
        throw if (wrongFile) Problem(Problem.Kind.BROKEN, "a library file arrived wrong") else Problem(Problem.Kind.NO_INTERNET, "the library could not be reached")
    }
}
