package com.nourtube.app.extractor.impl

import com.nourtube.app.core.common.AppError
import com.nourtube.app.core.common.NetworkFailureKind
import com.nourtube.app.core.common.VpnState
import com.nourtube.app.core.common.AppResult
import com.nourtube.app.core.common.networkFailureHeadline
import com.nourtube.app.core.common.networkFailureMessage
import com.nourtube.app.core.model.Channel
import com.nourtube.app.core.model.ChannelContent
import com.nourtube.app.core.model.ChannelHeader
import com.nourtube.app.core.model.ChannelHome
import com.nourtube.app.core.model.ChannelPlaylist
import com.nourtube.app.core.model.ChannelTabContent
import com.nourtube.app.core.model.ChannelTabKind
import com.nourtube.app.core.model.CommentItem
import com.nourtube.app.core.model.PlaylistContent
import com.nourtube.app.core.model.Video
import com.nourtube.app.core.model.VideoDetails
import com.nourtube.app.extractor.api.ContentSource
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.linkhandler.ListLinkHandler
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.StreamingService
import org.schabi.newpipe.extractor.channel.ChannelInfo
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabInfo
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabs
import org.schabi.newpipe.extractor.comments.CommentsInfo
import org.schabi.newpipe.extractor.exceptions.ExtractionException
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeTrendingGamingVideosLinkHandlerFactory
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeTrendingMoviesAndShowsTrailersLinkHandlerFactory
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeTrendingMusicLinkHandlerFactory
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeTrendingPodcastsEpisodesLinkHandlerFactory
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.io.IOException
import javax.inject.Inject

/**
 * Real [ContentSource] backed by NewPipeExtractor, talking to YouTube's own (undocumented, and --
 * for a third party -- against-ToS) internal API. That tradeoff is accepted app-wide for this
 * personal-use-only app; see the task brief for the full rationale, not re-litigated here.
 * Replaces `FakeContentSource`.
 *
 * As of the resolved NewPipeExtractor version (v0.26.3), YouTube's classic generic "Trending"
 * kiosk is deprecated (removed from YouTube's own interface since July 2025, per that
 * dependency's own source comments) and NewPipeExtractor's registered *default* kiosk for
 * YouTube is now "Live" -- i.e. currently-live streams. Neither of those is usable here: the
 * deprecated kiosk's underlying endpoint no longer exists, and live streams have no fixed
 * duration, which would make this app's clip-trimming/download features behave oddly, plus a
 * "Home" feed of only live streams doesn't read like a normal YouTube browsing experience.
 *
 * So [fetchHome] instead fetches four of YouTube's still-registered, non-deprecated
 * category-specific trending kiosks (music, gaming, movies & shows trailers, podcasts episodes)
 * concurrently and merges their results into one list. Surfacing genuine watchable-duration
 * videos across a few varied categories reads much closer to a real YouTube home feed than either
 * a single narrow category or live-only streams. Each category is fetched independently and a
 * failure in one (rate limiting, region restriction, a response shape NewPipeExtractor hasn't
 * caught up to) doesn't fail the whole call -- only every category failing does.
 *
 * [newPipeInitializer] is never called directly -- it's a constructor dependency purely so Hilt
 * constructs it (and thus runs `NewPipe.init(...)`) before this class does any extraction. See
 * [NewPipeInitializer].
 */
