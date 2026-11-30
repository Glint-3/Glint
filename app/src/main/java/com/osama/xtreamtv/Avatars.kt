package com.osama.xtreamtv

import android.content.Context
import androidx.core.content.ContextCompat

/**
 * Playlist avatars (step 6, approved 29 Nov, look A "cinematic silhouettes"): a white figure on a deep colour, saved as
 * "g:<name>". A playlist starts with its first letter; old emoji avatars (2.x) show the first letter too (no emoji on
 * Glint screens). Drawings from game-icons.net (CC BY 3.0), credited in Help and about.
 */
object Avatars {
    class Avatar(val key: String, val drawable: Int, val colour: Int, val name: String)

    val ALL = listOf(
        Avatar("g:ninja", R.drawable.ic_av_ninja_mask, 0xFF7A1F3D.toInt(), "Ninja"),
        Avatar("g:samurai", R.drawable.ic_av_samurai_helmet, 0xFF8A2A1A.toInt(), "Samurai"),
        Avatar("g:oni", R.drawable.ic_av_oni, 0xFF5A1A5A.toInt(), "Oni"),
        Avatar("g:dragon", R.drawable.ic_av_dragon_head, 0xFF1C5A3A.toInt(), "Dragon"),
        Avatar("g:knight", R.drawable.ic_av_visored_helm, 0xFF3A4A6B.toInt(), "Knight"),
        Avatar("g:hooded", R.drawable.ic_av_hood, 0xFF2A3A4A.toInt(), "Hooded"),
        Avatar("g:astronaut", R.drawable.ic_av_astronaut_helmet, 0xFF123A5A.toInt(), "Astronaut"),
        Avatar("g:alien", R.drawable.ic_av_alien_skull, 0xFF2A5A2A.toInt(), "Alien"),
        Avatar("g:robot", R.drawable.ic_av_robot_golem, 0xFF3A3F4A.toInt(), "Robot"),
        Avatar("g:ghost", R.drawable.ic_av_spectre, 0xFF3A2A5A.toInt(), "Ghost"),
        Avatar("g:bat", R.drawable.ic_av_batwing_emblem, 0xFF2A2A33.toInt(), "Bat"),
        Avatar("g:skullking", R.drawable.ic_av_crowned_skull, 0xFF5A4A1A.toInt(), "Skull king"),
        Avatar("g:spy", R.drawable.ic_av_spy, 0xFF4A3A22.toInt(), "Spy"),
        Avatar("g:pirate", R.drawable.ic_av_pirate_captain, 0xFF1F3A5A.toInt(), "Pirate"),
        Avatar("g:clapper", R.drawable.ic_av_clapperboard, 0xFF2B2F5A.toInt(), "Clapper"),
        Avatar("g:projector", R.drawable.ic_av_film_projector, 0xFF4A2A3A.toInt(), "Projector"),
    )
    private val byKey = ALL.associateBy { it.key }

    /** The avatar saved for a playlist, or null (the first letter shows). */
    fun of(value: String?): Avatar? = value?.let { byKey[it] }

    /** The figure as text for a round TextView (its size [sizePx]), white. */
    fun text(context: Context, avatar: Avatar, sizePx: Int): CharSequence {
        val d = ContextCompat.getDrawable(context, avatar.drawable)?.mutate() ?: return ""
        d.setBounds(0, 0, sizePx, sizePx)
        d.setTint(0xFFFFFFFF.toInt())
        return android.text.SpannableString(" ").apply { setSpan(android.text.style.ImageSpan(d, android.text.style.ImageSpan.ALIGN_BOTTOM), 0, 1, 0) }
    }
}
