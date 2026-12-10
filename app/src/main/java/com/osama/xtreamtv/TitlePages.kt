package com.osama.xtreamtv

import android.content.Context
import android.content.Intent

/** Which page opens for a title: the page of a title the playlist lacks, else the title page. */
object TitlePages {
    fun intent(context: Context, item: StreamItem, trail: String? = null): Intent =
        if (MissingTitleActivity.handles(item)) MissingTitleActivity.intent(context, item, trail)
        else TitleActivity.intent(context, item, trail)
}
