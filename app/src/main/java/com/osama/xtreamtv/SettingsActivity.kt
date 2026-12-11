package com.osama.xtreamtv

import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import com.osama.xtreamtv.SettingsUi.dp
import coil.load

/** The line to put the highlight back on after a look change rebuilds the screen. */
private var pendingFocus: String? = null

/**
 * Settings (Glint 3.0, approved 27 Nov: .uitest/mockups/settings/v3 and v4). Find a setting and eight groups on
 * the left; the open group's lines in the middle, each a value with an arrow (OK opens a short list with a tick)
 * or a switch; the help panel on the right says what the highlighted line does. Every setting of the old pages
 * is here; Text size is gone (owner, 27 Nov). A small dot follows a setting's name once it is no longer as it
 * came, and "Reset this section" ends each group.
 */
class SettingsActivity : AppCompatActivity() {

    override fun attachBaseContext(newBase: android.content.Context) = super.attachBaseContext(Look.wrap(newBase))

    // ---- What a group holds ----

    private class Help(val text: String, val picture: (() -> View?)? = null)

    private abstract class Item(val key: String, val title: String, val sub: String?, val help: Help?)
    private class Head(val icon: Int, title: String) : Item("", title, null, null)
    /** A value picked from a short list. [default]: the index it came with (the changed dot and Reset). */
    private class Choice(key: String, title: String, sub: String?, val names: List<String>, val index: () -> Int, val pick: (Int) -> Unit,
                         val default: Int?, help: Help?, val rebuild: Boolean = false, val notes: List<String?>? = null) : Item(key, title, sub, help)
    private class Toggle(key: String, title: String, sub: String?, val get: () -> Boolean, val set: (Boolean) -> Unit,
                         val default: Boolean?, help: Help?, val rebuild: Boolean = false) : Item(key, title, sub, help)
    /** OK does something or opens a page. [value]: quiet words on the right. */
    private class Open(key: String, title: String, sub: String?, val value: () -> CharSequence?, help: Help?, val danger: Boolean = false,
                       val arrow: Boolean = true, val onClick: (View) -> Unit) : Item(key, title, sub, help)
    /** Something to read (a phone, today's lookups); OK does nothing. */
    private class Info(key: String, title: String, sub: String?, val value: () -> CharSequence?, help: Help?) : Item(key, title, sub, help)
    /** Its own views (the looks, the accent dots, the library card, the buttons of Library data). */
    private class Custom(key: String, title: String, help: Help?, val build: (LinearLayout) -> Unit) : Item(key, title, null, help)

    /** A line that opens a short page of its own lines (Filling, Library data, Subtitle style, Problem report). */
    private class Page(key: String, title: String, sub: String?, val value: () -> CharSequence?, help: Help?, val items: () -> List<Item>) : Item(key, title, sub, help)

    /** Every item of a list, the lines of its short pages too. */
    private fun flat(items: List<Item>): List<Item> = items.flatMap { if (it is Page) listOf(it) + flat(it.items()) else listOf(it) }

    private class Group(val id: String, val name: String, val icon: Int, val sub: String, val items: () -> List<Item>)

    private lateinit var prefs: Prefs
    private lateinit var body: LinearLayout
    private lateinit var scroll: FocusScrollView
    private lateinit var helpPanel: LinearLayout
    private lateinit var find: EditText
    private lateinit var groups: List<Group>
    private val groupViews = HashMap<String, View>()
    private var open: Group? = null
    /** The short page open inside the group, if any. */
    private var page: Page? = null
    /** The lines drawn now, by key, with their item: refreshed after a pick without drawing the page again. */
    private val drawn = LinkedHashMap<String, Pair<Item, SettingsUi.Line?>>()
    private var focusMap = FocusMap { currentFocus }

    // ---- Files for Library data and the whole backup ----

