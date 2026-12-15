package com.osama.xtreamtv

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.Settings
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
import coil.load

/**
 * "Have a library code?" (library by code, approved by the owner 25 Nov: drawings lc2-a..d, lc-5).
 *
 * After the first playlist login, before Home (and later from Settings > Library). The code is typed
 * with the remote on a letter grid without 0, O, 1 or I, or on a phone (QR to the TV's own phone page,
 * as the key pages do). After the 8th letter it is checked by itself and the size of the first download
 * is said before anything downloads; then the person's own posters fill in while the library downloads
 * and is taken in ([LibraryJob], which goes on if the page is left). "Continue to Home" turns into the
 * Royal main button, with the highlight, once the library is taken in. Wrong code, no room, no internet:
 * plain words and one way forward each. Never shows the code's folder, the server or a playlist name.
 */
class GlintLibraryActivity : AppCompatActivity() {

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(Look.wrap(newBase))

    companion object {
        private const val EXTRA_SETUP = "setup"
        /** How far in from the page's edge the code boxes and the letters stand (dp). */
        private const val KEYS_IN = 40
        private val PHONE_PORT = if (BuildConfig.GLINT_TEST) 8199 else 8099
        /** Home shows the "Library ready" note when opened with this (films matched). */
        const val EXTRA_READY = "library_ready"

        fun intent(context: Context, setup: Boolean): Intent = Intent(context, GlintLibraryActivity::class.java).putExtra(EXTRA_SETUP, setup)

        private const val EXTRA_AFTER_UPDATE = "after_update"

        /**
         * A TV already set up before the update (agreed with the owner, 25 Nov): the start pages it never
         * saw, once, on its first start after the update; then Home. Settings > Family library stays the way in later.
         */
        fun afterUpdate(context: Context): Intent = intent(context, setup = true).putExtra(EXTRA_AFTER_UPDATE, true)

        /** The code keyboard (owner, 28 Nov): numbers, then QWERTY rows of the letters a code can have. */
        val KEY_ROWS = listOf("23456789", "QWERTYUP", "ASDFGHJKL", "ZXCVBNM")
        /** The keyboard's width (dp): its widest row, 9 keys of 48 + 7 margin. */
        const val KEYBOARD_W = 9 * 55
        /** Keys on keyboard row [row], Delete included on the last letter row. */
        fun rowKeys(row: Int): Int = KEY_ROWS[row].length + if (row == KEY_ROWS.lastIndex) 1 else 0
        /** Left or Right from key [index] of a row of [count] keys (owner, 29 Nov): past either end it stays on the
         *  same row, round to its other end (Z + Left lands on Delete, Delete + Right on Z). */
        fun sideKey(index: Int, count: Int, right: Boolean): Int = if (right) (index + 1) % count else (index - 1 + count) % count

        /** After the first playlist login: the library page once, when this TV has no code yet. */
        fun shouldAsk(context: Context): Boolean {
            val sp = context.getSharedPreferences("library", Context.MODE_PRIVATE)
            // Only once a library can be reached (hosting done, or the test build's laptop): the one
            // chance is never spent on a page that could only say "can't be reached" (main session's review).
            if (LibraryCode.server(context).isEmpty()) return false
            return LibraryCode.saved(context) == null && !sp.getBoolean("asked", false)
        }
    }

