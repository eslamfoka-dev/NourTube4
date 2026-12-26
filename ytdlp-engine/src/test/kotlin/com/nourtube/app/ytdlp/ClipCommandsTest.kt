package com.nourtube.app.ytdlp

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ClipCommandsTest {

    @Test
    fun `section arg uses yt-dlp star syntax with millisecond precision`() {
        assertEquals("*12.500-20.000", downloadSectionArg(ClipRange(12_500, 20_000)))
        assertEquals("*0.000-0.750", downloadSectionArg(ClipRange(0, 750)))
        assertEquals("*3600.001-3601.000", downloadSectionArg(ClipRange(3_600_001, 3_601_000)))
    }

    @Test
    fun `invalid ranges are rejected`() {
        try {
            ClipRange(5_000, 5_000)
            fail("expected IllegalArgumentException")
        } catch (expected: IllegalArgumentException) {
            // end must be after start
        }
        try {
            ClipRange(-1, 5_000)
            fail("expected IllegalArgumentException")
        } catch (expected: IllegalArgumentException) {
            // start must not be negative
        }
    }

    @Test
    fun `clip folders and frame names are zero padded and round trip`() {
        assertEquals("clip-001", clipDirName(0))
        assertEquals("clip-012", clipDirName(11))
        assertEquals("frame-00001.jpg", frameFileName(0, FrameFormat.JPG))
        assertEquals("frame-00123.png", frameFileName(122, FrameFormat.PNG))
        assertEquals(0, frameIndexFromName("frame-00001.jpg"))
        assertEquals(122, frameIndexFromName("frame-00123.png"))
        assertNull(frameIndexFromName("media.mp4"))
        assertNull(frameIndexFromName("frame-00001.mp4"))
    }

    @Test
    fun `fps filter is an exact reduced rational`() {
        assertEquals("fps=1/1", fpsFilter(1_000))
        assertEquals("fps=2/5", fpsFilter(2_500))
        assertEquals("fps=1/10", fpsFilter(10_000))
        assertEquals("fps=10/3", fpsFilter(300))
    }

    @Test
    fun `estimated frame count needs a duration`() {
        assertEquals(24, estimatedFrameCount(60_000, 2_500))
        assertEquals(5, estimatedFrameCount(12_000, 2_500))
        assertEquals(1, estimatedFrameCount(900, 2_500))
        assertNull(estimatedFrameCount(null, 2_500))
        assertNull(estimatedFrameCount(0, 2_500))
    }

    @Test
    fun `frame-at args seek before the input and grab one frame`() {
        val args = ffmpegFrameAtArgs("https://cdn/v.mp4", 12_500, File("/tmp/f.jpg"), FrameFormat.JPG, 2, "UA/1.0")
        assertEquals(
            listOf(
                "-hide_banner", "-loglevel", "error", "-y",
                "-user_agent", "UA/1.0",
                "-ss", "12.500", "-i", "https://cdn/v.mp4",
                "-frames:v", "1", "-q:v", "2", "/tmp/f.jpg",
            ),
            args,
        )
    }

    @Test
    fun `frames-every args bound the window and cap the count`() {
        val args = ffmpegFramesEveryArgs(
            input = "/tmp/v.mp4",
            intervalMs = 2_500,
            outputPattern = File("/tmp/frames/frame-%05d.jpg"),
            format = FrameFormat.JPG,
            jpegQuality = 3,
            maxFrames = 100,
            startMs = 5_000,
            endMs = 65_000,
        )
        assertTrue(args.windowed(2).any { it == listOf("-ss", "5.000") })
        assertTrue(args.windowed(2).any { it == listOf("-t", "60.000") })
        assertTrue(args.windowed(2).any { it == listOf("-vf", "fps=2/5") })
        assertTrue(args.windowed(2).any { it == listOf("-frames:v", "100") })
        assertEquals("/tmp/frames/frame-%05d.jpg", args.last())
    }

    @Test
    fun `concat list quotes paths and escapes embedded quotes`() {
        val content = concatListContent(listOf(File("/tmp/a b/clip-001/media.mp4"), File("/tmp/it's/media.mp4")))
        assertEquals("file '/tmp/a b/clip-001/media.mp4'\nfile '/tmp/it'\\''s/media.mp4'\n", content)
    }

    @Test
    fun `concat copy args use the demuxer with stream copy`() {
        val args = ffmpegConcatCopyArgs(File("/tmp/list.txt"), File("/tmp/merged.mp4"))
        assertTrue(args.windowed(2).any { it == listOf("-f", "concat") })
        assertTrue(args.windowed(2).any { it == listOf("-c", "copy") })
        assertEquals("/tmp/merged.mp4", args.last())
    }

    @Test
    fun `concat re-encode args build the filter for video and audio-only outputs`() {
        val inputs = listOf(File("/tmp/a.mp4"), File("/tmp/b.mp4"), File("/tmp/c.mp4"))
        val video = ffmpegConcatReencodeArgs(inputs, File("/tmp/merged.mp4"), "libx264")
        assertTrue(video.contains("[0:v][0:a][1:v][1:a][2:v][2:a]concat=n=3:v=1:a=1[v][a]"))
        assertTrue(video.windowed(2).any { it == listOf("-c:v", "libx264") })

        val audio = ffmpegConcatReencodeArgs(inputs, File("/tmp/merged.mp3"), "libx264")
        assertTrue(audio.contains("[0:a][1:a][2:a]concat=n=3:v=0:a=1[a]"))
        assertTrue(audio.windowed(2).any { it == listOf("-c:a", "libmp3lame") })
        assertTrue("-c:v" !in audio)
    }
}
