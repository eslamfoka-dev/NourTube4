package com.nourtube.app.ytdlp

import java.io.File

/**
 * Models for the clip & frame engine (download-sections, frame extraction, concat merge).
 *
 * These sit next to [YtDlpDownloadRequest] / [AnalyzedMedia] and follow the same style:
 * plain data classes in, typed [YtDlpException] out, progress through a callback.
 * The UI / ViewModel layer only ever touches these types and [ClipEngine].
 */

/** One slice of the timeline the user picked, e.g. 00:12.500 – 00:20.000. */
data class ClipRange(
    val startMs: Long,
    val endMs: Long,
    /** Optional user label ("the goal", "intro"…), carried through to [ClipFile]. */
    val label: String? = null,
) {
    init {
        require(startMs >= 0L) { "clip start must not be negative: $startMs" }
        require(endMs > startMs) { "clip end ($endMs) must be after its start ($startMs)" }
    }

    val durationMs: Long get() = endMs - startMs
}

/** What [ClipEngine.downloadClips] should hand back. */
enum class ClipOutputMode {
    /** One file per [ClipRange], in the order the ranges were given. */
    SEPARATE,

    /** Only the ranges joined into a single file (FFmpeg concat), in range order. */
    MERGED,

    /** The separate files and the merged file. */
    SEPARATE_AND_MERGED,
}

/**
 * One clip-download job, built from an [AnalyzedMedia] + the chosen [QualityOption] + the
 * ranges picked on the timeline. Only the picked sections are fetched (`--download-sections`),
 * never the whole video.
 */
data class ClipDownloadRequest(
    val sourceUrl: String,
    /** Cached `--dump-single-json` path from [AnalyzedMedia.infoJsonPath], or null to re-extract. */
    val infoJsonPath: String?,
    /** yt-dlp `-f` selector, normally [QualityOption.formatSelector]. */
    val formatSelector: String,
    val ranges: List<ClipRange>,
    val mode: ClipOutputMode = ClipOutputMode.SEPARATE,
    val audioOnly: Boolean = false,
    /**
     * Cut exactly on [ClipRange.startMs] instead of the nearest keyframe. Accurate, but FFmpeg
     * re-encodes around the cut, so it is much slower. Off = fast stream copy, the clip may
     * start up to a few seconds early on sites with sparse keyframes.
     */
    val forceKeyframesAtCuts: Boolean = false,
    /** `-r` value in bytes/second; null = unlimited. Same meaning as [YtDlpDownloadRequest]. */
    val rateLimitBytesPerSecond: Long? = null,
    /** Sent as `--user-agent`. Same meaning as [YtDlpDownloadRequest.userAgent]. */
    val userAgent: String? = null,
) {
    init {
        require(ranges.isNotEmpty()) { "at least one clip range is required" }
    }

    companion object {
        /** Convenience for the normal flow: analyzed link + picked quality + picked ranges. */
        fun from(
            media: AnalyzedMedia,
            option: QualityOption,
            ranges: List<ClipRange>,
            mode: ClipOutputMode = ClipOutputMode.SEPARATE,
            forceKeyframesAtCuts: Boolean = false,
            rateLimitBytesPerSecond: Long? = null,
            userAgent: String? = null,
        ): ClipDownloadRequest = ClipDownloadRequest(
            sourceUrl = media.sourceUrl,
            infoJsonPath = media.infoJsonPath,
            formatSelector = option.formatSelector,
            ranges = ranges,
            mode = mode,
            audioOnly = option.kind == QualityOption.Kind.AUDIO,
            forceKeyframesAtCuts = forceKeyframesAtCuts,
            rateLimitBytesPerSecond = rateLimitBytesPerSecond,
            userAgent = userAgent,
        )
    }
}

/** One finished clip file. [index] is its position in [ClipDownloadRequest.ranges]. */
data class ClipFile(
    val index: Int,
    val range: ClipRange,
    val file: File,
)

/**
 * Result of [ClipEngine.downloadClips]. [clips] is empty only in [ClipOutputMode.MERGED];
 * [mergedFile] is non-null exactly when the mode asked for a merge.
 */
data class ClipDownloadResult(
    val clips: List<ClipFile>,
    val mergedFile: File?,
)

/** Where frames come from: a file already on the phone, or a link that is never fully downloaded. */
sealed interface FrameSource {
    data class LocalFile(val file: File) : FrameSource

    /**
     * A remote link. The engine resolves the direct stream URL (`yt-dlp -g`) and lets FFmpeg
     * seek into it over HTTP, so a single frame costs a few range requests, not a download.
     */
    data class RemoteUrl(
        val url: String,
        val infoJsonPath: String? = null,
        /** Video-bearing selector; with `bv*+ba/b` the first (video) URL is used. */
        val formatSelector: String = "bv*/b",
        val userAgent: String? = null,
    ) : FrameSource {
        companion object {
            fun from(media: AnalyzedMedia, option: QualityOption, userAgent: String? = null): FrameSource =
                RemoteUrl(media.sourceUrl, media.infoJsonPath, option.formatSelector, userAgent)
        }
    }
}

enum class FrameFormat(val extension: String) {
    JPG("jpg"),
    PNG("png"),
}

/** One extracted frame. [atMs] is its position on the source timeline when known. */
data class FrameFile(
    val index: Int,
    val atMs: Long?,
    val file: File,
)

/**
 * Progress of a clip/frame job. Percent is per clip (yt-dlp does not know the whole job),
 * so the UI shows "clip 2 of 5 · 40%" rather than one misleading bar.
 */
sealed interface ClipProgress {
    data class Downloading(
        val clipIndex: Int,
        val clipCount: Int,
        /** 0–100, or < 0 when yt-dlp has not said yet. Same convention as [YtDlpProgress]. */
        val percent: Float,
        val etaSeconds: Long,
    ) : ClipProgress

    /** All sections are down; FFmpeg is joining them into one file. */
    data class Merging(val clipCount: Int) : ClipProgress

    /** Frames are being written. [expected] is null when the duration is unknown. */
    data class ExtractingFrames(val expected: Int?) : ClipProgress
}
