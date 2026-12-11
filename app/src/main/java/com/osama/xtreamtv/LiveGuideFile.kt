package com.osama.xtreamtv

import android.content.Context
import java.net.HttpURLConnection
import java.net.URL

/**
 * The provider's whole TV guide in one file (`xmltv.php`, every channel; owner approved on
 * 13 Nov as part of the Live TV step). This first part only measures it, in Glint test builds:
 *
 *   adb shell am broadcast -a com.osama.xtreamtv.glinttest.GUIDESIZE   (how big: the headers only)
 *   adb shell am broadcast -a com.osama.xtreamtv.glinttest.GUIDEPROBE  (read it once, count what is in it, keep nothing)
 *
 * Logs under GlintData, counts only: never the address, the login, channel or programme names.
 */
object LiveGuideFile {

    /** The file's address, from the playlist's own live address (the login never leaves this function). */
    private fun url(api: XtreamApi): String? {
        val live = api.liveUrl("0", "ts")
        val at = live.indexOf("/live/").takeIf { it > 0 } ?: return null
        val base = live.substring(0, at)
        val parts = live.substring(at + 6).split('/')
        if (parts.size < 3) return null
        return "$base/xmltv.php?username=${parts[0]}&password=${parts[1]}"
    }

    private fun open(u: String, range: Boolean): HttpURLConnection =
        (URL(u).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000; readTimeout = 60_000; instanceFollowRedirects = true
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("Accept-Encoding", "gzip")
            if (range) setRequestProperty("Range", "bytes=0-0")
        }

    private fun log(text: String) { android.util.Log.i("GlintData", "guide file: $text") }

