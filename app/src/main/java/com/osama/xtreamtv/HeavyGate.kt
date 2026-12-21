package com.osama.xtreamtv

import android.app.ActivityManager
import android.content.Context
import android.os.SystemClock
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/**
 * One rule for the big background jobs (30 Nov, owner's TV froze and Android closed Glint): on a weak TV with little
 * free memory, the TV guide reading, the library's daily update, the Movies/Series pages made ahead and the fill's
 * queue all ran at once in the first minutes, the memory filled (153 of 154 MB), and the screen waited on clean-ups
 * for over 10 s. Now they take turns:
 * - one at a time;
 * - none in the first [CALM_MS] after Glint starts (Home and the first moves come first);
 * - none while the remote is in use (they wait [QUIET_MS] after the last key);
 * - none while the TV says it is low on memory or Glint's own memory is nearly full (they wait, at most
 *   [MEMORY_WAIT_MAX_MS], then go on: a job that never runs is a fault too).
 * A job already running is not stopped. What the viewer opens never waits here: only work done ahead.
 */
object HeavyGate {
    private const val CALM_MS = 90_000L
    private const val QUIET_MS = 3_000L
    private const val MEMORY_WAIT_MAX_MS = 180_000L
    /** Glint's own memory: at least this share must be free before a big job starts. */
    private const val FREE_SHARE = 0.30

    /** Waiting longer than this for a turn is written in the problem report, with the job that has it. */
    private const val LONG_WAIT_MS = 600_000L

    private val turn = Semaphore(1, true)
    @Volatile private var now: String? = null

    /** The background job holding the turn now ("library day", "ratings fill"…), for the problem reports. */
    val running: String? get() = now
    private val holder = ThreadLocal<Int>()

    /** Runs [block] when it is a big job's turn (see the rules above). Safe to call inside another gated job. */
    fun <T> run(name: String, block: () -> T): T {
        val depth = holder.get() ?: 0
        if (depth > 0) { holder.set(depth + 1); try { return block() } finally { holder.set(depth) } }
        await(name)
        holder.set(1)
        try { return block() } finally { holder.set(0); now = null; turn.release() }
    }

    /** The same for a coroutine job (the pages made ahead): waits on an IO thread, holds the turn while [block] runs. */
    suspend fun <T> runSuspending(name: String, block: suspend () -> T): T {
        // Review 10 Dec: a caller cancelled while it waited still got the turn afterwards and never gave it back.
        val mine = java.util.concurrent.atomic.AtomicBoolean(false)
        try {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { await(name); mine.set(true) }
            return block()
        } finally { if (mine.get()) { now = null; turn.release() } }
    }

    private fun await(name: String) {
        // Never wait for a turn with the fill's locks in hand: the job that has the turn may need them (2 Dec deadlock).
        if (RatingsFill.gate.isHeldByCurrentThread || RatingsFill.work.readHoldCount > 0 || RatingsFill.work.isWriteLockedByCurrentThread) {
            if (BuildConfig.DEBUG) throw IllegalStateException("$name waits for its turn with the fill's locks held")
            Diag.log("error", "$name waits for its turn with the fill's locks held")
        }
        val asked = SystemClock.uptimeMillis()
        var said = false
        var long = false
        while (true) {
            val t = SystemClock.uptimeMillis()
            // The calm start is for Home and the first moves: beside a film that plays with plenty ahead, the library's
            // small steps need not wait for it (owner, 21 Dec: open and watch).
            val calm = t - XtreamApp.startedAt >= CALM_MS || (name == "library day" && RatingsFill.playerIsOpen && PlayRoom.mayWrite())
            val quiet = t - Diag.lastKeyAt >= QUIET_MS
            val memory = memoryOk() || t - asked >= MEMORY_WAIT_MAX_MS
            if (calm && quiet && memory && turn.tryAcquire(1, TimeUnit.SECONDS)) {
                if (said) log("$name: its turn after ${(SystemClock.uptimeMillis() - asked) / 1000} s")
                now = name
                return
            }
            if (!long && t - asked > LONG_WAIT_MS && now != null) { long = true; Diag.log("hang", "background: $name waits ${(t - asked) / 60_000} min behind $now") }
            if (!said && t - asked > 5_000) { said = true; log("$name waits (calm $calm, remote quiet $quiet, memory $memory)") }
            if (!calm || !quiet || !memory) Thread.sleep(1_000)
        }
    }

    /** Memory to spare for a big job (the library beside a playing video asks first). */
    fun memoryFree(): Boolean = memoryOk()

    private fun memoryOk(): Boolean = runCatching {
        val rt = Runtime.getRuntime()
        val used = rt.totalMemory() - rt.freeMemory()
        val heapOk = rt.maxMemory() - used >= (rt.maxMemory() * FREE_SHARE).toLong()
        val am = XtreamApp.context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val info = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        heapOk && !info.lowMemory
    }.getOrDefault(true)

    private fun log(text: String) { if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintHeavy", text) }
}
