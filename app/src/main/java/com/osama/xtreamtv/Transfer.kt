package com.osama.xtreamtv

import android.content.Context
import android.os.SystemClock
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Moving a backup between TVs and phones (Package 6): a tiny server on the home Wi-Fi that answers only
 * at an address with a one-time code, only to the home network, and stops after one transfer or 5
 * minutes. Nothing goes through the internet; what travels is the locked backup file.
 *
 * 3.0 (fd15): a backup with the library is tens of MB, so it travels from a file to a file (never
 * whole in memory), and the sending TV also looks on itself first: the Glint test app and Glint on
 * the same TV can send to each other.
 */
object Transfer {

    /** TV to TV: the receiving TV listens here. */
    const val TV_PORT = 8095
    /** Phone: download a backup to the phone, or send one from it. */
    const val PHONE_PORT = 8094
    const val LIFETIME_MS = 5 * 60_000L
    /** A body kept in memory (small answers only: every file goes to the spool file). fd26: was 32 MB, taken before any check. */
    private const val MAX_BODY = 256 * 1024
    /** Requests at an address that isn't open before the server closes (someone trying codes). */
    private const val MAX_MISSES = 40
    /** Connections served at once. */
    private const val MAX_CLIENTS = 8
    /** A body written to a file (a backup with the library). */
    private const val MAX_FILE_BODY = 2000L * 1024 * 1024

    /** An answer: [bytes], or the contents of [file] when it is set. */
    class Reply(val bytes: ByteArray, val type: String = "text/plain; charset=utf-8", val extra: String = "", val file: java.io.File? = null) {
        constructor(text: String, type: String = "text/plain; charset=utf-8") : this(text.toByteArray(), type)
        constructor(file: java.io.File, type: String, extra: String) : this(ByteArray(0), type, extra, file)
    }

    /**
     * A request: the path after the code, the method, headers (lower-case names) and the body: in
     * [body], or in [file] when the server writes bodies to a file.
     */
    class Request(val path: String, val method: String, val headers: Map<String, String>, val body: ByteArray, val file: java.io.File? = null, val token: String = "")

