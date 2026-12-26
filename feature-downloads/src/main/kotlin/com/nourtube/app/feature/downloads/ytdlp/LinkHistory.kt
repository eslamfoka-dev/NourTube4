package com.nourtube.app.feature.downloads.ytdlp

import android.content.Context
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import javax.inject.Inject
import javax.inject.Singleton

/**
 * One link the user opened in the download tool (analyzed, whether or not a download followed).
 * [title]/[site]/[thumbnailUrl] are filled in once the analysis succeeds; before that the row
 * shows the bare [url]. [openedAt] is epoch millis of the most recent open.
 */
data class LinkHistoryEntry(
    val url: String,
    val title: String? = null,
    val site: String? = null,
    val thumbnailUrl: String? = null,
    val openedAt: Long = 0L,
)

/**
 * History of opened links for the download tool, newest first. An interface so
 * [AnalyzeLinkViewModel] is testable without SharedPreferences, mirroring [LinkDownloadQueue].
 *
 * Recording is non-suspending, like [com.nourtube.app.feature.downloads.DownloadRegistry.record]:
 * the analyze path records synchronously and never waits on disk.
 */
interface LinkHistory {
    val entries: StateFlow<List<LinkHistoryEntry>>

    /** Records (or refreshes) [url] as the most recently opened link, enriching it with any metadata given. */
    fun record(url: String, title: String? = null, site: String? = null, thumbnailUrl: String? = null)

    fun remove(url: String)
    fun clear()
}

@Singleton
class SharedPrefsLinkHistory @Inject constructor(
    @ApplicationContext context: Context,
) : LinkHistory {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val _entries = MutableStateFlow(decodeLinkHistory(prefs.getString(KEY, null)))
    override val entries: StateFlow<List<LinkHistoryEntry>> = _entries.asStateFlow()

    override fun record(url: String, title: String?, site: String?, thumbnailUrl: String?) {
        if (url.isBlank()) return
        save { current ->
            upsertLinkHistory(
                current,
                LinkHistoryEntry(url, title, site, thumbnailUrl, System.currentTimeMillis()),
            )
        }
    }

    override fun remove(url: String) = save { current -> current.filterNot { it.url == url } }

    override fun clear() = save { emptyList() }

    @Synchronized
    private fun save(change: (List<LinkHistoryEntry>) -> List<LinkHistoryEntry>) {
        _entries.update(change)
        prefs.edit().putString(KEY, encodeLinkHistory(_entries.value)).apply()
    }

    private companion object {
        const val PREFS = "nourtube_link_history"
        const val KEY = "history"
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class LinkHistoryModule {
    @Binds
    @Singleton
    abstract fun bindLinkHistory(impl: SharedPrefsLinkHistory): LinkHistory
}

/** Newest first, capped; re-opening a link moves it to the top instead of duplicating it. */
const val LINK_HISTORY_CAP = 100

/**
 * Pure upsert behind [LinkHistory.record]. Metadata from the new open wins, but a bare re-open
 * (no title yet) never wipes the title/site/thumbnail learned from an earlier successful analysis.
 */
fun upsertLinkHistory(
    current: List<LinkHistoryEntry>,
    entry: LinkHistoryEntry,
    cap: Int = LINK_HISTORY_CAP,
): List<LinkHistoryEntry> {
    val previous = current.firstOrNull { it.url == entry.url }
    val merged = entry.copy(
        title = entry.title ?: previous?.title,
        site = entry.site ?: previous?.site,
        thumbnailUrl = entry.thumbnailUrl ?: previous?.thumbnailUrl,
    )
    return (listOf(merged) + current.filterNot { it.url == entry.url }).take(cap)
}

private val historyJson = Json { ignoreUnknownKeys = true }

/** Pure codec, same style as [encodeLinkJobs]: corrupt or old preferences load as "no history". */
fun encodeLinkHistory(entries: List<LinkHistoryEntry>): String = buildJsonArray {
    entries.forEach { e ->
        add(
            buildJsonObject {
                put("url", e.url)
                e.title?.let { put("title", it) }
                e.site?.let { put("site", it) }
                e.thumbnailUrl?.let { put("thumb", it) }
                put("at", e.openedAt)
            },
        )
    }
}.toString()

fun decodeLinkHistory(text: String?): List<LinkHistoryEntry> {
    if (text.isNullOrBlank()) return emptyList()
    val array = runCatching { historyJson.parseToJsonElement(text) as? JsonArray }.getOrNull() ?: return emptyList()
    return array.mapNotNull { element ->
        val o = element as? JsonObject ?: return@mapNotNull null
        LinkHistoryEntry(
            url = o.s("url") ?: return@mapNotNull null,
            title = o.s("title"),
            site = o.s("site"),
            thumbnailUrl = o.s("thumb"),
            openedAt = (o["at"] as? JsonPrimitive)?.longOrNull ?: 0L,
        )
    }.sortedByDescending { it.openedAt }
}

private fun JsonObject.s(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
