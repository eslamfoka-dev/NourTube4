package com.nourtube.app.feature.downloads.ytdlp.webmedia

/**
 * مجمّع ميديا صفحات الويب — نماذج نقية (بدون أي اعتماد على أندرويد)
 * عشان تتختبر على JVM وتتركّب على أي شاشة.
 * — Muse رقم 6
 */

enum class WebMediaKind { IMAGE, VIDEO, AUDIO }

/** مصدر اكتشاف العنصر، للعرض والتشخيص. */
enum class WebMediaSource { YTDLP_GENERIC, HTML_IMG, HTML_VIDEO, HTML_SOURCE, HTML_LINK, HTML_META, HTML_PICTURE }

data class WebMediaItem(
    /** ترتيب الظهور في الصفحة (يبدأ من 0) — هو ترتيب العرض والتنزيل. */
    val order: Int,
    val kind: WebMediaKind,
    /** رابط مطلق بعد حلّ الروابط النسبية. */
    val url: String,
    /** الاسم زي ما ظهر في الصفحة: alt/title، وإلا اسم الملف، وإلا «صورة N». */
    val displayName: String,
    val thumbnailUrl: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    val source: WebMediaSource,
) {
    /** مفتاح ثابت للاختيار وإزالة التكرار. */
    val id: String get() = url
}

/** حالة اختيار نقية: تحديد/إلغاء/الكل، والمحدد يرجع بترتيب الصفحة دائمًا. */
class WebMediaSelection(items: List<WebMediaItem>) {
    private val items: List<WebMediaItem> = items.toList()
    private val selected = LinkedHashSet<String>()

    val selectedCount: Int get() = selected.size
    val totalCount: Int get() = items.size
    val allSelected: Boolean get() = items.isNotEmpty() && selected.size == items.size

    fun isSelected(item: WebMediaItem): Boolean = item.id in selected

    fun toggle(item: WebMediaItem) {
        if (!selected.remove(item.id)) selected.add(item.id)
    }

    fun selectAll() = items.forEach { selected.add(it.id) }
    fun clear() = selected.clear()

    /** المحدد مرتّب بترتيب ظهوره في الصفحة، مش بترتيب النقر. */
    fun selectedInPageOrder(): List<WebMediaItem> =
        items.filter { it.id in selected }.sortedBy { it.order }
}