    /**
     * A small server for one transfer. [handle] runs on a background thread. With [spool], a body
     * that is sent goes to that file (any size up to 2 GB) instead of memory, and only to a path
     * [bodyTo] allows (asked before anything is read). It answers at "/p/<token>" for each of [tokens].
     */
    class Server(private val port: Int, private val tokens: List<String>, private val spool: java.io.File? = null,
                 private val bodyTo: (String) -> Boolean = { true }, private val handle: (Request) -> Reply) {
        constructor(port: Int, token: String, spool: java.io.File? = null, handle: (Request) -> Reply) : this(port, listOf(token), spool, { true }, handle)

        val token: String get() = tokens.first()
        @Volatile private var socket: ServerSocket? = null
        private val misses = java.util.concurrent.atomic.AtomicInteger()
        private val clients = java.util.concurrent.Semaphore(MAX_CLIENTS)
        private val spooling = java.util.concurrent.atomic.AtomicBoolean(false)
        val endsAt = SystemClock.elapsedRealtime() + LIFETIME_MS
        val running get() = socket != null && SystemClock.elapsedRealtime() < endsAt

        fun start(): Boolean {
            val s = runCatching { ServerSocket().apply { reuseAddress = true; soTimeout = 1000; bind(java.net.InetSocketAddress(port)) } }.getOrNull() ?: return false
            socket = s
            Thread({
                while (socket === s && SystemClock.elapsedRealtime() < endsAt) {
                    val c = try { s.accept() } catch (e: SocketTimeoutException) { continue } catch (e: Exception) { break }
                    if (!clients.tryAcquire()) { runCatching { c.close() }; continue }
                    Thread({ try { runCatching { serve(c) }; runCatching { c.close() } } finally { clients.release() } }, "transfer-client").apply { isDaemon = true }.start()
                }
                runCatching { s.close() }
            }, "transfer").apply { isDaemon = true }.start()
            return true
        }

        fun stop() {
            val s = socket
            socket = null
            runCatching { s?.close() }
        }

        private fun serve(c: Socket) {
            c.soTimeout = 20_000
            // Home network only: never an address from outside.
            val from = c.inetAddress
            if (!(from.isSiteLocalAddress || from.isLoopbackAddress || from.isLinkLocalAddress)) return
            val input = c.getInputStream()
            val head = readHead(input) ?: return
            val lines = head.split("\r\n")
            val first = lines.first().split(' ')
            val method = first.getOrNull(0) ?: return
            val path = first.getOrNull(1)?.substringBefore('?') ?: return
            val headers = lines.drop(1).filter { ':' in it }.associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
            val token = tokens.firstOrNull { path == "/p/$it" || path.startsWith("/p/$it/") }
            val sub = token?.let { path.removePrefix("/p/$it").ifEmpty { "/" } }
            val declared = headers["content-length"]?.toLongOrNull() ?: 0L
            var body = ByteArray(0)
            var file: java.io.File? = null
            if (token == null || sub == null) {
                // Nothing is read from a request at an address that isn't open; many of them close the server.
                if (misses.incrementAndGet() > MAX_MISSES) stop()
            } else if (spool != null && declared > 0 && bodyTo(sub)) {
                // Into the file, a piece at a time; one at a time.
                if (declared > MAX_FILE_BODY || !spooling.compareAndSet(false, true)) return
                try {
                    var left = declared
                    val buf = ByteArray(64 * 1024)
                    spool.outputStream().buffered(64 * 1024).use { o ->
                        while (left > 0) { val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt()); if (n < 0) break; o.write(buf, 0, n); left -= n }
                    }
                    if (left > 0) { spool.delete(); return }
                    file = spool
                } finally { spooling.set(false) }
            } else {
                if (declared > MAX_BODY) return
                val length = declared.coerceAtLeast(0).toInt()
                body = ByteArray(length)
                var read = 0
                while (read < length) { val n = input.read(body, read, length - read); if (n < 0) break; read += n }
                body = body.copyOf(read)
            }
            val reply = if (token == null || sub == null) Reply(PhonePage.page("Not found",
                "<p>This address isn't open. On the TV, open the backup window again for a new code.</p>"), "text/html; charset=utf-8")
            else handle(Request(sub, method, headers, body, file, token))
            val f = reply.file
            val size = f?.length() ?: reply.bytes.size.toLong()
            c.getOutputStream().apply {
                write(("HTTP/1.0 200 OK\r\nContent-Type: ${reply.type}\r\nCache-Control: no-store\r\nContent-Length: $size\r\n" +
                    reply.extra + "Connection: close\r\n\r\n").toByteArray())
                if (f != null) f.inputStream().use { it.copyTo(this, 64 * 1024) } else write(reply.bytes)
                flush()
            }
        }

