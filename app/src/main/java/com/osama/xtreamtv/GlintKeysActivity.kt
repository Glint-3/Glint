package com.osama.xtreamtv

import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.TextViewCompat
import java.util.concurrent.ConcurrentHashMap

/** When the keys page shows: only while a key is missing (pure, for the unit test). */
object KeysStep {
    fun needed(hasTmdb: Boolean, hasMdbList: Boolean): Boolean = !(hasTmdb && hasMdbList)
}

/**
 * "Add rating keys (optional)": the third start page (owner, 25 Nov: the library code page's pattern and look).
 *
 * After the family library code page on a new TV, before Home. Two optional keys, TMDB and MDBList, typed with
 * Glint's keyboard or sent from a phone (QR to the TV's own phone page). Each key is checked and saved by
 * [RatingsUi.checkKey], the same as Settings. With a library code everything works without them; Skip goes Home.
 * A TV that already has both keys never sees this page.
 */
class GlintKeysActivity : AppCompatActivity() {

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(Look.wrap(newBase))

    companion object {
        private const val EXTRA_AFTER_UPDATE = "after_update"
        private val PHONE_PORT = if (BuildConfig.GLINT_TEST) 8193 else 8093

        /** Home, with the library page's "Library ready" films when there are some. */
        fun homeIntent(context: Context, films: Int?): Intent =
            Intent(context, HomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                .apply { films?.let { putExtra(GlintLibraryActivity.EXTRA_READY, it) } }

        /** Where the start pages go after the library code: this page while a key is missing, else Home. */
        fun next(context: Context, films: Int?, afterUpdate: Boolean): Intent =
            if (!KeysStep.needed(Tmdb.hasKey, Ratings.hasKey)) homeIntent(context, films)
            else Intent(context, GlintKeysActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                .putExtra(EXTRA_AFTER_UPDATE, afterUpdate)
                .apply { films?.let { putExtra(GlintLibraryActivity.EXTRA_READY, it) } }
    }

    /** One key's line on the page: its field, its state, what was last sent for checking. */
    private class Line(val kind: RatingsUi.Kind, val label: String, val field: KeyboardEditText, val mark: FrameLayout, val state: TextView) {
        var tried = ""
    }

    private var films: Int? = null
    private var afterUpdate = false
    private lateinit var left: LinearLayout
    private lateinit var right: LinearLayout
    private val lines = ArrayList<Line>()
    private var keyboard: GlintKeyboard? = null
    private var typingIn: Line? = null
    private var doneButton: TextView? = null
    private var phone: PhonePage? = null
    private var phoneStopped = false
    /** The TV's answer for the phone page, per key: null while checking, then a tick or a cross. */
    private val answers = ConcurrentHashMap<String, Pair<Boolean?, String>>()

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        films = if (intent.hasExtra(GlintLibraryActivity.EXTRA_READY)) intent.getIntExtra(GlintLibraryActivity.EXTRA_READY, 0) else null
        afterUpdate = intent.getBooleanExtra(EXTRA_AFTER_UPDATE, false)
        Appearance.apply(this)
        // Both keys already on this TV: nothing to ask.
        if (!KeysStep.needed(Tmdb.hasKey, Ratings.hasKey) && !(BuildConfig.GLINT_TEST && intent.getBooleanExtra("glint_show", false))) { goHome(); return }
        val frame = FrameLayout(this).apply {
            // The theme's Glint background, as every Glint page.
            val tv = android.util.TypedValue()
            if (theme.resolveAttribute(R.attr.appBackground, tv, true) && tv.resourceId != 0) setBackgroundResource(tv.resourceId)
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(38), dp(28), dp(38), dp(48))
        }
        frame.addView(root, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        TextView(this).apply {
            TextViewCompat.setTextAppearance(this, R.style.GText_Label); textSize = 13f
            text = "Skip leads to Home; keys can be added later in Settings"
            frame.addView(this, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply {
                rightMargin = dp(38); bottomMargin = dp(18)
            })
        }
        left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        right = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        // Shares of the screen, as the library code page.
        root.addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.62f))
        root.addView(right, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.38f).apply { leftMargin = dp(24) })
        setContentView(frame)
        Diag.log("ui", "keys page opened")
        build()
    }

    override fun onDestroy() {
        phone?.stop(); phone = null
        super.onDestroy()
    }

    // The phone page's port stays open only while this page is on screen (as the library page).
    override fun onStop() {
        super.onStop()
        if (phone != null) { phone?.stop(); phone = null; phoneStopped = true }
    }

    override fun onRestart() {
        super.onRestart()
        if (phoneStopped && keyboard?.isOpen != true) { phoneStopped = false; buildRight() }
    }

    // ---- Small pieces (the library page's) ----

    private fun text(parent: ViewGroup, s: CharSequence, style: Int, sizeSp: Float? = null, color: Int? = null, top: Int = 0): TextView =
        TextView(this).apply {
            TextViewCompat.setTextAppearance(this, style)
            text = s
            sizeSp?.let { textSize = it }
            color?.let { setTextColor(it) }
            parent.addView(this, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(top) })
        }

    private fun panel(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply { cornerRadius = dp(18).toFloat(); setColor(0x10FFFFFF); setStroke(dp(1), 0x22FFFFFF) }
        setPadding(dp(18), dp(16), dp(18), dp(16))
    }

    private fun share(rightShare: Float) {
        (left.layoutParams as LinearLayout.LayoutParams).weight = 1f - rightShare
        (right.layoutParams as LinearLayout.LayoutParams).weight = rightShare
        left.requestLayout()
    }

    // ---- The page ----

    private fun build() {
        for (v in listOf(left, right)) { v.alpha = 0f; v.animate().alpha(1f).setDuration(GlintMotion.WORDS_IN).setInterpolator(GlintMotion.SOFT).start() }
        left.removeAllViews()
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        left.addView(row)
        text(row, "GLINT", R.style.GText_Body, 15f)
        text(row, if (afterUpdate) "   New in this update" else "   Setting up · step 3 of 3", R.style.GText_Label, 13f)
        text(left, "Add rating keys (optional)", R.style.GText_Display, 36f, top = 36)
        text(left, "Scores and pictures for the titles the family library doesn't cover yet. Everything works without them.",
            R.style.GText_Body, 16f, themeColor(R.attr.appTextSecondary), 8).apply { maxWidth = dp(560) }

        lines.clear()
        lines += keyLine(RatingsUi.TMDB, "TMDB key", top = 30)
        lines += keyLine(RatingsUi.MDBLIST, "MDBList key", top = 18)

        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        left.addView(actions, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(28) })
        val done = Glint.pill(this, "Done", main = true).apply { setOnClickListener { goHome() } }
        actions.addView(done)
        actions.addView(Glint.pill(this, "Skip").apply { setOnClickListener { goHome() } },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(10) })
        doneButton = done

        setUpKeyboard()
        buildRight()
        // The highlight starts on the first key still missing.
        (lines.firstOrNull { !it.kind.has() }?.field ?: done).requestFocus()
    }

    /** A key's line: its name, the field (OK opens Glint's keyboard), and its state under it. */
    private fun keyLine(kind: RatingsUi.Kind, label: String, top: Int): Line {
        text(left, label, R.style.GText_Body, 16f, top = top)
        val field = KeyboardEditText(this).apply {
            background = androidx.core.content.ContextCompat.getDrawable(this@GlintKeysActivity, R.drawable.bg_glass_input)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            minHeight = dp(52)
            textSize = 17f
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setTextColor(themeColor(R.attr.appText))
            setHintTextColor(themeColor(R.attr.appTextSecondary))
            showSoftInputOnFocus = false
        }
        left.addView(field, LinearLayout.LayoutParams(dp(460), ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        val stateRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        left.addView(stateRow, LinearLayout.LayoutParams(dp(460), ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        val mark = FrameLayout(this)
        stateRow.addView(mark, LinearLayout.LayoutParams(dp(18), dp(18)).apply { rightMargin = dp(10) })
        val state = TextView(this).apply { TextViewCompat.setTextAppearance(this, R.style.GText_Label); textSize = 13f }
        stateRow.addView(state, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val line = Line(kind, label, field, mark, state)
        if (kind.has()) showState(line, "Added on this TV", DiagUi.GREEN) else showState(line, "Not added", null)
        return line
    }

    /** A state under a key: not added (dim ring), checking (ring with a dot), added (green tick), a problem (amber ring). */
    private fun showState(line: Line, words: String, tint: Int?) {
        line.state.text = words
        line.state.setTextColor(tint ?: themeColor(R.attr.appTextSecondary))
        line.mark.removeAllViews()
        when (tint) {
            DiagUi.GREEN -> {
                line.mark.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFF2EA062.toInt()) }
                line.mark.addView(ImageView(this).apply { setImageResource(R.drawable.ic_g_check); setColorFilter(0xFFFFFFFF.toInt()) },
                    FrameLayout.LayoutParams(dp(12), dp(12), Gravity.CENTER))
            }
            DiagUi.BLUE -> {
                line.mark.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setStroke(dp(2), 0xFFF2F4F8.toInt()) }
                line.mark.addView(View(this).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFFF2F4F8.toInt()) } },
                    FrameLayout.LayoutParams(dp(7), dp(7), Gravity.CENTER))
            }
            DiagUi.RED, DiagUi.YELLOW -> line.mark.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setStroke(dp(2), tint ?: 0x55FFFFFF) }
            else -> line.mark.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setStroke(dp(2), 0x55FFFFFF) }
        }
        line.field.hint = if (line.kind.has()) "Added · OK to change it" else "Your ${line.kind.name} key"
    }

    // ---- Checking a key (the same check and saving as Settings) ----

    private fun tryKey(line: Line, candidate: String, from: String) {
        val key = candidate.trim()
        if (key.isEmpty() || key == line.tried) return
        line.tried = key
        RatingsUi.checkKey(this, key, from, { words, tint ->
            if (isFinishing || isDestroyed) return@checkKey
            showState(line, words, tint)
            // The phone page shows the TV's answer too.
            answers[line.kind.name] = (when (tint) { DiagUi.GREEN -> true; DiagUi.RED, DiagUi.YELLOW -> false; else -> null }) to words
            // A problem: the same key can be sent again once it is fixed.
            if (tint == DiagUi.RED || tint == DiagUi.YELLOW) line.tried = ""
        }, line.kind) {
            line.field.setText("")
            showState(line, line.kind.worked(), DiagUi.GREEN)
            // Both in: the highlight goes to Done.
            if (lines.all { it.kind.has() } && keyboard?.isOpen != true) doneButton?.requestFocus()
        }
    }

    // ---- Glint's keyboard, in the right column while a key is typed (as Add playlist) ----

    private fun setUpKeyboard() {
        val fields = lines.map { GlintKeyboard.Field(it.label, it.field) }
        fun lineOf(f: GlintKeyboard.Field) = lines.first { it.field === f.edit }
        fun typing(on: Boolean, f: GlintKeyboard.Field) {
            // The keyboard gets more of the width while it is open.
            share(if (on) 0.5f else 0.38f)
            for (l in lines) {
                l.field.setBackgroundResource(if (on && l.field === f.edit) R.drawable.bg_glass_input_on else R.drawable.bg_glass_input)
                // The highlight stays on the keys while typing.
                l.field.isFocusable = !on; l.field.isFocusableInTouchMode = !on
            }
            (doneButton?.parent as? ViewGroup)?.let { p -> for (i in 0 until p.childCount) p.getChildAt(i).isFocusable = !on }
        }
        val kb = GlintKeyboard(this, right, fields, onOpen = { f ->
            // Moving on to the next key checks the one just typed.
            typingIn?.let { prev -> if (prev.field !== f.edit) tryKey(prev, prev.field.text.toString(), "typed") }
            typingIn = lineOf(f)
            typing(true, f)
        }, onClose = { f, done ->
            typing(false, f)
            typingIn = null
            val line = lineOf(f)
            tryKey(line, line.field.text.toString(), "typed")
            if (done) doneButton?.requestFocus() else f.edit.requestFocus()
        })
        keyboard = kb
        for (f in fields) {
            (f.edit as? KeyboardEditText)?.onKeyboard = null
            f.edit.setOnClickListener { kb.open(f) }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (keyboard?.handleKey(event) == true) return true
        return super.dispatchKeyEvent(event)
    }

    // ---- Right: what the keys bring, and the phone ----

    private fun buildRight() {
        right.removeAllViews()
        val p = panel()
        right.addView(p, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(48) })
        text(p, "What the keys bring", R.style.GText_Body, 15f)
        for ((head, line) in listOf(
            "TMDB" to "Posters, stories and cast for titles the library doesn't know",
            "TMDB" to "Recognises a title by its name and year",
            "MDBList" to "IMDb and critics scores for those titles",
        )) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            p.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(9) })
            row.addView(View(this).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(themeColor(R.attr.appAccent)) } },
                LinearLayout.LayoutParams(dp(6), dp(6)).apply { rightMargin = dp(12) })
            text(row, "$head: $line", R.style.GText_Body, 14f, themeColor(R.attr.appTextSecondary))
        }
        View(this).apply { setBackgroundColor(0x28FFFFFF); p.addView(this, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply { topMargin = dp(14) }) }
        text(p, "Free, and kept on this TV", R.style.GText_Body, 14f, top = 12)
        text(p, "Get them at ${RatingsUi.TMDB.where} and ${RatingsUi.MDBLIST.where}.", R.style.GText_Label, 13f, top = 4)
        phonePanel()
    }

    private fun phonePanel() {
        phone?.stop(); phone = null
        val page = PhonePage(PHONE_PORT, 5 * 60_000L, handle = { path, method, fields, _ -> phoneAnswer(path, method, fields) })
        val url = page.address()
        val p = panel()
        right.addView(p, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(14) })
        if (url == null || !page.start()) {
            text(p, "Type them with the remote: the phone page needs the TV on your home Wi-Fi.", R.style.GText_Label, 13f)
            return
        }
        phone = page
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        p.addView(row)
        row.addView(ImageView(this).apply {
            setImageBitmap(PhonePage.qr(url, dp(112)))
            setBackgroundColor(0xFFFFFFFF.toInt()); setPadding(dp(5), dp(5), dp(5), dp(5))
        }, LinearLayout.LayoutParams(dp(124), dp(124)))
        val words = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), 0, 0, 0) }
        row.addView(words)
        text(words, "Scan to paste them on your phone", R.style.GText_Body, 15f)
        text(words, "Same Wi-Fi as this TV", R.style.GText_Label, 13f, top = 6)
        text(words, "or type them with the remote", R.style.GText_Label, 13f, top = 2)
    }

    /** The phone page: a field for each key; the TV checks them and the page shows its answer. Keys are never logged. */
    private fun phoneAnswer(path: String, method: String, fields: Map<String, String>): PhonePage.Response {
        if (path == "/status") return PhonePage.Response(status())
        if (method == "POST" && fields["skip"] == "1") {
            window.decorView.post { goHome() }
            return PhonePage.Response(PhonePage.page("Skipped", PhonePage.result(true, "Skipped. Your TV goes on to Home; keys can be added later in Settings."), symbol = "key", heading = "No keys for now"))
        }
        if (method == "POST") {
            val sent = lines.mapNotNull { l -> fields[l.kind.name]?.trim()?.takeIf { it.isNotEmpty() }?.let { l to it } }
            if (sent.isEmpty()) return PhonePage.Response(form("Paste at least one key, then Send to TV."))
            sent.firstOrNull { (l, k) -> !l.kind.looksLike(k) }?.let { (l, _) ->
                return PhonePage.Response(form("That doesn't look like a ${l.kind.name} key. Copy the whole key and try again."))
            }
            for ((l, _) in sent) answers[l.kind.name] = null to "The TV is checking the ${l.kind.name} key…"
            window.decorView.post { for ((l, k) in sent) { l.tried = ""; tryKey(l, k, "phone") } }
            Diag.log("ratings", "keys received from the phone")
            return PhonePage.Response(PhonePage.page("Sent", "<div id=s>${status()}</div><p class=small>The TV's answer shows here.</p>",
                "const t=setInterval(()=>fetch(location.pathname.replace(/[/]?$/,'/status')).then(r=>r.text()).then(h=>{s.innerHTML=h;if(h.indexOf('res wait')<0)clearInterval(t)}).catch(()=>{}),1500)",
                symbol = "key", heading = "Sent to your TV"))
        }
        return PhonePage.Response(form(null))
    }

    /** The TV's answer for each key sent from the phone: waiting, a tick, or a cross with Try again. */
    private fun status(): String = lines.mapNotNull { l -> answers[l.kind.name] }.joinToString("") { (ok, words) ->
        when (ok) {
            true -> PhonePage.result(true, PhonePage.esc(words))
            false -> PhonePage.result(false, PhonePage.esc(words)) + "<button onclick=\"location.href=location.pathname.replace('/status','')\">Try again</button>"
            null -> "<div class='res wait'>${PhonePage.icon("key")}<span>${PhonePage.esc(words)}</span></div>"
        }
    }.ifEmpty { "<div class='res wait'>${PhonePage.icon("key")}<span>The TV is checking the keys…</span></div>" }

    private fun form(problem: String?) = PhonePage.page(
        "Rating keys",
        (problem?.let { PhonePage.result(false, PhonePage.esc(it)) } ?: "<p>Both keys are optional: send one or both. They go straight to your TV.</p>") +
            "<form method=post class=card>" +
            lines.joinToString("") { l ->
                val added = if (l.kind.has()) " (added; a new one replaces it)" else ""
                "<label>${l.kind.name} key$added</label><input name=${l.kind.name} placeholder=\"Paste the key here\" autocomplete=off autocapitalize=off autocorrect=off spellcheck=false>" +
                    "<p class=small>From ${PhonePage.esc(l.kind.where).replace("→", "&rarr;")}</p>"
            } +
            "<button>Send to TV</button></form>" +
            "<form method=post><input type=hidden name=skip value=1><button class=quiet>Skip for now</button></form>" + PhonePage.foot(),
        symbol = "key", heading = "Rating keys",
    )

    // ---- Leaving ----

    private fun goHome() {
        phone?.stop(); phone = null
        // Test builds, page opened on its own by a check: it only closes (opening Home from a cold start without
        // the playlist session fell back to another playlist on the emulator, 4 Dec).
        if (BuildConfig.GLINT_TEST && intent.getBooleanExtra("glint_show", false)) { finish(); return }
        startActivity(homeIntent(this, films))
        finish()
        // The app's own page fade, as every Glint page.
        @Suppress("DEPRECATION") overridePendingTransition(R.anim.g_page_in, R.anim.g_page_out)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        // Back, as Skip: Home (the library page before this one is already closed).
        if (keyCode == KeyEvent.KEYCODE_BACK) { goHome(); return true }
        return super.onKeyDown(keyCode, event)
    }
}
