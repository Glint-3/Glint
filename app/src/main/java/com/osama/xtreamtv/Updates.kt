package com.osama.xtreamtv

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.lifecycle.LifecycleCoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * In-app updates from this app's GitHub releases (tag "build-N", N = versionCode).
 * Download the APK, then hand it to the system installer; the user confirms there.
 */
object Updates {

    private const val REPO = "https://api.github.com/repos/Glint-3/Glint/releases"

    /** Every TV follows the latest release. Test builds are for the pretend TVs only and are never published (30 Nov). */
    private val LATEST = "$REPO/latest"

    /** [version]: the name people see ("1.3.0"), read from the release title "Version 1.3.0 (build 31)". */
    data class Release(val build: Int, val apkUrl: String, val version: String?, val bytes: Long = 0L, val notes: List<String> = emptyList())

    /**
     * w7: What's new in the offer itself: the release page's first few bullet lines ("- ..." or "* "), plain words
     * (no links, bold or code marks), at most [max].
     */
    internal fun notesOf(body: String, max: Int = 3): List<String> = body.lineSequence()
        .map { it.trim() }
        .filter { it.startsWith("- ") || it.startsWith("* ") }
        .map { it.drop(2).replace(Regex("""\[([^\]]+)]\([^)]*\)"""), "$1").replace(Regex("""[*_`]"""), "").trim() }
        .filter { it.isNotEmpty() && !it.contains("http", ignoreCase = true) }
        .take(max).toList()

    /** What people are shown: the version name, never the build number. */
    private val currentVersion: String get() = Glint.version

    /**
     * Looked for by itself whenever Home comes up (owner, 21 Dec: "when I open the app to see that there is an update",
     * not searching). It was once per start: a TV keeps Glint for days, and one that woke before its Wi-Fi had looked
     * in vain. Now again after [LOOK_AGAIN_MS], and soon after a look that got no answer.
     */
    private var looking = false
    private var answeredAt = 0L
    private var failedAt = 0L

    /** Plain; unit tested. Times of the clock that never jumps; 0 = never. */
    internal fun lookDue(now: Long, answered: Long, failed: Long): Boolean =
        (answered == 0L || now - answered >= LOOK_AGAIN_MS) && (failed == 0L || now - failed >= LOOK_FAILED_MS)
    private const val LOOK_AGAIN_MS = 3 * 3_600_000L
    private const val LOOK_FAILED_MS = 60_000L

    /** "Later" means later: the same version is offered again after half a day, a newer one at once. Plain; unit tested. */
    internal fun offerDue(wallNow: Long, build: Int, offeredBuild: Int, offeredAt: Long): Boolean =
        build != offeredBuild || wallNow - offeredAt >= OFFER_AGAIN_MS || wallNow < offeredAt
    private const val OFFER_AGAIN_MS = 12 * 3_600_000L

    val currentBuild: Int get() = BuildConfig.VERSION_CODE

    /**
     * x1 (owner 9 Dec): a second place to find the update when GitHub does not answer. The family library's
     * Cloudflare site keeps a copy of the latest release, in the same shape as GitHub's answer.
     */
    private const val MIRROR = "https://glint-library.pages.dev/app/latest.json"

    /** GitHub first; when it fails or has nothing, the copy on the library's site. */
    suspend fun latest(): Release? = withContext(Dispatchers.IO) {
        val fromGitHub = try { ask(LATEST, github = true) } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
        fromGitHub ?: try { ask(MIRROR, github = false)?.also { Diag.log("update", "GitHub didn't answer: used the second source") } }
            catch (e: CancellationException) { throw e } catch (e: Exception) { null }
    }

