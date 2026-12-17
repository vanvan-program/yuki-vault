package com.yuki.vault.engine

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NalInspectorTest {

    private fun lengthPrefixed(vararg nals: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        for (n in nals) {
            out.write(byteArrayOf(0, 0, 0, n.size.toByte()))
            out.write(n)
        }
        return out.toByteArray()
    }

    @Test
    fun walksLengthPrefixedSampleExactly() {
        val sps = byteArrayOf(0x67, 0x64, 0x00, 0x1F)
        val idr = byteArrayOf(0x65, 0x11, 0x22, 0x33, 0x44)
        val data = lengthPrefixed(sps, idr)

        val walk = NalInspector.walkLengthPrefixed(data, 4, "video/avc")
        assertTrue("应恰好铺满样本", walk.exact)
        assertEquals(listOf(7, 5), walk.types)
        assertEquals(listOf(4, 5), walk.sizes)
        assertEquals(data.size, walk.consumed)
    }

    @Test
    fun detectsTruncatedLengthPrefixedSample() {
        val idr = byteArrayOf(0x65, 0x11, 0x22)
        val data = lengthPrefixed(idr)
        // 截掉尾部一个字节 → 最后一个 NAL 越界
        val truncated = data.copyOf(data.size - 1)
        val walk = NalInspector.walkLengthPrefixed(truncated, 4, "video/avc")
        assertFalse("越界时不应判定为铺满", walk.exact)
    }

    @Test
    fun rejectsGarbageSample() {
        val garbage = ByteArray(64) { (it * 37 % 251).toByte() }
        val walk = NalInspector.walkLengthPrefixed(garbage, 4, "video/avc")
        assertFalse(walk.exact)
    }

    @Test
    fun walksAnnexBSample() {
        val data = byteArrayOf(0, 0, 0, 1, 0x67, 0x64, 0, 0, 0, 1, 0x65, 0x11, 0x22)
        val walk = NalInspector.walkAnnexB(data, "video/avc")
        assertEquals(listOf(7, 5), walk.types)
        assertEquals(listOf(2, 3), walk.sizes)
    }

    @Test
    fun convertsLengthPrefixedToAnnexB() {
        val sps = byteArrayOf(0x67, 0x64, 0x00, 0x1F)
        val idr = byteArrayOf(0x65, 0x11, 0x22)
        val data = lengthPrefixed(sps, idr)

        val annexB = NalInspector.toAnnexB(data, 4)
        val expected = byteArrayOf(0, 0, 0, 1, 0x67, 0x64, 0x00, 0x1F, 0, 0, 0, 1, 0x65, 0x11, 0x22)
        assertArrayEquals(expected, annexB)
        assertEquals(listOf(7, 5), NalInspector.walkAnnexB(annexB, "video/avc").types)
    }

    @Test
    fun keepsOriginalWhenSampleIsNotLengthPrefixed() {
        val annexB = byteArrayOf(0, 0, 0, 1, 0x65, 0x11, 0x22, 0x33)
        assertArrayEquals(annexB, NalInspector.toAnnexB(annexB, 4))
    }

    @Test
    fun detectLayoutDistinguishesPrefixAndStartCode() {
        val prefixed = lengthPrefixed(byteArrayOf(0x65, 0x11, 0x22, 0x33))
        assertTrue(NalInspector.detectLayout(prefixed, 4, "video/avc").startsWith("长度前缀"))

        val annexB = byteArrayOf(0, 0, 0, 1, 0x65, 0x11, 0x22, 0x33)
        assertEquals("起始码", NalInspector.detectLayout(annexB, 4, "video/avc"))

        assertEquals("空样本", NalInspector.detectLayout(ByteArray(0), 4, "video/avc"))
    }

    @Test
    fun hevcNalTypesUseShiftedField() {
        // HEVC 的 NAL 类型在第 2 字节高位：(0x40 >> 1) & 0x3F = 32 (VPS)
        val vps = byteArrayOf(0x40, 0x01, 0x0C)
        val data = lengthPrefixed(vps)
        val walk = NalInspector.walkLengthPrefixed(data, 4, "video/hevc")
        assertEquals(listOf(32), walk.types)
        assertTrue(walk.describe("video/hevc").contains("VPS"))
    }

    @Test
    fun parameterSetsCanBeEmittedAsAnnexB() {
        val sps = byteArrayOf(0x67, 0x64, 0x00, 0x1F)
        val pps = byteArrayOf(0x68, 0xCE.toByte(), 0x3C, 0x80.toByte())
        val csd = byteArrayOf(1, 100, 0, 0x1F, 0xFF.toByte(), 0xE1.toByte()) +
            byteArrayOf(0, 4) + sps + byteArrayOf(1) + byteArrayOf(0, 4) + pps

        val annex = CsdParameterSets.annexBPrefix(csd, "video/avc")
        assertArrayEquals(byteArrayOf(0, 0, 0, 1) + sps + byteArrayOf(0, 0, 0, 1) + pps, annex)

        val prefixed = CsdParameterSets.inBandPrefix(csd, "video/avc")
        assertArrayEquals(byteArrayOf(0, 0, 0, 4) + sps + byteArrayOf(0, 0, 0, 4) + pps, prefixed)

        assertEquals(2, CsdParameterSets.extractNals(csd, "video/avc").size)
    }
}
