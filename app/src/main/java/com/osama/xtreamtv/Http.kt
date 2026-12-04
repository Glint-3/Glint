package com.osama.xtreamtv

import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Response
import java.util.concurrent.TimeUnit

/**
 * One connection pool for the whole app (Foundations fd18).
 *
 * Everything that talks to the internet shares [client]'s pool, so a connection made for one
 * request is used again by the next one to the same server (no new connection and no new secure
 * handshake each time, which is slow on the TV):
 * - the provider's lists and details ([provider], XtreamApi),
 * - TMDB ([tmdb], Tmdb) and MDBList ([mdblist], Ratings),
 * - the pictures (Coil's loader, XtreamApp.newImageLoader),
 * - the video (PlaybackTuning, which adds "IPv4 first"; its connections are kept apart by OkHttp
 *   because they are made another way, but the pool and threads are the same).
 *
 * Nothing about what is sent changes: each caller still sets its own user agent (no agent is
 * added here; the pictures keep OkHttp's own, as before) and its own timeouts. OkHttp asks for
 * gzip and unpacks it by itself, as HttpURLConnection did. Redirects are followed, http <-> https
 * too (XtreamApi did that by hand before).
 */
object Http {

    /**
     * At most 8 idle connections, each kept 2 minutes (was 5). TV, 4 Dec: after two quiet minutes every
     * poster on a title page waited 10 s and failed together, then loaded at once when asked again: the
     * network had dropped the idle connections and they were used anyway. A shorter stay, and [PING_S].
     */
    private val pool = ConnectionPool(8, 2, TimeUnit.MINUTES)

    /** A small check every 15 s on shared (HTTP/2) connections such as TMDB's pictures: a dead one is closed, not waited on. */
    private const val PING_S = 15L

    /** The base client: OkHttp's own timeouts (10 s), used as it is by the picture loader. */
    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectionPool(pool)
            .pingInterval(PING_S, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    /** The same pool and threads, with other timeouts. */
    fun withTimeouts(connectMs: Long, readMs: Long): OkHttpClient =
        client.newBuilder()
            .connectTimeout(connectMs, TimeUnit.MILLISECONDS)
            .readTimeout(readMs, TimeUnit.MILLISECONDS)
            .build()

    /** The provider (player_api.php): 15 s to connect, 45 s between two pieces of a big list. */
    val provider: OkHttpClient by lazy { withTimeouts(15_000, 45_000) }

    /** TMDB: 8 s, 12 s (as before). */
    val tmdb: OkHttpClient by lazy { withTimeouts(8_000, 12_000) }

    /** MDBList: 8 s, 15 s (as before). */
    val mdblist: OkHttpClient by lazy { withTimeouts(8_000, 15_000) }

    /** The answer's text, read as UTF-8 (as the old code did, whatever the server says). */
    fun text(response: Response): String =
        response.body?.byteStream()?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
}