    private fun ask(url: String, github: Boolean): Release? {
        // The second source sits on the library's site: asked with the library's trust, which TVs before
        // Android 14 need for that site (review 10 Dec: asked plainly, it could only fail on them).
        if (!github) {
            val request = okhttp3.Request.Builder().url(url).header("User-Agent", USER_AGENT).build()
            return LibraryTrust.secure(Http.withTimeouts(15_000, 20_000)).newCall(request).execute().use { r ->
                if (!r.isSuccessful) null else parse(JSONObject(Http.text(r)))
            }
        }
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 15_000
            conn.readTimeout = 20_000
            if (github) conn.setRequestProperty("Accept", "application/vnd.github+json")
            conn.setRequestProperty("User-Agent", USER_AGENT)
            if (conn.responseCode !in 200..299) return null
            return parse(JSONObject(conn.inputStream.bufferedReader().use { it.readText() }))
        } finally {
            conn.disconnect()
        }
    }

    /** A release answer (GitHub's, or the second source's copy in the same shape). */
    internal fun parse(json: JSONObject): Release? {
        // Normal releases: tag "build-N". Glint test: one tag, the number is in the title "(build N)".
        val build = json.optString("tag_name").removePrefix("build-").toIntOrNull()
            ?: Regex("""\(build (\d+)\)""").find(json.optString("name"))?.groupValues?.get(1)?.toIntOrNull()
            ?: return null
        val assets = json.optJSONArray("assets") ?: return null
        for (i in 0 until assets.length()) {
            val a = assets.optJSONObject(i) ?: continue
            val url = a.optString("browser_download_url")
            if (a.optString("name").endsWith(".apk") && url.startsWith("https://")) {
                val version = Regex("""Version\s+([0-9][0-9A-Za-z.\-]*(?: test \d+)?)""").find(json.optString("name"))?.groupValues?.get(1)
                return Release(build, url, version, a.optLong("size", 0L), notesOf(json.optString("body")))
            }
        }
        return null
    }

    /** Background check from Home: only speaks up when there is something newer. */
    fun checkQuietly(activity: Activity, scope: LifecycleCoroutineScope) {
        // Test builds (build 1) would always be offered the published release; only "Check for updates" asks.
        // A test build never offers an update by itself: it would be offered the published release over the work being tested.
        if ((BuildConfig.DEBUG || BuildConfig.GLINT_TEST) && testLatest == null || looking) return
        if (!lookDue(android.os.SystemClock.elapsedRealtime(), answeredAt, failedAt)) return
        looking = true
        scope.launch {
            try {
                var release = testLatest ?: latest()
                // No answer: the TV may still be joining its Wi-Fi.
                var tries = 0
                while (release == null && tries++ < 4) { kotlinx.coroutines.delay(20_000); release = latest() }
                if (release == null) { failedAt = android.os.SystemClock.elapsedRealtime(); return@launch }
                if (release.build <= currentBuild) { answeredAt = android.os.SystemClock.elapsedRealtime(); return@launch }
                // Only over Home itself: another page was opened meanwhile, it waits for the next time Home comes up.
                if (activity.isFinishing || !activity.hasWindowFocus()) return@launch
                answeredAt = android.os.SystemClock.elapsedRealtime()
                val sp = activity.getSharedPreferences("app_updates", android.content.Context.MODE_PRIVATE)
                if (!offerDue(System.currentTimeMillis(), release.build, sp.getInt("offered_build", 0), sp.getLong("offered_at", 0L))) return@launch
                sp.edit().putInt("offered_build", release.build).putLong("offered_at", System.currentTimeMillis()).apply()
                Diag.log("update", "build ${release.build} offered on Home")
                offer(activity, scope, release)
            } finally { looking = false }
        }
    }

    /** "Check for updates" button: always answers. */
    fun checkNow(activity: Activity, scope: LifecycleCoroutineScope) {
        showToast(activity, "Checking for updates…", Toast.LENGTH_SHORT)
        scope.launch {
            val release = try { latest() } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
            when {
                release == null -> {
                    Diag.log("update", "check failed")
                    showToast(activity, "Couldn't check for updates. Try again in a moment.", Toast.LENGTH_LONG)
                }
                release.build > currentBuild -> {
                    Diag.log("update", "build ${release.build} available (this is build $currentBuild)")
                    offer(activity, scope, release)
                }
                else -> showToast(activity, "You have the latest version ($currentVersion)", Toast.LENGTH_LONG)
            }
        }
    }

    /** The offer's title and words (approved 4 Dec, storage v2 picture 1). */
    private fun offerTitle(release: Release): String = when (val v = release.version) {
        null, currentVersion -> "An update is ready"
        else -> "Glint $v is ready"
    }

    private fun offerText(release: Release): String =
        (if (release.version != null && release.version != currentVersion) "You have version $currentVersion. " else "") +
            "Your playlists, My list, favourites and progress are kept."

    private fun updatesDir(activity: Activity) = if (Build.VERSION.SDK_INT >= 24) File(activity.cacheDir, "updates")
        else activity.getExternalFilesDir(null) ?: File(activity.cacheDir, "updates")   // (no shared storage on this TV: no crash)

    /**
     * Is [apk] this app, and not older than the one installed? Asked of every file before the installer sees it
     * (review 10 Dec: only a file from USB was checked; a download, or a file found under the build's name, was not).
     * Android itself still refuses a file signed with another key.
     */
    private fun isThisApp(activity: Activity, apk: File): Boolean = runCatching {
        @Suppress("DEPRECATION")
        val info = activity.packageManager.getPackageArchiveInfo(apk.path, 0) ?: return@runCatching false
        @Suppress("DEPRECATION")
        val build = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode.toInt() else info.versionCode
        info.packageName == activity.packageName && build >= currentBuild
    }.getOrDefault(false)
    private fun apkFile(activity: Activity, build: Int) = File(updatesDir(activity), "xtream-tv-player-$build.apk")

    /** Test builds only: a made-up newer release, found by the look Home makes by itself (nothing is asked of GitHub). */
    @Volatile var testLatest: Release? = null

    /** Test builds only: a made-up room need (MB) so the "not enough room" window can be checked on a TV with room. */
    private var testNeedMb = 0L
    @Volatile var testOffer: Triple<String, Long, Long>? = null

    /**
     * Test builds only (emulator checks of the storage windows, 4 Dec): offers a made-up release from [url]
     * (the computer's test server), as if GitHub had a newer one.
     */
    fun offerForTests(activity: Activity, scope: LifecycleCoroutineScope, url: String, bytes: Long, needMb: Long) {
        if (!BuildConfig.GLINT_TEST) return
        testNeedMb = needMb
        offer(activity, scope, Release(currentBuild + 1, url, "3.0.9", bytes, listOf("Live TV names are cleaner", "Hold OK pins a category", "Faster start")))
    }

    /** Bytes the update needs free (an unknown size counts as 60 MB). */
    private fun need(activity: Activity, release: Release): Long {
        if (BuildConfig.GLINT_TEST && testNeedMb > 0) return testNeedMb * MB
        val size = release.bytes.takeIf { it > 0 } ?: (60L * 1024 * 1024)
        // Android refuses an install that would leave less than its own reserve free: counted too (TV 4 Dec).
        return StorageUse.neededFor(size, apkFile(activity, release.build).length() > 0) + StorageUse.reserveBytes(activity)
    }

    private fun offer(activity: Activity, scope: LifecycleCoroutineScope, release: Release) {
        // Glint's window (step 6); it opens on Later (plan y16), so a stray OK never starts a download.
        val room = StorageUse.freeBytes(activity) >= need(activity, release)
        UpdateWindows.offer(activity, offerTitle(release), offerText(release), release.bytes, room, release.notes) { download(activity, scope, release) }
    }

    private fun openStorage(activity: Activity) {
        for (action in listOf(Settings.ACTION_INTERNAL_STORAGE_SETTINGS, Settings.ACTION_SETTINGS)) {
            try { activity.startActivity(Intent(action)); return } catch (e: android.content.ActivityNotFoundException) { } catch (e: SecurityException) { }
        }
    }

    /** "Updating Glint" (storage v2 picture 2): make room, download, then the TV's installer. */
    private fun download(activity: Activity, scope: LifecycleCoroutineScope, release: Release) {
        var job: kotlinx.coroutines.Job? = null
        val window = UpdateWindows.Progress(activity) {
            job?.cancel()
            Diag.log("update", "download of build ${release.build} cancelled")
        }
        job = scope.launch {
            try {
                val need = need(activity, release)
                val target = apkFile(activity, release.build)
                val cleared = withContext(Dispatchers.IO) { StorageUse.makeRoom(activity, need, target) }
                val free = StorageUse.freeBytes(activity)
                if (free < need) {
                    StorageUse.noteCheck(activity, "short: ${free / MB} MB free, needs ${need / MB} MB, cleared ${cleared / MB} MB")
                    window.closeQuietly()
                    UpdateWindows.short(activity, cleared, { StorageUse.freeBytes(activity) }, need, { openStorage(activity) },
                        onRoom = { download(activity, scope, release) }, onTryAgain = { download(activity, scope, release) })
                    return@launch
                }
                StorageUse.noteCheck(activity, "room: ${free / MB} MB free, needs ${need / MB} MB, cleared ${cleared / MB} MB")
                window.roomDone(cleared, free)
                val started = System.currentTimeMillis()
                val file = fetch(activity, release.apkUrl, release.build) { done, total ->
                    val secs = (System.currentTimeMillis() - started) / 1000.0
                    val left = if (total > 0 && done > 0 && secs > 2) ((total - done) / (done / secs)).toInt() else null
                    window.downloading(done, total, left)
                }
                window.close()
                Diag.log("update", "build ${release.build} downloaded, installing")
                install(activity, file)
            } catch (e: CancellationException) {
                window.closeQuietly()
                updatesDir(activity).listFiles()?.filter { it.name.endsWith(".part") }?.forEach { it.delete() }
                throw e
            } catch (e: Exception) {
                window.closeQuietly()
                Diag.log("update", "download of build ${release.build} failed: ${e.message ?: "network error"}")
                showToast(activity, "The update couldn't be downloaded. Check the internet, then try again.", Toast.LENGTH_LONG)
            }
        }
    }

    private const val MB = 1024L * 1024

    /**
     * Downloads the APK of [build], kept under its build number: pressing Install again for the same
     * build reuses it (a TV whose installer didn't open the first time downloaded it all twice).
     */
    private suspend fun fetch(activity: Activity, url: String, build: Int, onProgress: (Long, Long) -> Unit): File {
        val dir = updatesDir(activity)
        dir.mkdirs()
        val target = File(dir, "xtream-tv-player-$build.apk")
        // Older builds' files (and the old single name) are no longer needed.
        dir.listFiles()?.filter { it.name.endsWith(".apk") && it.name != target.name }?.forEach { it.delete() }
        if (target.length() > 0 && !withContext(Dispatchers.IO) { isThisApp(activity, target) }) {
            Diag.log("update", "the saved file for build $build is not a good Glint file: downloaded again")
            target.delete()
        }
        if (target.length() > 0) {
            Diag.log("update", "build $build already downloaded, opening the installer again")
            withContext(Dispatchers.Main) { onProgress(target.length(), target.length()) }
            return target
        }
        val partial = File(dir, target.name + ".part")
        withContext(Dispatchers.Main) { onProgress(0, -1) }
        withContext(Dispatchers.IO) {
            val conn = URL(url).openConnection() as HttpURLConnection
            try {
                conn.instanceFollowRedirects = true
                conn.connectTimeout = 20_000
                conn.readTimeout = 30_000
                conn.setRequestProperty("User-Agent", USER_AGENT)
                if (conn.responseCode !in 200..299) throw IOException("HTTP ${conn.responseCode}")
                val total = conn.contentLength.toLong()
                var done = 0L
                var lastShown = 0L
                conn.inputStream.use { input ->
                    partial.outputStream().use { out ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            out.write(buffer, 0, n)
                            done += n
                            ensureActive()
                            val now = android.os.SystemClock.elapsedRealtime()
                            if (now - lastShown >= 250) {
                                lastShown = now
                                withContext(Dispatchers.Main) { onProgress(done, total) }
                            }
                        }
                    }
                }
            } finally {
                conn.disconnect()
            }
            // Only a complete download takes the build's name (a cut one is never reused).
            if (!partial.renameTo(target)) throw IOException("couldn't save the update")
            if (!isThisApp(activity, target)) { target.delete(); throw IOException("the downloaded file is not this app") }
        }
        return target
    }

    private fun install(activity: Activity, apk: File) {
        // Android 8+: the user must allow this app to install updates (asked once).
        if (Build.VERSION.SDK_INT >= 26 && !activity.packageManager.canRequestPackageInstalls()) {
            showToast(activity, "Allow \"Install unknown apps\" for Glint, then press Back and choose Install again", Toast.LENGTH_LONG)
            try {
                activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}")))
            } catch (e: Exception) {
                activity.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS))
            }
            // Offered again as soon as Home is back.
            answeredAt = 0L
            activity.getSharedPreferences("app_updates", android.content.Context.MODE_PRIVATE).edit().remove("offered_build").apply()
            return
        }
        val uri = if (Build.VERSION.SDK_INT >= 24) {
            FileProvider.getUriForFile(activity, "${activity.packageName}.files", apk)
        } else {
            Uri.fromFile(apk)
        }
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            activity.startActivity(intent)
            Diag.log("update", "installer opened (${apk.length() / 1024 / 1024} MB)")
            Diag.expectExit()
            installerOpenedAt = System.currentTimeMillis()
        } catch (e: Exception) {
            Diag.log("update", "installer didn't open: ${e.javaClass.simpleName}")
            showToast(activity, "The TV's installer didn't open. Press Install again.", Toast.LENGTH_LONG)
        }
    }

    /**
     * x1 (owner 9 Dec): an update from a file, such as one on a USB stick (Settings, Updates). The file is copied in,
     * checked to be Glint and not older than this one, then handed to the TV's installer like a downloaded update
     * (Android itself refuses a file not signed like this Glint).
     */
    fun installFromFile(activity: Activity, scope: LifecycleCoroutineScope, copyIn: (File) -> Unit) {
        scope.launch {
            val apk = File(updatesDir(activity), "from-file.apk")
            val problem = withContext(Dispatchers.IO) {
                try {
                    apk.parentFile?.mkdirs()
                    copyIn(apk)
                    @Suppress("DEPRECATION")
                    val info = activity.packageManager.getPackageArchiveInfo(apk.path, 0)
                    @Suppress("DEPRECATION")
                    val build = info?.let { if (Build.VERSION.SDK_INT >= 28) it.longVersionCode.toInt() else it.versionCode }
                    when {
                        info == null -> "This file isn't an app file. Choose the Glint file that ends in .apk."
                        info.packageName != activity.packageName -> "This file isn't Glint. Choose the Glint update file."
                        build != null && build < currentBuild -> "This file is an older Glint (${info.versionName ?: "older version"}). You have $currentVersion."
                        else -> null
                    }
                } catch (e: CancellationException) { throw e } catch (e: Exception) {
                    "The file couldn't be read. Try again, or copy it to the USB stick again."
                }
            }
            if (activity.isFinishing) return@launch
            if (problem != null) { apk.delete(); showToast(activity, problem, Toast.LENGTH_LONG); return@launch }
            Diag.log("update", "update from a file (${apk.length() / 1024 / 1024} MB)")
            install(activity, apk)
        }
    }

    /** When the installer was last opened (diagnostics: back in the app still on the old build). */
    @Volatile private var installerOpenedAt = 0L

    /** Called when the app comes back to the front: an installer that closed without installing. */
    fun noteReturn() {
        val at = installerOpenedAt
        if (at == 0L) return
        installerOpenedAt = 0L
        Diag.log("update", "back in the app ${(System.currentTimeMillis() - at) / 1000} s after opening the installer, still build $currentBuild (not installed)")
    }
}
