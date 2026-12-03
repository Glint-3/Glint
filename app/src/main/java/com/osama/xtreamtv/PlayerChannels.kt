package com.osama.xtreamtv

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.lifecycle.LifecycleCoroutineScope
import androidx.recyclerview.widget.RecyclerView
import coil.load
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * The "Channels" list over the live player (Live TV step, approved 26 Nov answer 8): the list the channel was
 * opened from, each line as on the Live TV page (owner, 27 Nov): logo with its number, the name, what is on now
 * with a thin line of how far it has gone. The channel playing says so. OK plays a line; Back closes.
 *
 * Programmes come from the one guide store; a line whose guide is stale asks the server's short guide, a few at
 * a time, only when it shows.
 */
class PlayerChannels(
    private val activity: android.app.Activity,
    private val scope: LifecycleCoroutineScope,
    private val api: XtreamApi,
    private val pick: (Int) -> Unit,
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    var items: List<StreamItem> = emptyList()
        private set
    var playing = -1
        private set

    private val store by lazy { GuideStore.get(activity) }
    private val guideIds = HashMap<String, String>()
    private val nowOf = HashMap<String, Guide.Programme?>()
    private val asking = HashSet<String>()
    private val askers = Semaphore(3)
    /** The guide ids of the lines on screen: a line scrolled past is not asked for (review 27 Nov). */
    private val onScreen = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        val at = holder.bindingAdapterPosition
        items.getOrNull(at)?.let { guideIds[it.id] }?.let { onScreen.remove(it) }
    }

    init { setHasStableIds(true) }

    private var list: RecyclerView? = null
    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) { list = recyclerView }
    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) { list = null }

    fun submit(list: List<StreamItem>, playingAt: Int) {
        items = list
        playing = playingAt
        notifyDataSetChanged()
    }

    override fun getItemCount() = items.size
    override fun getItemId(position: Int) = items[position].id.hashCode().toLong()

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_g_live_channel, parent, false)
        v.setTag(R.id.focus_fx, true)
        return object : RecyclerView.ViewHolder(v) {}
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val item = items[position]
        val v = holder.itemView
        v.findViewById<TextView>(R.id.live_num).apply { text = item.num.orEmpty(); visibility = if (item.num.isNullOrBlank()) View.GONE else View.VISIBLE }
        val name = LiveOverlay.displayName(item.name)
        v.findViewById<TextView>(R.id.live_name).text = if (position == playing) {
            android.text.SpannableStringBuilder(name).apply {
                append("   ")
                val at = length
                append("Playing")
                setSpan(android.text.style.ForegroundColorSpan(0xFFFF6B6F.toInt()), at, length, 0)
                setSpan(android.text.style.RelativeSizeSpan(0.85f), at, length, 0)
            }
        } else name
        bindLogo(v.findViewById(R.id.live_logo), v.findViewById(R.id.live_letter), item, name)
        v.setOnClickListener { holder.bindingAdapterPosition.takeIf { it >= 0 }?.let(pick) }
        val gid = guideIds.getOrPut(item.id) { Channels.group(listOf(Channels.source(item))) { _, _ -> true }.firstOrNull()?.guideId ?: "id:${item.id}" }
        onScreen += gid
        // An answer whose programme has ended is asked again (review 27 Nov: hours later it still showed).
        val known = nowOf[gid]
        if (nowOf.containsKey(gid) && (known == null || known.end > Guide.now())) showNow(v, known) else { nowOf.remove(gid); showNow(v, null); ask(gid, item) }
    }

    private fun showNow(v: View, now: Guide.Programme?) {
        val box = v.findViewById<View>(R.id.live_now).parent as View
        if (now == null) { box.visibility = View.GONE; return }
        box.visibility = View.VISIBLE
        v.findViewById<TextView>(R.id.live_now).text = ProgrammeTitle.name(now.title)
        val bar = v.findViewById<View>(R.id.live_bar)
        val fill = v.findViewById<View>(R.id.live_bar_fill)
        val frac = if (now.end > now.start) ((Guide.now() - now.start).toFloat() / (now.end - now.start)).coerceIn(0f, 1f) else 0f
        bar.post { fill.layoutParams.width = (bar.width * frac).toInt(); fill.requestLayout() }
    }

    private fun ask(gid: String, item: StreamItem) {
        if (!asking.add(gid)) return
        scope.launch {
            val now = withContext(Dispatchers.IO) {
                runCatching {
                    if (!GuideSources.owns(activity, gid) && store.needsFetch(gid, 1)) askers.withPermit {
                        if (gid !in onScreen) return@withPermit
                        val got = runCatching { api.shortEpg(item.id) }.getOrDefault(emptyList())
                        store.put(gid, got.mapNotNull { e -> if (e.start != null && e.end != null) Guide.Programme(e.start, e.end, e.title, e.description) else null })
                    }
                    store.nowNext(gid).first
                }.getOrNull()
            }
            asking.remove(gid)
            nowOf[gid] = now
            // After the list's own drawing (Long Run, 3 Dec: with the programme kept, the answer can come while the row
            // is being made, and a change asked then stops the app; the Live page had the same, 27 Nov).
            list?.post {
                val at = items.indexOfFirst { guideIds[it.id] == gid }
                if (at >= 0 && list?.isComputingLayout == false) notifyItemChanged(at)
            }
        }
    }

    private fun bindLogo(logo: ImageView, letter: TextView, item: StreamItem, name: String) {
        val url = item.image?.takeIf { it.isNotBlank() }
        fun letters() {
            logo.setImageDrawable(null); logo.visibility = View.GONE; letter.visibility = View.VISIBLE
            val words = name.split(' ').filter { it.isNotBlank() }
            letter.text = (if (words.size >= 2) "${words[0].first()}${words[1].first()}" else name.take(2)).uppercase()
        }
        if (url == null) { letters(); return }
        letter.visibility = View.GONE; logo.visibility = View.VISIBLE
        logo.load(url) { crossfade(false); listener(onError = { _, _ -> letters() }) }
    }
}
