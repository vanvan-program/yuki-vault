package com.yuki.vault.engine

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CsdParameterSetsTest {
    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    private fun u16(v: Int) = byteArrayOf((v shr 8).toByte(), v.toByte())

    private fun avcC(): ByteArray {
        val sps = bytes(0x67, 0x64, 0x00, 0x1F)
        val pps = bytes(0x68, 0xCE, 0x3C, 0x80)
        // version1, profile, compat, level, 0xFF(4字节NAL长度), 0xE1(1个SPS), SPS, 1个PPS, PPS
        return bytes(1, 0x64, 0x00, 0x1F, 0xFF, 0xE1) + u16(4) + sps + bytes(1) + u16(4) + pps
    }

    @Test
    fun buildsLengthPrefixedAvcParameterSets() {
        val prefix = CsdParameterSets.inBandPrefix(avcC(), "video/avc")
        val expected = bytes(
            0, 0, 0, 4, 0x67, 0x64, 0x00, 0x1F,
            0, 0, 0, 4, 0x68, 0xCE, 0x3C, 0x80,
        )
        assertArrayEquals(expected, prefix)
    }

    @Test
    fun hevcPrefixExtractsVpsSpsPpsArrays() {
        val header = ByteArray(23)
        header[0] = 1
        header[22] = 2 // 两个数组：VPS、SPS
        val vps = bytes(0x40, 0x01, 0x0C)
        val sps = bytes(0x42, 0x01, 0x01)
        val hvcC = header + bytes(0x20) + u16(1) + u16(vps.size) + vps + bytes(0x21) + u16(1) + u16(sps.size) + sps
        val prefix = CsdParameterSets.inBandPrefix(hvcC, "video/hevc")
        assertArrayEquals(
            bytes(0, 0, 0, 3, 0x40, 0x01, 0x0C, 0, 0, 0, 3, 0x42, 0x01, 0x01),
            prefix,
        )
    }

    @Test
    fun invalidOrUnsupportedInputReturnsEmpty() {
        assertArrayEquals(ByteArray(0), CsdParameterSets.inBandPrefix(ByteArray(0), "video/avc"))
        assertArrayEquals(ByteArray(0), CsdParameterSets.inBandPrefix(byteArrayOf(1, 2, 3), "video/avc"))
        // 非视频 mime 不处理
        assertArrayEquals(ByteArray(0), CsdParameterSets.inBandPrefix(avcC(), "audio/mp4a-latm"))
    }

    @Test
    fun avcConfigWithTwoSpsAndTwoPpsKeepsOrder() {
        val sps1 = bytes(0x67, 0x42, 0x00, 0x1E)
        val sps2 = bytes(0x67, 0x42, 0x00, 0x1F)
        val pps1 = bytes(0x68, 0xCE, 0x38, 0x80)
        val pps2 = bytes(0x68, 0xCE, 0x3C, 0x80)
        // 0xE2 = 2 个 SPS，0x02 = 2 个 PPS
        val csd = bytes(1, 0x42, 0x00, 0x1E, 0xFF, 0xE2) + u16(4) + sps1 + u16(4) + sps2 +
            bytes(0x02) + u16(4) + pps1 + u16(4) + pps2
        val prefix = CsdParameterSets.inBandPrefix(csd, "video/avc")
        assertEquals(32, prefix.size) // 4 个 NAL，各有 4 字节长度前缀 + 4 字节内容
        // 第二段应为第二个 SPS
        assertEquals(0x67, prefix[12].toInt() and 0xFF)
        assertEquals(0x1F, prefix[15].toInt() and 0xFF)
    }

    @Test
    fun nalLengthSizeAndProfileLevelComeFromAvcC() {
        val csd = avcC() // 0xFF → lengthSizeMinusOne=3 → 4 字节长度前缀；profile=0x64，level=0x1F
        assertEquals(4, CsdParameterSets.nalLengthSize(csd, "video/avc"))
        val (profile, level) = CsdParameterSets.profileLevel(csd, "video/avc")!!
        assertEquals(0x64, profile)
        assertEquals(0x1F, level)
    }

    @Test
    fun nalLengthSizeHandlesTwoByteLengthPrefixAndInvalidInput() {
        // 0xFD → lengthSizeMinusOne=1 → 2 字节长度前缀
        val csd = bytes(1, 0x42, 0x00, 0x1E, 0xFD, 0xE0)
        assertEquals(2, CsdParameterSets.nalLengthSize(csd, "video/avc"))
        assertEquals(0, CsdParameterSets.nalLengthSize(null, "video/avc"))
        assertEquals(0, CsdParameterSets.nalLengthSize(ByteArray(2), "video/avc"))
        assertEquals(4, CsdParameterSets.nalLengthSize(ByteArray(30) { 1 }, "video/hevc"))
        assertEquals(null, CsdParameterSets.profileLevel(null, "video/avc"))
        assertEquals(null, CsdParameterSets.profileLevel(csd, "video/hevc"))
    }

    @Test
    fun realSampleCsdBuildsPrefixWhenProvided() {
        val path = System.getenv("YUKI_VAULT_REAL_MP4_3") ?: return
        val f = File(path)
        if (!f.exists()) return
        val track = Mp4Demuxer(f).parse()
        val csd = track.csd ?: return
        val prefix = CsdParameterSets.inBandPrefix(csd, track.mime)
        assertTrue("真实样本应能解析出参数集前缀", prefix.size > 4)
        val len = ((prefix[0].toInt() and 0xFF) shl 24) or ((prefix[1].toInt() and 0xFF) shl 16) or
            ((prefix[2].toInt() and 0xFF) shl 8) or (prefix[3].toInt() and 0xFF)
        assertTrue(len in 1 until prefix.size)
        // 第一个 NAL 应为 SPS（type=7）
        assertEquals(7, prefix[4].toInt() and 0x1F)
        // 前缀总长应小于整个 csd（只是长度前缀改写，不会膨胀很多）
        assertTrue(prefix.size <= csd.size + 16)
    }
}