        private fun readHead(input: InputStream): String? {
            val out = ByteArrayOutputStream()
            var last4 = 0
            while (out.size() < 16_384) {
                val b = input.read()
                if (b < 0) return null
                out.write(b)
                last4 = (last4 shl 8) or b
                if (last4 == 0x0D0A0D0A) return String(out.toByteArray(), Charsets.ISO_8859_1).trimEnd()
            }
            return null
        }
    }

    // ---- TV to TV ----

    /** A 6-digit code for the receiving TV. */
    fun newTvCode(): String = (100000 + java.security.SecureRandom().nextInt(900000)).toString()

    /**
     * The address a 2.5 TV works out from the code. fd26 (9 Dec): anyone watching the Wi-Fi could find the
     * code from it, so 3.0 only listens there (for a 2.5 TV sending), and never sends to it: see [pairToken].
     */
    fun tokenFor(code: String, kind: String = "b"): String = MessageDigest.getInstance("SHA-256").digest("xtv$kind:${code.filter { it.isDigit() }}".toByteArray())
        .take(8).joinToString("") { "%02x".format(it) }

    /** This TV's name, for "Found …" on the other TV. */
    fun deviceName(context: Context): String =
        runCatching { android.provider.Settings.Global.getString(context.contentResolver, "device_name") }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: android.os.Build.MODEL

    /** 3.0: where a receiving TV answers (the same for every code: nothing about the code is in it). */
    fun pairToken(kind: String) = "glint3-$kind"

    /** The receiving TV found and paired: [keys] are the secret both TVs agreed on, [nonce] its name for this send. */
    class Found(val host: String, val name: String, val nonce: String, val keys: TvPairing.Keys)

    /**
     * The sending TV: asks every address next to its own for a TV that is receiving, and pairs with
     * the one that knows [code] (see [TvPairing]). Returns it, or null.
     */
    fun find(code: String, kind: String = "b"): Found? {
        val own = PhonePage.localAddress() ?: return null
        val base = own.substringBeforeLast('.')
        val hosts = (1..254).map { "$base.$it" }.filter { it != own }.toMutableList()
        // This TV itself: the other app (Glint test and Glint) waiting on the same TV.
        hosts.add(0, "127.0.0.1")
        // The emulator reaches the computer (and a second emulator forwarded through it) here.
        if (BuildConfig.DEBUG) hosts.add(0, "10.0.2.2")
        val at = "/p/${pairToken(kind)}"
        val found = AtomicReference<Found?>(null)
        val pool = Executors.newFixedThreadPool(48)
        for (h in hosts) pool.execute {
            if (found.get() != null) return@execute
            runCatching {
                val hello = get("http://$h:$TV_PORT$at/hello", 700, 1500).lines()
                if (hello.firstOrNull() != "xtv-pair:") return@runCatching
                val nonce = hello.getOrNull(1)?.takeIf { it.matches(Regex("[a-z0-9]{8,32}")) } ?: return@runCatching
                val theirs = TvPairing.parse(hello.getOrNull(2) ?: "") ?: return@runCatching
                val name = hello.getOrNull(3).orEmpty().take(40)
                val me = TvPairing.Party(receiver = false, kind = kind, code = code)
                val keys = me.keys(theirs, nonce) ?: return@runCatching
                val c = URL("http://$h:$TV_PORT$at/pair/$nonce").openConnection() as HttpURLConnection
                c.requestMethod = "POST"
                c.doOutput = true
                c.connectTimeout = 1500
                c.readTimeout = 5000
                c.outputStream.use { it.write((me.message.toString(16) + "\n" + keys.senderProof).toByteArray()) }
                val answer = c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }.lines()
                // The receiving TV shows it knows the code too: never send to one that doesn't.
                if (answer.firstOrNull() == "ok" && TvPairing.same(answer.getOrNull(1).orEmpty(), keys.receiverProof))
                    found.compareAndSet(null, Found(h, name, nonce, keys))
            }
        }
        pool.shutdown()
        pool.awaitTermination(15, TimeUnit.SECONDS)
        pool.shutdownNow()
        return found.get()
    }

    private fun get(url: String, connect: Int, read: Int): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = connect
        c.readTimeout = read
        return c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
    }

    /**
     * Sends the backup in [sealed] (a file, already locked with [Found.keys]) to the paired TV, a piece
     * at a time. Returns its answer (it opens the file before answering: a library takes a while).
     */
    fun send(to: Found, sealed: java.io.File, kind: String = "b"): String {
        val c = URL("http://${to.host}:$TV_PORT/p/${pairToken(kind)}/send/${to.nonce}").openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.doOutput = true
        c.connectTimeout = 3000
        c.readTimeout = 5 * 60_000
        c.setFixedLengthStreamingMode(sealed.length())
        c.setRequestProperty("Content-Type", "application/octet-stream")
        c.outputStream.use { o -> sealed.inputStream().use { it.copyTo(o, 64 * 1024) } }
        return c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
    }
}
