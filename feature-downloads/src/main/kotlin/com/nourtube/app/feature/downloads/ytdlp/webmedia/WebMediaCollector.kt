package com.nourtube.app.feature.downloads.ytdlp.webmedia

import org.json.JSONObject

/**
 * مجمّع ميديا صفحة الويب: yt-dlp generic الأول، وبديله قراءة HTML.
 *
 * الدمج: نتائج yt-dlp تيجي الأول (هي الفيديو الأساسي غالبًا)، وبعدها
 * ميديا HTML اللي مش مكررة — عشان صور الصفحة ما تضيعش لو yt-dlp
 * لقى فيديو واحد بس. لو الدمج مش مطلوب، mergeHtml=false.
 *
 * الربط بالمشروع (محتاج فحص كومبايل عند الدمج عند المدير):
 * - [YtDlpRunner] يتنفذ فوق محرك ytdlp-engine الحالي (YtDlpEngine)
 *   بنفس طريقة تشغيله الحالية، ويرجع stdout.
 * - جلب HTML يتعمل بعميل الشبكة الحالي في المشروع.
 * — Muse رقم 6
 */
fun interface YtDlpRunner {
    /** يشغّل yt-dlp بالوسائط دي ويرجع stdout، أو null عند الفشل. */
    fun run(args: List<String>): String?
}

class WebMediaCollector(
    private val ytDlp: YtDlpRunner,
    private val fetchHtml: (String) -> String?,
    private val mergeHtml: Boolean = true,
) {
    fun collect(pageUrl: String): List<WebMediaItem> {
        val fromYtDlp = probeYtDlpGeneric(pageUrl)
        if (fromYtDlp.isNotEmpty() && !mergeHtml) return fromYtDlp

        val html = runCatching { fetchHtml(pageUrl) }.getOrNull()
        val fromHtml = if (html.isNullOrBlank()) emptyList()
        else HtmlMediaParser.parse(html, pageUrl)

        if (fromYtDlp.isEmpty()) return fromHtml
        val seen = fromYtDlp.map { it.url }.toHashSet()
        val merged = fromYtDlp + fromHtml.filter { seen.add(it.url) }
        return merged.mapIndexed { index, item -> item.copy(order = index) }
    }

    /**
     * yt-dlp generic: --dump-single-json من غير تنزيل.
     * ملحوظة للمدير: مسار yt-dlp الحالي قافل البلاي ليست بـ--no-playlist
     * (حسب تسليم رقم 2 عن YtDlpEngine.kt) — هنا بنمرر وسائطنا صراحة
     * فما نعتمدش على إعدادات المسار التاني.
     */
    private fun probeYtDlpGeneric(pageUrl: String): List<WebMediaItem> {
        val stdout = runCatching {
            ytDlp.run(listOf("--dump-single-json", "--skip-download", "--no-warnings", pageUrl))
        }.getOrNull() ?: return emptyList()
        val root = runCatching { JSONObject(stdout) }.getOrNull() ?: return emptyList()

        val items = ArrayList<WebMediaItem>()
        val entries = root.optJSONArray("entries")
        if (entries != null) {
            for (i in 0 until entries.length()) {
                entries.optJSONObject(i)?.let { entryToItem(it, items.size)?.let(items::add) }
            }
        } else {
            entryToItem(root, 0)?.let(items::add)
        }
        return items
    }

    private fun entryToItem(entry: JSONObject, order: Int): WebMediaItem? {
        // أفضل صيغة مباشرة: أعلى ارتفاع فيه رابط http
        var bestUrl: String? = null
        var bestHeight = -1
        var bestWidth: Int? = null
        val formats = entry.optJSONArray("formats")
        if (formats != null) {
            for (i in 0 until formats.length()) {
                val f = formats.optJSONObject(i) ?: continue
                val url = f.optString("url")
                if (!url.startsWith("http")) continue
                val height = f.optInt("height", 0)
                if (height >= bestHeight) {
                    bestHeight = height
                    bestUrl = url
                    bestWidth = f.optInt("width", 0).takeIf { it > 0 }
                }
            }
        }
        val url = bestUrl ?: entry.optString("url").takeIf { it.startsWith("http") }
            ?: return null
        val title = entry.optString("title").takeIf { it.isNotBlank() }
        return WebMediaItem(
            order = order,
            kind = WebMediaKind.VIDEO,
            url = url,
            displayName = title ?: "فيديو ${order + 1}",
            thumbnailUrl = entry.optString("thumbnail").takeIf { it.startsWith("http") },
            width = bestWidth,
            height = bestHeight.takeIf { it > 0 },
            source = WebMediaSource.YTDLP_GENERIC,
        )
    }
}

/**
 * واجهة التنزيل: الشاشة بتسلّم المحدد بترتيب الصفحة، والتنفيذ عند الدمج
 * يربطها بـDownloadManager الحالي (حسب تسليم رقم 2: DownloadManager.kt
 * فيه enqueueDownload) عشان التنزيلات تظهر في «ملفاتي» — توقيع الدالة
 * الفعلي ما شفتوش بنفسي، فالربط ده نقطة TODO صريحة عند المدير،
 * مش اختراع لتوقيع.
 */
fun interface WebMediaDownloader {
    fun enqueueSelected(items: List<WebMediaItem>)
}
