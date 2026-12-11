package com.osama.xtreamtv

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import coil.load
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The Glint person page (approved drawing tp-person.png, 20 Nov): OK on a cast or crew card of a
 * title page opens it. The picture of the title they came from, darker; their round photo, name,
 * chips (known for, titles in your playlist, born) and a short bio; tabs only for the kinds they
 * have; a row of THEIR titles that are in the playlist (matched through the library, as the title
 * page matches), Home's poster size; OK on a card opens that title's page.
 *
 * Data: TMDB's person details and credits, kept in the library ([RatingsDb.personPage], rules in
 * [PersonPage]); the TMDB key is the app's own ([Tmdb.key]). A page you go into: the page bar and a
 * trail, INFO opens the quick menu, Back returns to the title page (the highlight stays on the card).
 */
class GlintPersonActivity : AppCompatActivity() {

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(Look.wrap(newBase))

    companion object {
        private const val EXTRA_NAME = "person"
        private const val EXTRA_PHOTO = "photo"
        private const val EXTRA_FROM_TYPE = "from_type"
        private const val EXTRA_FROM_ID = "from_id"
        private const val EXTRA_FROM_NAME = "from_name"
        private const val EXTRA_FROM_IMAGE = "from_image"
        private const val EXTRA_FROM_RATING_ID = "from_rating_id"
        private const val EXTRA_FROM_YEAR = "from_year"

        /** [photo]: the card's photo address, to tell apart people with the same name. [from]: the title they came from. */
        fun intent(context: Context, name: String, photo: String? = null, from: StreamItem? = null): Intent =
            Intent(context, GlintPersonActivity::class.java)
                .putExtra(EXTRA_NAME, name)
                .putExtra(EXTRA_PHOTO, photo)
                .apply {
                    if (from != null) {
                        putExtra(EXTRA_FROM_TYPE, from.type.name)
                        putExtra(EXTRA_FROM_ID, from.id)
                        putExtra(EXTRA_FROM_NAME, from.name)
                        putExtra(EXTRA_FROM_IMAGE, from.image)
                        putExtra(EXTRA_FROM_RATING_ID, from.ratingId)
                        putExtra(EXTRA_FROM_YEAR, from.year)
                    }
                }
    }

    private lateinit var api: XtreamApi
    private lateinit var prefs: Prefs
    private lateinit var name: String
    private var cardPhoto: String? = null
    private var from: StreamItem? = null

    private lateinit var clock: TextView
    private lateinit var tabs: LinearLayout
    private lateinit var row: RecyclerView
    private lateinit var note: TextView
    private lateinit var adapter: ItemAdapter

    /** Their titles in the playlist (one card per title), with what they were in each. */
    private var shown: List<Pair<StreamItem, PersonPage.Credit>> = emptyList()
    /** The chosen tab: null is All, true Series, false Movies. */
    private var tab: Boolean? = null
    private val parts = HashMap<String, String>()

