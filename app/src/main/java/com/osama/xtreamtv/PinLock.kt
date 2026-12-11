package com.osama.xtreamtv

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat

/**
 * PIN lock (plan x5, step 6, approved picture 6-3). OFF by default. A 4-digit PIN, asked only where the family chooses:
 * to open Settings, to change playlists (add, remove, edit), to open a locked playlist, and to show adult categories
 * again (until Glint closes). The remote's number keys type it; the pad is there too. Forgot it: any saved playlist's
 * own password resets it (no email, no account). Only a salted hash is kept, never the PIN itself.
 */
object PinLock {
    private const val TEXT = GlintInk.TEXT
    private const val SUB = GlintInk.SUB
    private const val WRONG = GlintInk.DANGER
    /** After a right PIN, Settings and playlist changes don't ask again for this long (one errand, one PIN). */
    private const val GRACE_MS = 3 * 60_000L

    private fun store(c: Context) = c.applicationContext.getSharedPreferences("xtream", Context.MODE_PRIVATE)

    /** Adult categories shown again with the PIN, until Glint closes (this process). */
    @Volatile var adultShown = false
        private set
    private var okAt = 0L
    private var wrongCount = 0
    private var waitUntil = 0L

    fun isSet(c: Context) = store(c).getString("pin_hash", null) != null
    var Context.pinSettings: Boolean
        get() = store(this).getBoolean("pin_settings", true)
        set(v) = store(this).edit().putBoolean("pin_settings", v).apply()
    var Context.pinPlaylists: Boolean
        get() = store(this).getBoolean("pin_playlists", true)
        set(v) = store(this).edit().putBoolean("pin_playlists", v).apply()
    var Context.pinAdult: Boolean
        get() = store(this).getBoolean("pin_adult", false)
        set(v) = store(this).edit().putBoolean("pin_adult", v).apply()

    fun isLocked(c: Context, playlistId: String) = isSet(c) && playlistId in store(c).getStringSet("pin_locked", emptySet()).orEmpty()
    fun setLocked(c: Context, playlistId: String, locked: Boolean) {
        val now = store(c).getStringSet("pin_locked", emptySet()).orEmpty().toMutableSet()
        if (locked) now += playlistId else now -= playlistId
        store(c).edit().putStringSet("pin_locked", now).apply()
    }

    /** Adult categories are hidden right now (read by the category and title lists). */
    fun hideAdult(c: Context) = !adultShown && isSet(c) && c.pinAdult

    /**
     * The lists are read again only when what is shown really changes (30 Nov: switching "Hide adult categories" in a
     * test emptied the saved lists and Home rebuilt every row): adult categories must exist and the hiding must flip.
     */
    fun afterChange(c: Context, hiddenBefore: Boolean) {
        if (hiddenBefore == hideAdult(c) || adultIds.values.none { it.isNotEmpty() }) return
        Session.streamCache.clear(); Session.categoryCache.clear()
    }

    /** Adult category ids per type, noted when the categories are read (titles carry only the id). */
    val adultIds = java.util.concurrent.ConcurrentHashMap<ContentType, Set<String>>()

    private fun hash(salt: String, pin: String): String =
        java.security.MessageDigest.getInstance("SHA-256").digest("$salt:$pin".toByteArray()).joinToString("") { "%02x".format(it) }

    private fun matches(c: Context, pin: String): Boolean {
        val s = store(c)
        val salt = s.getString("pin_salt", null) ?: return false
        return hash(salt, pin) == s.getString("pin_hash", null)
    }

    private fun save(c: Context, pin: String) {
        val salt = java.util.UUID.randomUUID().toString()
        store(c).edit().putString("pin_salt", salt).putString("pin_hash", hash(salt, pin)).apply()
    }

    fun remove(c: Context) {
        val before = hideAdult(c)
        store(c).edit().remove("pin_salt").remove("pin_hash").remove("pin_locked").commit()
        adultShown = false
        afterChange(c, before)
        Diag.log("pin", "PIN removed")
    }

