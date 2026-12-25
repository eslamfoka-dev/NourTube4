package com.nourtube.app.feature.browse

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nourtube.app.core.common.AppResult
import com.nourtube.app.core.model.Channel
import com.nourtube.app.core.model.ChannelHome
import com.nourtube.app.core.model.ChannelPlaylist
import com.nourtube.app.core.model.ChannelTabKind
import com.nourtube.app.core.model.Video
import com.nourtube.app.extractor.api.ContentSource
import com.nourtube.app.library.api.SubscribedChannel
import com.nourtube.app.library.api.SubscriptionsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

private const val NAV_ARG_CHANNEL_ID = "channelId"

/**
 * One channel tab's own little state machine (NourTube 4). Each tab loads lazily on first open,
 * keeps its items cached in the ViewModel (so switching away and back costs no request), and
 * paginates independently. [loaded] distinguishes "never fetched" from "fetched and empty".
 */
data class ChannelTabUiState(
    val videos: List<Video> = emptyList(),
    val playlists: List<ChannelPlaylist> = emptyList(),
    val hasMore: Boolean = false,
    val isLoading: Boolean = false,
    val loaded: Boolean = false,
    val errorMessage: String? = null,
)

/**
 * The Home tab's state (NourTube 4). [home] is the channel's *real* YouTube home (featured video
 * + shelves in the owner's order) once [ChannelHome.hasContent] data arrived; when the fetch
 * fails or comes back empty, [loaded] still flips true and the screen falls back to a locally
 * composed home from the other tabs — the real home is the primary source, never a hard
 * dependency.
 */
data class ChannelHomeUiState(
    val home: ChannelHome? = null,
    val isLoading: Boolean = false,
    val loaded: Boolean = false,
    val errorMessage: String? = null,
)

/**
 * Channel screen's view model: the channel's own metadata + uploads (from
 * [ContentSource.fetchChannel]), and subscribe/unsubscribe state backed by
 * [SubscriptionsRepository].
 *
 * `channelId` arrives as the `channel/{channelId}` nav argument (per the plan's channel-id
 * convention -- `channelId` is the canonical channel URL, which can contain characters a nav
 * route segment can't, so the caller ([SubscriptionsScreen]'s `onChannelClick`) URL-encodes it
 * when building the route). Navigation Component already Uri-decodes route arguments before they
 * reach [SavedStateHandle], so it's read here as-is -- decoding it again would corrupt a
 * channelId containing a literal '+' and can throw on a literal '%'.
 */
