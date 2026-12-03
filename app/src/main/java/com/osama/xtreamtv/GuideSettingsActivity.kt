package com.osama.xtreamtv

import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.TextViewCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Settings › TV guide (owner approved the picture, 27 Nov): the guide addresses, each with a short name,
 * how many of our channels it gives programmes to, when it was last read and where it came from
 * ("This TV", later "Family"), and the provider's own guide shown by itself. OK on an address opens a
 * small list in the quick-menu style (show its channels, update now, move up / down, remove); "Add guide
 * address" offers the phone (scan, paste, send) and the remote's keyboard; "Times are off by" moves every
 * guide's times. The fetching itself is [GuideSources].
 */
class GuideSettingsActivity : AppCompatActivity() {

    override fun attachBaseContext(newBase: android.content.Context) = super.attachBaseContext(Look.wrap(newBase))

    companion object {
        private val PHONE_PORT = if (BuildConfig.GLINT_TEST) 8196 else 8096
        private const val TEXT = 0xFFF2F4F8.toInt()
        private const val DIM = 0xFF9AA3B5.toInt()
        private const val QUIET = 0xFF6E7687.toInt()
        private const val GREEN = 0xFF4CC38A.toInt()
        private const val RED = 0xFFFF7A7E.toInt()
        private const val GREY = 0xFF6E7687.toInt()
    }

