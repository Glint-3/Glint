package com.osama.xtreamtv

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import coil.load

/**
 * The cards of a title page's rows that are not posters (approved 18 Nov, concept rule 3): wide
 * 16:9 cards (trailers and extras; later episodes) and round person cards (Cast & crew). Posters
 * use the same [ItemAdapter] as Home and Movies.
 */
object TitleRows {

    class Wide(val title: String, val subtitle: String?, val picture: String?, val key: String)

    class Person(val name: String, val role: String, val photo: String? = null)

    /** A row of wide cards; OK gives the card to [onClick]. */
    class WideAdapter(
        private val cards: List<Wide>,
        /** A word instead of the card's second line ("Playing", "Next"), or null. */
        var mark: (Int) -> String? = { null },
        private val onClick: (Wide) -> Unit,
    ) : RecyclerView.Adapter<WideAdapter.VH>() {
        class VH(v: View) : RecyclerView.ViewHolder(v) {
            val image: ImageView = v.findViewById(R.id.image)
            val title: TextView = v.findViewById<TextView>(R.id.title).also { ArabicLines.follow(it) }
            val subtitle: TextView = v.findViewById(R.id.subtitle)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_g_wide, parent, false).also { it.onFocusChangeListener = scaleOnFocus; roundPicture(it) })

        override fun getItemCount() = cards.size

