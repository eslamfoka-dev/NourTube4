package com.nourtube.app.feature.downloads.bulk

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.nourtube.app.feature.downloads.DownloadManager
import com.nourtube.app.feature.downloads.R

/**
 * Playlist / channel bulk-selection screen (Muse 2 share, group task msg 4817).
 *
 * Stateless over [BulkSelectionState]: the caller owns fetching pages through
 * [FlatListSource] and passes state down; this screen only renders checkboxes,
 * select-all/clear, the explicit "selected / 200" counter, unavailable rows
 * (disabled, with reason), a load-more row for channel pagination, and the
 * confirm button that hands the ordered selection to [BulkDownloadEnqueuer].
 *
 * Strings: add the `dl_bulk_*` entries from strings-bulk.xml to
 * feature-downloads/src/main/res/values/strings.xml (and the Arabic values
 * file) — same pattern as the existing `dl_*` strings in DownloadsScreen.
 */
@Composable
fun BulkDownloadSelectionScreen(
    title: String,
    state: BulkSelectionState,
    onStateChange: (BulkSelectionState) -> Unit,
    onLoadMore: () -> Unit,
    enqueuer: BulkDownloadEnqueuer,
    onEnqueued: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    var audioOnly by remember { mutableStateOf(false) }

    Column(modifier = modifier.padding(16.dp)) {
        Text(title, style = MaterialTheme.typography.titleLarge)

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            // The 200 cap is explicit in the UI, per the task.
            Text(
                stringResource(
                    R.string.dl_bulk_counter,
                    state.selectedCount,
                    MAX_BULK_ITEMS,
                ),
                style = MaterialTheme.typography.titleMedium,
            )
            Row {
                TextButton(onClick = { onStateChange(state.selectAll()) }) {
                    Text(stringResource(R.string.dl_bulk_select_all))
                }
                TextButton(onClick = { onStateChange(state.clearAll()) }) {
                    Text(stringResource(R.string.dl_bulk_clear))
                }
            }
        }

        if (state.isAtCap) {
            Text(
                stringResource(R.string.dl_bulk_cap_reached, MAX_BULK_ITEMS),
                style = MaterialTheme.typography.bodySmall,
            )
        }

        LazyColumn(modifier = Modifier.weight(1f)) {
            items(state.items, key = { it.position }) { item ->
                val checked = item.video.id in state.selectedIds
                ListItem(
                    headlineContent = { Text(item.video.title) },
                    supportingContent = {
                        Text(
                            when (item.unavailableReason) {
                                UnavailableReason.UNAVAILABLE ->
                                    stringResource(R.string.dl_bulk_unavailable)
                                UnavailableReason.DUPLICATE ->
                                    stringResource(R.string.dl_bulk_duplicate)
                                UnavailableReason.LIVE ->
                                    stringResource(R.string.dl_bulk_live)
                                null -> item.video.channelName
                            },
                        )
                    },
                    leadingContent = {
                        Checkbox(
                            checked = checked,
                            // Unavailable rows and rows past the cap cannot be ticked.
                            enabled = item.selectable && (checked || !state.isAtCap),
                            onCheckedChange = { onStateChange(state.toggle(item.video.id)) },
                        )
                    },
                    modifier = Modifier.clickable(enabled = item.selectable) {
                        onStateChange(state.toggle(item.video.id))
                    },
                )
            }
            if (state.hasMorePages) {
                item(key = "load-more") {
                    TextButton(
                        onClick = onLoadMore,
                        enabled = !state.isLoadingPage,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            stringResource(
                                if (state.isLoadingPage) R.string.dl_bulk_loading
                                else R.string.dl_bulk_load_more,
                            ),
                        )
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = audioOnly, onCheckedChange = { audioOnly = it })
                Text(stringResource(R.string.dl_bulk_audio_only))
            }
            Button(
                enabled = state.canConfirm,
                onClick = {
                    val accepted = enqueuer.enqueueAll(state.selectedItems(), audioOnly)
                    onEnqueued(accepted)
                },
            ) {
                Text(stringResource(R.string.dl_bulk_download, state.selectedCount))
            }
        }
    }
}

/**
 * Default adapter onto the existing engine interface
 * (feature-downloads `DownloadManager.enqueueDownload(videoId, videoTitle,
 * audioOnly, streamUrl)`), one WorkManager job per selected item, in source
 * order. If the comprehensive-downloader engine (another member's share)
 * lands with its own queue, swap this adapter — the screen and selection
 * logic do not change.
 */
class DownloadManagerBulkEnqueuer(
    private val downloadManager: DownloadManager,
) : BulkDownloadEnqueuer {
    override fun enqueueAll(items: List<BulkItem>, audioOnly: Boolean): Int {
        val batch = items.filter { it.selectable }.take(MAX_BULK_ITEMS)
        batch.forEach { item ->
            downloadManager.enqueueDownload(
                videoId = item.video.id,
                videoTitle = item.video.title,
                audioOnly = audioOnly,
            )
        }
        return batch.size
    }
}
