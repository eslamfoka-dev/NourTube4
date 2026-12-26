package com.nourtube.app.ytdlp

import java.io.File
import java.util.Locale

/**
 * Pure command building for the clip & frame engine: yt-dlp `--download-sections` values and
 * FFmpeg argument lists. No Android, no process execution, so every string here is unit-tested
 * on the JVM (ClipCommandsTest), the same way [percentFromLine] and the info parsing are.
 */

/** Milliseconds as yt-dlp/FFmpeg seconds with millisecond precision: 12_500 -> "12.500". */
internal fun formatSeconds(ms: Long): String {
    require(ms >= 0L) { "time must not be negative: $ms" }
    return String.format(Locale.US, "%d.%03d", ms / 1000, ms % 1000)
}

/**
 * The `--download-sections` value for one range. The leading `*` is yt-dlp's syntax for a
 * time range (as opposed to a chapter title regex): 12.5s–20s -> "*12.500-20.000".
 */
internal fun downloadSectionArg(range: ClipRange): String =
    "*${formatSeconds(range.startMs)}-${formatSeconds(range.endMs)}"

/** Folder (inside the job dir) holding clip [index]'s partial/finished files: "clip-001". */
internal fun clipDirName(index: Int): String = String.format(Locale.US, "clip-%03d", index + 1)

/** "frame-00001.jpg" — 1-based so it matches FFmpeg's %05d pattern output. */
internal fun frameFileName(index: Int, format: FrameFormat): String =
    String.format(Locale.US, "frame-%05d.%s", index + 1, format.extension)

private val FRAME_NAME = Regex("""^frame-(\d+)\.(jpg|png)$""")

/** Inverse of [frameFileName]: "frame-00007.jpg" -> 6 (0-based), anything else -> null. */
internal fun frameIndexFromName(name: String): Int? =
    FRAME_NAME.matchEntire(name)?.groupValues?.get(1)?.toIntOrNull()?.minus(1)?.takeIf { it >= 0 }

/** How many frames [ClipEngine.extractFramesEvery] will produce, when the duration is known. */
internal fun estimatedFrameCount(durationMs: Long?, intervalMs: Long): Int? {
    if (durationMs == null || durationMs <= 0L || intervalMs <= 0L) return null
    // FFmpeg's fps filter emits a frame at t=0 and then every interval while the stream lasts:
    // 12s every 2.5s is 5 frames (0, 2.5, 5, 7.5, 10), i.e. ceil(duration / interval).
    return ((durationMs + intervalMs - 1) / intervalMs).toInt().coerceAtLeast(1)
}

private fun gcd(a: Long, b: Long): Long = if (b == 0L) a else gcd(b, a % b)

/** Exact fps-filter value for "one frame every [intervalMs]": 2500 -> "fps=2/5". */
internal fun fpsFilter(intervalMs: Long): String {
    require(intervalMs > 0L) { "frame interval must be positive: $intervalMs" }
    val divisor = gcd(1000L, intervalMs)
    return "fps=${1000L / divisor}/${intervalMs / divisor}"
}

/**
 * FFmpeg args for one frame at [atMs]. `-ss` before `-i` seeks by keyframe/range request,
 * which is what makes a remote frame cheap; FFmpeg still decodes forward to the exact frame.
 * [input] is a local path or an http(s) stream URL. [userAgent] is only sent for remote input.
 */
internal fun ffmpegFrameAtArgs(
    input: String,
    atMs: Long,
    output: File,
    format: FrameFormat,
    jpegQuality: Int,
    userAgent: String? = null,
): List<String> = buildList {
    add("-hide_banner")
    add("-loglevel"); add("error")
    add("-y")
    if (userAgent != null) { add("-user_agent"); add(userAgent) }
    add("-ss"); add(formatSeconds(atMs))
    add("-i"); add(input)
    add("-frames:v"); add("1")
    if (format == FrameFormat.JPG) { add("-q:v"); add(jpegQuality.coerceIn(2, 31).toString()) }
    add(output.absolutePath)
}

