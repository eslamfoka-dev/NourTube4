package com.nourtube.app.ytdlp

import android.content.Context
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.concurrent.thread
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Clip & frame engine: the timeline half of the downloader.
 *
 * It is a sibling of [YtDlpEngine], not an extension of it, so existing implementations and
 * test fakes of [YtDlpEngine] keep compiling untouched. It reuses the same yt-dlp/FFmpeg
 * binaries (initialised by [YtDlpEngine.ensureReady]), the same [YtDlpException] failures and
 * the same progress conventions. No UI, no WorkManager, no file saving: callers pass a working
 * directory and get finished [File]s back, exactly like [YtDlpEngine.download].
 *
 * Every call runs on [Dispatchers.IO] and throws [YtDlpException] on failure.
 */
interface ClipEngine {

    /**
     * Downloads only [ClipDownloadRequest.ranges] via yt-dlp `--download-sections` — the rest
     * of the video is never fetched. Each range is its own yt-dlp run into `workDir/clip-00N/`
     * (so progress, resume `.part` files and failures are per clip), then, when the mode asks
     * for it, the clips are joined with [mergeClips] into `workDir/merged.mp4` (or `.mp3`).
     * [processId] lets [cancel] stop the running section download.
     */
    suspend fun downloadClips(
        request: ClipDownloadRequest,
        workDir: File,
        processId: String,
        onProgress: (ClipProgress) -> Unit = {},
    ): ClipDownloadResult

    /**
     * One frame at [atMs], written to [outputFile] (parent folders are created).
     * For a [FrameSource.RemoteUrl] this seeks into the direct stream; if the site will not
     * serve range requests, it falls back to downloading a 2-second section around [atMs]
     * with exact keyframe cuts and grabbing its first frame.
     */
    suspend fun extractFrameAt(
        source: FrameSource,
        atMs: Long,
        outputFile: File,
        format: FrameFormat = FrameFormat.JPG,
        jpegQuality: Int = 2,
    ): File

    /**
     * Frames every [intervalMs] between [startMs] and [endMs] (null = to the end), written as
     * `frame-00001.jpg`, `frame-00002.jpg`, … into [outputDir], capped at [maxFrames].
     * [durationMs] (from [AnalyzedMedia.durationSeconds]) only feeds the progress estimate.
     *
     * Note for remote sources: unlike [extractFrameAt], this reads the stream from [startMs]
     * to [endMs] — the frames are cheap, the bandwidth is the section's. Prefer a bounded
     * [endMs] for long videos.
     */
    suspend fun extractFramesEvery(
        source: FrameSource,
        intervalMs: Long,
        outputDir: File,
        format: FrameFormat = FrameFormat.JPG,
        jpegQuality: Int = 2,
        maxFrames: Int = 500,
        startMs: Long = 0L,
        endMs: Long? = null,
        durationMs: Long? = null,
        onProgress: (ClipProgress) -> Unit = {},
    ): List<FrameFile>

    /**
     * Joins [inputs] in order into [outputFile] with FFmpeg concat. Tries stream copy first
     * (seconds, no quality loss — the normal case for sections of one download); when the
     * clips do not share codec/resolution it re-encodes (libx264, then native mpeg4).
     * A single input is simply copied to [outputFile].
     */
    suspend fun mergeClips(inputs: List<File>, outputFile: File): File

    /** Stops a running section download. Returns true when a process was found. */
    fun cancel(processId: String): Boolean
}

