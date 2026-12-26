package com.nourtube.app.feature.downloads.ytdlp.tool

/**
 * بوابة الربط الوحيدة بين شاشة الأداة وباقي التطبيق.
 *
 * لماذا واجهة؟ لأنني لم أقرأ توقيعات NourTube4 الفعلية (الريبو غير ظاهر لي)،
 * فالشاشة والـViewModel مبنيان على هذه الواجهة فقط، والمدير يكتب التنفيذ
 * (Adapter) مرة واحدة وقت الدمج على العقود المعلنة في الجروب:
 *
 * - analyze(): على تحليل الروابط الحالي (LinkAnalyzer / AnalyzeLinkViewModel)،
 *   وتسجيل الرابط في سجل رقم 9 يحصل هناك كما هو.
 * - enqueueFullVideo()/enqueueAudio(): على LinkDownloadQueue.enqueue الحالي،
 *   بتحويل ToolQualityChoice.id إلى QualityOption الفعلي المحفوظ عند المدير.
 * - downloadClips(): ClipDownloadRequest.from(media, option, ranges) ثم
 *   ClipEngine.downloadClips(request, workDir, processId) بتاعة رقم 3،
 *   والتسجيل في مدير التنزيلات بـ kind=CLIP (عقد رقم 9).
 * - extractFrameAt(): ClipEngine.extractFrameAt(source, atMs, outputFile)،
 *   والتسجيل بـ kind=IMAGE.
 * - extractFramesEvery(): ClipEngine.extractFramesEvery(source, intervalMs,
 *   outputDir, maxFrames, startMs, endMs)، والتسجيل بـ kind=FRAMES.
 *
 * كل دالة ترمي Exception برسالة عربية جاهزة للعرض عند الفشل (أو يحوّل المدير
 * YtDlpException عبر messageRes() الحالية قبل الرمي).
 */
interface DownloaderToolGateway {

    data class Analysis(
        val media: ToolMediaSummary,
        val qualities: List<ToolQualityChoice>,
    )

    suspend fun analyze(url: String): Analysis

    /** تنزيل الفيديو كاملًا بالجودة المختارة. يرجع معرّف الجوب في «ملفاتي». */
    suspend fun enqueueFullVideo(media: ToolMediaSummary, quality: ToolQualityChoice): String

    /** تنزيل الصوت فقط بالجودة المختارة. يرجع معرّف الجوب في «ملفاتي». */
    suspend fun enqueueAudio(media: ToolMediaSummary, quality: ToolQualityChoice): String

    /**
     * تنزيل اللقطات من غير تنزيل الفيديو كله (download-sections عند رقم 3).
     * [quality] قد تكون null لو المحرك يختار الأفضل تلقائيًا.
     */
    suspend fun downloadClips(
        media: ToolMediaSummary,
        quality: ToolQualityChoice?,
        ranges: List<ClipRangeMs>,
        mode: ClipOutputModeUi,
    ): String

    /** صورة واحدة من الفيديو عند لحظة [atMs]. */
    suspend fun extractFrameAt(media: ToolMediaSummary, atMs: Long): String

    /** فريمات كل [intervalMs] بحد أقصى [maxFrames] (افتراضي رقم 3: 500). */
    suspend fun extractFramesEvery(
        media: ToolMediaSummary,
        intervalMs: Long,
        maxFrames: Int,
    ): String
}