    fun listenForTests(app: android.app.Application) {
        if (!BuildConfig.GLINT_TEST) return
        val size = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: android.content.Intent) {
                Thread({
                    runCatching {
                        val api = Session.api(app) ?: return@runCatching log("no playlist")
                        val u = url(api) ?: return@runCatching log("no address")
                        val conn = open(u, range = true)
                        try {
                            val code = conn.responseCode
                            val total = conn.getHeaderField("Content-Range")?.substringAfter('/')?.toLongOrNull() ?: conn.getHeaderField("Content-Length")?.toLongOrNull() ?: -1L
                            log("answer $code, size ${if (total > 0) "${total / 1_048_576} MB ($total bytes)" else "not said"}, packed ${conn.contentEncoding ?: "no"}, type ${conn.contentType ?: "?"}")
                        } finally { conn.disconnect() }
                    }.onFailure { log("size failed: ${it.javaClass.simpleName}") }
                }, "guide-size").start()
            }
        }
        val probe = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: android.content.Intent) {
                Thread({ runCatching { probe(app) }.onFailure { log("probe failed: ${it.javaClass.simpleName}") } }, "guide-probe").apply { priority = Thread.MIN_PRIORITY }.start()
            }
        }
        // The playlist's channels as the channel rule names them (for matching public guides on the computer):
        // adb shell am broadcast -a com.osama.xtreamtv.glinttest.LIVENAMES -> files/live_names.tsv (no addresses, no login).
        val names = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: android.content.Intent) {
                Thread({
                    runCatching {
                        val api = Session.api(app) ?: return@runCatching log("no playlist")
                        val all = kotlinx.coroutines.runBlocking { Session.all(api, ContentType.LIVE) }
                        val byId = all.associateBy { it.id }
                        val groups = kotlinx.coroutines.runBlocking { LiveChannels.grouped(Prefs(app).activeId.orEmpty(), all) }
                        val cats = runCatching { kotlinx.coroutines.runBlocking { api.categories(ContentType.LIVE) } }.getOrDefault(emptyList()).associate { it.id to it.name }
                        val text = buildString {
                            val tab = '\t'
                            append("key${tab}name${tab}region${tab}epg${tab}category${tab}copies\n")
                            for (g in groups) {
                                val best = byId[g.best.id]
                                val cat = best?.categoryId?.let { cats[it] }.orEmpty()
                                append(g.key).append(tab).append(g.name).append(tab).append(g.region.orEmpty()).append(tab)
                                    .append(if (g.guideId.startsWith("name:")) "" else g.guideId).append(tab).append(cat.replace(tab, ' ')).append(tab).append(g.copies.size).append('\n')
                            }
                        }
                        app.getExternalFilesDir(null)?.let { java.io.File(it, "live_names.tsv").writeText(text) }
                        log("names: ${groups.size} channels written")
                    }.onFailure { log("names failed: ${it.javaClass.simpleName}") }
                }, "live-names").start()
            }
        }
        val flags = if (android.os.Build.VERSION.SDK_INT >= 33) Context.RECEIVER_EXPORTED else 0
        @Suppress("UnspecifiedRegisterReceiverFlag")
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            app.registerReceiver(size, android.content.IntentFilter("com.osama.xtreamtv.glinttest.GUIDESIZE"), flags)
            app.registerReceiver(probe, android.content.IntentFilter("com.osama.xtreamtv.glinttest.GUIDEPROBE"), flags)
            app.registerReceiver(names, android.content.IntentFilter("com.osama.xtreamtv.glinttest.LIVENAMES"), flags)
        } else {
            app.registerReceiver(size, android.content.IntentFilter("com.osama.xtreamtv.glinttest.GUIDESIZE"))
            app.registerReceiver(probe, android.content.IntentFilter("com.osama.xtreamtv.glinttest.GUIDEPROBE"))
            app.registerReceiver(names, android.content.IntentFilter("com.osama.xtreamtv.glinttest.LIVENAMES"))
        }
    }

    /** Read the whole file once as it arrives (never all in memory) and count what it holds. */
    private fun probe(app: android.app.Application) {
        val api = Session.api(app) ?: return log("no playlist")
        val u = url(api) ?: return log("no address")
        val began = android.os.SystemClock.uptimeMillis()
        val conn = open(u, range = false)
        var bytes = 0L
        try {
            log("probe answer ${conn.responseCode}")
            val raw = object : java.io.FilterInputStream(conn.inputStream) {
                override fun read(): Int = super.read().also { if (it >= 0) bytes++ }
                override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) bytes += it }
            }
            val input = if ((conn.contentEncoding ?: "").contains("gzip")) java.util.zip.GZIPInputStream(raw) else raw
            val p = android.util.Xml.newPullParser()
            p.setInput(input, null)
            val now = System.currentTimeMillis() / 1000
            val ids = HashSet<String>()
            val names = HashMap<String, String>()
            var channels = 0; var programmes = 0; var onNow = 0; var withDesc = 0; var withCategory = 0
            val guided = HashSet<String>()
            var inChannel: String? = null
            var inProg = false
            var tag: String?
            var last = 0L; var first = Long.MAX_VALUE
            fun time(s: String?): Long? {
                // "20261126193000 +0300"
                if (s == null || s.length < 14) return null
                return runCatching {
                    val f = java.text.SimpleDateFormat("yyyyMMddHHmmss Z", java.util.Locale.US)
                    (if (s.length >= 20) f.parse(s.substring(0, 20)) else java.text.SimpleDateFormat("yyyyMMddHHmmss", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.parse(s.substring(0, 14)))?.time?.div(1000)
                }.getOrNull()
            }
            var ev = p.eventType
            while (ev != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                if (ev == org.xmlpull.v1.XmlPullParser.START_TAG) {
                    tag = p.name
                    when (tag) {
                        "channel" -> { channels++; inChannel = p.getAttributeValue(null, "id"); inChannel?.let { ids += it } }
                        "display-name" -> if (inChannel != null) { val n = p.nextText(); if (inChannel !in names) names[inChannel!!] = n }
                        "programme" -> {
                            programmes++; inProg = true
                            val s = time(p.getAttributeValue(null, "start")); val e = time(p.getAttributeValue(null, "stop"))
                            p.getAttributeValue(null, "channel")?.let { guided += it }
                            if (s != null && e != null) { if (s <= now && e > now) onNow++; if (s < first) first = s; if (e > last) last = e }
                        }
                        "desc" -> if (inProg) withDesc++
                        "category" -> if (inProg) withCategory++
                    }
                } else if (ev == org.xmlpull.v1.XmlPullParser.END_TAG) {
                    if (p.name == "channel") inChannel = null
                    if (p.name == "programme") inProg = false
                }
                ev = p.next()
            }
            // How many of this playlist's channels the file can name: by guide id, then by the channel rule's key of its name.
            val all = kotlinx.coroutines.runBlocking { Session.all(api, ContentType.LIVE) }
            val groups = kotlinx.coroutines.runBlocking { LiveChannels.grouped(Prefs(app).activeId.orEmpty(), all) }
            val byId = groups.count { it.guideId in guided || it.copies.any { c -> Channels.epg(c.epgId) in guided } }
            val keys = HashSet<String>()
            for ((id, n) in names) if (id in guided) keys += Channels.key(n)
            val byName = groups.count { it.key in keys }
            val hours = if (last > first) (last - first) / 3600 else 0
            log("read ${bytes / 1_048_576} MB in ${(android.os.SystemClock.uptimeMillis() - began) / 1000} s; ${channels} channels named, ${guided.size} with programmes; ${programmes} programmes, ${onNow} on now, ${withDesc} with a story, ${withCategory} with a type; spans ${hours} h")
            log("this playlist: ${groups.size} channels, ${byId} found by guide id, ${byName} found by name")
        } finally { conn.disconnect() }
    }
}
