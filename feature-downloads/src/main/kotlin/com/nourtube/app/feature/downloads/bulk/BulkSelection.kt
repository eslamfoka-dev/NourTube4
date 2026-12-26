package com.nourtube.app.feature.downloads.bulk

import com.nourtube.app.core.model.Video

/**
 * Muse 2 share of the NourTube 4 comprehensive downloader (group task msg 4817):
 * playlist / channel flat-list selection with checkboxes, select-all and a hard
 * bulk cap of [MAX_BULK_ITEMS]. Pure logic, no Android/Compose imports, so it is
 * unit-testable exactly like the existing feature ViewModel tests.
 *
 * Why this exists: today the app has no playlist fetch at all
 * (extractor-api `ContentSource` exposes fetchHome/fetchMusic/search/fetchChannel/
 * fetchVideoDetails/fetchComments only) and `NewPipeContentSource.fetchChannel`
 * reads a single Videos-tab page with no pagination. This file is the selection
 * core the flat playlist/channel list feeds into; fetching lives behind
 * [FlatListSource] and enqueueing behind [BulkDownloadEnqueuer].
 */

/** Hard bulk-download cap from the task: at most 200 items per batch. */
const val MAX_BULK_ITEMS: Int = 200

/** Why a row cannot be selected. `null` on [BulkItem.unavailableReason] = selectable. */
enum class UnavailableReason {
    /** Private / deleted / region- or age-blocked entry reported by the extractor. */
    UNAVAILABLE,

    /** Same video id already appeared earlier in the list (first occurrence wins). */
    DUPLICATE,

    /** Live stream: no fixed duration, bulk download makes no sense for it. */
    LIVE,
}

/**
 * One row of the flat playlist/channel list.
 *
 * [position] is the 0-based index in the source list (playlist order is meaningful
 * and must survive dedupe/pagination). [video] reuses the app model
 * (core-model `Video.kt`) so rows render with the existing components.
 */
data class BulkItem(
    val position: Int,
    val video: Video,
    val unavailableReason: UnavailableReason? = null,
) {
    val selectable: Boolean get() = unavailableReason == null
}

/**
 * Builds selectable rows from a raw flat list:
 * - first occurrence of a video id stays selectable, later ones become
 *   [UnavailableReason.DUPLICATE] (shown, not silently dropped, so the user
 *   sees why the count differs from the playlist size);
 * - ids in [unavailableIds] (private/deleted entries the extractor flagged)
 *   become [UnavailableReason.UNAVAILABLE];
 * - ids in [liveIds] become [UnavailableReason.LIVE].
 * Order and positions are preserved.
 */
fun bulkItemsFrom(
    videos: List<Video>,
    unavailableIds: Set<String> = emptySet(),
    liveIds: Set<String> = emptySet(),
    startPosition: Int = 0,
    seenIds: Set<String> = emptySet(),
): List<BulkItem> {
    val seen = seenIds.toMutableSet()
    return videos.mapIndexed { index, video ->
        val reason = when {
            video.id in unavailableIds -> UnavailableReason.UNAVAILABLE
            video.id in liveIds -> UnavailableReason.LIVE
            !seen.add(video.id) -> UnavailableReason.DUPLICATE
            else -> null
        }
        BulkItem(position = startPosition + index, video = video, unavailableReason = reason)
    }
}

/**
 * Immutable selection state. Every mutation returns a new state and can never
 * exceed [MAX_BULK_ITEMS] selected ids or select an unavailable row.
 */
data class BulkSelectionState(
    val items: List<BulkItem> = emptyList(),
    val selectedIds: Set<String> = emptySet(),
    /** True while more pages can still be loaded from the source (channel pagination). */
    val hasMorePages: Boolean = false,
    val isLoadingPage: Boolean = false,
) {
    val selectedCount: Int get() = selectedIds.size
    val selectableCount: Int get() = items.count { it.selectable }
    val isAtCap: Boolean get() = selectedCount >= MAX_BULK_ITEMS
    val canConfirm: Boolean get() = selectedCount in 1..MAX_BULK_ITEMS

    /** Selected rows in source order — exactly what gets handed to the download engine. */
    fun selectedItems(): List<BulkItem> =
        items.filter { it.selectable && it.video.id in selectedIds }

    fun toggle(videoId: String): BulkSelectionState {
        val item = items.firstOrNull { it.video.id == videoId } ?: return this
        if (!item.selectable) return this
        return if (videoId in selectedIds) {
            copy(selectedIds = selectedIds - videoId)
        } else if (isAtCap) {
            this // cap reached: refuse silently, UI shows the 200/200 counter
        } else {
            copy(selectedIds = selectedIds + videoId)
        }
    }

    /**
     * Selects every selectable row up to the cap, in source order.
     * Rows beyond the cap stay unselected; the counter makes that visible.
     */
    fun selectAll(): BulkSelectionState {
        val ids = items.asSequence()
            .filter { it.selectable }
            .map { it.video.id }
            .take(MAX_BULK_ITEMS)
            .toSet()
        return copy(selectedIds = ids)
    }

    fun clearAll(): BulkSelectionState = copy(selectedIds = emptySet())

    /**
     * Appends the next fetched page (channel pagination / long playlists).
     * Dedupe runs against everything already loaded, positions continue,
     * and the current selection is preserved untouched.
     */
    fun appendPage(
        pageVideos: List<Video>,
        unavailableIds: Set<String> = emptySet(),
        liveIds: Set<String> = emptySet(),
        hasMorePages: Boolean,
    ): BulkSelectionState {
        val newItems = bulkItemsFrom(
            videos = pageVideos,
            unavailableIds = unavailableIds,
            liveIds = liveIds,
            startPosition = items.size,
            seenIds = items.mapTo(mutableSetOf()) { it.video.id },
        )
        return copy(
            items = items + newItems,
            hasMorePages = hasMorePages,
            isLoadingPage = false,
        )
    }
}

/**
 * Hand-off to whoever owns the download engine (another team member's share).
 * Implementations enqueue one job per item and return how many were accepted.
 * The default adapter over the existing `DownloadManager.enqueueDownload`
 * lives in BulkDownloadSelectionScreen.kt's companion file section.
 */
fun interface BulkDownloadEnqueuer {
    fun enqueueAll(items: List<BulkItem>, audioOnly: Boolean): Int
}

/**
 * Flat-list fetching contract (playlist or channel), page by page.
 * A page is at most the extractor's own page size; callers keep calling
 * [nextPage] until [FlatPage.hasMore] is false or the user stops.
 * Implementations must cap total accumulation at the caller's discretion —
 * the selection cap (200) is enforced by [BulkSelectionState], not here,
 * so the user can still browse past 200 rows and pick any 200 of them.
 */
interface FlatListSource {
    suspend fun firstPage(url: String): FlatPage
    suspend fun nextPage(): FlatPage
}

data class FlatPage(
    val title: String,
    val videos: List<Video>,
    val unavailableIds: Set<String> = emptySet(),
    val liveIds: Set<String> = emptySet(),
    val hasMore: Boolean = false,
)
