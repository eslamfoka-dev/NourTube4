package com.nourtube.app.extractor.impl

import com.grack.nanojson.JsonArray
import com.grack.nanojson.JsonObject
import com.nourtube.app.core.model.ChannelHome
import com.nourtube.app.core.model.ChannelHomeSection
import com.nourtube.app.core.model.ChannelPlaylist
import com.nourtube.app.core.model.Video
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.services.youtube.YoutubeChannelHelper
import org.schabi.newpipe.extractor.utils.Utils

/**
 * The channel Home tab's real payload (NourTube 4) — featured video + the owner's shelves in
 * YouTube's own order, exactly as the channel home page serves them.
 *
 * **Why this exists alongside NewPipeExtractor:** the extractor's channel API exposes tabs
 * (Videos/Shorts/Live/Playlists) as flat item lists; the Home tab's *structure* — which shelves
 * the owner pinned, in what order, under what titles, plus the featured/trailer video — exists
 * only in the InnerTube `browse` response for the Home tab, which the extractor never parses.
 * The owner's decision was explicit: mirror YouTube's home literally, extra source and its
 * upkeep included.
 *
 * **How it fetches:** it does NOT hand-roll an InnerTube client. It calls the extractor's own
 * [YoutubeChannelHelper.getChannelResponse] — the same maintained helper (same desktop client
 * context, redirect handling and response validation) the extractor's channel extractor uses
 * for every other tab — with the Home ("featured") tab params, and parses only the shelf
 * structure out of the returned JSON. The upkeep surface is therefore small: the tab params
 * constant and the renderer shapes below.
 *
 * **Limits, honestly:** parsing is deliberately tolerant — an unknown renderer is skipped, never
 * fatal, so a YouTube layout change degrades the Home tab (fewer shelves) instead of breaking
 * it; the caller falls back to a locally composed home when this returns nothing. Shelves made
 * of channels (`channelRenderer` items — a "featured channels" shelf) are skipped: the app's
 * model has no channel-shelf item. Shelf contents are the first page YouTube serves (a shelf's
 * full list lives behind the corresponding tab, which the app has).
 */
internal object YoutubeChannelHome {

    /**
     * The Home ("featured") tab params for the browse request — the same base64-protobuf tab
     * selector every InnerTube client sends for a channel's home tab. (Per the helper's own
     * contract, YouTube answers with the Home tab for unrecognized params too, and the parser
     * below picks the *selected* tab, so this constant is a hint, not a single point of failure.)
     */
    private const val HOME_TAB_PARAMS = "EghmZWF0dXJlZPIGBAoCMgA="

    /** A YouTube channel id: `UC` + 22 word characters. */
    private val UC_ID_REGEX = Regex("""UC[0-9A-Za-z_-]{22}""")

    /** Extracts the UC id out of a canonical channel URL (or returns the input if it already is one). */
    fun ucIdFrom(channelIdOrUrl: String): String? = UC_ID_REGEX.find(channelIdOrUrl)?.value

    /**
     * Fetches and parses the Home tab for [ucId]. Throws the extractor's own
     * [org.schabi.newpipe.extractor.exceptions.ExtractionException]/[java.io.IOException] on
     * failure — callers classify and contain them exactly like every other extraction call.
     */
    fun fetch(ucId: String): ChannelHome {
        val data = YoutubeChannelHelper.getChannelResponse(
            ucId,
            HOME_TAB_PARAMS,
            NewPipe.getPreferredLocalization(),
            NewPipe.getPreferredContentCountry(),
        )
        return parse(data.jsonResponse)
    }

    /** Parses the browse response's selected tab into [ChannelHome]. Tolerant by design (see class doc). */
    fun parse(response: JsonObject): ChannelHome {
        val tabs = response.obj("contents")?.obj("twoColumnBrowseResultsRenderer")?.arr("tabs")
            ?: return ChannelHome()
        var selectedSections: JsonObject? = null
        var firstSections: JsonObject? = null
        for (i in 0 until tabs.size()) {
            val tab = tabs.getObject(i)?.obj("tabRenderer") ?: continue
            val sectionList = tab.obj("content")?.obj("sectionListRenderer") ?: continue
            if (firstSections == null) firstSections = sectionList
            if (tab.getBoolean("selected", false)) {
                selectedSections = sectionList
                break
            }
        }
        val sectionList = selectedSections ?: firstSections ?: return ChannelHome()
        val contents = sectionList.arr("contents") ?: return ChannelHome()

        var featured: Video? = null
        val sections = mutableListOf<ChannelHomeSection>()
        for (i in 0 until contents.size()) {
            val itemSection = contents.getObject(i)?.obj("itemSectionRenderer") ?: continue
            val items = itemSection.arr("contents") ?: continue
            val looseVideos = mutableListOf<Video>()
            val loosePlaylists = mutableListOf<ChannelPlaylist>()
            for (j in 0 until items.size()) {
                val item = items.getObject(j) ?: continue
                item.obj("channelVideoPlayerRenderer")?.let { renderer ->
                    if (featured == null) featured = featuredVideo(renderer)
                }
                item.obj("shelfRenderer")?.let { renderer -> parseShelf(renderer)?.let(sections::add) }
                item.obj("reelShelfRenderer")?.let { renderer -> parseReelShelf(renderer)?.let(sections::add) }
                item.obj("richGridRenderer")?.let { renderer -> parseRichGrid(renderer)?.let(sections::add) }
                // Loose items sitting directly in the section (no shelf wrapper) — grouped into
                // one untitled section per item-section, below, preserving their position.
                (item.obj("videoRenderer") ?: item.obj("gridVideoRenderer"))?.let { renderer ->
                    videoFromRenderer(renderer)?.let(looseVideos::add)
                }
                item.obj("playlistRenderer")?.let { renderer ->
                    playlistFromRenderer(renderer)?.let(loosePlaylists::add)
                }
            }
            if (looseVideos.isNotEmpty() || loosePlaylists.isNotEmpty()) {
                sections += ChannelHomeSection(videos = looseVideos, playlists = loosePlaylists)
            }
        }
        return ChannelHome(featuredVideo = featured, sections = sections)
    }

