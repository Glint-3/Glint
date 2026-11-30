package com.osama.xtreamtv

import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The one door to a provider's details questions (copies plan, step 3). */
class ProviderGateTest {
    @Before fun fresh() {
        ProviderGate.resetForTests()
        ProviderGate.GAP_MS = 5
        ProviderGate.YIELD_MS = 150
        ProviderGate.REMEMBER_MS = 60_000
    }

    // Never two questions at the same moment, however many ask together.
    @Test fun oneQuestionAtATime() = runBlocking {
        var inside = 0; var most = 0
        (1..8).map { n -> async(Dispatchers.Default) { ProviderGate.pass("k$n") { inside++; most = maxOf(most, inside); delay(10); inside--; n } } }.awaitAll()
        assertEquals(1, most)
        assertEquals(8, ProviderGate.sent)
    }

    // The same question again is answered from memory, not sent.
    @Test fun theSameQuestionIsNotSentTwice() = runBlocking {
        var asked = 0
        val a = ProviderGate.pass("film:7") { asked++; "details" }
        val b = ProviderGate.pass("film:7") { asked++; "other" }
        assertEquals("details", a); assertEquals("details", b)
        assertEquals(1, asked)
        assertEquals(1, ProviderGate.fromMemory)
    }

    // An empty answer (null) is never remembered: it is asked again.
    @Test fun anEmptyAnswerIsAskedAgain() = runBlocking {
        var asked = 0
        ProviderGate.pass<String?>("film:8") { asked++; null }
        ProviderGate.pass<String?>("film:8") { asked++; "now it answers" }
        assertEquals(2, asked)
    }

    // A failure passes through and leaves the door open.
    @Test fun aFailureLeavesTheDoorOpen() = runBlocking {
        val failed = runCatching { ProviderGate.pass<String>("film:9") { throw java.io.IOException("dropped") } }
        assertTrue(failed.isFailure)
        assertEquals("fine", ProviderGate.pass("film:10") { "fine" })
    }

    // The screen first: background work waits while the screen asks, and a little after.
    @Test fun backgroundWorkWaitsForTheScreen() = runBlocking {
        val order = CopyOnWriteArrayList<String>()
        val screen = launch(Dispatchers.Default) { ProviderGate.pass("screen:1") { order.add("screen starts"); delay(60); order.add("screen ends"); 1 } }
        delay(15)
        val fill = launch(Dispatchers.Default) { withContext(ProviderGate.Background) { ProviderGate.pass("fill:1") { order.add("fill"); 1 } } }
        screen.join(); fill.join()
        assertEquals(listOf("screen starts", "screen ends", "fill"), order.toList())
    }

    // Background work alone is not held up for ever.
    @Test fun backgroundWorkRunsWhenTheScreenIsQuiet() = runBlocking {
        val t0 = System.currentTimeMillis()
        withContext(ProviderGate.Background) { ProviderGate.pass("fill:2") { 1 } }
        assertTrue(System.currentTimeMillis() - t0 < 2_000)
    }

    // After the playlist or a copy changes, nothing remembered is used.
    @Test fun forgettingAsksAgain() = runBlocking {
        var asked = 0
        ProviderGate.pass("film:11") { asked++; "a" }
        ProviderGate.forget()
        ProviderGate.pass("film:11") { asked++; "b" }
        assertEquals(2, asked)
    }
}
