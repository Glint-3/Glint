package com.osama.xtreamtv

import com.osama.xtreamtv.SpaceGuard.Level
import org.junit.Assert.assertEquals
import org.junit.Test

/** 7 Dec: the low storage guard's levels and its gap (it does not switch on and off around one number). */
class SpaceGuardTest {
    @Test fun levels() {
        assertEquals(Level.OK, SpaceGuard.next(Level.OK, 900))
        assertEquals(Level.OK, SpaceGuard.next(Level.OK, 160))
        assertEquals(Level.LOW, SpaceGuard.next(Level.OK, 149))
        assertEquals(Level.CRITICAL, SpaceGuard.next(Level.OK, 40))
    }

    @Test fun stillLowUntilThereIsRealRoom() {
        assertEquals(Level.LOW, SpaceGuard.next(Level.LOW, 180))
        assertEquals(Level.LOW, SpaceGuard.next(Level.CRITICAL, 120))
        assertEquals(Level.OK, SpaceGuard.next(Level.LOW, 200))
    }

    @Test fun anUnreadSpaceChangesNothing() {
        assertEquals(Level.LOW, SpaceGuard.next(Level.LOW, -1))
        assertEquals(Level.OK, SpaceGuard.next(Level.OK, -1))
    }
}
