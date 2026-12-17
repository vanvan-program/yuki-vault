package com.yuki.vault.engine

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer

class YuvConverterTest {
    private fun plane(bytes: ByteArray): ByteBuffer {
        val b = ByteBuffer.allocateDirect(bytes.size)
        b.put(bytes)
        b.rewind()
        return b
    }

    private fun argb(a: Int, r: Int, g: Int, b: Int) = (a shl 24) or (r shl 16) or (g shl 8) or b

    private fun rgb(pixel: Int): IntArray = intArrayOf((pixel shr 16) and 0xFF, (pixel shr 8) and 0xFF, pixel and 0xFF)

    /** 2x2 Y 平面用 4x4 实际行跨度（rowStride=4，只取前两列），U/V 全 128。 */
    private fun twoByTwo(yTop: Int, yTopRight: Int, yBottom: Int, yBottomRight: Int): Triple<YuvPlane, YuvPlane, YuvPlane> {
        val y = byteArrayOf(yTop.toByte(), yTopRight.toByte(), 0, 0, yBottom.toByte(), yBottomRight.toByte(), 0, 0)
        val chroma = byteArrayOf(128.toByte(), 128.toByte())
        return Triple(
            YuvPlane(plane(y), rowStride = 4, pixelStride = 1),
            YuvPlane(plane(chroma), rowStride = 1, pixelStride = 1),
            YuvPlane(plane(chroma), rowStride = 1, pixelStride = 1),
        )
    }

    @Test
    fun convertsBlackAndWhiteWithBt601VideoRange() {
        val (y, u, v) = twoByTwo(16, 235, 235, 16)
        val out = IntArray(4)
        YuvConverter.convert(y, u, v, 0, 0, 2, 2, 0, 2, 0 + 2, out)
        assertArrayEquals(
            intArrayOf(argb(255, 0, 0, 0), argb(255, 255, 255, 255), argb(255, 255, 255, 255), argb(255, 0, 0, 0)),
            out,
        )
    }

    @Test
    fun convertsColorToRed() {
        val yBuf = ByteArray(4) { 82.toByte() }
        val uBuf = ByteArray(1) { 90.toByte() }
        val vBuf = ByteArray(1) { 240.toByte() }
        val out = IntArray(4)
        YuvConverter.convert(
            YuvPlane(plane(yBuf), 2, 1),
            YuvPlane(plane(uBuf), 1, 1),
            YuvPlane(plane(vBuf), 1, 1),
            0, 0, 2, 2, 0, 2, 2, out,
        )
        for (p in out) {
            val (r, g, b) = rgb(p)
            assertTrue("红通道应接近 255，实际 $r", r >= 250)
            assertTrue("绿通道应接近 0，实际 $g", g <= 6)
            assertTrue("蓝通道应接近 0，实际 $b", b <= 6)
            assertEquals(255, (p ushr 24) and 0xFF)
        }
    }

    @Test
    fun rotation90MatchesClockwiseDisplay() {
        // 源: 黑 白 / 白 黑；顺时针转 90° 后显示: 白 黑 / 黑 白
        val (y, u, v) = twoByTwo(16, 235, 235, 16)
        val out = IntArray(4)
        YuvConverter.convert(y, u, v, 0, 0, 2, 2, 90, 2, 2, out)
        assertArrayEquals(
            intArrayOf(argb(255, 255, 255, 255), argb(255, 0, 0, 0), argb(255, 0, 0, 0), argb(255, 255, 255, 255)),
            out,
        )
    }

    @Test
    fun nearestNeighbourScalingUpscalesEachSourcePixelToBlock() {
        val (y, u, v) = twoByTwo(16, 235, 235, 16)
        val out = IntArray(16)
        YuvConverter.convert(y, u, v, 0, 0, 2, 2, 0, 4, 4, out)
        val white = argb(255, 255, 255, 255)
        val black = argb(255, 0, 0, 0)
        val expected = intArrayOf(
            black, black, white, white,
            black, black, white, white,
            white, white, black, black,
            white, white, black, black,
        )
        assertArrayEquals(expected, out)
    }

    @Test
    fun cropRectIsRespected() {
        // 4x4 全黑，仅 (2,2) 为白，裁剪区域 (2,2,2,2) 后左上角应为白
        val y = ByteArray(16) { 16.toByte() }
        y[2 * 4 + 2] = 235.toByte()
        val chroma = ByteArray(4) { 128.toByte() }
        val out = IntArray(4)
        YuvConverter.convert(
            YuvPlane(plane(y), 4, 1),
            YuvPlane(plane(chroma), 2, 1),
            YuvPlane(plane(chroma), 2, 1),
            2, 2, 2, 2, 0, 2, 2, out,
        )
        assertEquals(255, rgb(out[0])[0])
        assertEquals(0, rgb(out[1])[0])
        assertEquals(0, rgb(out[2])[0])
        assertEquals(0, rgb(out[3])[0])
    }

    @Test
    fun handlesSemiPlanarInterleavedChromaWithPixelStride2() {
        // 2x2 源，UV 交错：U 为 90（偏红），V 为 240；按 pixelStride=2 读取
        val y = byteArrayOf(82.toByte(), 82.toByte(), 82.toByte(), 82.toByte())
        val uv = byteArrayOf(90.toByte(), 240.toByte(), 90.toByte(), 240.toByte())
        val out = IntArray(4)
        YuvConverter.convert(
            YuvPlane(plane(y), 2, 1),
            YuvPlane(plane(uv), 2, 2),
            YuvPlane(plane(uv), 2, 2, base = 1),
            0, 0, 2, 2, 0, 2, 2, out,
        )
        for (p in out) {
            val (r, g, b) = rgb(p)
            assertTrue(r >= 250 && g <= 6 && b <= 6)
        }
    }

    @Test
    fun tinyDestinationStillSamplesValidPixel() {
        val (y, u, v) = twoByTwo(16, 235, 235, 16)
        val out = IntArray(1)
        YuvConverter.convert(y, u, v, 0, 0, 2, 2, 0, 1, 1, out)
        // 中心落在 (0,0) 区域（黑）
        assertEquals(0, rgb(out[0])[0])
        assertFalse((out[0] ushr 24 and 0xFF) != 255)
    }
}
