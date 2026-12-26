package com.nourtube.app.feature.downloads.ytdlp

import com.nourtube.app.feature.downloads.DownloadKind
import com.nourtube.app.ytdlp.AnalyzedMedia
import com.nourtube.app.ytdlp.QualityOption
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkHistoryTest {

    private fun entry(url: String, title: String? = null, at: Long = 0L) =
        LinkHistoryEntry(url, title, openedAt = at)

    @Test
    fun `newest first, and re-opening moves to top without duplicating`() {
        var list = upsertLinkHistory(emptyList(), entry("https://a", at = 1))
        list = upsertLinkHistory(list, entry("https://b", at = 2))
        list = upsertLinkHistory(list, entry("https://a", at = 3))
        assertEquals(listOf("https://a", "https://b"), list.map { it.url })
    }

    @Test
    fun `a bare re-open keeps the title learned earlier, a richer open replaces it`() {
        var list = upsertLinkHistory(emptyList(), entry("https://a", title = "Old", at = 1))
        list = upsertLinkHistory(list, entry("https://a", at = 2))
        assertEquals("Old", list[0].title)
        list = upsertLinkHistory(list, entry("https://a", title = "New", at = 3))
        assertEquals("New", list[0].title)
    }

    @Test
    fun `history is capped`() {
        var list = emptyList<LinkHistoryEntry>()
        repeat(LINK_HISTORY_CAP + 5) { i -> list = upsertLinkHistory(list, entry("https://x/$i", at = i.toLong())) }
        assertEquals(LINK_HISTORY_CAP, list.size)
        assertEquals("https://x/${LINK_HISTORY_CAP + 4}", list[0].url)
    }

    @Test
    fun `codec round-trips and corrupt text loads as empty`() {
        val entries = listOf(
            LinkHistoryEntry("https://a", "T|t\nle", "Site", "https://img", 10L),
            LinkHistoryEntry("https://b", null, null, null, 5L),
        )
        assertEquals(entries, decodeLinkHistory(encodeLinkHistory(entries)))
        assertTrue(decodeLinkHistory("not json").isEmpty())
        assertTrue(decodeLinkHistory(null).isEmpty())
        assertTrue(decodeLinkHistory("").isEmpty())
    }

    @Test
    fun `link jobs persist their kind, old jobs default by audio flag`() {
        val clip = LinkJob("k1", "https://x", "T", "sel", false, null, null, "w1", kind = DownloadKind.CLIP)
        val audio = LinkJob("k2", "https://y", "A", "ba", true, null, null, "w2")
        val decoded = decodeLinkJobs(encodeLinkJobs(listOf(clip, audio))).associateBy { it.key }
        assertEquals(DownloadKind.CLIP, decoded["k1"]?.kind)
        assertEquals(DownloadKind.AUDIO, decoded["k2"]?.kind)
        // A job saved before kinds existed (no "kind" field) still loads.
        val legacy = decodeLinkJobs(
            """[{"key":"k3","url":"https://z","title":"L","format":"f","audio":false,"work":"w3"}]""",
        )
        assertEquals(DownloadKind.VIDEO, legacy.single().kind)
    }

    @Test
    fun `batch enqueue caps at 200 and keeps pick order and kinds`() {
        val option = QualityOption(QualityOption.Kind.VIDEO, "720p", "sel", "mp4", 10L, 720)
        fun media(i: Int) = AnalyzedMedia("https://x/$i", "T$i", null, 10, null, "Site", listOf(option), null)
        val started = mutableListOf<Pair<String, DownloadKind?>>()
        val queue = object : LinkDownloadQueue {
            override fun enqueue(media: AnalyzedMedia, option: QualityOption, userAgent: String?, kind: DownloadKind?): String {
                started += media.sourceUrl to kind
                return "job-${started.size}"
            }
            override fun pause(key: String) = Unit
            override fun resume(key: String) = Unit
            override fun cancel(key: String) = Unit
        }
        val keys = queue.enqueueBatch(
            (0 until MAX_BATCH_DOWNLOADS + 50).map { BatchDownloadItem(media(it), option, DownloadKind.IMAGE) },
        )
        assertEquals(MAX_BATCH_DOWNLOADS, keys.size)
        assertEquals("https://x/0", started.first().first)
        assertEquals("https://x/${MAX_BATCH_DOWNLOADS - 1}", started.last().first)
        assertTrue(started.all { it.second == DownloadKind.IMAGE })
    }
}