    private fun parseShelf(shelf: JsonObject): ChannelHomeSection? {
        val content = shelf.obj("content") ?: return null
        val items = content.obj("horizontalListRenderer")?.arr("items")
            ?: content.obj("verticalListRenderer")?.arr("items")
            ?: content.obj("expandedShelfContentsRenderer")?.arr("items")
            ?: return null
        val videos = mutableListOf<Video>()
        val playlists = mutableListOf<ChannelPlaylist>()
        for (i in 0 until items.size()) {
            val item = items.getObject(i) ?: continue
            (item.obj("videoRenderer") ?: item.obj("gridVideoRenderer"))?.let { renderer ->
                videoFromRenderer(renderer)?.let(videos::add)
            }
            (item.obj("playlistRenderer") ?: item.obj("gridPlaylistRenderer"))?.let { renderer ->
                playlistFromRenderer(renderer)?.let(playlists::add)
            }
            // channelRenderer items (a featured-channels shelf) are intentionally skipped —
            // see the class doc's limits.
        }
        if (videos.isEmpty() && playlists.isEmpty()) return null
        return ChannelHomeSection(
            title = textOf(shelf.obj("title")) ?: "",
            videos = videos,
            playlists = playlists,
        )
    }

    private fun parseReelShelf(shelf: JsonObject): ChannelHomeSection? {
        val items = shelf.arr("items") ?: return null
        val videos = mutableListOf<Video>()
        for (i in 0 until items.size()) {
            items.getObject(i)?.obj("reelItemRenderer")?.let { renderer ->
                reelVideo(renderer)?.let(videos::add)
            }
        }
        if (videos.isEmpty()) return null
        return ChannelHomeSection(
            title = textOf(shelf.obj("title")) ?: "",
            videos = videos,
            portraitThumbs = true,
        )
    }

    private fun parseRichGrid(grid: JsonObject): ChannelHomeSection? {
        val contents = grid.arr("contents") ?: return null
        val videos = mutableListOf<Video>()
        for (i in 0 until contents.size()) {
            val content = contents.getObject(i)?.obj("richItemRenderer")?.obj("content") ?: continue
            (content.obj("videoRenderer") ?: content.obj("gridVideoRenderer"))?.let { renderer ->
                videoFromRenderer(renderer)?.let(videos::add)
            }
        }
        if (videos.isEmpty()) return null
        return ChannelHomeSection(videos = videos)
    }

    /** `videoRenderer` and `gridVideoRenderer` share the field names this reads. */
    private fun videoFromRenderer(renderer: JsonObject): Video? {
        val videoId = renderer.getString("videoId") ?: return null
        val title = textOf(renderer.obj("title")) ?: return null
        val byline = renderer.obj("shortBylineText")
        val channelBrowseId = byline?.arr("runs")?.let { runs ->
            if (runs.size() > 0) {
                runs.getObject(0)?.obj("navigationEndpoint")?.obj("browseEndpoint")?.getString("browseId")
            } else {
                null
            }
        }
        var durationSeconds = parseDurationSeconds(textOf(renderer.obj("lengthText")))
        if (durationSeconds == 0) {
            // gridVideoRenderer carries the duration in a thumbnail overlay, not lengthText.
            val overlays = renderer.arr("thumbnailOverlays")
            if (overlays != null) {
                for (i in 0 until overlays.size()) {
                    val parsed = parseDurationSeconds(
                        textOf(overlays.getObject(i)?.obj("thumbnailOverlayTimeStatusRenderer")?.obj("text")),
                    )
                    if (parsed > 0) {
                        durationSeconds = parsed
                        break
                    }
                }
            }
        }
        return Video(
            id = videoId,
            title = title,
            channelName = textOf(byline) ?: "",
            thumbnailUrl = bestThumbnailUrl(renderer).ifBlank { "https://i.ytimg.com/vi/$videoId/hqdefault.jpg" },
            durationSeconds = durationSeconds,
            channelId = channelBrowseId?.let { "https://www.youtube.com/channel/$it" },
            viewCount = parseViewCount(textOf(renderer.obj("viewCountText"))),
            uploadedText = textOf(renderer.obj("publishedTimeText")),
        )
    }

