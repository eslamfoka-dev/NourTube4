package com.nourtube.app.feature.downloads.bulk

/**
 * INTEGRATION FILE — needs a compile check by whoever merges (manager).
 *
 * Written against the NewPipeExtractor version already in the project
 * (gradle/libs.versions.toml: newpipeExtractor = "v0.27.1", used by
 * extractor-impl) and the call patterns already in
 * extractor-impl `NewPipeContentSource` (ChannelInfo.getInfo /
 * ChannelTabInfo.getInfo / StreamInfoItem mapping). It was NOT compiled or
 * run by Muse 2: the NourTube4 repo is not publicly visible and no local
 * copy exists here, and repo code is static-read only without Islam's
 * direct approval. Treat every NewPipe call below as "verify on merge".
 *
 * What is missing in the current code (verified by reading, mirror
 * Eslamfoka/NourTube2 @ efe4573):
 * - extractor-api `ContentSource` has NO playlist method at all, and search
 *   explicitly discards playlist/channel results
 *   (NewPipeContentSource.search filters to StreamInfoItem only).
 * - `fetchChannel` reads ONE Videos-tab page; there is no getMoreItems /
 *   nextPage usage anywhere in the codebase (grep: zero hits), so a channel
 *   list today is capped at the first page (~30 items), far from 200.
 * - The yt-dlp path actively disables playlists: YtDlpEngine adds
 *   `--no-playlist` in both probe and download options, so the link
 *   analyzer cannot flatten a playlist either. If the team prefers yt-dlp
 *   `--flat-playlist --dump-json` for this, only this file changes; the
 *   selection core and screen stay as-is.
 *
 * Sketch of the intended implementation (uncomment after verifying the
 * extractor API signatures on merge):
 *
 * class NewPipePlaylistFlatSource(
 *     private val toVideo: (StreamInfoItem) -> Video?,
 * ) : FlatListSource {
 *     private var playlistUrl: String = ""
 *     private var nextPage: Page? = null
 *
 *     override suspend fun firstPage(url: String): FlatPage =
 *         withContext(Dispatchers.IO) {
 *             playlistUrl = url
 *             val info = PlaylistInfo.getInfo(ServiceList.YouTube, url)
 *             nextPage = info.nextPage
 *             FlatPage(
 *                 title = info.name ?: "",
 *                 videos = info.relatedItems
 *                     .filterIsInstance<StreamInfoItem>()
 *                     .mapNotNull(toVideo),
 *                 // Entries the extractor could not resolve (private/deleted)
 *                 // surface as items with blank name/url in a playlist; collect
 *                 // their ids into unavailableIds instead of dropping silently.
 *                 hasMore = nextPage != null,
 *             )
 *         }
 *
 *     override suspend fun nextPage(): FlatPage = withContext(Dispatchers.IO) {
 *         val page = nextPage ?: return@withContext FlatPage("", emptyList())
 *         val more = PlaylistInfo.getMoreItems(ServiceList.YouTube, playlistUrl, page)
 *         nextPage = more.nextPage
 *         FlatPage(
 *             title = "",
 *             videos = more.items.filterIsInstance<StreamInfoItem>().mapNotNull(toVideo),
 *             hasMore = nextPage != null,
 *         )
 *     }
 * }
 *
 * Channel variant: same shape over the Videos tab the app already resolves
 * in fetchChannel (ChannelInfo.getInfo -> tabs -> ChannelTabs.VIDEOS ->
 * ChannelTabInfo.getInfo), then ChannelTabInfo.getMoreItems(service,
 * videosTab, page) for subsequent pages. Keep the existing newest-first
 * sort ONLY for the browse screen; for bulk download keep source order so
 * "first 200" means the channel's own order — decision for Islam/manager,
 * flagged in README.
 *
 * Live entries: StreamInfoItem.streamType == StreamType.LIVE_STREAM ->
 * put the id in FlatPage.liveIds so the row renders disabled as "live".
 */
