package com.osama.xtreamtv

import org.junit.Assert.*
import org.junit.Test

/** The playlist fingerprint (fd31): the same on every TV, nothing readable in it. */
class FingerprintTest {
    private fun p(base: String = "http://example.test", user: String = "a", id: String = "1", name: String = "One", pass: String = "x") = Playlist(id, name, base, user, pass)

    @Test fun sameAccountOnEveryTv() {
        val f = Library.fingerprint(p())
        assertEquals(f, Library.fingerprint(p(base = " HTTP://Example.TEST/ ")))
        assertEquals(f, Library.fingerprint(p(id = "9", name = "Two", pass = "changed")))
    }

    @Test fun anotherAccountIsAnother() {
        assertNotEquals(Library.fingerprint(p()), Library.fingerprint(p(user = "b")))
        assertNotEquals(Library.fingerprint(p()), Library.fingerprint(p(user = "A")))
        assertNotEquals(Library.fingerprint(p()), Library.fingerprint(p(base = "http://other.test")))
    }

    @Test fun nothingReadable() {
        val f = Library.fingerprint(p(user = "someone"))
        assertEquals(23, f.length)
        assertFalse(f.contains("someone") || f.contains("example"))
    }
}