    private var setup = true
    private var afterUpdate = false
    private val typed = StringBuilder()
    private lateinit var left: LinearLayout
    private lateinit var right: LinearLayout
    private val boxes = ArrayList<TextView>()
    private var status: TextView? = null
    private var phone: PhonePage? = null
    private var shownStep: LibraryJob.Step? = null
    private var progressText: TextView? = null
    private var progressFill: View? = null
    private var progressTrack: FrameLayout? = null
    private var sweep: View? = null
    private var wallBreath: android.animation.Animator? = null
    private var wallGrid: View? = null
    private var sweepAnim: android.animation.ValueAnimator? = null
    private var pulseAnim: android.animation.Animator? = null
    private var stepsSig = ""
    private var filmsText: TextView? = null
    private var continueButton: TextView? = null
    private var continueHint: TextView? = null
    private var footer: TextView? = null
    private var stepsBox: LinearLayout? = null
    private var foundBox: LinearLayout? = null
    private var titleText: TextView? = null
    private var subText: TextView? = null
    private val wall = ArrayList<ImageView>()
    /** The order the boxes fill in: scattered over the wall, not row by row (owner, 26 Nov). */
    private val wallOrder = intArrayOf(6, 0, 13, 9, 2, 11, 4, 14, 7, 1, 12, 5, 10, 3, 8)
    private val breathing = HashMap<ImageView, android.animation.ValueAnimator>()
    private var nextPosterAt = 0L
    private var shownFilms = 0
    private val lastMarks = IntArray(4) { -1 }
    private var wallShown = 0
    private val watch: (LibraryJob.State) -> Unit = { show(it) }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun mb(bytes: Long) = "${(bytes + 524_288) / 1_048_576} MB"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setup = intent.getBooleanExtra(EXTRA_SETUP, true)
        afterUpdate = intent.getBooleanExtra(EXTRA_AFTER_UPDATE, false)
        Appearance.apply(this)
        getSharedPreferences("library", MODE_PRIVATE).edit().putBoolean("asked", true).apply()
        val frame = FrameLayout(this).apply {
            // The theme's Glint background (near-black with the navy glow at the top), as every Glint page.
            val tv = android.util.TypedValue()
            if (theme.resolveAttribute(R.attr.appBackground, tv, true) && tv.resourceId != 0) setBackgroundResource(tv.resourceId)
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(38), dp(28), dp(38), dp(48))
        }
        frame.addView(root, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        footer = TextView(this).apply { TextViewCompat.setTextAppearance(this, R.style.GText_Label); textSize = 13f }
        frame.addView(footer, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply {
            rightMargin = dp(38); bottomMargin = dp(18)
        })
        left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        right = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        // Shares of the screen, not fixed widths: the page fills the screen at every interface size (owner, 25 Nov).
        root.addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.62f))
        root.addView(right, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.38f).apply { leftMargin = dp(24) })
        setContentView(frame)
        Diag.log("ui", "library page opened")
        LibraryJob.watchers.add(watch)
        val now = LibraryJob.state
        // A download going on (the page was left and opened again): its progress. A finished one, opened
        // from Settings to change the code: the code page (independent review). Else a fresh start; a check
        // still running for a code no longer on screen is let go.
        if (now.step == LibraryJob.Step.DOWNLOADING || now.step == LibraryJob.Step.TAKING_IN || (now.step == LibraryJob.Step.READY && setup)) show(now)
        else { LibraryJob.cancel(); LibraryJob.reset(); buildCode() }
    }

    override fun onDestroy() {
        breathing.values.forEach { it.cancel() }; breathing.clear()
        sweepAnim?.cancel(); sweepAnim = null; pulseAnim?.cancel(); pulseAnim = null; wallBreath?.cancel(); wallBreath = null
        LibraryJob.watchers.remove(watch)
        foundGo?.let { window.decorView.removeCallbacks(it) }
        phone?.stop()
        super.onDestroy()
    }

    // The phone page's port stays open only while this page is on screen (independent review).
    override fun onStop() {
        super.onStop()
        if (phone != null) { phone?.stop(); phone = null; phoneStopped = true }
    }

    override fun onRestart() {
        super.onRestart()
        if (phoneStopped && shownStep == LibraryJob.Step.IDLE) {
            phoneStopped = false
            val kept = typed.toString()
            buildCode()
            typed.append(kept); refreshBoxes()
        }
    }

    private var phoneStopped = false
    private var foundGo: Runnable? = null

    // ---- Small pieces ----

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

    private fun header(title: String, sub: String) {
        for (v in listOf(left, right)) { v.alpha = 0f; v.animate().alpha(1f).setDuration(GlintMotion.WORDS_IN).setInterpolator(GlintMotion.SOFT).start() }
        left.removeAllViews()
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        left.addView(row)
        text(row, "GLINT", R.style.GText_Body, 15f)
        text(row, if (afterUpdate) "   New in this update" else "   Setting up · step 2 of 3", R.style.GText_Label, 13f).visibility = if (setup) View.VISIBLE else View.GONE
        titleText = text(left, title, R.style.GText_Display, 36f, top = 36)
        subText = text(left, sub, R.style.GText_Body, 16f, themeColor(R.attr.appTextSecondary), 8).apply { maxWidth = dp(560) }
    }

    private fun benefits() {
        right.removeAllViews()
        val p = panel()
        right.addView(p, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(48) })
        text(p, "What the library brings", R.style.GText_Body, 15f)
        for (line in listOf("Posters and logos in your language", "IMDb and critics scores", "Every version of a movie as one title",
            "Trailers, cast and stories", "Episodes of the best known series", "Updated every day")) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            p.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(9) })
            row.addView(View(this).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(themeColor(R.attr.appAccent)) } },
                LinearLayout.LayoutParams(dp(6), dp(6)).apply { rightMargin = dp(12) })
            text(row, line, R.style.GText_Body, 14f, themeColor(R.attr.appTextSecondary))
        }
        View(this).apply { setBackgroundColor(0x28FFFFFF); p.addView(this, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply { topMargin = dp(14) }) }
        text(p, "Never shared", R.style.GText_Body, 14f, top = 12)
        text(p, "Your playlists, logins, what you watch and your lists stay on this TV.", R.style.GText_Label, 13f, top = 4)
    }

    // ---- 1. Type the code ----

    private fun buildCode() {
        shownStep = LibraryJob.Step.IDLE
        share(0.38f)
        typed.clear()
        // Opened from Settings on a TV that has a code (owner, 28 Nov: Back looked as if it took the code away): the page
        // says the code stays until a new one is found, and Back keeps it.
        val current = if (!setup) LibraryCode.saved(this) else null
        if (current != null) header("Change library code", "Your code ●●●●–●●${current.takeLast(2)} stays until a new one is found and downloaded. Back keeps it.")
        else header("Have a library code?", "A family library fills posters, scores and every version of your titles in the first minute. No keys needed.")
        val code = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        // The code and the letters stand a little in from the page's edge, lined up together (owner, 25 Nov); the boxes
        // centred over the keyboard's centre line, as its rows are (owner, 28 Nov): as wide as the widest key row.
        left.addView(code, LinearLayout.LayoutParams(dp(KEYBOARD_W), ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(22); leftMargin = dp(KEYS_IN) })
        // Only the boxes, as wide as the letters under them (owner, 25 Nov: no "GLINT" word before them).
        boxes.clear()
        for (i in 0 until LibraryCode.LENGTH) {
            if (i == 4) TextView(this).apply {
                TextViewCompat.setTextAppearance(this, R.style.GText_Title); textSize = 26f; text = "–"; gravity = Gravity.CENTER
                setTextColor(themeColor(R.attr.appTextSecondary))
                code.addView(this, LinearLayout.LayoutParams(dp(24), dp(52)))
            }
            val b = TextView(this).apply {
                TextViewCompat.setTextAppearance(this, R.style.GText_Title)
                textSize = 26f
                gravity = Gravity.CENTER
                background = GradientDrawable().apply { cornerRadius = dp(8).toFloat(); setColor(0x22FFFFFF); setStroke(dp(1), 0x40FFFFFF) }
            }
            code.addView(b, LinearLayout.LayoutParams(dp(46), dp(52)).apply { leftMargin = dp(3); rightMargin = dp(3) })
            boxes.add(b)
        }
        status = text(left, "", R.style.GText_Body, 15f, themeColor(R.attr.appTextSecondary), 10).apply { visibility = View.GONE; (layoutParams as LinearLayout.LayoutParams).leftMargin = dp(KEYS_IN) }
        foundBox = null
        // Owner, 28 Nov (picture A approved): the keys in keyboard order (QWERTY), only the letters a code can have
        // (no I, O, 0, 1), every row centred, the numbers on top, Delete at the end of the last letter row.
        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        left.addView(grid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(14); leftMargin = dp(KEYS_IN) })
        var first: View? = null
        for ((r, keysOfRow) in KEY_ROWS.withIndex()) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_HORIZONTAL }
            grid.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { gravity = Gravity.CENTER_HORIZONTAL })
            val rowViews = ArrayList<View>()
            for (ch in keysOfRow) {
                // (A pill's inside room is for words: a one-letter key has none, or the letter is pushed out.)
                val k = Glint.pill(this, ch.toString()).apply { setPadding(0, 0, 0, 0); minHeight = 0; minWidth = 0; setOnClickListener { type(ch) } }
                k.textSize = 18f
                if (ch.isDigit()) k.alpha = 0.85f   // the numbers a little quieter than the letters
                row.addView(k, LinearLayout.LayoutParams(dp(48), dp(40)).apply { leftMargin = dp(3); rightMargin = dp(4); bottomMargin = dp(7) })
                rowViews.add(k)
                if (first == null && r == 1) first = k   // the highlight starts on Q
            }
            if (r == KEY_ROWS.size - 1) {
                val del = Glint.pill(this, "Delete").apply { setPadding(0, 0, 0, 0); minHeight = 0; minWidth = 0; textSize = 15f; setOnClickListener { delete() } }
                row.addView(del, LinearLayout.LayoutParams(dp(84), dp(40)).apply { leftMargin = dp(3); rightMargin = dp(4); bottomMargin = dp(7) })
                rowViews.add(del)
            }
            // Left/Right past a row's end goes round on the same row (owner, 29 Nov)
            for (v in rowViews) v.id = View.generateViewId()
            for ((i, v) in rowViews.withIndex()) {
                v.nextFocusLeftId = rowViews[sideKey(i, rowViews.size, right = false)].id
                v.nextFocusRightId = rowViews[sideKey(i, rowViews.size, right = true)].id
            }
        }
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_HORIZONTAL }
        grid.addView(actions, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(4) })
        actions.addView(Glint.pill(this, if (current != null) "Keep my code" else "I don't have a code").apply { setOnClickListener { skip() } }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        benefits()
        phonePanel()
        footer?.text = "Remote: arrows pick a letter, OK types it, Back deletes"
        first?.requestFocus()
        refreshBoxes()
    }

    private fun phonePanel() {
        phone?.stop(); phone = null
        val page = PhonePage(PHONE_PORT, 5 * 60_000L, handle = { path, method, fields, _ -> phoneAnswer(path, method, fields) })
        val url = page.address()
        val p = panel()
        right.addView(p, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(14) })
        if (url == null || !page.start()) {
            text(p, "Type it with the remote: the phone page needs the TV on your home Wi-Fi.", R.style.GText_Label, 13f)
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
        text(words, "Scan to type it on your phone", R.style.GText_Body, 15f)
        text(words, "Same Wi-Fi as this TV", R.style.GText_Label, 13f, top = 6)
        text(words, "or pick the letters with the remote", R.style.GText_Label, 13f, top = 2)
    }

    /** The phone page: one field, the code (letters checked on the TV). Never shows anything of the library. */
    private fun phoneAnswer(path: String, method: String, fields: Map<String, String>): PhonePage.Response {
        if (method == "POST") {
            val c = LibraryCode.normalize(fields["code"])
                ?: return PhonePage.Response(form("That isn't a code: 8 letters and numbers, never 0, O, 1 or I."))
            window.decorView.post { typed.clear(); typed.append(c); refreshBoxes(); LibraryJob.check(this, c) }
            Diag.log("library", "library code received from the phone")
            return PhonePage.Response(PhonePage.page("Sent", PhonePage.result(true, "Sent to your TV. You can close this page."), symbol = "ok", heading = "Sent to your TV"))
        }
        return PhonePage.Response(form(null))
    }

    private fun form(problem: String?) = PhonePage.page(
        "Library code",
        (problem?.let { PhonePage.result(false, it) } ?: "<p>Type the library code you were given. It goes straight to your TV.</p>") +
            "<form method=post class=card><label>Library code</label>" +
            "<input class=code id=c name=code maxlength=24 placeholder='XXXX-XXXX' autocomplete=off autocapitalize=characters autocorrect=off spellcheck=false oninput=fix()>" +
            "<p class=small id=n>8 letters and numbers. It never has 0, O, 1 or I.</p>" +
            "<button>Send to TV</button></form>" + PhonePage.foot(),
        // Only a code's own letters stay, in two groups of four (the dash writes itself).
        "const OK='${LibraryCode.ALPHABET}';function fix(){let t='';for(const ch of c.value.toUpperCase().replace('GLINT',''))if(OK.indexOf(ch)>=0&&t.length<8)t+=ch;" +
            "c.value=t.length>4?t.slice(0,4)+'-'+t.slice(4):t;n.textContent=t.length==8?'Ready to send.':(8-t.length)+' more to go. It never has 0, O, 1 or I.'}",
        heading = "Library code",
    )

    private fun type(ch: Char) {
        if (typed.length >= LibraryCode.LENGTH || shownStep != LibraryJob.Step.IDLE) return
        typed.append(ch)
        refreshBoxes()
        if (typed.length == LibraryCode.LENGTH) LibraryJob.check(this, typed.toString())
    }

    private fun delete() {
        if (typed.isEmpty() || LibraryJob.state.step == LibraryJob.Step.CHECKING) return
        typed.setLength(typed.length - 1)
        status?.visibility = View.GONE
        if (shownStep != LibraryJob.Step.IDLE) shownStep = LibraryJob.Step.IDLE
        LibraryJob.reset()
        refreshBoxes()
    }

    private fun refreshBoxes() {
        for ((i, b) in boxes.withIndex()) {
            b.text = typed.getOrNull(i)?.toString() ?: if (i == typed.length) "_" else ""
            b.alpha = if (i < typed.length || i == typed.length) 1f else 0.7f
        }
    }

    private fun skip() {
        LibraryJob.cancel()
        goHome(null)
    }

    // ---- What the job says ----

    // Each step stays on screen long enough to be read, even when the work is quick (owner, 25 Nov).
    private var phase = 0
    private var phaseAt = 0L
    private var pending: LibraryJob.State? = null

    private fun phaseOf(step: LibraryJob.Step) = when (step) {
        LibraryJob.Step.DOWNLOADING -> 1; LibraryJob.Step.TAKING_IN -> 2; LibraryJob.Step.READY -> 3; else -> 0
    }

    private fun show(s: LibraryJob.State) {
        val ph = phaseOf(s.step)
        if (ph > 0) {
            val now = android.os.SystemClock.uptimeMillis()
            if (pending != null) { pending = s; return }
            if (ph > phase && phase > 0 && now - phaseAt < GlintMotion.STEP_MIN) {
                pending = s
                window.decorView.postDelayed({ val p = pending; pending = null; if (p != null && !isFinishing) show(LibraryJob.state.takeIf { phaseOf(it.step) <= phaseOf(p.step) } ?: p) }, GlintMotion.STEP_MIN - (now - phaseAt))
                return
            }
            if (ph > phase) { phase = ph; phaseAt = now }
        }
        when (s.step) {
            LibraryJob.Step.IDLE -> if (shownStep == null) buildCode()
            LibraryJob.Step.CHECKING -> statusLine("Checking the code…")
            LibraryJob.Step.FOUND -> {
                statusLine("Code found: family library, updated today  ·  about ${mb(s.bytesAll)} to download", ok = true)
                // Starts in a moment by itself (the size was said first: the owner's rule on the hotspot).
                foundGo?.let { window.decorView.removeCallbacks(it) }
                val go = Runnable { if (!isFinishing && !isDestroyed && LibraryJob.state.step == LibraryJob.Step.FOUND) LibraryJob.start(this) }
                foundGo = go
                window.decorView.postDelayed(go, GlintMotion.FOUND_HOLD)
            }
            LibraryJob.Step.DOWNLOADING, LibraryJob.Step.TAKING_IN -> {
                if (shownStep != LibraryJob.Step.DOWNLOADING) buildProgress()
                updateProgress(s)
            }
            LibraryJob.Step.READY -> {
                if (shownStep != LibraryJob.Step.DOWNLOADING) buildProgress()
                updateProgress(s)
                titleText?.text = "Your library is ready"
                subText?.text = "Home fills as your titles are matched."
                continueHint?.visibility = View.GONE
                continueButton?.let { b ->
                    val main = Glint.pill(this, "Continue to Home", main = true).apply { setOnClickListener { goHome(s.films) } }
                    (b.parent as ViewGroup).let { p -> val i = p.indexOfChild(b); p.removeView(b); p.addView(main, i, b.layoutParams) }
                    continueButton = main
                    main.requestFocus()
                }
                // Every step done: Home opens by itself after a short look at "ready" (owner, 25 Nov), and never before the
                // wall has finished filling (owner, 26 Nov); the button is for going sooner.
                val wallLeft = (nextPosterAt - android.os.SystemClock.uptimeMillis() + GlintMotion.POSTER_IN).coerceAtLeast(0L)
                window.decorView.postDelayed({ if (!isFinishing && shownStep == LibraryJob.Step.DOWNLOADING && LibraryJob.state.step == LibraryJob.Step.READY) goHome(s.films) }, maxOf(GlintMotion.READY_HOLD, wallLeft + GlintMotion.READY_HOLD / 2))
            }
            LibraryJob.Step.PROBLEM -> problem(s.problem ?: LibraryFetch.Problem.Kind.NO_INTERNET)
        }
    }

    private fun statusLine(words: String, ok: Boolean = false) {
        if (shownStep != LibraryJob.Step.IDLE) return
        status?.apply { text = words; visibility = if (ok) View.GONE else View.VISIBLE }
        if (!ok) return
        // Found: a green check circle, the words and the size, then "Starting in a moment…" with a small line (lc2-b).
        val parent = status?.parent as? LinearLayout ?: return
        foundBox?.let { parent.removeView(it) }
        val box = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        parent.addView(box, parent.indexOfChild(status!!) + 1, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(16); leftMargin = dp(KEYS_IN) })
        box.addView(FrameLayout(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFF2EA062.toInt()) }
            addView(ImageView(this@GlintLibraryActivity).apply { setImageResource(R.drawable.ic_g_check); setColorFilter(0xFFFFFFFF.toInt()) },
                FrameLayout.LayoutParams(dp(14), dp(14), Gravity.CENTER))
        }, LinearLayout.LayoutParams(dp(22), dp(22)).apply { rightMargin = dp(12); topMargin = dp(2) })
        val words2 = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(words2)
        text(words2, words, R.style.GText_Body, 17f, 0xFFF2F4F8.toInt())
        text(words2, "Starting in a moment…", R.style.GText_Label, 13f, top = 6)
        val track = FrameLayout(this).apply { background = GradientDrawable().apply { cornerRadius = dp(2).toFloat(); setColor(0x26FFFFFF) } }
        words2.addView(track, LinearLayout.LayoutParams(dp(200), dp(3)).apply { topMargin = dp(10) })
        val fill = View(this).apply { background = GradientDrawable().apply { cornerRadius = dp(2).toFloat(); setColor(0xFFF2F4F8.toInt()) } }
        track.addView(fill, FrameLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT))
        // The line fills in the moment before the download starts (1.5 s).
        android.animation.ValueAnimator.ofInt(0, dp(200)).apply {
            duration = GlintMotion.FOUND_HOLD
            addUpdateListener { a -> fill.layoutParams = (fill.layoutParams as FrameLayout.LayoutParams).apply { width = a.animatedValue as Int }; fill.requestLayout() }
            start()
        }
        foundBox = box
        footer?.text = "Every file is checked before it is used; a broken one is never taken in"
    }

    // ---- 2. Downloading, posters filling in ----

    private fun share(rightShare: Float) {
        (left.layoutParams as LinearLayout.LayoutParams).weight = 1f - rightShare
        (right.layoutParams as LinearLayout.LayoutParams).weight = rightShare
        left.requestLayout()
    }

    private fun buildProgress() {
        shownStep = LibraryJob.Step.DOWNLOADING
        share(0.48f)
        phone?.stop(); phone = null
        header("Getting your library", "Your titles appear as they are found. You can go to Home: it carries on while Glint is open.")
        progressText = text(left, "", R.style.GText_Title, 22f, top = 30)
        progressTrack = FrameLayout(this).apply { background = GradientDrawable().apply { cornerRadius = dp(2).toFloat(); setColor(0x26FFFFFF) } }
        left.addView(progressTrack, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3)).apply { topMargin = dp(12); rightMargin = dp(24) })
        progressFill = View(this).apply { background = GradientDrawable().apply { cornerRadius = dp(2).toFloat(); setColor(0xFFF2F4F8.toInt()) } }
        progressTrack!!.addView(progressFill, FrameLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT))
        // A step without a count (the matching): a soft light sweeps along the bar instead of a still, full bar.
        sweep = View(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(0x00F2F4F8, 0xFFF2F4F8.toInt(), 0x00F2F4F8)).apply { cornerRadius = dp(2).toFloat() }
            visibility = View.INVISIBLE
        }
        progressTrack!!.addView(sweep, FrameLayout.LayoutParams(dp(GlintMotion.BAR_SWEEP_DP), ViewGroup.LayoutParams.MATCH_PARENT))
        // Library films found for this playlist's titles; the matching itself goes on behind (main session's review).
        text(left, "Found in the library", R.style.GText_Label, 14f, top = 28)
        filmsText = text(left, "", R.style.GText_Title, 26f, top = 4)
        stepsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        left.addView(stepsBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(22) })
        // The button and its hint on one line (as in the approved drawing); the hint goes once it is the main button.
        val go = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        left.addView(go, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(36) })
        continueButton = Glint.pill(this, "Continue to Home").apply { setOnClickListener { goHome(null) }; alpha = 0.55f }
        go.addView(continueButton)
        continueHint = text(go, "as soon as Home is filled", R.style.GText_Label, 13f).apply {
            (layoutParams as LinearLayout.LayoutParams).leftMargin = dp(16)
        }
        continueButton?.requestFocus()
        right.removeAllViews()
        wall.clear(); wallShown = 0; breathing.values.forEach { it.cancel() }; breathing.clear()
        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        right.addView(grid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(48) })
        for (r in 0 until 3) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            grid.addView(row)
            for (c in 0 until 5) {
                // A still shape (not a light passing over each one): the whole wall breathes as one below (TV build 91).
                val iv = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; clipToOutline = true; setBackgroundResource(R.drawable.bg_g_skeleton); setTag(R.id.g_skeleton, true) }
                row.addView(iv, LinearLayout.LayoutParams(0, dp(112), 1f).apply { if (c < 4) rightMargin = dp(10); bottomMargin = dp(10) })
                wall.add(iv)
            }
        }
        // The empty wall breathes softly as one (one animation on one layer, not one per box: TV build 91 lagged), until
        // the first poster comes; nothing moves on a weak TV.
        if (!Look.isLightDevice(this)) {
            grid.setLayerType(View.LAYER_TYPE_HARDWARE, null)
            wallBreath = android.animation.ObjectAnimator.ofFloat(grid, View.ALPHA, 1f, GlintMotion.WALL_BREATH_LOW).apply {
                duration = GlintMotion.WALL_BREATH / 2; repeatMode = android.animation.ValueAnimator.REVERSE
                repeatCount = android.animation.ValueAnimator.INFINITE; interpolator = GlintMotion.SOFT; start()
            }
        }
        wallGrid = grid
        footer?.text = "Wi-Fi drops: Try again carries on where it stopped"
        // Each poster 1.5 times as tall as it is wide, once the wall knows its width (the posters share the column).
        grid.post { for (iv in wall) if (iv.width > 0) iv.layoutParams = (iv.layoutParams as LinearLayout.LayoutParams).apply { height = iv.width * 3 / 2 }; grid.requestLayout() }
    }

    /** A step: done (blue circle with a tick), now (ring with a dot), next (dim ring). */
    private fun step(parent: LinearLayout, words: String, state: Int) {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        parent.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(12) })
        val mark = FrameLayout(this)
        when (state) {
            2 -> {
                mark.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(themeColor(R.attr.appAccent)) }
                mark.addView(ImageView(this).apply { setImageResource(R.drawable.ic_g_check); setColorFilter(0xFFFFFFFF.toInt()) }, FrameLayout.LayoutParams(dp(12), dp(12), Gravity.CENTER))
            }
            1 -> {
                mark.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setStroke(dp(2), 0xFFF2F4F8.toInt()) }
                mark.addView(View(this).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFFF2F4F8.toInt()) } }, FrameLayout.LayoutParams(dp(7), dp(7), Gravity.CENTER))
            }
            else -> mark.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setStroke(dp(2), 0x55FFFFFF) }
        }
        // The ring sits in a box as big as its grown size, so the breathing ring never passes the page's margin
        // (owner, 28 Nov: "the circle outside the page border").
        val holder = FrameLayout(this)
        holder.addView(mark, FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER))
        val grown = kotlin.math.ceil(18 * GlintMotion.STEP_PULSE_GROW).toInt()
        row.addView(holder, LinearLayout.LayoutParams(dp(grown), dp(grown)).apply { rightMargin = dp(14 - (grown - 18) / 2) })
        val i = parent.childCount - 1
        if (i in lastMarks.indices && lastMarks[i] in 0 until state) {
            mark.scaleX = 0.5f; mark.scaleY = 0.5f; mark.alpha = 0f
            mark.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(GlintMotion.MARK_IN).setInterpolator(GlintMotion.SETTLE).start()
        }
        if (i in lastMarks.indices) lastMarks[i] = state
        // The step working now: its ring breathes softly (owner, 28 Nov: never a still page while it works).
        if (state == 1 && pulseAnim == null && !Look.isLightDevice(this)) {
            pulseAnim = android.animation.ObjectAnimator.ofPropertyValuesHolder(mark,
                android.animation.PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, GlintMotion.STEP_PULSE_GROW), android.animation.PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, GlintMotion.STEP_PULSE_GROW),
                android.animation.PropertyValuesHolder.ofFloat(View.ALPHA, 1f, GlintMotion.STEP_PULSE_DIM)).apply {
                duration = GlintMotion.STEP_PULSE; repeatMode = android.animation.ValueAnimator.REVERSE; repeatCount = android.animation.ValueAnimator.INFINITE
                interpolator = GlintMotion.SOFT; start()
            }
        }
        text(row, words, R.style.GText_Body, 16f, if (state == 0) themeColor(R.attr.appTextSecondary) else 0xFFF2F4F8.toInt())
    }

    private fun startSweep() {
        if (Look.isLightDevice(this)) return   // a weak TV: the line's words say it is working; nothing moves
        val t = progressTrack ?: return
        val v = sweep ?: return
        if (sweepAnim?.isRunning == true) return
        progressFill?.visibility = View.INVISIBLE
        v.visibility = View.VISIBLE
        sweepAnim = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = GlintMotion.BAR_SWEEP; repeatCount = android.animation.ValueAnimator.INFINITE; interpolator = GlintMotion.SOFT
            addUpdateListener { a -> val w = t.width.toFloat(); v.translationX = -v.width + (w + v.width) * (a.animatedValue as Float) }
            start()
        }
    }

    private fun stopSweep() {
        sweepAnim?.cancel(); sweepAnim = null
        sweep?.visibility = View.INVISIBLE
        progressFill?.visibility = View.VISIBLE
    }

    private fun showSteps(s: LibraryJob.State) {
        val box = stepsBox ?: return
        val ready = s.step == LibraryJob.Step.READY
        val taking = s.step == LibraryJob.Step.TAKING_IN
        val late = taking && (s.stage == "write" || s.stage == "clues")
        val marks = listOf(2, if (taking || ready) 2 else 1, if (late || ready) 2 else if (taking) 1 else 0, if (ready) 1 else if (late) 1 else 0)
        val sig = marks.joinToString()
        if (sig == stepsSig) return
        stepsSig = sig
        pulseAnim?.cancel(); pulseAnim = null
        box.removeAllViews()
        step(box, "Code checked", marks[0])
        step(box, "Downloaded", marks[1])
        step(box, "Getting your titles ready", marks[2])
        step(box, "Home first, then the rest", marks[3])
    }

    private fun updateProgress(s: LibraryJob.State) {
        showSteps(s)
        val taking = s.step == LibraryJob.Step.TAKING_IN
        val counted = taking && s.prepAll > 0
        // Owner, 28 Nov: what is happening, in words and numbers; a moving bar where there is no count.
        val share = if (counted) (s.prepDone.toFloat() / s.prepAll).coerceIn(0f, 1f)
            else if (taking) 0f
            else if (s.bytesAll > 0) (s.bytesDone.toFloat() / s.bytesAll).coerceIn(0f, 1f) else 0f
        progressText?.text = when (s.step) {
            LibraryJob.Step.DOWNLOADING -> "Downloading · ${mb(s.bytesDone)} of ${mb(s.bytesAll)}"
            LibraryJob.Step.TAKING_IN -> LibraryNote.lineFor(s)   // the same words as the Home note (one place)
            else -> "${mb(s.bytesAll)} downloaded"  // (the title says it is ready)
        }
        if (taking && !counted) startSweep() else stopSweep()
        progressTrack?.let { t ->
            val fill = progressFill ?: return@let
            val from = (fill.layoutParams as FrameLayout.LayoutParams).width
            val to = (t.width * share).toInt().coerceAtLeast(0)
            if (to != from) android.animation.ValueAnimator.ofInt(from, to).apply {
                duration = GlintMotion.WORDS_IN; interpolator = GlintMotion.SOFT
                addUpdateListener { a -> fill.layoutParams = (fill.layoutParams as FrameLayout.LayoutParams).apply { width = a.animatedValue as Int }; fill.requestLayout() }
                start()
            }
        }
        // Before the matching has found anything, the big line says what the TV is doing (owner, 28 Nov: not "Starting…").
        if (s.films <= 0) filmsText?.text = if (taking && (s.stage == "keys" || s.stage.isEmpty())) "Reading your playlist" else if (taking) "Matching…" else ""
        else if (s.films != shownFilms) {
            val from = shownFilms; shownFilms = s.films
            android.animation.ValueAnimator.ofInt(from, s.films).apply {
                duration = GlintMotion.COUNT_UP; interpolator = GlintMotion.SETTLE
                addUpdateListener { a -> filmsText?.text = "%,d of your titles".format(a.animatedValue as Int) }
                start()
            }
        }
        // The wall: each new poster fades in, one after another (GlintMotion).
        if (s.posters.isNotEmpty() && wallBreath != null) { wallBreath?.cancel(); wallBreath = null; wallGrid?.let { it.animate().alpha(1f).setDuration(GlintMotion.POSTER_IN).withEndAction { it.setLayerType(View.LAYER_TYPE_NONE, null) }.start() } }
        while (wallShown < s.posters.size && wallShown < wall.size) {
            val iv = wall[wallOrder.getOrElse(wallShown) { wallShown }]
            val url = Tmdb.cardPosterUrl(s.posters[wallShown])
            wallShown++
            iv.load(url) {
                crossfade(false)
                target(onSuccess = { d ->
                    // Its turn: never sooner than one stagger after the poster before it.
                    val now = android.os.SystemClock.uptimeMillis()
                    val at = maxOf(now, nextPosterAt)
                    nextPosterAt = at + GlintMotion.POSTER_STAGGER
                    iv.postDelayed({
                        breathing.remove(iv)?.cancel()
                        Glint.clearSkeleton(iv); iv.setImageDrawable(d); iv.alpha = 0f
                        iv.scaleX = GlintMotion.POSTER_GROW_FROM; iv.scaleY = GlintMotion.POSTER_GROW_FROM
                        iv.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(GlintMotion.POSTER_IN).setInterpolator(GlintMotion.SOFT).start()
                    }, at - now)
                })
            }
        }
    }

    // ---- 3. When something is in the way ----

    private fun problem(kind: LibraryFetch.Problem.Kind) {
        shownStep = LibraryJob.Step.PROBLEM
        phone?.stop(); phone = null
        val (title, words) = when (kind) {
            LibraryFetch.Problem.Kind.NOT_FOUND -> "This code isn't known" to "Check the letters with the person who gave it to you. Codes never use 0, O, 1 or I."
            LibraryFetch.Problem.Kind.NO_ROOM -> "Not enough room" to "The library needs about ${mb(LibraryJob.firstBytes * 2 + LibraryFetch.ROOM_KEPT)}; this TV has ${mb(filesDir.usableSpace)} free. Free up space in the TV's storage settings, or go on without the library."
            LibraryFetch.Problem.Kind.UNKNOWN_FORMAT -> "This app is too old for the library" to "Update Glint, then try again."
            LibraryFetch.Problem.Kind.BROKEN -> "The library didn't arrive whole" to "Your titles and scores on this TV are safe. Try again in a moment."
            LibraryFetch.Problem.Kind.NO_INTERNET -> "No internet on this TV" to "Check the Wi-Fi, then Try again: what already arrived is kept. You can go to Home meanwhile."
        }
        header("Have a library code?", "A family library fills posters, scores and every version of your titles in the first minute. No keys needed.")
        val card = panel()
        left.addView(card, LinearLayout.LayoutParams(dp(520), ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(30) })
        text(card, title, R.style.GText_Title, 22f)
        text(card, words, R.style.GText_Body, 15f, themeColor(R.attr.appTextSecondary), 10).apply { maxWidth = dp(480) }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        card.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(22) })
        val firstButton = when (kind) {
            LibraryFetch.Problem.Kind.NO_ROOM -> Glint.pill(this, "Free up space", main = true).apply { setOnClickListener { openStorage() } }
            LibraryFetch.Problem.Kind.NO_INTERNET -> Glint.pill(this, "Try again", main = true).apply { setOnClickListener { LibraryJob.retry(this@GlintLibraryActivity); if (LibraryJob.state.step == LibraryJob.Step.IDLE) buildCode() } }
            else -> Glint.pill(this, "Try again", main = true).apply { setOnClickListener { LibraryJob.reset(); buildCode() } }
        }
        row.addView(firstButton)
        row.addView(Glint.pill(this, if (kind == LibraryFetch.Problem.Kind.NO_INTERNET) "Home" else "Skip").apply { setOnClickListener { skip() } },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(10) })
        footer?.text = "Skip leads to Home; the code can be added later in Settings"
        benefits()
        firstButton.requestFocus()
    }

    /** The TV's own storage screen (the app changes nothing); its general settings when that one is missing. */
    private fun openStorage() {
        for (action in listOf(Settings.ACTION_INTERNAL_STORAGE_SETTINGS, Settings.ACTION_SETTINGS)) {
            try { startActivity(Intent(action)); return } catch (e: ActivityNotFoundException) { } catch (e: SecurityException) { }
        }
    }

    // ---- Leaving ----

    private fun goHome(films: Int?) {
        phone?.stop(); phone = null
        foundGo?.let { window.decorView.removeCallbacks(it) }; foundGo = null
        // A code found but not started yet is let go: a download never starts after leaving.
        if (LibraryJob.state.step == LibraryJob.Step.FOUND || LibraryJob.state.step == LibraryJob.Step.CHECKING) LibraryJob.cancel()
        // Opened from Settings: back there (its Family library line shows the result).
        if (!setup) { finish(); return }
        // Setting up: the optional keys page (step 3) when a key is missing, else Home; the films go along for Home's note.
        startActivity(GlintKeysActivity.next(this, films, afterUpdate))
        finish()
        // The app's own page fade (res/anim g_page_in / g_page_out), as every Glint page.
        @Suppress("DEPRECATION") overridePendingTransition(R.anim.g_page_in, R.anim.g_page_out)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (shownStep == LibraryJob.Step.IDLE) {
            // A keyboard (or a remote with letters) types too; Back deletes, then leaves.
            val ch = event.unicodeChar.toChar().uppercaseChar()
            if (LibraryCode.allowed(ch)) { type(ch); return true }
            if (keyCode == KeyEvent.KEYCODE_DEL) { delete(); return true }
        }
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (shownStep == LibraryJob.Step.IDLE && typed.isNotEmpty()) { delete(); return true }
            if (shownStep == LibraryJob.Step.PROBLEM) { LibraryJob.reset(); buildCode(); return true }
            goHome(if (LibraryJob.state.step == LibraryJob.Step.READY) LibraryJob.state.films else null)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }
}
