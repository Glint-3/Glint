package com.osama.xtreamtv

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Films and episodes kept on the device, to watch with no internet. Tablets and phones only
 * ([Device.isTouch]): a TV never shows a way in, so nothing here runs on one (owner, 14 Dec).
 *
 * The rules, as the owner set them (14 Dec):
 *  - one file at a time, in ONE piece: a download is one connection at the provider, never more;
 *  - on Wi-Fi only; a hotspot (a network that counts the data) waits until it is allowed for now;
 *  - it steps aside while something from the provider is playing on this device, and goes on after;
 *  - the size is said as it starts, and it is refused when the device has no room for it.
 *
 * The list lives in one small file of the app's own (the addresses in it carry the playlist's login,
 * as the saved playlists do: never logged, never shown). The films sit in the app's own folder and go
 * with the app when it is removed.
 */
object Downloads {
    enum class State { QUEUED, RUNNING, PAUSED, DONE, FAILED }

    class Item(
        val key: String, val url: String, val entry: WatchEntry, val file: String,
        @Volatile var total: Long, @Volatile var done: Long, @Volatile var state: State, @Volatile var note: String = "",
        /** An episode's own picture, kept beside the file like the poster. */
        val still: String? = null,
    )

    /** Room always left on the device after a download. */
    const val SPARE = 500L * 1024 * 1024

    private val items = ArrayList<Item>()
    private var loaded = false
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val listeners = ArrayList<() -> Unit>()

    /** Something from the provider is playing on this device: the download steps aside. */
    @Volatile var watching = false

