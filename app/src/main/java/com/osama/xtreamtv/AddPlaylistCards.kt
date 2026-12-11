package com.osama.xtreamtv

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat

/**
 * Add playlist v2 (approved 29 Nov, pictures 6-12b and 6-12d): the card while Glint checks the playlist (sparkle, plain
 * words, Cancel), the clear yes when it works (active until, screens), and the Ready card after it (a name, an avatar,
 * Open at start). One frosted card that changes in place, so the screen never jumps between windows.
 */
class AddPlaylistCards(private val a: Activity) {
    private val d = Dialog(a)
    private val box = LinearLayout(a)
    private fun dp(v: Int) = (v * a.resources.displayMetrics.density).toInt()

    var onCancel: (() -> Unit)? = null

    init {
        box.orientation = LinearLayout.VERTICAL
        box.gravity = Gravity.CENTER_HORIZONTAL
        box.setPadding(dp(40), dp(34), dp(40), dp(30))
        box.background = GradientDrawable().apply { cornerRadius = dp(26).toFloat(); setColor(GlintInk.CARD_SOLID); setStroke(1, 0x1FFFFFFF) }
        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        d.setContentView(box, ViewGroup.LayoutParams(dp(500), ViewGroup.LayoutParams.WRAP_CONTENT))
        d.window?.setBackgroundDrawable(ColorDrawable(0))
        d.window?.setDimAmount(0.72f)
        d.setCancelable(true)
        d.setOnCancelListener { onCancel?.invoke() }
    }

    fun dismiss() { if (d.isShowing) d.dismiss() }
    val showing get() = d.isShowing

    private fun text(t: CharSequence, sp: Float, color: Int, light: Boolean = false, top: Int = 0) = TextView(a).apply {
        text = t; setTextSize(TypedValue.COMPLEX_UNIT_SP, sp); setTextColor(color); gravity = Gravity.CENTER_HORIZONTAL
        typeface = ResourcesCompat.getFont(a, if (light) R.font.glint_sans_light else R.font.glint_sans_regular)
        setPadding(0, dp(top), 0, 0); setLineSpacing(0f, 1.25f)
    }