@HiltViewModel
class ChannelViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val contentSource: ContentSource,
    private val subscriptionsRepository: SubscriptionsRepository,
) : ViewModel() {

    private val channelId: String = checkNotNull(savedStateHandle.get<String>(NAV_ARG_CHANNEL_ID)) {
        "ChannelViewModel requires a '$NAV_ARG_CHANNEL_ID' navigation argument"
    }

    private val _channel = MutableStateFlow<Channel?>(null)
    val channel: StateFlow<Channel?> = _channel.asStateFlow()

    private val _videos = MutableStateFlow<List<Video>>(emptyList())
    val videos: StateFlow<List<Video>> = _videos.asStateFlow()

    /** Set to a user-facing message when [ContentSource.fetchChannel] fails outright, `null` otherwise. */
    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    /** Live subscribe/unsubscribe state for this channel, reflecting [SubscriptionsRepository] directly. */
    val isSubscribed: StateFlow<Boolean> = subscriptionsRepository.isSubscribed(channelId)
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    private val _isRefreshing = MutableStateFlow(false)

    /** True during a pull-to-refresh re-fetch (Round 9) -- drives [ChannelScreen]'s spinner. */
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    // ---- NourTube 4: the tabbed channel page -----------------------------------
    // The legacy flows above (channel/videos/errorMessage, fed by fetchChannel) are untouched —
    // the Videos tab and the Home tab's "latest" section render from them. What follows adds the
    // rich header + the remaining tabs (Shorts / Live / Playlists), each fetched lazily.

    private val _availableTabs = MutableStateFlow<List<ChannelTabKind>>(emptyList())

    /** The tabs this channel actually has, in display order. Empty until the header loads. */
    val availableTabs: StateFlow<List<ChannelTabKind>> = _availableTabs.asStateFlow()

    private val _selectedTab = MutableStateFlow<ChannelTabKind?>(null)

    /** The open tab; `null` is the composed Home tab. Survives leaving/returning to the screen. */
    val selectedTab: StateFlow<ChannelTabKind?> = _selectedTab.asStateFlow()

    private val _tabStates = MutableStateFlow<Map<ChannelTabKind, ChannelTabUiState>>(emptyMap())

    /** Per-tab content state, keyed by tab. A missing entry means "never opened". */
    val tabStates: StateFlow<Map<ChannelTabKind, ChannelTabUiState>> = _tabStates.asStateFlow()

    private val _homeState = MutableStateFlow(ChannelHomeUiState(isLoading = true))

    /** The real Home tab's state — see [ChannelHomeUiState]. */
    val homeState: StateFlow<ChannelHomeUiState> = _homeState.asStateFlow()

    init {
        load()
        loadHeader()
        loadHome()
    }

    private fun load() {
        viewModelScope.launch {
            when (val result = contentSource.fetchChannel(channelId)) {
                is AppResult.Success -> {
                    _channel.value = result.value.channel
                    // v1.11.9: chronological, newest first. The extractor returns a channel's
                    // uploads tab in whatever order the page happened to carry -- which is usually
                    // but NOT reliably newest-first (pinned uploads, shorts/live shelves and
                    // "popular" sort orders all disturb it), and the screen was rendering that
                    // verbatim. Sorting here rather than in the extractor keeps the fix local to
                    // the screen that has the requirement.
                    //
                    // Applies identically whether or not the channel is subscribed, and does NOT
                    // filter by any window or cap: a channel page is the whole channel, unlike the
                    // subscriptions feed. Unknown upload dates sort last rather than being dropped.
                    _videos.value = result.value.videos.sortedByUploadDateDescNullsLast()
                    _errorMessage.value = null
                }
                is AppResult.Failure -> {
                    _errorMessage.value = result.error.message
                }
            }
            _isRefreshing.value = false
        }
    }

    /** Pull-to-refresh: re-fetches the channel's uploads (the user's example — see the channel's new videos). */
    fun refresh() {
        _isRefreshing.value = true
        // Tabs go back to "never opened" so the open one re-fetches fresh on its next load call.
        _tabStates.value = emptyMap()
        _homeState.value = ChannelHomeUiState(isLoading = true)
        load()
        loadHeader()
        loadHome()
    }

    /**
     * Fetches the rich header (banner/subscribers/description + which tabs exist). A failure is
     * silent: the page still works from [load]'s legacy payload, just without tabs — the header
     * is an enhancement, never a new way for the whole page to fail.
     */
    private fun loadHeader() {
        viewModelScope.launch {
            when (val result = contentSource.fetchChannelHeader(channelId)) {
                is AppResult.Success -> {
                    // The header's channel carries the rich fields; adopt it over load()'s copy.
                    _channel.value = result.value.channel
                    _availableTabs.value = result.value.tabs
                    // If the real Home already settled empty, the composed fallback can start now
                    // that the tab list is known (loadHome couldn't start it without the tabs).
                    if (_homeState.value.loaded && _homeState.value.home?.hasContent != true) {
                        ensureHomeSections()
                    }
                    // If a tab is already selected but was never loaded (e.g. a fast tap before
                    // the header arrived), load it now that we know it exists.
                    _selectedTab.value?.let { loadTab(it, loadMore = false) }
                }
                is AppResult.Failure -> Unit
            }
            _isRefreshing.value = false
        }
    }

    /** Opens [tab] (or Home for `null`), loading its first page if it was never loaded. */
    fun selectTab(tab: ChannelTabKind?) {
        _selectedTab.value = tab
        if (tab == null) {
            // Home itself loads at init; only the composed fallback needs a nudge, and only once
            // the real home is known to be empty.
            if (_homeState.value.loaded && _homeState.value.home?.hasContent != true) {
                ensureHomeSections()
            }
        } else {
            loadTab(tab, loadMore = false)
        }
    }

    /**
     * Fetches the channel's real Home tab (featured video + shelves in YouTube's order — the
     * owner's explicit choice). On failure or an empty result the state still settles, and the
     * composed fallback sections are kicked off so Home is never a dead end.
     */
    private fun loadHome() {
        viewModelScope.launch {
            when (val result = contentSource.fetchChannelHome(channelId)) {
                is AppResult.Success -> {
                    _homeState.value = ChannelHomeUiState(
                        home = result.value,
                        isLoading = false,
                        loaded = true,
                    )
                    if (!result.value.hasContent) ensureHomeSections()
                }
                is AppResult.Failure -> {
                    _homeState.value = ChannelHomeUiState(
                        isLoading = false,
                        loaded = true,
                        errorMessage = result.error.message,
                    )
                    ensureHomeSections()
                }
            }
        }
    }

    /**
     * The composed-home fallback: sections built from the other tabs' first pages, used only
     * when the real Home tab came back empty/unavailable. Loaded sequentially, not in parallel,
     * so the fallback never fires a burst of requests. The Videos section rides the legacy
     * [videos] flow, so only Shorts and Playlists need fetching here.
     */
    private fun ensureHomeSections() {
        val tabs = _availableTabs.value
        viewModelScope.launch {
            if (ChannelTabKind.SHORTS in tabs) loadTabInternal(ChannelTabKind.SHORTS, loadMore = false)
            if (ChannelTabKind.PLAYLISTS in tabs) loadTabInternal(ChannelTabKind.PLAYLISTS, loadMore = false)
        }
    }

    /** Loads the next page of [tab] when it has one and isn't already loading. */
    fun loadMore(tab: ChannelTabKind) {
        val state = _tabStates.value[tab] ?: return
        if (!state.hasMore || state.isLoading) return
        loadTab(tab, loadMore = true)
    }

    private fun loadTab(tab: ChannelTabKind, loadMore: Boolean) {
        viewModelScope.launch { loadTabInternal(tab, loadMore) }
    }

    private suspend fun loadTabInternal(tab: ChannelTabKind, loadMore: Boolean) {
        val current = _tabStates.value[tab] ?: ChannelTabUiState()
        if (current.isLoading) return
        if (!loadMore && current.loaded) return
        _tabStates.value = _tabStates.value + (tab to current.copy(isLoading = true, errorMessage = null))
        when (val result = contentSource.fetchChannelTab(channelId, tab, loadMore)) {
            is AppResult.Success -> {
                val latest = _tabStates.value[tab] ?: ChannelTabUiState()
                _tabStates.value = _tabStates.value + (tab to latest.copy(
                    videos = if (loadMore) latest.videos + result.value.videos else result.value.videos,
                    playlists = if (loadMore) latest.playlists + result.value.playlists else result.value.playlists,
                    hasMore = result.value.hasMore,
                    isLoading = false,
                    loaded = true,
                    errorMessage = null,
                ))
            }
            is AppResult.Failure -> {
                val latest = _tabStates.value[tab] ?: ChannelTabUiState()
                _tabStates.value = _tabStates.value + (tab to latest.copy(
                    isLoading = false,
                    loaded = true,
                    errorMessage = result.error.message,
                ))
            }
        }
    }

    /**
     * Toggles subscription state via [SubscriptionsRepository], based on [isSubscribed]'s current
     * value. Subscribing stores a [SubscribedChannel] built from the already-loaded [channel]
     * metadata (name/avatar) plus the current time -- a no-op if [channel] hasn't loaded yet (the
     * button that invokes this is only meaningfully shown once it has, since the header itself
     * needs that same metadata to render).
     */
    fun toggleSubscription() {
        viewModelScope.launch {
            if (isSubscribed.value) {
                subscriptionsRepository.unsubscribe(channelId)
            } else {
                val loadedChannel = _channel.value ?: return@launch
                subscriptionsRepository.subscribe(
                    SubscribedChannel(
                        channelId = channelId,
                        name = loadedChannel.name,
                        avatarUrl = loadedChannel.avatarUrl,
                        subscribedAtMillis = System.currentTimeMillis(),
                    ),
                )
            }
        }
    }
}
