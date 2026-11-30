package com.osama.xtreamtv

/**
 * Kept between starts (Foundations fd9): does a Home row look different with these titles?
 *
 * Home draws every row from its saved picture (HomeSnapshot) at once, then the same rows are made
 * again from the lists. The saved cards keep only what a card shows (and the poster it showed), so
 * they never equalled the rows made from the lists (plot, categories, the provider's picture...): each
 * row counted as changed when the lists arrived, and Home waited for all three lists before it was
 * shown (START-SPEED.md). Only a difference the viewer can see counts now: another title, order,
 * name, line under the name, progress or provider score. A movie's or series' poster is not compared:
 * a card draws the title's poster by its id (Ratings.shownPoster), whichever picture the row was given;
 * a channel's logo is.
 */
object RowLook {

    fun same(a: List<StreamItem>, b: List<StreamItem>): Boolean {
        if (a === b) return true
        if (a.size != b.size) return false
        for (i in a.indices) if (!sameCard(a[i], b[i])) return false
        return true
    }

    fun sameCard(x: StreamItem, y: StreamItem): Boolean =
        x.type == y.type && x.id == y.id && x.name == y.name && x.note == y.note &&
            x.progress == y.progress && x.rating == y.rating && x.ratingId == y.ratingId &&
            // A channel shows its own logo (no poster by id).
            (x.type != ContentType.LIVE || x.image == y.image)
}
