package com.nourtube.app.feature.downloads.ytdlp.tool

/**
 * نماذج شاشة أداة التنزيل الشاملة (حصة Claude).
 *
 * ملحوظة دمج: الحزمة والمسار مقترحان (feature-downloads/ytdlp/tool) لأنني لم أقرأ
 * ريبو NourTube4 نفسه (غير ظاهر لي وGitHub غير متصل عندي) — المدير يضبط الحزمة
 * والمسار على الفعلي وقت الدمج. العقود المستخدمة هي المعلنة في الجروب:
 * محرك رقم 3 (ClipEngine) وربط رقم 9 (kind=CLIP/IMAGE/FRAMES).
 */

/** التبويبات الخمسة المطلوبة: كامل/صوت/لقطة/صورة/فريمات. */
enum class DownloaderTab(val labelAr: String) {
    FULL_VIDEO("كامل"),
    AUDIO("صوت"),
    CLIPS("لقطة"),
    FRAME_IMAGE("صورة"),
    FRAMES("فريمات"),
}

/** ملخص الوسائط بعد تحليل الرابط — يحوّله المدير من AnalyzedMedia الفعلي. */
data class ToolMediaSummary(
    val title: String,
    val sourceUrl: String,
    val durationMs: Long? = null,
    val thumbnailUrl: String? = null,
    val siteName: String? = null,
)

/** اختيار جودة واحد — يحوّله المدير من QualityOption الفعلي ويحتفظ بمرجعه عنده. */
data class ToolQualityChoice(
    val id: String,
    val label: String,
    val isAudioOnly: Boolean = false,
    val detail: String? = null,
)

/** سطر لقطة كما يكتبه المستخدم (نص حر: 90 أو 1:30 أو 01:02:03.500). */
data class ClipRangeInput(
    val startText: String = "",
    val endText: String = "",
)

/** لقطة مُتحقق منها بالملي ثانية — تُحوَّل وقت الدمج إلى ClipRange بتاعة رقم 3. */
data class ClipRangeMs(val startMs: Long, val endMs: Long) {
    val lengthMs: Long get() = endMs - startMs
}

/** يقابل ClipOutputMode عند رقم 3: SEPARATE / MERGED / SEPARATE_AND_MERGED. */
enum class ClipOutputModeUi(val labelAr: String) {
    SEPARATE("كل لقطة لوحدها"),
    MERGED("الكل مجمّع في ملف واحد"),
    SEPARATE_AND_MERGED("الاتنين: منفصلة ومجمّعة"),
}

data class DownloaderToolState(
    val url: String = "",
    val tab: DownloaderTab = DownloaderTab.FULL_VIDEO,
    val media: ToolMediaSummary? = null,
    val qualities: List<ToolQualityChoice> = emptyList(),
    val selectedQualityId: String? = null,
    val clips: List<ClipRangeInput> = listOf(ClipRangeInput()),
    val clipOutputMode: ClipOutputModeUi = ClipOutputModeUi.SEPARATE,
    val frameAtText: String = "",
    val framesIntervalText: String = "2",
    val framesMaxText: String = "500",
    val isAnalyzing: Boolean = false,
    val isSubmitting: Boolean = false,
    val errorMessage: String? = null,
    val successMessage: String? = null,
) {
    val selectedQuality: ToolQualityChoice?
        get() = qualities.firstOrNull { it.id == selectedQualityId }

    val videoQualities: List<ToolQualityChoice> get() = qualities.filter { !it.isAudioOnly }
    val audioQualities: List<ToolQualityChoice> get() = qualities.filter { it.isAudioOnly }
    val busy: Boolean get() = isAnalyzing || isSubmitting
}

/**
 * تحويل نص وقت إلى ملي ثانية. الصيغ المقبولة:
 * "90" (ثوانٍ) — "12.5" — "1:30" — "01:02:03" — "01:02:03.500".
 * يرجع null لأي صيغة غير سليمة (سالب، دقائق/ثوانٍ >= 60 في الصيغة المركبة...).
 */
