package com.osama.xtreamtv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class StreamsTest {
    @Before fun clean() = Streams.resetForTests()

    @Test fun limitFromTheAccount() {
        assertEquals(1, Streams.limitOf(null))
        assertEquals(1, Streams.limitOf("0"))
        assertEquals(1, Streams.limitOf("abc"))
        assertEquals(3, Streams.limitOf(" 3 "))
    }

    @Test fun oneConnectionAccount() {
        assertTrue(Streams.tryOpen(Streams.Kind.WARM, 1))
        assertFalse(Streams.tryOpen(Streams.Kind.READER, 1))
        Streams.close(Streams.Kind.WARM)
        assertTrue(Streams.tryOpen(Streams.Kind.READER, 1))
    }

    @Test fun thePlayerNeverWaits() {
        assertTrue(Streams.tryOpen(Streams.Kind.READER, 1))
        assertTrue(Streams.tryOpen(Streams.Kind.PLAYER, 1))
        assertEquals("player 1, reader 1", Streams.inUse())
    }

    @Test fun closingTwiceIsHarmless() {
        Streams.close(Streams.Kind.READER)
        assertEquals("none", Streams.inUse())
    }
}
