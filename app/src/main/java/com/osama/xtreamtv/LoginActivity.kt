package com.osama.xtreamtv

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Add a new playlist, or edit one (EXTRA_PLAYLIST_ID). */
class LoginActivity : AppCompatActivity() {

    override fun attachBaseContext(newBase: android.content.Context) = super.attachBaseContext(Look.wrap(newBase))

    companion object {
        /** The share of the screen height kept clear of keyboards. */
        private const val KEYBOARD_LINE = 0.52f
        private const val EXTRA_PLAYLIST_ID = "playlist_id"
        /** Open with the phone page showing (Playlists: hold OK → Edit on my phone). */
        const val EXTRA_PHONE = "phone"
        /** The phone page for playlists listens here (the ratings keys use 8096). */
        private val PHONE_PORT = if (BuildConfig.GLINT_TEST) 8197 else 8097
        /** The phone panel's live line while a phone has the page open (6-12a). */
        private const val PHONE_TYPING = "Phone connected · typing…"
        private const val NOTE_BLUE = 0xFFBFD0FF.toInt()
        private const val NOTE_RED = 0xFFFF9EA1.toInt()

        fun addIntent(context: Context) = Intent(context, LoginActivity::class.java)

        fun editIntent(context: Context, playlistId: String, phone: Boolean = false) =
            Intent(context, LoginActivity::class.java).putExtra(EXTRA_PLAYLIST_ID, playlistId).putExtra(EXTRA_PHONE, phone)
    }

    private lateinit var prefs: Prefs
    private lateinit var name: EditText
    private lateinit var server: EditText
    private lateinit var username: EditText
    private lateinit var password: EditText
    private lateinit var loginButton: Button
    private lateinit var progress: View
    private lateinit var error: TextView
    private lateinit var serverNote: TextView
    private var editing: Playlist? = null
    /** Add playlist v2: the checking / works / Ready card, and the check it can cancel. */
    private var cards: AddPlaylistCards? = null
    private var checkJob: kotlinx.coroutines.Job? = null
    /** Glint's own keyboard (approved 6-14a..c): the TV's keyboard is never opened on this page. */
    private lateinit var keyboard: GlintKeyboard
    private var typingHelp: TextView? = null
    /** The details came from the phone page: only then does the phone panel repeat the TV's answer. */
    private var fromPhone = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        Appearance.apply(this)
        setContentView(R.layout.activity_login)
        name = findViewById(R.id.name)
        server = findViewById(R.id.server)
        username = findViewById(R.id.username)
        password = findViewById(R.id.password)
        loginButton = findViewById(R.id.login)
        progress = findViewById(R.id.progress)
        error = findViewById(R.id.error)
        serverNote = findViewById(R.id.server_note)

