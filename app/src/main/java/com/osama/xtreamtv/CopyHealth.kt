package com.osama.xtreamtv

import java.util.concurrent.ConcurrentHashMap

/**
 * Which copies did not answer when they were asked for (a series copy whose episode list the
 * provider would not give). Rules only: no screen, no Android.
 *
 * Step 1 of the copies plan (22 Nov, after an independent review): one copy's failure must not
 * break the page. A provider's "Game of Thrones" had three copies; the one held to be English
 * answered 0 times of 5 while the two others answered 5 of 5, and the page showed "The episodes
 * can't be loaded" in place of the episodes it could have shown from the copy beside it.
 *
 * A copy that failed is left aside for [REST_MS] and then tried again (providers recover); one that
 * answers is clean at once. Kept for this run of the app only: nothing here is saved.
 */
object CopyHealth {
    const val REST_MS = 10 * 60_000L

    private val failedAt = ConcurrentHashMap<String, Long>()

    fun markFailed(key: String, now: Long = System.currentTimeMillis()) { failedAt[key] = now }

    fun markOk(key: String) { failedAt.remove(key) }

    fun isFailed(key: String, now: Long = System.currentTimeMillis()): Boolean {
        val at = failedAt[key] ?: return false
        if (now - at < REST_MS) return true
        failedAt.remove(key)
        return false
    }

    /**
     * The copy to show after [failedId] did not answer: [pick], the rules' choice now that the
     * failed one is known, when it is another copy and has not failed itself. Null: none to fall to.
     */
    fun fallback(failedId: String, pick: String?, failed: (String) -> Boolean): String? =
        pick?.takeIf { it != failedId && !failed(it) }

    /** Tests only. */
    fun clear() = failedAt.clear()
}