class NewPipeContentSource @Inject constructor(
    private val newPipeInitializer: NewPipeInitializer,
    private val streamInfoCache: StreamInfoCache,
    private val vpnState: VpnState,
) : ContentSource {

    override suspend fun fetchHome(): AppResult<List<Video>> = withContext(Dispatchers.IO) {
        val service = ServiceList.YouTube
        // Fixed category order (music, gaming, movies & shows, podcasts) -- not shuffled or
        // interleaved. That would read slightly more "home feed"-like but is a nice-to-have, not
        // required for this to stop looking like a live-only feed.
        val kioskIds = listOf(
            YoutubeTrendingMusicLinkHandlerFactory.KIOSK_ID,
            YoutubeTrendingGamingVideosLinkHandlerFactory.KIOSK_ID,
            YoutubeTrendingMoviesAndShowsTrailersLinkHandlerFactory.KIOSK_ID,
            YoutubeTrendingPodcastsEpisodesLinkHandlerFactory.KIOSK_ID,
        )
        // Each category is an independent network call to YouTube's internal API, so fetch them
        // concurrently rather than sequentially -- there's no dependency between them.
        val results = kioskIds.map { kioskId ->
            async { fetchKiosk(service, kioskId) }
        }.awaitAll()

        if (results.all { it.isFailure }) {
            // Every category failed -- surface the first error rather than silently returning an
            // empty home feed.
            AppResult.Failure(AppError("Failed to fetch home feed", results.first().exceptionOrNull()))
        } else {
            AppResult.Success(results.mapNotNull { it.getOrNull() }.flatten())
        }
    }

    /**
     * Fetches YouTube's music trending kiosk on its own -- the same category [fetchHome] merges in
     * alongside gaming/movies/podcasts, but surfaced here as a dedicated feed for a "Music" tab.
     */
    override suspend fun fetchMusic(): AppResult<List<Video>> = withContext(Dispatchers.IO) {
        val service = ServiceList.YouTube
        fetchKiosk(service, YoutubeTrendingMusicLinkHandlerFactory.KIOSK_ID).fold(
            onSuccess = { AppResult.Success(it) },
            onFailure = { AppResult.Failure(AppError("Failed to fetch music feed", it)) },
        )
    }

    override suspend fun search(query: String): AppResult<List<Video>> = withContext(Dispatchers.IO) {
        try {
            val service = ServiceList.YouTube
            val searchQuery = service.searchQHFactory.fromQuery(query, emptyList(), "")
            val searchInfo = SearchInfo.getInfo(service, searchQuery)
            // Search results can include non-video items (channels, playlists); this app's Video
            // model has no representation for those, so they're filtered out and discarded here.
            val items = searchInfo.relatedItems
            AppResult.Success(items.filterIsInstance<StreamInfoItem>().mapNotNull(::toVideo))
        } catch (e: IOException) {
            AppResult.Failure(AppError("Search failed for query=\"$query\"", e))
        } catch (e: ExtractionException) {
            AppResult.Failure(AppError("Search failed for query=\"$query\"", e))
        }
    }

    /**
     * Fetches live query suggestions for [query] via NewPipeExtractor's
     * `SuggestionExtractor.suggestionList()`. A [query] shorter than two characters (after
     * trimming) returns an empty list without making a network call -- there's nothing useful to
     * suggest from a single character, and this avoids firing a request on every keystroke.
     *
     * `suggestionList()` returns a Java-interop `List<String>` -- nullable-safe per the class-level
     * rationale on [toVideo]'s handling of `item.name`: individual elements are treated as
     * possibly-null platform types and filtered out rather than trusted, even though
     * NewPipeExtractor's own implementation only ever populates non-null/non-blank strings today.
     *
     * Each suggestion is run through [decodeHtmlEntities] before being returned: YouTube's suggest
     * endpoint HTML-entity-escapes non-Latin-script suggestion text (e.g. Arabic) inside its JSON
     * response, and NewPipeExtractor passes that text through undecoded -- see [decodeHtmlEntities]'s
     * KDoc for the full root-cause writeup and why this is the only NewPipe-sourced text field that
     * needs it.
     */
    override suspend fun searchSuggestions(query: String): AppResult<List<String>> = withContext(Dispatchers.IO) {
        val trimmedQuery = query.trim()
        if (trimmedQuery.length < 2) {
            return@withContext AppResult.Success(emptyList())
        }
        try {
            val service = ServiceList.YouTube
            val suggestions = service.suggestionExtractor.suggestionList(trimmedQuery)
            AppResult.Success(
                suggestions.filterNotNull().filter { it.isNotBlank() }.map(::decodeHtmlEntities),
            )
        } catch (e: IOException) {
            AppResult.Failure(AppError("Failed to fetch search suggestions for query=\"$trimmedQuery\"", e))
        } catch (e: ExtractionException) {
            AppResult.Failure(AppError("Failed to fetch search suggestions for query=\"$trimmedQuery\"", e))
        }
    }

    /**
     * Fetches a channel's own metadata (name, avatar) plus its "Videos" tab, per the channel-id
     * convention: [channelId] is the canonical channel URL NewPipeExtractor returns elsewhere (e.g.
     * `StreamInfoItem.uploaderUrl`), not a bare channel id.
     *
     * A channel that has no "Videos" tab at all (verified against [ChannelTabs.VIDEOS] in
     * [ChannelInfo.getTabs]) degrades to an empty video list rather than a failure -- the channel
     * itself still resolved fine, it just has nothing NewPipeExtractor's `Video` model can show.
     */
    override suspend fun fetchChannel(channelId: String): AppResult<ChannelContent> = withContext(Dispatchers.IO) {
        // Bot-check cooldown (NourTube 4): a channel page is several YouTube requests of its own;
        // while a bot verdict is standing, firing them only feeds the block. Fail fast with the
        // same honest message the player shows. See StreamInfoCache's BOT_CHECK_COOLDOWN_MS.
        if (streamInfoCache.isBotCheckCoolingDown()) {
            return@withContext AppResult.Failure(
                AppError(
                    networkFailureMessage(NetworkFailureKind.BOT_CHECK, vpnState.isActive()),
                    BotCheckCooldownException(),
                    networkFailureHeadline(NetworkFailureKind.BOT_CHECK),
                    NetworkFailureKind.BOT_CHECK,
                ),
            )
        }
        try {
            val service = ServiceList.YouTube
            val info = channelInfo(channelId)
            // info.name is a Java-interop platform type -- see the class-level nullability note on
            // toVideo()'s handling of item.name for why this can't be trusted non-null.
            val name = info.name ?: return@withContext AppResult.Failure(
                AppError("Channel has no name for channelId=\"$channelId\""),
            )
            val channel = Channel(
                id = channelId,
                name = name,
                avatarUrl = bestThumbnailUrl(info.avatars ?: emptyList()),
                bannerUrl = bestThumbnailUrl(info.banners ?: emptyList()),
                subscriberCount = info.subscriberCount,
                description = info.description ?: "",
                isVerified = info.isVerified,
            )
            val videosTab = (info.tabs ?: emptyList()).firstOrNull { tab ->
                tab.contentFilters?.contains(ChannelTabs.VIDEOS) == true
            }
            val videos = if (videosTab == null) {
                emptyList()
            } else {
                val tabInfo = ChannelTabInfo.getInfo(service, videosTab)
                (tabInfo.relatedItems ?: emptyList())
                    .filterIsInstance<StreamInfoItem>()
                    .mapNotNull(::toVideo)
                    // 0.20.2: newest upload first ("posted now, then 1 min ago, then 2 min ago…").
                    // YouTube's Videos tab is *usually* already in that order, but not reliably —
                    // it promotes pinned and popular uploads — and the subscriptions feed builds on
                    // this same call, so sorting here fixes the channel screen and the home feed at
                    // once. Videos whose upload date didn't parse sort last rather than to the top.
                    .sortedWith(compareByDescending(nullsLast()) { it.uploadedAtMillis })
            }
            AppResult.Success(ChannelContent(channel, videos))
        } catch (e: IOException) {
            AppResult.Failure(AppError("Failed to fetch channel channelId=\"$channelId\"", e))
        } catch (e: ExtractionException) {
            if (classifyExtractionFailure(e) == NetworkFailureKind.BOT_CHECK) streamInfoCache.noteBotCheck()
            AppResult.Failure(AppError("Failed to fetch channel channelId=\"$channelId\"", e))
        }
    }

    /**
     * Fetches the player screen's rich info-panel payload for [videoId] via
     * [StreamInfo.getInfo] -- the same NewPipeExtractor entry point [NewPipeStreamResolver] calls
     * to resolve the actual playable stream URL for the same video.
     *
     * **The double-fetch is gone (Round 26).** This used to call `StreamInfo.getInfo()` directly,
     * which meant opening a video fired two independent requests for the same id — one here for the
     * info panel, one in [NewPipeStreamResolver] for the playable stream. The old comment here called
     * that an acceptable tradeoff. It wasn't: YouTube throttles repeated identical requests, and the
     * second one was the one that got refused, which is why the owner saw a video playing happily
     * with "Failed to fetch video details" printed under it. Both paths now go through
     * [StreamInfoCache], which collapses concurrent callers into one request, caches the result
     * briefly, and retries genuine transient failures.
     *
     * The actual field-by-field mapping (including the "unknown" `-1` sentinel handling and the
     * null-title drop) lives in the pure, directly-unit-testable [toVideoDetails] -- this method's
     * own job is just the network call plus [IOException]/[ExtractionException] handling, the same
     * split every other method in this class uses between "fetch" and "map".
     */
    override suspend fun fetchVideoDetails(videoId: String): AppResult<VideoDetails> =
        withContext(Dispatchers.IO) {
            val streamInfo = streamInfoCache.get(videoId)
                .getOrElse { error ->
                    return@withContext AppResult.Failure(
                        AppError(
                            videoDetailsErrorMessage(error, vpnState.isActive()),
                            error as? Exception,
                            videoDetailsErrorHeadline(error),
                            // Carried so the screen can show this in the app's language (AppError).
                            classifyExtractionFailure(error),
                        ),
                    )
                }
            val details = toVideoDetails(videoId, streamInfo, ::toVideo)
            if (details == null) {
                AppResult.Failure(AppError("This video didn't come back with any details."))
            } else {
                AppResult.Success(details)
            }
        }

    /**
     * Fetches the first page of top-level comments for [videoId] via [CommentsInfo.getInfo].
     * [CommentsInfo.isCommentsDisabled] -- true for a video whose uploader turned comments off,
     * rather than a genuine extraction error -- is folded into the same [AppResult.Failure] path as
     * an actual failure, matching [ContentSource.fetchComments]'s documented "both render the same"
     * contract; there's no dedicated "disabled" state for the UI to special-case. Per-item mapping
     * is delegated to the pure, directly-unit-testable [toCommentItem].
     */
    override suspend fun fetchComments(videoId: String): AppResult<List<CommentItem>> =
        withContext(Dispatchers.IO) {
            try {
                val watchUrl = "https://www.youtube.com/watch?v=$videoId"
                val commentsInfo = CommentsInfo.getInfo(ServiceList.YouTube, watchUrl)
                if (commentsInfo.isCommentsDisabled) {
                    AppResult.Failure(AppError("Comments are disabled for videoId=\"$videoId\""))
                } else {
                    val comments = (commentsInfo.relatedItems ?: emptyList()).mapNotNull(::toCommentItem)
                    AppResult.Success(comments)
                }
            } catch (e: IOException) {
                AppResult.Failure(AppError("Failed to fetch comments for videoId=\"$videoId\"", e))
            } catch (e: ExtractionException) {
                AppResult.Failure(AppError("Failed to fetch comments for videoId=\"$videoId\"", e))
            }
        }

    /**
     * Fetches a single category kiosk's first page of videos, catching (rather than propagating)
     * [IOException]/[ExtractionException] so one bad category can't fail the whole [fetchHome]
     * call -- see the aggregation logic there.
     */
    private fun fetchKiosk(service: StreamingService, kioskId: String): Result<List<Video>> = try {
        val kioskExtractor = service.kioskList.getExtractorById(kioskId, null)
        kioskExtractor.fetchPage()
        // The concrete kiosk extractors are all `KioskExtractor<StreamInfoItem>`, but
        // `getExtractorById()` returns a raw (unparameterized) `KioskExtractor`, so filtering
        // defensively here (rather than trusting the erased/raw item type) is both necessary from
        // Kotlin's point of view and matches this app's `search` handling.
        val items = kioskExtractor.initialPage.items
        Result.success(items.filterIsInstance<StreamInfoItem>().mapNotNull(::toVideo))
    } catch (e: IOException) {
        Result.failure(e)
    } catch (e: ExtractionException) {
        Result.failure(e)
    }

    private fun toVideo(item: StreamInfoItem): Video? {
        val videoId = videoIdFromYoutubeUrl(item.url) ?: return null
        // item.name is a Java-interop platform type (nullability unknown to Kotlin). Assigning a
        // null straight into Video.title (a non-null String) triggers Kotlin's constructor
        // null-check intrinsic -> an uncaught crash, exactly for a degraded/partially-extractable
        // item (age/region-restricted, etc.) that this app's real-network path can surface. Drop
        // such an item rather than crash -- a video we can't even name isn't worth a blank row.
        val title = item.name ?: return null
        return Video(
            id = videoId,
            title = title,
            channelName = item.uploaderName ?: "",
            thumbnailUrl = bestThumbnailUrl(item.thumbnails),
            // NewPipeExtractor reports -1 for unknown/livestream durations; floor to 0 so it never
            // renders as a negative time now that BrowseScreen shows a mm:ss duration label.
            durationSeconds = item.duration.toInt().coerceAtLeast(0),
            // Every getter below is a Java-interop platform type -- nullable-safe per the class-level
            // rationale on item.name above, even where NewPipeExtractor's own field is non-null by
            // convention in practice.
            channelId = item.uploaderUrl,
            channelAvatarUrl = bestThumbnailUrl(item.uploaderAvatars ?: emptyList()),
            viewCount = item.viewCount.takeIf { it >= 0 },
            uploadedText = item.textualUploadDate,
            uploadedAtMillis = uploadedAtMillis(item.uploadDate),
        )
    }

    // ---------------------------------------------------------------------------
    // NourTube 4: the tabbed channel page (header + Videos/Shorts/Live/Playlists)
    // and the YouTube playlist screen. Everything below is additive: the legacy
    // fetchChannel above keeps its exact contract for the subscriptions feed.
    // ---------------------------------------------------------------------------

    /** A [ChannelInfo] is reused for a few minutes: the header, fetchChannel and every tab's handler resolution all need the same payload, and re-asking YouTube for it per tab is exactly the request burst the bot-check work elsewhere in this file tries to avoid. */
    private data class CachedChannelInfo(val info: ChannelInfo, val fetchedAtMs: Long)

    private val channelInfoCache = mutableMapOf<String, CachedChannelInfo>()

    /** A tab's pagination session: its link handler plus the opaque continuation [Page]. */
    private data class TabSession(val handler: ListLinkHandler, var nextPage: Page?)

    private val tabSessions = mutableMapOf<String, TabSession>()

    /** Playlist pagination continuations, keyed by playlist URL. */
    private val playlistNextPages = mutableMapOf<String, Page?>()

    private fun channelInfo(channelId: String): ChannelInfo {
        val now = System.currentTimeMillis()
        synchronized(channelInfoCache) {
            val hit = channelInfoCache[channelId]
            if (hit != null && now - hit.fetchedAtMs < CHANNEL_INFO_TTL_MS) return hit.info
        }
        val info = ChannelInfo.getInfo(ServiceList.YouTube, channelId)
        synchronized(channelInfoCache) { channelInfoCache[channelId] = CachedChannelInfo(info, now) }
        return info
    }

    /** The bot-check cooldown as an [AppError], or null when extraction may proceed. */
    private fun botCheckError(): AppError? =
        if (streamInfoCache.isBotCheckCoolingDown()) {
            AppError(
                networkFailureMessage(NetworkFailureKind.BOT_CHECK, vpnState.isActive()),
                BotCheckCooldownException(),
                networkFailureHeadline(NetworkFailureKind.BOT_CHECK),
                NetworkFailureKind.BOT_CHECK,
            )
        } else {
            null
        }

    private fun noteBotCheckIfNeeded(error: Throwable) {
        if (classifyExtractionFailure(error) == NetworkFailureKind.BOT_CHECK) streamInfoCache.noteBotCheck()
    }

    private fun tabKindOf(handler: ListLinkHandler): ChannelTabKind? {
        val filters = handler.contentFilters ?: return null
        return when {
            filters.contains(ChannelTabs.VIDEOS) -> ChannelTabKind.VIDEOS
            filters.contains(ChannelTabs.SHORTS) -> ChannelTabKind.SHORTS
            filters.contains(ChannelTabs.LIVESTREAMS) -> ChannelTabKind.LIVESTREAMS
            filters.contains(ChannelTabs.PLAYLISTS) -> ChannelTabKind.PLAYLISTS
            else -> null
        }
    }

    private fun tabSessionKey(channelId: String, tab: ChannelTabKind): String = "$channelId|${tab.name}"

    /** Finds (and remembers) the link handler for [tab] on this channel, or null when the channel has no such tab. */
    private fun resolveTabHandler(channelId: String, tab: ChannelTabKind): ListLinkHandler? {
        val key = tabSessionKey(channelId, tab)
        synchronized(tabSessions) { tabSessions[key]?.let { return it.handler } }
        val info = channelInfo(channelId)
        val handler = (info.tabs ?: emptyList()).firstOrNull { tabKindOf(it) == tab } ?: return null
        synchronized(tabSessions) { tabSessions[key] = TabSession(handler, null) }
        return handler
    }

    private fun mapTabItems(items: List<InfoItem>, hasMore: Boolean): ChannelTabContent =
        ChannelTabContent(
            videos = items.filterIsInstance<StreamInfoItem>().mapNotNull(::toVideo),
            playlists = items.filterIsInstance<PlaylistInfoItem>().mapNotNull { item ->
                val title = item.name ?: return@mapNotNull null
                val url = item.url ?: return@mapNotNull null
                ChannelPlaylist(
                    id = url,
                    title = title,
                    thumbnailUrl = bestThumbnailUrl(item.thumbnails ?: emptyList()),
                    videoCount = item.streamCount.takeIf { it > 0 } ?: -1L,
                    channelName = item.uploaderName ?: "",
                )
            },
            hasMore = hasMore,
        )

    override suspend fun fetchChannelHeader(channelId: String): AppResult<ChannelHeader> =
        withContext(Dispatchers.IO) {
            botCheckError()?.let { return@withContext AppResult.Failure(it) }
            try {
                val info = channelInfo(channelId)
                val name = info.name ?: return@withContext AppResult.Failure(
                    AppError("Channel has no name for channelId=\"$channelId\""),
                )
                val channel = Channel(
                    id = channelId,
                    name = name,
                    avatarUrl = bestThumbnailUrl(info.avatars ?: emptyList()),
                    bannerUrl = bestThumbnailUrl(info.banners ?: emptyList()),
                    subscriberCount = info.subscriberCount,
                    description = info.description ?: "",
                    isVerified = info.isVerified,
                )
                val present = (info.tabs ?: emptyList()).mapNotNull { tabKindOf(it) }.toSet()
                // Canonical display order, whatever order the extractor listed the tabs in.
                val ordered = TAB_DISPLAY_ORDER.filter { it in present }
                // Remember the handlers so opening a tab doesn't re-fetch the channel info.
                synchronized(tabSessions) {
                    (info.tabs ?: emptyList()).forEach { handler ->
                        val kind = tabKindOf(handler) ?: return@forEach
                        val key = tabSessionKey(channelId, kind)
                        if (tabSessions[key] == null) tabSessions[key] = TabSession(handler, null)
                    }
                }
                AppResult.Success(ChannelHeader(channel, ordered))
            } catch (e: IOException) {
                AppResult.Failure(AppError("Failed to fetch channel header channelId=\"$channelId\"", e))
            } catch (e: ExtractionException) {
                noteBotCheckIfNeeded(e)
                AppResult.Failure(AppError("Failed to fetch channel header channelId=\"$channelId\"", e))
            }
        }

    override suspend fun fetchChannelTab(
        channelId: String,
        tab: ChannelTabKind,
        loadMore: Boolean,
    ): AppResult<ChannelTabContent> = withContext(Dispatchers.IO) {
        botCheckError()?.let { return@withContext AppResult.Failure(it) }
        try {
            val service = ServiceList.YouTube
            val key = tabSessionKey(channelId, tab)
            if (!loadMore) {
                val handler = resolveTabHandler(channelId, tab)
                    ?: return@withContext AppResult.Success(ChannelTabContent())
                val tabInfo = ChannelTabInfo.getInfo(service, handler)
                synchronized(tabSessions) { tabSessions[key] = TabSession(handler, tabInfo.nextPage) }
                AppResult.Success(mapTabItems(tabInfo.relatedItems ?: emptyList(), tabInfo.nextPage != null))
            } else {
                val session = synchronized(tabSessions) { tabSessions[key] }
                    ?: return@withContext AppResult.Success(ChannelTabContent())
                val page = session.nextPage
                    ?: return@withContext AppResult.Success(ChannelTabContent())
                val itemsPage = ChannelTabInfo.getMoreItems(service, session.handler, page)
                synchronized(tabSessions) { session.nextPage = itemsPage.nextPage }
                AppResult.Success(mapTabItems(itemsPage.items ?: emptyList(), itemsPage.nextPage != null))
            }
        } catch (e: IOException) {
            AppResult.Failure(AppError("Failed to fetch channel tab $tab channelId=\"$channelId\"", e))
        } catch (e: ExtractionException) {
            noteBotCheckIfNeeded(e)
            AppResult.Failure(AppError("Failed to fetch channel tab $tab channelId=\"$channelId\"", e))
        }
    }

    override suspend fun fetchPlaylist(playlistUrl: String, loadMore: Boolean): AppResult<PlaylistContent> =
        withContext(Dispatchers.IO) {
            botCheckError()?.let { return@withContext AppResult.Failure(it) }
            try {
                val service = ServiceList.YouTube
                if (!loadMore) {
                    val info = PlaylistInfo.getInfo(service, playlistUrl)
                    synchronized(playlistNextPages) { playlistNextPages[playlistUrl] = info.nextPage }
                    AppResult.Success(
                        PlaylistContent(
                            title = info.name ?: "",
                            channelName = info.uploaderName ?: "",
                            thumbnailUrl = bestThumbnailUrl(info.thumbnails ?: emptyList()),
                            videoCount = info.streamCount.takeIf { it > 0 } ?: -1L,
                            videos = (info.relatedItems ?: emptyList()).mapNotNull(::toVideo),
                            hasMore = info.nextPage != null,
                        ),
                    )
                } else {
                    val page = synchronized(playlistNextPages) { playlistNextPages[playlistUrl] }
                        ?: return@withContext AppResult.Success(PlaylistContent(title = "", channelName = "", thumbnailUrl = ""))
                    val itemsPage = PlaylistInfo.getMoreItems(service, playlistUrl, page)
                    synchronized(playlistNextPages) { playlistNextPages[playlistUrl] = itemsPage.nextPage }
                    AppResult.Success(
                        PlaylistContent(
                            title = "",
                            channelName = "",
                            thumbnailUrl = "",
                            videos = (itemsPage.items ?: emptyList()).mapNotNull(::toVideo),
                            hasMore = itemsPage.nextPage != null,
                        ),
                    )
                }
            } catch (e: IOException) {
                AppResult.Failure(AppError("Failed to fetch playlist \"$playlistUrl\"", e))
            } catch (e: ExtractionException) {
                noteBotCheckIfNeeded(e)
                AppResult.Failure(AppError("Failed to fetch playlist \"$playlistUrl\"", e))
            }
        }

    /**
     * The channel's real Home tab (featured video + shelves in YouTube's order) — delegated to
     * [YoutubeChannelHome], which rides the extractor's own browse helper. The UC id comes from
     * the channel URL when it carries one, else from the (cached) [ChannelInfo]'s own id.
     */
    override suspend fun fetchChannelHome(channelId: String): AppResult<ChannelHome> =
        withContext(Dispatchers.IO) {
            botCheckError()?.let { return@withContext AppResult.Failure(it) }
            try {
                val ucId = YoutubeChannelHome.ucIdFrom(channelId)
                    ?: channelInfo(channelId).id
                    ?: return@withContext AppResult.Failure(
                        AppError("Could not resolve a channel id for channelId=\"$channelId\""),
                    )
                AppResult.Success(YoutubeChannelHome.fetch(ucId))
            } catch (e: IOException) {
                AppResult.Failure(AppError("Failed to fetch channel home channelId=\"$channelId\"", e))
            } catch (e: ExtractionException) {
                noteBotCheckIfNeeded(e)
                AppResult.Failure(AppError("Failed to fetch channel home channelId=\"$channelId\"", e))
            }
        }

    private companion object {
        /** How long a fetched [ChannelInfo] is reused across the header/tab calls (see [channelInfoCache]). */
        const val CHANNEL_INFO_TTL_MS = 300_000L

        /** The channel page's tab display order. */
        val TAB_DISPLAY_ORDER = listOf(
            ChannelTabKind.VIDEOS,
            ChannelTabKind.SHORTS,
            ChannelTabKind.LIVESTREAMS,
            ChannelTabKind.PLAYLISTS,
        )
    }
}
