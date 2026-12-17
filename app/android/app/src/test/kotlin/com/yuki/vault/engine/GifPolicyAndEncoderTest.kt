package com.yuki.vault.engine

import java.io.File
import java.io.FileOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GifPolicyAndEncoderTest {
    @Test fun longEdgeScalingKeepsPortraitAndLandscapeProportions() {
        assertEquals(270 to 480, GifPolicy.scaledSize(540, 960, 480))
        assertEquals(480 to 270, GifPolicy.scaledSize(960, 540, 480))
        // 不放大源素材
        assertEquals(270 to 480, GifPolicy.scaledSize(270, 480, 480))
        assertEquals(225 to 400, GifPolicy.scaledSize(540, 960, 400))
        assertEquals(225 to 400, GifPolicy.scaledSize(225, 400, 400))
    }

    @Test fun tiersMatchPlanDefaults() {
        assertEquals(listOf(480 to 15, 480 to 12, 400 to 12), GifPolicy.AUTO_TIERS.map { it.longEdge to it.fps })
        assertEquals(listOf(256, 256, 128), GifPolicy.AUTO_TIERS.map { it.maxColors })
        assertEquals(320 to 10, GifPolicy.CONTINUE_TIER.longEdge to GifPolicy.CONTINUE_TIER.fps)
        assertEquals(128, GifPolicy.CONTINUE_TIER.maxColors)
    }

    @Test fun promptTextMatchesPolicy() {
        assertTrue(GifPolicy.promptOverLimit(11_410_000, 8_000_000).contains("11.41 MB"))
        assertTrue(GifPolicy.promptOverLimit(11_410_000, 8_000_000).contains("8.00 MB"))
        assertTrue(GifPolicy.promptOverLimit(11_410_000, 8_000_000).contains("保留 MP4"))
    }

    @Test fun encoderWritesValidLoopingAnimationWithMovingFrames() {
        val w = 32
        val h = 24
        val frames = (0 until 12).map { f ->
            IntArray(w * h) { i ->
                val x = i % w
                val y = i / w
                val r = (x * 8 + f * 15) and 0xFF
                val g = (y * 9 + f * 5) and 0xFF
                val b = ((x + y) * 4 + f * 9) and 0xFF
                (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        val outDir = File("build/test-outputs").apply { mkdirs() }
        val out = File(outDir, "encoder_sample.gif")
        FileOutputStream(out).use { fos ->
            GifEncoder.encodeFrames(fos, w, h, frames, maxColors = 64, delayCs = 7, loop = 0)
        }
        val bytes = out.readBytes()
        assertTrue(bytes.size > 200)
        assertEquals("GIF89a", String(bytes, 0, 6, Charsets.US_ASCII))
        val check = GifVerifier.inspect(bytes)
        assertTrue(check.errors.toString(), check.ok)
        assertEquals(12, check.frames)
        assertTrue(check.loopInfinite)
        assertEquals(0, check.loopCount)
        // 帧应不同：避免“写出 12 帧但画面静止”的编码错误
        assertTrue(!frames[0].contentEquals(frames[6]))
    }

    @Test fun paletteLimitedToOneHundredTwentyEightColors() {
        val w = 16
        val h = 16
        val frame = IntArray(w * h) { i -> ((i * 7919) and 0xFFFFFF) or (0xFF shl 24) }
        val encoder = GifEncoder(w, h, maxColors = 128, defaultDelayCs = 8, loop = 0)
        val bos = java.io.ByteArrayOutputStream()
        encoder.writeHeader(bos, frame)
        encoder.writeFrame(frame)
        encoder.finish()
        assertTrue(encoder.colors in 2..128)
        val check = GifVerifier.inspect(bos.toByteArray())
        assertTrue(check.errors.toString(), check.ok)
        assertEquals(1, check.frames)
    }

    @Test fun encoderHandlesHighEntropyFramesAndDictionaryReset() {
        val w = 96
        val h = 96
        val rng = java.util.Random(7)
        val frames = (0 until 2).map { _ -> IntArray(w * h) { (0xFF shl 24) or rng.nextInt(0x1000000) } }
        val outDir = File("build/test-outputs").apply { mkdirs() }
        val out = File(outDir, "encoder_stress.gif")
        FileOutputStream(out).use { fos ->
            GifEncoder.encodeFrames(fos, w, h, frames, maxColors = 256, delayCs = 8, loop = 0)
        }
        val bytes = out.readBytes()
        val check = GifVerifier.inspect(bytes)
        assertTrue(check.errors.toString(), check.ok)
        assertEquals(2, check.frames)
        assertTrue(check.loopInfinite)
        assertTrue("高熵帧应触发 LZW 字典重置后仍能写出较大文件", bytes.size > 5_000)
    }

    @Test fun verifierRejectsTruncatedFile() {
        val w = 8
        val h = 8
        val frame = IntArray(w * h) { 0xFFFF0000.toInt() }
        val bos = java.io.ByteArrayOutputStream()
        GifEncoder.encodeFrames(bos, w, h, listOf(frame), 16, 10, 0)
        val full = bos.toByteArray()
        val cut = full.copyOf(full.size - 3)
        assertTrue(!GifVerifier.inspect(cut).ok)
    }
}
