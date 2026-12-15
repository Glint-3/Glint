package com.osama.xtreamtv

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import org.json.JSONArray
import org.json.JSONObject
import java.lang.ref.WeakReference

/**
 * Package 5, item 2 (approved 2026-11-13): the phone as a small control panel for the TV, on the home
 * Wi-Fi only, while the app runs. A phone joins by scanning the TV's code once (Settings → Use my
 * phone) and is remembered for 30 days; only phones that joined get anything. It searches the
 * playlist, plays or opens titles on the TV, and works as a remote. The phone never sees logins,
 * addresses or keys: titles and controls only.
 */
object PhonePanel {

    /** "Glint test" sits beside the normal app on one TV, so it listens one door further. */
    private val PORT = if (BuildConfig.GLINT_TEST) 8198 else 8098
    private const val REMEMBER_MS = 30L * 24 * 3600 * 1000
    private const val JOIN_MS = 5L * 60 * 1000

    private lateinit var app: Application
    private var page: PhonePage? = null
    private var current: WeakReference<Activity>? = null
    private val main = Handler(Looper.getMainLooper())

    /** The join code shown as a QR code, and until when it works. */
    @Volatile private var joinCode: String? = null
    @Volatile private var joinUntil = 0L

    private fun sp() = app.getSharedPreferences("phone_panel", Context.MODE_PRIVATE)

    /** The screen open on the TV now (the phone pages take its theme colours). */
    fun currentActivity(): Activity? = current?.get()

