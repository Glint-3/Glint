package com.osama.xtreamtv

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** x1: GitHub's answer and the second source's copy are read the same way. */
@RunWith(RobolectricTestRunner::class)
class UpdatesTest {
    private fun answer(url: String) = JSONObject("""{"tag_name":"build-500","name":"Version 3.0.1 (build 500)",
        "body":"- Faster start\n- Cleaner names","assets":[{"name":"glint-3.0.1.apk","size":13000000,"browser_download_url":"$url"}]}""")

    @Test fun theSecondSourceIsReadLikeGitHub() {
        val r = Updates.parse(answer("https://glint-library.pages.dev/app/glint-3.0.1.apk"))!!
        assertEquals(500, r.build)
        assertEquals("3.0.1", r.version)
        assertEquals("https://glint-library.pages.dev/app/glint-3.0.1.apk", r.apkUrl)
        assertEquals(listOf("Faster start", "Cleaner names"), r.notes)
    }

    @Test fun aFileNotOverHttpsIsNeverOffered() {
        assertNull(Updates.parse(answer("http://glint-library.pages.dev/app/glint-3.0.1.apk")))
    }
}