    private fun reelVideo(renderer: JsonObject): Video? {
        val videoId = renderer.getString("videoId") ?: return null
        val title = textOf(renderer.obj("headline")) ?: return null
        return Video(
            id = videoId,
            title = title,
            channelName = "",
            thumbnailUrl = bestThumbnailUrl(renderer).ifBlank { "https://i.ytimg.com/vi/$videoId/hqdefault.jpg" },
            durationSeconds = 0,
            viewCount = parseViewCount(textOf(renderer.obj("viewCountText"))),
        )
    }

    private fun featuredVideo(renderer: JsonObject): Video? {
        val videoId = renderer.getString("videoId") ?: return null
        return Video(
            id = videoId,
            title = textOf(renderer.obj("title")) ?: "",
            channelName = "",
            // The featured renderer carries no thumbnail array; the video's own is canonical.
            thumbnailUrl = "https://i.ytimg.com/vi/$videoId/hqdefault.jpg",
            durationSeconds = 0,
            viewCount = parseViewCount(textOf(renderer.obj("viewCountText"))),
            uploadedText = textOf(renderer.obj("publishedTimeText")),
        )
    }

    private fun playlistFromRenderer(renderer: JsonObject): ChannelPlaylist? {
        val playlistId = renderer.getString("playlistId") ?: return null
        val title = textOf(renderer.obj("title")) ?: return null
        val countText = textOf(renderer.obj("videoCountText")) ?: renderer.getString("videoCount")
        val count = countText?.filter { it.isDigit() }?.toLongOrNull() ?: -1L
        return ChannelPlaylist(
            id = "https://www.youtube.com/playlist?list=$playlistId",
            title = title,
            thumbnailUrl = bestThumbnailUrl(renderer),
            videoCount = if (count > 0) count else -1L,
            channelName = textOf(renderer.obj("shortBylineText")) ?: "",
        )
    }

    /** The largest thumbnail URL a renderer offers, across the shapes InnerTube uses for it. */
    private fun bestThumbnailUrl(renderer: JsonObject): String {
        val candidates = mutableListOf<JsonObject>()
        renderer.obj("thumbnail")?.arr("thumbnails")?.let { array ->
            for (i in 0 until array.size()) array.getObject(i)?.let(candidates::add)
        }
        renderer.arr("thumbnails")?.let { array ->
            for (i in 0 until array.size()) {
                val entry = array.getObject(i) ?: continue
                if (entry.getString("url") != null) {
                    candidates += entry
                } else {
                    // Newer playlist renderers nest the real array one level down.
                    entry.arr("thumbnails")?.let { nested ->
                        for (j in 0 until nested.size()) nested.getObject(j)?.let(candidates::add)
                    }
                }
            }
        }
        return candidates.maxByOrNull { it.getInt("width", 0) }?.getString("url") ?: ""
    }

    /** A YouTube text object: `simpleText`, or the concatenation of its `runs`. */
    private fun textOf(textObject: JsonObject?): String? {
        if (textObject == null) return null
        textObject.getString("simpleText")?.let { return it }
        val runs = textObject.arr("runs") ?: return null
        val builder = StringBuilder()
        for (i in 0 until runs.size()) {
            builder.append(runs.getObject(i)?.getString("text") ?: "")
        }
        return builder.toString().ifBlank { null }
    }

    /** "12:34" / "1:02:03" → seconds; anything else (live badges, missing) → 0. */
    private fun parseDurationSeconds(text: String?): Int {
        if (text.isNullOrBlank()) return 0
        val parts = text.trim().split(":").map { it.toIntOrNull() ?: return 0 }
        return when (parts.size) {
            1 -> parts[0]
            2 -> parts[0] * 60 + parts[1]
            3 -> parts[0] * 3600 + parts[1] * 60 + parts[2]
            else -> 0
        }
    }

    /** "1.2K views" → 1200; "No views" → 0; unparseable → null (unknown, not zero). */
    private fun parseViewCount(text: String?): Long? {
        if (text.isNullOrBlank()) return null
        val cleaned = text
            .replace("views", "", ignoreCase = true)
            .replace("view", "", ignoreCase = true)
            .trim()
        if (cleaned.isEmpty() || cleaned.equals("No", ignoreCase = true)) return 0L
        return runCatching { Utils.mixedNumberWordToLong(cleaned) }.getOrNull()
    }

    private fun JsonObject.obj(key: String): JsonObject? = getObject(key)

    private fun JsonObject.arr(key: String): JsonArray? = getArray(key)
}