    fun init(application: Application) {
        app = application
        application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(a: Activity) { current = WeakReference(a) }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityStarted(a: Activity) {}
            override fun onActivityPaused(a: Activity) {}
            override fun onActivityStopped(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
        // Phones already joined can connect as long as the app runs.
        // (Read off the screen's thread: StrictMode, 2 Dec.)
        Thread({ if (runCatching { phones().isNotEmpty() }.getOrDefault(false)) main.post { ensureRunning() } }, "phone-init").apply { isDaemon = true }.start()
    }

    /** The panel's fixed address part (so remembered phones keep working). */
    private fun pathToken(): String = sp().getString("path", null) ?: PhonePage.newToken().also { sp().edit().putString("path", it).apply() }

    private fun ensureRunning(): PhonePage? {
        // Only a TV serves the phone pages (owner, 14 Dec).
        if (Device.isTouch(app)) return null
        page?.takeIf { it.running }?.let { return it }
        val p = PhonePage(PORT, Long.MAX_VALUE / 4, ::answer, pathToken())
        if (!p.start()) return null
        page = p
        return p
    }

    /** A new join code for the QR code on the TV: the address to scan, or null off the home Wi-Fi. */
    fun joinAddress(): String? {
        val p = ensureRunning() ?: return null
        joinCode = PhonePage.newToken().take(8)
        joinUntil = SystemClock.elapsedRealtime() + JOIN_MS
        // Test builds: the join path for the test tools (works 5 minutes, once).
        if (BuildConfig.DEBUG) android.util.Log.d("PhonePanel", "join /p/${p.token}/?join=$joinCode")
        return p.address()?.let { "$it/?join=$joinCode" }
    }

    // ---- Remembered phones ----

    /**
     * A phone that joined: its name (from the phone's browser), when it joined, when it was last used,
     * and the last thing it did. [connected] while its page is open (it checks in every 30 s).
     */
    class Phone(val id: String, val name: String, val lastSeen: Long, val joined: Long, val lastAction: String?) {
        val connected get() = System.currentTimeMillis() - lastSeen < CONNECTED_MS
    }

    private const val CONNECTED_MS = 75_000L

    /** Settings → Use Phone shows the phones again when one joins, leaves or does something. */
    @Volatile var onChange: (() -> Unit)? = null
    private fun changed() { main.post { onChange?.invoke() } }

    private fun stored(): JSONObject = runCatching { JSONObject(sp().getString("phones", "{}") ?: "{}") }.getOrDefault(JSONObject())

    fun phones(): List<Phone> {
        val o = stored()
        val now = System.currentTimeMillis()
        return o.keys().asSequence().mapNotNull { id ->
            val p = o.optJSONObject(id) ?: return@mapNotNull null
            val seen = p.optLong("seen")
            Phone(id, p.optString("name", "Phone"), seen, p.optLong("joined", seen), p.optString("did").ifEmpty { null })
                .takeIf { now - it.lastSeen < REMEMBER_MS }
        }.sortedByDescending { it.lastSeen }.toList()
    }

    @Synchronized
    private fun savePhone(id: String, name: String? = null, did: String? = null) {
        val o = stored()
        val now = System.currentTimeMillis()
        val p = o.optJSONObject(id) ?: JSONObject().put("joined", now)
        val wasConnected = now - p.optLong("seen") < CONNECTED_MS
        if (name != null) p.put("name", name)
        if (did != null) p.put("did", did)
        p.put("seen", now)
        o.put(id, p)
        sp().edit().putString("phones", o.toString()).apply()
        if (!wasConnected || name != null || did != null) changed()
    }

    /** "iPhone", "Samsung phone"… from the phone's browser; "Phone" when it doesn't say. */
    private fun nameFrom(agent: String?): String {
        val ua = agent.orEmpty()
        return when {
            "iPhone" in ua -> "iPhone"
            "iPad" in ua -> "iPad"
            "Android" in ua -> {
                val model = Regex("Android [0-9.]+; ([^;)]+?)(?: Build|[;)])").find(ua)?.groupValues?.get(1)?.trim().orEmpty()
                when {
                    model.startsWith("SM-") -> "Samsung phone"
                    model.startsWith("Pixel") -> model.take(30)
                    model.isEmpty() || model == "K" -> "Android phone"
                    else -> "Android phone ($model)".take(30)
                }
            }
            "Macintosh" in ua || "Windows" in ua -> "Computer"
            else -> "Phone"
        }
    }

    @Synchronized
    fun remove(id: String) {
        val o = stored()
        o.remove(id)
        sp().edit().putString("phones", o.toString()).apply()
        Diag.log("phone", "a phone was removed")
        changed()
    }

    private fun known(cookie: String?): Boolean = cookie != null && phones().any { it.id == cookie }

    // ---- The page ----

    private fun answer(path: String, method: String, fields: Map<String, String>, cookie: String?): PhonePage.Response {
        var phoneId = cookie?.takeIf { known(it) }
        var setCookie: String? = null
        // Joining with the code from the TV's QR code (5 minutes).
        val join = fields["join"]
        if (phoneId == null && join != null && join == joinCode && SystemClock.elapsedRealtime() < joinUntil) {
            phoneId = PhonePage.newToken()
            setCookie = phoneId
            joinCode = null
            savePhone(phoneId, name = nameFrom(fields["_ua"]), did = "joined")
            Diag.log("phone", "a phone joined")
        }
        if (phoneId == null) {
            return PhonePage.Response(PhonePage.page("Join", "<p>On the TV, open <b>Settings &rarr; Use Phone</b> and scan the code with this phone.</p>",
                symbol = "phone", heading = "Not connected"))
        }
        if (setCookie == null) savePhone(phoneId)
        return when (path) {
            "/search" -> PhonePage.Response(search(fields["q"].orEmpty()), "application/json; charset=utf-8")
            "/play" -> PhonePage.Response(if (play(phoneId, fields["type"].orEmpty(), fields["id"].orEmpty(), fields["mode"] == "play")) "ok" else "gone", "text/plain")
            "/key" -> { key(fields["k"].orEmpty()); PhonePage.Response("ok", "text/plain") }
            "/type" -> PhonePage.Response(type(fields["t"].orEmpty()), "text/plain; charset=utf-8")
            "/action" -> PhonePage.Response(action(fields["a"].orEmpty()), "text/plain; charset=utf-8")
            "/ping" -> PhonePage.Response("ok", "text/plain")
            else -> { warmIndex(); PhonePage.Response(panelHtml(), setCookie = setCookie) }
        }
    }

    /**
     * The remote's screen buttons (owner, 2026-11-13): Mark a problem and Menu (the quick drawer). Answers what happened, for the line under the buttons on the phone.
     */
    private fun action(a: String): String {
        val answer = java.util.concurrent.atomic.AtomicReference("The TV app isn't open.")
        val done = java.util.concurrent.CountDownLatch(1)
        main.post {
            try {
                val act = current?.get() ?: return@post
                when (a) {
                    "problem" -> if (Diag.enabled) {
                        DiagUi.mark("the phone remote", act)
                        answer.set("Problem marked on the TV. Choose its type there.")
                    } else answer.set("Problem reports are off on the TV.")
                    "menu" -> if (act is HomeActivity) { act.toggleDrawer(); answer.set("Menu on the TV") } else {
                        val t = SystemClock.uptimeMillis()
                        act.dispatchKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MENU, 0))
                        act.dispatchKeyEvent(KeyEvent(t, t + 50, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MENU, 0))
                        answer.set("Menu on the TV")
                    }
                    else -> answer.set("")
                }
            } finally { done.countDown() }
        }
        done.await(2, java.util.concurrent.TimeUnit.SECONDS)
        return answer.get()
    }

    // ---- Search: every title's shown name worked out once, then each letter is a quick look-up ----

    private class Entry(val item: StreamItem, val name: String, val key: String)
    private val searchTypes = listOf(ContentType.MOVIE, ContentType.SERIES, ContentType.LIVE)
    @Volatile private var index: List<Entry> = emptyList()
    @Volatile private var indexOf: List<List<StreamItem>?> = emptyList()

    /** Made again only when the playlist's lists change (2026-11-13: each letter used to work out 40,000 names again). */
    @Synchronized
    private fun index(): List<Entry> {
        val lists = searchTypes.map { Session.streamCache["${it.name}:__all__"] }
        if (lists.size == indexOf.size && lists.indices.all { lists[it] === indexOf[it] }) return index
        val built = ArrayList<Entry>(lists.sumOf { it?.size ?: 0 })
        for (list in lists) for (s in list.orEmpty()) {
            val shown = runCatching { Versions.shownName(s) }.getOrDefault(s.name)
            built.add(Entry(s, shown, if (shown == s.name) shown.lowercase() else shown.lowercase() + "|" + s.name.lowercase()))
        }
        index = built
        indexOf = lists
        return built
    }

    /** Ready before the first letter: made while the phone page opens. */
    private fun warmIndex() { Thread({ runCatching { index() } }, "phone-index").apply { isDaemon = true }.start() }

    private fun search(q: String): String {
        val text = q.trim()
        val out = JSONArray()
        if (text.length < 2) return out.toString()
        val q = TextRules.query(text)
        // Only the matches (600 at most) get their scores; the best match first (text rules, fd12), then the rating.
        index().asSequence()
            .map { e -> e to TextRules.score(q, e.name, e.item.name.takeIf { it != e.name }) }
            .filter { it.second > TextRules.NONE }
            .take(600)
            .map { (e, s) -> Triple(e, s, Ratings.scoreOf(e.item)) }
            .sortedWith(compareByDescending<Triple<Entry, Int, Double>> { it.second }.thenByDescending { it.third })
            .distinctBy { "${it.first.item.type}:${TextRules.fold(it.first.name)}" }
            .take(30)
            .forEach { (e, _, _) ->
                val s = e.item
                val kind = when (s.type) { ContentType.MOVIE -> "Movie"; ContentType.SERIES -> "Series"; ContentType.LIVE -> "Channel" }
                val imdb = Ratings.known(s.type, s.ratingId ?: s.id)?.imdb
                out.put(JSONObject().put("type", s.type.name).put("id", s.id).put("name", e.name)
                    .put("kind", listOfNotNull(kind, s.year, imdb?.let { "IMDb $it" }).joinToString(" · ")).put("poster", s.image ?: ""))
            }
        return out.toString()
    }

    private fun play(phoneId: String, typeName: String, id: String, now: Boolean): Boolean {
        val type = runCatching { ContentType.valueOf(typeName) }.getOrNull() ?: return false
        val item = Session.streamCache["${type.name}:__all__"]?.firstOrNull { it.id == id } ?: return false
        if (current?.get() == null) return false
        savePhone(phoneId, did = "${if (now) "played" else "opened"} \"${Versions.shownName(item).take(40)}\"")
        main.post {
            val ctx = current?.get() ?: return@post
            val api = Session.api(ctx) ?: return@post
            val prefs = Prefs(ctx)
            val intent = when {
                type == ContentType.LIVE -> { Session.zapList = listOf(item); Session.zapTitle = "From your phone"; PlayerActivity.liveIntent(ctx, 0) }
                type == ContentType.MOVIE && now -> {
                    val key = "movie_${item.id}"
                    val entry = WatchEntry(key, ContentType.MOVIE, item.id, item.ext, Versions.shownName(item), null, item.image)
                    PlayerActivity.vodIntent(ctx, api.movieUrl(item.id, item.ext), Versions.shownName(item), key, prefs.position(key), entry)
                }
                else -> TitlePages.intent(ctx, item)
            }
            // A movie played from the phone opens its page underneath, so Back from the player lands on the
            // movie's page, the same way as choosing it with the remote (owner, 2026-11-13: Back jumped to Home).
            if (type == ContentType.MOVIE && now) ctx.startActivities(arrayOf(TitlePages.intent(ctx, item), intent))
            else ctx.startActivity(intent)
            Diag.log("phone", "${if (now) "played" else "opened"} from the phone${Diag.title(item.name)}")
        }
        return true
    }

    private fun key(k: String) {
        main.post {
            val a = current?.get() ?: return@post
            if (k == "home") {
                a.startActivity(Intent(a, HomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                return@post
            }
            // Volume is the TV's own, with its own bar on screen.
            if (k == "volup" || k == "voldown") {
                (a.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager)?.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC,
                    if (k == "volup") android.media.AudioManager.ADJUST_RAISE else android.media.AudioManager.ADJUST_LOWER, android.media.AudioManager.FLAG_SHOW_UI)
                return@post
            }
            // The touch pad's press and hold: OK held down as long as the remote's Hold OK.
            if (k == "hold") {
                val t = SystemClock.uptimeMillis()
                a.dispatchKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER, 0))
                main.postDelayed({
                    val now = SystemClock.uptimeMillis()
                    val act = current?.get() ?: return@postDelayed
                    act.dispatchKeyEvent(KeyEvent(t, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER, 1, 0, android.view.KeyCharacterMap.VIRTUAL_KEYBOARD, 0, KeyEvent.FLAG_LONG_PRESS))
                    act.dispatchKeyEvent(KeyEvent(t, now + 20, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER, 0))
                }, android.view.ViewConfiguration.getLongPressTimeout() + 150L)
                return@post
            }
            val code = when (k) {
                "up" -> KeyEvent.KEYCODE_DPAD_UP; "down" -> KeyEvent.KEYCODE_DPAD_DOWN
                "left" -> KeyEvent.KEYCODE_DPAD_LEFT; "right" -> KeyEvent.KEYCODE_DPAD_RIGHT
                "ok" -> KeyEvent.KEYCODE_DPAD_CENTER; "back" -> KeyEvent.KEYCODE_BACK
                "playpause" -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                "rew" -> KeyEvent.KEYCODE_MEDIA_REWIND; "ff" -> KeyEvent.KEYCODE_MEDIA_FAST_FORWARD
                else -> return@post
            }
            // Nothing highlighted (touch mode): the first press brings the highlight back, like the remote does.
            if (a.currentFocus == null && code != KeyEvent.KEYCODE_BACK) {
                val all = ArrayList<android.view.View>()
                a.window.decorView.addFocusables(all, android.view.View.FOCUS_DOWN, android.view.View.FOCUSABLES_ALL)
                all.firstOrNull { it.isShown }?.requestFocusFromTouch()
                if (code != KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) return@post
            }
            val t = SystemClock.uptimeMillis()
            val handled = a.dispatchKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0))
            // Moving the highlight is Android's own step after the app's key handling: done here for arrows
            // the screen didn't use itself.
            if (!handled) {
                val dir = when (code) {
                    KeyEvent.KEYCODE_DPAD_UP -> android.view.View.FOCUS_UP; KeyEvent.KEYCODE_DPAD_DOWN -> android.view.View.FOCUS_DOWN
                    KeyEvent.KEYCODE_DPAD_LEFT -> android.view.View.FOCUS_LEFT; KeyEvent.KEYCODE_DPAD_RIGHT -> android.view.View.FOCUS_RIGHT
                    else -> 0
                }
                if (dir != 0) a.currentFocus?.focusSearch(dir)?.requestFocus(dir)
            }
            a.dispatchKeyEvent(KeyEvent(t, t + 50, KeyEvent.ACTION_UP, code, 0))
        }
    }

    /** The phone's keyboard writes into the text box that is open on the TV (Search, a login field). Says in words when none is. */
    private fun type(text: String): String {
        val answer = java.util.concurrent.atomic.AtomicReference("")
        val done = java.util.concurrent.CountDownLatch(1)
        main.post {
            try {
                // The box with the highlight, else the one on screen (the TV's own keyboard holds the highlight on Search).
                val act = current?.get()
                fun find(v: android.view.View?): android.widget.EditText? = when {
                    v == null || !v.isShown -> null
                    v is android.widget.EditText -> v
                    v is android.view.ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { find(v.getChildAt(it)) }
                    else -> null
                }
                // Looking for the box is for Search only: elsewhere (Settings has its Find box) only the one with the highlight.
                val field = act?.currentFocus as? android.widget.EditText ?: (act as? SearchActivity)?.let { find(it.window?.decorView) }
                val variation = (field?.inputType ?: 0) and android.text.InputType.TYPE_MASK_VARIATION
                val secret = variation == android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD || variation == android.text.InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD || variation == android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD
                if (secret) answer.set("Passwords are typed on the TV, or sent from its own phone page.")
                else if (field == null) answer.set("No text box is open on the TV. Open Search there first.")
                else { field.setText(text.take(200)); field.setSelection(field.text.length) }
            } finally { done.countDown() }
        }
        done.await(2, java.util.concurrent.TimeUnit.SECONDS)
        return answer.get()
    }

    private fun sv(d: String) = "<svg class=ic viewBox='0 0 24 24' fill=none stroke=currentColor stroke-width=1.8 stroke-linecap=round stroke-linejoin=round>$d</svg>"

    /**
     * The phone panel (owner, 14 Dec: "nothing like the mock-ups ... make it beautiful"): a remote that fills
     * the phone like an app. A large touch pad (swipe moves, tap is OK, press and hold is Hold OK) or round
     * arrow buttons, the keys under the thumb, and a bar at the bottom for Remote, Search and Keyboard.
     * Held sideways, the pad is on the left and the keys on the right. Each search answer carries its number,
     * so a slow answer for "th" never covers the newer one for "the".
     */
    private fun panelHtml(): String = PhonePage.page(
        "Phone panel",
        """<style>
html,body{height:100%}body{padding:0!important;max-width:none!important;overflow:hidden}.top{display:none}
.app{height:100vh;height:100dvh;display:flex;flex-direction:column;max-width:560px;margin:0 auto}
.hd{display:flex;align-items:center;gap:10px;padding:16px 20px 8px}
.hd b{font-size:21px;font-weight:300;letter-spacing:.3px;color:var(--text)}
.live{display:flex;align-items:center;gap:8px;font-size:12.5px;color:var(--sub);margin-left:auto}
.live i{width:8px;height:8px;border-radius:50%;background:var(--good);box-shadow:0 0 0 4px rgba(95,211,141,.16)}
.live.off i{background:var(--bad);box-shadow:none}
.ib{width:38px;height:38px;border-radius:50%;display:flex;align-items:center;justify-content:center;background:var(--fill);border:1px solid var(--stroke);color:var(--sub)}
.ib .ic{width:18px;height:18px}.ib:active{transform:scale(.94)}
.pg{flex:1;min-height:0;display:none;flex-direction:column;padding:8px 18px 12px}.pg.on{display:flex}
#p1{overflow:auto;-webkit-overflow-scrolling:touch}
.tb{display:flex;padding:6px 12px calc(8px + env(safe-area-inset-bottom));border-top:1px solid var(--stroke);background:rgba(10,12,18,.72);-webkit-backdrop-filter:blur(18px);backdrop-filter:blur(18px)}
.tb div{flex:1;display:flex;flex-direction:column;align-items:center;gap:3px;padding:7px 0 4px;font-size:11.5px;color:var(--sub);-webkit-tap-highlight-color:transparent}
.tb .ic{width:23px;height:23px}.tb div.on{color:var(--text)}.tb div.on .ic{color:var(--acc)}
.area{flex:1;min-height:150px;position:relative;display:flex}
.tpad{flex:1;position:relative;border-radius:32px;border:1px solid var(--stroke);background:radial-gradient(130% 95% at 50% 0%,rgba(255,255,255,.11),rgba(255,255,255,.03) 62%);overflow:hidden;touch-action:none;user-select:none;-webkit-user-select:none;-webkit-tap-highlight-color:transparent;transition:border-color .2s}
.tpad.dn{border-color:rgba(255,255,255,.5)}
.hint{position:absolute;inset:0;display:flex;flex-direction:column;align-items:center;justify-content:center;gap:7px;color:var(--sub);font-size:13.5px;transition:opacity .5s;pointer-events:none}
.hint b{font-weight:400;color:var(--text);font-size:15px}.tpad.used .hint{opacity:0}
.ch{position:absolute;color:var(--sub);opacity:.4;pointer-events:none}.ch .ic{width:22px;height:22px}
.ch.cu{top:12px;left:50%;margin-left:-11px}.ch.cd{bottom:12px;left:50%;margin-left:-11px}.ch.cl{left:12px;top:50%;margin-top:-11px}.ch.cr{right:12px;top:50%;margin-top:-11px}
.dot{position:absolute;width:84px;height:84px;margin:-42px 0 0 -42px;border-radius:50%;background:radial-gradient(circle,rgba(255,255,255,.34),rgba(255,255,255,0) 68%);pointer-events:none;opacity:0;transition:opacity .25s}
.tpad.dn .dot{opacity:1}
.swb{position:absolute;right:12px;top:12px;z-index:2}
.dp{flex:1;display:none;align-items:center;justify-content:center;position:relative}
.ring{position:relative;width:248px;height:248px;border-radius:50%;background:radial-gradient(circle at 50% 30%,rgba(255,255,255,.11),rgba(255,255,255,.03));border:1px solid var(--stroke)}
.ring .a{position:absolute;width:76px;height:76px;display:flex;align-items:center;justify-content:center;color:var(--text);border-radius:50%;-webkit-tap-highlight-color:transparent}
.ring .a .ic{width:28px;height:28px}.ring .a:active{background:var(--fill)}
.ring .cu{top:4px;left:86px}.ring .cd{bottom:4px;left:86px}.ring .cl{left:4px;top:86px}.ring .cr{right:4px;top:86px}
.ring .ok{position:absolute;left:76px;top:76px;width:96px;height:96px;border-radius:50%;background:var(--acc);color:var(--on);display:flex;align-items:center;justify-content:center;font-size:19px;font-weight:600;box-shadow:0 6px 22px rgba(0,0,0,.35)}
.ring .ok:active{transform:scale(.95)}
.keys{flex:none}
.rw{display:flex;align-items:center;gap:10px;margin-top:12px}
.cb{flex:1;height:60px;border-radius:20px;background:var(--fill);border:1px solid var(--stroke);display:flex;flex-direction:column;align-items:center;justify-content:center;gap:3px;font-size:11px;color:var(--sub);user-select:none;-webkit-user-select:none;-webkit-tap-highlight-color:transparent}
.cb .ic{width:22px;height:22px;color:var(--text)}.cb:active{transform:scale(.95);border-color:var(--acc)}
.pp{flex:none;width:74px;height:74px;border-radius:50%;background:var(--acc);border:0;box-shadow:0 6px 22px rgba(0,0,0,.35)}.pp .ic{width:30px;height:30px;color:var(--on)}
.vol{flex:1;height:54px;border-radius:999px;background:var(--fill);border:1px solid var(--stroke);display:flex;align-items:center;overflow:hidden;color:var(--sub);font-size:12.5px}
.vol div{width:74px;height:100%;display:flex;align-items:center;justify-content:center;color:var(--text);-webkit-tap-highlight-color:transparent}.vol div:active{background:var(--fill)}
.vol span{flex:1;text-align:center}.vol .ic{width:22px;height:22px}
.sb{position:relative}.sb .ic{position:absolute;left:14px;top:50%;transform:translateY(-50%);color:var(--sub)}.sb input{padding-left:44px}
.st{font-size:13px;color:var(--sub);margin:10px 4px 2px;min-height:18px}
.r{display:flex;gap:12px;align-items:center;padding:8px;margin-top:8px;border-radius:16px;background:var(--fill);border:1px solid var(--stroke)}
.r img,.r .ph{width:46px;height:68px;object-fit:cover;border-radius:10px;background:var(--stroke);flex:none}
.r .n{flex:1;min-width:0;font-size:15px;line-height:1.3;overflow-wrap:anywhere}.r .n small{display:block;color:var(--sub);font-size:12.5px;margin-top:3px}
.r button{width:46px;height:46px;padding:0;margin:0;border-radius:50%;flex:none}.r button .ic{width:22px;height:22px}
.r button.sent{background:var(--fill);color:var(--good);border:1px solid var(--stroke)}
.kb h2{font-size:22px;font-weight:300;margin:8px 2px 4px}.kb input{font-size:19px;padding:16px}
/* Glint's glass (owner, 14 Dec): frosted pieces over a soft glow, and a curved bar that floats, as the TV's top bar does. */
.app{position:relative}
.tpad,.ring,.cb,.vol,.ib,.r,.tb,.app input{background:linear-gradient(180deg,rgba(255,255,255,.14),rgba(255,255,255,.05));border:1px solid rgba(255,255,255,.16);box-shadow:inset 0 1px 0 rgba(255,255,255,.2),0 10px 28px rgba(0,0,0,.28);-webkit-backdrop-filter:blur(22px) saturate(140%);backdrop-filter:blur(22px) saturate(140%)}
.tpad{background:radial-gradient(120% 80% at 50% 0%,rgba(255,255,255,.17),rgba(255,255,255,.04) 65%)}
.cb{border-radius:22px}.cb.pp{border-radius:50%}.sb .ic{z-index:1}.pp,.ring .ok{background:var(--acc);border:1px solid rgba(255,255,255,.28);box-shadow:inset 0 1px 0 rgba(255,255,255,.35),0 6px 16px rgba(0,0,0,.3)}
.app input{border-radius:18px}.app input:focus{border-color:rgba(255,255,255,.6);background:linear-gradient(180deg,rgba(255,255,255,.2),rgba(255,255,255,.08))}
.r button{box-shadow:none}
.tb{margin:6px 16px calc(12px + env(safe-area-inset-bottom));padding:5px;border-radius:999px;gap:4px}
.tb div{flex-direction:row;justify-content:center;gap:7px;padding:11px 0;border-radius:999px;font-size:13.5px;transition:background .2s,color .2s}
.tb .ic{width:20px;height:20px}
.tb div.on{background:var(--acc);color:var(--on);font-weight:600;box-shadow:inset 0 1px 0 rgba(255,255,255,.35),0 6px 16px rgba(0,0,0,.3)}
.tb div.on .ic{color:var(--on)}
@media (orientation:landscape){.app{max-width:none}.hd{display:none}.pg{padding:10px 16px 8px}
 #p2.on{flex-direction:row;gap:16px;align-items:stretch}.area{flex:1.25;min-height:0}.keys{flex:1;align-self:center}
 .rw{margin-top:8px}.rw:first-child{margin-top:0}.cb{height:48px}.pp{width:58px;height:58px}.vol{height:44px}.ring{transform:scale(.72)}
 .tb{margin:2px auto 8px;width:62%;padding:4px}.tb div{padding:7px 0}}
</style>
<div class=app>
<div class=hd><b>Glint</b><div class=live id=lv><i></i><span id=lt>Connected to your TV</span></div><div class=ib onclick="act('problem')" aria-label='Mark a problem'>${PhonePage.icon("flag")}</div></div>
<div class=pg id=p2>
 <div class=area>
  <div class=tpad id=tp>
   <div class=dot id=dot></div>
   <div class='ch cu'>${sv("<path d='M6 15l6-6 6 6'/>")}</div><div class='ch cd'>${sv("<path d='M6 9l6 6 6-6'/>")}</div><div class='ch cl'>${sv("<path d='M15 6l-6 6 6 6'/>")}</div><div class='ch cr'>${sv("<path d='M9 6l6 6-6 6'/>")}</div>
   <div class=hint><b>Swipe to move</b><span>Tap for OK &middot; press and hold for Hold OK</span></div>
   <div class='ib swb' onclick="mode(2)" aria-label='Arrow buttons'>${sv("<circle cx='12' cy='12' r='8.5'/><circle cx='12' cy='12' r='2.6'/>")}</div>
  </div>
  <div class=dp id=dp>
   <div class='ib swb' onclick="mode(1)" aria-label='Touch pad'>${sv("<rect x='4' y='5' width='16' height='14' rx='4.5'/>")}</div>
   <div class=ring><div class='a cu' onclick="k('up')">${sv("<path d='M6 15l6-6 6 6'/>")}</div><div class='a cl' onclick="k('left')">${sv("<path d='M15 6l-6 6 6 6'/>")}</div><div class=ok onclick="k('ok')">OK</div><div class='a cr' onclick="k('right')">${sv("<path d='M9 6l6 6-6 6'/>")}</div><div class='a cd' onclick="k('down')">${sv("<path d='M6 9l6 6 6-6'/>")}</div></div>
  </div>
 </div>
 <div class=keys>
  <div class=rw><div class=cb onclick="k('back')">${sv("<path d='M10 6l-6 6 6 6M4 12h16'/>")}Back</div><div class=cb onclick="k('home')">${sv("<path d='M4 11l8-7 8 7v8a1 1 0 0 1-1 1h-4v-6H9v6H5a1 1 0 0 1-1-1z'/>")}Home</div><div class=cb onclick="act('menu')">${sv("<path d='M4 7h16M4 12h16M4 17h16'/>")}Menu</div></div>
  <div class=rw><div class=cb onclick="k('rew')">${sv("<path d='M11 7l-6 5 6 5zM19 7l-6 5 6 5z'/>")}10 s back</div><div class='cb pp' onclick="k('playpause')" aria-label='Play or pause'>${sv("<path d='M5 5l9 7-9 7z'/><path d='M17.5 6v12M21 6v12'/>")}</div><div class=cb onclick="k('ff')">${sv("<path d='M13 7l6 5-6 5zM5 7l6 5-6 5z'/>")}10 s on</div></div>
  <div class=rw><div class=vol><div onclick="k('voldown')" aria-label='Volume down'>${sv("<path d='M4 10v4h3l5 4V6L7 10zM16 12h5'/>")}</div><span>Volume</span><div onclick="k('volup')" aria-label='Volume up'>${sv("<path d='M4 10v4h3l5 4V6L7 10zM16 12h5M18.5 9.5v5'/>")}</div></div></div>
  <div class=st id=rs style=text-align:center;margin:6px 0 0></div>
 </div>
</div>
<div class=pg id=p1><div class=sb>${PhonePage.icon("search")}<input id=q type=search placeholder='Movie, series, channel…' autocomplete=off autocorrect=off oninput=find() enterkeyhint=search></div>
<div class=st id=st>Type 2 letters or more.</div><div id=res></div></div>
<div class='pg kb' id=p3><h2>Type on the TV</h2><p>Open Search or any text box on the TV. What you type here appears there.</p>
<input id=ty placeholder='Start typing…' autocomplete=off autocorrect=off oninput=ty1() enterkeyhint=done>
<div class=rw><div class=cb onclick="ty.value='';ty1();ty.focus()">${sv("<path d='M6 6l12 12M18 6L6 18'/>")}Clear</div><div class=cb onclick="k('ok')">${sv("<path d='M5 12l5 5 9-10'/>")}OK on the TV</div></div>
<div class=st id=ks></div></div>
<div class=tb><div id=t2 onclick=show(2)>${PhonePage.icon("remote")}Remote</div><div id=t1 onclick=show(1)>${PhonePage.icon("search")}Search</div><div id=t3 onclick=show(3)>${sv("<rect x='3' y='6' width='18' height='12' rx='2.5'/><path d='M7 10h.01M11 10h.01M15 10h.01M8 14h8'/>")}Keyboard</div></div>
</div>""",
        """const base=location.pathname.replace(/[/]?$/,'');
function show(n){[1,2,3].forEach(i=>{document.getElementById('p'+i).className=document.getElementById('p'+i).className.replace(' on','')+(i==n?' on':'');document.getElementById('t'+i).className=i==n?'on':''});try{localStorage.setItem('tab',n)}catch(e){}}
function mode(n){tp.style.display=n==1?'':'none';dp.style.display=n==2?'flex':'none';try{localStorage.setItem('mode',n)}catch(e){}}
function live(ok){lv.className=ok?'live':'live off';lt.textContent=ok?'Connected to your TV':'Can’t reach the TV'}
function k(x){if(navigator.vibrate)navigator.vibrate(12);fetch(base+'/key',{method:'POST',body:'k='+x}).then(()=>live(true)).catch(()=>live(false))}
function act(x){if(navigator.vibrate)navigator.vibrate(12);rs.textContent='…';fetch(base+'/action',{method:'POST',body:'a='+x}).then(r=>r.text()).then(t=>{rs.textContent=t;live(true);setTimeout(()=>{rs.textContent=''},4000)}).catch(()=>{rs.textContent='';live(false)})}
let tab=2,md=1;try{tab=+(localStorage.getItem('tab')||2);md=+(localStorage.getItem('mode')||1);if(localStorage.getItem('used'))tp.classList.add('used')}catch(e){}
show(tab);mode(md);
let sx=0,sy=0,moved=false,held=false,ht;const STEP=36;
function spot(t){const b=tp.getBoundingClientRect();dot.style.left=(t.clientX-b.left)+'px';dot.style.top=(t.clientY-b.top)+'px'}
function used(){if(!tp.classList.contains('used')){tp.classList.add('used');try{localStorage.setItem('used','1')}catch(e){}}}
tp.addEventListener('touchstart',e=>{if(e.target.closest('.swb'))return;const t=e.touches[0];sx=t.clientX;sy=t.clientY;moved=false;held=false;spot(t);tp.classList.add('dn');clearTimeout(ht);ht=setTimeout(()=>{if(!moved){held=true;if(navigator.vibrate)navigator.vibrate(30);fetch(base+'/key',{method:'POST',body:'k=hold'})}},550);e.preventDefault()},{passive:false});
tp.addEventListener('touchmove',e=>{const t=e.touches[0],dx=t.clientX-sx,dy=t.clientY-sy;spot(t);if(Math.abs(dx)<STEP&&Math.abs(dy)<STEP)return;moved=true;clearTimeout(ht);used();k(Math.abs(dx)>Math.abs(dy)?(dx>0?'right':'left'):(dy>0?'down':'up'));sx=t.clientX;sy=t.clientY;e.preventDefault()},{passive:false});
tp.addEventListener('touchend',e=>{if(e.target.closest('.swb'))return;clearTimeout(ht);tp.classList.remove('dn');if(!moved&&!held){used();k('ok')}e.preventDefault()},{passive:false});
tp.addEventListener('touchcancel',()=>{clearTimeout(ht);tp.classList.remove('dn')});
let tt;function ty1(){clearTimeout(tt);tt=setTimeout(()=>{fetch(base+'/type',{method:'POST',body:'t='+encodeURIComponent(ty.value)}).then(r=>r.text()).then(x=>{ks.textContent=x;live(true)}).catch(()=>live(false))},160)}
const PLAY=`${PhonePage.icon("play")}`,OPEN=`${PhonePage.icon("open")}`,OK=`${PhonePage.icon("ok")}`;
let tm,seq=0,ctl;
function find(){clearTimeout(tm);const text=q.value.trim();
 if(text.length<2){seq++;if(ctl)ctl.abort();res.innerHTML='';st.textContent='Type 2 letters or more.';return}
 st.textContent='Searching…';tm=setTimeout(()=>go(text),180)}
function go(text){const mine=++seq;if(ctl)ctl.abort();ctl=window.AbortController?new AbortController():null;
 fetch(base+'/search?q='+encodeURIComponent(text),ctl?{signal:ctl.signal}:{}).then(r=>r.json()).then(list=>{
  if(mine!==seq)return;res.innerHTML='';
  st.textContent=list.length?(list.length+(list.length>=30?'+':'')+' found'):'Nothing found for “'+text+'”.';
  list.forEach(s=>{const d=document.createElement('div');d.className='r';
   let img;if(s.poster){img=document.createElement('img');img.loading='lazy';img.src=s.poster;img.onerror=()=>{img.replaceWith(Object.assign(document.createElement('div'),{className:'ph'}))}}else{img=document.createElement('div');img.className='ph'}
   const n=document.createElement('div');n.className='n';n.textContent=s.name;const sm=document.createElement('small');sm.textContent=s.kind;n.appendChild(sm);
   const b=document.createElement('button');const play=s.type!='SERIES';b.innerHTML=play?PLAY:OPEN;b.setAttribute('aria-label',play?'Play on TV':'Open on TV');
   b.onclick=()=>fetch(base+'/play',{method:'POST',body:'type='+s.type+'&id='+encodeURIComponent(s.id)+'&mode='+(play?'play':'open')}).then(r=>r.text()).then(t=>{
    if(t=='ok'){b.innerHTML=OK;b.className='sent';st.textContent=(play?'Playing “':'Opened “')+s.name+'” on the TV'}else{st.textContent='The TV app isn’t open. Open Glint on the TV and try again.'}});
   d.append(img,n,b);res.appendChild(d)})}).catch(e=>{if(mine===seq&&e.name!=='AbortError')st.textContent='Can’t reach the TV. Is it on the same Wi-Fi?'})}
setInterval(()=>{if(!document.hidden)fetch(base+'/ping').then(()=>live(true)).catch(()=>live(false))},30000);""",
    )
}
