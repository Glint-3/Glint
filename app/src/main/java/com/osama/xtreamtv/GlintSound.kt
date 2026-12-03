package com.osama.xtreamtv

import android.app.Activity
import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.Window
import android.widget.EditText
import android.widget.SeekBar
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sin

/**
 * Glint's own sounds for the remote ("Glass": tiny bright taps), instead of the TV's clicks.
 * Four sounds: Move, OK, Back and End of row. They are made here from plain tones (nothing is
 * copied from anywhere), written once to the app's cache and played with a SoundPool.
 *
 * Rules (owner, 2026-11-13): soft by default; quieter and fewer while a key is held; silent in
 * the player and whenever [muted] is set (trailers, ambient mode, the sleep fade).
 */
object GlintSound {

    private const val RATE = 44_100
    private const val VERSION = 2 // Change when the tones change, so the cached files are remade.

    private enum class Fx { MOVE, OK, BACK, END }

    private var pool: SoundPool? = null
    private val ids = HashMap<String, Int>()
    private var lastKeyAt = 0L
    private var lastKey = 0
    private var held = 0
    private var lastPlayedAt = 0L

    /** Settings: let the person hear a choice at once. */
    fun previewOk(context: Context) = play(context, Fx.OK)

    /** Set while something else owns the sound: a trailer preview, ambient mode, the sleep fade. */
    @Volatile var muted = false

    /** One partial of a sound: a tone that starts at [start] seconds, fades in 5 ms and dies away. */
    private class Tone(val hz: Double, val seconds: Double, val volume: Double, val start: Double = 0.0, val slideTo: Double = hz, val triangle: Boolean = false, val square: Boolean = false)

    /**
     * The approved samples (2026-11-13), note for note: the same pitches, lengths and loudness
     * balance as the page the owner listened to, all made [LEVEL] times louder together.
     */
    private const val LEVEL = 2.5
    private val GLASS = mapOf(
        Fx.MOVE to listOf(Tone(2600.0, 0.05, 0.08 * LEVEL), Tone(5200.0, 0.03, 0.03 * LEVEL)),
        Fx.OK to listOf(Tone(1800.0, 0.09, 0.10 * LEVEL), Tone(2700.0, 0.12, 0.07 * LEVEL, start = 0.05)),
        Fx.BACK to listOf(Tone(2400.0, 0.08, 0.08 * LEVEL, slideTo = 1500.0)),
        Fx.END to listOf(Tone(900.0, 0.08, 0.06 * LEVEL, triangle = true)),
    )
    private val SOFT = mapOf(
        Fx.MOVE to listOf(Tone(700.0, 0.06, 0.09 * LEVEL)),
        Fx.OK to listOf(Tone(520.0, 0.12, 0.11 * LEVEL), Tone(780.0, 0.14, 0.07 * LEVEL, start = 0.06)),
        Fx.BACK to listOf(Tone(650.0, 0.10, 0.09 * LEVEL, slideTo = 420.0)),
        Fx.END to listOf(Tone(300.0, 0.10, 0.08 * LEVEL)),
    )
    private val CRISP = mapOf(
        Fx.MOVE to listOf(Tone(3200.0, 0.018, 0.035 * LEVEL, square = true)),
        Fx.OK to listOf(Tone(2000.0, 0.03, 0.05 * LEVEL, square = true), Tone(3000.0, 0.03, 0.04 * LEVEL, start = 0.04, square = true)),
        Fx.BACK to listOf(Tone(2600.0, 0.03, 0.045 * LEVEL, slideTo = 1800.0, square = true)),
        Fx.END to listOf(Tone(500.0, 0.04, 0.04 * LEVEL, square = true)),
    )
    /** Settings > Look > Remote sounds: 0 Glass, 1 Soft, 2 Crisp. */
    private val STYLES = listOf("glass" to GLASS, "soft" to SOFT, "crisp" to CRISP)
    val STYLE_NAMES = listOf("Glass", "Soft", "Crisp")