/**
 * FFmpeg args for frames every [intervalMs] between [startMs] and [endMs] (null = to the end).
 * Output is an image2 pattern (".../frame-%05d.jpg"); [maxFrames] caps runaway extractions
 * (a 3-hour video every second is 10k images nobody asked for).
 */
internal fun ffmpegFramesEveryArgs(
    input: String,
    intervalMs: Long,
    outputPattern: File,
    format: FrameFormat,
    jpegQuality: Int,
    maxFrames: Int,
    startMs: Long = 0L,
    endMs: Long? = null,
    userAgent: String? = null,
): List<String> {
    require(maxFrames > 0) { "maxFrames must be positive: $maxFrames" }
    require(endMs == null || endMs > startMs) { "end ($endMs) must be after start ($startMs)" }
    return buildList {
        add("-hide_banner")
        add("-loglevel"); add("error")
        add("-y")
        if (userAgent != null) { add("-user_agent"); add(userAgent) }
        if (startMs > 0L) { add("-ss"); add(formatSeconds(startMs)) }
        add("-i"); add(input)
        if (endMs != null) { add("-t"); add(formatSeconds(endMs - startMs)) }
        add("-vf"); add(fpsFilter(intervalMs))
        add("-frames:v"); add(maxFrames.toString())
        if (format == FrameFormat.JPG) { add("-q:v"); add(jpegQuality.coerceIn(2, 31).toString()) }
        add(outputPattern.absolutePath)
    }
}

/**
 * Content of the concat-demuxer list file. Paths are single-quoted; a quote inside a path is
 * written as '\'' (close, escaped quote, reopen), which is FFmpeg's documented escaping.
 */
internal fun concatListContent(files: List<File>): String =
    files.joinToString(separator = "\n", postfix = "\n") { file ->
        "file '${file.absolutePath.replace("'", "'\\''")}'"
    }

/**
 * Fast merge: concat demuxer + stream copy. Only works when every clip shares codec,
 * resolution and timebase — true for sections of one download, which is the normal case.
 */
internal fun ffmpegConcatCopyArgs(listFile: File, output: File): List<String> = listOf(
    "-hide_banner", "-loglevel", "error", "-y",
    "-f", "concat", "-safe", "0",
    "-i", listFile.absolutePath,
    "-c", "copy",
    "-movflags", "+faststart",
    output.absolutePath,
)

/**
 * Slow-but-sure merge: decode every clip and re-encode through the concat filter.
 * Used when stream copy fails (mixed codecs/resolutions). [videoCodec] is "libx264" first,
 * then the always-present native "mpeg4" if the bundled FFmpeg lacks libx264.
 * Audio-only outputs (mp3/m4a) skip video entirely.
 */
internal fun ffmpegConcatReencodeArgs(
    inputs: List<File>,
    output: File,
    videoCodec: String,
): List<String> {
    require(inputs.size >= 2) { "concat needs at least two inputs" }
    val audioOnly = output.extension.lowercase() in setOf("mp3", "m4a", "aac", "opus", "ogg")
    return buildList {
        add("-hide_banner"); add("-loglevel"); add("error"); add("-y")
        inputs.forEach { add("-i"); add(it.absolutePath) }
        val streams = inputs.indices.joinToString("") { i -> if (audioOnly) "[$i:a]" else "[$i:v][$i:a]" }
        val filter = if (audioOnly) {
            "${streams}concat=n=${inputs.size}:v=0:a=1[a]"
        } else {
            "${streams}concat=n=${inputs.size}:v=1:a=1[v][a]"
        }
        add("-filter_complex"); add(filter)
        if (!audioOnly) {
            add("-map"); add("[v]")
            add("-c:v"); add(videoCodec)
            if (videoCodec == "libx264") { add("-preset"); add("veryfast"); add("-crf"); add("20") }
            add("-pix_fmt"); add("yuv420p")
        }
        add("-map"); add("[a]")
        add("-c:a"); add(if (output.extension.equals("mp3", ignoreCase = true)) "libmp3lame" else "aac")
        if (!audioOnly) { add("-movflags"); add("+faststart") }
        add(output.absolutePath)
    }
}
