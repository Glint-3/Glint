package com.osama.xtreamtv

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.io.File
import java.io.RandomAccessFile

/**
 * Fetches the queue of [Downloads], one file at a time, in one piece each (one connection at the
 * provider). Started only from a tablet or a phone. It goes on from where a file stopped (the provider
 * is asked for the rest), waits for Wi-Fi, and steps aside while something is being watched.
 */
class DownloadService : Service() {
    @Volatile private var running = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            // A screen opening while a file is on its way keeps the line it shows (review, 15 Dec).
            val notice = notice(shownText, shownPercent)
            if (Build.VERSION.SDK_INT >= 29) startForeground(NOTICE_ID, notice, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            else startForeground(NOTICE_ID, notice)
        } catch (e: Exception) {
            // Not allowed just now (the app is not on screen): the queue goes on when it is opened.
            Diag.log("downloads", "the device refused the background notice (${e.javaClass.simpleName})")
            stopSelf()
            return START_NOT_STICKY
        }
        if (!running) {
            running = true
            Thread({
                try { loop() } finally {
                    val stopped = !running
                    running = false
                    // Something was added just as the queue ran empty: take it up (review, 15 Dec).
                    if (!stopped && Downloads.next(this) != null) start(applicationContext) else stopSelf()
                }
            }, "glint-downloads").start()
        }
        return START_NOT_STICKY
    }

    /** Android 15 lets this kind of work run six hours a day: stop cleanly, the queue goes on when the app opens. */
    override fun onTimeout(startId: Int, fgsType: Int) { running = false; stopSelf() }

    override fun onDestroy() { running = false; super.onDestroy() }

    private fun loop() {
        var failures = 0
        while (running) {
            val item = Downloads.next(this) ?: return
            // Why it waits, said on its line.
            val wait = when {
                Downloads.watching -> "Paused while you watch"
                else -> when (Downloads.network(this)) {
                    Downloads.Net.NONE -> "Waiting for Wi-Fi"
                    Downloads.Net.HOTSPOT -> "This Wi-Fi counts your data. Tap to download anyway"
                    Downloads.Net.OK -> null
                }
            }
            if (wait != null) {
                if (item.note != wait || item.state != Downloads.State.QUEUED) Downloads.set(this, item.key, Downloads.State.QUEUED, wait)
                show(wait, Downloads.percent(item.done, item.total))
                Thread.sleep(2000)
                continue
            }
            Downloads.set(this, item.key, Downloads.State.RUNNING, "")
            val before = File(item.file).let { if (it.isFile) it.length() else 0L }
            when (val end = fetch(item)) {
                End.DONE -> { failures = 0; Downloads.set(this, item.key, Downloads.State.DONE, "") }
                End.STOPPED -> failures = 0 // paused, removed, watching or Wi-Fi gone: the loop looks again
                is End.Refused -> { failures = 0; Downloads.set(this, item.key, Downloads.State.FAILED, end.why) }
                End.BROKE -> {
                    // A try that brought more of the file is not a failure in a row (review, 15 Dec).
                    val after = File(item.file).let { if (it.isFile) it.length() else 0L }
                    if (after - before > 1024 * 1024) failures = 0
                    failures++
                    if (failures >= 6) { failures = 0; Downloads.set(this, item.key, Downloads.State.FAILED, "Could not download. Tap to try again") }
                    else { if (Downloads.stillWanted(item)) Downloads.set(this, item.key, Downloads.State.QUEUED, "Trying again"); Thread.sleep(5000) }
                }
            }
        }
    }

    private sealed class End {
        object DONE : End(); object STOPPED : End(); object BROKE : End()
        class Refused(val why: String) : End()
    }

    /** The title's poster, fetched once and kept beside the file. Never a reason to stop the download. */
    private fun fetchPoster(item: Downloads.Item) { fetchPicture(item.entry.image); fetchPicture(item.still) }

    private fun fetchPicture(address: String?) {
        val image = address?.takeIf { it.startsWith("http") } ?: return
        val to = Downloads.posterFile(this, image) ?: return
        if (to.isFile && to.length() > 0) return
        runCatching {
            to.parentFile?.mkdirs()
            client.newCall(okhttp3.Request.Builder().url(image).header("User-Agent", USER_AGENT).build()).execute().use { r ->
                val body = r.body
                if (r.isSuccessful && body != null) {
                    val part = File(to.path + ".part")
                    part.outputStream().use { out -> body.byteStream().copyTo(out) }
                    if (part.length() in 1..8_000_000) part.renameTo(to) else part.delete()
                }
            }
        }
    }

    private fun fetch(item: Downloads.Item): End {
        val file = File(item.file)
        file.parentFile?.mkdirs()
        fetchPoster(item)
        var have = if (file.isFile) file.length() else 0L
        if (item.total > 0 && have == item.total) return End.DONE
        if (item.total > 0 && have > item.total) { file.delete(); have = 0 }
        val request = okhttp3.Request.Builder().url(item.url).header("User-Agent", USER_AGENT)
            .apply { if (have > 0) header("Range", "bytes=$have-") }.build()
        return try {
            client.newCall(request).execute().use { r ->
                when {
                    r.code == 416 && have > 0 -> return End.DONE
                    r.code == 401 || r.code == 403 || r.code == 458 || r.code == 429 ->
                        return End.Refused("The provider refused it (is the playlist in use on another screen?). Tap to try again")
                    r.code == 404 -> return End.Refused("The provider no longer has this file")
                    !r.isSuccessful -> return End.BROKE
                }
                val body = r.body ?: return End.BROKE
                // A page of words instead of a video (an error said politely): never saved as the film.
                val kind = body.contentType()?.let { it.type + "/" + it.subtype } ?: ""
                if (kind.startsWith("text/") || kind == "application/json") return End.BROKE
                // The provider started from the beginning although the rest was asked for: start the file again,
                // but only when what it sends is the whole file. What is saved is never thrown away for less.
                if (r.code != 206 && have > 0) {
                    if (item.total > 0 && body.contentLength() != item.total) return End.BROKE
                    have = 0
                }
                val total = if (body.contentLength() > 0) have + body.contentLength() else item.total
                Downloads.refusal(total - have, file.parentFile?.usableSpace ?: Long.MAX_VALUE)?.let { return End.Refused(it) }
                RandomAccessFile(file, "rw").use { out ->
                    out.setLength(have)
                    out.seek(have)
                    val input = body.byteStream()
                    val buffer = ByteArray(128 * 1024)
                    var shownAt = 0L
                    var savedAt = android.os.SystemClock.uptimeMillis()
                    while (true) {
                        if (!running || !Downloads.stillWanted(item) || Downloads.watching) return End.STOPPED
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        have += n
                        val now = android.os.SystemClock.uptimeMillis()
                        if (now - shownAt > 1000) {
                            shownAt = now
                            if (Downloads.network(this) != Downloads.Net.OK) return End.STOPPED
                            val write = now - savedAt > 10_000
                            if (write) savedAt = now
                            Downloads.progress(this, item, have, total, write)
                            show(item.entry.title, Downloads.percent(have, total))
                        }
                    }
                }
                Downloads.progress(this, item, have, if (total > 0) total else have, true)
                if (total > 0 && have < total) End.BROKE else End.DONE
            }
        } catch (e: Exception) {
            // Never the address: it carries the playlist's login.
            Diag.log("downloads", "a download stopped (${e.javaClass.simpleName})")
            Downloads.progress(this, item, if (file.isFile) file.length() else 0L, item.total, true)
            End.BROKE
        }
    }

    private val client by lazy {
        PlaybackTuning.probeClient.newBuilder()
            .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
            .build()
    }

    @Volatile private var shownText = "Getting ready"
    @Volatile private var shownPercent = 0

    private fun show(text: String, percent: Int) {
        shownText = text; shownPercent = percent
        try { getSystemService(NotificationManager::class.java)?.notify(NOTICE_ID, notice(text, percent)) } catch (e: Exception) { }
    }

    private fun notice(text: String, percent: Int): Notification {
        if (Build.VERSION.SDK_INT >= 26) {
            val manager = getSystemService(NotificationManager::class.java)
            if (manager.getNotificationChannel(CHANNEL) == null) {
                manager.createNotificationChannel(NotificationChannel(CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Shown while Glint downloads a film or an episode"
                    setShowBadge(false)
                })
            }
        }
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_g_download)
            .setContentTitle("Glint is downloading")
            .setContentText(text)
            .setProgress(100, percent, false)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(android.app.PendingIntent.getActivity(this, 0, Intent(this, DownloadsActivity::class.java),
                android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT))
            .build()
    }

    companion object {
        private const val CHANNEL = "downloads"
        private const val NOTICE_ID = 4102

        fun start(context: Context) {
            if (!Device.isTouch(context)) return
            try { ContextCompat.startForegroundService(context, Intent(context, DownloadService::class.java)) }
            catch (e: Exception) { Diag.log("downloads", "the service could not start (${e.javaClass.simpleName})") }
        }
    }
}
