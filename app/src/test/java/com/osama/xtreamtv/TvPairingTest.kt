package com.osama.xtreamtv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger

/** fd26 (9 Dec): two TVs agree on a secret from the 6-digit code, and nothing they send gives the code away. */
class TvPairingTest {

    @Test fun theSameCodeGivesBothTvsTheSameSecret() {
        val tv = TvPairing.Party(receiver = true, kind = "b", code = "482913")
        val sender = TvPairing.Party(receiver = false, kind = "b", code = "482913")
        val a = tv.keys(sender.message, "nonce1")!!
        val b = sender.keys(tv.message, "nonce1")!!
        assertTrue(TvPairing.same(a.senderProof, b.senderProof))
        assertTrue(TvPairing.same(a.receiverProof, b.receiverProof))
        assertEquals(a.fileSecret, b.fileSecret)
        // The file's lock keeps every character of it (the send lock keeps digits only).
        assertTrue(a.fileSecret.length > 60 && a.fileSecret.all { it.isDigit() })
    }

    @Test fun aWrongCodeGetsNothing() {
        val tv = TvPairing.Party(receiver = true, kind = "b", code = "482913")
        val guess = TvPairing.Party(receiver = false, kind = "b", code = "482914")
        val a = tv.keys(guess.message, "n")!!
        val b = guess.keys(tv.message, "n")!!
        assertFalse(TvPairing.same(a.senderProof, b.senderProof))
        assertNotEquals(a.fileSecret, b.fileSecret)
    }

    @Test fun aBackupCodeIsNotALibraryCode() {
        val tv = TvPairing.Party(receiver = true, kind = "l", code = "482913")
        val sender = TvPairing.Party(receiver = false, kind = "b", code = "482913")
        assertNotEquals(tv.keys(sender.message, "n")!!.fileSecret, sender.keys(tv.message, "n")!!.fileSecret)
    }

    @Test fun whatTravelsIsNewEachTime() {
        // The same code never sends the same number twice (nothing to match against a list of codes).
        val one = TvPairing.Party(receiver = true, kind = "b", code = "111111").message
        val two = TvPairing.Party(receiver = true, kind = "b", code = "111111").message
        assertNotEquals(one, two)
    }

    @Test fun numbersThatWouldGiveTheSecretAwayAreRefused() {
        val tv = TvPairing.Party(receiver = true, kind = "b", code = "482913")
        for (bad in listOf(BigInteger.ZERO, BigInteger.ONE, BigInteger.valueOf(-1))) assertNull(tv.keys(bad, "n"))
        assertNull(TvPairing.parse("zz"))
        assertNull(TvPairing.parse("1"))
        assertTrue(TvPairing.parse(tv.message.toString(16)) != null)
    }
}
