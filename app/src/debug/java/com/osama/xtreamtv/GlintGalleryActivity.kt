package com.osama.xtreamtv

import android.content.Context
import android.os.Bundle
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

/**
 * Debug builds only: every shared piece of the Glint design on one screen (text sizes, pills,
 * chips, score chips, symbols, loading shapes), and the trailer trial.
 *
 *   adb shell am start -n <app id>/com.osama.xtreamtv.GlintGalleryActivity
 *   ... --es page symbols          only the symbols, large
 *   ... --es yt <YouTube id>       trailer trial (add --ez sound true for a watched trailer)
 *
 * The trial writes what happened to the log under "TrailerTrial".
 */
class GlintGalleryActivity : AppCompatActivity() {

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(Look.wrap(newBase))

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun text(value: String, style: Int) = TextView(this).apply {
        text = value
        androidx.core.widget.TextViewCompat.setTextAppearance(this, style)
        includeFontPadding = false
    }

    private fun row(vararg views: View) = FlowRow(this).apply {
        for (v in views) addView(v, ViewGroup.MarginLayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(8); bottomMargin = dp(8) })
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Appearance.apply(this)
        val yt = intent.getStringExtra("yt")
        when {
            yt != null -> trailerTrial(yt, intent.getBooleanExtra("sound", false))
            intent.getStringExtra("page") == "symbols" -> setContentView(page { symbols(it, 44) })
            else -> setContentView(page { pieces(it) })
        }
    }

    private fun page(fill: (LinearLayout) -> Unit): View {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val edge = resources.getDimensionPixelSize(R.dimen.g_edge)
            setPadding(edge, dp(32), edge, dp(32))
        }
        fill(column)
        return ScrollView(this).apply {
            val tv = TypedValue()
            if (theme.resolveAttribute(R.attr.appBackground, tv, true)) setBackgroundResource(tv.resourceId)
            addView(column)
        }
    }

    private fun gap(column: LinearLayout, v: View, top: Int = 16) =
        column.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(top) })

    private fun pieces(column: LinearLayout) {
        column.addView(ImageView(this).apply { setImageResource(R.drawable.glint_wordmark); adjustViewBounds = true }, LinearLayout.LayoutParams(dp(150), ViewGroup.LayoutParams.WRAP_CONTENT))
        gap(column, text("Display 40 · The Return of the King", R.style.GText_Display))
        gap(column, text("Title 24 · Continue watching · أفلام عربية جديدة", R.style.GText_Title), 8)
        gap(column, text("Body 16 · A linguist is recruited to talk with visitors who land in twelve places. ولاد رزق ٣: القاضية", R.style.GText_Body), 8)
        gap(column, text("Label 13 · Because you watched Dune · 48 min left", R.style.GText_Label), 8)

        gap(column, text("Pills", R.style.GText_Label), 24)
        gap(
            column,
            row(
                Glint.pill(this, "Play", R.drawable.ic_g_play_fill, main = true),
                Glint.pill(this, "Trailer", R.drawable.ic_g_trailer),
                Glint.pill(this, "Favourite", R.drawable.ic_g_heart),
                Glint.pill(this, "More", R.drawable.ic_g_more),
                Glint.pill(this, "Details"),
                Glint.symbolPill(this, R.drawable.ic_g_search, "Search"),
                Glint.symbolPill(this, R.drawable.ic_g_settings, "Settings"),
            ),
            8,
        )
        gap(column, text("Pills over video", R.style.GText_Label), 16)
        val video = row(
            Glint.symbolPill(this, R.drawable.ic_g_back10, "Back 10 seconds", on = Glint.On.VIDEO),
            Glint.symbolPill(this, R.drawable.ic_g_pause, "Pause", main = true),
            Glint.symbolPill(this, R.drawable.ic_g_forward10, "Forward 10 seconds", on = Glint.On.VIDEO),
            Glint.pill(this, "Subtitles", R.drawable.ic_g_subtitles, on = Glint.On.VIDEO),
            Glint.pill(this, "Audio", R.drawable.ic_g_audio, on = Glint.On.VIDEO),
            Glint.pill(this, "+30 s", on = Glint.On.VIDEO),
        )
        // A bright scene, to judge the dark glass against.
        val scene = FrameLayout(this).apply {
            setBackgroundColor(0xFFE9EEF4.toInt())
            setPadding(dp(16), dp(16), dp(16), dp(8))
            addView(video)
        }
        gap(column, scene, 8)

        gap(column, text("Chips", R.style.GText_Label), 24)
        gap(
            column,
            row(
                Glint.imdbChip(this, "7.9"), Glint.tmdbChip(this, "7.6"),
                Glint.tomatoChip(this, 94), Glint.tomatoChip(this, 97, certified = true), Glint.tomatoChip(this, 38),
                Glint.chip(this, "4K", bright = true), Glint.chip(this, "HDR"), Glint.chip(this, "Movie", bright = true),
                Glint.chip(this, "Sci-fi"), Glint.chip(this, "2016"), Glint.chip(this, "1h 56m"), Glint.chip(this, "PG-13"),
            ),
            8,
        )
        gap(column, row(Glint.awardChip(this, "Winner of 7 Oscars · Best Picture")), 8)

        gap(column, text("Loading shapes", R.style.GText_Label), 24)
        val shapes = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        repeat(6) {
            shapes.addView(View(this).also(Glint::skeleton), LinearLayout.LayoutParams(dp(92), dp(138)).apply { rightMargin = dp(16) })
        }
        gap(column, shapes, 8)

        gap(column, text("Symbols", R.style.GText_Label), 24)
        symbols(column, 26)
    }

    /** Every ic_g_ symbol with its name under it. */
    private fun symbols(column: LinearLayout, sizeDp: Int) {
        val names = R.drawable::class.java.fields.map { it.name }.filter { it.startsWith("ic_g_") }.sorted()
        val flow = FlowRow(this)
        for (name in names) {
            val id = resources.getIdentifier(name, "drawable", packageName)
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                addView(ImageView(this@GlintGalleryActivity).apply {
                    setImageResource(id)
                    setColorFilter(ContextCompat.getColor(context, android.R.color.white))
                }, LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)))
                addView(text(name.removePrefix("ic_g_"), R.style.GText_Label).apply { textSize = 10f; gravity = Gravity.CENTER })
            }
            flow.addView(cell, ViewGroup.MarginLayoutParams(dp(sizeDp + 46), ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(14) })
        }
        gap(column, flow, 8)
    }

    private var trailer: TrailerView? = null

    /** The trailer in the middle of a dark screen, as a pressed trailer will sit; results go to the log. */
    private fun trailerTrial(value: String, sound: Boolean) {
        val id = TrailerView.youtubeId(value)
        val status = text("Starting…", R.style.GText_Body)
        val view = TrailerView(this)
        trailer = view
        val root = FrameLayout(this).apply {
            setBackgroundColor(ContextCompat.getColor(context, R.color.g_near_black))
            val w = (resources.displayMetrics.widthPixels * 0.58f).toInt()
            addView(view, FrameLayout.LayoutParams(w, w * 9 / 16, Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(48) })
            addView(status, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(40) })
        }
        setContentView(root)
        if (id == null) {
            status.text = "Not a YouTube id"
            return
        }
        val began = android.os.SystemClock.uptimeMillis()
        fun note(what: String) {
            val line = "$what after ${android.os.SystemClock.uptimeMillis() - began} ms (${if (sound) "watched, with sound" else "preview, muted"})"
            Log.i("TrailerTrial", "$id: $line")
            status.text = line
        }
        view.play(id, muted = !sound, listener = object : TrailerView.Listener {
            override fun onPlaying() = note("playing")
            override fun onEnded() = note("ended")
            override fun onFailed(reason: String) = note("failed: $reason")
        })
    }

    override fun onStop() {
        trailer?.stop()
        super.onStop()
    }
}