@Singleton
class YoutubeDlClipEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val engine: YtDlpEngine,
) : ClipEngine {

    override suspend fun downloadClips(
        request: ClipDownloadRequest,
        workDir: File,
        processId: String,
        onProgress: (ClipProgress) -> Unit,
    ): ClipDownloadResult {
        engine.ensureReady()
        return withContext(Dispatchers.IO) {
            workDir.mkdirs()
            val clips = request.ranges.mapIndexed { index, range ->
                currentCoroutineContext().ensureActive()
                val clipDir = File(workDir, clipDirName(index)).apply { mkdirs() }
                // A finished clip from an earlier (paused) run is reused as-is; yt-dlp's own
                // --continue resumes a partial one. Same resume story as YtDlpEngine.download.
                val existing = finishedFile(clipDir)
                val file = existing ?: downloadSection(request, range, clipDir, processId) { percent, eta ->
                    onProgress(ClipProgress.Downloading(index, request.ranges.size, percent, eta))
                }
                ClipFile(index, range, file)
            }
            val merged = if (request.mode == ClipOutputMode.SEPARATE) {
                null
            } else {
                onProgress(ClipProgress.Merging(clips.size))
                val ext = if (request.audioOnly) "mp3" else "mp4"
                mergeClips(clips.map { it.file }, File(workDir, "merged.$ext"))
            }
            ClipDownloadResult(
                clips = if (request.mode == ClipOutputMode.MERGED) emptyList() else clips,
                mergedFile = merged,
            )
        }
    }

    /** One `--download-sections` run, with the same 403/format self-heal as [YtDlpEngine.download]. */
    private suspend fun downloadSection(
        request: ClipDownloadRequest,
        range: ClipRange,
        clipDir: File,
        processId: String,
        onProgress: (percent: Float, etaSeconds: Long) -> Unit,
    ): File {
        return try {
            downloadSectionOnce(request, range, clipDir, processId, onProgress)
        } catch (e: YtDlpException) {
            if (e.failure != YtDlpFailure.FORBIDDEN && e.failure != YtDlpFailure.FORMAT_UNAVAILABLE) throw e
            // The site changed under the bundled yt-dlp: update once and re-extract (the cached
            // info JSON holds the old version's media URLs), mirroring YtDlpEngine.download.
            engine.update()
            downloadSectionOnce(request.copy(infoJsonPath = null), range, clipDir, processId, onProgress)
        }
    }

    private suspend fun downloadSectionOnce(
        request: ClipDownloadRequest,
        range: ClipRange,
        clipDir: File,
        processId: String,
        onProgress: (percent: Float, etaSeconds: Long) -> Unit,
    ): File {
        val info = request.infoJsonPath?.let(::File)?.takeIf { it.isFile }
        val ytRequest = (if (info != null) YoutubeDLRequest(emptyList()) else YoutubeDLRequest(request.sourceUrl)).apply {
            if (info != null) addOption("--load-info-json", info.absolutePath)
            addOption("-f", request.formatSelector)
            addOption("--download-sections", downloadSectionArg(range))
            if (request.forceKeyframesAtCuts) addOption("--force-keyframes-at-cuts")
            addOption("-o", File(clipDir, "media.%(ext)s").absolutePath)
            addOption("--no-playlist")
            addOption("--no-mtime")
            addOption("--continue")
            addOption("--newline")
            addOption("--socket-timeout", "30")
            addOption("--retries", "10")
            addOption("--fragment-retries", "10")
            addOption("--concurrent-fragments", "8")
            if (request.audioOnly) {
                addOption("-x")
                addOption("--audio-format", "mp3")
                addOption("--audio-quality", "0")
            } else {
                addOption("--merge-output-format", "mp4")
            }
            request.rateLimitBytesPerSecond?.takeIf { it > 0 }?.let { addOption("-r", it.toString()) }
            request.userAgent?.let { addOption("--user-agent", it) }
        }
        runKillable(processId) {
            runCatchingClip {
                YoutubeDL.getInstance().execute(ytRequest, processId) { percent, eta, line ->
                    val p = if (percent >= 0f) percent else percentFromLine(line) ?: -1f
                    onProgress(p, eta)
                }
            }
        }
        return finishedFile(clipDir)
            ?: throw YtDlpException(YtDlpFailure.UNKNOWN, "yt-dlp finished the section but no output file was found")
    }

    override suspend fun extractFrameAt(
        source: FrameSource,
        atMs: Long,
        outputFile: File,
        format: FrameFormat,
        jpegQuality: Int,
    ): File {
        require(atMs >= 0L) { "frame time must not be negative: $atMs" }
        engine.ensureReady()
        return withContext(Dispatchers.IO) {
            outputFile.parentFile?.mkdirs()
            val (input, userAgent) = resolveInput(source)
            val direct = runCatching {
                runFfmpeg(ffmpegFrameAtArgs(input, atMs, outputFile, format, jpegQuality, userAgent))
                outputFile.takeIf { it.isFile && it.length() > 0L }
            }.getOrNull()
            if (direct != null) return@withContext direct
            if (source !is FrameSource.RemoteUrl) {
                throw YtDlpException(YtDlpFailure.UNKNOWN, "FFmpeg could not extract a frame at ${atMs}ms")
            }
            // The CDN refused seeking (no range support, expiring URL…): fetch a short exact-cut
            // section around the moment and take its first frame instead.
            val tempDir = File(outputFile.parentFile, ".frame-temp").apply { mkdirs() }
            try {
                val section = downloadSection(
                    request = ClipDownloadRequest(
                        sourceUrl = source.url,
                        infoJsonPath = source.infoJsonPath,
                        formatSelector = source.formatSelector,
                        ranges = listOf(ClipRange(atMs, atMs + FRAME_SECTION_MS)),
                        forceKeyframesAtCuts = true,
                        userAgent = source.userAgent,
                    ),
                    range = ClipRange(atMs, atMs + FRAME_SECTION_MS),
                    clipDir = tempDir,
                    processId = "frame-${System.nanoTime()}",
                ) { _, _ -> }
                runFfmpeg(ffmpegFrameAtArgs(section.absolutePath, 0L, outputFile, format, jpegQuality))
                outputFile.takeIf { it.isFile && it.length() > 0L }
                    ?: throw YtDlpException(YtDlpFailure.UNKNOWN, "FFmpeg produced no frame at ${atMs}ms")
            } finally {
                tempDir.deleteRecursively()
            }
        }
    }

    override suspend fun extractFramesEvery(
        source: FrameSource,
        intervalMs: Long,
        outputDir: File,
        format: FrameFormat,
        jpegQuality: Int,
        maxFrames: Int,
        startMs: Long,
        endMs: Long?,
        durationMs: Long?,
        onProgress: (ClipProgress) -> Unit,
    ): List<FrameFile> {
        require(intervalMs > 0L) { "frame interval must be positive: $intervalMs" }
        engine.ensureReady()
        return withContext(Dispatchers.IO) {
            outputDir.mkdirs()
            // Stale frames from a previous run would silently mix into this result.
            outputDir.listFiles()?.filter { frameIndexFromName(it.name) != null }?.forEach { it.delete() }
            onProgress(ClipProgress.ExtractingFrames(estimatedFrameCount(durationMs, intervalMs)))
            val (input, userAgent) = resolveInput(source)
            val pattern = File(outputDir, "frame-%05d.${format.extension}")
            runCatchingClip {
                runFfmpeg(
                    ffmpegFramesEveryArgs(
                        input, intervalMs, pattern, format, jpegQuality, maxFrames, startMs, endMs, userAgent,
                    ),
                )
            }
            val frames = outputDir.listFiles()
                .orEmpty()
                .mapNotNull { file -> frameIndexFromName(file.name)?.let { index -> index to file } }
                .filter { (_, file) -> file.isFile && file.length() > 0L }
                .sortedBy { it.first }
                .map { (index, file) -> FrameFile(index, startMs + index * intervalMs, file) }
            if (frames.isEmpty()) {
                throw YtDlpException(YtDlpFailure.UNKNOWN, "FFmpeg produced no frames")
            }
            frames
        }
    }

    override suspend fun mergeClips(inputs: List<File>, outputFile: File): File {
        require(inputs.isNotEmpty()) { "nothing to merge" }
        inputs.forEach { require(it.isFile) { "clip to merge does not exist: ${it.absolutePath}" } }
        engine.ensureReady()
        return withContext(Dispatchers.IO) {
            outputFile.parentFile?.mkdirs()
            if (inputs.size == 1) {
                if (inputs[0].absolutePath != outputFile.absolutePath) {
                    inputs[0].copyTo(outputFile, overwrite = true)
                }
                return@withContext outputFile
            }
            val listFile = File(outputFile.parentFile, ".concat-${System.nanoTime()}.txt")
            var lastError: Throwable? = null
            try {
                listFile.writeText(concatListContent(inputs))
                // Stream copy first (the sections-of-one-video case), then re-encode fallbacks
                // for mixed sources. Each attempt starts from a clean output file.
                val attempts: List<() -> List<String>> = listOf(
                    { ffmpegConcatCopyArgs(listFile, outputFile) },
                    { ffmpegConcatReencodeArgs(inputs, outputFile, "libx264") },
                    { ffmpegConcatReencodeArgs(inputs, outputFile, "mpeg4") },
                )
                for (attempt in attempts) {
                    currentCoroutineContext().ensureActive()
                    outputFile.delete()
                    try {
                        runFfmpeg(attempt())
                        if (outputFile.isFile && outputFile.length() > 0L) return@withContext outputFile
                        lastError = IllegalStateException("FFmpeg produced an empty merged file")
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        lastError = e
                    }
                }
                throw YtDlpException(
                    YtDlpFailure.UNKNOWN,
                    "FFmpeg could not merge ${inputs.size} clips: ${lastError?.message}",
                    lastError,
                )
            } finally {
                listFile.delete()
            }
        }
    }

    override fun cancel(processId: String): Boolean = engine.cancel(processId)

    /**
     * The FFmpeg input for [source]: a local path, or the direct stream URL from `yt-dlp -g`
     * (first line = the video stream when the selector is `bv*+ba/b`) plus its user agent.
     */
    private fun resolveInput(source: FrameSource): Pair<String, String?> = when (source) {
        is FrameSource.LocalFile -> {
            require(source.file.isFile) { "frame source does not exist: ${source.file.absolutePath}" }
            source.file.absolutePath to null
        }
        is FrameSource.RemoteUrl -> {
            val info = source.infoJsonPath?.let(::File)?.takeIf { it.isFile }
            val request = (if (info != null) YoutubeDLRequest(emptyList()) else YoutubeDLRequest(source.url)).apply {
                if (info != null) addOption("--load-info-json", info.absolutePath)
                addOption("-g")
                addOption("-f", source.formatSelector)
                addOption("--no-playlist")
                addOption("--no-warnings")
                addOption("--socket-timeout", "15")
                source.userAgent?.let { addOption("--user-agent", it) }
            }
            val out = runCatchingClip { YoutubeDL.getInstance().execute(request).out }
            val directUrl = out.lineSequence().map { it.trim() }.firstOrNull { it.startsWith("http") }
                ?: throw YtDlpException(YtDlpFailure.NO_VIDEO, "yt-dlp returned no direct stream URL")
            directUrl to source.userAgent
        }
    }

    /**
     * Runs FFmpeg with an argument list (never a shell string, so paths with spaces or quotes
     * are safe). This is the one place that touches the bundled FFmpeg binary; if a library
     * upgrade changes it, only this function changes.
     *
     * The bundled youtubedl-android 0.18.1 has NO FFmpeg execution API (its `FFmpeg` class only
     * unpacks the binary), so this runs the binary directly — the same `libffmpeg.so` in the
     * native library dir that YoutubeDL itself passes to yt-dlp as `--ffmpeg-location`. Its
     * shared libraries are the ones FFmpeg.init() extracted under
     * `youtubedl-android/packages/ffmpeg/usr/lib`, put on LD_LIBRARY_PATH exactly as
     * YoutubeDL does for its own processes.
     */
    private fun runFfmpeg(args: List<String>) {
        val ffmpeg = File(context.applicationInfo.nativeLibraryDir, "libffmpeg.so")
        val libs = File(context.noBackupFilesDir, "youtubedl-android/packages/ffmpeg/usr/lib")
        val process = ProcessBuilder(listOf(ffmpeg.absolutePath) + args)
            .redirectErrorStream(true)
            .apply {
                environment()["LD_LIBRARY_PATH"] =
                    listOf(libs.absolutePath, context.applicationInfo.nativeLibraryDir).joinToString(":")
            }
            .start()
        // Drain before waitFor: a full pipe would deadlock the child.
        val output = process.inputStream.bufferedReader().readText()
        if (process.waitFor() != 0) {
            throw YtDlpException(YtDlpFailure.UNKNOWN, "FFmpeg failed: ${output.takeLast(300)}")
        }
    }

    /** Same kill-on-cancel pattern as YoutubeDlAndroidEngine: `execute` blocks its thread. */
    private suspend fun <T> runKillable(processId: String, block: () -> T): T {
        val result = CompletableDeferred<T>()
        thread(name = "yt-dlp-clip-$processId", isDaemon = true) {
            try {
                result.complete(block())
            } catch (e: Throwable) {
                result.completeExceptionally(e)
            }
        }
        try {
            return result.await()
        } catch (e: CancellationException) {
            cancel(processId)
            throw e
        }
    }

    private companion object {
        /** Length of the fallback section fetched when a remote frame cannot be seeked to. */
        const val FRAME_SECTION_MS = 2_000L
    }
}

/** Wraps a library call so every failure leaves as a classified [YtDlpException]. */
private inline fun <T> runCatchingClip(block: () -> T): T = try {
    block()
} catch (e: YtDlpException) {
    throw e
} catch (e: YoutubeDL.CanceledException) {
    throw e
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    val text = e.message
    throw YtDlpException(classifyYtDlpError(text), text, e)
}

@Module
@InstallIn(SingletonComponent::class)
abstract class ClipEngineModule {
    @Binds
    @Singleton
    abstract fun bindClipEngine(impl: YoutubeDlClipEngine): ClipEngine
}