    /** Android 13 and later show the download's notice only when allowed: asked once, at the first download. */
    fun askNotice(activity: android.app.Activity) {
        if (android.os.Build.VERSION.SDK_INT < 33 || !Device.isTouch(activity)) return
        if (activity.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED) return
        val prefs = activity.getSharedPreferences("downloads", Context.MODE_PRIVATE)
        if (prefs.getBoolean("asked_notice", false)) return
        prefs.edit().putBoolean("asked_notice", true).apply()
        runCatching { activity.requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 4102) }
    }

    /** A file is on its way right now: nothing else opens the provider meanwhile (one connection). */
    fun busy(): Boolean = synchronized(items) { items.any { it.state == State.RUNNING } }
    /** Something finished since the Downloads page was last open: the top bar's symbol carries a dot. */
    @Volatile var fresh = false
    /** A hotspot was allowed, until the app closes. */
    @Volatile var allowMetered = false

    // ---- What the pages ask ----

    fun all(context: Context): List<Item> = synchronized(items) { load(context); items.toList() }
    fun of(context: Context, key: String): Item? = synchronized(items) { load(context); items.firstOrNull { it.key == key } }

    /** The address to play instead of the provider's, when the whole file is here. */
    fun playable(context: Context, key: String): String? {
        if (!Device.isTouch(context)) return null
        val item = of(context, key)?.takeIf { it.state == State.DONE } ?: return null
        val f = File(item.file)
        return if (f.isFile && f.length() > 0) android.net.Uri.fromFile(f).toString() else null
    }

    fun listen(l: () -> Unit) { synchronized(listeners) { listeners.add(l) } }
    fun forget(l: () -> Unit) { synchronized(listeners) { listeners.remove(l) } }

    /** The size of the file at [url], or -1 when the provider does not say. One short request. */
    suspend fun size(url: String): Long = withContext(Dispatchers.IO) {
        // Asking is a connection of its own: not while a file is on its way (review, 15 Dec).
        if (busy()) return@withContext -1L
        try {
            val request = okhttp3.Request.Builder().url(url).header("User-Agent", USER_AGENT).header("Range", "bytes=0-0").build()
            PlaybackTuning.probeClient.newCall(request).execute().use { r ->
                sizeFrom(r.code, r.header("Content-Range"), r.header("Content-Length")?.toLongOrNull())
            }
        } catch (e: Exception) { -1L }
    }

    /** Adds a film or an episode to the queue. Says in words why not, when it cannot. */
    fun add(context: Context, entry: WatchEntry, url: String, total: Long, still: String? = null): String? {
        val app = context.applicationContext
        val folder = folder(app)
        refusal(total, folder.usableSpace)?.let { return it }
        synchronized(items) {
            load(app)
            if (items.any { it.key == entry.key }) return null
            items.add(Item(entry.key, url, entry, File(folder, fileName(entry.key, entry.ext)).path, total, 0L, State.QUEUED, still = still?.takeIf { it.startsWith("http") }))
            save(app)
        }
        changed()
        DownloadService.start(app)
        return null
    }

    fun remove(context: Context, key: String) {
        val app = context.applicationContext
        synchronized(items) {
            load(app)
            val item = items.firstOrNull { it.key == key } ?: return
            items.remove(item)
            item.state = State.PAUSED // the running loop sees it and lets go of the file
            save(app)
            File(item.file).delete()
            // Its poster goes too, unless another download shows the same one.
            if (items.none { it.entry.image == item.entry.image }) posterFile(app, item.entry.image)?.delete()
            if (items.none { it.still == item.still }) posterFile(app, item.still)?.delete()
        }
        changed()
    }

    fun pause(context: Context, key: String) = set(context, key, State.PAUSED, "")
    fun resume(context: Context, key: String) { set(context, key, State.QUEUED, ""); DownloadService.start(context.applicationContext) }

    /** The app is open: go on with what was left. */
    fun kick(context: Context) {
        if (!Device.isTouch(context)) return
        if (all(context).any { it.state == State.QUEUED || it.state == State.RUNNING }) DownloadService.start(context.applicationContext)
    }

    // ---- What the service asks ----

    internal fun next(context: Context): Item? = synchronized(items) { load(context); next(items) }

    internal fun set(context: Context, key: String, state: State, note: String) {
        synchronized(items) {
            load(context)
            val item = items.firstOrNull { it.key == key } ?: return
            if (state == State.DONE && item.state != State.DONE) fresh = true
            item.state = state; item.note = note
            save(context.applicationContext)
        }
        changed()
    }

    internal fun progress(context: Context, item: Item, done: Long, total: Long, write: Boolean) {
        item.done = done
        if (total > 0) item.total = total
        if (write) synchronized(items) { save(context.applicationContext) }
        changed()
    }

    internal fun stillWanted(item: Item): Boolean = synchronized(items) { items.contains(item) } && item.state == State.RUNNING

    /** Wi-Fi (or a cable), and not a network that counts the data unless that was allowed. */
    fun network(context: Context): Net {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return Net.NONE
        val caps = cm.getNetworkCapabilities(cm.activeNetwork ?: return Net.NONE) ?: return Net.NONE
        val wifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        return net(wifi, caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED), allowMetered)
    }

    enum class Net { OK, NONE, HOTSPOT }

    /** No way out to the internet at all (no Wi-Fi, no mobile data, or a Wi-Fi with nothing behind it). */
    fun offline(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork ?: return true) ?: return true
        return !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private var offeredOffline = false

    /**
     * The app opens with no internet and there is something ready to watch: it goes straight to Downloads,
     * as the big streaming apps do (owner, 14 Dec). Once each time the app is opened; Back leads to Home as usual.
     */
    fun openIfOffline(activity: android.app.Activity) {
        if (!Device.isTouch(activity) || offeredOffline) return
        offeredOffline = true
        if (!offline(activity) || all(activity).none { it.state == State.DONE }) return
        activity.startActivity(android.content.Intent(activity, DownloadsActivity::class.java).putExtra(DownloadsActivity.EXTRA_OFFLINE, true))
    }

    // ---- Pure rules (unit tested) ----

    internal fun net(wifi: Boolean, notMetered: Boolean, allowed: Boolean): Net = when {
        !wifi -> Net.NONE
        notMetered || allowed -> Net.OK
        else -> Net.HOTSPOT
    }

    /** The first file still to fetch, in the order they were asked for: one at a time. */
    internal fun next(list: List<Item>): Item? = list.firstOrNull { it.state == State.RUNNING } ?: list.firstOrNull { it.state == State.QUEUED }

    /** The whole size from a one-byte answer: "bytes 0-0/1234" when the provider counts, else what it sends. */
    internal fun sizeFrom(code: Int, contentRange: String?, contentLength: Long?): Long = when {
        code == 206 -> contentRange?.substringAfterLast('/')?.toLongOrNull() ?: -1L
        code in 200..299 -> contentLength ?: -1L
        else -> -1L
    }

    /** Why a file of [total] bytes cannot be taken with [free] bytes of room, or null when it can. */
    internal fun refusal(total: Long, free: Long): String? = when {
        total > 0 && total + SPARE > free -> "Not enough room: it needs ${sizeText(total)}, this device has ${sizeText((free - SPARE).coerceAtLeast(0))} to spare"
        total <= 0 && free < SPARE * 2 -> "Not enough room on this device"
        else -> null
    }

    internal fun percent(done: Long, total: Long): Int = if (total > 0) (done * 100 / total).toInt().coerceIn(0, 100) else 0

    fun sizeText(bytes: Long): String = when {
        bytes <= 0 -> ""
        bytes >= 1024L * 1024 * 1024 -> String.format(java.util.Locale.US, "%.1f GB", bytes / (1024.0 * 1024 * 1024))
        else -> "${(bytes / (1024 * 1024)).coerceAtLeast(1)} MB"
    }

    /** One line about a download, for its row. */
    fun status(item: Item): String = when (item.state) {
        State.DONE -> listOf("Downloaded", sizeText(item.total.takeIf { it > 0 } ?: item.done)).filter { it.isNotEmpty() }.joinToString("  ·  ")
        State.RUNNING -> item.note.ifEmpty { "Downloading ${percent(item.done, item.total)}%" + sizeText(item.total).let { if (it.isEmpty()) "" else "  ·  $it" } }
        State.QUEUED -> item.note.ifEmpty { "Waiting its turn" }
        State.PAUSED -> "Paused at ${percent(item.done, item.total)}%"
        State.FAILED -> item.note.ifEmpty { "Could not download" }
    }

    /** Where a title's poster is kept beside its download (one file per picture, shared by a series' episodes). */
    fun posterFile(context: Context, image: String?): File? {
        if (image.isNullOrBlank()) return null
        val dir = context.getExternalFilesDir("downloads") ?: File(context.filesDir, "downloads")
        return File(dir, posterName(image))
    }

    internal fun posterName(image: String): String = "art_" + Integer.toHexString(image.hashCode()) + "_" + image.length + ".img"

    internal fun fileName(key: String, ext: String?): String {
        val safe = key.replace(Regex("[^A-Za-z0-9_-]"), "_").take(80)
        val e = ext?.replace(Regex("[^A-Za-z0-9]"), "")?.take(5).orEmpty().ifEmpty { "mp4" }
        return "$safe.$e"
    }

    // ---- The list's file ----

    private fun folder(context: Context): File =
        (context.getExternalFilesDir("downloads") ?: File(context.filesDir, "downloads")).apply { mkdirs() }

    private fun listFile(context: Context) = File(context.filesDir, "downloads.json")

    private fun load(context: Context) {
        if (loaded) return
        loaded = true
        try {
            val f = listFile(context.applicationContext)
            if (!f.isFile) return
            val a = JSONArray(f.readText())
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                val entry = watchEntryFromJson(o.getJSONObject("entry")) ?: continue
                // What was running when the app closed goes on from where it stopped.
                val state = runCatching { State.valueOf(o.optString("state")) }.getOrDefault(State.QUEUED).let { if (it == State.RUNNING) State.QUEUED else it }
                val file = o.optString("file")
                val done = if (state == State.DONE) o.optLong("done") else File(file).length()
                items.add(Item(entry.key, o.optString("url"), entry, file, o.optLong("total"), done, state, still = o.optString("still").takeIf { it.isNotEmpty() }))
            }
        } catch (e: Exception) {
            Diag.log("downloads", "the list could not be read (${e.javaClass.simpleName})")
        }
    }

    private fun save(context: Context) {
        try {
            val a = JSONArray()
            for (i in items) a.put(JSONObject().put("url", i.url).put("entry", i.entry.toJson()).put("file", i.file)
                .put("total", i.total).put("done", i.done).put("state", i.state.name).put("still", i.still ?: ""))
            val f = listFile(context)
            val tmp = File(f.path + ".tmp")
            tmp.writeText(a.toString())
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        } catch (e: Exception) {
            Diag.log("downloads", "the list could not be saved (${e.javaClass.simpleName})")
        }
    }

    private val tell = Runnable { val copy = synchronized(listeners) { listeners.toList() }; copy.forEach { it() } }
    private fun changed() { main.removeCallbacks(tell); main.postDelayed(tell, 150) }
}
