package com.nourtube.app.feature.downloads.ytdlp.webmedia

import java.net.URI
import java.net.URLDecoder

/**
 * بديل قراءة HTML: يجمع الصور والفيديوهات والصوتيات من صفحة ويب
 * بترتيب ظهورها في المستند وبالأسماء الظاهرة (alt/title/اسم الملف).
 *
 * يغطي: img (src/srcset/lazy data-*)، picture/source، video وsource جواه،
 * audio، روابط a لملفات ميديا مباشرة، وmeta og:image/og:video.
 * يتجاهل: data:/blob:، بكسلات التتبع 1x1، وروابط a لملفات مش ميديا
 * (svg/ico كروابط بره، لكن وسم img نفسه بيتلقط مهما كان امتداده).
 *
 * حدّ صريح: الصفحات اللي بتتبني بجافاسكريبت بعد التحميل مش هتظهر
 * ميدياها هنا — دي محتاجة WebView، ودي خطوة تانية بقرار المدير.
 * — Muse رقم 6
 */
object HtmlMediaParser {

    private val IMAGE_EXT = setOf("jpg", "jpeg", "png", "webp", "gif", "avif", "bmp")
    private val VIDEO_EXT = setOf("mp4", "webm", "mov", "m4v", "mkv")
    private val AUDIO_EXT = setOf("mp3", "m4a", "ogg", "wav", "opus")

    private val TAG = Regex(
        """<(img|video|audio|source|a|meta|link)\b([^>]*)>""",
        RegexOption.IGNORE_CASE,
    )
    private val ATTR = Regex("""([a-zA-Z][a-zA-Z0-9_-]*)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'>]+))""")

    fun parse(html: String, baseUrl: String): List<WebMediaItem> {
        val base = runCatching { URI(baseUrl) }.getOrNull() ?: return emptyList()
        val out = ArrayList<WebMediaItem>()
        val seen = HashSet<String>()
        var imageNo = 0
        var videoNo = 0
        var audioNo = 0

        fun add(
            kind: WebMediaKind,
            rawUrl: String?,
            nameHint: String?,
            source: WebMediaSource,
            width: Int? = null,
            height: Int? = null,
            poster: String? = null,
        ) {
            val url = resolve(base, rawUrl) ?: return
            if (!seen.add(url)) return
            val fallback = when (kind) {
                WebMediaKind.IMAGE -> "صورة ${++imageNo}"
                WebMediaKind.VIDEO -> "فيديو ${++videoNo}"
                WebMediaKind.AUDIO -> "صوت ${++audioNo}"
            }
            out += WebMediaItem(
                order = out.size,
                kind = kind,
                url = url,
                displayName = cleanName(nameHint) ?: fileNameOf(url) ?: fallback,
                thumbnailUrl = resolve(base, poster),
                width = width,
                height = height,
                source = source,
            )
        }

        for (match in TAG.findAll(html)) {
            val tag = match.groupValues[1].lowercase()
            val attrs = parseAttrs(match.groupValues[2])
            when (tag) {
                "img" -> {
                    val w = attrs["width"]?.toIntOrNull()
                    val h = attrs["height"]?.toIntOrNull()
                    if (w == 1 && h == 1) continue // بكسل تتبع
                    val raw = firstUsable(
                        attrs["src"], attrs["data-src"], attrs["data-original"],
                        attrs["data-lazy-src"], bestFromSrcset(attrs["srcset"]),
                        bestFromSrcset(attrs["data-srcset"]),
                    )
                    add(WebMediaKind.IMAGE, raw, attrs["alt"] ?: attrs["title"],
                        WebMediaSource.HTML_IMG, w, h)
                }
                "video" -> add(
                    WebMediaKind.VIDEO, attrs["src"],
                    attrs["title"] ?: attrs["aria-label"],
                    WebMediaSource.HTML_VIDEO,
                    attrs["width"]?.toIntOrNull(), attrs["height"]?.toIntOrNull(),
                    poster = attrs["poster"],
                )
                "audio" -> add(
                    WebMediaKind.AUDIO, attrs["src"], attrs["title"],
                    WebMediaSource.HTML_VIDEO,
                )
                "source" -> {
                    // source جوه video/audio/picture: النوع من type أو الامتداد
                    val raw = firstUsable(attrs["src"], bestFromSrcset(attrs["srcset"]))
                    val kind = kindFromType(attrs["type"]) ?: kindFromUrl(raw)
                    if (kind != null) {
                        add(kind, raw, attrs["title"], WebMediaSource.HTML_SOURCE)
                    }
                }
                "a" -> {
                    val kind = kindFromUrl(attrs["href"])
                    if (kind != null) {
                        add(kind, attrs["href"], attrs["title"], WebMediaSource.HTML_LINK)
                    }
                }
                "meta" -> {
                    val prop = (attrs["property"] ?: attrs["name"])?.lowercase()
                    when (prop) {
                        "og:image", "og:image:url", "twitter:image" ->
                            add(WebMediaKind.IMAGE, attrs["content"], null, WebMediaSource.HTML_META)
                        "og:video", "og:video:url", "og:video:secure_url" ->
                            add(WebMediaKind.VIDEO, attrs["content"], null, WebMediaSource.HTML_META)
                        "og:audio" ->
                            add(WebMediaKind.AUDIO, attrs["content"], null, WebMediaSource.HTML_META)
                    }
                }
                "link" -> {
                    if (attrs["rel"]?.lowercase() == "image_src") {
                        add(WebMediaKind.IMAGE, attrs["href"], null, WebMediaSource.HTML_META)
                    }
                }
            }
        }
        return out
    }

