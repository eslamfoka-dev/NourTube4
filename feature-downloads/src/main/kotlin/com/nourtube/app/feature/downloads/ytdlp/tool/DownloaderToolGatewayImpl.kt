package com.nourtube.app.feature.downloads.ytdlp.tool

import android.content.Context
import com.nourtube.app.feature.downloads.DownloadKind
import com.nourtube.app.feature.downloads.DownloadRegistry
import com.nourtube.app.feature.downloads.ytdlp.LinkAnalyzer
import com.nourtube.app.feature.downloads.ytdlp.LinkDownloadQueue
import com.nourtube.app.feature.downloads.ytdlp.LinkHistory
import com.nourtube.app.ytdlp.AnalyzedMedia
import com.nourtube.app.ytdlp.ClipDownloadRequest
import com.nourtube.app.ytdlp.ClipEngine
import com.nourtube.app.ytdlp.ClipOutputMode
import com.nourtube.app.ytdlp.ClipRange
import com.nourtube.app.ytdlp.FrameSource
import com.nourtube.app.ytdlp.QualityOption
import com.nourtube.app.ytdlp.YtDlpException
import com.nourtube.app.ytdlp.YtDlpFailure
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * تنفيذ [DownloaderToolGateway] على عقود التطبيق الحقيقية (دمج Muse 1):
 *
 * - التحليل: [LinkAnalyzer] نفسه بتاع شاشة «تحميل من رابط»، والرابط بيتسجل في [LinkHistory]
 *   زي ما الشاشة الأصلية بتعمل بالظبط (تسجيل عند الفتح، وإثراء بعد النجاح).
 * - الفيديو الكامل/الصوت: [LinkDownloadQueue.enqueue] — جوب WorkManager حقيقي بيظهر في
 *   «ملفاتي» بحالته وتقدّمه.
 * - اللقطات والصور والفريمات: [ClipEngine] بيشتغل in-process جوه التطبيق (مش WorkManager)،
 *   فتسجيله في [DownloadRegistry] بيتم بـUUID عشوائي جديد — دي v1: الصف بيظهر في «ملفاتي»
 *   بالنوع الصح (CLIP/IMAGE/FRAMES)، لكن البحث عن حالة حية بالـworkId مش هيلاقي WorkManager
 *   work وراه. المخرجات نفسها بتتحفظ في مجلد الأداة تحت ملفات التطبيق الخارجية.
 *
 * الشاشة بتتعامل بـ[ToolQualityChoice.id] بس؛ المرجع الحقيقي ([AnalyzedMedia] و[QualityOption])
 * بيتحفظ هنا وقت التحليل ويتستعاد بالـid.
 */
