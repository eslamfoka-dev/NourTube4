package com.nourtube.app.feature.browse

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nourtube.app.core.common.AppResult
import com.nourtube.app.core.model.PlaylistContent
import com.nourtube.app.core.model.Video
import com.nourtube.app.extractor.api.ContentSource
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

private const val NAV_ARG_PLAYLIST_URL = "playlistUrl"

/**
 * The YouTube playlist screen's view model (NourTube 4) — distinct from the library's local
 * playlists: this is a playlist that lives on YouTube, opened from a channel's Playlists tab.
 *
 * `playlistUrl` arrives URL-encoded in the route (it is a full canonical URL), decoded by
 * Navigation Component before it lands in [SavedStateHandle] — read as-is, exactly like
 * [ChannelViewModel]'s channelId.
 */
@HiltViewModel
class YoutubePlaylistViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val contentSource: ContentSource,
) : ViewModel() {

    private val playlistUrl: String = checkNotNull(savedStateHandle.get<String>(NAV_ARG_PLAYLIST_URL)) {
        "YoutubePlaylistViewModel requires a '$NAV_ARG_PLAYLIST_URL' navigation argument"
    }

    private val _content = MutableStateFlow<PlaylistContent?>(null)
    val content: StateFlow<PlaylistContent?> = _content.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    private val _isLoadingMore = MutableStateFlow(false)
    val isLoadingMore: StateFlow<Boolean> = _isLoadingMore.asStateFlow()

    init {
        load()
    }

    private fun load() {
        viewModelScope.launch {
            when (val result = contentSource.fetchPlaylist(playlistUrl, loadMore = false)) {
                is AppResult.Success -> {
                    _content.value = result.value
                    _errorMessage.value = null
                }
                is AppResult.Failure -> _errorMessage.value = result.error.message
            }
        }
    }

    /** Appends the next page of videos, keeping the header fields from the first page. */
    fun loadMore() {
        val current = _content.value ?: return
        if (!current.hasMore || _isLoadingMore.value) return
        _isLoadingMore.value = true
        viewModelScope.launch {
            when (val result = contentSource.fetchPlaylist(playlistUrl, loadMore = true)) {
                is AppResult.Success -> {
                    _content.value = current.copy(
                        videos = current.videos + result.value.videos,
                        hasMore = result.value.hasMore,
                    )
                }
                is AppResult.Failure -> Unit
            }
            _isLoadingMore.value = false
        }
    }

    /** The loaded videos in play order — what "Play all" hands to the player/queue. */
    fun loadedVideos(): List<Video> = _content.value?.videos.orEmpty()
}
