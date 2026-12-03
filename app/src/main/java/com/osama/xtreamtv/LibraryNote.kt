package com.osama.xtreamtv

import android.app.Activity
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.widget.TextViewCompat

/**
 * "Library ready" on Home (approved 25 Nov): a note pill at the top right that slides down a little and
 * fades in, stays 5 s and fades out (GlintMotion). It never takes the highlight or a key: the remote
 * goes on working on Home as usual. No sound.
 */
object LibraryNote {
    fun show(activity: Activity, films: Int) {
        val content = activity.findViewById<ViewGroup>(android.R.id.content) as? FrameLayout ?: return
        val d = activity.resources.displayMetrics.density
        val note = TextView(activity).apply {
            TextViewCompat.setTextAppearance(this, R.style.GText_Body)
            // Two lines, clear from the sofa (owner, 25 Nov): what happened, then the numbers.
            val first = "Library ready"
            val second = if (films > 0) TextRules.counted(films, "title") + " found  ·  details in Settings" else "Details in Settings"
            text = android.text.SpannableString(first + "\n" + second).apply {
                setSpan(android.text.style.RelativeSizeSpan(1.2f), 0, first.length, 0)
                setSpan(android.text.style.ForegroundColorSpan(0xFFB8C0D0.toInt()), first.length + 1, first.length + 1 + second.length, 0)
            }
            textSize = 14f
            setLineSpacing(4 * d, 1f)
            setTextColor(0xFFF2F4F8.toInt())
            gravity = Gravity.CENTER_VERTICAL
            // Two lines: a softly rounded panel of the same dark glass (a pill is for one line).
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 18 * d; setColor(activity.getColor(R.color.g_video_glass)); setStroke((1 * d).toInt(), activity.getColor(R.color.g_video_glass_edge))
            }
            compoundDrawablePadding = (14 * d).toInt()
            setPadding((18 * d).toInt(), (14 * d).toInt(), (24 * d).toInt(), (14 * d).toInt())
            Glint.setSymbol(this, R.drawable.ic_g_check, ColorStateList.valueOf(0xFF2EA062.toInt()))
            isFocusable = false
            isClickable = false
            importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_YES
            alpha = 0f
            translationY = -GlintMotion.NOTE_SLIDE_DP * d
            translationZ = 64 * d   // above the ambient picture frame too
        }
        content.addView(note, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
            topMargin = topFor(content, d); rightMargin = (38 * d).toInt()
        })
        keepClear(content, note, d)
        note.animate().alpha(1f).translationY(0f).setDuration(GlintMotion.NOTE_IN).setInterpolator(GlintMotion.SOFT).withEndAction {
            note.postDelayed({
                note.animate().alpha(0f).setDuration(GlintMotion.NOTE_OUT).withEndAction { content.removeView(note) }.start()
            }, GlintMotion.NOTE_STAY)
        }.start()
        Diag.log("library", "library ready note shown")
        if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintLibrary", "library ready note shown")
    }

    /**
     * Where a note sits from the top: under Home's top row, or under the ambient frame's clock and date while the frame
     * is up (emulator check 28 Nov: the note lay over the clock). Plain enough to follow the clock's night drift.
     */
    private fun topFor(content: ViewGroup, d: Float): Int {
        val home = (64 * d).toInt()
        val clock = content.findViewWithTag<android.view.View>("clock") ?: return home
        val frame = clock.parent as? android.view.View ?: return home
        if (!clock.isShown || frame.alpha < 0.05f || clock.height == 0) return home
        val c = IntArray(2); val o = IntArray(2)
        clock.getLocationInWindow(c); content.getLocationInWindow(o)
        return maxOf(home, c[1] - o[1] + clock.height + (16 * d).toInt())
    }

    /** Keeps [note] clear of the clock while it is on screen: looked at once a second (no work per frame). */
    private fun keepClear(content: ViewGroup, note: android.view.View, d: Float) {
        val look = object : Runnable {
            override fun run() {
                if (!note.isAttachedToWindow) return
                val lp = note.layoutParams as? FrameLayout.LayoutParams ?: return
                val top = topFor(content, d)
                if (lp.topMargin != top) { lp.topMargin = top; note.layoutParams = lp }
                note.postDelayed(this, 1_000)
            }
        }
        note.post(look)
    }

    // ---- "Family library · carrying on" (owner, 28 Nov): a stopped first download carrying on by itself behind Home ----

    @Volatile private var following = false
    @Volatile private var watching = false
    /** Home while it is on screen (TV run 2, build 91: the note was armed a minute after Home had opened, so a
     *  "resumed" event never came; Home is now known from the app's start). */
    private var home: java.lang.ref.WeakReference<Activity>? = null
    private var noteView: android.view.View? = null
    private var lineView: TextView? = null
    private var fillView: android.view.View? = null
    private var watcher: ((LibraryJob.State) -> Unit)? = null

    /** From the app's start (LibraryUpdate.init): which Home is on screen, so the note can go up at any time. */
    fun init(app: android.app.Application) {
        if (watching) return
        watching = true
        app.registerActivityLifecycleCallbacks(object : android.app.Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(a: Activity) {
                if (a !is HomeActivity) return
                home = java.lang.ref.WeakReference(a)
                if (following && working(LibraryJob.state)) attach(a)
            }
            override fun onActivityPaused(a: Activity) { if (a is HomeActivity) { home = null; detach() } }
            override fun onActivityCreated(a: Activity, b: android.os.Bundle?) {}
            override fun onActivityStarted(a: Activity) {}
            override fun onActivityStopped(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: android.os.Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
    }

    /** Shows the note on Home while the library job carries on after a stop (armed by LibraryJob.resume). */
    fun followOnHome(app: android.app.Application) {
        init(app)
        following = true
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            val h = home?.get()
            if (h != null && !h.isFinishing && noteView == null) attach(h)
        }
    }

    /** On its way: carrying on starts with the code checked again (emulator check 28 Nov: the note took "checking"
     *  for "done" and went away the moment it came up), then the download and the taking in. Plain. */
    fun working(s: LibraryJob.State) = s.step == LibraryJob.Step.CHECKING || s.step == LibraryJob.Step.FOUND ||
        s.step == LibraryJob.Step.DOWNLOADING || s.step == LibraryJob.Step.TAKING_IN

    /** The same words as the library page (one place). Plain. */
    fun lineFor(s: LibraryJob.State): String = when {
        s.step == LibraryJob.Step.CHECKING -> "Checking the code"
        // the same numbers as the page: whole MB, the first never above the second
        (s.step == LibraryJob.Step.DOWNLOADING || s.step == LibraryJob.Step.FOUND) && s.bytesAll > 0 ->
            "Downloading · %d of %d MB".format((s.bytesDone.coerceIn(0, s.bytesAll) + 524_288) / 1_048_576, (s.bytesAll + 524_288) / 1_048_576)
        s.step == LibraryJob.Step.DOWNLOADING || s.step == LibraryJob.Step.FOUND -> "Downloading"
        // Owner, 28 Nov (build 92 showed "25,000 of 23,019"): both numbers in one unit, the first never above the second.
        s.stage == "keys" && s.prepAll > 0 -> "Reading your playlist · %,d of %,d titles".format(s.prepDone.coerceIn(0, s.prepAll), s.prepAll)
        s.stage == "write" && s.prepAll > 0 -> "Adding posters, scores and details · %,d of %,d titles".format(s.prepDone.coerceIn(0, s.prepAll), s.prepAll)
        // the finishing step counts name matches, not titles: a share, so it never reads against the titles count
        s.stage == "clues" && s.prepAll > 0 -> "Finishing · %d%%".format((s.prepDone.toLong() * 100 / s.prepAll).toInt().coerceIn(0, 99))
        // before the playlist is read (the undo copy): the page's step name, not "Matching" (emulator check 28 Nov)
        s.step == LibraryJob.Step.TAKING_IN && s.stage.isEmpty() -> "Getting your titles ready"
        else -> "Matching with the family library"
    }

    private fun attach(activity: Activity) {
        detach()
        val content = activity.findViewById<ViewGroup>(android.R.id.content) as? FrameLayout ?: return
        val d = activity.resources.displayMetrics.density
        val box = android.widget.LinearLayout(activity).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 18 * d; setColor(activity.getColor(R.color.g_video_glass)); setStroke((1 * d).toInt(), activity.getColor(R.color.g_video_glass_edge))
            }
            setPadding((18 * d).toInt(), (12 * d).toInt(), (18 * d).toInt(), (12 * d).toInt())
            isFocusable = false; isClickable = false
            alpha = 0f; translationY = -GlintMotion.NOTE_SLIDE_DP * d
            // Above Home and above its ambient picture frame when it takes over (owner, 28 Nov: the moment someone looks).
            translationZ = 64 * d
        }
        box.addView(TextView(activity).apply { TextViewCompat.setTextAppearance(this, R.style.GText_Body); text = "Family library · carrying on"; textSize = 15f; setTextColor(0xFFF2F4F8.toInt()) })
        val track = FrameLayout(activity).apply { background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = 2 * d; setColor(0x26FFFFFF) } }
        val fill = android.view.View(activity).apply { background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = 2 * d; setColor(0xFFF2F4F8.toInt()) } }
        track.addView(fill, FrameLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT))
        box.addView(track, android.widget.LinearLayout.LayoutParams((240 * d).toInt(), (3 * d).toInt()).apply { topMargin = (8 * d).toInt() })
        val line = TextView(activity).apply { TextViewCompat.setTextAppearance(this, R.style.GText_Body); textSize = 13f; setTextColor(0xFFB8C0D0.toInt()) }
        box.addView(line, android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = (6 * d).toInt() })
        content.addView(box, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
            topMargin = topFor(content, d); rightMargin = (38 * d).toInt()
        })
        keepClear(content, box, d)
        box.animate().alpha(1f).translationY(0f).setDuration(GlintMotion.NOTE_IN).setInterpolator(GlintMotion.SOFT).start()
        noteView = box; lineView = line; fillView = fill
        // Done behind Home: the note gives way to "Library ready" (approved picture, 28 Nov); a problem just ends it
        // (the library page says what went wrong when it is opened).
        val w: (LibraryJob.State) -> Unit = { s ->
            if (working(s)) update(s, track.width)
            else {
                following = false; detach()
                if (s.step == LibraryJob.Step.READY && !activity.isFinishing) show(activity, s.films)
            }
        }
        watcher = w
        LibraryJob.watchers.add(w)
        update(LibraryJob.state, 0)
        Diag.log("library", "carrying-on note shown")
    }

    private fun update(s: LibraryJob.State, width: Int) {
        lineView?.text = lineFor(s)
        val share = if (s.prepAll > 0) (s.prepDone.toFloat() / s.prepAll).coerceIn(0f, 1f) else if (s.bytesAll > 0) (s.bytesDone.toFloat() / s.bytesAll).coerceIn(0f, 1f) else 0f
        fillView?.let { f -> val lp = f.layoutParams as FrameLayout.LayoutParams; lp.width = (width * share).toInt(); f.layoutParams = lp }
    }

    private fun detach() {
        watcher?.let { LibraryJob.watchers.remove(it) }; watcher = null
        val v = noteView ?: return
        noteView = null; lineView = null; fillView = null
        v.animate().alpha(0f).setDuration(GlintMotion.NOTE_OUT).withEndAction { (v.parent as? ViewGroup)?.removeView(v) }.start()
    }
}
