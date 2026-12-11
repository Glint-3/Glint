package com.osama.xtreamtv

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The library's signature (keeper/sign.py, LibraryFetch.signedByKeeper). The test key below is NOT the
 * keeper's key: a pair made only for this test (openssl ecparam -name prime256v1), and a manifest it signed.
 */
class LibrarySignatureTest {
    private val testPublic = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEXvdgvKXevK/kL27OkGF0vGJ9xwcmZ9PdpUIhj71FGWF4bX3Cw3scYc04M1cyw+kPaFkR66FK3KnST+r5WNjE0A=="
    private val manifest = "{\"format\": 1, \"version\": 4}".toByteArray(Charsets.UTF_8)
    private val signature = okio.ByteString.Companion.run { "MEUCIQC0uHaTBsHM5+bNGNG4yj5JvuK4Ymrr4b4jdfxhctVA+AIgThiDgIcw7RUmNxeBr2lIZwfH4ylpp6shV1wYEy5fDK4=".decodeBase64() }!!.toByteArray()

    @Test fun aManifestSignedByTheKeyIsTaken() {
        assertTrue(LibraryFetch.signedByKeeper(manifest, signature, listOf(testPublic)))
        // A list: any one of the app's keys will do (a new key ships before the keeper switches to it).
        assertTrue(LibraryFetch.signedByKeeper(manifest, signature, LibraryFetch.PUBLIC_KEYS + testPublic))
    }

    @Test fun anOlderLibraryFromTheSameFolderIsRefused() {
        assertTrue(LibraryFetch.olderThanTaken(3, "labc", 4, "labc"))
        assertFalse(LibraryFetch.olderThanTaken(4, "labc", 4, "labc"))      // the same one again: fine
        assertFalse(LibraryFetch.olderThanTaken(5, "labc", 4, "labc"))
        assertFalse(LibraryFetch.olderThanTaken(1, "lxyz", 4, "labc"))      // another family's library
        assertFalse(LibraryFetch.olderThanTaken(1, "labc", 0, null))        // nothing taken in yet
    }

    @Test fun aChangedManifestIsRefused() {
        assertFalse(LibraryFetch.signedByKeeper("{\"format\": 1, \"version\": 5}".toByteArray(Charsets.UTF_8), signature, listOf(testPublic)))
    }

    @Test fun anotherKeysSignatureIsRefused() {
        assertFalse(LibraryFetch.signedByKeeper(manifest, signature))   // the keeper's real key did not sign this
    }

    @Test fun noOrBrokenSignatureIsRefused() {
        assertFalse(LibraryFetch.signedByKeeper(manifest, ByteArray(0), listOf(testPublic)))
        assertFalse(LibraryFetch.signedByKeeper(manifest, signature.copyOf().also { it[10] = (it[10] + 1).toByte() }, listOf(testPublic)))
        assertFalse(LibraryFetch.signedByKeeper(manifest, signature, listOf("not a key")))
    }
}