    private fun render(tones: List<Tone>): ShortArray {
        val length = tones.maxOf { it.start + it.seconds } + 0.03
        val out = DoubleArray((length * RATE).toInt())
        for (t in tones) {
            val first = (t.start * RATE).toInt()
            val n = (t.seconds * RATE).toInt()
            var phase = 0.0
            for (i in 0 until n) {
                val x = i.toDouble() / n
                // The pitch may glide (Back falls); the loudness rises in 5 ms, then dies away.
                val hz = t.hz * exp(ln(t.slideTo / t.hz) * x)
                phase += 2 * PI * hz / RATE
                val wave = when {
                    t.triangle -> 2 / PI * asin(sin(phase))
                    t.square -> if (sin(phase) >= 0) 1.0 else -1.0
                    else -> sin(phase)
                }
                // The samples' shape: up from almost nothing to full in 5 ms, then down to almost
                // nothing by the end, both along an exponential curve (soft, no click at either end).
                val sec = i.toDouble() / RATE
                val floor = 0.0001
                val gain = if (sec < 0.005) floor * exp(ln(t.volume / floor) * sec / 0.005)
                else t.volume * exp(ln(floor / t.volume) * (sec - 0.005) / (t.seconds - 0.005))
                out[first + i] += wave * gain
            }
        }
        return ShortArray(out.size) { (out[it].coerceIn(-1.0, 1.0) * Short.MAX_VALUE).toInt().toShort() }
    }

