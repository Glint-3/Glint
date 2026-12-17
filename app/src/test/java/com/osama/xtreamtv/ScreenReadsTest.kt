package com.osama.xtreamtv

import org.junit.Assert.assertEquals
import org.junit.Test

class ScreenReadsTest {
    private fun at(c: String, m: String, line: Int) = StackTraceElement(c, m, "File.kt", line)

    @Test
    fun namesTheAppsOwnLinesNearestFirst() {
        val stack = arrayOf(
            at("android.os.StrictMode\$AndroidBlockGuardPolicy", "onReadFromDisk", 1),
            at("android.database.sqlite.SQLiteDatabase", "rawQuery", 2),
            at("com.osama.xtreamtv.RatingsDb", "loadOne", 900),
            at("com.osama.xtreamtv.Ratings", "entry", 531),
            at("com.osama.xtreamtv.ItemAdapter\$bind\$1", "invoke", 1700),
            at("android.os.Handler", "dispatchMessage", 3),
        )
        assertEquals("RatingsDb.loadOne:900 < Ratings.entry:531 < ItemAdapter.invoke:1700", ScreenReads.place(stack))
    }

    @Test
    fun aPlaceOutsideTheAppIsSaidSo() {
        val stack = arrayOf(
            at("android.os.StrictMode\$AndroidBlockGuardPolicy", "onReadFromDisk", 1),
            at("android.app.SharedPreferencesImpl", "awaitLoadedLocked", 2),
        )
        assertEquals("(not Glint's own) SharedPreferencesImpl.awaitLoadedLocked", ScreenReads.place(stack))
    }
}
