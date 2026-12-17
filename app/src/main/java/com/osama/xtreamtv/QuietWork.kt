package com.osama.xtreamtv

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import java.util.concurrent.Executors

/**
 * Where a page's passes over the whole playlist run (Home's Recently added, Top rated, Picked for you,
 * the counts): one at a time, on a thread that gives way to the screen.
 *
 * They ran side by side on the shared pool at the screen's own priority: on the TV's four weak cores,
 * four passes over 21,000 films took the processor from the drawing and the first key presses, just
 * after Home opened (code audit, 17 Dec). The saved page is already on screen while they run.
 */
object QuietWork {
    private fun one(name: String, priority: Int): CoroutineDispatcher =
        Executors.newSingleThreadExecutor { job -> Thread(job, name).apply { this.priority = priority; isDaemon = true } }.asCoroutineDispatcher()

    /** A page's own rows: below the screen's priority, above everything that can wait. */
    val rows: CoroutineDispatcher by lazy { one("quiet-rows", Thread.NORM_PRIORITY - 2) }

    /** What only prepares for later (the dubbed copies, Search's tiles): after the rows, never beside them. */
    val rest: CoroutineDispatcher by lazy { one("quiet-rest", Thread.MIN_PRIORITY) }
}
