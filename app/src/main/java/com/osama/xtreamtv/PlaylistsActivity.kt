package com.osama.xtreamtv

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.os.Bundle
import android.view.View
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

/**
 * Start screen: glass profile tiles, one per saved playlist (with its account status), plus
 * "Add playlist". Edit/delete with a long-press or the Edit button; Backup and Restore below.
 */
class PlaylistsActivity : AppCompatActivity() {

    override fun attachBaseContext(newBase: android.content.Context) = super.attachBaseContext(Look.wrap(newBase))

    companion object {
        private const val EXTRA_MANAGE = "manage"
        private const val ADD_ID = "__add__"
        /** Set by the Add page's "Restore a backup": this page opens Restore when it shows again. */
        @Volatile var restoreAsked = false

        /** Opened from Home to switch playlists: never auto-opens the only playlist. */
        fun manageIntent(context: Context): Intent =
            Intent(context, PlaylistsActivity::class.java)
                .putExtra(EXTRA_MANAGE, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
    }

    private lateinit var prefs: Prefs
    private lateinit var listView: RecyclerView
    private lateinit var progress: View
    private lateinit var message: TextView
    private lateinit var adapter: TextAdapter<Playlist>
    private var busy = false
    /** Account status line under each tile, filled in as the servers answer (second = shown in red). */
    private val statuses = HashMap<String, Pair<String, Boolean>>()
    private var statusJob: Job? = null
    /** The playlist the Edit button acts on: the last one that had focus. */
    private var lastFocused: Playlist? = null

    // Backup files go through the system file picker when the TV has one.
    // Backup files go through the system file picker when the TV has one.
    private var pendingSave: Pair<java.io.File, (String?) -> Unit>? = null
    private var pendingOpen: ((java.io.File?) -> Unit)? = null
    // A backup with the library is tens of MB: copied off the screen's thread.
    private val createBackup = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val (file, done) = pendingSave ?: return@registerForActivityResult
        pendingSave = null
        if (uri == null) { file.delete(); return@registerForActivityResult }
        Thread {
            val where = runCatching { contentResolver.openOutputStream(uri)?.use { o -> file.inputStream().use { it.copyTo(o, 64 * 1024) } } ?: throw IOException("Can't write there"); "" }.getOrNull()
            runOnUiThread { done(where) }
        }.start()
    }
    private val openBackup = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val done = pendingOpen ?: return@registerForActivityResult
        pendingOpen = null
        if (uri == null) { done(null); return@registerForActivityResult }
        Thread {
            val copy = java.io.File(cacheDir, "backup-picked.xtb")
            val ok = runCatching { contentResolver.openInputStream(uri)?.use { i -> copy.outputStream().use { i.copyTo(it, 64 * 1024) } } != null }.getOrDefault(false)
            runOnUiThread { if (!ok) showMessage("Restore failed: can't read that file") else done(copy) }
        }.start()
    }
    private var autoOpenChecked = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Only a check's own start keeps What's new quiet (30 Nov, set first: the quick start below returns early; the mark stayed for the whole run, so a normal open after a check showed nothing).
        if (BuildConfig.GLINT_TEST && intent.getBooleanExtra("glint_newer", false))
            Updates.testLatest = Updates.Release(Updates.currentBuild + 1, "https://example.invalid/glint.apk", "3.1.9", 40L * 1024 * 1024, listOf("A made-up new version"))
        WhatsNew.underTest = BuildConfig.GLINT_TEST && intent.getBooleanExtra("glint_open_active", false)
        // Storage windows check (4 Dec): Home offers a made-up update from the computer's test server.
        if (BuildConfig.GLINT_TEST && intent.getBooleanExtra("glint_names_rebuild", false)) Thread { runCatching { Ratings.db.rebuildNamesForTests = true } }.start()
        // Keys page check (4 Dec): opens the optional keys page on its own (nothing is changed unless a key is typed).
        if (BuildConfig.GLINT_TEST && intent.getBooleanExtra("glint_open_keys", false)) { startActivity(android.content.Intent(this, GlintKeysActivity::class.java).putExtra("glint_show", true)); finish(); return }
        if (BuildConfig.GLINT_TEST) intent.getStringExtra("glint_update_test")?.let { Updates.testOffer = Triple(it, intent.getLongExtra("glint_update_bytes", 0L), intent.getLongExtra("glint_update_need_mb", 0L)) }
        // Back from the TV's launcher with the app already open (it started some other way: an installer,
        // an update, another app): Android starts this screen on top. Step aside, back to the open page.
        val fromLauncher = intent.action == Intent.ACTION_MAIN &&
            (intent.hasCategory(Intent.CATEGORY_LAUNCHER) || intent.hasCategory(Intent.CATEGORY_LEANBACK_LAUNCHER))
        if (fromLauncher && !isTaskRoot) {
            finish()
            return
        }
        prefs = Prefs(this)
        if (BuildConfig.GLINT_TEST && intent.getBooleanExtra("glint_first_run", false)) prefs.activeId?.let { id ->
            HomeSnapshot.forget(this, id)
            // And the saved lists too (like Refresh lists): a real first run, downloaded again.
            if (intent.getBooleanExtra("glint_fresh_lists", false)) prefs.playlists().firstOrNull { it.id == id }?.let { XtreamApi(it.toAccount(), cacheDir).clearListCache() }
        }
        val cold = XtreamApp.coldStart
        XtreamApp.coldStart = false
        if (savedInstanceState == null && openAtOnce(cold)) return
        Appearance.apply(this)
        // The start screen's window picture (the Glint word) stays behind the chooser otherwise.
        android.util.TypedValue().let { tv ->
            if (theme.resolveAttribute(R.attr.appBackground, tv, true) && tv.resourceId != 0) window.setBackgroundDrawableResource(tv.resourceId)
            else window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0xFF07080B.toInt()))
        }
        setContentView(R.layout.activity_playlists)
        // Step 6 (picture 6-1): the last film watched, soft behind the playlists, as on Settings.
        SettingsBackdrop.attach(this, findViewById(R.id.playlists_root), strength = 1.45f, sideFade = false)
        listView = findViewById(R.id.playlists)
        progress = findViewById(R.id.progress)
        message = findViewById(R.id.message)

        adapter = TextAdapter(
            R.layout.item_playlist_tile,
            bind = { vh, p -> bindTile(vh, p) },
            onClick = { _, p -> if (p.id == ADD_ID) addPlaylist() else open(p) },
            onLongClick = { _, p -> if (p.id != ADD_ID) showOptions(p) },
        )
        listView.layoutManager = RowLayoutManager(this)
        listView.adapter = adapter
        listView.itemAnimator = null

        findViewById<View>(R.id.backup).setOnClickListener { PinLock.guardBackup(this) { backUp() } }
        findViewById<View>(R.id.restore).setOnClickListener { PinLock.guardBackup(this) { restore() } }
        findViewById<View>(R.id.undo_restore).setOnClickListener { PinLock.guardBackup(this) { BackupUi.confirmUndo(this) { afterRestore() } } }
        findViewById<View>(R.id.edit).setOnClickListener {
            val playlists = prefs.playlists()
            (lastFocused ?: playlists.firstOrNull { it.id == prefs.activeId } ?: playlists.firstOrNull())?.let { showOptions(it) }
        }

        autoOpenChecked = savedInstanceState != null || intent.getBooleanExtra(EXTRA_MANAGE, false)
    }

    override fun onResume() {
        super.onResume()
        // The start screen: Home is on its way, the chooser was never built.
        if (splashing) return
        if (restoreAsked) { restoreAsked = false; autoOpenChecked = true; window.decorView.post { restore() } }
        val playlists = prefs.playlists()
        // Opened from the TV home screen's "Play next" row: go straight to that playlist and resume.
        val resumePlaylist = intent.getStringExtra(WatchNext.EXTRA_RESUME_PLAYLIST)
        if (!autoOpenChecked && resumePlaylist != null) {
            autoOpenChecked = true
            val p = playlists.firstOrNull { it.id == resumePlaylist }
            if (p != null) {
                showList(playlists)
                open(p, intent.getStringExtra(WatchNext.EXTRA_RESUME_KEY))
                return
            }
        }
        if (!autoOpenChecked) {
            autoOpenChecked = true
            // Same behaviour as before playlists existed: no list to choose from, skip the chooser.
            when (playlists.size) {
                0 -> {
                    // Nothing saved yet: go straight to "Add playlist" (Back returns here for Restore).
                    showList(playlists)
                    startActivity(LoginActivity.addIntent(this))
                    return
                }
                1 -> {
                    showList(playlists)
                    open(playlists[0])
                    return
                }
                else -> {
                    // Several: the one chosen to open at start (playlist options or Settings).
                    playlists.firstOrNull { it.id == prefs.defaultPlaylistId }?.let { p ->
                        showList(playlists)
                        open(p)
                        return
                    }
                }
            }
        }
        showList(playlists)
    }

    private fun showList(playlists: List<Playlist>) {
        adapter.submit(playlists + Playlist(ADD_ID, "", "", "", ""))
        val hasPlaylists = playlists.isNotEmpty()
        findViewById<View>(R.id.backup).visibility = if (hasPlaylists) View.VISIBLE else View.GONE
        findViewById<View>(R.id.edit).visibility = if (hasPlaylists) View.VISIBLE else View.GONE
        findViewById<View>(R.id.undo_restore).visibility = if (Backup.hasUndo(this)) View.VISIBLE else View.GONE
        if (lastFocused?.let { f -> playlists.none { it.id == f.id } } == true) lastFocused = null
        // Focus the playlist used last time.
        val focusIndex = playlists.indexOfFirst { it.id == prefs.activeId }.coerceAtLeast(0)
        listView.post { listView.findViewHolderForAdapterPosition(focusIndex)?.itemView?.requestFocus() }
        loadStatuses(playlists)
    }

    private fun bindTile(vh: TextAdapter.VH, p: Playlist) {
        val tile = vh.itemView.findViewById<View>(R.id.tile)
        val initial = vh.itemView.findViewById<TextView>(R.id.initial)
        if (p.id == ADD_ID) {
            // A dashed circle with a thin +.
            initial.setBackgroundResource(R.drawable.bg_g_add_circle)
            initial.backgroundTintList = null
            initial.text = "+"
            initial.textSize = 54f
            initial.setTextColor(themeColor(R.attr.appTileCount))
            vh.title.text = "Add playlist"
            vh.title.setTextColor(themeColor(R.attr.appTileCount))
            vh.subtitle?.text = ""
        } else {
            initial.setBackgroundResource(R.drawable.bg_avatar)
            initial.setTextColor(0xFFFFFFFF.toInt())
            vh.title.setTextColor(themeColor(R.attr.appText))
            Appearance.bindAvatar(initial, prefs, p.id, p.name, letterSizeSp = 46f, emojiSizeSp = 52f)
            // Each playlist's circle glows in its own colour (approved picture 6-1, like the avatar picker).
            initial.backgroundTintList?.defaultColor?.let { c ->
                initial.backgroundTintList = null
                initial.background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    gradientType = android.graphics.drawable.GradientDrawable.RADIAL_GRADIENT
                    gradientRadius = resources.displayMetrics.density * 110
                    setGradientCenter(0.35f, 0.3f)
                    colors = intArrayOf(c or 0xFF000000.toInt(), 0xFF0B0D12.toInt())
                    setStroke((resources.displayMetrics.density * 1).toInt(), 0x33FFFFFF)
                }
            }
            // A PIN-locked playlist shows a small lock before its name (picture 6-1).
            vh.title.text = if (PinLock.isLocked(this, p.id)) Glint.symbolText(this, R.drawable.ic_g_lock, p.name, (vh.title.textSize * 0.85f).toInt(), themeColor(R.attr.appTextSecondary)) else p.name
            val status = statuses[p.id]
            // The one that opens at start gets a star in front of its status.
            vh.subtitle?.text = (if (p.id == prefs.defaultPlaylistId) "Opens at start" + (status?.first?.let { "  ·  $it" } ?: "") else status?.first) ?: ""
            vh.subtitle?.setTextColor(themeColor(if (status?.second == true) R.attr.appError else R.attr.appTextSecondary))
        }
        // The focused tile grows a little.
        FocusFx.markGrows(vh.itemView)
        vh.itemView.setOnFocusChangeListener { v, hasFocus ->
            FocusFx.growTile(v, hasFocus)
            if (hasFocus && p.id != ADD_ID) lastFocused = p
        }
    }

    /** Ask each server for its account status, in parallel; a slow server just shows "Can't reach server". */
    private fun loadStatuses(playlists: List<Playlist>) {
        statusJob?.cancel()
        statusJob = lifecycleScope.launch {
            playlists.map { p ->
                async {
                    val info = withTimeoutOrNull(8_000) {
                        try {
                            XtreamApi(p.toAccount(), cacheDir).userInfo()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            null
                        }
                    }
                    statuses[p.id] = statusLine(info)
                    val index = adapter.items.indexOfFirst { it.id == p.id }
                    if (index >= 0) adapter.notifyItemChanged(index)
                }
            }.forEach { it.await() }
        }
    }

    /** "Active · Jun 2027", "9 days left", or what is wrong with the account. */
    private fun statusLine(info: UserInfo?): Pair<String, Boolean> {
        if (info == null) return "Can't reach the provider" to true
        accountProblem(info)?.let { return it to true }
        val exp = info.expDate ?: return "Active" to false
        val daysLeft = CalendarDays.until(exp * 1000, System.currentTimeMillis())
        return if (daysLeft <= 14) {
            (when { daysLeft <= 0 -> "Expires today"; daysLeft == 1 -> "Expires tomorrow"; else -> "$daysLeft days left" }) to true
        } else {
            "Active · " + java.text.SimpleDateFormat("MMM yyyy", java.util.Locale.getDefault()).format(java.util.Date(exp * 1000)) to false
        }
    }

    /** Backup (Package 6): this TV / USB, another TV, or the phone; locked with a code or password. */
    private fun backUp() {
        if (busy) return
        BackupUi.backupMenu(this) { made, done ->
            if (hasFilePicker(Intent.ACTION_CREATE_DOCUMENT)) {
                try {
                    pendingSave = made to done
                    createBackup.launch(Backup.fileName())
                    return@backupMenu
                } catch (e: ActivityNotFoundException) {
                    pendingSave = null
                }
            }
            // No file picker on this TV: save in the app's own folder.
            val file = Backup.fallbackFile(this)
            done(runCatching { made.copyTo(file, overwrite = true); file.absolutePath }.getOrNull())
        }
    }

    private fun restore() {
        if (busy) return
        BackupUi.restoreMenu(this, { done ->
            if (hasFilePicker(Intent.ACTION_OPEN_DOCUMENT)) {
                try {
                    pendingOpen = done
                    openBackup.launch(arrayOf("*/*"))
                    return@restoreMenu
                } catch (e: ActivityNotFoundException) {
                    pendingOpen = null
                }
            }
            // No file picker on this TV: the newest backup in the app's own folder.
            val file = Backup.newestFallback(this)
            if (file != null) done(file) else {
                GlintWindow.notice(this, "No backup found", "This TV has no file picker. Put the backup file here, then choose Restore again: " + Backup.fallbackFile(this).parent)
            }
        }) { afterRestore() }
    }

    /** After a restore or an undo: the list again, and the Undo button when there is something to undo. */
    private fun afterRestore() {
        Session.clear()
        message.visibility = View.GONE
        showList(prefs.playlists())
    }

    /**
     * Android TV ships a placeholder that "handles" the file picker but only shows
     * "You don't have an app that can do this", so check for a real picker.
     */
    private fun hasFilePicker(action: String): Boolean {
        val intent = Intent(action).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
        val info = packageManager.resolveActivity(intent, 0)?.activityInfo ?: return false
        val pkg = info.packageName.lowercase()
        if ("stub" in pkg) return false
        val isTv = packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
        return !isTv || "documentsui" in pkg || pkg == "android"
    }

    private fun showMessage(text: String) {
        message.text = text
        message.visibility = View.VISIBLE
    }

    private fun addPlaylist() {
        if (!busy) PinLock.guardPlaylists(this) { startActivity(LoginActivity.addIntent(this)) }
    }

    private fun showOptions(p: Playlist) {
        if (busy) return
        val isDefault = prefs.defaultPlaylistId == p.id
        // Hold OK on a playlist (approved 29 Nov): avatar first, then the rest; Delete last in soft red.
        GlintWindow.choices(this, p.name, null, listOf(
            "Change avatar" to { AvatarPicker.show(this, p) { showList(prefs.playlists()) } },
            (if (isDefault) "Stop opening at start" else "Open at start") to {
                prefs.defaultPlaylistId = if (isDefault) null else p.id
                showToast(this, if (isDefault) "Glint will ask which playlist to open" else "${p.name} will open at start", android.widget.Toast.LENGTH_SHORT, name = p.name, playlist = true)
                showList(prefs.playlists())
            },
            (if (PinLock.isLocked(this, p.id)) "Unlock" else "Lock with the PIN") to { lockOrUnlock(p) },
            "Edit" to { PinLock.guardPlaylists(this) { startActivity(LoginActivity.editIntent(this, p.id)) } },
            "Edit on phone" to { PinLock.guardPlaylists(this) { startActivity(LoginActivity.editIntent(this, p.id, phone = true)) } },
            "Remove" to { PinLock.guardPlaylists(this) { confirmDelete(p) } },
        ), dangerLast = true)
    }

    /** Lock one playlist (plan x5): asks for the PIN each time it opens. No PIN yet: one is chosen first. */
    private fun lockOrUnlock(p: Playlist) {
        val locked = PinLock.isLocked(this, p.id)
        val apply = {
            PinLock.setLocked(this, p.id, !locked)
            MessagePill.show(this, if (locked) "${p.name} opens without the PIN" else "${p.name} asks for the PIN", 2500)
            showList(prefs.playlists())
        }
        when {
            !PinLock.isSet(this) -> PinLock.create(this) { apply() }
            else -> PinLock.ask(this, if (locked) "to unlock ${p.name}" else "to lock ${p.name}") { apply() }
        }
    }

    private fun confirmDelete(p: Playlist) {
        GlintWindow.confirm(this, "Remove ${p.name}?", "Its My list, favourites and Continue watching go with it. Your other playlists stay as they are.", "Remove", danger = true) {
            prefs.deletePlaylist(p.id)
            runCatching { Ratings.forgetPlaylist(p.id) }
            showList(prefs.playlists())
        }
    }

    /** [resumeKey]: play this Continue watching entry once Home is open (from "Play next"). */
    /**
     * Instant start: the playlist that opens at start goes straight to Home, on its last good account
     * check (Home checks with the server behind the screen and says if something changed). The
     * chooser only shows when there is no such check yet, or the saved one has run out.
     */
    /** Showing the start screen while Home opens (the chooser isn't built). */
    private var splashing = false

    private fun openAtOnce(cold: Boolean): Boolean {
        if (intent.getBooleanExtra(EXTRA_MANAGE, false)) return false
        val playlists = prefs.playlists()
        val p = intent.getStringExtra(WatchNext.EXTRA_RESUME_PLAYLIST)?.let { id -> playlists.firstOrNull { it.id == id } }
            // Glint test builds: the checks open the playlist in use without pressing a key on this page
            // (2026-11-20: with two playlists the app starts here, and a check that expected Home pressed OK).
            ?: (if (BuildConfig.GLINT_TEST && intent.getBooleanExtra("glint_open_active", false)) playlists.firstOrNull { it.id == prefs.activeId } else null)
            ?: playlists.singleOrNull() ?: playlists.firstOrNull { it.id == prefs.defaultPlaylistId } ?: return false
        // A PIN-locked playlist never opens by itself: the chooser shows and asks for the PIN.
        if (PinLock.isLocked(this, p.id)) return false
        val info = prefs.savedInfo(p.id)?.takeIf { accountProblem(it) == null } ?: return false
        prefs.activeId = p.id
        prefs.formats = info.formats.joinToString(",")
        Session.start(XtreamApi(p.toAccount(), cacheDir), info)
        Diag.log("start", "Home opened at once on the saved account check")
        // The Glint word while Home gets ready: after a cold start its sparkle drops in above the i
        // (it moves on the drawing thread, so it keeps going while Home is being built); when the
        // app was already running, the word just shows with its sparkle.
        splashing = true
        setContentView(R.layout.activity_splash)
        if (cold) findViewById<View>(R.id.splash_word).apply {
            setBackgroundResource(R.drawable.glint_splash_draw)
            (background as? android.graphics.drawable.Animatable)?.start()
        }
        val resumeKey = intent.getStringExtra(WatchNext.EXTRA_RESUME_KEY)
        val decor = window.decorView
        decor.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                decor.viewTreeObserver.removeOnPreDrawListener(this)
                // Once the start screen is on the TV: Home is built behind it and replaces it when ready
                // (after a cold start, a moment later, so the drawing (about 2.2 s) is done by then:
                // Home takes over a second to build, and the drawing keeps going meanwhile).
                // Tried 5 Dec on the TV: Home's first posters fetched during this wait came 0.7 s
                // sooner, but the hero's picture and logo came later and Home was not whole sooner.
                decor.postDelayed({
                    startActivity(alone(libraryFirst(resumeKey) ?: Intent(this@PlaylistsActivity, HomeActivity::class.java).putExtra(WatchNext.EXTRA_RESUME_KEY, resumeKey).putExtra(HomeActivity.EXTRA_SPLASH, true)))
                    finish()
                    @Suppress("DEPRECATION") overridePendingTransition(0, 0)
                }, if (cold) 1_500L else 0L)
                return true
            }
        })
        return true
    }

    /**
     * A TV set up before the update that has not seen the library page: that page once, instead of Home
     * (never when the start is a "resume" from the TV's Watch Next row, nor in the checks that expect Home).
     */
    private fun libraryFirst(resumeKey: String?): Intent? {
        if (resumeKey != null || !GlintLibraryActivity.shouldAsk(this)) return null
        if (BuildConfig.GLINT_TEST && intent.getBooleanExtra("glint_open_active", false)) return null
        Diag.log("start", "library page once after the update")
        return GlintLibraryActivity.afterUpdate(this)
    }

    /**
     * The page opened from here, with no older pages left under it. Opened again while Glint was
     * still running (a card on the TV's own home screen), this screen sits on top of the old pages:
     * each time left one more Home in memory (night test, 4 Dec: 10 pages became 36, 276 MB became
     * 412 MB in two and a half hours).
     */
    private fun alone(next: Intent): Intent =
        if (isTaskRoot) next else next.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)

    private fun open(p: Playlist, resumeKey: String? = null) {
        if (busy) return
        PinLock.guardPlaylist(this, p) { openNow(p, resumeKey) }
    }

    private fun openNow(p: Playlist, resumeKey: String?) {
        if (busy) return
        busy = true
        message.visibility = View.GONE
        progress.visibility = View.VISIBLE
        lifecycleScope.launch {
            try {
                val api = XtreamApi(p.toAccount(), cacheDir)
                val info = api.userInfo()
                Diag.log(
                    "account",
                    "status ${info.status ?: "?"} · expires ${info.expDate?.let { java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date(it * 1000)) } ?: "never"}" +
                        " · connections ${info.activeCons ?: "?"} of ${info.maxConnections ?: "?"} in use · formats ${info.formats.joinToString(",")}",
                )
                val problem = accountProblem(info)
                if (problem != null) {
                    showError("${p.name}: $problem")
                    return@launch
                }
                prefs.activeId = p.id
                prefs.formats = info.formats.joinToString(",")
                prefs.saveInfo(p.id, info)
                Session.start(api, info)
                startActivity(alone(libraryFirst(resumeKey) ?: Intent(this@PlaylistsActivity, HomeActivity::class.java).putExtra(WatchNext.EXTRA_RESUME_KEY, resumeKey)))
                finish()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!Net.online(this@PlaylistsActivity)) {
                    // Nothing saved to show yet and no internet: say so plainly, and open by itself
                    // as soon as the connection is back (OK on the playlist tries again now).
                    showOffline(p, resumeKey)
                } else {
                    // Friendly words, never an error code (approved picture 6-5); Connection check from the second failure.
                    failures++
                    Diag.log("account", "could not reach ${p.name}: ${e.javaClass.simpleName}")
                    busy = false
                    progress.visibility = View.GONE
                    GlintWindow.problem(this@PlaylistsActivity, R.drawable.ic_g_wifi_off, "Can't reach ${p.name}",
                        "The provider didn't answer. Check the TV's internet, or try again in a moment.",
                        "Try again", { openNow(p, resumeKey) },
                        if (failures >= 2) "Connection check" else null, { PinLock.guardSettings(this@PlaylistsActivity) { startActivity(SettingsActivity.openAt(this@PlaylistsActivity, "help", "connection")) } })
                }
            }
        }
    }

    private var stopNetWatch: (() -> Unit)? = null
    /** Failed tries to reach a provider in this visit (the Connection check is offered from the second). */
    private var failures = 0

    private fun showOffline(p: Playlist, resumeKey: String?) {
        busy = false
        progress.visibility = View.GONE
        message.text = "No internet on this TV. Check the Wi-Fi, then press OK on ${p.name} to try again.\nIt also opens by itself when the connection is back."
        message.visibility = View.VISIBLE
        stopNetWatch?.invoke()
        stopNetWatch = Net.watch(this) { online ->
            if (online && !busy && !isFinishing) {
                stopNetWatch?.invoke()
                stopNetWatch = null
                openNow(p, resumeKey)
            }
        }
    }

    override fun onDestroy() {
        stopNetWatch?.invoke()
        super.onDestroy()
    }

    private fun showError(text: String) {
        busy = false
        progress.visibility = View.GONE
        message.text = "$text\nHold OK on it to edit."
        message.visibility = View.VISIBLE
    }
}
