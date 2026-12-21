package com.osama.xtreamtv

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat

/**
 * What's new after an update (step 6, approved picture 6-4): shown once over Home after Glint is updated, only what
 * the family will notice (three lines at most), "Got it" highlighted and "All changes" beside it. A fresh install
 * shows nothing (it only notes the build). Never during the checks (they open Glint with glint_open_active).
 */
object WhatsNew {
    /** [build]: the first build that has it. Newest first. Plain words, what you will notice, never how it was made. */
    class Note(val build: Int, val symbol: Int, val title: String, val text: String)

    val NOTES = listOf(
        // (The released app counts from 1001; the lines below 1000 are the test builds'.)
        Note(1008, R.drawable.ic_g_speed, "New episodes, always there", "A series you have finished stays followed, and its card opens the version you watched last."),
        Note(1008, R.drawable.ic_g_download, "Updates find you", "A new Glint is offered when you open the app. No need to look for it."),
        Note(1008, R.drawable.ic_g_check, "Just open and watch", "The family library finishes in small steps, also while you watch."),
        Note(145, R.drawable.ic_g_speed, "Steadier on smaller TVs", "Big background work now waits its turn, so the remote always answers."),
        Note(142, R.drawable.ic_g_lock, "A PIN lock", "Lock Settings, playlist changes, one playlist or adult categories. Settings, Playlists and backup, Lock."),
        Note(142, R.drawable.ic_g_user, "New avatars", "Sixteen picture avatars for your playlists. Hold OK on a playlist, Change avatar."),
        Note(141, R.drawable.ic_g_check, "Undo", "Removed something from Continue watching by mistake? Undo shows for a few seconds."),
        Note(140, R.drawable.ic_g_clock, "Home opens faster", "About two seconds sooner on most TVs."),
        Note(138, R.drawable.ic_g_trophy, "See all, best rated first", "From Home's Top rated rows, the whole list by score."),
    )

    /** Set by the checks' start (glint_open_active): the window never covers a screen a check is reading. */
    @Volatile var underTest = false

    private fun store(c: Context) = c.applicationContext.getSharedPreferences("xtream", Context.MODE_PRIVATE)

    /** Called once Home is on screen. */
    fun maybeShow(a: Activity) {
        if (underTest || a.isFinishing) return
        val s = store(a)
        val now = BuildConfig.VERSION_CODE
        val seen = s.getInt("whats_new_seen", 0)
        if (seen >= now) return
        s.edit().putInt("whats_new_seen", now).apply()
        // A fresh install: nothing is "new" yet. A TV coming from a build before What's new has playlists already:
        // that is an update (30 Nov: the owner's TV took it for a fresh install and showed nothing).
        if (seen == 0 && Prefs(a).playlists().isEmpty()) return
        // The released app (app.glint.tv) is a new app: its first Home is always a fresh install, and the lines
        // above carry test-build numbers (review 10 Dec: every new TV would have opened on "What's new").
        // A line for a release carries that release's build number (1001 and up).
        if (seen == 0 && !BuildConfig.GLINT_TEST) return
        val fresh = NOTES.filter { it.build in (seen + 1)..now }.take(3)
        if (fresh.isEmpty()) return
        Diag.log("start", "what's new shown (from build $seen to $now, ${fresh.size} lines)")
        show(a, fresh, all = false)
    }

    private fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun show(a: Activity, notes: List<Note>, all: Boolean) {
        val d = Dialog(a)
        val box = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(a.dp(40), a.dp(34), a.dp(40), a.dp(30))
            background = GradientDrawable().apply { cornerRadius = a.dp(26).toFloat(); setColor(GlintInk.CARD); setStroke(1, 0x1FFFFFFF) }
        }
        val accent = a.themeColor(R.attr.appAccent)
        box.addView(TextView(a).apply {
            text = (if (all) "ALL CHANGES" else "UPDATED") + "  ·  " + Glint.version.uppercase()
            letterSpacing = 0.14f
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); setTextColor(accent)
            typeface = ResourcesCompat.getFont(a, R.font.glint_sans_regular)
        })
        box.addView(TextView(a).apply {
            text = "What's new"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f); setTextColor(GlintInk.TEXT)
            typeface = ResourcesCompat.getFont(a, R.font.glint_sans_light); setPadding(0, a.dp(4), 0, a.dp(14))
        })
        val list = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        for (n in notes) list.addView(line(a, n, accent))
        if (all) box.addView(ScrollView(a).apply { isVerticalScrollBarEnabled = false; addView(list) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, a.dp(300)))
        else box.addView(list)
        val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
        val got = Glint.pill(a, "Got it").apply { setOnClickListener { d.dismiss() } }
        row.addView(got)
        if (!all) row.addView(Glint.pill(a, "All changes").apply { setOnClickListener { d.dismiss(); show(a, NOTES, all = true) } },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = a.dp(12) })
        box.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = a.dp(18) })
        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        d.setContentView(box, ViewGroup.LayoutParams(a.dp(620), ViewGroup.LayoutParams.WRAP_CONTENT))
        d.window?.setBackgroundDrawable(ColorDrawable(0))
        d.window?.setDimAmount(0.6f)
        d.show()
        got.post { got.requestFocus() }
    }

    private fun line(a: Activity, n: Note, accent: Int): View = LinearLayout(a).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(0, a.dp(8), 0, a.dp(8))
        addView(ImageView(a).apply {
            setImageDrawable(ContextCompat.getDrawable(a, n.symbol)?.mutate()?.apply { setTint(accent) })
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(a.dp(10), a.dp(10), a.dp(10), a.dp(10))
            background = GradientDrawable().apply { cornerRadius = a.dp(12).toFloat(); setColor(accent and 0x00FFFFFF or 0x26000000) }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(a.dp(44), a.dp(44)).apply { rightMargin = a.dp(18); gravity = Gravity.TOP })
        addView(LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(a).apply {
                text = n.title; setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f); setTextColor(GlintInk.TEXT)
                typeface = ResourcesCompat.getFont(a, R.font.glint_sans_regular)
            })
            addView(TextView(a).apply {
                text = n.text; setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); setTextColor(GlintInk.SUB)
                typeface = ResourcesCompat.getFont(a, R.font.glint_sans_regular); setPadding(0, a.dp(3), 0, 0); setLineSpacing(0f, 1.25f)
            })
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    }
}
