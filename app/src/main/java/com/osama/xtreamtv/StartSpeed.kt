package com.osama.xtreamtv

import android.app.Application
import android.content.Context

/**
 * Faster start (Foundations fd16).
 *
 * The app ships a start-up profile (app/src/main/baseline-prof.txt, made by
 * scripts/make_profile.py): the code used to start and to show Home, which the TV then prepares
 * ahead of time instead of while starting. androidx.profileinstaller hands it to the TV on a
 * sideloaded install too; the TV prepares it later, when it is idle (it can take a day).
 *
 * [check] writes one "start" line to the diagnostics when that state changes (once per version
 * and state, not at every start), so the report shows whether the TV has used the profile yet.
 * The start time itself is already in the report: "start: Home shown N s after the app started"
 * (Diag), and the "GlintSpeed: home …" log line (HomeActivity) for the parts of Home.
 */
object StartSpeed {

    /** When the app object was made (elapsed realtime): the start on TVs older than Android 7. */
    @Volatile private var appCreatedAt = 0L

    /** Called first thing in XtreamApp.onCreate. */
    fun appCreated() { appCreatedAt = android.os.SystemClock.elapsedRealtime() }

    /**
     * Milliseconds since the app's process started (fd9 log points: "GlintSpeed: start …").
     * Android 7 and newer know when the process began; older ones count from the app object.
     */
    fun sinceStart(): Long {
        val now = android.os.SystemClock.elapsedRealtime()
        val began = if (android.os.Build.VERSION.SDK_INT >= 24) android.os.Process.getStartElapsedRealtime() else appCreatedAt
        return if (began > 0) now - began else -1
    }

    /** One "GlintSpeed: start <step> at <ms>" line: the steps of a start on one time line (START-SPEED.md). */
    fun mark(step: String) {
        android.util.Log.i("GlintSpeed", "start $step at ${sinceStart()} ms")
    }

    fun check(app: Application) {
        // Half a minute after the start: nothing here may slow it down.
        Jobs.submit("start profile check", Jobs.Priority.REST, retries = 0, afterMs = 30_000) {
            val status = androidx.profileinstaller.ProfileVerifier.getCompilationStatusAsync().get()
            val state = when {
                status.isCompiledWithProfile -> "prepared by the TV (in use)"
                status.hasProfileEnqueuedForCompilation() -> "installed, waiting for the TV to prepare it"
                else -> "not installed (code ${status.profileInstallResultCode})"
            }
            val sp = app.getSharedPreferences("start_speed", Context.MODE_PRIVATE)
            val key = "${BuildConfig.VERSION_CODE}:$state"
            if (sp.getString("last", null) != key) {
                sp.edit().putString("last", key).apply()
                Diag.log("start", "start-up profile: $state")
            }
        }
    }
}