fun parseTimestampMs(text: String): Long? {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return null
    val parts = trimmed.split(":")
    if (parts.size > 3) return null
    // الجزء الأخير قد يحمل كسرًا عشريًا من الثانية.
    val lastParts = parts.last().split(".")
    if (lastParts.size > 2) return null
    val whole = mutableListOf<Long>()
    for ((index, part) in parts.withIndex()) {
        val digits = if (index == parts.lastIndex) lastParts[0] else part
        if (digits.isEmpty() || !digits.all { it.isDigit() }) return null
        whole += digits.toLongOrNull() ?: return null
    }
    // في الصيغة المركبة، ما عدا الجزء الأول يجب أن يكون أقل من 60.
    if (whole.size > 1 && whole.drop(1).any { it >= 60 }) return null
    var totalSeconds = 0L
    for (value in whole) totalSeconds = totalSeconds * 60 + value
    var fractionMs = 0L
    if (lastParts.size == 2) {
        val fraction = lastParts[1]
        if (fraction.isEmpty() || fraction.length > 3 || !fraction.all { it.isDigit() }) return null
        fractionMs = fraction.padEnd(3, '0').toLong()
    }
    return totalSeconds * 1000 + fractionMs
}

/** تنسيق ملي ثانية لعرضها: 1:30 أو 01:02:03. */
fun formatTimestampMs(ms: Long): String {
    val totalSeconds = ms / 1000
    val seconds = totalSeconds % 60
    val minutes = (totalSeconds / 60) % 60
    val hours = totalSeconds / 3600
    return if (hours > 0) {
        "%d:%02d:%02d".format(hours, minutes, seconds)
    } else {
        "%d:%02d".format(minutes, seconds)
    }
}

sealed interface ClipValidation {
    data class Ok(val ranges: List<ClipRangeMs>) : ClipValidation
    data class Error(val messageAr: String) : ClipValidation
}

const val MAX_CLIPS_PER_REQUEST = 50

/**
 * التحقق من اللقطات قبل الإرسال: صيغة سليمة، نهاية بعد بداية، داخل مدة الفيديو
 * إن عُرفت، وبلا تداخل. ترجع اللقطات مرتبة زمنيًا.
 */
fun validateClips(inputs: List<ClipRangeInput>, durationMs: Long?): ClipValidation {
    val filled = inputs.filter { it.startText.isNotBlank() || it.endText.isNotBlank() }
    if (filled.isEmpty()) return ClipValidation.Error("ضيف لقطة واحدة على الأقل (بداية ونهاية).")
    if (filled.size > MAX_CLIPS_PER_REQUEST) {
        return ClipValidation.Error("الحد الأقصى $MAX_CLIPS_PER_REQUEST لقطة في الطلب الواحد.")
    }
    val ranges = mutableListOf<ClipRangeMs>()
    for ((index, input) in filled.withIndex()) {
        val start = parseTimestampMs(input.startText)
            ?: return ClipValidation.Error("بداية اللقطة ${index + 1} مش مفهومة — اكتبها زي 1:30.")
        val end = parseTimestampMs(input.endText)
            ?: return ClipValidation.Error("نهاية اللقطة ${index + 1} مش مفهومة — اكتبها زي 1:45.")
        if (end <= start) {
            return ClipValidation.Error("نهاية اللقطة ${index + 1} لازم تكون بعد بدايتها.")
        }
        if (durationMs != null && end > durationMs) {
            return ClipValidation.Error(
                "اللقطة ${index + 1} بتعدّي مدة الفيديو (${formatTimestampMs(durationMs)})."
            )
        }
        ranges += ClipRangeMs(start, end)
    }
    val sorted = ranges.sortedBy { it.startMs }
    for (i in 1 until sorted.size) {
        if (sorted[i].startMs < sorted[i - 1].endMs) {
            return ClipValidation.Error("فيه لقطات متداخلة — ظبّط البدايات والنهايات.")
        }
    }
    return ClipValidation.Ok(sorted)
}
