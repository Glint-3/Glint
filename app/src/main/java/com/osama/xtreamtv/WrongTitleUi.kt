package com.osama.xtreamtv

import android.app.Activity
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleCoroutineScope
import coil.load
import kotlinx.coroutines.launch

/**
 * "Which title is this?" (package 2, item 5, approved 2026-11-12): up to five titles TMDB finds for
 * this name, each with its poster, year, kind, genres and TMDB score; the one used now and the first
 * match (to go back to) are marked. "Search by name" searches other words; "None of these" shows no
 * scores. The choice is the owner's: it is saved and never changed by the fill or a refresh.
 */
object WrongTitleUi {

    fun show(
        a: Activity, scope: LifecycleCoroutineScope, type: ContentType, id: String, name: String,
        onChosen: (String) -> Unit, onNone: () -> Unit,
    ) {
        fun dp(v: Int) = (v * a.resources.displayMetrics.density).toInt()
        val box = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(28), dp(22), dp(28), dp(20))
            background = GradientDrawable().apply {
                // w7: the Glint window's card.
                cornerRadius = dp(24).toFloat()
                // Solid: this window has no dimmed screen behind it, and the page's words showed through.
                setColor(0xFF141822.toInt())
                setStroke(1, 0x1FFFFFFF)
            }
        }
        val popup = PopupWindow(box, (a.resources.displayMetrics.widthPixels * 0.5f).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT, true)
        box.addView(TextView(a).apply {
            text = "Which title is this?"
            textSize = 22f
            typeface = androidx.core.content.res.ResourcesCompat.getFont(a, R.font.glint_sans_light)
            setTextColor(GlintInk.TEXT)
        })
        box.addView(TextView(a).apply {
            text = "${Versions.clean(name)} · the scores shown belong to the title you choose"
            textSize = 14f
            typeface = androidx.core.content.res.ResourcesCompat.getFont(a, R.font.glint_sans_regular)
            setTextColor(GlintInk.SUB)
            setPadding(0, dp(4), 0, dp(12))
        })
        val list = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        box.addView(list)
        val status = TextView(a).apply { text = "Looking…"; textSize = 15f; typeface = androidx.core.content.res.ResourcesCompat.getFont(a, R.font.glint_sans_regular); setTextColor(GlintInk.SUB); setPadding(0, dp(8), 0, dp(8)) }
        list.addView(status)
        val buttons = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(14), 0, 0) }
        // w7: Glint pills.
        fun button(text: String, click: () -> Unit) = Glint.pill(a, text).apply {
            setOnClickListener { click() }
            buttons.addView(this, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(10) })
        }
        lateinit var load: (String) -> Unit
        button("Search by name") {
            // w7: a Glint window with one field (no Android box on Glint screens).
            DiagUi.card(a, 520) { c ->
                c.title("Search TMDB")
                val row = c.row(c.dp(14))
                val input = android.widget.EditText(a).apply {
                    setText(Versions.clean(name)); setSingleLine(); setSelection(text.length)
                    textSize = 16f
                    setTextColor(GlintInk.TEXT)
                    background = DiagUi.fieldBackground(a, 14)
                    setPadding(c.dp(16), c.dp(10), c.dp(16), c.dp(10))
                }
                row.addView(input, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                val go = { input.text.toString().trim().takeIf { it.length >= 2 }?.let { c.dialog.dismiss(); load(it) } }
                input.setOnEditorActionListener { _, _, _ -> go(); true }
                val buttons = c.row(c.dp(16))
                c.pill(buttons, "Search") { go() }
                c.pill(buttons, "Cancel") { c.dialog.dismiss() }
                c.dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN or android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
                input.post { input.requestFocus() }
            }
        }
        button("None of these: show no scores") { popup.dismiss(); onNone() }
        // Cancel on the right, its edge in line with the boxes above (owner, 27 Nov).
        buttons.addView(View(a), LinearLayout.LayoutParams(0, 1, 1f))
        val cancel = button("Cancel") { popup.dismiss() }
        (cancel.layoutParams as LinearLayout.LayoutParams).rightMargin = 0
        box.addView(buttons, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val now = Ratings.matchOf(type, id)
        load = { query ->
            status.text = "Looking…"
            list.removeAllViews()
            list.addView(status)
            scope.launch {
                val (found, original) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val c = Tmdb.candidates(type, query)
                    val orig = Ratings.originalMatch(type, id)
                    // The current and the first match are offered too, when the search doesn't list them.
                    val extra = listOfNotNull(now, orig).distinct().filter { r -> c?.none { it.ref == r } != false && r.startsWith("tmdb/") }.mapNotNull { r ->
                        Tmdb.details(type, r).found?.let { f -> Tmdb.Candidate(r, f.name ?: return@mapNotNull null, f.year, f.poster, f.genres, 0f) }
                    }
                    (extra + c.orEmpty()).distinctBy { it.ref }.take(5) to orig
                }
                list.removeAllViews()
                if (found.isEmpty()) {
                    status.text = if (Tmdb.usable) "TMDB found nothing for these words. Try Search by name." else "TMDB can't be reached right now (a TMDB key is needed)."
                    list.addView(status)
                    cancel.requestFocus()
                    return@launch
                }
                var focus: View? = null
                for (cand in found) {
                    val isNow = cand.ref == now
                    val row = LinearLayout(a).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        background = DiagUi.buttonBackground(a, 16)
                        setPadding(dp(10), dp(8), dp(16), dp(8))
                        isFocusable = true
                        isClickable = true
                        isActivated = isNow
                        setOnClickListener { popup.dismiss(); if (!isNow) onChosen(cand.ref) }
                    }
                    val img = ImageView(a).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
                    row.addView(img, LinearLayout.LayoutParams(dp(40), dp(60)))
                    Tmdb.posterUrl(cand.poster)?.let { img.load(it) { crossfade(false) } }
                    // Passes the line's highlight on to its words (owner, 27 Nov: the highlighted title was white on white).
                    val words = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), 0, dp(10), 0); isDuplicateParentStateEnabled = true }
                    words.addView(TextView(a).apply {
                        text = cand.name
                        textSize = 17f
                        typeface = androidx.core.content.res.ResourcesCompat.getFont(a, R.font.glint_sans_regular)
                        setTextColor(ContextCompat.getColorStateList(a, R.color.on_focus_text))
                        isDuplicateParentStateEnabled = true
                    })
                    val kind = if (type == ContentType.MOVIE) "Movie" else "Series"
                    val marks = listOfNotNull(if (isNow) "used now" else null, if (cand.ref == original) "first match" else null)
                    words.addView(TextView(a).apply {
                        text = (listOfNotNull(cand.year.takeIf { it > 0 }?.toString(), kind, cand.genres) + marks).joinToString(" · ")
                        textSize = 13f
                        typeface = androidx.core.content.res.ResourcesCompat.getFont(a, R.font.glint_sans_regular)
                        setTextColor(ContextCompat.getColorStateList(a, R.color.on_focus_text))
                        isDuplicateParentStateEnabled = true
                    })
                    // w7: one line saying why it is offered.
                    words.addView(TextView(a).apply {
                        text = reason(name, cand.name, cand.year)
                        textSize = 12f
                        typeface = androidx.core.content.res.ResourcesCompat.getFont(a, R.font.glint_sans_regular)
                        setTextColor(ContextCompat.getColorStateList(a, R.color.on_focus_secondary))
                        isDuplicateParentStateEnabled = true
                    })
                    row.addView(words, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    if (cand.score > 0f) row.addView(TextView(a).apply {
                        text = "TMDB %.1f".format(java.util.Locale.US, cand.score)
                        textSize = 14f
                        typeface = androidx.core.content.res.ResourcesCompat.getFont(a, R.font.glint_sans_regular)
                        setTextColor(0xFFF5C518.toInt())
                    })
                    if (isNow || focus == null && !isNow) focus = if (isNow) focus ?: row else focus ?: row
                    list.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) })
                }
                // The first title that is not the current one, so one OK changes the match.
                val first = (0 until list.childCount).map { list.getChildAt(it) }.firstOrNull { !it.isActivated } ?: list.getChildAt(0)
                first?.requestFocus()
            }
        }
        popup.setBackgroundDrawable(ColorDrawable(0))
        popup.elevation = dp(16).toFloat()
        popup.isOutsideTouchable = true
        popup.showAtLocation(a.window.decorView, Gravity.CENTER, 0, 0)
        cancel.requestFocus()
        load(Versions.clean(name).replace(Regex("\\s*\\(?(19|20)\\d{2}\\)?\\s*$"), ""))
    }

    /** Why a title is offered, in words: its name against the playlist's, and the year when the playlist says one. */
    internal fun reason(ours: String, theirs: String, year: Int): String {
        fun plain(s: String) = TextRules.fold(s).replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
        val ourYear = Regex("(19|20)\\d{2}").findAll(ours).lastOrNull()?.value?.toIntOrNull()
        val a = plain(Versions.clean(ours).replace(Regex("\\s*\\(?(19|20)\\d{2}\\)?\\s*$"), ""))
        val b = plain(theirs)
        val name = when {
            a == b -> "Same name"
            a.isNotEmpty() && (b.contains(a) || a.contains(b)) -> "Name close to yours"
            else -> "Found by the words"
        }
        val when_ = when {
            ourYear == null || year <= 0 -> ""
            ourYear == year -> ", same year"
            else -> ", $year (your playlist says $ourYear)"
        }
        return name + when_
    }
}
