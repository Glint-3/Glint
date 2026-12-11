package com.osama.xtreamtv

import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The one door to a provider's details questions (a film's details, a series' episode list).
 *
 * Step 3 of the copies plan (22 Nov, after an independent review): nothing decided who may ask the
 * provider, or when. On one title page up to eight parts of the app asked on their own, the library
 * fill asked every one to five seconds beside them, and the same film's details were asked up to
 * three times in one visit. Providers drop questions that come together.
 *
 *  - One question at a time, with a short gap after each.
 *  - The screen first: background work ([Background]) waits while a screen question is waiting or
 *    running, and for [YIELD_MS] after the last one.
 *  - An answer is remembered for [REMEMBER_MS]: the same question again in that time is not sent.
 *
 * No Android classes: the unit tests run it on any computer.
 */
object ProviderGate {
    /** Marks a coroutine as background work: `runBlocking(ProviderGate.Background) { ... }`. */
    object Background : AbstractCoroutineContextElement(Key) {
        object Key : CoroutineContext.Key<Background>
    }

    @Volatile var GAP_MS = 120L
    @Volatile var YIELD_MS = 2_000L
    @Volatile var REMEMBER_MS = 90_000L
    private const val KEPT = 16

    private val door = Mutex()
    private val screenWaiting = AtomicInteger(0)
    @Volatile private var lastScreenAt = 0L
    @Volatile private var lastAt = 0L
    private val remembered = object : LinkedHashMap<String, Pair<Long, Any?>>(KEPT, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, Any?>>?) = size > KEPT
    }

    /** Test builds: how many questions were really sent, and how many were answered from memory. */
    @Volatile var sent = 0; private set
    @Volatile var fromMemory = 0; private set

    /**
     * Runs [ask] through the door. [key]: what is asked (the playlist, the kind and the id), so the
     * same question is answered from memory; null: never remembered. [now]: the clock (tests).
     */
    suspend fun <T> pass(key: String?, now: () -> Long = System::currentTimeMillis, ask: suspend () -> T): T {
        val background = coroutineContext[Background.Key] != null
        if (background) {
            // The screen first: wait while it is asking, and a little after.
            while (screenWaiting.get() > 0 || now() - lastScreenAt < YIELD_MS) delay(100)
        } else screenWaiting.incrementAndGet()
        try {
            return door.withLock {
                if (key != null) synchronized(remembered) { remembered[key] }?.let { (at, answer) ->
                    if (now() - at < REMEMBER_MS) { fromMemory++; @Suppress("UNCHECKED_CAST") return@withLock answer as T }
                }
                val wait = GAP_MS - (now() - lastAt)
                if (wait > 0) delay(wait)
                try {
                    val answer = ask()
                    sent++
                    if (key != null && answer != null) synchronized(remembered) { remembered[key] = now() to answer }
                    answer
                } finally {
                    lastAt = now()
                }
            }
        } finally {
            if (!background) { lastScreenAt = now(); screenWaiting.decrementAndGet() }
        }
    }

    /** A copy's episodes or details changed, or the playlist did: nothing remembered is used again. */
    fun forget() = synchronized(remembered) { remembered.clear() }

    /** Tests only. */
    fun resetForTests() { forget(); sent = 0; fromMemory = 0; lastScreenAt = 0L; lastAt = 0L; screenWaiting.set(0) }
}