    private fun row(vararg pills: View) = FlowRow(a).apply {
        pills.forEach { addView(it, ViewGroup.MarginLayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(6); rightMargin = dp(6) }) }
    }

    private fun addRow(r: View, top: Int) = box.addView(r, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(top); gravity = Gravity.CENTER_HORIZONTAL })

    /** 6-12b left: while it checks. */
    fun checking() {
        box.removeAllViews()
        box.addView(GlintPulse(a), LinearLayout.LayoutParams(dp(48), dp(48)).apply { bottomMargin = dp(16) })
        box.getChildAt(0).visibility = View.VISIBLE
        box.addView(text("Checking your playlist…", 26f, TEXT, light = true))
        box.addView(text("Asking your provider. This takes a few seconds.", 14f, SUB, top = 8))
        val cancel = Glint.pill(a, "Cancel").apply { setOnClickListener { d.dismiss(); onCancel?.invoke() } }
        addRow(row(cancel), 26)
        if (!d.isShowing) d.show()
        cancel.post { cancel.requestFocus() }
    }

    /** 6-12b right: the clear yes. [onNext] goes on (the Ready card when adding, Home when editing). */
    fun works(host: String, info: UserInfo, next: String, onNext: () -> Unit) {
        box.removeAllViews()
        box.addView(ImageView(a).apply {
            setImageDrawable(ContextCompat.getDrawable(a, R.drawable.ic_g_check)?.mutate()?.apply { setTint(0xFF7FE3AA.toInt()) })
            setPadding(dp(14), dp(14), dp(14), dp(14))
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x294CD98A); setStroke(dp(2), 0x994CD98A.toInt()) }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(64), dp(64)).apply { bottomMargin = dp(16) })
        box.addView(text("Your playlist works", 26f, TEXT, light = true))
        box.addView(text(host, 14f, SUB, top = 6))
        val facts = mutableListOf<View>()
        facts += Glint.chip(a, info.expDate?.let { "Active until " + java.text.SimpleDateFormat("d MMM yyyy", java.util.Locale.US).format(java.util.Date(it * 1000)) } ?: "Active, no end date")
        info.maxConnections?.toIntOrNull()?.takeIf { it > 0 }?.let { facts += Glint.chip(a, if (it == 1) "1 screen" else "$it screens") }
        addRow(row(*facts.toTypedArray()), 18)
        val go = Glint.pill(a, next, main = true).apply { setOnClickListener { onNext() } }
        addRow(row(go), 26)
        d.setCancelable(false)
        if (!d.isShowing) d.show()
        go.post { go.requestFocus() }
    }

    /**
     * 6-12d: Ready. [suggested] name (from the provider's address), the avatar row (first letter, four pictures, More),
     * Open at start when there are two or more playlists. [onDone] gets the name.
     */
    fun ready(p: Playlist, suggested: String, several: Boolean, onDone: (String) -> Unit) {
        val prefs = Prefs(a)
        box.removeAllViews()
        box.gravity = Gravity.START
        box.addView(text("Ready", 30f, TEXT, light = true).apply { gravity = Gravity.START })
        box.addView(label("Name", 14))
        val name = EditText(a).apply {
            setText(suggested); setSelection(suggested.length)
            setTextColor(TEXT); setHintTextColor(SUB); isSingleLine = true; hint = "Playlist name"
            setBackgroundResource(R.drawable.bg_glass_input)
            setPadding(dp(18), dp(12), dp(18), dp(12))
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE or android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
        }
        box.addView(name, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        box.addView(text("Taken from your provider; change it if you like", 13f, SUB, top = 6).apply { gravity = Gravity.START; setPadding(dp(6), dp(6), 0, 0) })
        box.addView(label("Avatar", 18))
        // A row that wraps: "More" was cut to "Mor" at the card's edge (owner, 11 Dec; size rule: short labels in full).
        val avs = FlowRow(a)
        var chosen: String? = prefs.avatar(p.id)
        val circles = ArrayList<Pair<String?, TextView>>()
        fun mark() = circles.forEach { (k, v) -> v.isActivated = k == chosen }
        fun circle(key: String?, colour: Int, content: CharSequence) = TextView(a).apply {
            text = content; gravity = Gravity.CENTER; setTextColor(0xFFFFFFFF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f); typeface = ResourcesCompat.getFont(a, R.font.glint_sans_light)
            isFocusable = true
            background = StateListDrawable().apply {
                fun disc(ring: Int) = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL; gradientType = GradientDrawable.RADIAL_GRADIENT; gradientRadius = dp(40).toFloat()
                    setGradientCenter(0.35f, 0.3f); colors = intArrayOf(colour or 0xFF000000.toInt(), 0xFF0B0D12.toInt())
                    if (ring != 0) setStroke(dp(3), ring)
                }
                addState(intArrayOf(android.R.attr.state_focused), disc(0xFFFFFFFF.toInt()))
                addState(intArrayOf(android.R.attr.state_activated), disc(a.themeColor(R.attr.appAccent)))
                addState(intArrayOf(), disc(0))
            }
            setOnClickListener { chosen = key; mark() }
            circles += key to this
            avs.addView(this, LinearLayout.LayoutParams(dp(58), dp(58)).apply { rightMargin = dp(12) })
        }
        val letter = (name.text.toString().trim().firstOrNull() ?: 'P').uppercaseChar().toString()
        val first = circle(null, 0xFF2F7BEA.toInt(), letter)
        name.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(s: android.text.Editable?) { first.text = (s?.toString()?.trim()?.firstOrNull() ?: 'P').uppercaseChar().toString() }
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, af: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
        })
        for (av in Avatars.ALL.take(4)) circle(av.key, av.colour, Avatars.text(a, av, dp(30)))
        val more = Glint.pill(a, "More").apply {
            setOnClickListener {
                prefs.setAvatar(p.id, chosen, prefs.avatarColor(p.id))
                AvatarPicker.show(a, p.copy(name = name.text.toString().trim().ifEmpty { suggested })) { chosen = prefs.avatar(p.id); mark() }
            }
        }
        avs.addView(more, ViewGroup.MarginLayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        mark()
        box.addView(avs, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
        var atStart = false
        val startPill = if (several) Glint.pill(a, "Open at start: Off").apply {
            setOnClickListener { atStart = !atStart; text = if (atStart) "Open at start: On" else "Open at start: Off" }
        } else null
        val done = Glint.pill(a, "Done", main = true).apply {
            setOnClickListener {
                prefs.setAvatar(p.id, chosen, prefs.avatarColor(p.id))
                if (atStart) prefs.defaultPlaylistId = p.id
                d.dismiss()
                onDone(name.text.toString().trim().ifEmpty { suggested })
            }
        }
        val buttons = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
        buttons.addView(done)
        startPill?.let { buttons.addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(12) }) }
        box.addView(buttons, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(24) })
        d.setCancelable(false)
        if (!d.isShowing) d.show()
        done.post { done.requestFocus() }
    }

    private fun label(t: String, top: Int) = text(t, 13f, SUB, top = top).apply { gravity = Gravity.START; setPadding(dp(6), dp(top), 0, dp(6)) }

    companion object {
        private const val TEXT = GlintInk.TEXT
        private const val SUB = GlintInk.SUB

        /** "tv.example-provider.com" -> "Example-provider": a readable name the family can change. */
        fun suggestedName(base: String): String {
            val host = android.net.Uri.parse(base).host ?: base.substringAfter("://")
            val parts = host.split('.').filter { it.isNotBlank() }
            if (parts.isEmpty() || host.all { it.isDigit() || it == '.' }) return "My playlist"
            val skip = setOf("www", "tv", "iptv", "line", "live", "m", "s", "srv", "server", "portal", "panel", "cdn")
            val main = parts.dropLast(if (parts.size > 1) 1 else 0).firstOrNull { it.lowercase() !in skip } ?: parts.first()
            return main.replaceFirstChar { it.uppercaseChar() }
        }

        /** The plain-words message for a failed check (picture 6-12c), and which field it belongs under. */
        fun problemOf(context: Context, e: Exception): Pair<String, Boolean> {
            val m = e.message.orEmpty()
            return when {
                !Net.online(context) -> "No internet on this TV. Check the Wi-Fi." to false
                m.contains("Wrong username or password") -> "Wrong username or password. Check them and try again." to false
                m.contains("doesn't look like an Xtream") || e is org.json.JSONException -> "This isn't a playlist address. Check it with your provider." to true
                e is java.net.UnknownHostException || e is java.net.ConnectException || e is java.net.SocketTimeoutException || e is java.net.NoRouteToHostException ->
                    "This server doesn't answer. Check the address." to true
                else -> "This server doesn't answer. Check the address." to true
            }
        }
    }
}