    private fun parseAttrs(raw: String): Map<String, String> =
        ATTR.findAll(raw).associate { m ->
            m.groupValues[1].lowercase() to
                decodeEntities(m.groupValues[2].ifEmpty { m.groupValues[3].ifEmpty { m.groupValues[4] } })
        }

    private fun firstUsable(vararg values: String?): String? =
        values.firstOrNull { !it.isNullOrBlank() && !it.startsWith("data:") && !it.startsWith("blob:") }

    /** أكبر مرشح في srcset حسب العرض (w) وإلا الكثافة (x) وإلا الأول. */
    private fun bestFromSrcset(srcset: String?): String? {
        if (srcset.isNullOrBlank()) return null
        var best: String? = null
        var bestScore = -1.0
        for (part in srcset.split(',')) {
            val bits = part.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (bits.isEmpty()) continue
            val score = when {
                bits.size > 1 && bits[1].endsWith("w") -> bits[1].dropLast(1).toDoubleOrNull() ?: 0.0
                bits.size > 1 && bits[1].endsWith("x") -> (bits[1].dropLast(1).toDoubleOrNull() ?: 1.0) * 1000
                else -> 0.0
            }
            if (score > bestScore) { bestScore = score; best = bits[0] }
        }
        return best
    }

    private fun resolve(base: URI, raw: String?): String? {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty() || value.startsWith("data:") || value.startsWith("blob:") ||
            value.startsWith("javascript:") || value.startsWith("#")
        ) return null
        val resolved = runCatching { base.resolve(value) }.getOrNull() ?: return null
        if (resolved.scheme != "http" && resolved.scheme != "https") return null
        // شيل الـfragment عشان نفس الملف ما يتكررش، وخلي الـquery (ممكن يكون توقيع)
        return URI(resolved.scheme, resolved.authority, resolved.path, resolved.query, null).toString()
    }

    private fun kindFromType(type: String?): WebMediaKind? = when {
        type == null -> null
        type.startsWith("image/") -> WebMediaKind.IMAGE
        type.startsWith("video/") -> WebMediaKind.VIDEO
        type.startsWith("audio/") -> WebMediaKind.AUDIO
        else -> null
    }

    private fun kindFromUrl(url: String?): WebMediaKind? {
        val ext = url?.substringBefore('?')?.substringBefore('#')
            ?.substringAfterLast('.', "")?.lowercase() ?: return null
        return when (ext) {
            in IMAGE_EXT -> WebMediaKind.IMAGE
            in VIDEO_EXT -> WebMediaKind.VIDEO
            in AUDIO_EXT -> WebMediaKind.AUDIO
            else -> null // svg/ico وغيرها بره عمدًا
        }
    }

    private fun cleanName(name: String?): String? =
        name?.trim()?.takeIf { it.isNotEmpty() }

    private fun fileNameOf(url: String): String? {
        val last = url.substringBefore('?').substringAfterLast('/').trim()
        if (last.isEmpty() || '.' !in last) return null
        return runCatching { URLDecoder.decode(last, "UTF-8") }.getOrDefault(last)
            .takeIf { it.isNotBlank() }
    }

    private fun decodeEntities(s: String): String = s
        .replace("&amp;", "&").replace("&quot;", "\"")
        .replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">")
}
