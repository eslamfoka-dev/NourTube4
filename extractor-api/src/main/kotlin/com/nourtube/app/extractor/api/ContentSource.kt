package com.nourtube.app.extractor.api

import com.nourtube.app.core.common.AppError
import com.nourtube.app.core.common.AppResult
import com.nourtube.app.core.model.ChannelContent
import com.nourtube.app.core.model.ChannelHeader
import com.nourtube.app.core.model.ChannelHome
import com.nourtube.app.core.model.ChannelTabContent
import com.nourtube.app.core.model.ChannelTabKind
import com.nourtube.app.core.model.CommentItem
import com.nourtube.app.core.model.PlaylistContent
import com.nourtube.app.core.model.Video
import com.nourtube.app.core.model.VideoDetails

interface ContentSource {
    suspend fun fetchHome(): AppResult<List<Video>>
    suspend fun fetchMusic(): AppResult<List<Video>>
    suspend fun search(query: String): AppResult<List<Video>>
    suspend fun fetchChannel(channelId: String): AppResult<ChannelContent>

    /**
     * NourTube 4 channel page: the rich header (banner/subscribers/description/verified) plus the
     * tabs this channel actually has. Default: unsupported — sources that predate the tabbed
     * channel page (test fakes) keep compiling; the real source overrides it.
     */
    suspend fun fetchChannelHeader(channelId: String): AppResult<ChannelHeader> =
        AppResult.Failure(AppError("Channel tabs are not supported by this source"))

    /**
     * One page of one channel tab. [loadMore] = false fetches the tab's first page (and resets
     * its pagination); true fetches the next page of the same tab for the same channel. Tabs are
     * fetched lazily — only when the user opens them — so opening a channel page costs no more
     * requests than it did before tabs existed.
     */
    suspend fun fetchChannelTab(
        channelId: String,
        tab: ChannelTabKind,
        loadMore: Boolean,
    ): AppResult<ChannelTabContent> =
        AppResult.Failure(AppError("Channel tabs are not supported by this source"))

    /** One page of a YouTube playlist (its own screen). Same [loadMore] convention as [fetchChannelTab]. */
    suspend fun fetchPlaylist(playlistUrl: String, loadMore: Boolean): AppResult<PlaylistContent> =
        AppResult.Failure(AppError("Playlists are not supported by this source"))

    /**
     * The channel's real Home tab — featured video + the owner's shelves in YouTube's own order
     * (NourTube 4, owner's explicit decision over a locally composed home). Not derivable from
     * [fetchChannelTab]: the extractor's tabs carry no shelf structure, so the real source reads
     * the InnerTube browse response for the Home tab directly. Default: unsupported.
     */
    suspend fun fetchChannelHome(channelId: String): AppResult<ChannelHome> =
        AppResult.Failure(AppError("Channel home is not supported by this source"))

    /**
     * Live "did you mean"-style query suggestions for [query], as shown while the user is still
     * typing (not yet a full search). A blank or very short (< 2 char) [query] returns
     * [AppResult.Success] with an empty list without making a network call -- there's nothing
     * useful to suggest from one character, and this avoids firing a request on every keystroke.
     */
    suspend fun searchSuggestions(query: String): AppResult<List<String>>

    /**
     * Fetches the rich detail payload backing the player screen's GreenTuber-style info panel:
     * the video's own metadata (title/description/like count), its channel (name/avatar/subscriber
     * count), and a first page of related videos. See [VideoDetails]'s class doc for the nullable
     * fields' "unknown" convention.
     */
    suspend fun fetchVideoDetails(videoId: String): AppResult<VideoDetails>

    /**
     * Fetches the first page of top-level comments for [videoId] (no replies, no further
     * pagination) backing the player screen's expandable "Show Comments" section. Returns
     * [AppResult.Failure] both for a genuine extraction error and for a video that has comments
     * disabled -- callers render both the same way ("Comments unavailable"), so there's no need for
     * a third "disabled" success-ish state here.
     */
    suspend fun fetchComments(videoId: String): AppResult<List<CommentItem>>
}