    /** Runs [onOk] at once when nothing asks for the PIN ([need] false, no PIN, or a right PIN a moment ago). */
    fun guard(a: Activity, why: String, need: Boolean, onOk: () -> Unit) {
        if (!need || !isSet(a) || System.currentTimeMillis() - okAt < GRACE_MS) onOk() else ask(a, why, onOk)
    }

    fun guardSettings(a: Activity, onOk: () -> Unit) = guard(a, "to open Settings", a.pinSettings, onOk)
    fun guardPlaylists(a: Activity, onOk: () -> Unit) = guard(a, "to change playlists", a.pinPlaylists, onOk)
    /**
     * Backup, Restore and Undo restore carry or replace every playlist's login, the locked ones too (review 10 Dec:
     * they were open with a PIN set). Asked like a playlist change, and every time while a playlist is locked.
     */
    fun guardBackup(a: Activity, onOk: () -> Unit) {
        val locked = isSet(a) && store(a).getStringSet("pin_locked", emptySet()).orEmpty().isNotEmpty()
        if (locked) ask(a, "to back up or restore", onOk) else guard(a, "to back up or restore", a.pinPlaylists || a.pinSettings, onOk)
    }
    /** A locked playlist always asks (no grace: someone else may be at the TV). */
    fun guardPlaylist(a: Activity, p: Playlist, onOk: () -> Unit) {
        if (!isLocked(a, p.id)) onOk() else ask(a, "to open ${p.name}", onOk)
    }

    /** Shows adult categories again until Glint closes; the lists are read again. */
    fun showAdult(a: Activity, onDone: () -> Unit) = guard(a, "to show adult categories", true) {
        val before = hideAdult(a)
        adultShown = true
        afterChange(a, before)
        onDone()
    }

    /** Asks for the PIN; [onOk] after the right one. */
    fun ask(a: Activity, why: String, onOk: () -> Unit) {
        pad(a, "Enter the PIN", why, forgot = true) { pin, pad ->
            val now = System.currentTimeMillis()
            when {
                now < waitUntil -> { pad.wrong("Too many tries. Wait ${((waitUntil - now) / 1000) + 1} s"); false }
                matches(a, pin) -> { wrongCount = 0; okAt = now; Diag.log("pin", "right PIN ($why)"); onOk(); true }
                else -> {
                    wrongCount++
                    if (wrongCount >= 5) { waitUntil = now + 30_000; wrongCount = 0 }
                    Diag.log("pin", "wrong PIN ($why)")
                    pad.wrong(if (waitUntil > now) "Too many tries. Wait 30 s" else "Wrong PIN. Try again"); false
                }
            }
        }
    }

    /** A new PIN, typed twice. [onDone] after it is saved. */
    fun create(a: Activity, onDone: () -> Unit) {
        pad(a, "Choose a PIN", "4 digits you will remember", forgot = false) { first, pad1 ->
            pad1.dismiss()
            pad(a, "Type it again", "To be sure", forgot = false) { second, pad2 ->
                if (second == first) {
                    save(a, first); okAt = System.currentTimeMillis()
                    Diag.log("pin", "PIN set")
                    MessagePill.show(a, "PIN saved", 2500)
                    onDone(); true
                } else { pad2.wrong("Not the same. Try again"); false }
            }
            true
        }
    }

    // ---- The pad (picture 6-3): lock symbol, title, why, four dots, 3 x 4 round keys, a quiet line below ----