    private fun wav(samples: ShortArray): ByteArray {
        val data = samples.size * 2
        val b = ByteBuffer.allocate(44 + data).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + data).put("WAVE".toByteArray())
        b.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(RATE).putInt(RATE * 2).putShort(2).putShort(16)
        b.put("data".toByteArray()).putInt(data)
        for (s in samples) b.putShort(s)
        return b.array()
    }

    /** Loads the sounds off the main thread; until they are ready nothing plays. */
    private fun ensure(context: Context) {
        if (pool != null) return
        val app = context.applicationContext
        val p = SoundPool.Builder()
            .setMaxStreams(3)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            )
            .build()
        pool = p
        Thread {
            try {
                val dir = File(app.cacheDir, "glint-sound").apply { mkdirs() }
                for ((style, set) in STYLES) for ((fx, tones) in set) {
                    val file = File(dir, "$style-${fx.name.lowercase()}-v$VERSION.wav")
                    if (!file.exists()) file.writeBytes(wav(render(tones)))
                    val id = p.load(file.path, 1)
                    synchronized(ids) { ids["$style/${fx.name}"] = id }
                }
            } catch (e: Exception) {
                // No sounds is never a reason to trouble the screen.
            }
        }.start()
    }

    private fun play(context: Context, fx: Fx, quiet: Boolean = false) {
        val prefs = Prefs(context)
        if (muted || !prefs.glintSounds) return
        ensure(context)
        val style = STYLES.getOrNull(prefs.glintSoundStyle)?.first ?: "glass"
        val id = synchronized(ids) { ids["$style/${fx.name}"] } ?: return
        val volume = floatArrayOf(0.45f, 0.7f, 1f)[prefs.glintSoundVolume.coerceIn(0, 2)] * if (quiet) 0.5f else 1f
        pool?.play(id, volume, volume, 1, 0, 1f)
        lastPlayedAt = SystemClock.uptimeMillis()
    }

    private fun isArrow(code: Int) = code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT ||
        code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN

    private fun isOk(code: Int) = code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER

    /**
     * Set up one screen: listens to its keys and to where the highlight goes. The player stays
     * silent (its keys seek and zap; the film has the sound).
     */
    fun install(activity: Activity) {
        if (activity is PlayerActivity) return
        ensure(activity)
        val window = activity.window
        val original = window.callback ?: return
        window.callback = object : Window.Callback by original {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                // The key that wakes the screen from the sleep fade does nothing else.
                if (GlintIdle.asleep) {
                    if (event.action == KeyEvent.ACTION_DOWN) GlintIdle.onKey(activity)
                    return true
                }
                if (event.action == KeyEvent.ACTION_DOWN) GlintIdle.onKey(activity)
                if (MessagePill.key(activity, event)) return true
                val before = activity.currentFocus
                if (event.action == KeyEvent.ACTION_DOWN) {
                    lastKeyAt = SystemClock.uptimeMillis()
                    lastKey = event.keyCode
                    held = event.repeatCount
                }
                // INFO opens the quick menu on every page (owner, 2026-11-15); open, it takes its keys.
                val menu = (activity as? androidx.appcompat.app.AppCompatActivity)?.let { QuickMenu.handleKey(it, event) } ?: false
                var handled = menu || original.dispatchKeyEvent(event)
                // Only while Glint's own sounds are on: otherwise the TV's normal click stays.
                if (!handled && event.action == KeyEvent.ACTION_DOWN && isArrow(event.keyCode) && Prefs(activity).glintSounds) handled = moveQuietly(activity, event.keyCode)
                if (event.action == KeyEvent.ACTION_DOWN) afterKey(activity, event, before)
                return handled
            }
        }
        // Where the highlight went: a Move when a remote arrow took it there. Also keeps the
        // TV's own click quiet for the view that receives the highlight.
        window.decorView.viewTreeObserver.addOnGlobalFocusChangeListener { _, new ->
            new ?: return@addOnGlobalFocusChangeListener
            // Glint's sound replaces the TV's click; with Glint's sounds off the TV's click stays.
            new.isSoundEffectsEnabled = !Prefs(activity).glintSounds
            val fresh = SystemClock.uptimeMillis() - lastKeyAt < 250
            if (!fresh || !isArrow(lastKey) || !activity.hasWindowFocus()) return@addOnGlobalFocusChangeListener
            // Held key: every third step, and softer, so a long scroll is a quiet patter.
            if (held > 0 && held % 3 != 0) return@addOnGlobalFocusChangeListener
            play(activity, Fx.MOVE, quiet = held > 0)
        }
    }

    /**
     * What Android does for an arrow nobody else used (find the next view that way and give it the
     * highlight), done here so the TV doesn't add its own click. True when the highlight moved.
     */
    private fun moveQuietly(activity: Activity, code: Int): Boolean {
        val dir = when (code) {
            KeyEvent.KEYCODE_DPAD_LEFT -> View.FOCUS_LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> View.FOCUS_RIGHT
            KeyEvent.KEYCODE_DPAD_UP -> View.FOCUS_UP
            else -> View.FOCUS_DOWN
        }
        val root = activity.window.decorView as? android.view.ViewGroup ?: return false
        val focused = root.findFocus() ?: return false
        val next = focused.focusSearch(dir)
        if (next != null && next !== focused) {
            // Line the next view up with the one the highlight leaves, as Android does.
            val rect = android.graphics.Rect()
            focused.getFocusedRect(rect)
            root.offsetDescendantRectToMyCoords(focused, rect)
            root.offsetRectIntoDescendantCoords(next, rect)
            if (next.requestFocus(dir, rect)) return true
        }
        // Nothing that way: a list may still scroll to bring the next item in.
        return root.dispatchUnhandledMove(focused, dir)
    }

    private fun afterKey(activity: Activity, event: KeyEvent, before: View?) {
        val code = event.keyCode
        when {
            event.repeatCount > 0 -> Unit
            isOk(code) -> if (before != null && before !is EditText) play(activity, Fx.OK)
            code == KeyEvent.KEYCODE_BACK -> play(activity, Fx.BACK)
            isArrow(code) -> {
                // Nothing moved and the view under the remote doesn't use arrows itself: the end of the row.
                val now = activity.currentFocus
                val ownArrows = before is SeekBar || before is EditText
                if (before != null && now === before && !ownArrows && abs(SystemClock.uptimeMillis() - lastPlayedAt) > 120) {
                    // A list may still be scrolling to bring the next item in: give it a moment.
                    before.postDelayed({ if (activity.currentFocus === before && !before.isInLayout && lastKeyAt + 140 <= SystemClock.uptimeMillis() + 5) play(activity, Fx.END) }, 140)
                }
            }
        }
    }
}
