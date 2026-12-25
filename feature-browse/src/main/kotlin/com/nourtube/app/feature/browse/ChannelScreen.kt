package com.nourtube.app.feature.browse

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.nourtube.app.core.model.ChannelHome
import com.nourtube.app.core.model.ChannelPlaylist
import com.nourtube.app.core.model.ChannelTabKind
import com.nourtube.app.core.model.Video
import com.nourtube.app.core.ui.components.VideoCard
import com.nourtube.app.core.ui.components.formatVideoDuration
import com.nourtube.app.core.ui.components.formatViewCount

/**
 * Channel screen (NourTube 4): back/search bar, a full header (banner, avatar, name + verified
 * badge, subscriber count, description, Subscribe toggle), then the channel's own tabs —
 * Home plus whichever of Videos/Shorts/Live/Playlists the channel actually has — like the real
 * YouTube app. Home mirrors the channel's real YouTube home (featured video + shelves in the
 * owner's order) with a locally composed fallback when that fetch is unavailable. A tab the
 * channel doesn't have is never shown; each tab loads lazily on first open and keeps its own
 * cached state in [ChannelViewModel]. The Videos tab and the fallback's "latest" section render
 * from the legacy `videos` flow (fetchChannel), so the page works exactly as before even when
 * the header/tab payload fails.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ChannelScreen(
    viewModel: ChannelViewModel = hiltViewModel(),
    onVideoClick: (String) -> Unit,
    onVideoOptions: (Video) -> Unit,
    onBack: () -> Unit,
    onSearch: () -> Unit = {},
    onPlaylistClick: (ChannelPlaylist) -> Unit = {},
) {
    val channel by viewModel.channel.collectAsStateWithLifecycle()
    val videos by viewModel.videos.collectAsStateWithLifecycle()
    val isSubscribed by viewModel.isSubscribed.collectAsStateWithLifecycle()
    val errorMessage by viewModel.errorMessage.collectAsStateWithLifecycle()
    val isRefreshing by viewModel.isRefreshing.collectAsStateWithLifecycle()
    val availableTabs by viewModel.availableTabs.collectAsStateWithLifecycle()
    val selectedTab by viewModel.selectedTab.collectAsStateWithLifecycle()
    val tabStates by viewModel.tabStates.collectAsStateWithLifecycle()
    val homeState by viewModel.homeState.collectAsStateWithLifecycle()

    PullToRefreshBox(isRefreshing = isRefreshing, onRefresh = viewModel::refresh) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.browse_back))
                }
                Spacer(Modifier.weight(1f))
                // Round 24: search from inside a channel page.
                IconButton(onClick = onSearch) {
                    Icon(Icons.Filled.Search, contentDescription = stringResource(R.string.browse_search))
                }
            }

            val loadedChannel = channel
            if (loadedChannel != null) {
                if (loadedChannel.bannerUrl.isNotBlank()) {
                    AsyncImage(
                        model = loadedChannel.bannerUrl,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxWidth().height(84.dp),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AsyncImage(
                        model = loadedChannel.avatarUrl,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.size(64.dp).clip(CircleShape),
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = loadedChannel.name,
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            if (loadedChannel.isVerified) {
                                Spacer(modifier = Modifier.width(4.dp))
                                Icon(
                                    Icons.Outlined.CheckCircle,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        if (loadedChannel.subscriberCount >= 0) {
                            Text(
                                text = stringResource(
                                    R.string.browse_channel_subscribers,
                                    formatViewCount(loadedChannel.subscriberCount),
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Button(onClick = viewModel::toggleSubscription) {
                        Text(stringResource(if (isSubscribed) R.string.browse_unsubscribe else R.string.browse_subscribe))
                    }
                }
                if (loadedChannel.description.isNotBlank()) {
                    Text(
                        text = loadedChannel.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                }
            }

            val message = errorMessage
            if (message != null) {
                Text(
                    text = message,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(16.dp),
                )
            }

            if (availableTabs.isNotEmpty()) {
                val tabLabels = listOf<Pair<ChannelTabKind?, String>>(
                    null to stringResource(R.string.browse_tab_home),
                ) + availableTabs.map { tab ->
                    tab to stringResource(
                        when (tab) {
                            ChannelTabKind.VIDEOS -> R.string.browse_tab_videos
                            ChannelTabKind.SHORTS -> R.string.browse_tab_shorts
                            ChannelTabKind.LIVESTREAMS -> R.string.browse_tab_live
                            ChannelTabKind.PLAYLISTS -> R.string.browse_tab_playlists
                        },
                    )
                }
                val selectedIndex = tabLabels.indexOfFirst { it.first == selectedTab }.coerceAtLeast(0)
                ScrollableTabRow(selectedTabIndex = selectedIndex, edgePadding = 8.dp) {
                    tabLabels.forEach { (tab, label) ->
                        Tab(
                            selected = selectedTab == tab,
                            onClick = { viewModel.selectTab(tab) },
                            text = { Text(label) },
                        )
                    }
                }
            }

            when (val tab = selectedTab) {
                null -> ChannelHomeContent(
                    homeState = homeState,
                    videos = videos,
                    shortsState = tabStates[ChannelTabKind.SHORTS],
                    playlistsState = tabStates[ChannelTabKind.PLAYLISTS],
                    onVideoClick = onVideoClick,
                    onVideoOptions = onVideoOptions,
                    onPlaylistClick = onPlaylistClick,
                    modifier = Modifier.weight(1f),
                )
                ChannelTabKind.VIDEOS -> LazyColumn(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    items(videos) { video ->
                        VideoCard(
                            video = video,
                            onClick = { onVideoClick(video.id) },
                            onLongPress = { onVideoOptions(video) },
                            onOptionsClick = { onVideoOptions(video) },
                        )
                    }
                }
                ChannelTabKind.SHORTS -> {
                    val state = tabStates[ChannelTabKind.SHORTS] ?: ChannelTabUiState()
                    TabStateBox(state = state, modifier = Modifier.weight(1f)) {
                        Column(modifier = Modifier.fillMaxSize()) {
                            LazyVerticalGrid(
                                columns = GridCells.Fixed(3),
                                contentPadding = PaddingValues(8.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.weight(1f).fillMaxWidth(),
                            ) {
                                gridItems(state.videos) { video ->
                                    ShortCard(
                                        video = video,
                                        onClick = { onVideoClick(video.id) },
                                        onLongClick = { onVideoOptions(video) },
                                    )
                                }
                            }
                            LoadMoreFooter(
                                state = state,
                                onLoadMore = { viewModel.loadMore(ChannelTabKind.SHORTS) },
                            )
                        }
                    }
                }
                ChannelTabKind.LIVESTREAMS -> {
                    val state = tabStates[ChannelTabKind.LIVESTREAMS] ?: ChannelTabUiState()
                    TabStateBox(state = state, modifier = Modifier.weight(1f)) {
                        LazyColumn(modifier = Modifier.fillMaxSize()) {
                            items(state.videos) { video ->
                                VideoCard(
                                    video = video,
                                    onClick = { onVideoClick(video.id) },
                                    onLongPress = { onVideoOptions(video) },
                                    onOptionsClick = { onVideoOptions(video) },
                                )
                            }
                            item {
                                LoadMoreFooter(
                                    state = state,
                                    onLoadMore = { viewModel.loadMore(ChannelTabKind.LIVESTREAMS) },
                                )
                            }
                        }
                    }
                }
                ChannelTabKind.PLAYLISTS -> {
                    val state = tabStates[ChannelTabKind.PLAYLISTS] ?: ChannelTabUiState()
                    TabStateBox(state = state, modifier = Modifier.weight(1f)) {
                        LazyColumn(modifier = Modifier.fillMaxSize()) {
                            items(state.playlists) { playlist ->
                                PlaylistCard(
                                    playlist = playlist,
                                    onClick = { onPlaylistClick(playlist) },
                                )
                            }
                            item {
                                LoadMoreFooter(
                                    state = state,
                                    onLoadMore = { viewModel.loadMore(ChannelTabKind.PLAYLISTS) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * The Home tab's dispatcher: the channel's **real** YouTube home (featured video + shelves in
 * the owner's order) whenever it arrived with content; a spinner while it's still loading; and
 * the locally composed home ([ComposedHomeContent]) only as a fallback when the real fetch
 * failed or came back empty — the real home is the primary source (owner's decision), the
 * composed one just keeps Home from ever being a dead end.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChannelHomeContent(
    homeState: ChannelHomeUiState,
    videos: List<Video>,
    shortsState: ChannelTabUiState?,
    playlistsState: ChannelTabUiState?,
    onVideoClick: (String) -> Unit,
    onVideoOptions: (Video) -> Unit,
    onPlaylistClick: (ChannelPlaylist) -> Unit,
    modifier: Modifier = Modifier,
) {
    val home = homeState.home
    when {
        home != null && home.hasContent -> RealHomeContent(
            home = home,
            onVideoClick = onVideoClick,
            onVideoOptions = onVideoOptions,
            onPlaylistClick = onPlaylistClick,
            modifier = modifier,
        )
        !homeState.loaded -> Box(
            modifier = modifier.fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) { CircularProgressIndicator(modifier = Modifier.padding(24.dp)) }
        else -> ComposedHomeContent(
            videos = videos,
            shortsState = shortsState,
            playlistsState = playlistsState,
            onVideoClick = onVideoClick,
            onVideoOptions = onVideoOptions,
            onPlaylistClick = onPlaylistClick,
            modifier = modifier,
        )
    }
}

/** The real YouTube channel home: featured video first, then the owner's shelves in served order. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RealHomeContent(
    home: ChannelHome,
    onVideoClick: (String) -> Unit,
    onVideoOptions: (Video) -> Unit,
    onPlaylistClick: (ChannelPlaylist) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(modifier = modifier.fillMaxWidth()) {
        home.featuredVideo?.let { featured ->
            item {
                FeaturedVideoCard(
                    video = featured,
                    onClick = { onVideoClick(featured.id) },
                )
            }
        }
        home.sections.forEach { section ->
            if (section.videos.isNotEmpty()) {
                item {
                    if (section.title.isNotBlank()) {
                        Text(
                            text = section.title,
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(section.videos) { video ->
                            if (section.portraitThumbs) {
                                ShortCard(
                                    video = video,
                                    onClick = { onVideoClick(video.id) },
                                    onLongClick = { onVideoOptions(video) },
                                    modifier = Modifier.width(110.dp),
                                )
                            } else {
                                ShelfVideoCard(
                                    video = video,
                                    onClick = { onVideoClick(video.id) },
                                    onLongClick = { onVideoOptions(video) },
                                    modifier = Modifier.width(160.dp),
                                )
                            }
                        }
                    }
                }
            }
            if (section.playlists.isNotEmpty()) {
                item {
                    if (section.title.isNotBlank() && section.videos.isEmpty()) {
                        Text(
                            text = section.title,
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(section.playlists) { playlist ->
                            PlaylistCard(
                                playlist = playlist,
                                onClick = { onPlaylistClick(playlist) },
                                modifier = Modifier.width(200.dp),
                            )
                        }
                    }
                }
            }
        }
        item { Spacer(modifier = Modifier.height(16.dp)) }
    }
}

/** The channel trailer / featured video block at the top of the real home: big thumbnail with a play badge, then the title. */
@Composable
private fun FeaturedVideoCard(
    video: Video,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth().clickable(onClick = onClick).padding(16.dp),
    ) {
        Box(
            modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)),
        ) {
            AsyncImage(
                model = video.thumbnailUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.55f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Filled.PlayArrow,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(36.dp),
                )
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = video.title,
            style = MaterialTheme.typography.titleMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        val meta = listOfNotNull(
            video.viewCount?.let {
                stringResource(com.nourtube.app.core.ui.R.string.cui_views, formatViewCount(it))
            },
            video.uploadedText,
        )
        if (meta.isNotEmpty()) {
            Text(
                text = meta.joinToString(" • "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** A compact landscape video card for a home shelf row: 16:9 thumbnail with a duration badge, title, channel. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ShelfVideoCard(
    video: Video,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick),
    ) {
        Box(
            modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)),
        ) {
            AsyncImage(
                model = video.thumbnailUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            if (video.durationSeconds > 0) {
                Text(
                    text = formatVideoDuration(video.durationSeconds),
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(4.dp)
                        .background(Color.Black.copy(alpha = 0.75f), RoundedCornerShape(4.dp))
                        .padding(horizontal = 4.dp, vertical = 1.dp),
                )
            }
        }
        Text(
            text = video.title,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 4.dp),
        )
        if (video.channelName.isNotBlank()) {
            Text(
                text = video.channelName,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** The composed Home fallback (latest videos + Shorts + Playlists sections), used only when the real home is unavailable. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ComposedHomeContent(
    videos: List<Video>,
    shortsState: ChannelTabUiState?,
    playlistsState: ChannelTabUiState?,
    onVideoClick: (String) -> Unit,
    onVideoOptions: (Video) -> Unit,
    onPlaylistClick: (ChannelPlaylist) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(modifier = modifier.fillMaxWidth()) {
        if (videos.isNotEmpty()) {
            item {
                Text(
                    text = stringResource(R.string.browse_channel_latest),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            items(videos.take(10)) { video ->
                VideoCard(
                    video = video,
                    onClick = { onVideoClick(video.id) },
                    onLongPress = { onVideoOptions(video) },
                    onOptionsClick = { onVideoOptions(video) },
                )
            }
        }
        if (shortsState != null && shortsState.videos.isNotEmpty()) {
            item {
                Text(
                    text = stringResource(R.string.browse_tab_shorts),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(shortsState.videos.take(12)) { video ->
                        ShortCard(
                            video = video,
                            onClick = { onVideoClick(video.id) },
                            onLongClick = { onVideoOptions(video) },
                            modifier = Modifier.width(110.dp),
                        )
                    }
                }
            }
        }
        if (playlistsState != null && playlistsState.playlists.isNotEmpty()) {
            item {
                Text(
                    text = stringResource(R.string.browse_tab_playlists),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(playlistsState.playlists.take(12)) { playlist ->
                        PlaylistCard(
                            playlist = playlist,
                            onClick = { onPlaylistClick(playlist) },
                            modifier = Modifier.width(200.dp),
                        )
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }
}

/** Renders a tab's loading / error / empty states, or [content] once it has items. */
@Composable
private fun TabStateBox(
    state: ChannelTabUiState,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val hasItems = state.videos.isNotEmpty() || state.playlists.isNotEmpty()
    when {
        hasItems -> Box(modifier = modifier) { content() }
        state.isLoading || !state.loaded -> Box(
            modifier = modifier.fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) { CircularProgressIndicator(modifier = Modifier.padding(24.dp)) }
        state.errorMessage != null -> Text(
            text = state.errorMessage,
            color = MaterialTheme.colorScheme.error,
            modifier = modifier.padding(16.dp),
        )
        else -> Text(
            text = stringResource(R.string.browse_channel_no_content),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = modifier.padding(16.dp),
        )
    }
}

/** The "load more" footer for a paginated tab: a spinner while a page is in flight, else a button while more pages exist. */
@Composable
private fun LoadMoreFooter(state: ChannelTabUiState, onLoadMore: () -> Unit) {
    when {
        state.isLoading && state.loaded -> Box(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) { CircularProgressIndicator(modifier = Modifier.padding(16.dp)) }
        state.hasMore -> Box(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            TextButton(onClick = onLoadMore) {
                Text(stringResource(R.string.browse_channel_load_more))
            }
        }
    }
}

/** A portrait Shorts card: 3:4 thumbnail with the title under it. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ShortCard(
    video: Video,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick),
    ) {
        AsyncImage(
            model = video.thumbnailUrl,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxWidth().aspectRatio(3f / 4f).clip(RoundedCornerShape(8.dp)),
        )
        Text(
            text = video.title,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

/** A playlist card: 16:9 thumbnail with a video-count badge, title and channel under/beside it. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PlaylistCard(
    playlist: ChannelPlaylist,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .combinedClickable(onClick = onClick, onLongClick = null)
            .padding(8.dp),
    ) {
        Box(
            modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)),
        ) {
            AsyncImage(
                model = playlist.thumbnailUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            if (playlist.videoCount > 0) {
                Text(
                    text = stringResource(R.string.browse_playlist_video_count, playlist.videoCount.toInt()),
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(6.dp)
                        .background(Color.Black.copy(alpha = 0.75f), RoundedCornerShape(4.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        }
        Text(
            text = playlist.title,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp),
        )
        if (playlist.channelName.isNotBlank()) {
            Text(
                text = playlist.channelName,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