    private val tick = object : Runnable {
        override fun run() {
            clock.text = GlintTopBar.clockText(this@GlintPersonActivity)
            clock.postDelayed(this, 20_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        api = Session.api(this) ?: return goToLogin()
        prefs = Prefs(this)
        name = intent.getStringExtra(EXTRA_NAME)?.takeIf { it.isNotBlank() } ?: return finish()
        // Search hands over the library's own form ("/x.jpg"); title pages a full address (review 10 Dec: no photo from Search).
        cardPhoto = TitleRows.personPhoto(intent.getStringExtra(EXTRA_PHOTO))
        from = intent.getStringExtra(EXTRA_FROM_ID)?.let { id ->
            StreamItem(
                type = if (intent.getStringExtra(EXTRA_FROM_TYPE) == ContentType.SERIES.name) ContentType.SERIES else ContentType.MOVIE,
                id = id,
                name = intent.getStringExtra(EXTRA_FROM_NAME) ?: "",
                image = intent.getStringExtra(EXTRA_FROM_IMAGE),
                categoryId = null,
                ext = null,
                num = null,
                rating = null,
                year = intent.getStringExtra(EXTRA_FROM_YEAR),
                ratingId = intent.getStringExtra(EXTRA_FROM_RATING_ID),
            )
        }
        Appearance.apply(this)
        setContentView(R.layout.activity_person_glint)
        clock = findViewById(R.id.clock)
        tabs = findViewById(R.id.person_tabs)
        row = findViewById(R.id.person_row)
        note = findViewById(R.id.person_note)

        findViewById<TextView>(R.id.person_trail).text = "‎" + PersonPage.trail(from?.let { TitleArt.name(it) }) + "‎"
        findViewById<TextView>(R.id.person_name).also { ArabicLines.follow(it) }.text = name
        findViewById<TextView>(R.id.person_initials).text = TitleRows.initials(name)
        showPhoto(cardPhoto)
        // The picture of the title they came from, at once when it is known.
        from?.let { f -> TitleArt.knownArt(this, f)?.backdropUrl?.let { showArt(it) } }

        adapter = ItemAdapter(
            grid = true,
            onClick = { _, s -> open(s) },
            onLongClick = null,
            layout = R.layout.item_g_poster_credit,
            onBindExtra = { vh, s ->
                vh.subtitle.ellipsize = android.text.TextUtils.TruncateAt.END
                vh.subtitle.text = parts["${s.type.name}:${s.id}"].orEmpty()
                vh.subtitle.visibility = View.VISIBLE
            },
        )
        row.layoutManager = RowLayoutManager(this)
        row.adapter = adapter
        row.visibility = View.VISIBLE
        FocusGlide(this)

        // While their titles are looked for: the row's own loading shapes.
        row.background = SkeletonRowDrawable(resources.displayMetrics.density, 6f, 112f, 168f, 124f, 16f, 12f)
        row.minimumHeight = (200 * resources.displayMetrics.density).toInt()
        load()
    }

    override fun onResume() {
        super.onResume()
        tick.run()
    }

    override fun onPause() {
        super.onPause()
        clock.removeCallbacks(tick)
    }

    private fun showPhoto(url: String?) {
        val photo = findViewById<ImageView>(R.id.person_photo)
        val initials = findViewById<TextView>(R.id.person_initials)
        if (url == null) return
        photo.visibility = View.VISIBLE
        photo.load(url) {
            crossfade(true)
            transformations(FaceCircle())
            listener(
                onSuccess = { _, _ -> initials.visibility = View.INVISIBLE },
                onError = { _, _ -> photo.visibility = View.GONE; initials.visibility = View.VISIBLE },
            )
        }
    }

    private var artShown = false

    private fun showArt(url: String) {
        if (artShown) return
        artShown = true
        findViewById<ImageView>(R.id.person_art).load(url) { crossfade(true) }
    }

    /** The loading shapes go; with nothing to show, one shape says why (null: there are titles). */
    private fun showState(box: LinearLayout?) {
        row.background = null
        row.minimumHeight = 0
        row.visibility = if (box == null) View.VISIBLE else View.GONE
        val parent = note.parent as ViewGroup
        parent.findViewWithTag<View>("state")?.let { parent.removeView(it) }
        if (box == null) return
        box.tag = "state"
        parent.addView(box, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = (24 * resources.displayMetrics.density).toInt()
            // The middle of the screen: the same room on both sides.
            var left = parent.paddingLeft; var v: View? = parent
            while (v != null && v.parent is ViewGroup && v.id != R.id.person_scroll) { left += v.left; v = v.parent as? View }
            marginEnd = (left - parent.paddingRight).coerceAtLeast(0)
        })
        GlintState.firstPill(box)?.let { it.post { if (currentFocus == null) it.requestFocus() } }
    }

    /** The person (kept, else asked), then their titles in the playlist. */
    private fun load() {
        lifecycleScope.launch {
            // The title's picture when it was not known yet (asked once, kept by TitleArt).
            from?.let { f -> if (!artShown) launch { runCatching { TitleArt.art(this@GlintPersonActivity, f) }.getOrNull()?.backdropUrl?.let { showArt(it) } } }
            val person = person()
            if (person == null) {
                showChips(null, null)
                showState(if (Tmdb.hasKey) GlintState.problem(this@GlintPersonActivity, "TMDB can't be asked now", "Try again in a moment.") { recreate() }
                    else GlintState.box(this@GlintPersonActivity, R.drawable.ic_g_key, "No TMDB key on this TV", "Add one in Settings to see their titles."))
                return@launch
            }
            if (cardPhoto == null) showPhoto(Tmdb.photoUrl(person.photo))
            if (from == null) PersonPage.bestKnownBackdrop(person)?.let { Tmdb.backdropUrl(it) }?.let { showArt(it) }
            PersonPage.shortBio(person.bio)?.let { bio ->
                findViewById<TextView>(R.id.person_bio).apply { ArabicLines.follow(this); text = bio; visibility = View.VISIBLE }
            }
            showChips(person, null)
            launch { showAwards(person) }
            val found = withContext(Dispatchers.Default) { runCatching { titles(person) }.getOrDefault(emptyList()) }
            shown = found
            for ((s, c) in found) parts["${s.type.name}:${s.id}"] = PersonPage.cardLine(c)
            showChips(person, found.size)
            buildTabs()
            show()
            showState(if (found.isEmpty()) GlintState.box(this@GlintPersonActivity, R.drawable.ic_g_movies, "Nothing in your playlist", "None of their titles is in your playlist.") else null)
            // The highlight opens on the first card (drawing, note 6).
            // Once the cards are laid out (the first card is not there yet right after the list is given).
            row.post { row.post { row.layoutManager?.findViewByPosition(0)?.requestFocus() ?: tabs.getChildAt(0)?.requestFocus() } }
        }
    }

    /** "Won 2 Oscars  ·  3 Golden Globes" under the name, in the title page's champagne ([PersonAwards]). */
    private suspend fun showAwards(person: PersonPage.Person) {
        val line = withContext(Dispatchers.IO) {
            PersonAwards.kept(this@GlintPersonActivity, person.id)
                ?: person.wikidata?.let { q -> runCatching { PersonAwards.fetch(this@GlintPersonActivity, person.id, q) }.getOrNull() }
        }
        if (line.isNullOrEmpty()) return
        findViewById<TextView>(R.id.person_awards).apply { text = line; visibility = View.VISIBLE }
    }

    /** The person: the library's when fresh, else one question to TMDB (kept in the library), else the old one kept. */
    private suspend fun person(): PersonPage.Person? {
        val kept = withContext(Dispatchers.IO) { runCatching { Ratings.db.personPage(name) }.getOrNull() }?.let { PersonPage.fromJson(it.first) }
        // The page kept under this name is this person's only when the card's photo is theirs (two
        // people can share a name: code review, 21 Nov); with no photo to compare, the name decides.
        fun file(p: String?) = p?.substringBefore('?')?.substringAfterLast('/')?.takeIf { it.isNotEmpty() }
        val same = kept == null || cardPhoto == null || kept.photo == null || file(cardPhoto) == file(kept.photo)
        if (kept != null && same && PersonPage.fresh(kept, System.currentTimeMillis())) return kept
        val body = try {
            Jobs.run("tmdb person", Jobs.Priority.ON_SCREEN, Jobs.Service.TMDB) {
                withContext(Dispatchers.IO) { Tmdb.personPage(name, cardPhoto) }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        } ?: return kept.takeIf { same }
        val now = System.currentTimeMillis()
        val found = (if (body.isEmpty()) null else PersonPage.parse(body, now)) ?: return kept.takeIf { same }
        withContext(Dispatchers.IO) {
            runCatching { Ratings.db.putPersonPage(name, PersonPage.toJson(found), now, found.photo, PersonPage.works(found)) }
        }
        return found
    }

    /**
     * Their titles in the playlist, best known first: the library's matches of the playlist to TMDB,
     * and the provider's own TMDB numbers for titles the library hasn't matched yet. Copies of one
     * title are one card.
     */
    private suspend fun titles(person: PersonPage.Person): List<Pair<StreamItem, PersonPage.Credit>> {
        val pl = prefs.activeId ?: return emptyList()
        val byRef = person.credits.associateBy { it.ref }
        val matched = runCatching { Ratings.db.titlesOfRefs(pl, byRef.keys) }.getOrDefault(emptyMap())
        val list = ArrayList<StreamItem>()
        val refOf = HashMap<String, String>()
        for (type in listOf(ContentType.MOVIE, ContentType.SERIES)) {
            val kind = if (type == ContentType.MOVIE) "movie" else "show"
            if (byRef.keys.none { it.startsWith("tmdb/$kind/") }) continue
            val source = runCatching { Session.all(api, type) }.getOrDefault(emptyList())
            for (s in source) {
                val key = "${type.name}:${s.id}"
                val ref = matched[key]
                    ?: s.tmdb?.trim()?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) && it != "0" }?.let { "tmdb/$kind/$it" }?.takeIf { it in byRef }
                    ?: continue
                refOf[key] = ref
                list.add(s)
            }
        }
        val one = Versions.group(list, { s -> refOf["${s.type.name}:${s.id}"] }, Versions.learned(this))
        val itemOf = HashMap<String, StreamItem>()
        for (s in one) refOf["${s.type.name}:${s.id}"]?.let { if (it !in itemOf) itemOf[it] = s }
        return PersonPage.inPlaylist(person, itemOf.keys).mapNotNull { c -> itemOf[c.ref]?.let { it to c } }
    }