    private val createLibrary = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) libraryWork("Backing up library data", false) { _, _ ->
            val tmp = java.io.File(cacheDir, "library-export.xtlib")
            try {
                Library.writePacked(this, tmp)
                contentResolver.openOutputStream(uri)?.use { out -> tmp.inputStream().use { it.copyTo(out) } } ?: throw java.io.IOException("The file couldn't be written")
            } finally {
                tmp.delete()
            }
            "Library data saved"
        }
    }
    private val openLibrary = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) restoreLibrary { tmp -> contentResolver.openInputStream(uri)?.use { input -> tmp.outputStream().use { input.copyTo(it) } } ?: throw java.io.IOException("The file couldn't be read") }
    }
    private var pendingSave: Pair<java.io.File, (String?) -> Unit>? = null
    private var pendingOpen: ((java.io.File?) -> Unit)? = null
    private val createBackup = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val (file, done) = pendingSave ?: return@registerForActivityResult
        pendingSave = null
        if (uri == null) { file.delete(); return@registerForActivityResult }
        Thread {
            val where = runCatching { contentResolver.openOutputStream(uri)?.use { o -> file.inputStream().use { it.copyTo(o, 64 * 1024) } } ?: throw java.io.IOException("Can't write there"); "" }.getOrNull()
            runOnUiThread { done(where) }
        }.start()
    }
    private val openBackup = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        val done = pendingOpen ?: return@registerForActivityResult
        pendingOpen = null
        if (uri == null) { done(null); return@registerForActivityResult }
        Thread {
            val copy = java.io.File(cacheDir, "backup-picked.xtb")
            val ok = runCatching { contentResolver.openInputStream(uri)?.use { i -> copy.outputStream().use { i.copyTo(it, 64 * 1024) } } != null }.getOrDefault(false)
            runOnUiThread { if (!ok) showToast(this, "Restore failed: can't read that file", android.widget.Toast.LENGTH_LONG) else done(copy) }
        }.start()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean = focusMap.handle(event) || super.dispatchKeyEvent(event)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (BuildConfig.GLINT_TEST) MainSampler.register(this)
        prefs = Prefs(this)
        Appearance.apply(this)
        setContentView(R.layout.activity_g_settings)
        // The keyboard waits for OK on Find a setting (the shared manifest asks for it at once).
        window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN or android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
        body = findViewById(R.id.settings_body)
        scroll = findViewById(R.id.settings_scroll)
        scroll.selfScroll = true
        helpPanel = findViewById(R.id.settings_help)
        find = findViewById(R.id.settings_find)
        groups = buildGroups()
        buildLeft()
        setupFind()
        setupFocusMap()
        clock()
        SettingsBackdrop.attach(this, findViewById(R.id.settings_root))
        val start = (savedInstanceState?.getString("group") ?: intent.getStringExtra(EXTRA_GROUP))?.let { id -> groups.firstOrNull { it.id == id } } ?: groups.first()
        val rebuilt = intent.getBooleanExtra(EXTRA_REBUILT, false)
        show(start)
        if (rebuilt) body.post {
            val landed = pendingFocus?.let { k -> focusKey(k) } == true
            pendingFocus = null
            if (!landed) firstLine()?.requestFocus()
        } else groupViews[start.id]?.requestFocus()
        if (rebuilt) closePrevious()
        // Test builds: "adb shell setprop debug.glint.selfcheck 1", then open Settings (the walk does it).
        if (BuildConfig.GLINT_TEST && runCatching { Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, "debug.glint.selfcheck") as String }.getOrNull() == "1") body.post { selfCheck() }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // Found lines showing: Back clears the search first; on a line, Back goes to its group first.
                when {
                    find.text.isNotEmpty() -> { find.setText(""); find.requestFocus() }
                    page != null -> closePage()
                    body.hasFocus() -> open?.let { groupViews[it.id]?.requestFocus() } ?: finish()
                    else -> finish()
                }
            }
        })
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        open?.let { outState.putString("group", it.id) }
    }

    override fun onResume() {
        super.onResume()
        // A phone joining or leaving shows here straight away.
        PhonePanel.onChange = { if (open?.id == "phone" && hasWindowFocus()) reshow() }
        if (open?.id == "lib") { libraryLine?.start(); startTicker(); if (LibraryCode.saved(this) != libDrawnCode) reshow() }
        if (::body.isInitialized) refreshAll()
    }

    override fun onPause() {
        libraryLine?.stop()
        PhonePanel.onChange = null
        body.removeCallbacks(ticker)
        super.onPause()
    }

    private fun clock() {
        val view = findViewById<TextView>(R.id.settings_clock)
        val tick = object : Runnable {
            override fun run() { view.text = GlintTopBar.clockText(this@SettingsActivity); view.postDelayed(this, 20_000) }
        }
        tick.run()
    }

    // ---- Look changes: a new Settings opens over this one, then this one closes (no black flash) ----

    override fun recreate() {
        // Every look change comes through here: the pages behind Settings draw themselves again when shown.
        Appearance.lookVersion++
        previous = java.lang.ref.WeakReference(this)
        startActivity(
            android.content.Intent(this, SettingsActivity::class.java)
                .putExtra(EXTRA_GROUP, (open ?: groups.first()).id)
                .putExtra(EXTRA_REBUILT, true)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NO_ANIMATION),
        )
        overridePendingTransition(0, 0)
    }

    private fun closePrevious() {
        val decor = window.decorView
        decor.viewTreeObserver.addOnDrawListener(object : android.view.ViewTreeObserver.OnDrawListener {
            override fun onDraw() {
                decor.post {
                    decor.viewTreeObserver.removeOnDrawListener(this)
                    val old = previous?.get()
                    previous = null
                    if (old != null && old !== this@SettingsActivity && !old.isFinishing) {
                        old.finish()
                        old.overridePendingTransition(0, 0)
                    }
                }
            }
        })
    }

    companion object {
        private const val EXTRA_GROUP = "group"

        /** Settings opened at one line of a group (the problem window's Connection check, step 6). */
        fun openAt(context: android.content.Context, group: String, line: String): android.content.Intent {
            pendingFocus = line
            return android.content.Intent(context, SettingsActivity::class.java).putExtra(EXTRA_GROUP, group)
        }
        private const val EXTRA_REBUILT = "rebuilt"
        private var previous: java.lang.ref.WeakReference<SettingsActivity>? = null
    }

    // ---- The left column ----

    private fun buildLeft() {
        val column = findViewById<LinearLayout>(R.id.settings_groups)
        for (g in groups) {
            val v = SettingsUi.group(this, g.name, g.icon)
            v.tag = "group_${g.id}"
            v.setOnFocusChangeListener { _, has -> if (has && find.text.isEmpty()) show(g) }
            v.setOnClickListener { if (find.text.isNotEmpty()) find.setText(""); show(g); firstLine()?.requestFocus() }
            column.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(37)).apply { bottomMargin = dp(11) })
            groupViews[g.id] = v
        }
    }

    /** Left from a line: its group. Right from the left column: the first line. */
    private fun setupFocusMap() {
        val left = focusMap.section { listOf(find) + groups.mapNotNull { groupViews[it.id] } }
        val right = focusMap.section(searchInside = true) { listOf(body) }
        left.exits[View.FOCUS_RIGHT] = { firstLine() }
        right.exits[View.FOCUS_LEFT] = { if (find.text.isNotEmpty()) find else if (page != null) { closePage(); null } else open?.let { groupViews[it.id] } }
    }

    private fun firstLine(): View? {
        fun first(v: View): View? {
            if (v.isFocusable && v.visibility == View.VISIBLE) return v
            if (v is ViewGroup) for (i in 0 until v.childCount) first(v.getChildAt(i))?.let { return it }
            return null
        }
        return first(body)
    }

    private fun focusKey(key: String): Boolean = body.findViewWithTag<View>(key)?.requestFocus() == true

    // ---- Find a setting ----

    private fun setupFind() {
        find.showSoftInputOnFocus = false
        find.setOnClickListener {
            find.showSoftInputOnFocus = true
            val imm = getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
            imm.showSoftInput(find, 0)
        }
        find.setOnFocusChangeListener { _, has -> if (!has) find.showSoftInputOnFocus = false; if (has) SettingsUi.help(helpPanel, "Find a setting", "Type a word, like \"subtitles\" or \"sound\". Lines from every group come up, with their group on the right; OK goes to that line.", null) }
        find.setOnEditorActionListener { _, _, _ ->
            (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(find.windowToken, 0)
            firstLine()?.requestFocus()
            true
        }
        find.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val q = s?.toString()?.trim().orEmpty()
                if (q.isEmpty()) open?.let { g -> open = null; show(g) } else showFound(q)
            }
        })
    }

    private fun showFound(q: String) {
        body.removeCallbacks(ticker)
        libraryLine?.stop(); libraryLine = null
        for (g in groups) groupViews[g.id]?.let { mark(it, false) }
        body.removeAllViews()
        drawn.clear()
        val words = q.lowercase().split(' ').filter { it.isNotBlank() }
        val found = groups.flatMap { g -> g.items().flatMap { top -> if (top is Page) listOf(top to top) + flat(top.items()).map { top to it } else listOf(null to top) }
            .filter { (_, it) -> it !is Head && it.title.isNotEmpty() }.map { (pg, it) -> Triple(g, pg, it) } }
            .filter { (_, _, it) -> val text = (it.title + " " + (it.sub ?: "")).lowercase(); words.all { w -> w in text } }
        body.addView(SettingsUi.head(this, R.drawable.ic_g_search, if (found.isEmpty()) "Nothing found for \"$q\"" else "${found.size} settings for \"$q\""))
        found.forEachIndexed { i, (g, pg, it) ->
            if (i > 0) body.addView(SettingsUi.hairline(this))
            val line = SettingsUi.line(this, it.title, it.sub, opens = true)
            line.value.text = if (pg != null && pg !== it) "${g.name} · ${pg.title}" else g.name
            line.value.visibility = View.VISIBLE
            line.root.tag = "found_${g.id}_${it.key}"
            line.root.setOnClickListener { _ ->
                find.setText("")
                show(g)
                if (pg != null && pg !== it) openPage(pg)
                body.post { if (!focusKey(it.key)) firstLine()?.requestFocus() }
            }
            line.root.setOnFocusChangeListener { v, has -> if (has) { calmScroll(v); it.help?.let { h -> SettingsUi.help(helpPanel, it.title, h.text, h.picture?.invoke()) } } }
            body.addView(line.root)
        }
        open = open ?: groups.first()
        scroll.scrollTo(0, 0)
    }

    // ---- Showing a group ----

    private fun mark(v: View, on: Boolean) {
        v.isActivated = on
        v.findViewWithTag<View>("open_dot")?.visibility = if (on) View.VISIBLE else View.INVISIBLE
    }

    private fun show(g: Group) {
        if (open === g && body.childCount > 0 && find.text.isEmpty()) return
        open = g
        for (other in groups) groupViews[other.id]?.let { mark(it, other === g) }
        body.removeCallbacks(ticker)
        libraryLine?.stop(); libraryLine = null
        body.removeAllViews()
        drawn.clear()
        page = null
        fadeIn()
        body.addView(SettingsUi.pageTitle(this, g.name, g.sub))
        render(g.items())
        scroll.scrollTo(0, 0)
        groupHelp(g)
        if (g.id == "lib") startTicker()
    }

    /** The lines of a group or a short page. A small heading straight under the title is left out (it repeated it). */
    private fun render(items: List<Item>) {
        var lastWasLine = false
        val list = if (items.firstOrNull() is Head) items.drop(1) else items
        for (item in list) {
            if (item is Head) { body.addView(SettingsUi.head(this, item.icon, item.title)); lastWasLine = false; continue }
            if (item is Custom) {
                val holder = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                item.build(holder)
                body.addView(holder)
                drawn[item.key] = item to null
                lastWasLine = false
                continue
            }
            if (lastWasLine) body.addView(SettingsUi.hairline(this))
            val line = drawLine(item)
            body.addView(line.root)
            lastWasLine = true
        }
    }

    /** A short page: "‹ group" over its title, then its lines; Back or Left goes back to its line in the group. */
    private fun openPage(p: Page) {
        val g = open ?: return
        page = p
        fadeIn()
        body.removeCallbacks(ticker)
        body.removeAllViews()
        drawn.clear()
        body.addView(SettingsUi.crumb(this, g.name))
        body.addView(SettingsUi.pageTitle(this, p.title, p.sub ?: ""))
        render(p.items())
        scroll.scrollTo(0, 0)
        if (g.id == "lib") startTicker()
        body.post { firstLine()?.requestFocus() }
    }

    private fun closePage() {
        val p = page ?: return
        val g = open ?: return
        // The highlight waits on the scroll view while the group is drawn again, never on the group (a jump).
        scroll.isFocusable = true
        scroll.requestFocus()
        open = null
        show(g)
        fadeIn()
        // Back where the page was opened from, that line on screen as it was (owner, 28 Nov: Back showed the group's
        // first lines). After the group is laid out: before, the line had no place yet and the focus fell to the top.
        scroll.post {
            val line = body.findViewWithTag<View>(p.key)
            if (line != null) {
                val r = android.graphics.Rect(0, 0, line.width, line.height)
                scroll.offsetDescendantRectToMyCoords(line, r)
                scroll.scrollTo(0, (r.top + scroll.scrollY - scroll.height / 3).coerceAtLeast(0))
                line.requestFocus()
            }
            scroll.isFocusable = false
        }
    }

    /** The page's words come in softly instead of jumping into place. */
    private fun fadeIn() {
        body.animate().cancel()
        body.alpha = 0f
        body.animate().alpha(1f).setDuration(GlintMotion.SETTINGS_IN).setInterpolator(GlintMotion.ARRIVE).start()
    }

    /** On a group, the help panel says something worth reading: what is changed here (approved 4). */
    private fun groupHelp(g: Group) {
        val changed = flat(g.items()).count { (it is Choice && it.default != null && it.index() != it.default) || (it is Toggle && it.default != null && it.get() != it.default) }
        SettingsUi.help(helpPanel, g.name, if (changed == 0) "${g.sub}. Everything here is as it came."
            else "${g.sub}. $changed setting${if (changed == 1) " is" else "s are"} changed from how it came, each with a small blue dot. Reset this section is at the end.", null)
    }

    /** Show the open group again (after a key window or an action changed what it shows), keeping the highlight. */
    private fun reshow() {
        val g = open ?: return
        val key = (currentFocus?.tag as? String)
        val y = scroll.scrollY
        val p = page
        groupViews[g.id]?.requestFocus()
        open = null
        show(g)
        if (p != null) (flat(g.items()).firstOrNull { it.key == p.key } as? Page)?.let { openPage(it) }
        scroll.scrollTo(0, y)
        if (key != null) body.post { if (!focusKey(key)) groupViews[g.id]?.requestFocus() }
    }

    private fun drawLine(item: Item): SettingsUi.Line {
        val line = when (item) {
            is Toggle -> SettingsUi.line(this, item.title, item.sub, switch = true)
            is Choice -> SettingsUi.line(this, item.title, item.sub, chooses = true)
            is Open -> SettingsUi.line(this, item.title, item.sub, opens = item.arrow, danger = item.danger)
            is Page -> SettingsUi.line(this, item.title, item.sub, opens = true)
            else -> SettingsUi.line(this, item.title, item.sub)
        }
        line.root.tag = item.key
        drawn[item.key] = item to line
        refresh(item, line)
        line.root.setOnFocusChangeListener { v, has ->
            hairlinesAround(v, has)
            if (has) { calmScroll(v); showHelp(item) }
        }
        when (item) {
            is Toggle -> line.root.setOnClickListener {
                item.set(!item.get())
                refresh(item, line)
                showHelp(item)
                if (item.rebuild) { pendingFocus = item.key; recreate() }
            }
            is Choice -> line.root.setOnClickListener { v -> openChoice(item, v) }
            is Open -> line.root.setOnClickListener { v -> item.onClick(v) }
            // The Lock page itself asks for the PIN (else anyone could turn the lock off there).
            is Page -> line.root.setOnClickListener { if (item.key == "lock") PinLock.guard(this, "to change the lock", true) { openPage(item) } else openPage(item) }
            is Info -> line.root.setOnClickListener { }
        }
        return line
    }

    private fun refresh(item: Item, line: SettingsUi.Line) {
        when (item) {
            is Toggle -> {
                line.title.text = SettingsUi.changedName(this, item.title, item.default != null && item.get() != item.default)
                line.switch?.on = item.get()
            }
            is Choice -> {
                val i = item.index()
                line.title.text = SettingsUi.changedName(this, item.title, item.default != null && i != item.default)
                // A value the list does not hold (review, 27 Nov): said as it is, never as the first choice.
                val name = item.names.getOrNull(i) ?: "Other"
                // Approved 3: a live sample beside Subtitle size, at the size chosen.
                line.value.text = if (item.key != "sub_size") name else android.text.SpannableStringBuilder("Aa   ").apply {
                    setSpan(android.text.style.RelativeSizeSpan(floatArrayOf(0.8f, 1f, 1.25f, 1.5f)[i.coerceIn(0, 3)]), 0, 2, 0)
                    setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 0, 2, 0)
                    append(name)
                }
                line.value.visibility = View.VISIBLE
            }
            is Open -> {
                val v = item.value(); line.value.text = v; line.value.visibility = if (v.isNullOrEmpty()) View.GONE else View.VISIBLE
                if (item.key.startsWith("avatar_")) prefs.playlists().firstOrNull { "avatar_${it.id}" == item.key }?.let { p ->
                    line.value.alpha = 1f
                    line.value.gravity = Gravity.CENTER
                    line.value.setTextColor(0xFFFFFFFF.toInt())
                    line.value.background = android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(0xFFFFFFFF.toInt()) }
                    line.value.layoutParams = (line.value.layoutParams as LinearLayout.LayoutParams).apply { width = dp(30); height = dp(30) }
                    Appearance.bindAvatar(line.value, prefs, p.id, p.name, letterSizeSp = 14f, emojiSizeSp = 16f)
                }
            }
            is Info -> { val v = item.value(); line.value.text = v; line.value.visibility = if (v.isNullOrEmpty()) View.GONE else View.VISIBLE }
            is Page -> {
                val changed = flat(item.items()).any { (it is Choice && it.default != null && it.index() != it.default) || (it is Toggle && it.default != null && it.get() != it.default) }
                line.title.text = SettingsUi.changedName(this, item.title, changed)
                val v = item.value(); line.value.text = v; line.value.visibility = if (v.isNullOrEmpty()) View.GONE else View.VISIBLE
            }
        }
    }

    private fun refreshAll() { for ((_, pair) in drawn) pair.second?.let { refresh(pair.first, it) } }

    /** The hairlines on either side of the highlighted line hide, so the white pill stands alone. */
    private fun hairlinesAround(v: View, has: Boolean) {
        val parent = v.parent as? ViewGroup ?: return
        val i = parent.indexOfChild(v)
        for (j in listOf(i - 1, i + 1)) parent.getChildAt(j)?.takeIf { it.layoutParams?.height == 1 }?.visibility = if (has) View.INVISIBLE else View.VISIBLE
    }

    /**
     * The list stays where it is while the highlight moves (owner, 27 Nov: the page moved with every press when
     * the highlight was held a third down). Only near the bottom or the top does the list move, just enough, and
     * it stops on a line's edge so no line is left half under the fade (suggestion 5 of the pictures).
     */
    private fun calmScroll(v: View) {
        if (edgeScroll(v)) return
        val r = android.graphics.Rect()
        v.getDrawingRect(r)
        body.offsetDescendantRectToMyCoords(v, r)
        val h = scroll.height
        if (h == 0) return
        val y = scroll.scrollY
        val upper = (h * 0.18f).toInt()
        val lower = (h * 0.80f).toInt()
        var target = when {
            r.bottom - y > lower -> y + (r.bottom - y - lower)
            r.top - y < upper -> y - (upper - (r.top - y))
            else -> return
        }
        if (target <= h / 4) target = 0
        else {
            // A whole line at the top: move on to the end of the line the top edge would cut.
            for (i in 0 until body.childCount) {
                val c = body.getChildAt(i)
                if (c.top < target && c.bottom > target) { target = if (target - c.top < c.bottom - target) c.top else c.bottom; break }
            }
        }
        if (target != y) moveTo(target)
    }

    /**
     * A key held down: the page follows the highlight at once, no slide (owner, 27 Nov: holding Down left soft shades
     * behind and the page took a second to turn round). One press: the soft slide.
     */
    private fun moveTo(y: Int) {
        if (RemoteHold.active) scroll.scrollTo(0, y.coerceIn(0, ((body.height - scroll.height).coerceAtLeast(0)))) else scroll.glideTo(y)
    }

    /** The highlight on the first or the last line: all the way up or down, so what is written above or below shows. */
    private fun edgeScroll(v: View): Boolean {
        val finder = android.view.FocusFinder.getInstance()
        return when {
            finder.findNextFocus(body, v, View.FOCUS_DOWN) == null -> { moveTo(Int.MAX_VALUE); true }
            finder.findNextFocus(body, v, View.FOCUS_UP) == null -> { moveTo(0); true }
            else -> false
        }
    }

    private fun showHelp(item: Item) {
        val h = item.help ?: return SettingsUi.help(helpPanel, item.title, item.sub ?: "", null)
        SettingsUi.help(helpPanel, item.title.ifEmpty { open?.name ?: "" }, h.text, h.picture?.invoke())
    }

    // ---- The short list a Choice opens (GlintList, like every list from a button) ----

    private fun openChoice(item: Choice, anchor: View) {
        lateinit var popup: PopupWindow
        val now = item.index()
        val panel = SettingsUi.choicePanel(this)
        panel.addView(SettingsUi.choiceHead(this, item.title))
        // Long lists (Sound in step) scroll inside the panel, a line at a time.
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroller = FocusScrollView(this).apply { isVerticalScrollBarEnabled = false; isVerticalFadingEdgeEnabled = true; setFadingEdgeLength(dp(24)); addView(list) }
        item.names.forEachIndexed { i, name ->
            // The explanation of each choice is in the help column beside the list (owner, 27 Nov), not under it.
            val line = SettingsUi.choiceLine(this, name, null, i == now)
            line.setOnFocusChangeListener { _, has ->
                if (!has) return@setOnFocusChangeListener
                val note = item.notes?.getOrNull(i)
                SettingsUi.help(helpPanel, "${item.title} · $name", note?.let { "$it. ${item.help?.text ?: ""}".trim() } ?: (item.help?.text ?: ""), item.help?.picture?.invoke())
            }
            line.setOnClickListener {
                popup.dismiss()
                if (i == item.index()) return@setOnClickListener
                item.pick(i)
                if (item.rebuild) { pendingFocus = item.key; recreate(); return@setOnClickListener }
                drawn[item.key]?.second?.let { refresh(item, it) }
                showHelp(item)
            }
            list.addView(line, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(2) })
        }
        val maxH = resources.displayMetrics.heightPixels - dp(140)
        panel.addView(scroller, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val w = dp(250)
        panel.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val h = panel.measuredHeight.coerceAtMost(maxH)
        popup = PopupWindow(panel, w, h, true).apply {
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0))
            elevation = dp(20).toFloat()
            setOnDismissListener { anchor.requestFocus() }
        }
        val at = IntArray(2).also { anchor.getLocationInWindow(it) }
        // On the right of the line, its top a little over the line (approved picture 2b).
        val x = at[0] + anchor.width - w
        val y = (at[1] + anchor.height / 2 - dp(30)).coerceIn(dp(40), resources.displayMetrics.heightPixels - h - dp(24))
        popup.showAtLocation(window.decorView, Gravity.TOP or Gravity.START, x, y)
        GlintList.appear(panel)
        list.post { list.getChildAt(now.coerceAtLeast(0))?.requestFocus() }
    }

    /** The same list for actions (remove a reminder, a phone, a key). */
    private fun openActions(anchor: View, lines: List<Triple<String, String?, () -> Unit>>) {
        if (lines.isEmpty()) return
        val column = GlintList.column(this)
        lateinit var popup: PopupWindow
        lines.forEachIndexed { i, (name, note, act) ->
            val line = GlintList.line(this, name, note) { popup.dismiss(); act() }
            line.setOnFocusChangeListener { _, has -> if (has) GlintList.showLine(column, i) }
            GlintList.add(column, line)
        }
        val (panel, shown) = GlintList.panel(this, column, resources.displayMetrics.heightPixels - dp(120))
        val w = dp(330)
        popup = PopupWindow(panel, w, GlintList.height(this, shown), true).apply {
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0))
            elevation = dp(16).toFloat()
            setOnDismissListener { if (anchor.isAttachedToWindow) anchor.requestFocus() }
        }
        val at = IntArray(2).also { anchor.getLocationInWindow(it) }
        val y = (at[1] - dp(8)).coerceIn(dp(40), resources.displayMetrics.heightPixels - GlintList.height(this, shown) - dp(24))
        popup.showAtLocation(window.decorView, Gravity.TOP or Gravity.START, at[0] + anchor.width - w, y)
        GlintList.appear(panel)
        column.post { column.getChildAt(0)?.requestFocus() }
    }

    // ---- Small helpers for the groups ----

    private fun <T> choice(key: String, title: String, sub: String?, options: List<Pair<T, String>>, get: () -> T, set: (T) -> Unit,
                           default: T?, help: Help?, rebuild: Boolean = false, notes: List<String?>? = null) =
        Choice(key, title, sub, options.map { it.second }, { options.indexOfFirst { it.first == get() } }, { i -> set(options[i].first) },
            default?.let { d -> options.indexOfFirst { it.first == d }.takeIf { it >= 0 } }, help, rebuild, notes)

    private fun reset(g: () -> Group) = Open("reset_${g().id}", "Reset this section", "Puts every ${g().name} setting back as it came", { null },
        Help("Every setting in this group goes back to how it came. Your playlists, My list, favourites, keys and library are not touched."), arrow = false) { _ ->
        confirm("Reset ${g().name}?", "Every setting in this group goes back to how it came.", "Reset") {
            var rebuild = false
            for (it in flat(g().items())) when (it) {
                is Choice -> if (it.default != null && it.index() != it.default) { it.pick(it.default); rebuild = rebuild || it.rebuild }
                is Toggle -> if (it.default != null && it.get() != it.default) { it.set(it.default); rebuild = rebuild || it.rebuild }
            }
            if (rebuild) recreate() else reshow()
        }
    }

    /** A question with the highlight on Cancel, so a second press of OK does nothing. */
    private fun confirm(title: String, message: String, yes: String, onYes: () -> Unit) =
        SettingsUi.ask(this, title, message, yes, danger = yes in setOf("Remove", "Clear", "Reset"), onYes = onYes)

    private fun n(v: Int) = "%,d".format(v)

    // ---- Self check (owner, 27 Nov: "check that all settings are doing things and are not empty") ----

    /**
     * Every line of every group: it has a name and a help text; every choice takes each of its values and gives it
     * back, every switch turns both ways; then each is put back as it was. The result goes to the log
     * ("GlintSettings"). A few lines are only read, not changed, because changing them starts work: the guide's two
     * lines download the guides again, and the fill's two switches restart the fill.
     */
    private fun selfCheck() {
        val skip = setOf("arabic_titles", "guide_shift", "r_fill", "r_fill_provider", "diag_keep", "diag_on", "diag_titles")
        val fails = ArrayList<String>()
        var lines = 0; var choices = 0; var toggles = 0; var values = 0
        for (g in groups) {
            val items = flat(g.items())
            if (items.none { it !is Head }) fails += "${g.id}: empty group"
            for (it in items) {
                if (it is Head) continue
                lines++
                if (it is Custom && it.title.isBlank()) continue
                if (it.title.isBlank()) fails += "${g.id}/${it.key}: no name"
                if (it is Page && it.items().none { x -> x !is Head }) fails += "${g.id}/${it.key}: empty page"
                if (it.help == null && it !is Info) fails += "${g.id}/${it.key}: no help text"
                if (it.help != null && it.help.text.isBlank()) fails += "${g.id}/${it.key}: empty help text"
                if (it.key in skip) continue
                when (it) {
                    is Choice -> {
                        choices++
                        if (it.names.size < 2) fails += "${g.id}/${it.key}: fewer than two choices"
                        val was = it.index()
                        if (was < 0) continue  // a value the list does not hold: left exactly as it is
                        for (i in it.names.indices) {
                            it.pick(i); values++
                            if (it.index() != i) fails += "${g.id}/${it.key}: picked '${it.names[i]}' but shows '${it.names.getOrNull(it.index())}'"
                        }
                        it.pick(was)
                        if (it.index() != was) fails += "${g.id}/${it.key}: not put back"
                    }
                    is Toggle -> {
                        toggles++
                        val was = it.get()
                        it.set(!was); values++
                        if (it.get() == was) fails += "${g.id}/${it.key}: switch does not turn"
                        it.set(was)
                        if (it.get() != was) fails += "${g.id}/${it.key}: not put back"
                    }
                }
            }
        }
        android.util.Log.i("GlintSettings", "selfcheck: groups=${groups.size} lines=$lines choices=$choices toggles=$toggles values=$values failures=${fails.size}")
        for (f in fails) android.util.Log.i("GlintSettings", "FAIL $f")
        reshow()
    }

    // ---- The groups (approved pictures v3 and v4) ----

    private fun buildGroups(): List<Group> {
        lateinit var look: Group
        lateinit var home: Group
        lateinit var player: Group
        lateinit var live: Group
        look = Group("look", "Look", R.drawable.ic_g_sparkle, "How Glint looks and sounds") { lookItems { look } }
        home = Group("home", "Home and browsing", R.drawable.ic_g_home, "How Home, Movies and Series look and behave") { homeItems { home } }
        player = Group("player", "Player", R.drawable.ic_g_play, "How movies, episodes and channels play") { playerItems { player } }
        live = Group("live", "Live TV and guide", R.drawable.ic_g_guide, "Channels, the TV guide and reminders") { liveItems { live } }
        return listOf(
            look, home, player, live,
            Group("lib", "Library and ratings", R.drawable.ic_g_star, "Scores, the family library and how titles are found") { libraryItems() },
            Group("pl", "Playlists and backup", R.drawable.ic_g_user, "Your playlists, their avatars, and a copy of everything") { playlistItems() },
            Group("phone", "Use Phone", R.drawable.ic_g_phone, "Search, play and use your phone as a remote, on the same Wi-Fi") { phoneItems() },
            Group("help", "Help and about", R.drawable.ic_g_info, "Updates, the connection check and the problem report") { helpItems() },
        )
    }

    // Look

    // Royal first, then the others; red too (owner, 27 Nov: "where is the red colour").
    private val accentOrder = listOf(-1, 1, 2, 4, 3, 5, 6, 7)
    private fun accentColor(i: Int) = if (i < 0) androidx.core.content.ContextCompat.getColor(this, R.color.g_royal) else Appearance.ACCENT_COLORS[i]

    private fun lookItems(g: () -> Group): List<Item> {
        return buildList {
            add(Open("accent", "Colour", "The tab, Play and the progress lines", { accentWords() }, Help("The colour of the main button on every page, the switches and the progress lines. Royal is Glint's own.") { SettingsUi.accentPicture(this@SettingsActivity, accentOrder.map(::accentColor), accentOrder.indexOf(prefs.glintAccent)) }, arrow = false) { v -> openColour(v) })
            add(Head(R.drawable.ic_g_eye, "Screen and effects"))
            add(choice("performance", "Performance", if (Look.weakTv(this@SettingsActivity)) "Auto picks Light on this TV" else "Auto picks Full on this TV",
                listOf(0 to "Auto", 1 to "Full", 2 to "Light"), { prefs.performance }, { prefs.performance = it }, 0, notes = listOf("Decided by this TV's memory", "Every effect", "Quicker on a weak TV"),
                help = Help("Light turns off the heavier effects (see-through panels, the poster glow, video previews) so a weaker TV stays quick. Auto decides from the TV's memory.") { SettingsUi.performancePicture(this@SettingsActivity, Look.isLightDevice(this@SettingsActivity)) }, rebuild = true))
            add(Toggle("moving", "Moving backdrop", "The picture behind Home drifts slowly", { prefs.movingBackground }, { prefs.movingBackground = it }, false,
                Help("The picture behind Home and the pages moves very slowly. Off keeps it still."), rebuild = true))
            add(choice("glow", "Highlighted poster", null, listOf(true to "Rises with a glow", false to "Simple"), { prefs.posterGlow }, { prefs.posterGlow = it }, null, notes = listOf("It lifts and glows softly", "It only turns brighter"),
                help = Help("How the poster you are on stands out: it rises with a soft glow, or simply turns brighter.")))
            add(Head(R.drawable.ic_g_audio, "Sounds"))
            add(Toggle("sounds", "Glint sounds", "Move, OK, Back and end of row; silent during video", { prefs.glintSounds }, { prefs.glintSounds = it; if (it) GlintSound.previewOk(this@SettingsActivity) }, false,
                Help("Soft sounds when you move, press OK or Back, and at the end of a row. Never during a video, a trailer or the picture frame.")))
            add(choice("sound_style", "Sound style", null, GlintSound.STYLE_NAMES.indices.map { it to GlintSound.STYLE_NAMES[it] }, { prefs.glintSoundStyle },
                { prefs.glintSoundStyle = it; GlintSound.previewOk(this@SettingsActivity) }, 0, Help("Glass is clear and light, Soft is rounder, Crisp is short and dry. Each plays when you pick it.")))
            add(choice("sound_volume", "Sound volume", null, listOf(0 to "Quiet", 1 to "Normal", 2 to "Louder"), { prefs.glintSoundVolume },
                { prefs.glintSoundVolume = it; GlintSound.previewOk(this@SettingsActivity) }, 1, Help("How loud Glint's own sounds are, beside the TV's volume.")))
            add(Head(R.drawable.ic_g_clock, "Clock"))
            add(choice("clock", "Clock", null, listOf(true to "24 hours", false to "12 hours"), { prefs.clock24 }, { prefs.clock24 = it }, true,
                Help("The time at the top of every page: 21:30 or 9:30 PM.")))
            add(reset(g))
        }
    }

    /** The three looks as cards with a small preview; OK picks one and the page is drawn again in it. */
    private fun lookCards(holder: LinearLayout, help: Help) {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(4), dp(4), dp(4), dp(8)); FocusMap.choices(this) }
        val fills = listOf(
            android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xFF18203A.toInt(), 0xFF07080B.toInt())),
            android.graphics.drawable.GradientDrawable().apply { setColor(0xFF000000.toInt()) },
            android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TL_BR, intArrayOf(0xFF3A2A6B.toInt(), 0xFF123631.toInt())),
        )
        Appearance.LOOK_NAMES.forEachIndexed { i, name ->
            val card = android.widget.FrameLayout(this).apply {
                tag = if (i == prefs.look) "looks" else "look_$i"
                isFocusable = true
                isClickable = true
                setTag(R.id.focus_fx, true)
                val r = dp(10).toFloat()
                background = fills[i].apply { cornerRadius = r }
                foreground = android.graphics.drawable.StateListDrawable().apply {
                    addState(intArrayOf(android.R.attr.state_focused), android.graphics.drawable.GradientDrawable().apply { cornerRadius = r; setColor(0); setStroke(dp(3), 0xFFFFFFFF.toInt()) })
                    addState(intArrayOf(), android.graphics.drawable.GradientDrawable().apply { cornerRadius = r; setColor(0); setStroke(dp(if (i == prefs.look) 2 else 1), if (i == prefs.look) 0xCCFFFFFF.toInt() else 0x22FFFFFF) })
                }
                addView(TextView(context).apply {
                    text = "${'A' + i} · $name" + if (i == prefs.look) "  ✓" else ""
                    setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13f)
                    setTextColor(SettingsUi.TEXT)
                }, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START).apply { leftMargin = dp(9); bottomMargin = dp(7) })
                setOnFocusChangeListener { v, has -> if (has) { calmScroll(v); SettingsUi.help(helpPanel, "Look", help.text, help.picture?.invoke()) } }
                setOnClickListener { if (prefs.look != i) { prefs.look = i; pendingFocus = "looks"; recreate() } }
            }
            row.addView(card, LinearLayout.LayoutParams(0, dp(78), 1f).apply { if (i < 2) rightMargin = dp(10) })
        }
        holder.addView(row)
    }

    private fun accentName(i: Int) = if (i < 0) "Royal" else Appearance.ACCENT_NAMES[i]

    private fun accentWords(): String = prefs.accentOfPlaylist?.let { "This playlist: " + accentName(it).lowercase() } ?: accentName(prefs.accentOfAll)

    /**
     * Colour (approved 3 Dec): for all playlists, or for this one only. The dots are the app's own colours; they are
     * for the line last highlighted. OK on "All playlists" takes this playlist's own colour away.
     */
    private fun openColour(anchor: View) {
        val panel = SettingsUi.choicePanel(this)
        panel.addView(SettingsUi.choiceHead(this, "Colour"))
        var own = prefs.accentOfPlaylist != null
        lateinit var popup: PopupWindow
        fun done() { popup.setOnDismissListener(null); popup.dismiss(); pendingFocus = "accent"; recreate() }
        val dots = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(14), dp(10), dp(14), dp(10)); FocusMap.choices(this) }
        fun drawDots() {
            dots.removeAllViews()
            val now = if (own) prefs.accentOfPlaylist ?: prefs.accentOfAll else prefs.accentOfAll
            for (a in accentOrder) dots.addView(View(this).apply {
                isFocusable = true
                isClickable = true
                setTag(R.id.focus_fx, true)
                contentDescription = accentName(a)
                fun oval(col: Int) = android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(col) }
                val col = accentColor(a)
                // The one in use has a white ring with a gap; the highlighted one is filled round with white.
                val ringed = android.graphics.drawable.LayerDrawable(arrayOf(oval(0).apply { setStroke(dp(2), 0xFFFFFFFF.toInt()) }, oval(col))).apply { setLayerInset(1, dp(4), dp(4), dp(4), dp(4)) }
                background = android.graphics.drawable.StateListDrawable().apply {
                    addState(intArrayOf(android.R.attr.state_focused), android.graphics.drawable.LayerDrawable(arrayOf(oval(0xFFFFFFFF.toInt()), oval(col))).apply { setLayerInset(1, dp(4), dp(4), dp(4), dp(4)) })
                    addState(intArrayOf(), if (a == now) ringed else android.graphics.drawable.InsetDrawable(oval(col), dp(4)))
                }
                setOnClickListener {
                    if (own) prefs.accentOfPlaylist = a else { prefs.accentOfAll = a; prefs.accentOfPlaylist = null }
                    done()
                }
            }, LinearLayout.LayoutParams(dp(37), dp(37)).apply { rightMargin = dp(4) })
        }
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val all = GlintList.line(this, "All playlists", accentName(prefs.accentOfAll)) { if (prefs.accentOfPlaylist != null) { prefs.accentOfPlaylist = null; done() } else dots.getChildAt(accentOrder.indexOf(prefs.accentOfAll).coerceAtLeast(0))?.requestFocus() }
        val one = GlintList.line(this, "Only this playlist", prefs.accentOfPlaylist?.let { accentName(it) } ?: "The same") { dots.getChildAt(accentOrder.indexOf(prefs.glintAccent).coerceAtLeast(0))?.requestFocus() }
        all.setOnFocusChangeListener { _, has -> if (has && own) { own = false; drawDots() } }
        one.setOnFocusChangeListener { _, has -> if (has && !own) { own = true; drawDots() } }
        GlintList.add(column, all)
        GlintList.add(column, one)
        drawDots()
        panel.addView(column)
        panel.addView(dots)
        val w = dp(14 * 2 + 41 * 8 + 24)
        panel.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        popup = PopupWindow(panel, w, panel.measuredHeight, true).apply {
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0))
            elevation = dp(20).toFloat()
            setOnDismissListener { if (anchor.isAttachedToWindow) anchor.requestFocus() }
        }
        val at = IntArray(2).also { anchor.getLocationInWindow(it) }
        val y = (at[1] + anchor.height / 2 - dp(30)).coerceIn(dp(40), resources.displayMetrics.heightPixels - panel.measuredHeight - dp(24))
        popup.showAtLocation(window.decorView, Gravity.TOP or Gravity.START, at[0] + anchor.width - w, y)
        GlintList.appear(panel)
        val first = if (own) one else all
        first.post { first.requestFocus() }
    }

    // Home and browsing

    private fun homeItems(g: () -> Group): List<Item> = buildList {
        add(Head(R.drawable.ic_g_menu, "Arrange the pages"))
        add(Open("home_rows", "Arrange Home rows", "Show, hide and move rows", { "${prefs.homeRowOrder.size - prefs.homeRowHidden.size} shown · ${prefs.homeRowHidden.size} hidden".takeIf { prefs.homeRowOrder.isNotEmpty() } },
            Help("Choose which rows Home shows and in which order. Reset puts them back as they came.")) { _ -> startActivity(HomeRowsActivity.intent(this@SettingsActivity, HomeRowsActivity.HOME)) })
        for ((page, type, word) in listOf(Triple(HomeRowsActivity.MOVIES, ContentType.MOVIE, "Movies"), Triple(HomeRowsActivity.SERIES, ContentType.SERIES, "Series"))) {
            add(Open("rows_$page", "Arrange the $word page", "Show, hide and move its rows", {
                val all = prefs.catalogRowOrder(type); val off = prefs.catalogRowHidden(type).count { it in all }
                "${all.size - off} shown · $off hidden"
            }, Help("Choose which rows the $word page shows and in which order: Top 10, genres, languages, award winners and the others. All of it, from A to Z, always stays at the end.")) { _ ->
                startActivity(HomeRowsActivity.intent(this@SettingsActivity, page))
            })
        }
        add(Open("quick_menu", "Arrange the quick menu", "The lines of the menu button and their order", { null },
            Help("Choose which lines the quick menu shows (the menu button on the remote) and their order. Settings always stays last.")) { _ -> startActivity(android.content.Intent(this@SettingsActivity, QuickMenuRowsActivity::class.java)) })
        add(Head(R.drawable.ic_g_home, "Rows"))
        add(choice("picked_kind", "Picked for you", null, listOf(1 to "Movies / Series switch", 0 to "One mixed row"), { prefs.suggestRowsKind }, { prefs.suggestRowsKind = it }, 0,
            Help("With the switch, each row shows movies or series and you flip between them. Mixed shows both in one row.") { SettingsUi.rowsPicture(this@SettingsActivity, prefs.suggestRowsKind == 0) },
            notes = listOf("The row keeps its switch", "Movies and series together")))
        add(choice("trending_mixed", "Top 10 row", null, listOf(false to "Movies / Series switch", true to "Mixed"), { prefs.trendingMixed }, { prefs.trendingMixed = it }, false,
            Help("With the switch, the Top 10 shows movies or series and you flip between them. Mixed shows the ten most watched of both in one row.") { SettingsUi.rowsPicture(this@SettingsActivity, prefs.trendingMixed) },
            notes = listOf("The row keeps its switch", "One row of movies and series")))
        add(choice("favorites_mixed", "My list row", null, listOf(false to "Movies / Series switch", true to "Mixed"), { prefs.favoritesMixed }, { prefs.favoritesMixed = it }, false,
            Help("With the switch, My list shows your movies or your series. Mixed shows them all in one row.") { SettingsUi.rowsPicture(this@SettingsActivity, prefs.favoritesMixed) },
            notes = listOf("The row keeps its switch", "Movies and series together")))
        add(Toggle("picked_why", "Say why a title was picked", "\"Because you watched…\" under Picked for you", { prefs.pickedWhy }, { prefs.pickedWhy = it }, true,
            Help("A short reason under a picked title, like \"Because you watched Dark\".")))
        add(choice("posters", "Posters", null, listOf(true to "Official (TMDB) when known", false to "From the provider"), { prefs.officialPosters }, { prefs.officialPosters = it }, true,
            Help("Official posters are sharper and in the movie's own language. Your provider's posters sometimes carry their own logo.")))
        add(Head(R.drawable.ic_g_trailer, "Trailers and resting"))
        add(Toggle("trailers", "Trailer previews", "A muted trailer after a rest on a title", { prefs.trailerPreviews }, { prefs.trailerPreviews = it }, true,
            Help("After a short rest on a title, its trailer plays muted behind the page. Any key stops it.")))
        add(choice("preview_delay", "Start after", null, listOf(10 to "10 s", 20 to "20 s", 30 to "30 s", 60 to "1 min", 120 to "2 min"), { prefs.previewDelay }, { prefs.previewDelay = it }, 30,
            Help("How long to rest on a title before its trailer starts.")))
        add(Toggle("ambient", "Picture frame when idle", "Movie pictures after two quiet minutes", { prefs.ambientMode }, { prefs.ambientMode = it }, true,
            Help("After two minutes without a key, the screen shows pictures from movies in your playlist. Any key brings you back.")))
        add(choice("sleep", "Sleep after", null, listOf(1 to "1 hour", 2 to "2 hours", 4 to "4 hours"), { prefs.sleepHours }, { prefs.sleepHours = it }, 2,
            Help("Hours without a key before the screen fades to black and the TV may sleep.")))
        add(Head(R.drawable.ic_g_settings, "Remote"))
        add(choice("menu_button", "Menu button on Home", null, listOf(0 to "Opens the quick menu", 1 to "Does nothing"), { prefs.homeMenuButton }, { prefs.homeMenuButton = it }, 0,
            Help("What the menu button on the remote does on Home.")))
        add(Head(R.drawable.ic_g_trash, "Watching history"))
        add(Open("clear_history", "Clear watching history", "Continue watching, watched marks and saved places", { null },
            Help("Continue watching, the watched marks and where you stopped are removed for this playlist. My list, favourite channels and your settings stay. You can undo it for 10 seconds."), arrow = false) { _ ->
            GlintWindow.confirm(this@SettingsActivity, "Clear watching history?", "Continue watching, watched marks and where you stopped are removed for this playlist. My list, favourite channels and your settings stay.\n\nYou can undo it for 10 seconds.",
                "Clear history", danger = true, yesSymbol = R.drawable.ic_g_trash) {
                val kept = prefs.clearHistory()
                MessagePill.showWithUndo(this@SettingsActivity, "Watching history cleared", R.drawable.ic_g_trash, seconds = 10) { prefs.restoreHistory(kept) }
            }
        })
        add(reset(g))
    }

    // Player

    private fun playerItems(g: () -> Group): List<Item> {
        val languages = listOf(null to "The movie's own", "ar" to "Arabic", "en" to "English", "fr" to "French", "tr" to "Turkish")
        val subtitleLanguages = listOf(PlayerActivity.SUBTITLES_OFF to "Off", "ar" to "Arabic", "en" to "English", "fr" to "French", "tr" to "Turkish")
        val subPicture = { SettingsUi.subtitlePicture(this, prefs.subtitleSize, prefs.subtitleBackground, prefs.subtitleColour == 1, prefs.subtitlePosition == 1) }
        return buildList {
            add(Head(R.drawable.ic_g_play, "Playing"))
            add(choice("resume", "Saved position", null, listOf(0 to "Ask each time", 1 to "Always resume", 2 to "From the start"), { prefs.resumeMode }, { prefs.resumeMode = it }, 0,
                Help("When you play something you stopped before: ask, carry on where you stopped, or start again.")))
            add(choice("auto_next", "Next episode", null, listOf(true to "Play by itself", false to "Stop at the end"), { prefs.autoNext }, { prefs.autoNext = it }, true,
                Help("At the end of an episode, the next one starts by itself, or the player stops.")))
            add(choice("next_card", "When the Next episode card comes", null, listOf(30 to "30 s", 60 to "1 min", 90 to "1.5 min", 120 to "2 min"), { prefs.nextCountdownSeconds }, { prefs.nextCountdownSeconds = it }, 60,
                Help("How long before the end the Next episode card shows. The end screen of a movie comes at the same moment.") { SettingsUi.nextCardPicture(this@SettingsActivity, prefs.nextCountdownSeconds) }))
            add(choice("controls_hide", "Hide the controls after", null, listOf(3 to "3 s", 5 to "5 s", 8 to "8 s", 15 to "15 s"), { prefs.controlsHideSeconds }, { prefs.controlsHideSeconds = it }, 5,
                Help("Seconds without a key before the player's controls hide.")))
            add(choice("mini", "Home button during a video", null, listOf(true to "Keep playing in a corner", false to "Stop"), { prefs.miniPlayer }, { prefs.miniPlayer = it }, true,
                Help("The remote's Home button keeps the video playing in a small corner, or stops it.")))
            add(Toggle("pause_saver", "Screensaver when paused", "The poster, title and clock after a minute paused", { prefs.pauseScreensaver }, { prefs.pauseScreensaver = it }, true,
                Help("After a minute paused, the screen shows the poster, the title and the clock instead of a still picture.")))
            add(choice("vod_player", "Play movies and series in", null, ExternalPlayer.PLAYERS.mapIndexed { i, p -> i to (p.first + if (i > 0 && ExternalPlayer.installedPackage(this@SettingsActivity, i) == null) "  (not installed)" else "") },
                { prefs.vodPlayer }, { prefs.vodPlayer = it }, 0, Help("Glint plays everything itself. Another player app on this TV can play movies and episodes instead; live channels stay in Glint.")))
            add(Head(R.drawable.ic_g_subtitles, "Sound and subtitles"))
            add(choice("audio_lang", "Sound language", null, languages, { prefs.audioLanguage }, { prefs.audioLanguage = it }, null,
                Help("The sound a title starts in when it has several. The movie's own language is the default.")))
            add(choice("sub_lang", "Subtitles language", null, subtitleLanguages, { prefs.subtitleLanguage ?: PlayerActivity.SUBTITLES_OFF }, { prefs.subtitleLanguage = it }, null,
                Help("The subtitles a title starts with when it has them.")))
            add(Toggle("auto_subs", "Subtitles on by themselves", "Arabic subtitles when the sound is not Arabic", { prefs.autoSubtitles }, { prefs.autoSubtitles = it }, false,
                Help("Arabic subtitles turn on by themselves when the sound is not Arabic and the file has them. Never over subtitles printed on the picture.")))
            add(Page("sub_style", "Subtitle style", "Size, background, colour and position",
                { listOf("Small", "Medium", "Large", "Extra large")[prefs.subtitleSize.coerceIn(0, 3)] + " · " + (if (prefs.subtitleColour == 1) "Yellow" else "White") },
                Help("How subtitles look: their size, a soft box behind them, their colour and how high they sit.", subPicture)) { buildList {
            add(choice("sub_size", "Subtitle size", null, listOf(0 to "Small", 1 to "Medium", 2 to "Large", 3 to "Extra large"), { prefs.subtitleSize }, { prefs.subtitleSize = it }, 1,
                Help("Medium suits most TVs from the sofa. Large and Extra large help on a small TV or from far away.", subPicture)))
            add(choice("sub_bg", "Subtitle background", null, listOf(true to "Soft box", false to "None"), { prefs.subtitleBackground }, { prefs.subtitleBackground = it }, true,
                Help("A soft box behind the words keeps them easy to read on bright scenes. The words keep their outline either way.", subPicture)))
            add(choice("sub_colour", "Subtitle colour", null, listOf(0 to "White", 1 to "Yellow"), { prefs.subtitleColour }, { prefs.subtitleColour = it }, 0,
                Help("White, or yellow for words that stand out from white text in the picture.", subPicture)))
            add(choice("sub_pos", "Subtitle position", null, listOf(0 to "Normal", 1 to "Higher"), { prefs.subtitlePosition }, { prefs.subtitlePosition = it }, 0,
                Help("Higher keeps them above words some versions print at the foot of the picture.", subPicture)))
            } })
            add(choice("sound_step", "Sound in step", "Moves the sound earlier or later to match lips",
                (-SoundStep.MAX_MS..SoundStep.MAX_MS step 50).map { it to SoundStep.words(it) }, { prefs.soundOffsetMs }, { prefs.soundOffsetMs = it }, 0,
                Help("When voices come before or after the lips move (often with a soundbar), move the sound a little until they match.")))
            add(Head(R.drawable.ic_g_eye, "Picture"))
            add(choice("picture_size", "Picture size", null, PlayerActivity.PICTURE_SIZES.mapIndexed { i, s -> i to s.first }, { prefs.pictureSize }, { prefs.pictureSize = it }, 0,
                Help("How the picture fills the screen when its shape is not the TV's.")))
            add(Toggle("frame_rate", "Match frame rate", "The TV switches to the video's rate", { prefs.matchFrameRate }, { prefs.matchFrameRate = it }, false,
                Help("Smoother motion for movies made at 24 frames a second. Some TVs show a black screen for a moment when they switch.")))
            add(Open("picture_check", "Picture check", "Find the right picture for your TV", { null },
                Help("Test videos and one question each, then what to change on your TV. Glint never changes the TV or the video.")) { _ ->
                startActivity(android.content.Intent(this@SettingsActivity, PictureCheckActivity::class.java))
            })
            add(Page("night", "Night comfort", "A softer picture for watching in the dark", { NightComfort.NAMES[prefs.nightState.mode] },
                Help("A warmer or darker picture for watching at night. It changes the picture's colours; Off gives the film as it is. It is also in the player's settings.")) { buildList {
                add(choice("night_mode", "Comfort", null, NightComfort.NAMES.mapIndexed { i, s -> i to s }, { prefs.nightState.mode }, { m -> prefs.nightState = prefs.nightState.let { it.copy(mode = m, last = if (m == NightComfort.OFF) it.last else m) } }, NightComfort.OFF,
                    Help("Warm takes some of the blue out, Dim darkens the picture. Off gives the film as it is.")))
                add(choice("night_strength", "Strength", null, NightComfort.STRENGTHS.mapIndexed { i, s -> i to s }, { prefs.nightStrength }, { prefs.nightStrength = it }, 1,
                    Help("How strong the warm and the dark are.")))
                add(choice("night_from", "By itself", null, NightComfort.HOURS.map { it to NightComfort.hourName(it) }, { prefs.nightState.from }, { h -> prefs.nightState = prefs.nightState.copy(from = h, skip = NightComfort.NONE) }, -1,
                    Help("Night comfort turns on by itself at this hour and off again at 06:00.")))
            } })
            add(Head(R.drawable.ic_g_settings, "If videos stop or stutter"))
            add(choice("decoder", "Decoder", null, listOf(0 to "Automatic", 1 to "Software"), { prefs.decoderMode }, { prefs.decoderMode = it }, 0,
                Help("Change only if a video shows a black picture or stutters. Automatic uses the TV's own chip first."), notes = listOf("the TV's own chip first", "if a picture stays black")))
            add(choice("buffer", "Buffer size", null, listOf(0 to "Small", 1 to "Normal", 2 to "Large"), { prefs.bufferSize }, { prefs.bufferSize = it }, 1,
                Help("A larger buffer helps an unstable connection; a smaller one starts faster."), notes = listOf("starts fastest", null, "for unstable connections")))
            add(reset(g))
        }
    }

    // Live TV and guide

    private fun liveItems(g: () -> Group): List<Item> = buildList {
        add(Head(R.drawable.ic_g_guide, "TV guide"))
        add(Open("tv_guide", "TV guide", "Your own addresses, and which channels each one gives", { null },
            Help("Where the programme guide comes from. The family guides come with the library; you can add your own address too.")) { _ ->
            startActivity(android.content.Intent(this@SettingsActivity, GuideSettingsActivity::class.java))
        })
        add(choice("arabic_titles", "Programme titles on Arabic channels", null, listOf(true to "Arabic", false to "English"),
            { GuideSources.arabicTitles(this@SettingsActivity) }, { GuideSources.setArabicTitles(this@SettingsActivity, it) }, true,
            Help("Guides often give a programme's name in both. This picks which one shows on Arabic channels.")))
        add(choice("guide_shift", "Guide time shift", "When a guide file is an hour early or late", (-3..3).map { it to if (it == 0) "None" else "%+d hour%s".format(it, if (kotlin.math.abs(it) == 1) "" else "s") },
            { GuideSources.offsetHours(this@SettingsActivity) }, { GuideSources.setOffsetHours(this@SettingsActivity, it) }, 0,
            Help("If every programme starts an hour early or late, move the whole guide by that much.")))
        add(Open("reminders", "Reminders", "See and remove the programmes you asked to be reminded of",
            { GuideReminders.all(this@SettingsActivity).size.let { if (it == 0) "None" else "$it set" } },
            Help("A reminder shows a minute before its programme starts. OK on one removes it.")) { v ->
            // None yet: OK said nothing at all (4 Dec); it says how to set one.
            if (GuideReminders.all(this@SettingsActivity).isEmpty()) { MessagePill.show(this@SettingsActivity, "No reminders yet. In the TV guide, OK on a later programme sets one.", android.widget.Toast.LENGTH_LONG); return@Open }
            val time = java.text.SimpleDateFormat(if (prefs.clock24) "EEE HH:mm" else "EEE h:mm a", java.util.Locale.getDefault())
            openActions(v, GuideReminders.all(this@SettingsActivity).sortedBy { it.start }.map { r ->
                Triple("${r.title} · ${r.channel}", time.format(java.util.Date(r.start * 1000))) {
                    GuideReminders.toggle(this@SettingsActivity, r)
                    showToast(this@SettingsActivity, "Reminder removed", android.widget.Toast.LENGTH_SHORT)
                    refreshAll()
                }
            })
        })
        add(Head(R.drawable.ic_g_play, "Channels"))
        add(Toggle("channel_preview", "Preview on the Live TV page", "A muted picture of the channel you are on", { prefs.channelPreview }, { prefs.channelPreview = it }, true,
            Help("The channel you are on plays muted in the Live TV page's picture.")))
        add(choice("stream_type", "Stream type", "Change only if channels do not start", listOf(0 to "Automatic", 1 to "HLS (m3u8)", 2 to "MPEG-TS"), { prefs.streamType }, { prefs.streamType = it }, 0,
            Help("How channels are asked for from your provider. Automatic tries the best one and falls back by itself.")))
        add(reset(g))
    }

    // Library and ratings

    private var libraryLine: LibraryLine? = null

    /** The code the library page was drawn with (the ticker draws it again when the saved one changes). */
    private var libDrawnCode: String? = null

    private fun libraryItems(): List<Item> = buildList {
        val hasServer = LibraryCode.server(this@SettingsActivity).isNotEmpty()
        val code = LibraryCode.saved(this@SettingsActivity)
        libDrawnCode = code
        if (hasServer) {
            add(Head(R.drawable.ic_g_download, "Family library"))
            add(Custom("lib_card", "Library code", Help("The family library fills posters, scores and every version of your titles, with no keys. Hold OK on the card to see the whole code for a moment.")) { holder -> libraryCard(holder, code) })
            add(Open("lib_code", if (code != null) "Change library code" else "Add library code", if (code != null) null else "The code you were given", { null },
                Help("Opens the library page, where you type or scan a family library code.")) { _ -> startActivity(GlintLibraryActivity.intent(this@SettingsActivity, setup = false)) })
            if (code != null) {
                add(Toggle("lib_share", getString(R.string.library_share_counts), null, { LibraryUpdate.shareOn(this@SettingsActivity) }, { LibraryUpdate.setShare(this@SettingsActivity, it) }, null,
                    Help(getString(R.string.library_share_counts_info))))
                add(Open("lib_nick", getString(R.string.library_nickname), null, { LibraryUpdate.nick(this@SettingsActivity).ifEmpty { null } }, Help(getString(R.string.library_nickname_info))) { _ -> nickWindow() })
                // Owner, 28 Nov: the code can be taken off on the TV too; the TV keeps what it has (as a removal made on
                // the dashboard) and the family dashboard is told, so its card goes.
                add(Open("lib_remove", "Remove library code", "Keeps what this TV already has", { null },
                    Help("This TV stops getting the family library's daily updates and leaves the family dashboard. Posters, scores and details it already has stay. Typing the code again brings it back."), danger = true, arrow = false) { _ ->
                    confirm("Remove the library code?", "This TV stops getting daily library updates and leaves the family dashboard. What it already has stays. Typing the code again brings it back.", "Remove") {
                        LibraryCode.forget(this@SettingsActivity)
                        Diag.log("library", "library code removed on the TV")
                        reshow()
                    }
                })
            }
        }
        add(Open("health", "Health", "Keys · lookups · filling · the library", { health().first }, Help("Green when everything works; amber or red says what needs a look.") { val (_, lines) = health(); SettingsUi.dotsPicture(this@SettingsActivity, lines) }) { v -> showHelp(drawn["health"]!!.first); v.requestFocus() })
        add(Head(R.drawable.ic_g_star, "Ratings"))
        // "Show ratings on posters" and "Background follows the poster" are gone (owner, 27 Nov): Glint's posters
        // never carry scores, and the following backdrop exists only on the 2.x pages.
        add(Toggle("ratings_on", "Show ratings", null, { Ratings.enabled }, { Ratings.enabled = it }, true, Help("IMDb and Rotten Tomatoes scores on posters and title pages.")))
        add(Toggle("find_name", "Find titles by name", "When a title has no ID; the same name, year and poster", { Ratings.findByName }, { Ratings.findByName = it }, true,
            Help("A title your provider gives no ID is found by its name and year. A few may be wrong; they can be fixed from the title page.")))
        add(Head(R.drawable.ic_g_key, "Keys (optional with a library code)"))
        add(Open("key_mdblist", "MDBList key", "Scores from more sources, awards, trailers", { if (!Ratings.hasKey) "Not added" else SettingsUi.status(if (Ratings.keyWorks) "Added" else "Not accepted", if (Ratings.keyWorks) SettingsUi.GREEN else SettingsUi.RED) },
            Help("A free key from MDBList (about 2 minutes) adds scores the library does not have yet. It stays on this TV.")) { _ -> RatingsUi.keyWindow(this@SettingsActivity) { reshow() } })
        add(Open("key_tmdb", "TMDB key", "Adds what the library does not have yet", { if (!Tmdb.hasKey) "Not added" else SettingsUi.status(if (Tmdb.keyWorks) "Added" else "Not accepted", if (Tmdb.keyWorks) SettingsUi.GREEN else SettingsUi.RED) },
            Help("A free TMDB key adds logos, wide pictures, trailers and the Top 10 for titles the library does not know yet.")) { _ -> RatingsUi.keyWindow(this@SettingsActivity, kind = RatingsUi.TMDB) { reshow() } })
        if (Ratings.hasKey) add(Open("refresh_scores", "Refresh saved scores", "Rarely needed: scores refresh by themselves", { null }, Help("Asks every saved score again from MDBList. Scores already refresh by themselves every week or month.")) { _ -> refreshScores() })
        add(Open("check_matching", "Check matching", "Which titles were found, and how", { val m = Ratings.matching(); val t = m.byId + m.byTmdb + m.byName + m.notFound; if (t == 0) null else "${(m.byId + m.byTmdb + m.byName) * 100 / t}% found" },
            Help("How each title in your playlist was recognised: by its ID, by TMDB, by its name, or not yet.")) { _ -> RatingsUi.matching(this@SettingsActivity) })
        add(Open("ratings_help", "How it works", null, { null }, Help("What the keys give, how to get them, and what leaves this TV (only a title's ID, or its name and year).")) { _ -> RatingsUi.help(this@SettingsActivity, if (Ratings.hasKey) null else ({ RatingsUi.keyWindow(this@SettingsActivity) { reshow() } })) })
        if (Ratings.hasKey || Tmdb.hasKey) add(Open("remove_keys", if (Ratings.hasKey && Tmdb.hasKey) "Remove keys" else "Remove key", null, { null }, Help("Removes a key from this TV. Removing the MDBList key also deletes the saved scores."), danger = true, arrow = false) { v -> removeKeys(v) })
        add(Head(R.drawable.ic_g_refresh, "More"))
        add(Page("filling", "Filling", "Scores and details for every title, a little at a time", { fillStatus().let { SettingsUi.status(it.first.substringBefore(" ·"), it.second) } },
            Help("How the app looks up scores and details for the whole playlist, and how far it has got.")) { buildList {
        add(Toggle("r_fill", "Fill the whole playlist", null, { Ratings.fillWhole }, { Ratings.fillWhole = it; RatingsFill.rebuild() }, true, Help("Scores, cast and details for every title in your playlists, a little at a time.")))
        add(Toggle("r_fill_fast", "Fill at full speed", null, { Ratings.fillFast }, { Ratings.fillFast = it }, false, Help("Uses today's lookups faster. The app can feel slower while it fills.")))
        add(Toggle("r_fill_play", "Fill during playback", null, { Ratings.fillDuringPlayback }, { Ratings.fillDuringPlayback = it }, true, Help("Keeps filling while something plays. Off keeps the connection for the video.")))
        add(Toggle("r_fill_provider", "Ask the provider for missing IDs", "One movie every 5 seconds. Off: TMDB only", { Ratings.askProvider }, { Ratings.askProvider = it; RatingsFill.rebuild() }, true,
            Help("Your provider is asked for the IDs of titles that came without one, slowly, so it is never busy.")))
        add(Toggle("r_fill_idle", "Keep filling when the TV is idle", "Under the screensaver and with the screen off", { Ratings.fillWhenIdle }, { Ratings.fillWhenIdle = it }, true,
            Help("The fill goes on under the screensaver and with the screen off. It stops when another app opens.")))
        add(Info("fill_progress", "Progress", null, { fillProgress() }, Help("How many titles of your playlists have their scores and details.")))
        add(Info("fill_status", "Status", null, { fillStatus().let { SettingsUi.status(it.first, it.second) } }, Help("What the fill is doing now.")))
        add(Info("fill_today", "Today", null, { Ratings.usage()?.let { "${n(it.used)} of ${n(it.limit)} lookups" } }, Help("Today's lookups from MDBList; they start again each day.")))
        } })
        add(Page("lib_data", "Library data on this TV", "Back up, restore or clear the saved scores", { librarySizes?.substringBefore(" ·") },
            Help("The scores and details saved on this TV: a copy to move them to another TV, bringing one back, or clearing them.")) { buildList {
        add(Info("lib_sizes", "Saved on this TV", null, { librarySizes }, Help("The backup file has no logins, addresses, keys or playlist names.")))
        add(Open("lib_backup", "Back up", null, { null }, Help("Saves the scores and details to a file, to move them to another TV.")) { _ -> BackupUi.libraryBackupMenu(this@SettingsActivity) { backUpLibrary() } })
        add(Open("lib_restore", "Restore", null, { Library.lastSummary(this@SettingsActivity)?.let { "Last restore " + java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(java.util.Date(it.at)) } },
            Help("Brings back scores and details from a backup file, matched with this TV's playlists.")) { _ ->
            BackupUi.libraryRestoreMenu(this@SettingsActivity, { pickLibrary() }) { f -> restoreLibrary { tmp -> try { f.copyTo(tmp, overwrite = true) } finally { f.delete() } } }
        })
        if (Library.hasUndo(this@SettingsActivity)) add(Open("lib_undo", "Undo the last change", null, { null }, Help("The library data goes back to how it was before the last Restore or Clear. Kept for 3 days.")) { _ ->
            confirm("Undo the last change?", "The library data goes back to how it was before the last Restore or Clear.", "Undo") {
                libraryWork("Putting the library data back", false) { _, _ -> if (Library.undo(this@SettingsActivity)) "Last change undone" else "Nothing to undo" }
            }
        })
        add(Open("lib_clear", "Clear library data", "Every saved score on this TV; the fill looks them up again", { null }, Help("Deletes every saved score and detail on this TV. Playlists, My list, favourites, settings and keys are not touched."), danger = true, arrow = false) { _ ->
            confirm("Clear library data?", "Every saved score and detail on this TV is deleted. The fill will look them up again. Playlists, My list, favourites, settings and keys are not touched.", "Clear") {
                libraryWork("Clearing library data", false) { _, _ -> Library.clear(this@SettingsActivity); "Library data cleared" }
            }
        })
        } })
        if (librarySizes == null && !sizesReading) Thread {
            sizesReading = true
            val (titles, works) = runCatching { Library.sizes() }.getOrDefault(0 to 0)
            sizesReading = false
            runOnUiThread { if (isFinishing || isDestroyed) return@runOnUiThread; librarySizes = "${n(works)} titles with scores · for ${n(titles)} in your playlists"; if (open?.id == "lib") refreshAll() }
        }.start()
    }

    private var librarySizes: String? = null
    @Volatile private var sizesReading = false

    /** The library code card: the code hidden but its last two letters (owner, 27 Nov), and the library's progress line. */
    private fun libraryCard(holder: LinearLayout, code: String?) {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            tag = "lib_card"
            isFocusable = true
            isClickable = true
            setTag(R.id.focus_fx, true)
            setPadding(dp(15), dp(10), dp(15), dp(10))
            background = android.graphics.drawable.StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(0x14FFFFFF); setStroke(dp(2), 0xFFFFFFFF.toInt()) })
                addState(intArrayOf(), android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(0x0FFFFFFF); setStroke(1, 0x14FFFFFF) })
            }
        }
        card.addView(TextView(this).apply { text = "Library code"; setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13f); setTextColor(SettingsUi.DIM) })
        fun hidden(c: String) = c.mapIndexed { i, ch -> if (i < c.length - 2) "●" else ch.toString() }.joinToString(" ").let { if (c.length == 8) it.substring(0, 7) + "   " + it.substring(8) else it }
        val codeView = TextView(this).apply {
            text = code?.let { hidden(it) } ?: "No library code yet"
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, if (code != null) 22f else 15f)
            typeface = androidx.core.content.res.ResourcesCompat.getFont(context, R.font.glint_sans_light)
            letterSpacing = if (code != null) 0.12f else 0f
            setTextColor(SettingsUi.TEXT)
            setPadding(0, dp(3), 0, dp(4))
        }
        card.addView(codeView)
        libraryLine = LibraryLine(this).also { card.addView(it.view); it.start() }
        card.setOnFocusChangeListener { v, has -> if (has) { calmScroll(v); SettingsUi.help(helpPanel, "Family library", "The family library fills posters, scores and every version of your titles, with no keys. Hold OK on the card to see the whole code for a moment.", null) } }
        card.setOnClickListener { startActivity(GlintLibraryActivity.intent(this, setup = false)) }
        if (code != null) card.setOnLongClickListener {
            codeView.text = code.chunked(4).joinToString("  ·  ")
            codeView.postDelayed({ codeView.text = hidden(code) }, 4000)
            true
        }
        holder.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4); bottomMargin = dp(4) })
    }

    private fun nickWindow() {
        SettingsUi.askText(this, getString(R.string.library_nickname), getString(R.string.library_nickname_info), LibraryUpdate.nick(this), 24, getString(R.string.library_nickname_save)) { typed ->
            LibraryUpdate.setNick(this, typed)
            refreshAll()
        }
    }

    /** Health (wish y8): one word with its colour, and the lines behind it for the help panel. */
    private fun health(): Pair<CharSequence, List<Pair<String, Int>>> {
        val lines = ArrayList<Pair<String, Int>>()
        val sp = getSharedPreferences("library", MODE_PRIVATE)
        val code = LibraryCode.saved(this)
        val at = sp.getLong("taken_at", 0L)
        if (code != null) lines += (if (at > 0) "Library updated " + java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(java.util.Date(at)) else "Library code added") to SettingsUi.GREEN
        if (Ratings.hasKey) lines += (if (Ratings.keyWorks) "MDBList key working" else "MDBList key not accepted") to (if (Ratings.keyWorks) SettingsUi.GREEN else SettingsUi.RED)
        if (Tmdb.hasKey) lines += (if (Tmdb.keyWorks) "TMDB key working" else "TMDB key not accepted") to (if (Tmdb.keyWorks) SettingsUi.GREEN else SettingsUi.RED)
        if (code == null && !Ratings.hasKey && !Tmdb.hasKey) lines += "No library code or keys yet" to SettingsUi.AMBER
        Ratings.usage()?.let { u -> lines += "${n((u.limit - u.used).coerceAtLeast(0))} lookups left today" to (if (u.used * 10 >= u.limit * 8) SettingsUi.AMBER else SettingsUi.GREEN) }
        val (fill, tint) = fillStatus()
        lines += "Filling: $fill" to (if (tint == SettingsUi.DIM) SettingsUi.GREEN else tint)
        val worst = when {
            lines.any { it.second == SettingsUi.RED } -> "Needs a look" to SettingsUi.RED
            lines.any { it.second == SettingsUi.AMBER } -> "Mostly good" to SettingsUi.AMBER
            else -> "All good" to SettingsUi.GREEN
        }
        return SettingsUi.status(worst.first, worst.second) to lines
    }

    private fun fillProgress(): String {
        val p = RatingsFill.progress()
        return if (p.total == 0) "–" else "${n(p.ready)} of ${n(p.total)}"
    }

    private fun fillStatus(): Pair<String, Int> {
        val p = RatingsFill.progress()
        fun about(seconds: Long): String = when {
            seconds < 90 * 60 -> "about ${(seconds / 60).coerceAtLeast(1)} minutes left"
            seconds < 48 * 3600 -> "about ${(seconds + 1800) / 3600} hours left"
            else -> "about ${(seconds + 43_200) / 86_400} days left"
        }
        val grey = SettingsUi.DIM
        return when (p.state) {
            RatingsFill.State.OFF -> (if (Ratings.fillWhole) "Off · ratings are off" else "Off · switched off") to grey
            RatingsFill.State.STARTING -> "Starting · playlist loading" to grey
            RatingsFill.State.FILLING -> "Filling · ${about(p.secondsLeft)}" to SettingsUi.GREEN
            RatingsFill.State.REFRESHING -> "Refreshing scores · ${about(p.secondsLeft)}" to SettingsUi.GREEN
            RatingsFill.State.IDS_ONLY -> "Daily limit reached · still finding IDs" to SettingsUi.AMBER
            RatingsFill.State.DETAILS -> "Adding cast and genres · ${n(p.detailsLeft)} left" to SettingsUi.GREEN
            RatingsFill.State.BROWSING -> "Paused · remote in use" to grey
            RatingsFill.State.PLAYBACK -> "Paused · something is playing" to grey
            RatingsFill.State.TOMORROW -> "Waiting · daily limit reached" to SettingsUi.AMBER
            RatingsFill.State.OFFLINE -> "Waiting · no internet" to SettingsUi.AMBER
            RatingsFill.State.DONE -> "Done · ${n(p.ready)} titles filled" to SettingsUi.GREEN
            RatingsFill.State.BAD_KEY -> "Stopped · key not accepted" to SettingsUi.RED
            RatingsFill.State.STOPPED -> "Stopped · couldn't connect" to SettingsUi.RED
        }
    }

    /** The fill's lines move while the page is open. */
    private val ticker = object : Runnable {
        override fun run() {
            if (open?.id != "lib") return
            // TV check 28 Nov: a code saved while this page was open (the library job saves it after the download)
            // showed "No library code yet": the page is drawn again when the saved code changes.
            if (LibraryCode.saved(this@SettingsActivity) != libDrawnCode) { reshow(); return }
            for (k in listOf("fill_progress", "fill_status", "fill_today", "health")) drawn[k]?.let { (item, line) -> if (line != null) refresh(item, line) }
            body.postDelayed(this, 1000)
        }
    }

    private fun startTicker() { body.removeCallbacks(ticker); body.postDelayed(ticker, 1000) }

    private fun refreshScores() {
        val m = Ratings.matching()
        val lookups = (m.byId + m.byTmdb + m.byName + RatingsFill.BATCH - 1) / RatingsFill.BATCH
        confirm(
            "Refresh saved scores?",
            "Every saved score is asked again from MDBList" + (if (lookups > 0) ", about $lookups of today's lookups" else "") + ". " +
                "Scores stay on screen until the new ones arrive, but the Whole playlist progress starts again from 0.\n\n" +
                "Scores already refresh by themselves every week (recent titles) or month (older ones), so this is rarely needed.",
            "Refresh",
        ) {
            Ratings.refreshAll()
            showToast(this, "Scores are being asked again", android.widget.Toast.LENGTH_SHORT)
        }
    }

    private fun removeKeys(anchor: View) {
        fun removeMdblist(both: Boolean) = confirm(
            if (both) "Remove both keys?" else "Remove the MDBList key?",
            if (both) "Ratings switch off, and both keys and every saved score are deleted from this TV."
            else "Ratings switch off, and the MDBList key and every saved score are deleted from this TV." + if (Tmdb.hasKey) " The TMDB key stays." else "",
            "Remove",
        ) {
            Ratings.removeKey(keepTmdb = !both)
            Diag.log("ratings", if (both) "both keys removed" else "MDBList key removed")
            reshow()
        }
        fun removeTmdb() = confirm("Remove the TMDB key?", "Titles without an ID are no longer recognised by name. Your saved scores and the MDBList key stay.", "Remove") {
            Tmdb.removeKey()
            RatingsFill.rebuild()
            Diag.log("ratings", "TMDB key removed")
            reshow()
        }
        when {
            Ratings.hasKey && Tmdb.hasKey -> openActions(anchor, listOf(
                Triple("MDBList key", "scores", { removeMdblist(false) }),
                Triple("TMDB key", "titles with no ID", { removeTmdb() }),
                Triple("Both keys", null, { removeMdblist(true) }),
            ))
            Ratings.hasKey -> removeMdblist(false)
            Tmdb.hasKey -> removeTmdb()
        }
    }

    private fun backUpLibrary() {
        if (Library.hasFilePicker(this, android.content.Intent.ACTION_CREATE_DOCUMENT)) {
            try { createLibrary.launch(Library.fileName()); return } catch (e: android.content.ActivityNotFoundException) { }
        }
        // No file picker on this TV: save in the app's own folder.
        val file = Library.fallbackFile(this)
        libraryWork("Backing up library data", false) { _, _ ->
            Library.writePacked(this, file)
            "Saved to:\n${file.absolutePath}\n\nCopy this file to the other TV, then choose Restore there."
        }
    }

    private val openUpdateFile = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) Updates.installFromFile(this, lifecycleScope) { apk ->
            contentResolver.openInputStream(uri)?.use { input -> apk.outputStream().use { input.copyTo(it) } } ?: throw java.io.IOException("unreadable")
        }
    }

    /** Install from a file (x1): the TV's file picker; a TV without one is told how to use its own file manager. */
    private fun pickUpdateFile() {
        if (Library.hasFilePicker(this, android.content.Intent.ACTION_OPEN_DOCUMENT)) {
            try { openUpdateFile.launch(arrayOf("application/vnd.android.package-archive", "application/octet-stream")); return } catch (e: android.content.ActivityNotFoundException) { }
        }
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("This TV can't pick files here")
            .setMessage("Open the USB stick in the TV's own file manager and choose the Glint file (it ends in .apk). Your playlists, My list and progress are kept.")
            .setPositiveButton("OK", null)
            .show()
    }

    private fun pickLibrary() {
        if (Library.hasFilePicker(this, android.content.Intent.ACTION_OPEN_DOCUMENT)) {
            try { openLibrary.launch(arrayOf("*/*")); return } catch (e: android.content.ActivityNotFoundException) { }
        }
        val file = Library.newestFallback(this)
        if (file != null) restoreLibrary { tmp -> file.copyTo(tmp, overwrite = true) }
        else androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("No library data file found")
            .setMessage("This TV has no file picker. Put the file in this folder, then choose Restore again:\n${Library.fallbackFile(this).parentFile?.absolutePath}")
            .setPositiveButton("OK", null)
            .show()
    }

    private fun restoreLibrary(fetch: (java.io.File) -> Unit) {
        libraryWork("Restoring library data", true) { progress, cancelled ->
            val tmp = java.io.File(cacheDir, "library-import.db")
            try {
                progress(1, "Reading the file")
                fetch(tmp)
                Library.import(this, tmp, progress, cancelled)
            } finally {
                tmp.delete()
                java.io.File(tmp.path + "-journal").delete()
            }
            "Library data restored"
        }
    }

    /** A pop-up with a bar while [work] runs off the screen's thread; then the page again and [work]'s message. */
    private fun libraryWork(title: String, canCancel: Boolean, work: ((Int, String) -> Unit, () -> Boolean) -> String) {
        var cancel = false
        var bar: android.widget.ProgressBar? = null
        var label: TextView? = null
        val card = DiagUi.card(this, 520) { c ->
            c.title(title, R.drawable.ic_g_download, c.color(R.attr.appAccent))
            c.line(if (canCancel) "Matching the backup with this TV's playlists" else "One moment", 13f)
            bar = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                isIndeterminate = !canCancel
                progressTintList = android.content.res.ColorStateList.valueOf(c.color(R.attr.appAccent))
                indeterminateTintList = android.content.res.ColorStateList.valueOf(c.color(R.attr.appAccent))
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, c.dp(6)).apply { topMargin = c.dp(14) }
            }
            c.body.addView(bar)
            label = c.line(" ", 12.5f, top = 8)
            if (canCancel) c.pill(c.row(c.dp(14)), "Cancel") { cancel = true; label?.text = "Cancelling…" }.let { v -> v.post { v.requestFocus() } }
        }
        card.dialog.setCancelable(false)
        Thread {
            val result = runCatching { work({ percent, text -> runOnUiThread { bar?.progress = percent; if (!cancel) label?.text = text } }, { cancel }) }
            runOnUiThread {
                runCatching { card.dialog.dismiss() }
                if (isFinishing || isDestroyed) return@runOnUiThread
                val e = result.exceptionOrNull()
                val message = when {
                    e is Library.Cancelled -> "Cancelled. Nothing was changed."
                    e != null -> "It didn't work. ${Problem.own(e, "Try again in a moment.")}"
                    else -> result.getOrNull() ?: ""
                }
                if (e != null && e !is Library.Cancelled) Diag.log("ratings", "library data: ${e.javaClass.simpleName}")
                librarySizes = null
                if (open?.id == "lib") reshow()
                if (message.contains('\n')) androidx.appcompat.app.AlertDialog.Builder(this).setTitle("Library data").setMessage(message).setPositiveButton("OK", null).show()
                else showToast(this, message, android.widget.Toast.LENGTH_LONG)
            }
        }.start()
    }

    // Playlists and backup

    private fun playlistItems(): List<Item> = buildList {
        val playlists = prefs.playlists()
        add(Head(R.drawable.ic_g_user, "Playlists"))
        add(Open("playlists", "Your playlists", "Add, rename or remove a playlist", { "${playlists.size} playlist" + if (playlists.size == 1) "" else "s" },
            Help("The playlists on this TV: add one, change its details or remove it.")) { _ -> startActivity(android.content.Intent(this@SettingsActivity, PlaylistsActivity::class.java)) })
        add(Open("add_playlist", "Add a playlist", "With your phone, or typed with the remote", { null },
            Help("Opens the Add playlist page: scan the code with your phone, or type the details from your provider.")) { _ ->
            PinLock.guardPlaylists(this@SettingsActivity) { startActivity(LoginActivity.addIntent(this@SettingsActivity)) }
        })
        if (playlists.size > 1) add(Choice("open_start", "Open at start", null, listOf("Ask every time") + playlists.map { it.name },
            { playlists.indexOfFirst { it.id == prefs.defaultPlaylistId }.let { if (it < 0) 0 else it + 1 } },
            { i -> prefs.defaultPlaylistId = if (i == 0) null else playlists[i - 1].id }, 0, Help("Which playlist opens when Glint starts, or a question each time.")))
        add(Page("avatars", "Avatars", "The circle that stands for each playlist", { "${playlists.size} playlist" + if (playlists.size == 1) "" else "s" },
            Help("The small circle that stands for a playlist at the top of every page: a picture, or its first letter on a colour.")) { playlists.map { p -> Open("avatar_${p.id}", p.name, "A picture or a letter on its colour", { Avatars.of(prefs.avatar(p.id))?.name ?: p.name.trim().take(1).uppercase() },
            Help("The small circle that stands for this playlist at the top of every page.")) { _ -> AvatarPicker.show(this@SettingsActivity, p) { refreshAll() } } } })
        add(lockItem())
        add(Head(R.drawable.ic_g_backup, "Backup"))
        add(Open("backup_all", "Back up or move to another TV", "Playlists, My list, favourites, settings and the library", { null },
            Help("A copy of everything to this TV or a USB stick, straight to another TV on the same Wi-Fi, or to your phone; locked with a code.")) { _ -> PinLock.guardBackup(this@SettingsActivity) { backUpAll() } })
        add(Open("restore_all", "Restore", "From a backup on the TV, a USB stick or a 2.5 backup", { null },
            Help("Brings everything back from a backup. You choose which playlists to bring.")) { _ -> PinLock.guardBackup(this@SettingsActivity) { restoreAll() } })
        if (Backup.hasUndo(this@SettingsActivity)) add(Open("undo_restore", "Undo the last restore", null, { null }, Help("Puts everything back as it was before the last restore.")) { _ ->
            PinLock.guardBackup(this@SettingsActivity) { BackupUi.confirmUndo(this@SettingsActivity) { Session.clear(); reshow() } }
        })
    }

    /** Lock (plan x5, picture 6-3): OFF by default; one line until a PIN is chosen, then its own page. */
    private fun lockItem(): Item = with(PinLock) {
        if (!isSet(this@SettingsActivity)) return Open("lock_set", "Lock", "A PIN for Settings, playlists and adult categories", { "Off" },
            Help("Choose a 4-digit PIN, then where Glint asks for it: to open Settings, to change playlists, to open one playlist, and to show adult categories.")) { _ ->
            create(this@SettingsActivity) { reshow(); body.post { focusKey("lock") } }   // not recreate(): that marks a look change and Home was built again (30 Nov)
        }
        val a = this@SettingsActivity
        Page("lock", "Lock", "A PIN, asked only where you choose", { "On" }, Help("Where Glint asks for the PIN. Forgot it? The password of one of your playlists removes it.")) {
            val playlists = prefs.playlists()
            listOf(
                Open("lock_pin", "PIN", "4 digits, asked only where you choose", { "Change" }, Help("Choose a new PIN.")) { _ -> create(a) { } },
                Toggle("lock_adult", "Hide adult categories", "Shown again with the PIN, until Glint closes", { a.pinAdult }, { val before = hideAdult(a); a.pinAdult = it; afterChange(a, before) }, false,
                    Help("Adults-only categories and their titles leave every list. The PIN shows them again until Glint closes.")),
            ) + (if (a.pinAdult && !adultShown) listOf(Open("lock_show_adult", "Show adult categories now", "Until Glint closes", { null }, Help("They come back in every list until Glint is closed.")) { _ ->
                showAdult(a) { MessagePill.show(a, "Adult categories shown until Glint closes", 3000); reshow() }
            }) else emptyList()) + listOf(
                Toggle("lock_settings", "Ask for the PIN to open Settings", null, { a.pinSettings }, { a.pinSettings = it }, true, Help("Settings opens only with the PIN.")),
                Toggle("lock_playlists", "Ask for the PIN to change playlists", "Add, remove, edit", { a.pinPlaylists }, { a.pinPlaylists = it }, true,
                    Help("Adding, editing and removing a playlist asks for the PIN.")),
            ) + playlists.map { p ->
                Toggle("lock_pl_${p.id}", "Lock ${p.name}", "Asks for the PIN each time it opens", { isLocked(a, p.id) }, { setLocked(a, p.id, it) }, false,
                    Help("This playlist opens only with the PIN; it never opens by itself at start."))
            } + Open("lock_off", "Turn the lock off", null, { "Remove PIN" }, Help("Removes the PIN and every lock."), danger = true) { _ ->
                GlintWindow.confirm(a, "Remove the PIN?", "Settings, playlists and adult categories open without it.", "Remove PIN", danger = true) {
                    remove(a); reshow(); body.post { focusKey("lock_set") }
                }
            }
        }
    }

    private fun hasFilePicker(action: String): Boolean {
        val intent = android.content.Intent(action).addCategory(android.content.Intent.CATEGORY_OPENABLE).setType("*/*")
        val info = packageManager.resolveActivity(intent, 0)?.activityInfo ?: return false
        val pkg = info.packageName.lowercase()
        if ("stub" in pkg) return false
        val isTv = packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK)
        return !isTv || "documentsui" in pkg || pkg == "android"
    }

    private fun backUpAll() {
        BackupUi.backupMenu(this) { made, done ->
            if (hasFilePicker(android.content.Intent.ACTION_CREATE_DOCUMENT)) {
                try { pendingSave = made to done; createBackup.launch(Backup.fileName()); return@backupMenu } catch (e: android.content.ActivityNotFoundException) { pendingSave = null }
            }
            val file = Backup.fallbackFile(this)
            done(runCatching { made.copyTo(file, overwrite = true); file.absolutePath }.getOrNull())
        }
    }

    private fun restoreAll() {
        BackupUi.restoreMenu(this, { done ->
            if (hasFilePicker(android.content.Intent.ACTION_OPEN_DOCUMENT)) {
                try { pendingOpen = done; openBackup.launch(arrayOf("*/*")); return@restoreMenu } catch (e: android.content.ActivityNotFoundException) { pendingOpen = null }
            }
            val file = Backup.newestFallback(this)
            if (file != null) done(file) else androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("No backup found")
                .setMessage("This TV has no file picker. Put the backup file here, then choose Restore again:\n${Backup.fallbackFile(this).parent}")
                .setPositiveButton("OK", null)
                .show()
        }) { Session.clear(); recreate() }
    }

    // Use Phone

    private fun phoneItems(): List<Item> = buildList {
        val phones = PhonePanel.phones()
        val day = java.text.SimpleDateFormat("d MMM", java.util.Locale.US)
        val time = java.text.SimpleDateFormat(if (prefs.clock24) "HH:mm" else "h:mm a", java.util.Locale.US)
        fun whenText(t: Long): String {
            val today = day.format(java.util.Date())
            val d = day.format(java.util.Date(t))
            val yesterday = day.format(java.util.Date(System.currentTimeMillis() - 86_400_000L))
            return when (d) { today -> "today ${time.format(java.util.Date(t))}"; yesterday -> "yesterday ${time.format(java.util.Date(t))}"; else -> "$d ${time.format(java.util.Date(t))}" }
        }
        add(Head(R.drawable.ic_g_phone, "Your phones"))
        add(Open("phone_add", "Add a phone", "Scan the code with the phone's camera", { null },
            Help("Search the playlist on your phone and play on the TV, or use the phone as a remote. Same Wi-Fi as this TV; nothing goes through the internet.") { SettingsUi.phonePicture(this@SettingsActivity) }) { _ -> phonePanelCard() })
        for (p in phones) add(Info("phone_${p.id}", p.name, "Joined ${day.format(java.util.Date(p.joined))} · used ${whenText(p.lastSeen)}" + (p.lastAction?.takeIf { it != "joined" }?.let { " · $it" } ?: ""),
            { SettingsUi.status(if (p.connected) "Connected" else "Remembered", if (p.connected) SettingsUi.GREEN else SettingsUi.DIM) },
            Help("A phone stays connected for 30 days after it was last used.")))
        if (phones.isNotEmpty()) add(Open("phone_remove", "Remove a phone", "It stops working at once", { null }, Help("The phone stops working at once. It can join again later with a new code."), danger = true, arrow = false) { v ->
            openActions(v, PhonePanel.phones().map { p -> Triple(p.name, "used ${whenText(p.lastSeen)}") { PhonePanel.remove(p.id); reshow() } })
        })
    }

    /** Add a phone: the code to scan. It closes by itself once a phone joins. */
    private fun phonePanelCard() {
        DiagUi.card(this, 760) { c ->
            c.title("Add a phone", R.drawable.ic_g_phone, c.color(R.attr.appAccent))
            c.line("Search, play and use your phone as a remote. Same Wi-Fi as this TV; nothing goes through the internet.", 13f)
            val url = PhonePanel.joinAddress()
            if (url != null) {
                val row = c.row(c.dp(12))
                row.addView(android.widget.ImageView(this).apply {
                    setImageBitmap(PhonePage.qr(url, c.dp(170)))
                    layoutParams = LinearLayout.LayoutParams(c.dp(170), c.dp(170)).apply { rightMargin = c.dp(18) }
                })
                row.addView(TextView(this).apply {
                    text = listOf("Scan with the phone you want to add.", "It stays connected for 30 days.", "This code works for 5 minutes.").joinToString("\n")
                    textSize = 15f
                    setTextColor(c.color(R.attr.appText))
                })
            } else c.line("The phone panel needs the TV on your home Wi-Fi.", 15f, top = 12)
            c.pill(c.row(c.dp(16)), "Close") { c.dialog.dismiss() }.also { it.post { it.requestFocus() } }
            val before = PhonePanel.phones().map { it.id }.toSet()
            val watch = object : Runnable {
                override fun run() {
                    if (!c.dialog.isShowing) return
                    if (PhonePanel.phones().any { it.id !in before }) { c.dialog.dismiss(); reshow(); return }
                    body.postDelayed(this, 1000)
                }
            }
            body.postDelayed(watch, 1000)
        }
    }

    // Help and about

    private var checkLines: List<Pair<String, Int>> = emptyList()
    private var checking = false

    private fun helpItems(): List<Item> = buildList {
        add(Head(R.drawable.ic_g_info, "About"))
        // The avatar drawings' licence (CC BY 3.0) asks for this line (step 6, 29 Nov).
        add(Open("credits", "Credits", "Pictures and data Glint uses", { null },
            Help("Movie and series details and pictures: TMDB (not endorsed by TMDB). Scores: MDBList. Avatar drawings: game-icons.net by Lorc and Delapouite, CC BY 3.0. Symbols: Glint's own and Microsoft Fluent (MIT).")) { v -> showHelp(drawn["credits"]!!.first); v.requestFocus() })
        add(Open("updates", "Updates", "Check for updates", { "Glint ${Glint.version}" },
            Help("Looks for a newer Glint and offers to install it.")) { _ -> Updates.checkNow(this@SettingsActivity, lifecycleScope) })
        // x1 (owner 9 Dec): an update from a file, for a TV that can't reach the internet's update places.
        add(Open("update_file", "Install from a file", "An update file on a USB stick", { null },
            Help("Put the Glint file (it ends in .apk) on a USB stick, plug it into the TV and choose it here. Your playlists, My list and progress are kept.")) { _ -> pickUpdateFile() })
        add(Head(R.drawable.ic_g_wifi, "When something is wrong"))
        add(Open("connection", "Connection check", "Your account, the provider and your internet speed", { if (checking) "Checking…" else if (checkLines.isEmpty()) null else "Done" },
            Help("Tests your account, how fast the provider answers, and your internet speed with 5 seconds of a movie.") { if (checkLines.isEmpty()) null else SettingsUi.dotsPicture(this@SettingsActivity, checkLines, if (checking) "Checking… about 10 seconds" else null) }) { v -> connectionCheck(v) })
        add(Page("diag", "Problem report", "Keeps a record to share when something goes wrong", { if (Diag.enabled) "On" else "Off" },
            Help("A record of how the app behaves, to share when something goes wrong. No addresses, logins or passwords.")) { buildList {
        add(Toggle("diag_on", "Keep a report", "Records how the app behaves", { Diag.enabled }, { Diag.enabled = it }, null,
            Help("Keeps a record of how the app behaves. No addresses, logins or passwords.")))
        add(Toggle("diag_titles", "Include titles in the report", null, { Diag.includeTitles }, { Diag.includeTitles = it }, null, Help("The names of what played, so a problem can be traced to a title.")))
        // Owner, 27 Nov / 2 Dec: on a TV with the family library code, problems go to the family dashboard (on by default).
        if (FamilyReports.available(this@SettingsActivity)) add(Toggle("family_problems", "Send problems to the family dashboard",
            if (Diag.includeTitles) "Crashes, freezes and how Glint runs on this TV. Titles are included." else "Crashes, freezes and how Glint runs on this TV. Never logins or what you watch.",
            { FamilyReports.on }, { FamilyReports.on = it }, true,
            Help("A crash, a freeze or a problem you mark goes to the family dashboard at once; a short daily line says how Glint ran. Never logins, addresses, playlist names or what you watch.")))
        add(Choice("diag_keep", "Keep the report for", null, Diag.KEEP_DAYS.map { "$it days" }, { Diag.KEEP_DAYS.indexOf(Diag.keepDays).coerceAtLeast(0) }, { Diag.keepDays = Diag.KEEP_DAYS[it] }, null,
            Help("Older entries go after this many days.")))
        val d = diagNow()
        add(Info("diag_stats", "Report", d?.second?.joinToString(" · ") { it.text }?.ifEmpty { null }, { diagNow()?.first?.let { s -> "${s.entries} entries · ${s.kb} KB" + (s.daysLeft?.let { " · $it days left" } ?: "") } ?: "…" },
            Help("What the report holds now. Last shared: ${d?.first?.lastShare ?: "not yet"}.")))
        add(Open("diag_share", "Share the report", "With a code, over Wi-Fi; no addresses, logins or keys", { null }, Help("Shares the report over your home Wi-Fi with a short code.")) { _ -> DiagUi.shareFlow(this@SettingsActivity) })
        add(Open("diag_mark", "Mark a problem now", null, { null }, Help("Puts a mark in the report at this moment, so the problem is easy to find.")) { _ -> DiagUi.mark("Settings", this@SettingsActivity) })
        add(Open("diag_clear", "Clear the report", null, { null }, Help("Deletes everything recorded so far. Recording goes on if the report is on."), danger = true, arrow = false) { _ ->
            confirm("Clear the report?", "Everything recorded so far is deleted. Recording goes on if the problem report is on.", "Clear") { Diag.clear(); reshow() }
        })
        } })
        add(Custom("credits", "", null) { holder ->
            holder.addView(TextView(this@SettingsActivity).apply {
                text = "This product uses the TMDB API but is not endorsed or certified by TMDB. Ratings come from MDBList. Trailers play from YouTube."
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(0x99AEB5C4.toInt())
                setLineSpacing(0f, 1.25f)
                setPadding(dp(15), dp(26), dp(15), 0)
            })
        })
    }

    /**
     * The report's numbers and warnings, read from its file off the screen's thread (review, 27 Nov: the page read the
     * whole file many times on the screen's thread); kept 10 seconds. Null while the first reading is on its way.
     */
    private var diagCache: Pair<Diag.Stats, List<Diag.Warning>>? = null
    private var diagAt = 0L
    @Volatile private var diagReading = false
    private fun diagNow(): Pair<Diag.Stats, List<Diag.Warning>>? {
        if ((diagCache == null || System.currentTimeMillis() - diagAt > 10_000) && !diagReading) {
            diagReading = true
            Thread {
                val got = runCatching { Diag.stats() to Diag.warnings() }.getOrNull()
                runOnUiThread {
                    diagReading = false
                    if (got == null || isFinishing || isDestroyed) return@runOnUiThread
                    val first = diagCache == null
                    diagCache = got; diagAt = System.currentTimeMillis()
                    if (first && open?.id == "help") reshow() else if (open?.id == "help") refreshAll()
                }
            }.start()
        }
        return diagCache
    }

    /** Account, server response time and download speed; the results show in the help panel. */
    private fun connectionCheck(line: View) {
        if (checking) return
        fun redraw() { if ((currentFocus?.tag as? String) == "connection") drawn["connection"]?.first?.let { showHelp(it) } }
        val api = Session.api(this) ?: run { checkLines = listOf("Open a playlist first" to SettingsUi.RED); redraw(); return }
        checking = true
        val steps = listOf("Provider", "Account", "Connections in use", "Download speed")
        checkLines = steps.map { "$it …" to SettingsUi.DIM }
        refreshAll()
        val out = ArrayList<Pair<String, Int>>()
        redraw()
        fun add(t: String, good: Boolean?) {
            out += t to when (good) { true -> SettingsUi.GREEN; false -> SettingsUi.RED; null -> SettingsUi.DIM }
            // The answers so far, then the steps still to come with their grey dots.
            checkLines = out.toList() + steps.drop(out.size).map { "$it …" to SettingsUi.DIM }
            redraw()
        }
        lifecycleScope.launch {
            try {
                val t0 = System.currentTimeMillis()
                val info = try { api.userInfo() } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
                val ms = System.currentTimeMillis() - t0
                if (info == null) { add("Provider not reachable", false); return@launch }
                add("Provider answers in $ms ms", ms < 1500)
                add("Account: " + (info.status ?: "Unknown") + (info.expDate?.let { " · until " + formatDate(it) } ?: ""), accountProblem(info) == null)
                val used = info.activeCons?.toIntOrNull()
                val max = info.maxConnections?.toIntOrNull()
                if (used != null && max != null) add("Connections in use: $used of $max", used < max)
                val movie = (Session.streamCache["MOVIE:__all__"] ?: api.categories(ContentType.MOVIE).firstOrNull()?.let { api.streams(ContentType.MOVIE, it.id) })?.firstOrNull()
                val testUrl = movie?.let { api.movieUrl(it.id, it.ext) }
                    ?: (Session.streamCache["LIVE:__all__"] ?: api.categories(ContentType.LIVE).firstOrNull()?.let { api.streams(ContentType.LIVE, it.id) })?.firstOrNull()?.let { api.liveUrl(it.id, "ts") }
                if (testUrl == null) { add("Download speed: nothing to test with", null); return@launch }
                val mbps = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { measureSpeed(testUrl) }
                if (mbps == null) add("Download speed: couldn't measure", false)
                else add(String.format(java.util.Locale.US, "Download speed %.1f Mbps · %s", mbps, when {
                    mbps >= 25 -> "great for 4K"
                    mbps >= 8 -> "good for HD"
                    mbps >= 3 -> "enough for SD"
                    else -> "too slow, expect buffering"
                }), mbps >= 8)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                add("Couldn't finish. Try again in a moment.", false)
            } finally {
                checking = false
                checkLines = out.toList().ifEmpty { listOf("Couldn't check" to SettingsUi.RED) }
                refreshAll()
                redraw()
            }
        }
    }

    /** Megabits per second over about 5 seconds of a stream; null when nothing could be read. */
    private fun measureSpeed(url: String): Double? {
        var target = url
        var conn: java.net.HttpURLConnection? = null
        try {
            for (hop in 0 until 5) {
                val c = (java.net.URL(target).openConnection() as java.net.HttpURLConnection).apply {
                    connectTimeout = 8_000
                    readTimeout = 8_000
                    instanceFollowRedirects = false
                    setRequestProperty("User-Agent", USER_AGENT)
                }
                val code = c.responseCode
                if (code in 300..399) {
                    val next = c.getHeaderField("Location") ?: return null
                    c.disconnect()
                    target = java.net.URL(java.net.URL(target), next).toString()
                    continue
                }
                if (code !in 200..299) { c.disconnect(); return null }
                conn = c
                break
            }
            val input = conn?.inputStream ?: return null
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            val start = System.nanoTime()
            val stop = start + 5_000_000_000L
            while (System.nanoTime() < stop && total < 40L * 1024 * 1024) {
                val n = input.read(buffer)
                if (n < 0) break
                total += n
            }
            val seconds = (System.nanoTime() - start) / 1e9
            return if (total == 0L || seconds <= 0) null else total * 8 / seconds / 1_000_000
        } catch (e: Exception) {
            return null
        } finally {
            conn?.disconnect()
        }
    }
}
