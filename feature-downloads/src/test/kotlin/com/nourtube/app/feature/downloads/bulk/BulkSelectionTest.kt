package com.nourtube.app.feature.downloads.bulk

import com.nourtube.app.core.model.Video
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for the pure selection core. NOT run by Muse 2 (no build/run of
 * repo code without Islam's direct approval; no local NourTube4 copy) —
 * manager: run with the feature-downloads unit tests on merge.
 */
class BulkSelectionTest {

    private fun video(id: String) = Video(
        id = id,
        title = "title-$id",
        channelName = "channel",
        thumbnailUrl = "",
        durationSeconds = 60,
    )

    private fun stateOf(count: Int): BulkSelectionState =
        BulkSelectionState(items = bulkItemsFrom((1..count).map { video("v$it") }))

    @Test
    fun `select all caps at 200 in source order`() {
        val state = stateOf(250).selectAll()
        assertEquals(MAX_BULK_ITEMS, state.selectedCount)
        assertEquals("v1", state.selectedItems().first().video.id)
        assertEquals("v200", state.selectedItems().last().video.id)
        assertTrue(state.isAtCap)
    }

    @Test
    fun `toggle past the cap is refused, untoggle still works`() {
        var state = stateOf(210).selectAll()
        state = state.toggle("v201")
        assertEquals(MAX_BULK_ITEMS, state.selectedCount)
        state = state.toggle("v1")
        assertEquals(MAX_BULK_ITEMS - 1, state.selectedCount)
        state = state.toggle("v201")
        assertEquals(MAX_BULK_ITEMS, state.selectedCount)
    }

    @Test
    fun `duplicates and unavailable rows are shown but not selectable`() {
        val items = bulkItemsFrom(
            videos = listOf(video("a"), video("b"), video("a"), video("c")),
            unavailableIds = setOf("c"),
        )
        assertEquals(null, items[0].unavailableReason)
        assertEquals(UnavailableReason.DUPLICATE, items[2].unavailableReason)
        assertEquals(UnavailableReason.UNAVAILABLE, items[3].unavailableReason)

        val state = BulkSelectionState(items = items).selectAll()
        assertEquals(setOf("a", "b"), state.selectedIds)
        assertFalse(state.toggle("c").selectedIds.contains("c"))
    }

    @Test
    fun `appendPage dedupes against loaded rows and keeps selection`() {
        var state = BulkSelectionState(
            items = bulkItemsFrom(listOf(video("a"), video("b"))),
            hasMorePages = true,
        ).toggle("a")

        state = state.appendPage(
            pageVideos = listOf(video("b"), video("c")),
            hasMorePages = false,
        )
        assertEquals(4, state.items.size)
        assertEquals(UnavailableReason.DUPLICATE, state.items[2].unavailableReason)
        assertEquals(3, state.items[3].position)
        assertEquals(setOf("a"), state.selectedIds)
        assertFalse(state.hasMorePages)
    }

    @Test
    fun `clear all empties the selection`() {
        val state = stateOf(10).selectAll().clearAll()
        assertEquals(0, state.selectedCount)
        assertFalse(state.canConfirm)
    }
}
