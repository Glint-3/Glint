package com.osama.xtreamtv

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat

/**
 * The update's three windows (approved 4 Dec, mock-ups storage v2): the offer with its size and room,
 * "Updating Glint" in three steps with Cancel, and "Not enough room" with one number and a bar.
 * Built on GlintWindow's card, so they look like every other Glint window.
 */
internal object UpdateWindows {
    private fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private const val MB = 1024L * 1024
    /** "46 MB"; from 1 GB up "2.6 GB" (a TV's free space). */
    fun mb(bytes: Long): String = if (bytes >= 1000 * MB) String.format(java.util.Locale.US, "%.1f GB", bytes / (1024.0 * MB)) else "${(bytes + MB / 2) / MB} MB"

    private fun text(a: Context, s: CharSequence, sp: Float, color: Int, font: Int = R.font.glint_sans_regular) = TextView(a).apply {
        text = s
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        typeface = ResourcesCompat.getFont(a, font)
        setTextColor(color)
        includeFontPadding = false
    }

    private fun LinearLayout.insertBeforePills(v: View, lp: LinearLayout.LayoutParams) = addView(v, (childCount - 1).coerceAtLeast(0), lp)

    /** 1. The offer: the size and whether there is room, before choosing. Later is highlighted first. */
    fun offer(a: Activity, title: String, message: String, apkBytes: Long, room: Boolean, notes: List<String> = emptyList(), onInstall: () -> Unit): Dialog {
        lateinit var d: Dialog
        val later = Glint.pill(a, "Later").apply { setOnClickListener { d.dismiss() } }
        val install = Glint.pill(a, "Install").apply { setOnClickListener { d.dismiss(); onInstall() } }
        val box = GlintWindow.card(a, 0, 0, title, message, listOf(later, install))
        val chips = LinearLayout(a).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            if (apkBytes > 0) addView(Glint.chip(a, "${mb(apkBytes)} download", R.drawable.ic_g_download), chipLp(a))
            addView(if (room) Glint.chip(a, "Room on this TV", R.drawable.ic_g_check, GlintInk.GOOD) else Glint.chip(a, "Glint will make room first", R.drawable.ic_g_info, GlintInk.WAIT), chipLp(a))
        }
        // w7: What's new in this version, a few short lines, before the size and room.
        if (notes.isNotEmpty()) {
            val list = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
            list.addView(text(a, "What's new", 13f, GlintInk.SUB))
            for (n in notes) list.addView(text(a, "·  $n", 14f, GlintInk.TEXT).apply { setPadding(0, a.dp(4), 0, 0) })
            box.insertBeforePills(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = a.dp(16) })
        }
        box.insertBeforePills(chips, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = a.dp(16); gravity = Gravity.CENTER_HORIZONTAL })
        d = GlintWindow.show(a, box)
        later.post { later.requestFocus() }
        return d
    }

    private fun chipLp(a: Context) = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = a.dp(4); rightMargin = a.dp(4) }

    /** 2. "Updating Glint": room, download, install; Cancel (and Back) stops it. */
    class Progress(val a: Activity, onCancel: () -> Unit) {
        private lateinit var d: Dialog
        private val steps = Array(3) { Step(a) }
        val meter = Meter(a)
        private val meterLine = text(a, "", 13f, GlintInk.SUB)

        init {
            val cancel = Glint.pill(a, "Cancel").apply { setOnClickListener { d.dismiss() } }
            val box = GlintWindow.card(a, 0, 0, "Updating Glint", null, listOf(cancel))
            val list = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
            steps.forEachIndexed { i, s ->
                list.addView(s.row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = if (i == 0) 0 else a.dp(14) })
                if (i == 1) {
                    s.under.addView(meter, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, a.dp(6)).apply { topMargin = a.dp(10) })
                    s.under.addView(meterLine, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = a.dp(8) })
                }
            }
            box.insertBeforePills(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = a.dp(20); leftMargin = a.dp(24); rightMargin = a.dp(24) })
            box.insertBeforePills(text(a, "Your playlists, My list and progress stay as they are.", 13f, GlintInk.SUB).apply { gravity = Gravity.CENTER },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = a.dp(18); gravity = Gravity.CENTER_HORIZONTAL })
            steps[0].set(State.NOW, "Making room", "Checking the space on this TV")
            steps[1].set(State.LATER, "Download", null)
            steps[2].set(State.LATER, "Install", "The TV will ask you to confirm")
            meter.visibility = View.GONE
            d = GlintWindow.show(a, box)
            d.setOnDismissListener { if (!finished) onCancel() }
            cancel.post { cancel.requestFocus() }
        }

        private var finished = false

        fun roomDone(cleared: Long, free: Long) = steps[0].set(State.DONE, if (cleared > 0) "Room made" else "Room checked",
            if (cleared > 0) "Cleared ${mb(cleared)} of spare copies, saved posters and old files" else "${mb(free)} free, enough for the update")

        fun downloading(done: Long, total: Long, secondsLeft: Int?) {
            meter.visibility = View.VISIBLE
            steps[1].set(State.NOW, "Downloading", null)
            if (total > 0) meter.set(done.toFloat() / total, 0f)
            meterLine.text = buildString {
                append(if (total > 0) "${done / MB} of ${mb(total)}" else "${mb(done)}")
                if (secondsLeft != null) append(" · " + if (secondsLeft < 60) "about $secondsLeft seconds left" else "about ${(secondsLeft + 30) / 60} min left")
            }
        }

        /** The download is in: the window closes without "cancelling" and the TV's installer takes over. */
        fun close() { finished = true; steps[1].set(State.DONE, "Downloaded", null); steps[2].set(State.NOW, "Install", "The TV will ask you to confirm"); d.dismiss() }

        /** Closed by Glint (not enough room, a failure): no "cancelled". */
        fun closeQuietly() { finished = true; if (d.isShowing) d.dismiss() }
    }

    enum class State { DONE, NOW, LATER }

    private class Step(a: Context) {
        val dot = ImageView(a)
        val title = text(a, "", 17f, GlintInk.TEXT)
        val sub = text(a, "", 13f, GlintInk.SUB)
        val under = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        val row = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(dot, LinearLayout.LayoutParams(a.dp(26), a.dp(26)).apply { rightMargin = a.dp(14) })
            addView(under, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            under.addView(title)
            under.addView(sub, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = a.dp(5) })
        }
        private val ctx = a

        fun set(state: State, t: String, s: String?) {
            title.text = t
            sub.text = s ?: ""
            sub.visibility = if (s == null) View.GONE else View.VISIBLE
            title.setTextColor(if (state == State.LATER) GlintInk.SUB else GlintInk.TEXT)
            val (symbol, ink, fill) = when (state) {
                State.DONE -> Triple(R.drawable.ic_g_check, GlintInk.GOOD, 0x2E6EBE8C)
                State.NOW -> Triple(R.drawable.ic_g_download, 0xFF141822.toInt(), GlintInk.TEXT)
                State.LATER -> Triple(R.drawable.ic_g_circle, 0x66FFFFFF, 0)
            }
            dot.setImageDrawable(ContextCompat.getDrawable(ctx, symbol)?.mutate()?.apply { setTint(ink) })
            val pad = if (state == State.LATER) 0 else ctx.dp(4)
            dot.setPadding(pad, pad, pad, pad)
            dot.background = if (fill == 0) null else GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(fill) }
        }
    }

    /** A thin rounded bar: [part] white, then [short] in amber stripes (room missing). */
    class Meter(a: Context) : View(a) {
        private var part = 0f
        private var short = 0f
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val r = RectF()
        fun set(part: Float, short: Float) { this.part = part.coerceIn(0f, 1f); this.short = short.coerceIn(0f, 1f - this.part); invalidate() }
        override fun onDraw(c: Canvas) {
            val h = height.toFloat(); val w = width.toFloat(); val rad = h / 2
            r.set(0f, 0f, w, h); p.color = 0x2EFFFFFF; c.drawRoundRect(r, rad, rad, p)
            if (short > 0f) {
                val x0 = w * part; val x1 = w * (part + short)
                c.save(); r.set(0f, 0f, x1, h); c.clipRect(x0, 0f, x1, h)
                p.color = 0x59E0A340; c.drawRoundRect(r, rad, rad, p)
                p.color = 0xB3E0A340.toInt(); p.strokeWidth = h * 0.45f
                var x = x0 - h
                while (x < x1 + h) { c.drawLine(x, h, x + h, 0f, p); x += h * 1.1f }
                c.restore()
            }
            if (part > 0f) { r.set(0f, 0f, maxOf(w * part, h), h); p.color = 0xFFD5DAE3.toInt(); c.drawRoundRect(r, rad, rad, p) }
        }
    }

    /**
     * 3. Not enough room: how much is missing as one number, a bar of free against needed, what Glint already did,
     * and Open TV storage first. Coming back from the TV's storage screen checks again by itself.
     */
    fun short(a: Activity, cleared: Long, free: () -> Long, need: Long, openStorage: () -> Unit, onRoom: () -> Unit, onTryAgain: () -> Unit): Dialog {
        lateinit var d: Dialog
        var opened = false
        val storage = Glint.pill(a, "Open TV storage").apply { setOnClickListener { opened = true; openStorage() } }
        val again = Glint.pill(a, "Try again").apply { setOnClickListener { d.dismiss(); onTryAgain() } }
        val later = Glint.pill(a, "Later").apply { setOnClickListener { d.dismiss() } }
        val what = (if (cleared > 0) "Glint already cleared ${mb(cleared)} of its own saved files. " else "") +
            "Remove an app you don't use, or clear another app's data, on the TV's storage screen."
        val box = GlintWindow.card(a, R.drawable.ic_g_warning, GlintWindow.AMBER, "Not enough room for the update", what, listOf(storage, again, later))
        val big = text(a, "", 30f, GlintWindow.AMBER, R.font.glint_sans_light)
        val meter = Meter(a)
        val left = text(a, "", 12f, GlintInk.SUB)
        val right = text(a, "The update needs ${mb(need)}", 12f, GlintInk.SUB)
        val block = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            addView(big)
            addView(meter, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, a.dp(10)).apply { topMargin = a.dp(12) })
            addView(LinearLayout(a).apply {
                addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(right)
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = a.dp(8) })
        }
        fun fill(f: Long) {
            big.text = "${mb((need - f).coerceAtLeast(0))} short"
            left.text = "${mb(f)} free"
            meter.set(f.toFloat() / need, 1f)
        }
        fill(free())
        // Under the title, above the words.
        box.addView(block, 2.coerceAtMost(box.childCount), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = a.dp(16); bottomMargin = a.dp(4); leftMargin = a.dp(24); rightMargin = a.dp(24) })
        d = GlintWindow.show(a, box)
        d.window?.decorView?.viewTreeObserver?.addOnWindowFocusChangeListener { has ->
            if (!has || !opened) return@addOnWindowFocusChangeListener
            opened = false
            val f = free()
            Diag.log("update", "back from the TV's storage: ${f / MB} MB free, needs ${need / MB} MB")
            if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintStorage", "back from the TV's storage: ${f / MB} MB free, needs ${need / MB} MB")
            if (f >= need) { d.dismiss(); onRoom() } else fill(f)
        }
        storage.post { storage.requestFocus() }
        return d
    }
}