    /** Known for, titles in your playlist (once counted), born; died when TMDB says so. */
    private fun showChips(person: PersonPage.Person?, count: Int?) {
        val box = findViewById<ViewGroup>(R.id.person_chips)
        box.removeAllViews()
        val flow = FlowRow(this)
        val gap = (8 * resources.displayMetrics.density).toInt()
        fun add(text: String?, bright: Boolean = false) {
            if (text.isNullOrBlank()) return
            flow.addView(Glint.chip(this, text, bright = bright), ViewGroup.MarginLayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = gap; bottomMargin = gap })
        }
        if (person != null) add(PersonPage.knownFor(person), bright = true)
        if (count != null) add(PersonPage.countLine(count))
        if (person != null) { add(PersonPage.born(person)); add(PersonPage.died(person)) }
        box.addView(flow, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    /** All / Movies / Series with counts: only the kinds they have ([PersonPage.tabs]). */
    private fun buildTabs() {
        tabs.removeAllViews()
        val series = shown.count { it.first.type == ContentType.SERIES }
        val list = PersonPage.tabs(shown.size - series, series)
        tab = list.firstOrNull()?.series
        val inflater = LayoutInflater.from(this)
        for (t in list) {
            val chip = inflater.inflate(R.layout.item_g_category_chip, tabs, false)
            chip.findViewById<TextView>(R.id.title).text = t.label
            chip.findViewById<TextView>(R.id.subtitle).text = t.count.toString()
            chip.isActivated = t.series == tab
            chip.setOnClickListener {
                if (tab == t.series) return@setOnClickListener
                tab = t.series
                for (i in 0 until tabs.childCount) tabs.getChildAt(i).isActivated = tabs.getChildAt(i) === chip
                show()
            }
            tabs.addView(chip)
        }
    }

    private fun show() {
        val items = shown.filter { (s, _) -> tab == null || (s.type == ContentType.SERIES) == tab }.map { it.first }
        adapter.favorites = prefs.favoriteIds(ContentType.MOVIE) + prefs.favoriteIds(ContentType.SERIES)
        adapter.submit(items)
        row.scrollToPosition(0)
    }

    /** That title's page; its trail is this person's name. */
    private fun open(s: StreamItem) {
        startActivity(if (TitleActivity.handles(s)) TitleActivity.intent(this, s, name) else TitlePages.intent(this, s))
    }

    // ---- Keys ----

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) when (event.keyCode) {
            // INFO opens the quick menu (search, settings and the rest): pages you go into have no top bar.
            KeyEvent.KEYCODE_INFO, KeyEvent.KEYCODE_MENU -> { QuickMenu.of(this)?.toggle(); return true }
            // Up from the row: the chosen tab.
            KeyEvent.KEYCODE_DPAD_UP -> if (currentFocus?.parent === row) {
                (0 until tabs.childCount).map { tabs.getChildAt(it) }.let { all -> all.firstOrNull { it.isActivated } ?: all.firstOrNull() }?.let { it.requestFocus(); return true }
            }
            // Down from the tabs: the row's first card on screen.
            KeyEvent.KEYCODE_DPAD_DOWN -> if (currentFocus?.parent === tabs) {
                val lm = row.layoutManager as? androidx.recyclerview.widget.LinearLayoutManager
                val first = lm?.findFirstCompletelyVisibleItemPosition()?.takeIf { it >= 0 } ?: 0
                row.layoutManager?.findViewByPosition(first)?.let { it.requestFocus(); return true }
            }
        }
        return super.dispatchKeyEvent(event)
    }
}