        // While the keyboard is open, the card moves only as much as the active field needs: its bottom
        // edge stays above a line in the middle of the screen, where keyboards don't reach, so the fields
        // above it stay in view. With the keyboard closed the card stays where it is.
        val scroll = findViewById<android.widget.ScrollView>(R.id.login_scroll)
        val form = scroll.getChildAt(0)
        val phonePanel = findViewById<View>(R.id.phone_panel)
        var keyboardOpen = false
        fun place() {
            val field = currentFocus as? EditText
            val line = resources.displayMetrics.heightPixels * KEYBOARD_LINE
            val at = IntArray(2)
            val lift = if (!keyboardOpen || field == null) 0f else {
                scroll.scrollTo(0, 0)
                field.getLocationOnScreen(at)
                (at[1] + field.height - form.translationY - line).coerceAtLeast(0f)
            }
            form.animate().translationY(-lift).setDuration(GlintMotion.FORM_LIFT).start()
        }
        fun setKeyboard(open: Boolean) {
            if (open == keyboardOpen) return
            keyboardOpen = open
            phonePanel.animate().alpha(if (open) 0.18f else 1f).setDuration(GlintMotion.FORM_LIFT).start()
            scroll.post { place() }
        }
        val fields = listOf(name, server, username, password)
        fields.forEach { field ->
            (field as KeyboardEditText).onKeyboard = ::setKeyboard
            // The keyboard's Next key moves to the next field with the keyboard still open.
            field.setOnFocusChangeListener { _, hasFocus -> if (hasFocus && keyboardOpen) scroll.post { place() } }
        }
        // Newer Android versions also report the keyboard directly, which catches any other way of closing it.
        var reportedOpen = false
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(scroll) { _, insets ->
            val open = insets.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime())
            if (open != reportedOpen) {
                reportedOpen = open
                setKeyboard(open)
            }
            insets
        }
        // Moving away from the fields: the keyboard is gone.
        loginButton.onFocusChangeListener = View.OnFocusChangeListener { _, hasFocus -> if (hasFocus) setKeyboard(false) }

        loginButton.setOnClickListener { fromPhone = false; submit() }
        password.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                form.animate().translationY(0f).setDuration(GlintMotion.FORM_LIFT).start()
                submit()
                true
            } else {
                false
            }
        }

        // The eye (approved 6-12a): see the password you typed; remotes make typing mistakes easy.
        val eye = findViewById<TextView>(R.id.show_password)
        val pillSize = resources.getDimensionPixelSize(R.dimen.g_pill_height)
        val symbolSide = (pillSize - resources.getDimensionPixelSize(R.dimen.g_symbol)) / 2
        eye.setTag(R.id.focus_fx, true)   // a pill turns white; it does not rise or glow (30 Nov: it did both)
        eye.layoutParams = eye.layoutParams.apply { width = pillSize; height = pillSize }
        eye.minHeight = 0
        fun drawEye(shown: Boolean) {
            eye.text = ""
            Glint.setSymbol(eye, if (shown) R.drawable.ic_g_eye_off else R.drawable.ic_g_eye, androidx.core.content.ContextCompat.getColorStateList(this, R.color.g_symbol_tint))
            eye.compoundDrawablePadding = 0
            eye.setPadding(symbolSide, 0, symbolSide, 0)
            eye.contentDescription = if (shown) "Hide the password" else "Show the password"
        }
        // The password hint in Glint's own letters (a password field falls back to a typewriter font).
        password.typeface = username.typeface
        drawEye(false)
        eye.setOnClickListener {
            val hidden = password.inputType and InputType.TYPE_TEXT_VARIATION_PASSWORD != 0
            password.inputType = InputType.TYPE_CLASS_TEXT or
                if (hidden) InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD else InputType.TYPE_TEXT_VARIATION_PASSWORD
            password.typeface = username.typeface
            password.setSelection(password.text.length)
            drawEye(hidden)
        }

        // No http:// needed; a pasted full link fills username and password at once, and says so (6-12a).
        server.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(s: android.text.Editable?) {
                clearProblem(server)
                val parsed = parseServerInput(s?.toString().orEmpty())
                if (parsed?.username != null && parsed.password != null) {
                    if (username.text.toString() != parsed.username) username.setText(parsed.username)
                    if (password.text.toString() != parsed.password) password.setText(parsed.password)
                    serverNote.text = Glint.symbolText(this@LoginActivity, R.drawable.ic_g_check, "  Username and password filled from the link", (serverNote.textSize * 1.2f).toInt(), NOTE_BLUE)
                    serverNote.setTextColor(NOTE_BLUE); serverNote.visibility = View.VISIBLE
                } else if (serverNote.currentTextColor == NOTE_BLUE) serverNote.visibility = View.GONE
            }
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, af: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
        })
        for (f in listOf(username, password)) f.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(s: android.text.Editable?) { clearProblem(f) }
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, af: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
        })

        val editId = intent.getStringExtra(EXTRA_PLAYLIST_ID)
        editing = editId?.let { id -> prefs.playlists().firstOrNull { it.id == id } }
        editing?.let { p ->
            findViewById<TextView>(R.id.heading).text = "Edit playlist"
            name.setText(p.name)
            server.setText(p.base)
            username.setText(p.username)
            password.setText(p.password)
            loginButton.text = "Save"
        }
        // Adding: the name is asked on the Ready card after the check; the highlight starts on Server (6-12a).
        // Editing: the same page with Save and no steps line (6-12d).
        // The page uses the whole width, adding or editing (30 Nov: everything sat on the left with the right half empty).
        findViewById<View>(R.id.login_panels).let { it.layoutParams = it.layoutParams.apply { width = android.view.ViewGroup.LayoutParams.MATCH_PARENT } }
        // Both panels the same height (the taller one sets it), so the page reads as one block.
        findViewById<View>(R.id.phone_panel).let { it.layoutParams = (it.layoutParams as android.widget.LinearLayout.LayoutParams).apply { width = 0; weight = 1f; height = android.view.ViewGroup.LayoutParams.MATCH_PARENT } }
        findViewById<View>(R.id.form_panel).let { it.layoutParams = (it.layoutParams as android.widget.LinearLayout.LayoutParams).apply { width = 0; weight = 1f } }
        // A tablet or phone types here itself: no "with your phone" way (owner, 15 Dec: that way is for TVs only).
        // The form alone, in the middle, no wider than a form reads well.
        if (Device.isTouch(this)) {
            findViewById<View>(R.id.phone_panel).visibility = View.GONE
            (findViewById<View>(R.id.login_panels) as? android.widget.LinearLayout)?.gravity = android.view.Gravity.CENTER_HORIZONTAL
            findViewById<View>(R.id.form_panel).let { it.layoutParams = (it.layoutParams as android.widget.LinearLayout.LayoutParams).apply { width = (560 * resources.displayMetrics.density).toInt(); weight = 0f } }
            findViewById<TextView>(R.id.form_title).text = if (editing != null) "Edit your playlist" else "Type your playlist's details"
        }
        // The highlight's path: Server, Username, Password, Next; the eye beside Password; Restore beside Next.
        password.nextFocusDownId = R.id.login
        eye.nextFocusDownId = R.id.login
        eye.nextFocusRightId = R.id.show_password
        loginButton.nextFocusUpId = R.id.password
        if (editing == null) {
            name.visibility = View.GONE
            loginButton.nextFocusRightId = R.id.restore_backup
            findViewById<TextView>(R.id.restore_backup).apply {
                nextFocusUpId = R.id.password
                nextFocusRightId = R.id.restore_backup
                nextFocusLeftId = R.id.login
                visibility = View.VISIBLE
                setTag(R.id.focus_fx, true)
                setOnClickListener {
                    // Restore lives on the playlists page: it opens there (also when this page came from Settings).
                    PlaylistsActivity.restoreAsked = true
                    startActivity(PlaylistsActivity.manageIntent(this@LoginActivity).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
                    finish()
                }
            }
        }
        drawSteps(editing == null)
        setUpKeyboard()
        (if (editing == null) server else name).requestFocus()
        // The phone way shows straight away: nothing to press before scanning.
        if (!Device.isTouch(this)) window.decorView.post { openPhone() }
    }

    // ---- Package 5, item 1 (approved 2026-11-13): add or edit a playlist from the phone ----

    private var phone: PhonePage? = null
    private var phoneCard: DiagUi.Card? = null
    /** What the phone page shows after Send: the TV's answer. */
    @Volatile private var phoneStatus = ""
    /** The phone page's answer: null while the TV checks, then a tick or a cross. */
    @Volatile private var phoneOk: Boolean? = null

    /**
     * The phone panel on the left: a QR code for this TV's own little page (home Wi-Fi only, once,
     * for 5 minutes), the steps, the time left and the TV's answer. When the time is up a pill
     * makes a new code.
     */
    private fun openPhone() {
        phone?.stop()
        phoneStatus = ""
        phoneOk = null
        // The phone's own box inside the panel: Glint's keyboard hides the whole box while it is open, so a line that
        // shows later (New code, the TV's answer) can never land among the keys (owner, 30 Nov).
        val outer = findViewById<android.widget.LinearLayout>(R.id.phone_panel)
        val panel = outer.findViewWithTag<android.widget.LinearLayout>("phone-box") ?: android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            tag = "phone-box"
            outer.addView(this, 0, android.widget.LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT))
            if (::keyboard.isInitialized && keyboard.isOpen) visibility = View.GONE
        }
        panel.removeAllViews()
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        var into: android.widget.LinearLayout = panel
        fun text(t: String, style: Int, color: Int? = null, top: Int = 0) = TextView(this).apply {
            text = t
            androidx.core.widget.TextViewCompat.setTextAppearance(this, style)
            color?.let { setTextColor(it) }
            setPadding(0, dp(top), 0, 0)
            into.addView(this)
        }
        val title = text(if (editing != null) "Edit it on your phone" else "Easiest: with your phone", R.style.GText_Title)
        title.textSize = 20f
        Glint.setSymbol(title, R.drawable.ic_g_phone, android.content.res.ColorStateList.valueOf(themeColor(R.attr.appText)))
        val page = PhonePage(PHONE_PORT, 5 * 60_000L, handle = { path, method, fields, _ -> phoneAnswer(path, method, fields) })
        val url = page.address()
        if (url == null || !page.start()) {
            text("The phone page needs the TV on your home Wi-Fi. Type the details on the right instead.", R.style.GText_Body, themeColor(R.attr.appTextSecondary), 12)
            return
        }
        phone = page
        if (BuildConfig.DEBUG) android.util.Log.d("PlaylistPhone", "page /p/${page.token}")
        val qr = android.widget.ImageView(this).apply {
            setImageBitmap(PhonePage.qr(url, dp(168)))
            // A white tile around the code, so phones read it easily.
            setBackgroundColor(0xFFFFFFFF.toInt())
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        run {
            // The code and its steps side by side, in the middle of the panel's height.
            val row = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL }
            panel.addView(row, android.widget.LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(18) })
            row.addView(qr, android.widget.LinearLayout.LayoutParams(dp(184), dp(184)))
            into = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL }
            row.addView(into, android.widget.LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(22) })
        }
        text("1  Scan the code with your phone", R.style.GText_Body)
        text("2  Fill in the details, or paste an M3U link", R.style.GText_Body, top = 6)
        text("3  Tap Send to TV", R.style.GText_Body, top = 6)
        text("Same Wi-Fi as this TV · no camera? open", R.style.GText_Label, top = 12)
        text(url, R.style.GText_Label, themeColor(R.attr.appText))
        val timer = text("Works once · 5:00 left", R.style.GText_Label, top = 4)
        val status = text("", R.style.GText_Body, themeColor(R.attr.appGold), 8).apply { visibility = View.GONE }
        into = panel
        val again = Glint.pill(this, "New code", R.drawable.ic_g_refresh).apply {
            visibility = View.GONE
            setOnClickListener { openPhone() }
        }
        panel.addView(again, android.widget.LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })
        val tick = object : Runnable {
            override fun run() {
                if (phone !== page || isFinishing) return
                val left = (page.endsAt - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0)
                timer.text = if (left == 0L) "This code has closed" else "Works once · ${left / 60_000}:${"%02d".format((left / 1000) % 60)} left"
                if (left == 0L && phoneOk != true) { qr.alpha = 0.15f; again.visibility = View.VISIBLE }
                if (phoneStatus.isNotEmpty()) {
                    status.text = phoneStatus; status.visibility = View.VISIBLE
                    // A phone has the page open (6-12a): a calm green line; the TV's answers stay gold.
                    status.setTextColor(if (phoneStatus == PHONE_TYPING) 0xFF9FE8C0.toInt() else themeColor(R.attr.appGold))
                }
                window.decorView.postDelayed(this, 1000)
            }
        }
        window.decorView.post(tick)
    }

    /** The phone page: the form (server and username filled when editing, never the password), then the TV's answer. */
    private fun phoneAnswer(path: String, method: String, fields: Map<String, String>): PhonePage.Response {
        if (path == "/status") return PhonePage.Response(phoneResult(), "text/plain; charset=utf-8")
        if (method != "POST" && phoneOk == null && phoneStatus.isEmpty()) phoneStatus = PHONE_TYPING
        if (method == "POST") {
            val m3u = fields["m3u"].orEmpty().trim()
            val srv = fields["server"].orEmpty().trim()
            // Editing: the phone is never shown what is saved; a box left empty keeps what the TV has.
            val edit = editing != null
            val nothing = m3u.isEmpty() && srv.isEmpty() && fields["user"].isNullOrBlank() && fields["pass"].isNullOrEmpty() && fields["name"].isNullOrBlank()
            if (edit && nothing) return PhonePage.Response(phoneForm("Type what should change. Boxes left empty keep what the TV has."))
            if (!edit && m3u.isEmpty() && (srv.isEmpty() || fields["user"].isNullOrBlank() || fields["pass"].isNullOrEmpty())) {
                return PhonePage.Response(phoneForm("Fill in the server, username and password, or paste an M3U link."))
            }
            phoneStatus = "Received · the TV is checking the login…"
            phoneOk = null
            window.decorView.post {
                fields["name"]?.trim()?.takeIf { it.isNotEmpty() }?.let { name.setText(it) }
                if (m3u.isNotEmpty() || srv.isNotEmpty() || !edit) server.setText(m3u.ifEmpty { srv })
                // A link that is only the server's address, with the name and password typed below: both are used.
                val typedUser = fields["user"].orEmpty().trim()
                val typedPass = fields["pass"].orEmpty()
                if ((m3u.isEmpty() && !edit) || typedUser.isNotEmpty()) username.setText(typedUser)
                if ((m3u.isEmpty() && !edit) || typedPass.isNotEmpty()) password.setText(typedPass)
                Diag.log("account", "playlist details received from the phone")
                fromPhone = true
                if (keyboard.isOpen) keyboard.close(false)
                submit()
            }
            return PhonePage.Response(PhonePage.page("Sent", "<div id=s>${phoneResult()}</div>" +
                "<p class=small>The TV's answer shows here. Keep this page open for a moment.</p>",
                "const t=setInterval(()=>fetch(location.pathname.replace(/[/]?$/,'/status')).then(r=>r.text()).then(h=>{s.innerHTML=h;if(h.indexOf('res good')>=0)clearInterval(t)}).catch(()=>{}),1500)",
                symbol = "playlist", heading = "Sent to your TV"))
        }
        return PhonePage.Response(phoneForm(null))
    }

    private fun phoneForm(problem: String?): String {
        val e = editing
        fun v(s: String?) = PhonePage.esc(s.orEmpty())
        return PhonePage.page(
            "Add playlist",
            (problem?.let { PhonePage.result(false, it) } ?: if (e != null) "<p>Type only what should change. Boxes left empty keep what the TV has.</p>" else "<p>Paste the link your provider sent you, or type its details.</p>") +
                "<form method=post class=card>" +
                "<label>The link from your provider</label><textarea name=m3u rows=3 placeholder='Paste the whole link here' autocomplete=off autocapitalize=off autocorrect=off spellcheck=false></textarea>" +
                "<div class=or>or type the details</div>" +
                "<label>Server</label><input name=server placeholder='http://example.com:8080' autocomplete=off autocapitalize=off autocorrect=off spellcheck=false>" +
                "<label>Username</label><input name=user autocomplete=off autocapitalize=off autocorrect=off spellcheck=false>" +
                "<label>Password</label><input name=pass type=password autocomplete=off>" +
                "<label>Name (optional)</label><input name=name value='${v(e?.name)}' placeholder='Home, Family…' autocomplete=off>" +
                "<button>Send to TV</button></form>" + PhonePage.foot(" This page works once, for 5 minutes."),
            symbol = "playlist", heading = if (e != null) "Edit playlist" else "Add a playlist",
        )
    }

    override fun onDestroy() {
        cards?.dismiss()
        phone?.stop()
        super.onDestroy()
    }

    private fun submit() {
        if (checkJob?.isActive == true) return
        clearProblem(server); clearProblem(username); clearProblem(password)
        val parsed = parseServerInput(server.text.toString())
        if (parsed == null) {
            problem(server, "Type the server address from your provider, for example example.com:8080")
            return
        }
        // A pasted full link carries its own username and password.
        val user = parsed.username ?: username.text.toString().trim()
        val pass = parsed.password ?: password.text.toString()
        server.setText(parsed.base)
        username.setText(user)
        password.setText(pass)
        if (user.isEmpty()) { problem(username, "Type your username"); return }
        if (pass.isEmpty()) { problem(password, "Type your password"); return }
        val displayName = name.text.toString().trim().ifEmpty { editing?.name ?: AddPlaylistCards.suggestedName(parsed.base) }
        // Re-adding the same login updates it instead of creating a duplicate.
        val id = editing?.id
            ?: prefs.playlists().firstOrNull { it.base == parsed.base && it.username == user }?.id
            ?: System.currentTimeMillis().toString(36)
        login(Playlist(id, displayName, parsed.base, user, pass))
    }

    private fun login(playlist: Playlist) {
        setBusy(true)
        error.visibility = View.GONE
        val card = cards ?: AddPlaylistCards(this).also { cards = it }
        card.onCancel = { checkJob?.cancel(); setBusy(false) }
        card.checking()
        checkJob = lifecycleScope.launch {
            try {
                val api = XtreamApi(playlist.toAccount(), cacheDir)
                val info = api.userInfo()
                val problem = accountProblem(info)
                if (problem != null) {
                    card.dismiss()
                    setBusy(false)
                    when {
                        !info.auth -> problem(password, "Wrong username or password. Check them and try again.")
                        problem.startsWith("Subscription expired") -> problem(null, "This account has expired. Your provider can renew it.")
                        else -> problem(null, "This account is not active ($problem). Your provider can help.")
                    }
                    return@launch
                }
                if (phone != null) { phoneStatus = "Logged in · " + (info.expDate?.let { "expires " + java.text.SimpleDateFormat("MMM yyyy", java.util.Locale.US).format(java.util.Date(it * 1000)) } ?: "no expiry date") + ". You can close this page."; phoneOk = true }
                phone?.let { p -> window.decorView.postDelayed({ p.stop() }, 10_000) }
                val host = android.net.Uri.parse(playlist.base).host ?: playlist.base
                if (editing != null) {
                    card.works(host, info, "Save") { card.dismiss(); finishLogin(playlist, api, info) }
                } else {
                    card.works(host, info, "Next") {
                        val several = prefs.playlists().any { it.id != playlist.id }
                        card.ready(playlist, playlist.name, several) { chosen -> finishLogin(playlist.copy(name = chosen), api, info) }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                card.dismiss()
                setBusy(false)
                val (message, underServer) = AddPlaylistCards.problemOf(this@LoginActivity, e)
                Diag.log("account", "playlist check failed: ${e.javaClass.simpleName}")
                problem(if (underServer) server else if (message.startsWith("Wrong")) password else null, message)
            }
        }
    }

    /** Saves the checked playlist and goes on: the library code page once (first playlist), else Home. */
    private fun finishLogin(playlist: Playlist, api: XtreamApi, info: UserInfo) {
        val wasNew = prefs.playlists().none { it.id == playlist.id }
        prefs.savePlaylist(playlist)
        prefs.activeId = playlist.id
        prefs.formats = info.formats.joinToString(",")
        prefs.saveInfo(playlist.id, info)
        Session.start(api, info)
        // The first playlist on a TV with no library code: "Have a library code?" before Home
        // (library by code, owner 25 Nov); asked once, then from Settings > Library.
        val next = if (prefs.playlists().size == 1 && GlintLibraryActivity.shouldAsk(this@LoginActivity)) GlintLibraryActivity.intent(this@LoginActivity, setup = true)
            // A playlist added on a TV with a family library code (owner approved 6 Dec): only what is missing downloads.
            else if (wasNew && NewPlaylistJob.wanted(this@LoginActivity)) GlintNewPlaylistActivity.intent(this@LoginActivity)
            else Intent(this@LoginActivity, HomeActivity::class.java)
        startActivity(next.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        finish()
    }

    private fun setBusy(busy: Boolean) {
        progress.visibility = View.GONE
        loginButton.text = if (editing != null) "Save" else "Next"
        loginButton.isEnabled = !busy
    }

    /**
     * A plain-words problem (6-12c): under Server, or under the buttons; the wrong field gets a soft red outline and
     * the highlight, and what was typed stays.
     */
    private fun problem(field: EditText?, message: String) {
        if (field === server) {
            serverNote.text = message; serverNote.setTextColor(NOTE_RED); serverNote.visibility = View.VISIBLE
        } else {
            error.text = message; error.visibility = View.VISIBLE
        }
        if (field != null) { field.setBackgroundResource(R.drawable.bg_glass_input_error); field.requestFocus() } else loginButton.requestFocus()
        // Sent from the phone: the answer shows there too, so it can be fixed and sent again.
        if (fromPhone && phone?.running == true) { phoneStatus = message; phoneOk = false }
    }

    private fun clearProblem(field: EditText) {
        field.setBackgroundResource(R.drawable.bg_glass_input)
        if (field === server && serverNote.currentTextColor == NOTE_RED) serverNote.visibility = View.GONE
        if (field !== server) error.visibility = View.GONE
    }

    /** 1 Your playlist - 2 Family library code - 3 Keys (optional); step 2 says Already set when this TV has a code. */
    /** Glint's keyboard on every field: OK on a field opens it in the phone panel's place; the TV's own never shows. */
    private fun setUpKeyboard() {
        val list = ArrayList<GlintKeyboard.Field>()
        if (editing != null) list += GlintKeyboard.Field("Name", name)
        list += GlintKeyboard.Field("Server", server, address = true)
        list += GlintKeyboard.Field("Username", username)
        list += GlintKeyboard.Field("Password", password, secret = true)
        val phonePanel = findViewById<android.widget.LinearLayout>(R.id.phone_panel)
        val formPanel = findViewById<android.widget.LinearLayout>(R.id.form_panel)
        val title = findViewById<TextView>(R.id.form_title)
        val buttons = findViewById<View>(R.id.login_buttons)
        val eye = findViewById<View>(R.id.show_password)
        val help = TextView(this).apply {
            androidx.core.widget.TextViewCompat.setTextAppearance(this, R.style.GText_Label)
            text = "Arrows pick a key · OK types it\nBack deletes · Back on an empty line closes\nHold OK on a letter: a capital\nThe remote's number keys type too"
            setLineSpacing(0f, 1.35f)
            visibility = View.GONE
        }
        typingHelp = help
        formPanel.addView(help, android.widget.LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = (14 * resources.displayMetrics.density).toInt() })
        fun typing(on: Boolean, f: GlintKeyboard.Field) {
            // While typing the keyboard gets more of the width; the three details stay in view beside it.
            phonePanel.layoutParams = (phonePanel.layoutParams as android.widget.LinearLayout.LayoutParams).apply { weight = if (on) 1.9f else 1f }
            title.text = if (on) "Your details" else "Or type it here"
            buttons.visibility = if (on) View.GONE else View.VISIBLE
            help.visibility = if (on) View.VISIBLE else View.GONE
            for (x in list) {
                x.edit.setBackgroundResource(if (on && x === f) R.drawable.bg_glass_input_on else R.drawable.bg_glass_input)
                // The highlight stays on the keys while typing.
                x.edit.isFocusable = !on; x.edit.isFocusableInTouchMode = !on
            }
            eye.isFocusable = !on
        }
        keyboard = GlintKeyboard(this, phonePanel, list, onOpen = { f -> typing(true, f) }, onClose = { f, done ->
            typing(false, f)
            if (done) loginButton.requestFocus() else f.edit.requestFocus()
        })
        // A tablet or phone types with its own keyboard (Glint's sits in the phone panel, which is not shown there).
        if (Device.isTouch(this)) return
        for (f in list) {
            (f.edit as? KeyboardEditText)?.onKeyboard = null
            f.edit.showSoftInputOnFocus = false
            f.edit.setOnClickListener { keyboard.open(f) }
        }
    }

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (::keyboard.isInitialized && keyboard.handleKey(event)) return true
        return super.dispatchKeyEvent(event)
    }

    private fun drawSteps(showSteps: Boolean) {
        val line = findViewById<android.widget.LinearLayout>(R.id.steps_line)
        line.removeAllViews()
        line.visibility = if (showSteps) View.VISIBLE else View.GONE
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        // The approved page's order (6-12a, 30 Nov: the steps sat on the logo and the centred title): the logo, the
        // steps under it, the title on the left under the steps, then the two panels. No subtitle (as drawn).
        (line.layoutParams as android.widget.FrameLayout.LayoutParams).topMargin = dp(100)
        val edge = resources.getDimensionPixelSize(R.dimen.g_edge)
        (findViewById<android.widget.ScrollView>(R.id.login_scroll).getChildAt(0) as android.widget.LinearLayout).apply {
            gravity = android.view.Gravity.START or android.view.Gravity.TOP
            setPadding(edge, dp(if (showSteps) 132 else 96), edge, dp(24))
        }
        findViewById<TextView>(R.id.heading).setPadding(0, 0, 0, dp(18))
        findViewById<View>(R.id.login_subtitle).visibility = View.GONE
        if (!showSteps) return
        val hasCode = LibraryCode.saved(this) != null
        fun step(n: Int, label: String, on: Boolean, done: Boolean, extra: String? = null) {
            val ring = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                when {
                    on -> setColor(themeColor(R.attr.appAccent))
                    done -> { setColor(0x334CD98A); setStroke(dp(1), 0x994CD98A.toInt()) }
                    else -> setStroke(dp(1), 0x40FFFFFF)
                }
            }
            val dot: View = if (done) android.widget.ImageView(this).apply {
                setImageDrawable(androidx.core.content.ContextCompat.getDrawable(this@LoginActivity, R.drawable.ic_g_check)?.mutate()?.apply { setTint(0xFF9FE8C0.toInt()) })
                scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                setPadding(dp(5), dp(5), dp(5), dp(5))
                background = ring
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            } else TextView(this).apply {
                gravity = android.view.Gravity.CENTER
                includeFontPadding = false
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(if (on) 0xFFFFFFFF.toInt() else 0xFF8D94A5.toInt())
                text = n.toString()
                background = ring
            }
            line.addView(dot, android.widget.LinearLayout.LayoutParams(dp(24), dp(24)).apply { rightMargin = dp(8) })
            line.addView(TextView(this).apply {
                text = label; setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTextColor(if (on) 0xFFF2F4F8.toInt() else 0xFF8D94A5.toInt())
            })
            if (extra != null) line.addView(TextView(this).apply { text = "  $extra"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); setTextColor(0xFF9FE8C0.toInt()) })
        }
        fun dash() = line.addView(TextView(this).apply { text = "  —  "; setTextColor(0xFF8D94A5.toInt()) })
        step(1, "Your playlist", on = true, done = false)
        dash()
        step(2, "Family library code", on = false, done = hasCode, extra = if (hasCode) "Already set" else null)
        dash()
        // Step 3 is the keys page (GlintKeysActivity): done when this TV has both keys, as that page is then skipped.
        val hasKeys = !KeysStep.needed(Tmdb.hasKey, Ratings.hasKey)
        step(3, "Keys (optional)", on = false, done = hasKeys, extra = if (hasKeys) "Already added" else null)
    }

    /** The phone page's answer box: waiting, a tick, or a cross with Try again. */
    private fun phoneResult(): String = when (phoneOk) {
        true -> PhonePage.result(true, PhonePage.esc(phoneStatus))
        false -> PhonePage.result(false, PhonePage.esc(phoneStatus)) + "<button onclick=\"location.href=location.pathname\">Try again</button>"
        null -> "<div class='res wait'>${PhonePage.icon("phone")}<span>${PhonePage.esc(phoneStatus.ifEmpty { "The TV is checking the login…" })}</span></div>"
    }
}
