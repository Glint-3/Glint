package com.osama.xtreamtv

import com.osama.xtreamtv.ProviderState.Back
import com.osama.xtreamtv.ProviderState.Says
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProviderStateTest {
    private val s = ProviderState()
    private fun down() { s.failed(); s.failed() }

    @Test fun twoFailsInARow() {
        s.failed()
        assertEquals(Says.NOTHING, s.says)
        s.answered(200)
        s.failed()
        assertEquals(Says.NOTHING, s.says)
        assertNull(s.answered(503))
        assertEquals(Says.PROVIDER, s.says)
    }

    @Test fun oneAnswerClears() {
        down()
        assertEquals(Back.PROVIDER, s.answered(304))
        assertEquals(Says.NOTHING, s.says)
        assertNull(s.answered(200))
    }

    @Test fun aRefusedLoginIsAnAnswer() {
        for (code in listOf(401, 403, 404)) { down(); assertEquals(Back.PROVIDER, s.answered(code)) }
        repeat(5) { s.answered(403) }
        assertEquals(Says.NOTHING, s.says)
    }

    @Test fun noInternetWins() {
        down()
        assertNull(s.online(false))
        assertEquals(Says.INTERNET, s.says)
        s.failed(); s.failed()
        assertNull(s.answered(200))
        assertEquals(Says.INTERNET, s.says)
        assertEquals(Back.INTERNET, s.online(true))
        assertEquals(Says.NOTHING, s.says)
    }

    @Test fun theFirstOnlineSaysNothing() = assertNull(s.online(true))

    @Test fun anotherPlaylistStartsClean() {
        down()
        s.switched()
        assertEquals(Says.NOTHING, s.says)
        s.failed()
        assertEquals(Says.NOTHING, s.says)
        s.online(false)
        s.switched()
        assertEquals(Says.INTERNET, s.says)
    }
}
