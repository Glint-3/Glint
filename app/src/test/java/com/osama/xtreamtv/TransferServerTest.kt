package com.osama.xtreamtv

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.Socket
import java.net.URL

/** fd26 (9 Dec): the small Wi-Fi server reads nothing big before it knows the request is for it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class TransferServerTest {
    private val port = ServerSocket(0).use { it.localPort }
    private var server: Transfer.Server? = null
    @After fun stop() { server?.stop() }

    private fun start(spool: java.io.File? = null, bodyTo: (String) -> Boolean = { true }, handle: (Transfer.Request) -> Transfer.Reply): Transfer.Server =
        Transfer.Server(port, listOf("open1"), spool, bodyTo, handle).also { server = it; assertTrue(it.start()) }

    private fun ask(path: String, body: ByteArray? = null): String? = runCatching {
        val c = URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection
        c.connectTimeout = 2000; c.readTimeout = 4000
        if (body != null) { c.requestMethod = "POST"; c.doOutput = true; c.outputStream.use { it.write(body) } }
        c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
    }.getOrNull()

    @Test fun answersOnlyAtItsAddress() {
        start { r -> Transfer.Reply("hi ${r.path} ${r.token}") }
        assertEquals("hi /hello open1", ask("/p/open1/hello"))
        assertTrue(ask("/p/other/hello").orEmpty().contains("isn't open"))
    }

    @Test fun manyWrongAddressesCloseIt() {
        val s = start { Transfer.Reply("ok") }
        repeat(41) { ask("/p/guess$it/hello") }
        assertFalse(s.running)
    }

    @Test fun aBigBodyIsNeverTakenIntoMemory() {
        var called = false
        start { called = true; Transfer.Reply("ok") }
        // Says 30 MB, sends a little: the server closes without reading or answering.
        val answer = runCatching {
            Socket("127.0.0.1", port).use { s ->
                s.soTimeout = 4000
                s.getOutputStream().write("POST /p/open1/send HTTP/1.0\r\nContent-Length: 31457280\r\n\r\nabc".toByteArray())
                s.getInputStream().readBytes().toString(Charsets.UTF_8)
            }
        }.getOrNull()
        assertTrue("got: $answer", answer.isNullOrEmpty())
        assertFalse(called)
    }

    @Test fun aFileGoesOnlyWhereItIsAllowed() {
        val spool = java.io.File.createTempFile("spool", ".bin").apply { delete() }
        var got: java.io.File? = null
        start(spool, bodyTo = { it == "/send/ok" }) { r -> got = r.file; Transfer.Reply("done") }
        assertEquals("done", ask("/p/open1/send/ok", ByteArray(1000) { 7 }))
        assertEquals(1000L, got?.length())
        got = null
        spool.delete()
        assertEquals("done", ask("/p/open1/send/other", ByteArray(1000) { 7 }))
        assertNull(got)
        assertFalse(spool.exists())
    }
}