        override fun onBindViewHolder(h: VH, position: Int) {
            val c = cards[position]
            h.title.text = c.title
            // "Playing" / "Next" sit on the picture, as drawn; the second line stays the video's kind.
            val word = mark(position)
            h.itemView.findViewById<TextView>(R.id.wide_mark).apply { text = word.orEmpty(); visibility = if (word == null) View.GONE else View.VISIBLE }
            h.subtitle.text = c.subtitle.orEmpty()
            h.subtitle.visibility = if (c.subtitle.isNullOrEmpty()) View.GONE else View.VISIBLE
            h.image.load(c.picture) { crossfade(true) }
            h.itemView.setOnClickListener { onClick(c) }
        }
    }

    /** A row of people; OK gives the person to [onClick]. With no photo: their initials (answer 9). */
    class PersonAdapter(private val people: List<Person>, private val onClick: (Person) -> Unit) : RecyclerView.Adapter<PersonAdapter.VH>() {
        class VH(v: View) : RecyclerView.ViewHolder(v) {
            val image: ImageView = v.findViewById(R.id.image)
            val initials: TextView = v.findViewById(R.id.person_initials)
            val title: TextView = v.findViewById<TextView>(R.id.title).also { ArabicLines.follow(it) }
            val subtitle: TextView = v.findViewById(R.id.subtitle)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_g_person, parent, false).also { it.onFocusChangeListener = scaleOnFocus })

        override fun getItemCount() = people.size

        override fun onBindViewHolder(h: VH, position: Int) {
            val p = people[position]
            h.title.text = p.name
            h.subtitle.text = p.role
            h.subtitle.visibility = if (p.role.isEmpty()) View.INVISIBLE else View.VISIBLE
            h.initials.text = initials(p.name)
            // A reused circle may have hidden its initials for the last person's photo (TV, 4 Dec: an empty circle, and
            // one with nothing at all, while a photo was slow or missing): they show again until this photo is in.
            h.initials.visibility = View.VISIBLE
            // The photo TMDB has for them (kept in the library), round; the initials show until it comes, or when there is none.
            if (p.photo != null) {
                // The initials make way once the photo is in (they showed through it).
                h.image.visibility = View.VISIBLE
                h.image.load(p.photo) {
                    crossfade(true)
                    transformations(FaceCircle())
                    listener(
                        onSuccess = { _, _ -> h.initials.visibility = View.INVISIBLE },
                        onError = { _, _ -> h.image.visibility = View.GONE; h.initials.visibility = View.VISIBLE },
                    )
                }
            } else {
                h.image.setImageDrawable(null)
                h.image.visibility = View.GONE
                h.initials.visibility = View.VISIBLE
            }
            h.itemView.setOnClickListener { onClick(p) }
        }
    }

    /** "Tom Hanks" -> "TH"; one word -> its first letter. */
    fun initials(name: String): String = name.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        .let { w -> if (w.size >= 2) "${w.first().first()}${w.last().first()}" else w.firstOrNull()?.take(1).orEmpty() }.uppercase()

    /** A person's photo path from TMDB as a picture address (small: 185 wide). */
    fun personPhoto(path: String?): String? = path?.takeIf { it.startsWith("/") }?.let { "https://image.tmdb.org/t/p/w185$it" } ?: path?.takeIf { it.startsWith("http") }

    /**
     * The videos a title page shows (a big streaming app shows about a dozen, not 45): official
     * trailers first, then teasers, featurettes, behind the scenes, clips; one per name; at most [max].
     */
    fun pickVideos(videos: List<TitleExtras.Video>, max: Int = 12): List<TitleExtras.Video> {
        val order = listOf(TitleExtras.Kind.TRAILER, TitleExtras.Kind.TEASER, TitleExtras.Kind.FEATURETTE, TitleExtras.Kind.BEHIND, TitleExtras.Kind.CLIP, TitleExtras.Kind.OTHER)
        // Among trailers: "Official Trailer" and numbered ones before a bare "Trailer" (20 Nov: a bare
        // "Trailer" was an upright YouTube short).
        fun nameRank(v: TitleExtras.Video): Int {
            val n = v.name.lowercase()
            return when { "official" in n -> 0; Regex("\\d").containsMatchIn(n) -> 1; n.trim() == "trailer" -> 3; else -> 2 }
        }
        return videos.sortedWith(compareBy<TitleExtras.Video>({ order.indexOf(it.kind) }, { if (it.official) 0 else 1 }, { nameRank(it) }))
            .distinctBy { it.name.trim().lowercase() }
            .take(max)
    }

    /** A thin line in a row between the last director and the first of the cast (approved 18 Nov). */
    class AfterDirectors(private val count: () -> Int, private val color: Int, private val density: Float) : RecyclerView.ItemDecoration() {
        private val paint = android.graphics.Paint().apply { this.color = this@AfterDirectors.color; strokeWidth = density }
        override fun getItemOffsets(out: android.graphics.Rect, view: View, parent: RecyclerView, state: RecyclerView.State) {
            val pos = parent.getChildAdapterPosition(view)
            if (pos == count() && pos > 0) out.left = (16 * density).toInt()
        }
        override fun onDraw(c: android.graphics.Canvas, parent: RecyclerView, state: RecyclerView.State) {
            for (i in 0 until parent.childCount) {
                val v = parent.getChildAt(i)
                if (parent.getChildAdapterPosition(v) != count() || count() == 0) continue
                val x = v.left - 10 * density
                c.drawLine(x, v.top + 24 * density, x, v.top + 104 * density, paint)
            }
        }
    }

    /**
     * The awards line in the drawing's style: "Won 1 Oscar · Visual Effects" from MDBList's
     * "Won: Best Achievement in Visual Effects (Oscars, 2015)"; "Won 3 Oscars" kept as it is.
     */
    fun awardsLine(awards: String?): String? {
        val a = awards?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        // A nomination alone is not an award (owner's review, 21 Nov: one style for all).
        if (!Regex("(?i)\\bwon\\b").containsMatchIn(a)) return null
        fun prizeOf(t: String): String? = t.lowercase().let {
            when { "oscar" in it || "academy" in it -> "Oscar"; "emmy" in it -> "Emmy"; "golden globe" in it -> "Golden Globe"; "bafta" in it -> "BAFTA"; else -> null }
        }
        val wins = Regex("(?i)won:").findAll(a).count().coerceAtLeast(1)
        // "Won: Best Achievement in Visual Effects (Oscars, 2015)"
        Regex("(?i)^won:\\s*(?:best\\s+)?(?:achievement\\s+in\\s+)?(.+?)\\s*\\(([^)]*)\\)").find(a)?.let { m ->
            val prize = prizeOf(m.groupValues[2]) ?: return@let
            if (wins > 1) return "Won $wins ${prize}s"
            val what = m.groupValues[1]
                .replace(Regex("(?i)^television series\\s*-\\s*(.+)$"), "$1 Series")
                .replace(Regex("(?i)^motion picture\\s*-\\s*"), "")
                .replace(Regex("(?i)^mini-?series or television film$"), "Limited Series")
                .replaceFirstChar { it.uppercase() }
            return if (what.length <= 28) "Won 1 $prize  \u00b7  $what" else "Won 1 $prize"
        }
        // "Won: BAFTA, 2013", "Won 3 Oscars. Another 12 wins"
        Regex("(?i)^won:?\\s*(\\d+)?\\s*([a-z ]+?)s?\\s*(,|\\.|$)").find(a)?.let { m ->
            val prize = prizeOf(m.groupValues[2]) ?: return@let
            val n = m.groupValues[1].toIntOrNull() ?: wins
            return if (n == 1) "Won 1 $prize" else "Won $n ${prize}s"
        }
        return null
    }

    /** The award pill's words: "Winner of 2 Oscars", "Oscar · Best Visual Effects", "BAFTA winner"; null without a win. */
    fun awardPill(awards: String?): String? {
        val line = awardsLine(awards) ?: return null
        val m = Regex("^Won (\\d+) (.+?)(?:  \u00b7  (.+))?$").find(line) ?: return null
        val (n, prize, what) = m.destructured
        return when {
            n != "1" -> "Winner of $n $prize"
            what.isEmpty() -> "$prize winner"
            else -> "$prize  \u00b7  " + (if (Regex("(?i)\\bbest\\b").containsMatchIn(awards.orEmpty()) && !what.startsWith("Best", true)) "Best " else "") + what
        }
    }

    /** The character under an actor, said short: "Tyrion 'The Halfman' Lannister / ..." -> "Tyrion Lannister". */
    fun characterShort(character: String?): String {
        val c = character?.substringBefore(" / ")?.trim().orEmpty()
        return c.replace(Regex("\\s*['\"\u2018\u201c][^'\"\u2019\u201d]+['\"\u2019\u201d]"), "").replace(Regex("\\s{2,}"), " ").trim()
    }

    private val NOT_PLAIN = Regex("[^a-z0-9]+")

    /** A name for comparing: lower case, letters and digits only ("" for a name with no Latin letters). */
    fun plainName(name: String): String = name.lowercase().replace(NOT_PLAIN, " ").trim()

    /**
     * Among playlist titles of one plain name (their years, null when not said), the one that is the
     * film of [year]: the year within one; with no year said by any of them, the first (nothing tells
     * them apart). -1 for none: a remake of another year never stands in (code review, 21 Nov).
     */
    fun nameMatch(years: List<Int?>, year: Int): Int {
        val byYear = years.indexOfFirst { it != null && year > 0 && kotlin.math.abs(it - year) <= 1 }
        if (byYear >= 0) return byYear
        return if (years.isNotEmpty() && years.all { it == null }) 0 else -1
    }

    /** A wide card's picture gets the posters' round corners (it was square: owner's review, 21 Nov). */
    fun roundPicture(card: View) {
        val frame = (card as? ViewGroup)?.getChildAt(0) as? ViewGroup ?: return
        val inner = frame.getChildAt(0) ?: return
        val r = card.resources.getDimension(R.dimen.g_corner_card)
        inner.outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(v: View, o: android.graphics.Outline) = o.setRoundRect(0, 0, v.width, v.height, r)
        }
        inner.clipToOutline = true
    }

    /** A YouTube video's still picture (the medium one: light on the TV). */
    fun youtubePicture(key: String) = "https://img.youtube.com/vi/$key/mqdefault.jpg"
}
