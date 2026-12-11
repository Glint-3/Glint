package com.osama.xtreamtv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The library's extra trust (LibraryTrust): Let's Encrypt's four public roots load and are accepted issuers. */
class LibraryTrustTest {
    @Test fun theFourLetsEncryptRootsAreCarried() {
        assertEquals(4, LibraryTrust.rootCount())
        val names = LibraryTrust.trust.acceptedIssuers.map { it.subjectX500Principal.name }
        for (cn in listOf("CN=ISRG Root X1", "CN=ISRG Root X2", "CN=Root YE", "CN=Root YR")) {
            assertTrue("$cn is carried", names.any { it.contains(cn) })
        }
    }

    @Test fun theRootsAreValidForYears() {
        val soon = java.util.Date(System.currentTimeMillis() + 5L * 365 * 86_400_000)
        val ours = LibraryTrust.trust.acceptedIssuers.filter { it.subjectX500Principal.name.let { n -> n.contains("ISRG") } }
        assertTrue(ours.size >= 4)
        assertTrue(ours.all { it.notAfter.after(soon) })
    }
}
