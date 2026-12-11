package com.osama.xtreamtv

import android.app.Application
import android.os.Looper
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * One background queue for the whole app (Foundations fd6).
 *
 * Rules:
 * - Order: what is on screen first ([Priority.ON_SCREEN]), then what was added lately
 *   ([Priority.RECENT]), then the rest ([Priority.REST]); the same priority in the order asked.
 * - The remote first: background jobs (not on-screen ones) wait while the remote is in use and
 *   start [QUIET_MS] after the last key. Every screen's keys are already seen by Diag (it wraps
 *   each screen's key handling), so no screen needs a hook; [remoteUsed] is there for a window
 *   Diag does not see. A job already running is not stopped.
 * - Small: at most [MAX_RUNNING] at a time, of which at most [MAX_BACKGROUND] background jobs
 *   (the TV is weak; the screen's own work must not wait behind them).
 * - Each service's pace: TMDB at most [TMDB_PER_WINDOW] questions in [TMDB_WINDOW_MS], for every
 *   question to TMDB from anywhere in the app ([waitTurn], called by Tmdb before each request).
 *   MDBList: background jobs for it wait while MDBList said "limit reached" and keep the day's
 *   reserve for browsing (Ratings.left(), RatingsFill.RESERVE), as the ratings fill does.
 * - Retry: a job that fails is tried again later (10 s, 1 min, 5 min, 15 min) up to its retries.
 * - Offline: jobs that need the internet wait until it is back. An on-screen question ([run])
 *   fails at once instead, so the screen shows its fallback as before.
 * - Survives a screen closing: the queue lives with the app, not with a screen. A screen that
 *   waits on [run] and closes takes its question out of the queue.
 *
 * What runs on it (2026-11-17):
 * - StartSpeed.check (whether the TV prepared the start-up profile): REST.
 * - The TMDB pace covers every TMDB request (the ratings fill's too).
 * - To be hooked by the main session (files it owns), one line each:
 *   GlintArt.find's TMDB question: Jobs.run("tmdb art", Jobs.Priority.ON_SCREEN, Jobs.Service.TMDB) { Tmdb.art(...) }
 *   in place of withContext(Dispatchers.IO) { ... } (ON_SCREEN; offline it fails at once).
 *   CatalogActivity.warm: Jobs.launch("catalog warm", Jobs.Priority.REST, slow, Jobs.Service.PROVIDER) {
 *   in place of CoroutineScope(slow).launch { (with it NewEpisodes.refresh and the work keys' backfill).
 *
 * Not moved (each has its own pace and rules that would have to be rebuilt): the ratings fill
 * (RatingsFill: its own thread, screensaver runs, the backup's gate), the lists checked behind
 * the screen (XtreamApi.refreshInBackground: its own retries and one-at-a-time lock), the picture
 * health checks (Posters), the library saver (Ratings.saver), the Home snapshot save, the phone
 * panel and the transfer server.
 *
 * Privacy: job names are fixed words chosen in the code (never titles, ids, addresses or keys);
 * only names and kinds of failure reach the diagnostics.
 */
object Jobs {

    enum class Priority { ON_SCREEN, RECENT, REST }

    /** What a job talks to: the queue holds it while that service can't be asked. */
    enum class Service { NONE, PROVIDER, TMDB, MDBLIST }

    const val QUIET_MS = 2_000L
    private const val MAX_RUNNING = 4
    private const val MAX_BACKGROUND = 1
    private val RETRY_MS = longArrayOf(10_000L, 60_000L, 300_000L, 900_000L)

    /**
     * 150 in 10 s, 15 a second. (It was 40 in 10 s, TMDB's limit until December 2019; TMDB's page on
     * rate limiting, read 2026-11-20, says the limits now sit "somewhere in the 40 requests per
     * second range" and to respect a 429. The burst on the TV stopped at exactly the old figure.)
     */
    const val TMDB_PER_WINDOW = 150
    const val TMDB_WINDOW_MS = 10_000L

    /** The app's own scope: jobs outlive the screen that asked for them. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineName("jobs"))

    /** Marks a job's own coroutine: a job that asks the queue for more work runs it at once (no waiting on itself). */
    private class InJob : AbstractCoroutineContextElement(Key) { companion object Key : CoroutineContext.Key<InJob> }

    private class Task(
        val name: String,
        val priority: Priority,
        val service: Service,
        val retries: Int,
        var seq: Long,
        /** An on-screen question: fails at once when offline instead of waiting. */
        val failFast: Boolean,
        val block: suspend () -> Unit,
    ) {
        var attempt = 0
        var notBefore = 0L
        var job: Job? = null
        var cancelled = false
        var finished: ((Throwable?) -> Unit)? = null
    }

    private val lock = Any()
    private val waiting = ArrayList<Task>()
    private val active = ArrayList<Task>()
    private var seq = 0L
    private val wake = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var keyAt = 0L
    @Volatile private var running = false

    /** False while the TV has no working internet (from Net.watch). */
    @Volatile var online = true
        private set

    // This session, for the diagnostics report (counts only).
    @Volatile private var done = 0
    @Volatile private var failed = 0
    @Volatile private var retried = 0
    @Volatile private var tmdbWaits = 0

    fun init(application: Application) {
        if (running) return
        running = true
        Net.watch(application) { now ->
            online = now
            if (now) poke()
        }
        scope.launch { loop() }
    }

    /** A key was pressed: background jobs wait until the remote has rested [QUIET_MS]. */
    fun remoteUsed() {
        keyAt = SystemClock.uptimeMillis()
    }

    private fun lastKey() = maxOf(keyAt, Diag.lastKeyAt)

    /**
     * Adds a job. [name] is a fixed word (see Privacy above): a job with the same name already
     * waiting or running is not added twice (returns false). [afterMs]: not before then.
     */
    fun submit(
        name: String,
        priority: Priority = Priority.REST,
        service: Service = Service.NONE,
        retries: Int = 3,
        afterMs: Long = 0L,
        block: suspend () -> Unit,
    ): Boolean {
        synchronized(lock) {
            if (waiting.any { it.name == name } || active.any { it.name == name }) return false
            waiting += Task(name, priority, service, retries, seq++, false, block).also {
                if (afterMs > 0) it.notBefore = SystemClock.uptimeMillis() + afterMs
            }
        }
        poke()
        return true
    }

    /**
     * A job written like `launch(context) { … }`: started by the queue (its order, the remote's
     * rest, offline), then run in [context] (for example a job's own quiet thread). Not retried.
     */
    fun launch(
        name: String,
        priority: Priority,
        context: CoroutineContext,
        service: Service = Service.NONE,
        block: suspend CoroutineScope.() -> Unit,
    ): Boolean = submit(name, priority, service, retries = 0) { withContext(context) { block() } }

    /**
     * Runs [block] through the queue and waits for its answer (a screen asking for something it
     * shows). Not retried; offline it fails at once with an IOException. A caller that is
     * cancelled (its screen closed) takes its question out of the queue.
     */
    suspend fun <T> run(
        name: String,
        priority: Priority = Priority.ON_SCREEN,
        service: Service = Service.NONE,
        block: suspend () -> T,
    ): T {
        if (!running || currentCoroutineContext()[InJob] != null) return block()
        if (service != Service.NONE && !online) throw IOException("offline")
        val result = CompletableDeferred<T>()
        val task = Task(name, priority, service, 0, 0L, true) { result.complete(block()) }
        task.finished = { e -> if (e != null) result.completeExceptionally(e) else if (!result.isCompleted) result.cancel() }
        synchronized(lock) { task.seq = seq++; waiting += task }
        poke()
        try {
            return result.await()
        } catch (e: CancellationException) {
            cancel(task)
            throw e
        }
    }

    private fun cancel(task: Task) {
        synchronized(lock) {
            task.cancelled = true
            if (waiting.remove(task)) return
        }
        task.job?.cancel()
    }

    private fun poke() {
        wake.trySend(Unit)
    }

    private suspend fun loop() {
        while (true) {
            val (task, waitMs) = runCatching { pick() }.getOrElse { null to 5_000L }
            if (task != null) {
                start(task)
                continue
            }
            withTimeoutOrNull(waitMs) { wake.receive() }
        }
    }

    /** The next job that may start now, or how long to wait before looking again. */
    private fun pick(): Pair<Task?, Long> {
        val now = SystemClock.uptimeMillis()
        val quietIn = QUIET_MS - (now - lastKey())
        val offline = ArrayList<Task>()
        var wait = 5_000L
        var chosen: Task? = null
        synchronized(lock) {
            if (active.size >= MAX_RUNNING) return null to wait
            val background = active.count { it.priority != Priority.ON_SCREEN }
            for (t in waiting.sortedWith(compareBy<Task>({ it.priority }, { it.seq }))) {
                if (t.service != Service.NONE && !online) {
                    if (t.failFast) offline += t
                    continue
                }
                if (t.notBefore > now) { wait = minOf(wait, t.notBefore - now); continue }
                if (t.priority != Priority.ON_SCREEN) {
                    if (background >= MAX_BACKGROUND) continue // Looked at again when one ends.
                    if (quietIn > 0) { wait = minOf(wait, quietIn); continue }
                }
                if (!t.failFast) {
                    val hold = holdMs(t.service)
                    if (hold > 0) { wait = minOf(wait, hold); continue }
                }
                chosen = t
                break
            }
            waiting.removeAll(offline)
            chosen?.let { waiting.remove(it); active += it }
        }
        for (t in offline) t.finished?.invoke(IOException("offline"))
        return chosen to wait.coerceIn(50L, 5_000L)
    }

    /** How long a background job for [service] must wait (0: it may go). */
    private fun holdMs(service: Service): Long = runCatching {
        when (service) {
            Service.TMDB -> if (Tmdb.usable) 0L else 60_000L
            Service.MDBLIST -> {
                val blocked = Ratings.blockedUntil() - System.currentTimeMillis()
                when {
                    blocked > 0 -> blocked
                    Ratings.left() <= RatingsFill.RESERVE -> 10 * 60_000L
                    else -> 0L
                }
            }
            else -> 0L
        }
    }.getOrDefault(0L)

    private fun start(task: Task) {
        val job = scope.launch(InJob(), start = CoroutineStart.LAZY) {
            var error: Throwable? = null
            try {
                if (!task.cancelled) task.block()
            } catch (e: Throwable) {
                error = e
            } finally {
                synchronized(lock) { active.remove(task) }
            }
            val again = error != null && error !is CancellationException && !task.cancelled && task.attempt < task.retries
            if (again) {
                val wait = RETRY_MS[task.attempt.coerceAtMost(RETRY_MS.size - 1)]
                task.attempt++
                task.notBefore = SystemClock.uptimeMillis() + wait
                retried++
                synchronized(lock) { waiting += task }
                Diag.log("jobs", "${task.name} failed (${error?.javaClass?.simpleName}), trying again in ${wait / 1000} s")
            } else {
                if (error == null) done++ else if (error !is CancellationException) {
                    failed++
                    if (!task.failFast) Diag.log("jobs", "${task.name} failed (${error.javaClass.simpleName}), left for later")
                }
                task.finished?.invoke(error)
            }
            poke()
        }
        task.job = job
        job.start()
    }

    // ---- Each service's pace ----

    private val tmdbTimes = ArrayDeque<Long>()

    /**
     * Waits (blocking, off the screen's thread) until [service] may be asked once more, and counts
     * the question. TMDB: [TMDB_PER_WINDOW] in any [TMDB_WINDOW_MS].
     */
    fun waitTurn(service: Service) {
        if (service != Service.TMDB) return
        // Never on the screen's thread (no network there anyway): never make the screen wait.
        val onMain = Looper.myLooper() == Looper.getMainLooper()
        var counted = false
        while (true) {
            val sleep = synchronized(tmdbTimes) {
                val now = SystemClock.uptimeMillis()
                while (tmdbTimes.isNotEmpty() && now - tmdbTimes.first() >= TMDB_WINDOW_MS) tmdbTimes.removeFirst()
                if (tmdbTimes.size < TMDB_PER_WINDOW || onMain) {
                    tmdbTimes.addLast(now)
                    0L
                } else {
                    TMDB_WINDOW_MS - (now - tmdbTimes.first())
                }
            }
            if (sleep <= 0) return
            if (!counted) { counted = true; tmdbWaits++ }
            try {
                Thread.sleep(sleep.coerceIn(10L, TMDB_WINDOW_MS))
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                return
            }
        }
    }

    /** One line for the report's summary (counts only). */
    fun summaryLine(): String {
        val (w, a) = synchronized(lock) { waiting.size to active.size }
        return "$done done · $failed failed · $retried tried again · $w waiting · $a running · TMDB pace waited $tmdbWaits times" +
            if (online) "" else " · offline"
    }
}