@Singleton
class DownloaderToolGatewayImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    private val analyzer: LinkAnalyzer,
    private val downloads: LinkDownloadQueue,
    private val clipEngine: ClipEngine,
    private val registry: DownloadRegistry,
    private val linkHistory: LinkHistory,
) : DownloaderToolGateway {

    /** آخر تحليل لكل رابط مصدر: الوسائط الحقيقية وخياراتها مفهرسة بمعرّف الاختيار. */
    private val resolvedMedia = ConcurrentHashMap<String, AnalyzedMedia>()
    private val resolvedOptions = ConcurrentHashMap<String, QualityOption>()

    override suspend fun analyze(url: String): DownloaderToolGateway.Analysis {
        linkHistory.record(url)
        val media = try {
            analyzer.analyze(url)
        } catch (e: YtDlpException) {
            throw Exception(arabicMessage(e.failure))
        }
        linkHistory.record(url, media.title, media.site, media.thumbnailUrl)
        resolvedMedia[media.sourceUrl] = media
        val choices = media.options.mapIndexed { index, option ->
            // formatSelector + label قد يتكررا بين صيغ مختلفة لنفس الجودة؛ الفهرس بيضمن الفرادة.
            val id = "${option.formatSelector}|${option.label}|$index"
            resolvedOptions[id] = option
            ToolQualityChoice(
                id = id,
                label = option.label,
                isAudioOnly = option.kind == QualityOption.Kind.AUDIO,
                detail = optionDetail(option),
            )
        }
        return DownloaderToolGateway.Analysis(
            media = ToolMediaSummary(
                title = media.title,
                sourceUrl = media.sourceUrl,
                durationMs = media.durationSeconds?.times(1000L),
                thumbnailUrl = media.thumbnailUrl,
                siteName = media.site,
            ),
            qualities = choices,
        )
    }

    override suspend fun enqueueFullVideo(media: ToolMediaSummary, quality: ToolQualityChoice): String {
        val (realMedia, option) = resolve(media, quality)
        return downloads.enqueue(realMedia, option)
    }

    override suspend fun enqueueAudio(media: ToolMediaSummary, quality: ToolQualityChoice): String {
        val (realMedia, option) = resolve(media, quality)
        return downloads.enqueue(realMedia, option)
    }

    override suspend fun downloadClips(
        media: ToolMediaSummary,
        quality: ToolQualityChoice?,
        ranges: List<ClipRangeMs>,
        mode: ClipOutputModeUi,
    ): String {
        val realMedia = resolvedMedia[media.sourceUrl]
            ?: throw Exception("حلّل الرابط من جديد عشان نكمل.")
        val option = quality?.let { resolvedOptions[it.id] } ?: bestVideoOption(realMedia)
        val request = ClipDownloadRequest.from(
            media = realMedia,
            option = option,
            ranges = ranges.map { ClipRange(it.startMs, it.endMs) },
            mode = when (mode) {
                ClipOutputModeUi.SEPARATE -> ClipOutputMode.SEPARATE
                ClipOutputModeUi.MERGED -> ClipOutputMode.MERGED
                ClipOutputModeUi.SEPARATE_AND_MERGED -> ClipOutputMode.SEPARATE_AND_MERGED
            },
        )
        val workDir = File(toolDir(), "jimmi-clips/${System.currentTimeMillis()}")
        try {
            clipEngine.downloadClips(request, workDir, "jimmi-clips-${UUID.randomUUID()}")
        } catch (e: YtDlpException) {
            throw Exception(arabicMessage(e.failure))
        }
        // v1: جوب in-process — الـUUID هنا معرّف صف في «ملفاتي» بس، مش WorkManager id.
        registry.record(UUID.randomUUID(), realMedia.title, DownloadKind.CLIP)
        return workDir.absolutePath
    }

    override suspend fun extractFrameAt(media: ToolMediaSummary, atMs: Long): String {
        val realMedia = resolvedMedia[media.sourceUrl]
            ?: throw Exception("حلّل الرابط من جديد عشان نكمل.")
        val source = FrameSource.RemoteUrl.from(realMedia, bestVideoOption(realMedia))
        val outFile = File(toolDir(), "jimmi-frames/frame-${System.currentTimeMillis()}.jpg")
        try {
            clipEngine.extractFrameAt(source, atMs, outFile)
        } catch (e: YtDlpException) {
            throw Exception(arabicMessage(e.failure))
        }
        registry.record(UUID.randomUUID(), realMedia.title, DownloadKind.IMAGE)
        return outFile.absolutePath
    }

    override suspend fun extractFramesEvery(
        media: ToolMediaSummary,
        intervalMs: Long,
        maxFrames: Int,
    ): String {
        val realMedia = resolvedMedia[media.sourceUrl]
            ?: throw Exception("حلّل الرابط من جديد عشان نكمل.")
        val source = FrameSource.RemoteUrl.from(realMedia, bestVideoOption(realMedia))
        val outDir = File(toolDir(), "jimmi-frames/${System.currentTimeMillis()}")
        try {
            clipEngine.extractFramesEvery(
                source = source,
                intervalMs = intervalMs,
                outputDir = outDir,
                maxFrames = maxFrames,
                durationMs = media.durationMs,
            )
        } catch (e: YtDlpException) {
            throw Exception(arabicMessage(e.failure))
        }
        registry.record(UUID.randomUUID(), realMedia.title, DownloadKind.FRAMES)
        return outDir.absolutePath
    }

    private fun resolve(media: ToolMediaSummary, quality: ToolQualityChoice): Pair<AnalyzedMedia, QualityOption> {
        val realMedia = resolvedMedia[media.sourceUrl]
            ?: throw Exception("حلّل الرابط من جديد عشان نكمل.")
        val option = resolvedOptions[quality.id]
            ?: throw Exception("الجودة دي مش متاحة بعد إعادة التحليل — اختار من جديد.")
        return realMedia to option
    }

    /** أفضل خيار فيه صورة: أعلى ارتفاع معروف، وإلا أول خيار فيديو، وإلا أول خيار عمومًا. */
    private fun bestVideoOption(media: AnalyzedMedia): QualityOption =
        media.options.filter { it.kind == QualityOption.Kind.VIDEO }
            .maxByOrNull { it.height ?: 0 }
            ?: media.options.firstOrNull()
            ?: throw Exception("مفيش صيغ متاحة للرابط ده.")

    /** مجلد مخرجات الأداة: التخزين الخارجي الخاص بالتطبيق، والداخلي لو الخارجي مش متاح. */
    private fun toolDir(): File = context.getExternalFilesDir(null) ?: context.filesDir

    private fun optionDetail(option: QualityOption): String? {
        val size = option.estimatedBytes?.let { bytes ->
            if (bytes >= 1024 * 1024) "%.1f MB".format(bytes / (1024.0 * 1024.0)) else "${bytes / 1024} KB"
        }
        return listOfNotNull(option.extension.uppercase(), size).joinToString(" • ").ifEmpty { null }
    }

    /** رسالة عربية بسيطة لكل فشل معروف من المحرك — الشاشة بتعرضها زي ما هي. */
    private fun arabicMessage(failure: YtDlpFailure): String = when (failure) {
        YtDlpFailure.PRIVATE -> "المحتوى ده خاص ومحتاج تسجيل دخول."
        YtDlpFailure.LOGIN_REQUIRED -> "الموقع طالب تسجيل دخول عشان يكمّل."
        YtDlpFailure.AGE_RESTRICTED -> "المحتوى ده مقيد بالعمر."
        YtDlpFailure.GEO_BLOCKED -> "المحتوى ده محجوب في منطقتك."
        YtDlpFailure.DRM -> "المحتوى ده محمي (DRM) ومش بيتنزّل."
        YtDlpFailure.NOT_FOUND -> "الرابط مش موجود أو اتحذف."
        YtDlpFailure.FORBIDDEN -> "الموقع رفض الطلب — جرّب تاني أو بدّل الشبكة."
        YtDlpFailure.TOO_MANY_REQUESTS -> "طلبات كتير في وقت قصير — استنى شوية وجرّب تاني."
        YtDlpFailure.UNSUPPORTED_URL -> "الرابط ده مش مدعوم."
        YtDlpFailure.NO_VIDEO -> "ملقيناش فيديو في الرابط ده."
        YtDlpFailure.LIVE_NOT_STARTED -> "البث ده لسه مبدأش."
        YtDlpFailure.FORMAT_UNAVAILABLE -> "الجودة دي مش متاحة دلوقتي."
        YtDlpFailure.BOT_CHECK -> "الموقع طالب تحقق من الـVPN/البوت — بدّل الشبكة وجرّب تاني."
        YtDlpFailure.NO_SPACE -> "مفيش مساحة فاضية كفاية على الموبايل."
        YtDlpFailure.NETWORK -> "مشكلة في الشبكة — اتأكد من الاتصال وجرّب تاني."
        YtDlpFailure.TIMEOUT -> "الطلب خد وقت أطول من اللازم — جرّب تاني."
        YtDlpFailure.ENGINE_NOT_READY -> "محرك التنزيل لسه بيجهز — استنى ثواني وجرّب تاني."
        YtDlpFailure.UNKNOWN -> "حصلت مشكلة غير متوقعة — جرّب تاني."
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class DownloaderToolModule {
    @Binds
    @Singleton
    abstract fun bindDownloaderToolGateway(impl: DownloaderToolGatewayImpl): DownloaderToolGateway
}
