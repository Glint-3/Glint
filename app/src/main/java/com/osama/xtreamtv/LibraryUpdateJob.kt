package com.osama.xtreamtv

import android.app.job.JobParameters
import android.app.job.JobService

/**
 * The daily library update while the TV sleeps (Android's job scheduler, once a day, any network; scheduled by
 * LibraryUpdate.init). The run is LibraryUpdate's own, on its own thread; a stop from the system ends it between
 * pieces and the job is tried again later.
 */
class LibraryUpdateJob : JobService() {
    @Volatile private var stopped = false

    override fun onStartJob(params: JobParameters): Boolean {
        stopped = false
        val app = applicationContext
        Thread({
            // A first library that was cut short is finished first (on its own thread; this one waits for it).
            runCatching { LibraryJob.finishForJob(app) { stopped } }
            val done = !stopped && runCatching { LibraryUpdate.run(app, "job") }.getOrDefault(false)
            jobFinished(params, false)
            if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintLibrary", "daily job ended, done=$done")
        }, "library-update-job").apply { isDaemon = true; priority = Thread.MIN_PRIORITY; start() }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        stopped = true
        LibraryUpdate.stop()
        return true
    }
}
