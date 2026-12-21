package com.osama.xtreamtv

import android.app.Application
import kotlinx.coroutines.launch
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache

/** App-wide settings: settings protection on update, and how posters are loaded and kept. */
class XtreamApp : Application(), ImageLoaderFactory {
    companion object {
        /** Start screen: true until the first screen of this run has opened (a cold start: the star drops in). */
        @Volatile var coldStart = true
        /**
         * True when the app was away (none of its screens in front, the screen on) and is in front
         * again: Home then shows the Glint word and its hand-off, as on a start (owner, 2026-11-15).
         */
        @Volatile var backFromAway = false
        /** The app itself, for the few places with no screen at hand (the PIN lock in the list reader). */
        lateinit var context: android.content.Context
            private set
        /** When Glint started (uptime): the big background jobs leave the first minute and a half to the screen (HeavyGate). */
        @Volatile var startedAt = 0L
            private set
        private var startedScreens = 0
        private var wentAway = false
    }

    override fun onCreate() {
        super.onCreate()
        context = this
        startedAt = android.os.SystemClock.uptimeMillis()
        MainSampler.atLaunch()
        // A look changed in Settings: each page made before it is drawn again as it comes back (Home has its own check).
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            private val made = java.util.WeakHashMap<android.app.Activity, Int>()
            override fun onActivityCreated(a: android.app.Activity, b: android.os.Bundle?) { made[a] = Appearance.lookVersion }
            override fun onActivityResumed(a: android.app.Activity) {
                val v = made[a] ?: return
                if (v != Appearance.lookVersion && a !is HomeActivity && a !is SettingsActivity && a !is PlayerActivity) { made[a] = Appearance.lookVersion; a.recreate() }
            }
            override fun onActivityStarted(a: android.app.Activity) {}
            override fun onActivityPaused(a: android.app.Activity) {}
            override fun onActivityStopped(a: android.app.Activity) {}
            override fun onActivitySaveInstanceState(a: android.app.Activity, b: android.os.Bundle) {}
            override fun onActivityDestroyed(a: android.app.Activity) { made.remove(a) }
        })
        StartSpeed.appCreated()
        StartSpeed.mark("app created")
        StallWatch.start()
        MemHunt.start()
        // Kept between starts (fd9): Home's saved picture is read now, on a worker thread, while the
        // start screen shows; Home then finds it in memory (it was read on the screen's thread, twice).
        Prefs(this).activeId?.let { HomeSnapshot.readAhead(this, it) }
        Diag.init(this)
        // One background queue (fd6) and the start-up profile check (fd16).
        Jobs.init(this)
        StartSpeed.check(this)
        WorkKeys.init(this)
        // The picture store reads its index the first time it is opened (seconds on the TV): open it
        // now, while the start screen is drawing, so Home's posters come straight from it.
        Thread({
            val store = runCatching { coil.Coil.imageLoader(this).diskCache }.getOrNull()
            val used = runCatching { store?.size }.getOrNull()
            // Test builds: how full the picture store is.
            if (BuildConfig.GLINT_TEST && store != null && used != null) android.util.Log.i("GlintSpeed", "picture store: ${used / 1048576} MB of ${store.maxSize / 1048576} MB")
        }, "picture-store").start()
        // The category words are put in order once (over a second on the TV when the hero asked first): now, off the screen's thread.
        Thread({ runCatching { CategoryMap.read("Drama", ContentType.MOVIE) } }, "category-words").apply { priority = Thread.MIN_PRIORITY + 1 }.start()
        // The hero's name: the first measuring of the heavy font read its file on the screen's thread,
        // 1.1 s on the TV (3 Dec). Read and measured once here, before Home is shown.
        Thread({
            runCatching {
                val paint = android.text.TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG)
                paint.typeface = androidx.core.content.res.ResourcesCompat.getFont(this, R.font.glint_sans_medium)
                paint.letterSpacing = 0.02f
                for (sp in floatArrayOf(40f, 36f, 32f, 28f, 34f, 30f, 26f, 23f, 20f)) {
                    paint.textSize = sp * resources.displayMetrics.scaledDensity
                    paint.measureText("The Quick Brown Fox Jumps Over 0123456789: Season")
                }
                // The first date written (the top bar's clock, Trending's day) read the calendar and
                // the language's date words on the screen's thread: 1.9 and 2.2 s on the TV (4 Dec).
                java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US).format(java.util.Date())
                java.text.SimpleDateFormat("EEE d MMM h:mm a", java.util.Locale.getDefault()).format(java.util.Date())
                java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date())
                android.text.format.DateFormat.getTimeFormat(this).format(java.util.Date())
            }
        }, "hero-font").apply { priority = Thread.MIN_PRIORITY + 1 }.start()
        // A held key, as a remote sends it (one down, then a repeat every 50 ms): debug and test builds (9 Dec: held-key
        // smoothness measured on the TV, which runs test builds).  adb shell am broadcast -a com.osama.xtreamtv.debug.HOLD -p <package> --ei key 20 --ei ms 8000
        if (BuildConfig.DEBUG || BuildConfig.GLINT_TEST) holdKeyForTests()
        // Test builds: library files done with, and the names' word index made again when due:
        //   adb shell am broadcast -a com.osama.xtreamtv.debug.TIDY -p <package>
        if (BuildConfig.GLINT_TEST) registerReceiver(object : android.content.BroadcastReceiver() {
            override fun onReceive(c: android.content.Context, i: android.content.Intent) {
                Thread({ LibraryUpdate.tidyFiles(this@XtreamApp); runCatching { Ratings.db.syncNameSearch() } }, "tidy-test").start()
            }
        }, android.content.IntentFilter("com.osama.xtreamtv.debug.TIDY"), if (android.os.Build.VERSION.SDK_INT >= 33) android.content.Context.RECEIVER_EXPORTED else 0)
        Thread({ runCatching { Backup.tidy(this) } }, "backup-tidy").apply { priority = Thread.MIN_PRIORITY }.start()
        // Test builds: the words cut on the screen in front (r2): adb shell am broadcast -a com.osama.xtreamtv.debug.CUT -p <package>
        CutText.init(this)
        // Test builds: what Glint keeps on the TV, in the system log 20 s after the start (4 Dec: find the unnamed 133 MB).
        if (BuildConfig.GLINT_TEST) Thread({
            Thread.sleep(20_000)
            runCatching { StorageUse.reportLines(this).lines().forEach { android.util.Log.i("GlintStorage", it) } }
            Thread.sleep(10_000)
            StorageUse.logLibraryForTests(this)
        }, "storage-log").apply { priority = Thread.MIN_PRIORITY }.start()
        ProviderNote.init(this)
        // Test builds, when asked: storage read on the screen's thread is named (ScreenReads).
        ScreenReads.start(this)
        Ratings.init(this)
        // What Home asks the library for while it is being made (My list, Continue watching, watched marks, the
        // episodes' works, the weekly list, the pages' extras) is read now, on its own thread: the first look
        // read the library on the screen's thread (code audit, 17 Dec).
        Thread({
            runCatching {
                val names = listOfNotNull(Prefs.activeIdNow(this)?.takeIf { it != "legacy" }?.let { "playlist_$it" }, "episode_works", "trending", "new_episodes", "glint_dubbed_refs")
                for (n in names) (Stores.open(this, n) as? LibraryPrefs)?.readable()
                RatingsExtras.readAhead()
            }
        }, "stores-ahead").start()
        // The cards of Home's saved page: their saved answers, before the cards are drawn (on its own thread, beside
        // the stores: both are wanted in Home's first second). The first cards of every row first, then the ones
        // after them: a row also asks for the posters just past its edge.
        Thread({
            runCatching {
                Prefs.activeIdNow(this)?.let { pl -> HomeSnapshot.load(this, pl) }?.let { snap -> Ratings.readAhead(snap.rows.values.flatMap { it.take(8) } + snap.rows.values.flatMap { it.drop(8).take(12) }) }
            }
        }, "cards-ahead").start()
        // Once a day, also on a TV without a family library: what can be fetched again is kept like a cache (CacheExpiry),
        // a few minutes after the start, when the start's own work is done; it waits its turn like other big jobs.
        Thread({
            Thread.sleep(180_000)
            runCatching {
                HeavyGate.run("cache expiry") { CacheExpiry.runIfDue(Ratings.db.writableDatabase) }?.let { r ->
                    Diag.log("library", "cache expiry: $r")
                    if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintLibrary", "cache expiry: $r")
                }
            }
        }, "cache-expiry").apply { priority = Thread.MIN_PRIORITY; isDaemon = true }.start()
        // Moving to 3.0 (fd15): the library can now be handed to Glint on the same TV.
        LibraryShare.appReady = true
        // Glint test builds: the data check on a broadcast (fd14, DATA-CHECK.md).
        DataCheck.listenForTests(this)
        LibraryJob.listenForTests(this)
        LiveGuideFile.listenForTests(this)
        GuideSources.listenForTests(this)
        // TV guides from guide addresses (owner 27 Nov): one look a minute after the start, then every 12 hours at most.
        GuideSources.atStart(this)
        // "Remind me" in the TV guide: a quiet message a minute before, while the app is open.
        GuideReminders.init(this)
        // A newer list fetched behind the screen reaches the screens that show it.
        XtreamApi.onListChanged = Session::listChanged
        // Package 5: the phone panel, for phones that joined (home Wi-Fi only).
        PhonePanel.init(this)
        // Glint: the screen stays awake while the app is in front, and fades to black after hours of quiet.
        GlintIdle.init(this)
        LiveChannels.init(this)
        // The programme guide kept for every playlist (fd13): what ended over 7 days ago goes, once a day, off the screen's thread.
        Thread({
            runCatching {
                val sp = getSharedPreferences("guide_store", MODE_PRIVATE)
                val day = System.currentTimeMillis() / 86_400_000L
                if (sp.getLong("cleaned_day", 0L) != day) { GuideStore.get(this).cleanUp(); sp.edit().putLong("cleaned_day", day).apply() }
            }
        }, "guide-clean").apply { priority = Thread.MIN_PRIORITY }.start()
        // Left-over files go, long after the start (it must not slow it down).
        Thread({ runCatching { TempFiles.trimAtStart(this) }; runCatching { Thread.sleep(180_000); TempFiles.sweep(this) }; runCatching { Thread.sleep(120_000); StorageUse.noteLibraryParts(this) } }, "temp-files").apply { priority = Thread.MIN_PRIORITY; isDaemon = true }.start()
        StartSpeed.mark("app ready")
        // The TV is short of memory (2026-11-07: Android closed the app on a TV warning 5 times a minute):
        // let go of what can be made again. In the background, the downloaded lists go too (they are
        // read again from the server when needed); never while a screen shows them.
        registerComponentCallbacks(object : android.content.ComponentCallbacks2 {
            private val trimmer = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "trim-memory").apply { isDaemon = true } }
            override fun onTrimMemory(level: Int) {
                if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
                    // Off the screen's thread (owner's TV, 14 Dec: Home stood still 1.9 s here, waiting for a
                    // store another thread was using while the TV was short of memory).
                    trimmer.execute {
                        runCatching { Ratings.trimMemory() }
                        // 2026-11-13 (TV low on memory 3 times in Settings): also the suggestions' notebook
                        // copy and the pictures kept in memory (they come back from the disk cache).
                        runCatching { Taste.release() }
                        runCatching { HomeHero.trim() }
                        runCatching { coil.Coil.imageLoader(this@XtreamApp).memoryCache?.clear() }
                    }
                }
                if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
                    Session.streamCache.clear()
                    CatalogActivity.releaseRows()
                    TextRules.clearCache()
                    // 5 Dec (memory picture): Search's prepared tiles and the filter's facts are two of
                    // the biggest tables kept; both are made again when next asked.
                    SearchActivity.release()
                    TitleFilter.release()
                    TextShare.clear()
                }
            }
            override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {}
            @Deprecated("Deprecated in Java") override fun onLowMemory() = Ratings.trimMemory()
        })
        // A message left by a screen that closed (the player's "Next episode airs …") shows on the next one.
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: android.app.Activity) = MessagePill.showPending(activity)
            override fun onActivityCreated(activity: android.app.Activity, state: android.os.Bundle?) {}
            override fun onActivityStarted(activity: android.app.Activity) {
                // Only Home greets a return: coming back into the player or a title's page is not one
                // (the word then played later, on a plain Back to Home).
                if (startedScreens == 0 && wentAway) backFromAway = activity is HomeActivity
                wentAway = false
                startedScreens++
            }
            override fun onActivityPaused(activity: android.app.Activity) {}
            override fun onActivityStopped(activity: android.app.Activity) {
                startedScreens = (startedScreens - 1).coerceAtLeast(0)
                // Away: another app or the TV's home in front. Not the screen going off (it comes
                // back to where it was, without a start).
                val power = activity.getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager
                if (startedScreens == 0 && !activity.isChangingConfigurations && power.isInteractive) wentAway = true
            }
            override fun onActivitySaveInstanceState(activity: android.app.Activity, state: android.os.Bundle) {}
            override fun onActivityDestroyed(activity: android.app.Activity) {}
        })
        if (BuildConfig.DEBUG) {
            RemoteHold.enabled = getSharedPreferences("xtream", MODE_PRIVATE).getBoolean("dbg_hold_mode", true)
            frameStats()
            idCoverageForTests()
            ratingsSampleForTests()
            fieldsProbeForTests()
            // Test builds: stand in for the TV's screensaver and its screen going off (the emulator's own
            // screensaver cannot be started from outside).
            //   adb shell am broadcast -a com.osama.xtreamtv.debug.SCREEN --es event dream|wake|off
            // Glint idle sequence: adb shell am broadcast -a com.osama.xtreamtv.debug.IDLE [--es trailer <YouTube id>] [--ei quiet <seconds>]
            registerReceiver(object : android.content.BroadcastReceiver() {
                override fun onReceive(c: android.content.Context, i: android.content.Intent) {
                    i.getStringExtra("trailer")?.let { HomeIdle.trailerForTests = it.ifBlank { null } }
                    if (i.hasExtra("quiet")) GlintIdle.pretendQuiet(i.getIntExtra("quiet", 0))
                }
            }, android.content.IntentFilter("com.osama.xtreamtv.debug.IDLE"), if (android.os.Build.VERSION.SDK_INT >= 33) android.content.Context.RECEIVER_EXPORTED else 0)
            registerReceiver(object : android.content.BroadcastReceiver() {
                override fun onReceive(context: android.content.Context, intent: android.content.Intent) {
                    RatingsFill.screenEventForTests(when (intent.getStringExtra("event")) {
                        "dream" -> android.content.Intent.ACTION_DREAMING_STARTED
                        "wake" -> android.content.Intent.ACTION_DREAMING_STOPPED
                        else -> android.content.Intent.ACTION_SCREEN_OFF
                    })
                }
            }, android.content.IntentFilter("com.osama.xtreamtv.debug.SCREEN"), if (android.os.Build.VERSION.SDK_INT >= 33) android.content.Context.RECEIVER_EXPORTED else 0)
            // Test builds: open a title's page by its exact name (active playlist), no key route needed.
            //   adb shell am broadcast -a com.osama.xtreamtv.debug.OPEN --es name "I'm Game" --es type MOVIE
            registerReceiver(object : android.content.BroadcastReceiver() {
                override fun onReceive(context: android.content.Context, intent: android.content.Intent) {
                    val name = intent.getStringExtra("name") ?: return
                    val type = runCatching { ContentType.valueOf(intent.getStringExtra("type") ?: "MOVIE") }.getOrDefault(ContentType.MOVIE)
                    val api = Session.api(context) ?: return
                    kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main).launch {
                        val all = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { api.streams(type, null) }.getOrElse { emptyList() } }
                        // "?noid": the first title with no id and no saved answer that TMDB could be asked about.
                        val item = (if (name == "?noid") all.firstOrNull { it.tmdb == null && Ratings.how(type, it.id) == null && Tmdb.canTry(it.name, it.year, it.image) } else null) ?: all.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: all.firstOrNull { it.name.contains(name, ignoreCase = true) } ?: return@launch android.util.Log.d("Recos", "no title named $name").let { }
                        startActivity(TitlePages.intent(context, item).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                }
            }, android.content.IntentFilter("com.osama.xtreamtv.debug.OPEN"), if (android.os.Build.VERSION.SDK_INT >= 33) android.content.Context.RECEIVER_EXPORTED else 0)
            // Test builds: what the provider really has for a series' last season. Logs episode numbers,
            // lengths, dates and the server's answer (code, size) for each file; never the address.
            //   adb shell am broadcast -a com.osama.xtreamtv.debug.EPCHECK --es name "Dexter Resurrection"
            registerReceiver(object : android.content.BroadcastReceiver() {
                override fun onReceive(context: android.content.Context, intent: android.content.Intent) {
                    val name = intent.getStringExtra("name") ?: return
                    val api = Session.api(context) ?: return
                    kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                        val tag = "EpCheck"
                        val all = runCatching { api.streams(ContentType.SERIES, null) }.getOrElse { emptyList() }
                        val hits = all.filter { it.name.contains(name, ignoreCase = true) }
                        android.util.Log.d(tag, "series named like \"$name\": ${hits.map { it.name }}")
                        for (s in hits) {
                            val info = runCatching { api.seriesInfo(s.id) }.getOrNull() ?: continue
                            val last = info.seasons.keys.maxOrNull() ?: continue
                            android.util.Log.d(tag, "== ${s.name}: seasons ${info.seasons.keys}, last season $last")
                            for (ep in info.seasons[last].orEmpty()) {
                                val (code, size) = runCatching {
                                    val conn = java.net.URL(api.episodeUrl(ep.id, ep.ext)).openConnection() as java.net.HttpURLConnection
                                    conn.connectTimeout = 8000
                                    conn.readTimeout = 8000
                                    conn.instanceFollowRedirects = true
                                    conn.setRequestProperty("Range", "bytes=0-1023")
                                    try { conn.responseCode to conn.getHeaderField("Content-Range")?.substringAfter('/')?.takeIf { it != "*" } } finally { conn.disconnect() }
                                }.getOrElse { -1 to it.javaClass.simpleName }
                                android.util.Log.d(tag, "  S${ep.season} E${ep.number} \"${ep.title}\" · length ${ep.duration ?: "-"} · file answer $code · size ${size ?: "-"} bytes")
                            }
                        }
                        android.util.Log.d(tag, "done")
                    }
                }
            }, android.content.IntentFilter("com.osama.xtreamtv.debug.EPCHECK"), if (android.os.Build.VERSION.SDK_INT >= 33) android.content.Context.RECEIVER_EXPORTED else 0)
            // Test builds: why a series does or doesn't show "NEW" (dates only, no addresses). Logs "NewCheck".
            //   adb shell am broadcast -a com.osama.xtreamtv.debug.NEWCHECK --es name "Dexter"
            registerReceiver(object : android.content.BroadcastReceiver() {
                override fun onReceive(context: android.content.Context, intent: android.content.Intent) {
                    val name = intent.getStringExtra("name") ?: return
                    val api = Session.api(context) ?: return
                    kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                        val tag = "NewCheck"
                        val prefs = Prefs(context)
                        fun day(seconds: Long) = if (seconds <= 0) "none" else java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US).format(java.util.Date(seconds * 1000))
                        val all = runCatching { api.streams(ContentType.SERIES, null) }.getOrElse { emptyList() }
                        val hits = all.filter { it.name.contains(name, ignoreCase = true) }
                        android.util.Log.d(tag, "${hits.size} series with that name; followed series in all: ${prefs.followedSeriesIds().size}")
                        for (s in hits.take(4)) {
                            val raw = runCatching { api.debugRaw("action" to "get_series_info", "series_id" to s.id) }.getOrNull() as? org.json.JSONObject
                            var newest = 0L; var newestCode = "-"; var count = 0
                            val eps = raw?.opt("episodes")
                            fun each(a: org.json.JSONArray) { for (i in 0 until a.length()) { val e = a.optJSONObject(i) ?: continue; count++
                                val added = e.optString("added").toLongOrNull() ?: 0L
                                if (added > newest) { newest = added; newestCode = "S" + e.optString("season") + " E" + e.optString("episode_num") } } }
                            if (eps is org.json.JSONObject) for (k in eps.keys()) (eps.opt(k) as? org.json.JSONArray)?.let { each(it) }
                            if (eps is org.json.JSONArray) for (i in 0 until eps.length()) (eps.opt(i) as? org.json.JSONArray)?.let { each(it) }
                            val infoModified = raw?.optJSONObject("info")?.optString("last_modified")?.toLongOrNull() ?: 0L
                            val seen = prefs.seriesSeen(s.id)
                            android.util.Log.d(tag, "series ${hits.indexOf(s) + 1}: followed here ${s.id in prefs.followedSeriesIds()} (favourite ${s.id in prefs.favoriteIds(ContentType.SERIES)}) · " +
                                "list says changed ${day(s.added)} · its page says changed ${day(infoModified)} · $count episodes, newest $newestCode added ${day(newest)} · " +
                                "last opened here ${seen?.let { day(it) } ?: "never"} · would show NEW here: ${seen != null && s.added > seen}")
                        }
                        android.util.Log.d(tag, "done")
                    }
                }
            }, android.content.IntentFilter("com.osama.xtreamtv.debug.NEWCHECK"), if (android.os.Build.VERSION.SDK_INT >= 33) android.content.Context.RECEIVER_EXPORTED else 0)
            // Test builds: a series watched to its last episode (as the player leaves it), then a look for new episodes:
            //   adb shell am broadcast -a com.osama.xtreamtv.debug.SERIESDONE [--es sid 600003] [--ez watch false]
            // Without "sid" the playlist's first series; "watch false" only looks. Numbers only in the log (NewCheck).
            registerReceiver(object : android.content.BroadcastReceiver() {
                override fun onReceive(context: android.content.Context, intent: android.content.Intent) {
                    val api = Session.api(context) ?: return
                    kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                        runCatching {
                            val prefs = Prefs(context)
                            val sid = intent.getStringExtra("sid") ?: Session.all(api, ContentType.SERIES).first().id
                            val eps = api.seriesInfo(sid).seasons.values.flatten()
                            if (intent.getBooleanExtra("watch", true)) {
                                val last = eps.maxWith(compareBy({ it.season }, { it.number ?: 0 }))
                                prefs.setWatchedAll(eps.map { "ep_${it.id}" }, true)
                                prefs.saveProgress(WatchEntry("ep_${last.id}", ContentType.SERIES, last.id, last.ext, "Series $sid", last.label(), null,
                                    seriesId = sid, updated = System.currentTimeMillis()))
                                prefs.removeProgress("ep_${last.id}")
                            }
                            NewEpisodes.refresh(context, api, force = true)
                            val f = NewEpisodes.cached(context).firstOrNull { it.seriesId == sid }
                            android.util.Log.i("NewCheck", "series $sid: ${eps.size} episodes, in Continue watching ${prefs.continueWatching(ContentType.SERIES).any { it.seriesId == sid }}, " +
                                "followed ${sid in prefs.followedSeriesIds()}, card ${f?.let { it.label + " (" + it.count + " new)" } ?: "none"}")
                        }.onFailure { android.util.Log.i("NewCheck", "failed: $it") }
                    }
                }
            }, android.content.IntentFilter("com.osama.xtreamtv.debug.SERIESDONE"), if (android.os.Build.VERSION.SDK_INT >= 33) android.content.Context.RECEIVER_EXPORTED else 0)
            // Test builds: adb shell am broadcast -a com.osama.xtreamtv.debug.ARRANGE (opens Arrange Home rows).
            registerReceiver(object : android.content.BroadcastReceiver() {
                override fun onReceive(context: android.content.Context, intent: android.content.Intent) {
                    startActivity(android.content.Intent(context, HomeRowsActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }, android.content.IntentFilter("com.osama.xtreamtv.debug.ARRANGE"), if (android.os.Build.VERSION.SDK_INT >= 33) android.content.Context.RECEIVER_EXPORTED else 0)
            // Test builds: adb shell am broadcast -a com.osama.xtreamtv.debug.MDBL --es path /tmdb/show/1396
            registerReceiver(object : android.content.BroadcastReceiver() {
                override fun onReceive(context: android.content.Context, intent: android.content.Intent) {
                    intent.getStringExtra("path")?.let { Ratings.probeForTests(it) }
                }
            }, android.content.IntentFilter("com.osama.xtreamtv.debug.MDBL"), if (android.os.Build.VERSION.SDK_INT >= 33) android.content.Context.RECEIVER_EXPORTED else 0)
            // Test builds: how names are cleaned for the name search (files/debug_names.txt, one per line).
            registerReceiver(object : android.content.BroadcastReceiver() {
                override fun onReceive(context: android.content.Context, intent: android.content.Intent) {
                    val f = java.io.File(filesDir, "debug_names.txt")
                    if (!f.exists()) return
                    for (n in f.readLines().filter { it.isNotBlank() }) {
                        val a = Ratings.cleanName(n)
                        val b = Ratings.cleanFurther(n)
                        android.util.Log.d("NameClean", "$n  =>  1st \"${a.first}\" ${a.second ?: "-"}  |  2nd \"${b.first}\" ${b.second ?: "-"}")
                    }
                }
            }, android.content.IntentFilter("com.osama.xtreamtv.debug.NAMES").also { }, if (android.os.Build.VERSION.SDK_INT >= 33) android.content.Context.RECEIVER_EXPORTED else 0)
            // Test builds: MDBList batch sizes (work list, Section 1). --es sizes "25,50,100,200" --es kind movie
            registerReceiver(object : android.content.BroadcastReceiver() {
                override fun onReceive(context: android.content.Context, intent: android.content.Intent) {
                    val sizes = (intent.getStringExtra("sizes") ?: "25,50,100,200").split(',').mapNotNull { it.trim().toIntOrNull() }.toIntArray()
                    Ratings.batchProbeForTests(sizes, intent.getStringExtra("kind") ?: "movie")
                }
            }, android.content.IntentFilter("com.osama.xtreamtv.debug.BATCH"), if (android.os.Build.VERSION.SDK_INT >= 33) android.content.Context.RECEIVER_EXPORTED else 0)
            // Test builds (work list 2.1): where the lists' TMDB ids come from, in counts only ("ListIds").
            //   adb shell am broadcast -a com.osama.xtreamtv.debug.LISTIDS
            registerReceiver(object : android.content.BroadcastReceiver() {
                override fun onReceive(context: android.content.Context, intent: android.content.Intent) {
                    val api = Session.api(context) ?: return
                    kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                        for (type in listOf(ContentType.MOVIE, ContentType.SERIES)) {
                            val all = runCatching { api.streams(type, null) }.getOrElse { emptyList() }
                            val matched = all.groupingBy { Ratings.how(type, it.id)?.name ?: "not looked up" }.eachCount()
                            android.util.Log.d("ListIds", "${type.name}: ${all.size} in the list · ${all.count { it.tmdb != null }} with a TMDB id from the list · " +
                                "${all.count { it.year == null }} without a year · ${all.count { it.image.isNullOrBlank() }} without a picture · saved lookups: $matched")
                        }
                        for ((action, kind) in listOf("get_series" to "tv", "get_vod_streams" to "movie")) {
                            val raw = runCatching { api.debugRaw("action" to action) }.getOrNull() as? org.json.JSONArray ?: continue
                            var field = 0; var backdrop = 0; var tmdbHost = 0; var numbered = 0; var hashed = 0; var none = 0
                            for (i in 0 until raw.length()) {
                                val o = raw.optJSONObject(i) ?: continue
                                if (o.tmdbId("tmdb", "tmdb_id") != null) field++ else if (o.backdropTmdb(kind) != null) backdrop++
                                val cover = (o.optString("cover").ifBlank { o.optString("stream_icon") }).substringBefore('?')
                                val file = cover.substringAfterLast('/').substringBeforeLast('.')
                                when {
                                    cover.isBlank() -> none++
                                    Regex("^\\d{2,9}([_-].*)?$").matches(file) -> numbered++
                                    else -> hashed++
                                }
                                if ("tmdb.org" in cover || "/t/p/" in cover) tmdbHost++
                            }
                            android.util.Log.d("ListIds", "$action (${raw.length()}): id in its own field $field · id only in the backdrop's file name $backdrop · " +
                                "poster files: $tmdbHost on TMDB's picture server, $numbered named with a number, $hashed with another name, $none none")
                        }
                        android.util.Log.d("ListIds", "done")
                    }
                }
            }, android.content.IntentFilter("com.osama.xtreamtv.debug.LISTIDS"), if (android.os.Build.VERSION.SDK_INT >= 33) android.content.Context.RECEIVER_EXPORTED else 0)
            // Test builds: how many titles TMDB recognises, in counts only ("TmdbProbe"). --ei sample 80
            registerReceiver(object : android.content.BroadcastReceiver() {
                override fun onReceive(context: android.content.Context, intent: android.content.Intent) {
                    Tmdb.probeForTests(intent.getIntExtra("sample", 60))
                }
            }, android.content.IntentFilter("com.osama.xtreamtv.debug.TMDB"), if (android.os.Build.VERSION.SDK_INT >= 33) android.content.Context.RECEIVER_EXPORTED else 0)
            // Test builds: the diagnostics report (with its summary) to files/debug_report.txt.
            registerReceiver(object : android.content.BroadcastReceiver() {
                override fun onReceive(context: android.content.Context, intent: android.content.Intent) = Diag.reportForTests()
            }, android.content.IntentFilter("com.osama.xtreamtv.debug.REPORT"), if (android.os.Build.VERSION.SDK_INT >= 33) android.content.Context.RECEIVER_EXPORTED else 0)
        }
        // Settings stay exactly as the user left them, whatever a new version's defaults are.
        Prefs(this).pinSettings(BuildConfig.VERSION_CODE)
    }

    /**
     * Debug builds: "hold" a remote button, for the scrolling measurements. The emulator gives tools no
     * way to hold a key, so the app plays what a held button sends: one press, then after 400 ms a
     * repeat every 50 ms, then the release. From the computer:
     *   adb shell am broadcast -a com.osama.xtreamtv.debug.HOLD --ei key 20 --ei ms 10000
     */
    /**
     * Test builds (review 1.1E, step 1): how many movies and series carry a TMDB or IMDb ID in their
     * detail page. Samples a few dozen titles of the active playlist and logs only counts and field
     * names ("IdCoverage"), never titles, ids or addresses. From the computer:
     *   adb shell am broadcast -a com.osama.xtreamtv.debug.IDS --ei sample 60
     */
    private fun idCoverageForTests() {
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(context: android.content.Context, intent: android.content.Intent) {
                val sample = intent.getIntExtra("sample", 60)
                val api = Session.api(context) ?: return android.util.Log.d("IdCoverage", "no playlist").let { }
                kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                    fun present(v: Any?): Boolean {
                        val s = v?.toString()?.trim() ?: return false
                        return s.isNotEmpty() && s != "0" && s != "null" && s != "tt" && s != "[]"
                    }
                    for (type in listOf(ContentType.MOVIE, ContentType.SERIES)) {
                        val all = runCatching { api.streams(type, null) }.getOrElse { emptyList() }
                        val picked = all.shuffled().take(sample)
                        var withAny = 0
                        var answered = 0
                        val perField = java.util.TreeMap<String, Int>()
                        for (item in picked) {
                            val root = runCatching {
                                if (type == ContentType.MOVIE) api.debugRaw("action" to "get_vod_info", "vod_id" to item.id)
                                else api.debugRaw("action" to "get_series_info", "series_id" to item.id)
                            }.getOrNull() as? org.json.JSONObject ?: continue
                            answered++
                            var any = false
                            for (part in listOf("info", "movie_data")) {
                                val o = root.optJSONObject(part) ?: continue
                                for (k in o.keys()) {
                                    val lk = k.lowercase()
                                    if (("tmdb" in lk || "imdb" in lk) && present(o.opt(k))) {
                                        perField["$part.$k"] = (perField["$part.$k"] ?: 0) + 1
                                        any = true
                                    }
                                }
                            }
                            if (any) withAny++
                        }
                        android.util.Log.d("IdCoverage", "${type.name}: list ${all.size}, sampled ${picked.size}, answered $answered, with an id $withAny (${if (answered > 0) withAny * 100 / answered else 0}%), by field $perField")
                    }
                    android.util.Log.d("IdCoverage", "done")
                }
            }
        }
        val filter = android.content.IntentFilter("com.osama.xtreamtv.debug.IDS")
        if (android.os.Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, filter, android.content.Context.RECEIVER_EXPORTED)
        else registerReceiver(receiver, filter)
    }

    /**
     * Test builds (1.1E): looks up a sample of the active playlist's titles with the saved key, so the
     * matching can be read in the "RatingsMatch" log. Uses real lookups (about 1-2 per title).
     *   adb shell am broadcast -a com.osama.xtreamtv.debug.RATINGS --ei sample 20 --es type SERIES
     */
    private fun ratingsSampleForTests() {
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(context: android.content.Context, intent: android.content.Intent) {
                val sample = intent.getIntExtra("sample", 20)
                val types = intent.getStringExtra("type")?.let { listOf(ContentType.valueOf(it)) } ?: listOf(ContentType.MOVIE, ContentType.SERIES)
                val api = Session.api(context) ?: return android.util.Log.d("RatingsMatch", "no playlist").let { }
                if (!Ratings.hasKey) return android.util.Log.d("RatingsMatch", "no key").let { }
                // --ez retry true: the titles that found nothing before, again (after a matching change).
                val retry = intent.getBooleanExtra("retry", false)
                kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                    val before = if (retry) Ratings.notFoundIdsForTests() else emptySet()
                    if (retry) android.util.Log.d("RatingsMatch", "retrying ${before.size}, forgot ${Ratings.forgetNotFoundForTests()}")
                    for (type in types) {
                        val all = runCatching { api.streams(type, null) }.getOrElse { emptyList() }
                        val picked = if (retry) all.filter { "${it.type.name}:${it.id}" in before }
                            else all.filter { Ratings.needsLookup(it.type, it.id) }.shuffled().take(sample)
                        android.util.Log.d("RatingsMatch", "== ${type.name}: ${all.size} in the list (${all.count { it.tmdb != null }} with a TMDB id in the list), looking up ${picked.size}")
                        for (item in picked) runCatching { Ratings.lookupItem(api, item, onScreen = true) }
                    }
                    val m = Ratings.matching()
                    android.util.Log.d("RatingsMatch", "done · totals: ${m.byId} by id · ${m.byName} by name · ${m.notFound} not found · usage ${Ratings.usage()?.let { "${it.used} of ${it.limit}" }}")
                }
            }
        }
        val filter = android.content.IntentFilter("com.osama.xtreamtv.debug.RATINGS")
        if (android.os.Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, filter, android.content.Context.RECEIVER_EXPORTED)
        else registerReceiver(receiver, filter)
    }

    /**
     * Test builds (1.1E): what a series carries besides its name, year and poster, to find something
     * that matches it exactly. Logs field names and short values to "FieldsProbe"; links only as
     * "tmdb:" or "provider:" plus the file name, never an address.
     *   adb shell am broadcast -a com.osama.xtreamtv.debug.FIELDS --ei sample 12
     */
    private fun fieldsProbeForTests() {
        fun show(v: Any?): String {
            val s = v?.toString()?.trim() ?: return "null"
            if (s.startsWith("http")) {
                val host = s.substringAfter("://").substringBefore('/')
                val file = s.substringBefore('?').substringAfterLast('/')
                return (if ("tmdb.org" in host) "tmdb:" else if ("youtube" in host || "youtu.be" in host) "youtube:" else "provider:") + file.take(50)
            }
            if (s.startsWith("[") && s.contains("http")) return "[list of ${s.count { it == ',' } + 1} links, first " + show(Regex("https?://[^\"]+").find(s.replace("\\/", "/"))?.value) + "]"
            return s.replace("\n", " ").take(70)
        }
        fun dump(tag: String, o: org.json.JSONObject?) {
            o ?: return
            val parts = o.keys().asSequence().toList().map { k -> "$k=" + (o.optJSONObject(k)?.let { "{${it.keys().asSequence().toList().joinToString(",")}}" } ?: show(o.opt(k))) }
            android.util.Log.d("FieldsProbe", "  $tag: " + parts.joinToString(" | "))
        }
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(context: android.content.Context, intent: android.content.Intent) {
                val sample = intent.getIntExtra("sample", 12)
                val api = Session.api(context) ?: return
                kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                    if (intent.getStringExtra("type") == "MOVIE") {
                        val movies = runCatching { api.debugRaw("action" to "get_vod_streams") }.getOrNull() as? org.json.JSONArray ?: return@launch
                        val all = (0 until movies.length()).mapNotNull { movies.optJSONObject(it) }
                        val counts = java.util.TreeMap<String, Int>()
                        for (o in all) for (k in o.keys()) if (o.optString(k).let { it.isNotBlank() && it != "0" && it != "null" && it != "[]" }) counts[k] = (counts[k] ?: 0) + 1
                        android.util.Log.d("FieldsProbe", "MOVIE list ${all.size}, filled fields: $counts")
                        for (o in all.shuffled().take(sample)) {
                            android.util.Log.d("FieldsProbe", "== ${o.optString("name")}")
                            dump("list", o)
                            val info = runCatching { api.debugRaw("action" to "get_vod_info", "vod_id" to o.optString("stream_id")) }.getOrNull() as? org.json.JSONObject ?: continue
                            dump("info", info.optJSONObject("info"))
                            dump("movie_data", info.optJSONObject("movie_data"))
                        }
                        android.util.Log.d("FieldsProbe", "done")
                        return@launch
                    }
                    val raw = runCatching { api.debugRaw("action" to "get_series") }.getOrNull() as? org.json.JSONArray ?: return@launch
                    val list = (0 until raw.length()).mapNotNull { raw.optJSONObject(it) }
                    val arabic = list.filter { o -> o.optString("name").any { it in '\u0600'..'\u06FF' } }.shuffled().take(sample / 2)
                    val latin = list.filter { o -> o.optString("name").none { it in '\u0600'..'\u06FF' } }.shuffled().take(sample - sample / 2)
                    for (o in latin + arabic) {
                        android.util.Log.d("FieldsProbe", "== ${o.optString("name")}")
                        dump("list", o)
                        val info = runCatching { api.debugRaw("action" to "get_series_info", "series_id" to o.optString("series_id")) }.getOrNull() as? org.json.JSONObject ?: continue
                        android.util.Log.d("FieldsProbe", "  parts: ${info.keys().asSequence().toList()}")
                        dump("info", info.optJSONObject("info"))
                        // The first episode, and its own info.
                        val eps = info.opt("episodes")
                        val first = when (eps) {
                            is org.json.JSONObject -> eps.keys().asSequence().firstOrNull()?.let { eps.optJSONArray(it)?.optJSONObject(0) }
                            is org.json.JSONArray -> eps.optJSONArray(0)?.optJSONObject(0)
                            else -> null
                        }
                        dump("episode", first)
                        dump("episode.info", first?.optJSONObject("info"))
                        info.optJSONArray("seasons")?.optJSONObject(0)?.let { dump("season", it) }
                    }
                    android.util.Log.d("FieldsProbe", "done")
                }
            }
        }
        val filter = android.content.IntentFilter("com.osama.xtreamtv.debug.FIELDS")
        if (android.os.Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, filter, android.content.Context.RECEIVER_EXPORTED)
        else registerReceiver(receiver, filter)
    }

    private fun holdKeyForTests() {
        var resumed: java.lang.ref.WeakReference<android.app.Activity>? = null
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: android.app.Activity) { resumed = java.lang.ref.WeakReference(activity) }
            override fun onActivityCreated(activity: android.app.Activity, state: android.os.Bundle?) {}
            override fun onActivityStarted(activity: android.app.Activity) {}
            override fun onActivityPaused(activity: android.app.Activity) {}
            override fun onActivityStopped(activity: android.app.Activity) {}
            override fun onActivitySaveInstanceState(activity: android.app.Activity, state: android.os.Bundle) {}
            override fun onActivityDestroyed(activity: android.app.Activity) {}
        })
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(context: android.content.Context, intent: android.content.Intent) {
                val code = intent.getIntExtra("key", android.view.KeyEvent.KEYCODE_DPAD_DOWN)
                val ms = intent.getIntExtra("ms", 10_000).toLong()
                val handler = android.os.Handler(android.os.Looper.getMainLooper())
                val down = android.os.SystemClock.uptimeMillis()
                val direction = when (code) {
                    android.view.KeyEvent.KEYCODE_DPAD_UP -> android.view.View.FOCUS_UP
                    android.view.KeyEvent.KEYCODE_DPAD_DOWN -> android.view.View.FOCUS_DOWN
                    android.view.KeyEvent.KEYCODE_DPAD_LEFT -> android.view.View.FOCUS_LEFT
                    android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> android.view.View.FOCUS_RIGHT
                    else -> 0
                }
                var repeat = 0
                fun send(action: Int, count: Int) {
                    val activity = resumed?.get() ?: return
                    val now = android.os.SystemClock.uptimeMillis()
                    val event = android.view.KeyEvent(down, now, action, code, count, 0, android.view.KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, android.view.InputDevice.SOURCE_DPAD)
                    val used = activity.window.callback?.dispatchKeyEvent(event) == true
                    // A real key goes on to Android's own step when the screen didn't use it: the
                    // arrow moves the highlight. Handing keys to the screen skips that step, so do it
                    // here (without it, rows that leave the moving to Android, like episodes, stayed put).
                    if (!used && action == android.view.KeyEvent.ACTION_DOWN && direction != 0) {
                        activity.currentFocus?.let { it.focusSearch(direction)?.requestFocus(direction) }
                    }
                }
                send(android.view.KeyEvent.ACTION_DOWN, 0)
                val step = object : Runnable {
                    override fun run() {
                        if (android.os.SystemClock.uptimeMillis() - down >= ms) {
                            send(android.view.KeyEvent.ACTION_UP, 0)
                            return
                        }
                        send(android.view.KeyEvent.ACTION_DOWN, ++repeat)
                        handler.postDelayed(this, 50)
                    }
                }
                handler.postDelayed(step, 400)
            }
        }
        val filter = android.content.IntentFilter("com.osama.xtreamtv.debug.HOLD")
        if (android.os.Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, filter, android.content.Context.RECEIVER_EXPORTED)
        else registerReceiver(receiver, filter)
    }

    /**
     * Debug builds: once a second, how many frames were drawn and how many were late (over 33 ms, so
     * a visible stutter on a 60 Hz TV), for the scrolling measurements (scroll_perf.py).
     */
    private fun frameStats() {
        val choreographer = android.view.Choreographer.getInstance()
        var last = 0L
        var frames = 0
        var late = 0
        var worst = 0L
        var windowStart = 0L
        val gaps = ArrayList<Long>()
        choreographer.postFrameCallback(object : android.view.Choreographer.FrameCallback {
            override fun doFrame(now: Long) {
                if (last != 0L) {
                    val gap = (now - last) / 1_000_000
                    // Over 1 s means nothing was changing on screen: not a frame of scrolling.
                    if (gap < 1000) {
                        frames++
                        gaps += gap
                        if (gap > 33) late++
                        if (gap > worst) worst = gap
                    }
                }
                last = now
                if (windowStart == 0L) windowStart = now
                if (now - windowStart >= 1_000_000_000L) {
                    if (frames > 0) android.util.Log.d("FrameStat", "FrameStat frames=$frames late=$late worst=$worst gaps=${gaps.joinToString(",")}")
                    frames = 0
                    late = 0
                    worst = 0
                    gaps.clear()
                    windowStart = now
                }
                choreographer.postFrameCallback(this)
            }
        })
    }

    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        // Posters without transparency decode at half the memory (no visible difference on a TV):
        // faster to decode and more of them fit in memory while scrolling. Logos keep transparency.
        .allowRgb565(true)
        // The shared connection pool (Http, fd18): pictures reuse the connections TMDB's and the
        // provider's picture servers already have open. No user agent is added (as before).
        .okHttpClient { Http.client }
        .eventListener(object : coil.EventListener {
            // Debug builds: how long each picture takes, for the scrolling measurements (scroll_perf.py).
            private val started = java.util.Collections.synchronizedMap(java.util.WeakHashMap<coil.request.ImageRequest, Long>())
            override fun onStart(request: coil.request.ImageRequest) {
                if (BuildConfig.DEBUG) started[request] = android.os.SystemClock.elapsedRealtime()
            }
            override fun onSuccess(request: coil.request.ImageRequest, result: coil.request.SuccessResult) {
                // Test builds: how big each decoded picture is (memory hunt, 2 Dec); its kind, never its address.
                if (BuildConfig.GLINT_TEST) (result.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap?.let { b ->
                    val d = request.data.toString()
                    val kind = (if ("image.tmdb.org" in d) "tmdb " + d.substringBeforeLast('/').substringAfterLast('/') else "other") + (if (d.endsWith(".png")) " png" else if (d.endsWith(".svg")) " svg" else "")
                    android.util.Log.i("GlintPic", "${b.width}x${b.height} ${b.allocationByteCount / 1024} KB $kind ${result.dataSource}")
                }
                if (!BuildConfig.DEBUG) return
                val t = started.remove(request) ?: return
                android.util.Log.d("ImageTime", "ImageTime ${android.os.SystemClock.elapsedRealtime() - t} ms ${result.dataSource}")
            }
            override fun onError(request: coil.request.ImageRequest, result: coil.request.ErrorResult) = Diag.posterFailed(request.data, result.throwable)
        })
        // Pictures kept ready in memory: at most 36 MB (Coil's own choice was 48 MB here). The TV has
        // little memory to spare; a poster not in memory comes back from storage in a moment.
        .memoryCache { coil.memory.MemoryCache.Builder(this).maxSizeBytes(36 * 1024 * 1024).build() }
        .diskCache {
            DiskCache.Builder()
                .directory(cacheDir.resolve("image_cache"))
                .maxSizeBytes(posterStorageBytes())
                .build()
        }
        .build()

    /**
     * Posters kept on the device between sessions: up to 250 MB, but never more than a tenth of
     * the free space (TVs often have little storage) and never less than 60 MB.
     */
    private fun posterStorageBytes(): Long {
        val mb = 1024L * 1024
        val free = runCatching { cacheDir.usableSpace }.getOrDefault(0L)
        // Little room above what Android keeps for itself (owner's TV, 17 Dec: 218 MB free, 210 kept): half the least.
        val reserve = runCatching { StorageUse.reserveBytes(this) }.getOrDefault(0L)
        if (TempFiles.tight(free / mb, reserve / mb)) return 30 * mb
        if (FamilySwitches.on(FamilySwitches.LIGHT)) return 60 * mb   // asked for on the family dashboard
        return (free / 10).coerceIn(60 * mb, 250 * mb)
    }
}