    private lateinit var list: LinearLayout
    private lateinit var side: FrameLayout
    private lateinit var summary: TextView
    private var phone: PhonePage? = null
    @Volatile private var phoneNote = ""
    private val refresh: () -> Unit = { build(currentFocus?.tag as? String) }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Appearance.apply(this)
        val edge = resources.getDimensionPixelSize(R.dimen.g_edge)
        val root = FrameLayout(this).apply {
            background = obtainStyledAttributes(intArrayOf(R.attr.appBackground)).let { a -> a.getDrawable(0).also { a.recycle() } }
        }
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(edge, dp(24), edge, dp(16)) }
        root.addView(page, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        page.addView(text("Settings  ›  TV guide", R.style.GText_Label, DIM))
        page.addView(text("TV guide", R.style.GText_Title, TEXT).apply { setPadding(0, dp(6), 0, 0) })
        summary = text("", R.style.GText_Body, DIM).apply { setPadding(0, dp(4), 0, dp(14)) }
        page.addView(summary)

        val body = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        page.addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        val scroll = FocusScrollView(this).apply { isVerticalScrollBarEnabled = false; showEdges = true }
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(4), dp(4), dp(4), dp(4)) }
        scroll.addView(list, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        body.addView(scroll, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.25f))
        side = FrameLayout(this)
        body.addView(side, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.75f).apply { leftMargin = dp(32) })
        // Settings' own background (owner, 27 Nov: every page opened from Settings follows it).
        SettingsBackdrop.attach(this, root)
        setContentView(root)
        build(null)
    }

    override fun onResume() {
        super.onResume()
        GuideSources.watchers.add(refresh)
    }

    override fun onPause() {
        GuideSources.watchers.remove(refresh)
        super.onPause()
    }

    override fun onDestroy() {
        phone?.stop()
        super.onDestroy()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // Back closes the side list first, then leaves.
        if (event.keyCode == KeyEvent.KEYCODE_BACK && side.childCount > 0) {
            if (event.action == KeyEvent.ACTION_UP) closeSide()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    // ---- The page ----

    private fun build(focusTag: String?) {
        list.removeAllViews()
        val addresses = GuideSources.addresses(this)
        val linkedTotal = addresses.flatMap { GuideSources.linkedIds(this, it) }.toSet().size
        val last = GuideSources.lastRun(this)
        summary.text = when {
            addresses.isEmpty() -> "Add a guide address to see what is on now and next on your channels"
            GuideSources.isRunning -> "Updating the guides…"
            last == 0L -> "Not read yet"
            else -> "Programmes for $linkedTotal of your channels  ·  updated ${whenText(last)}"
        }
        list.addView(section("GUIDE ADDRESSES", if (addresses.size > 1) "The first one wins when two guides have a channel" else null))
        for (url in addresses) list.addView(addressRow(url))
        list.addView(providerRow())

        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(14), 0, dp(6)) }
        buttons.addView(Glint.pill(this, "Add guide address", R.drawable.ic_g_plus, main = true).apply { tag = "add"; setOnClickListener { openAdd() } })
        buttons.addView(Glint.pill(this, "Update now", R.drawable.ic_g_refresh).apply {
            tag = "update"
            isEnabled = addresses.isNotEmpty()
            setOnClickListener { GuideSources.runNow(this@GuideSettingsActivity); build("update") }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(12) })
        list.addView(buttons)

        list.addView(section("MORE", null))
        val offset = GuideSources.offsetHours(this)
        list.addView(simpleRow("titles", "Programme names on Arabic channels", if (GuideSources.arabicTitles(this)) "Arabic" else "English") { openTitles() })
        list.addView(simpleRow("offset", "Times are off by", offsetText(offset)) { openOffset() })
        list.addView(text("Addresses with a password in them stay on this TV and are never shared.", R.style.GText_Label, QUIET).apply { setPadding(dp(4), dp(14), 0, 0) })

        val target = focusTag?.let { list.findViewWithTag<View>(it) } ?: list.findViewWithTag(addresses.firstOrNull() ?: "add")
        // After the first layout (a request before it is lost): the highlight starts on the first address.
        list.post { target?.requestFocus() }
    }

    private fun section(title: String, note: String?) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.BOTTOM
        setPadding(dp(4), dp(12), 0, dp(8))
        addView(text(title, R.style.GText_Label, DIM))
        if (note != null) addView(text(note, R.style.GText_Label, QUIET).apply { setPadding(dp(18), 0, 0, 0) })
    }

    /** A card row: white when the highlight is on it. */
    private fun card(tag: String, onClick: () -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isFocusable = true
        isClickable = true
        this.tag = tag
        setTag(R.id.focus_fx, true)
        minimumHeight = dp(64)
        setPadding(dp(20), dp(10), dp(18), dp(10))
        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply { cornerRadius = dp(16).toFloat(); setColor(0xF2FFFFFF.toInt()) })
            addState(intArrayOf(), GradientDrawable().apply { cornerRadius = dp(16).toFloat(); setColor(0xFF141720.toInt()) })
        }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) }
        setOnClickListener { onClick() }
    }

    private val rowText get() = androidx.core.content.ContextCompat.getColorStateList(this, R.color.g_pill_text)

    private fun addressRow(url: String): View {
        val st = GuideSources.status(this, url)
        val linked = GuideSources.linkedIds(this, url).size
        val (dot, count, line) = when {
            st == null -> Triple(GREY, "not read yet", if (GuideSources.isRunning) "reading now…" else "it is read at the next update")
            !st.ok -> Triple(RED, "0 channels", "couldn't be read (${st.note.ifEmpty { "no guide in it" }})  ·  will try again at the next update")
            else -> Triple(GREEN, TextRules.counted(linked, "channel"), "updated ${whenText(st.at)}${if (st.note.isNotEmpty()) "  ·  ${st.note}" else ""}")
        }
        val family = GuideSources.isFamily(this, url)
        return statusRow(url, GuideSources.nameOf(this, url), shortAddress(url), dot, count, line, if (family) "Family" else "This TV") { openAddressMenu(url) }
    }

    private fun providerRow(): View {
        val playlist = Prefs(this).activeId.orEmpty()
        val groups = LiveChannels.cachedOnly(playlist)
        val withId = groups?.count { !it.guideId.startsWith("name:") } ?: 0
        val (dot, count, line) = if (withId > 0) Triple(GREEN, "$withId channels", "read channel by channel when you look at them")
            else Triple(GREY, "no guide", "this provider sends no programmes")
        return statusRow("provider", "Your provider", "the playlist's own guide", dot, count, line, "Automatic") { }
    }

    private fun statusRow(tag: String, title: String, address: String, dot: Int, count: String, line: String, origin: String, onClick: () -> Unit): View {
        val row = card(tag, onClick)
        val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; isDuplicateParentStateEnabled = true }
        left.addView(text(title, R.style.GText_Body, null).apply { setTextColor(rowText); isDuplicateParentStateEnabled = true; typeface = androidx.core.content.res.ResourcesCompat.getFont(context, R.font.glint_sans_medium) })
        left.addView(text(address, R.style.GText_Label, null).apply { setTextColor(rowText); isDuplicateParentStateEnabled = true; alpha = 0.65f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE })
        row.addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val mid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), 0, dp(16), 0); isDuplicateParentStateEnabled = true }
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; isDuplicateParentStateEnabled = true }
        top.addView(View(this).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(dot) } }, LinearLayout.LayoutParams(dp(10), dp(10)).apply { rightMargin = dp(8) })
        top.addView(text(count, R.style.GText_Body, null).apply { setTextColor(rowText); isDuplicateParentStateEnabled = true })
        mid.addView(top)
        mid.addView(text(line, R.style.GText_Label, null).apply { setTextColor(rowText); isDuplicateParentStateEnabled = true; alpha = 0.65f; maxLines = 2 })
        row.addView(mid, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(text(origin, R.style.GText_Label, null).apply {
            setTextColor(rowText); isDuplicateParentStateEnabled = true
            setPadding(dp(12), dp(4), dp(12), dp(4))
            // A soft chip: light on the dark row, a quiet grey on the white highlight.
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply { cornerRadius = dp(999).toFloat(); setColor(0x1A0B0D12) })
                addState(intArrayOf(), GradientDrawable().apply { cornerRadius = dp(999).toFloat(); setColor(0x26FFFFFF) })
            }
        })
        return row
    }

    private fun simpleRow(tag: String, label: String, value: String, onClick: () -> Unit): View {
        val row = card(tag, onClick)
        row.addView(text(label, R.style.GText_Body, null).apply { setTextColor(rowText); isDuplicateParentStateEnabled = true }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(text("$value   ›", R.style.GText_Body, null).apply { setTextColor(rowText); isDuplicateParentStateEnabled = true; alpha = 0.65f })
        return row
    }

    // ---- The side lists ----

    private fun openList(title: String, note: String?, lines: List<Triple<String, String?, () -> Unit>>, ticked: Int = -1) {
        closeSide(refocus = false)
        val holder = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        holder.addView(text(title, R.style.GText_Body, TEXT).apply { typeface = androidx.core.content.res.ResourcesCompat.getFont(context, R.font.glint_sans_medium) })
        if (note != null) holder.addView(text(note, R.style.GText_Label, DIM).apply { setPadding(0, dp(2), 0, dp(10)) })
        val column = GlintList.column(this)
        lines.forEachIndexed { i, (label, quiet, act) ->
            GlintList.add(column, GlintList.line(this, label, quiet, tickable = ticked >= 0, ticked = i == ticked) { act() }.apply {
                setOnFocusChangeListener { _, f -> if (f) GlintList.showLine(column, i) }
            })
        }
        val (panel, shown) = GlintList.panel(this, column, side.height - dp(80))
        holder.addView(panel, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, GlintList.height(this, shown)))
        side.addView(holder, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        GlintList.appear(holder)
        column.getChildAt(ticked.coerceAtLeast(0))?.requestFocus()
    }

    private var sideFrom: String? = null

    private fun closeSide(refocus: Boolean = true) {
        side.removeAllViews()
        phone?.stop(); phone = null
        if (refocus) sideFrom?.let { t -> list.findViewWithTag<View>(t)?.requestFocus() }
    }

    private fun openAddressMenu(url: String) {
        sideFrom = url
        val st = GuideSources.status(this, url)
        val family = GuideSources.isFamily(this, url)
        val own = GuideSources.ownAddresses(this)
        val i = own.indexOf(url)
        val lines = ArrayList<Triple<String, String?, () -> Unit>>()
        lines += Triple("Show its channels", "${GuideSources.linkedIds(this, url).size}", { showChannels(url) })
        lines += Triple("Update now", null, { closeSide(); GuideSources.runNow(this); build(url) })
        // The family's guides are ordered and removed on the family dashboard (only the owner can); this TV's own here.
        if (!family) {
            if (i > 0) lines += Triple("Move up", null, { GuideSources.move(this, url, up = true); closeSide(false); build(url) })
            if (i in 0 until own.size - 1) lines += Triple("Move down", null, { GuideSources.move(this, url, up = false); closeSide(false); build(url) })
            lines += Triple("Remove from this TV", null, { GuideSources.remove(this, url); closeSide(false); build(null) })
        }
        val note = listOfNotNull(st?.takeIf { it.ok }?.let { "${it.channels} guide channels in it" }, if (family) "From the family library: changed on the family dashboard" else null).joinToString("  ·  ")
        openList(GuideSources.nameOf(this, url), note.ifEmpty { null }, lines)
    }

    private fun showChannels(url: String) {
        val ids = GuideSources.linkedIds(this, url)
        val playlist = Prefs(this).activeId.orEmpty()
        val names = LiveChannels.cachedOnly(playlist)
            ?.filter { it.guideId in ids }?.map { it.name }?.sortedBy { it.lowercase() }.orEmpty()
        openList("Its channels", "${names.size} of your channels get programmes from it",
            names.ifEmpty { listOf("None yet") }.map { Triple<String, String?, () -> Unit>(it, null, {}) })
    }

    private fun openOffset() {
        sideFrom = "offset"
        val values = (-3..3).toList()
        val now = GuideSources.offsetHours(this)
        openList("Times are off by", "Moves every guide's times, for a guide that is early or late",
            values.map { h -> Triple<String, String?, () -> Unit>(offsetText(h), null, { GuideSources.setOffsetHours(this, h); GuideSources.runNow(this); closeSide(false); build("offset") }) },
            ticked = values.indexOf(now).coerceAtLeast(0))
    }

    /** Arabic or English programme names on Arabic channels, when a guide lists both (owner, 27 Nov: Arabic first). */
    private fun openTitles() {
        sideFrom = "titles"
        val arabic = GuideSources.arabicTitles(this)
        fun choose(on: Boolean) { GuideSources.setArabicTitles(this, on); GuideSources.runNow(this); closeSide(false); build("titles") }
        openList("Programme names on Arabic channels", "When a guide has them in both languages",
            listOf(Triple<String, String?, () -> Unit>("Arabic", null, { choose(true) }), Triple<String, String?, () -> Unit>("English", null, { choose(false) })),
            ticked = if (arabic) 0 else 1)
    }

    private fun offsetText(h: Int) = when { h == 0 -> "0 hours"; h > 0 -> "$h hour${if (h > 1) "s" else ""} later"; else -> "${-h} hour${if (h < -1) "s" else ""} earlier" }

    /** Add: the phone (scan the code, paste, send) or the remote's keyboard. */
    private fun openAdd() {
        sideFrom = "add"
        closeSide(refocus = false)
        val holder = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(18), dp(22), dp(18))
            background = GradientDrawable().apply { cornerRadius = dp(20).toFloat(); setColor(0xFA111419.toInt()); setStroke(dp(1), 0x1FFFFFFF) }
        }
        holder.addView(text("Add guide address", R.style.GText_Body, TEXT).apply { typeface = androidx.core.content.res.ResourcesCompat.getFont(context, R.font.glint_sans_medium) })
        val page = PhonePage(PHONE_PORT, 5 * 60_000L, handle = { path, method, fields, _ -> phoneAnswer(path, method, fields) })
        val url = page.address()
        if (url != null && page.start()) {
            phone = page
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(12), 0, dp(12)) }
            row.addView(ImageView(this).apply {
                setImageBitmap(PhonePage.qr(url, dp(132)))
                setBackgroundColor(0xFFFFFFFF.toInt()); setPadding(dp(6), dp(6), dp(6), dp(6))
            }, LinearLayout.LayoutParams(dp(144), dp(144)))
            row.addView(text("Scan with your phone, paste the address there and send it. Same Wi-Fi as this TV.", R.style.GText_Label, DIM).apply { setPadding(dp(16), 0, 0, 0) },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            holder.addView(row)
        } else {
            holder.addView(text("The phone page needs the TV on your home Wi-Fi. Type the address below instead.", R.style.GText_Label, DIM).apply { setPadding(0, dp(8), 0, dp(8)) })
        }
        val status = text("", R.style.GText_Label, 0xFFFFD60A.toInt()).apply { visibility = View.GONE }
        val field = EditText(this).apply {
            tag = "address_field"
            hint = "Or type it: https://…"
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_DONE
            setTextColor(TEXT); setHintTextColor(QUIET)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, resources.getDimension(R.dimen.g_text_label))
            background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(0x14FFFFFF); setStroke(dp(1), 0x33FFFFFF) }
            setPadding(dp(14), dp(10), dp(14), dp(10))
            setOnEditorActionListener { v, action, _ ->
                if (action == EditorInfo.IME_ACTION_DONE) {
                    val ok = addAddress(v.text.toString())
                    status.text = if (ok) "Added. The guide is being read now." else "That is not a web address (it starts with http:// or https://)."
                    status.visibility = View.VISIBLE
                    if (ok) v.postDelayed({ closeSide(false); build(GuideSources.addresses(this@GuideSettingsActivity).lastOrNull()) }, 1200)
                    true
                } else false
            }
        }
        holder.addView(field, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        holder.addView(status)
        side.addView(holder, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        GlintList.appear(holder)
        field.requestFocus()
        // The phone's address arrives while the page is open: the list shows it at once.
        val tick = object : Runnable {
            override fun run() {
                if (side.indexOfChild(holder) < 0 || isFinishing) return
                if (phoneNote.isNotEmpty()) { status.text = phoneNote; status.visibility = View.VISIBLE; phoneNote = "" ; build("add") }
                holder.postDelayed(this, 1000)
            }
        }
        holder.post(tick)
    }

    private fun addAddress(u: String): Boolean {
        val ok = GuideSources.add(this, u)
        if (ok) GuideSources.runNow(this)
        return ok
    }

    /** The phone page: one field; the answer says whether the TV took it. */
    private fun phoneAnswer(path: String, method: String, fields: Map<String, String>): PhonePage.Response {
        if (method == "POST") {
            val u = fields["url"].orEmpty().trim()
            val ok = GuideSources.isAddress(u)
            if (ok) runOnUiThread { addAddress(u) ; phoneNote = "Added from your phone. The guide is being read now." }
            return PhonePage.Response(PhonePage.page("Guide address",
                PhonePage.result(ok, if (ok) "Sent. The TV is reading the guide now." else "That is not a web address (it starts with http:// or https://).") +
                    (if (ok) "" else form()), symbol = "menu", heading = "TV guide"))
        }
        return PhonePage.Response(PhonePage.page("Guide address", form(), symbol = "menu", heading = "Add a TV guide"))
    }

    private fun form(): String =
        "<form method=post><label>Guide address (XMLTV, ends in .xml or .xml.gz)</label>" +
            "<input name=url type=url autocomplete=off autocapitalize=off spellcheck=false placeholder='https://…' required>" +
            "<button type=submit>Send to TV</button></form>" +
            "<p class=small>Addresses with a password in them stay on this TV.</p>"

    // ---- Small helpers ----

    private fun text(t: String, style: Int, color: Int?) = TextView(this).apply {
        TextViewCompat.setTextAppearance(this, style)
        text = t
        if (color != null) setTextColor(color)
    }

    private fun shortAddress(url: String): String = runCatching {
        val u = java.net.URL(url)
        "${u.host.removePrefix("www.")}  ›  ${u.path.substringAfterLast('/')}"
    }.getOrDefault(url)

    private fun whenText(ms: Long): String {
        val today = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
        val day = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date(ms))
        val time = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ms))
        return if (day == today) "today $time" else SimpleDateFormat("d MMM, HH:mm", Locale.getDefault()).format(Date(ms))
    }
}
