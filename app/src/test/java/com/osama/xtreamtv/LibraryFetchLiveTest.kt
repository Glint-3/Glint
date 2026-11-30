package com.osama.xtreamtv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * A real download from the laptop's library server (keeper/serve.py), only when asked:
 *   GLINT_LIBRARY_SERVER=http://127.0.0.1:8787/ GLINT_LIBRARY_CODE_FILE=.uitest/keeper/library-code.txt
 * With `serve.py --drop-every 3` some answers are cut half way: the download must still end whole and
 * checked (resume). Prints sizes and times only.
 */
class LibraryFetchLiveTest {
    @Test fun theWholeFirstDownloadArrivesCheckedEvenWhenAnswersAreCut() {
        val server = System.getenv("GLINT_LIBRARY_SERVER") ?: return
        val code = LibraryCode.normalize(File(System.getenv("GLINT_LIBRARY_CODE_FILE") ?: return).readText()) ?: return
        val dir = Files.createTempDirectory("library").toFile()
        try {
            val started = System.currentTimeMillis()
            val m = LibraryFetch.manifest(server, code)
            var files = 0
            LibraryFetch.download(server, code, m, dir, fileDone = { _, _ -> files++ })
            val ms = System.currentTimeMillis() - started
            assertEquals(m.firstDownload.size, files)
            for (p in m.firstDownload) {
                val f = File(dir, p)
                assertTrue(p, f.isFile && f.length() == m.sizes.getValue(p).first)
                assertEquals(p, m.sizes.getValue(p).second, LibraryFetch.sha256(f))
            }
            assertTrue(dir.walkBottomUp().none { it.name.endsWith(".part") })
            println("LibraryFetchLive: ${m.firstDownload.size} files, ${m.firstBytes / 1_048_576} MB in ${ms / 1000} s")
            // A second run finds everything whole and fetches nothing.
            val again = System.currentTimeMillis()
            LibraryFetch.download(server, code, m, dir)
            println("LibraryFetchLive: second run ${System.currentTimeMillis() - again} ms")
        } finally {
            dir.deleteRecursively()
        }
    }
}
