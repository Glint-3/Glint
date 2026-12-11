package com.osama.xtreamtv

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.res.ResourcesCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * The note beside the clock (approved 3 Dec, pictures 13a-13e): the provider isn't answering, or no internet, and
 * what is shown meanwhile; "Connected again" for a moment when it is back. One piece for every page with the top bar
 * or the page bar's guide; it never takes the highlight and never moves the tabs. It listens to the requests the app
 * makes anyway ([XtreamApi]); while the provider is silent, one light question a minute.
 */
object ProviderNote {
    private const val RETRY_MS = 60_000L
    private const val ALONE_MS = 60_000L

    private lateinit var app: Context
    private val main = Handler(Looper.getMainLooper())
    private val state = ProviderState()
    private val views = ArrayList<NoteView>()
    private var front = 0
    private var started = 0
    private var stopWatch: (() -> Unit)? = null
    private var back: ProviderState.Back? = null
    private var backUntil = 0L
    private var said = ProviderState.Says.NOTHING
    @Volatile private var asking = false

    /** How many times the provider or the internet came back: a page that was away compares it. */
    var backCount = 0
        private set
    /** Called on the screen's thread when it comes back. */
    val onBack = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()

    fun init(context: Context) { app = context.applicationContext }

    // ---- From XtreamApi, any thread; only the open playlist's server counts ----

    fun answered(account: Account, code: Int) = main.post { if (Session.isOpen(account)) { apply(state.answered(code)) } }

    fun failed(account: Account) {
        if (!::app.isInitialized) return
        val online = Net.online(app)
        main.post { if (online && Session.isOpen(account)) { state.failed(); apply(null) } }
    }

    /** Another playlist (any thread). */
    fun switched() = main.post { state.switched(); back = null; apply(null) }

    private fun apply(b: ProviderState.Back?) {
        if (b != null) {
            back = b
            backUntil = SystemClock.uptimeMillis() + GlintMotion.PROVIDER_NOTE_BACK
            main.postDelayed({ show() }, GlintMotion.PROVIDER_NOTE_BACK + 1)
        }
        val now = state.says
        if (now != ProviderState.Says.NOTHING) back = null
        if (now != said || b != null) {
            if (now != said) Diag.log("net", when (now) { ProviderState.Says.PROVIDER -> "the provider isn't answering"; ProviderState.Says.INTERNET -> "no internet"; else -> "answering again" })
            said = now
            show()
            // Read once, by the page in front only.
            views.firstOrNull { it.isShown }?.let { v -> words()?.let { v.announceForAccessibility("${it.first}. ${it.second}") } }
        }
        main.removeCallbacks(retry)
        if (now == ProviderState.Says.PROVIDER) main.postDelayed(retry, RETRY_MS)
        if (b != null) {
            backCount++
            for (r in onBack) r()
        }
    }

    /** The two lines and whether they are good news; null: nothing to say. */
    private fun words(): Triple<String, String, Boolean>? = when (state.says) {
        ProviderState.Says.PROVIDER -> Triple("Provider isn't answering", "Showing what's saved", false)
        ProviderState.Says.INTERNET -> Triple("No internet", "Showing what's saved", false)
        ProviderState.Says.NOTHING -> back?.takeIf { SystemClock.uptimeMillis() < backUntil }?.let {
            Triple(if (it == ProviderState.Back.INTERNET) "Internet" else "Your provider", "Connected again", true)
        }
    }

    private fun show() { val w = words(); for (v in views) v.set(w) }

    /** One light question, only with a Glint page in front and nothing playing. */
    private val retry = object : Runnable {
        override fun run() {
            if (state.says != ProviderState.Says.PROVIDER) return
            main.postDelayed(this, RETRY_MS)
            if (front == 0 || asking || Streams.playing()) return
            val api = Session.api(app) ?: return
            asking = true
            CoroutineScope(Dispatchers.IO).launch {
                runCatching { api.userInfo() }
                asking = false
            }
        }
    }

    // ---- Pages ----

    /** Puts the note beside [activity]'s clock and follows its life. Call once, after its bar is there. */
    fun follow(activity: AppCompatActivity) {
        val clock = activity.findViewById<View?>(R.id.clock) ?: return
        val line = clock.parent as? LinearLayout ?: return
        if (line.findViewById<View?>(R.id.provider_note) != null) return
        val note = NoteView(activity)
        line.addView(note, line.indexOfChild(clock) + 1, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        activity.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                views += note
                if (++started == 1) stopWatch = Net.watch(app) { online -> apply(state.online(online)) }
                note.set(words(), still = true)
            }
            override fun onResume(owner: LifecycleOwner) { front++ }
            override fun onPause(owner: LifecycleOwner) { front-- }
            override fun onStop(owner: LifecycleOwner) {
                views -= note
                // The watch outlives a change of page.
                main.postDelayed({ if (--started == 0) { stopWatch?.invoke(); stopWatch = null } }, ALONE_MS)
            }
        })
    }

    private class NoteView(context: Context) : LinearLayout(context) {
        private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
        private val dot = GradientDrawable().apply { shape = GradientDrawable.OVAL }
        private val dotView = View(context).apply { background = dot }
        private val first = line(13f, GlintInk.SUB)
        private val second = line(15f, GlintInk.TEXT)
        private var on = false

        init {
            id = R.id.provider_note
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isFocusable = false
            descendantFocusability = FOCUS_BLOCK_DESCENDANTS
            visibility = GONE
            addView(View(context).apply { setBackgroundColor(GlintInk.DIVIDER) }, LayoutParams(dp(1).coerceAtLeast(1), dp(37)).apply { leftMargin = dp(17); rightMargin = dp(14) })
            addView(LinearLayout(context).apply {
                orientation = VERTICAL
                addView(first)
                addView(LinearLayout(context).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    addView(dotView, LayoutParams(dp(6), dp(6)).apply { rightMargin = dp(6) })
                    addView(second)
                }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(2) })
            })
            // Hidden when it would come under the tabs (a long clock, the sleep timer's minutes).
            addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> room() }
        }

        private fun line(sp: Float, color: Int) = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
            typeface = ResourcesCompat.getFont(context, R.font.glint_sans_regular)
            includeFontPadding = false
            maxLines = 1
            setTextColor(color)
        }

        private fun room() {
            val tabs = rootView.findViewById<View?>(R.id.top_tabs) ?: return
            if (width == 0 || tabs.width == 0) return
            val a = IntArray(2).also { getLocationInWindow(it) }
            val b = IntArray(2).also { tabs.getLocationInWindow(it) }
            // Drawn or not, its place stays: hiding it here never asks for another layout.
            val fits = a[0] + width + dp(8) <= b[0]
            translationY = if (fits) 0f else -10_000f
        }

        fun set(w: Triple<String, String, Boolean>?, still: Boolean = false) {
            animate().cancel()
            if (w == null) {
                if (!on || still) { on = false; alpha = 0f; visibility = GONE; return }
                on = false
                animate().alpha(0f).setDuration(GlintMotion.PROVIDER_NOTE_OUT).withEndAction { visibility = GONE }.start()
                return
            }
            first.text = w.first
            second.text = w.second
            dot.setColor(if (w.third) GlintInk.GOOD else GlintInk.WAIT)
            contentDescription = "${w.first}. ${w.second}"
            visibility = VISIBLE
            if (on || still) { on = true; alpha = 1f; return }
            on = true
            alpha = 0f
            animate().alpha(1f).setDuration(GlintMotion.PROVIDER_NOTE_IN).start()
        }
    }
}
