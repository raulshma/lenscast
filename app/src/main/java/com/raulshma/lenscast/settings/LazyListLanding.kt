package com.raulshma.lenscast.settings

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.withFrameNanos

/**
 * Lands a lazy list on the item registered under [key] — where `scrollToItem`
 * would put it, without knowing its index.
 *
 * A lazy list composes only what is on screen, so the index behind a key
 * cannot be looked up: least of all on the app-settings list, where the items
 * above a section come and go with the build flavor and the paired device's
 * capabilities. It is discovered instead — the page already laid out and then
 * the last one are checked (where a landing usually is), and anything in
 * between is paged down from the top until the item is laid out and its index
 * reads off the layout. Every step is a snap, and the lists this serves are a
 * few dozen items long.
 *
 * A key the list does not hold leaves it at the top.
 */
internal suspend fun LazyListState.scrollToItemKey(key: Any) {
    // The list reports its items only once laid out — the frame after the
    // composition a landing arrives with.
    withFrameNanos { }
    withFrameNanos { }

    val lastIndex = layoutInfo.totalItemsCount - 1
    if (lastIndex < 0) return

    /** Puts the keyed item at the top of the viewport when the layout holds it. */
    suspend fun land(): Boolean {
        val hit = layoutInfo.visibleItemsInfo.firstOrNull { it.key == key } ?: return false
        scrollToItem(hit.index)
        return true
    }

    if (land()) return
    scrollToItem(lastIndex)
    if (land()) return
    scrollToItem(0)
    while (true) {
        if (land()) return
        val lastVisible = layoutInfo.visibleItemsInfo.lastOrNull() ?: break
        if (lastVisible.index >= lastIndex) break
        scrollToItem(lastVisible.index + 1)
    }
    scrollToItem(0)
}
