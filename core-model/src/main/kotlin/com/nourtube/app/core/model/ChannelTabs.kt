package com.nourtube.app.core.model

/**
 * The content tabs a channel page can show (NourTube 4) — the subset of YouTube's channel tabs
 * the extractor (NewPipeExtractor) actually exposes. There is deliberately no HOME and no
 * RELEASES entry: the extractor has no such tabs. The Home tab is fetched separately as
 * [ChannelHome] from the InnerTube browse response (the owner's decision: YouTube's real home,
 * shelves and all), and a tab a given channel doesn't have is simply absent from
 * [ChannelHeader.tabs] — it is never rendered empty.
 */
enum class ChannelTabKind {
    VIDEOS,
    SHORTS,
    LIVESTREAMS,
    PLAYLISTS,
}

/** The channel-page header payload: the rich [Channel] plus the tabs this channel actually has. */
data class ChannelHeader(
    val channel: Channel,
    val tabs: List<ChannelTabKind>,
)

/** One playlist as listed on a channel's Playlists tab. [id] is the playlist's canonical URL. */
data class ChannelPlaylist(
    val id: String,
    val title: String,
    val thumbnailUrl: String,
    /** `-1` = unknown (not "empty"). */
    val videoCount: Long = -1L,
    val channelName: String = "",
)

/**
 * One page of a channel tab. Exactly one of [videos]/[playlists] is populated, matching the tab
 * kind; [hasMore] says whether another page exists (fetched with `loadMore = true`).
 */
data class ChannelTabContent(
    val videos: List<Video> = emptyList(),
    val playlists: List<ChannelPlaylist> = emptyList(),
    val hasMore: Boolean = false,
)

/** One page of a YouTube playlist's own screen: its header fields plus its videos. */
data class PlaylistContent(
    val title: String,
    val channelName: String,
    val thumbnailUrl: String,
    /** `-1` = unknown. */
    val videoCount: Long = -1L,
    val videos: List<Video> = emptyList(),
    val hasMore: Boolean = false,
)

/**
 * One shelf of a channel's real Home tab, in the channel owner's own order (NourTube 4,
 * owner's decision: the Home tab mirrors YouTube's channel home exactly rather than being
 * composed locally). [title] is the shelf's own title as YouTube serves it ("" when the shelf
 * carries none). [portraitThumbs] marks a Shorts shelf, whose thumbnails are portrait.
 */
data class ChannelHomeSection(
    val title: String = "",
    val videos: List<Video> = emptyList(),
    val playlists: List<ChannelPlaylist> = emptyList(),
    val portraitThumbs: Boolean = false,
)

/**
 * A channel's real Home tab: the featured (trailer) video YouTube pins at the top, if the
 * channel set one, followed by the owner's shelves in their served order. Sourced from the
 * InnerTube `browse` response for the Home tab — NewPipeExtractor's channel tabs don't expose
 * shelves at all, which is why this payload has its own fetch (see the extractor impl).
 */
data class ChannelHome(
    val featuredVideo: Video? = null,
    val sections: List<ChannelHomeSection> = emptyList(),
) {
    /** True when there is anything worth rendering (a featured video or a non-empty shelf). */
    val hasContent: Boolean
        get() = featuredVideo != null || sections.any { it.videos.isNotEmpty() || it.playlists.isNotEmpty() }
}
