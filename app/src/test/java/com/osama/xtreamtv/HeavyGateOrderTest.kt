package com.osama.xtreamtv

import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * 2 Dec: on the TV the scores job held its locks and waited for its turn, while the library's daily update held the
 * turn and waited for those locks: both for ever. The turn always comes before the locks.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [30])
class HeavyGateOrderTest {

    @Test fun scoresJobAndLibraryDayNeverLockEachOther() {
        ShadowSystemClock.advanceBy(Duration.ofMinutes(10))   // past the calm first minutes
        val done = CountDownLatch(2)
        val rounds = AtomicInteger()
        // The library's daily update: the turn, then (a little later) the fill's locks.
        thread(isDaemon = true) {
            repeat(20) { HeavyGate.run("library day") { Thread.sleep(5); RatingsFill.exclusive { rounds.incrementAndGet() } } }
            done.countDown()
        }
        // The scores job, as it makes its queue.
        thread(isDaemon = true) {
            repeat(20) { RatingsFill.queueTurn { Thread.sleep(5); rounds.incrementAndGet() } }
            done.countDown()
        }
        assertTrue("locked after ${rounds.get()} of 40", done.await(30, TimeUnit.SECONDS))
    }

    @Test fun waitingForTheTurnWithTheLocksHeldIsRefused() {
        ShadowSystemClock.advanceBy(Duration.ofMinutes(10))
        val refused = runCatching { RatingsFill.exclusive { HeavyGate.run("wrong") { } } }.exceptionOrNull()
        assertTrue("$refused", refused is IllegalStateException)
    }
}