    class Pad internal constructor(private val d: Dialog, private val sub: TextView, private val dots: List<View>, private val subText: String) {
        internal val typed = StringBuilder()
        fun dismiss() = d.dismiss()
        fun wrong(text: String) {
            typed.clear(); drawDots()
            sub.text = text; sub.setTextColor(WRONG)
            sub.animate().translationX(18f).setDuration(GlintMotion.PIN_SHAKE_1).withEndAction {
                sub.animate().translationX(-14f).setDuration(GlintMotion.PIN_SHAKE_2).withEndAction { sub.animate().translationX(0f).setDuration(GlintMotion.PIN_SHAKE_3).start() }.start()
            }.start()
        }
        internal fun reset() { sub.text = subText; sub.setTextColor(SUB) }
        internal fun drawDots() = dots.forEachIndexed { i, v -> (v.background as GradientDrawable).setColor(if (i < typed.length) TEXT else 0) }
    }

    private fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    /** [onFour] gets the four digits; true closes the pad. */
    private fun pad(a: Activity, title: String, why: String, forgot: Boolean, onFour: (String, Pad) -> Boolean) {
        val d = Dialog(a)
        val box = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(a.dp(34), a.dp(20), a.dp(34), a.dp(18))
            background = GradientDrawable().apply { cornerRadius = a.dp(24).toFloat(); setColor(GlintInk.CARD); setStroke(1, 0x1FFFFFFF) }
        }
        box.addView(android.widget.ImageView(a).apply {
            setImageDrawable(ContextCompat.getDrawable(a, R.drawable.ic_g_lock)?.mutate()?.apply { setTint(TEXT) })
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(a.dp(28), a.dp(28)).apply { bottomMargin = a.dp(8) })
        box.addView(TextView(a).apply {
            text = title; setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f); setTextColor(TEXT); gravity = Gravity.CENTER_HORIZONTAL
            typeface = ResourcesCompat.getFont(a, R.font.glint_sans_light)
        })
        val sub = TextView(a).apply {
            text = why; setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); setTextColor(SUB); gravity = Gravity.CENTER_HORIZONTAL
            typeface = ResourcesCompat.getFont(a, R.font.glint_sans_regular); setPadding(0, a.dp(4), 0, 0)
        }
        box.addView(sub)
        val dotRow = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        val dots = (0 until 4).map {
            View(a).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setStroke(a.dp(2), 0xCCF2F4F8.toInt()); setColor(0) } }
                .also { v -> dotRow.addView(v, LinearLayout.LayoutParams(a.dp(16), a.dp(16)).apply { leftMargin = a.dp(8); rightMargin = a.dp(8) }) }
        }
        box.addView(dotRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = a.dp(12); bottomMargin = a.dp(12) })
        val pad = Pad(d, sub, dots, why)

        fun press(digit: Char) {
            if (pad.typed.length >= 4) return
            if (pad.typed.isEmpty()) pad.reset()
            pad.typed.append(digit); pad.drawDots()
            if (pad.typed.length == 4) {
                val pin = pad.typed.toString()
                box.postDelayed({ if (d.isShowing && onFour(pin, pad)) d.dismiss() }, 120)
            }
        }
        fun back() { if (pad.typed.isNotEmpty()) { pad.typed.setLength(pad.typed.length - 1); pad.drawDots() } }

        fun key(label: String, small: Boolean = false, onClick: () -> Unit) = TextView(a).apply {
            text = label; gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (small) 14f else 22f)
            typeface = ResourcesCompat.getFont(a, R.font.glint_sans_regular)
            setTextColor(android.content.res.ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()), intArrayOf(0xFF0B0D12.toInt(), TEXT)))
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFFFFFFFF.toInt()) })
                addState(intArrayOf(), GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x1FFFFFFF); setStroke(1, 0x1AFFFFFF) })
            }
            isFocusable = true
            setOnClickListener { onClick() }
        }
        var first: View? = null
        val rows = listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"), listOf("Delete", "0", "Cancel"))
        for (r in rows) {
            val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
            for (l in r) {
                val k = when (l) {
                    "Delete" -> key(l, small = true) { back() }
                    "Cancel" -> key(l, small = true) { d.dismiss() }
                    else -> key(l) { press(l[0]) }
                }
                if (l == "5") first = k
                row.addView(k, LinearLayout.LayoutParams(a.dp(58), a.dp(58)).apply { setMargins(a.dp(6), a.dp(3), a.dp(6), a.dp(3)) })
            }
            box.addView(row)
        }
        box.addView(TextView(a).apply {
            text = "Number keys on the remote work too"; gravity = Gravity.CENTER_HORIZONTAL
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); setTextColor(SUB)
            typeface = ResourcesCompat.getFont(a, R.font.glint_sans_regular); setPadding(0, a.dp(10), 0, 0)
        })
        if (forgot) box.addView(Glint.pill(a, "Forgot the PIN?").apply {
            setOnClickListener { d.dismiss(); forgotPin(a) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = a.dp(10) })

        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        d.setContentView(box, ViewGroup.LayoutParams(a.dp(420), ViewGroup.LayoutParams.WRAP_CONTENT))
        d.window?.setBackgroundDrawable(ColorDrawable(0))
        d.window?.setDimAmount(0.7f)
        d.setOnKeyListener { _, code, ev ->
            if (ev.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            when (code) {
                in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> { press('0' + (code - KeyEvent.KEYCODE_0)); true }
                in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> { press('0' + (code - KeyEvent.KEYCODE_NUMPAD_0)); true }
                KeyEvent.KEYCODE_DEL -> { back(); true }
                else -> false
            }
        }
        d.show()
        first?.post { first?.requestFocus() }
    }

    /** Forgot the PIN: the password of any playlist saved on this TV removes it (the family set those up). */
    private fun forgotPin(a: Activity) {
        val d = Dialog(a)
        val box = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(a.dp(30), a.dp(26), a.dp(30), a.dp(24))
            background = GradientDrawable().apply { cornerRadius = a.dp(24).toFloat(); setColor(GlintInk.CARD); setStroke(1, 0x1FFFFFFF) }
        }
        box.addView(TextView(a).apply {
            text = "Forgot the PIN?"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f); setTextColor(TEXT); gravity = Gravity.CENTER_HORIZONTAL
            typeface = ResourcesCompat.getFont(a, R.font.glint_sans_light)
        })
        val msg = TextView(a).apply {
            text = "Type the password of one of your playlists. The PIN is removed and you can choose a new one."
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); setTextColor(SUB); gravity = Gravity.CENTER_HORIZONTAL
            typeface = ResourcesCompat.getFont(a, R.font.glint_sans_regular); setPadding(0, a.dp(8), 0, a.dp(14)); setLineSpacing(0f, 1.3f)
        }
        box.addView(msg)
        val field = EditText(a).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            hint = "Playlist password"; setTextColor(TEXT); setHintTextColor(SUB); isSingleLine = true
        }
        box.addView(field, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val row = FlowRow(a)
        val cancel = Glint.pill(a, "Cancel").apply { setOnClickListener { d.dismiss() } }
        val ok = Glint.pill(a, "Remove the PIN").apply {
            setOnClickListener {
                val typed = field.text.toString()
                if (typed.isNotEmpty() && Prefs(a).playlists().any { it.password == typed }) {
                    remove(a); d.dismiss(); MessagePill.show(a, "PIN removed", 2500)
                } else { msg.text = "That is not the password of a playlist on this TV."; msg.setTextColor(WRONG) }
            }
        }
        listOf(cancel, ok).forEach { row.addView(it, ViewGroup.MarginLayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = a.dp(6); rightMargin = a.dp(6) }) }
        box.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = a.dp(18) })
        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        d.setContentView(box, ViewGroup.LayoutParams(a.dp(480), ViewGroup.LayoutParams.WRAP_CONTENT))
        d.window?.setBackgroundDrawable(ColorDrawable(0))
        d.window?.setDimAmount(0.7f)
        d.show()
        field.post { field.requestFocus() }
    }
}
