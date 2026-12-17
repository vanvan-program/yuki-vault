package com.yuki.vault.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer

class Mp4DemuxerTest {
    // ------------------------------------------------------------ 合成 MP4 构造

    private fun box(type: String, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        val d = DataOutputStream(out)
        d.writeInt(payload.size + 8)
        d.write(type.toByteArray(Charsets.ISO_8859_1))
        d.write(payload)
        return out.toByteArray()
    }

    private fun concat(vararg parts: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        for (p in parts) out.write(p)
        return out.toByteArray()
    }

    private fun i32(vararg vals: Int): ByteArray {
        val b = ByteBuffer.allocate(vals.size * 4)
        for (v in vals) b.putInt(v)
        return b.array()
    }

    private fun i16(vararg vals: Int): ByteArray {
        val b = ByteBuffer.allocate(vals.size * 2)
        for (v in vals) b.putShort(v.toShort())
        return b.array()
    }

    private fun buildSynthetic(): Pair<ByteArray, Int> {
        // mdat 负载：4 个样本，大小 100/50/60/70，字节为递增模式
        val sizes = intArrayOf(100, 50, 60, 70)
        val mdatPayload = ByteArray(sizes.sum()) { i -> (i % 251).toByte() }
        val ftyp = box("ftyp", "iso5".toByteArray() + i32(512) + "iso6mp41".toByteArray())

        // VisualSampleEntry 78 字节：width=640 @24, height=360 @26
        val vse = ByteArray(78)
        ByteBuffer.wrap(vse).putShort(6, 1) // data_reference_index
        ByteBuffer.wrap(vse).putShort(24, 640)
        ByteBuffer.wrap(vse).putShort(26, 360)
        val avcC = box("avcC", byteArrayOf(0x01, 0x42, 0x00, 0x1E, 0x11, 0x22, 0x33, 0x44))
        val avc1 = box("avc1", concat(vse, avcC))
        val stsd = box("stsd", concat(i32(0, 1), avc1))
        val stts = box("stts", concat(i32(0, 2), i32(2, 25, 2, 10)))
        val ctts = box("ctts", concat(i32(0, 3), i32(1, 10, 1, 20, 2, 0)))
        val stss = box("stss", concat(i32(0, 1), i32(1)))
        val stsc = box("stsc", concat(i32(0, 1), i32(1, 2, 1)))
        val stsz = box("stsz", concat(i32(0, 0, 4), i32(100, 50, 60, 70)))

        // 先算 stco：mdat 负载起点 = ftyp + moov + mdat头；moov 里 stco 只占固定长度
        // 先以占位 0 生成，再回填
        var stco = box("stco", concat(i32(0, 2), i32(0, 0)))
        fun buildMoov(stcoBox: ByteArray): ByteArray {
            val elst = box("elst", concat(i32(0, 1), i32(60, 10), i16(1), i16(0)))
            val edts = box("edts", elst)
            val tkhdPayload = ByteArray(84)
            ByteBuffer.wrap(tkhdPayload).putInt(0, 3) // version 0 + flags
            ByteBuffer.wrap(tkhdPayload).putInt(12, 1) // trackId
            val m = tkhdPayload
            ByteBuffer.wrap(m).putInt(40, 0x10000) // a00
            ByteBuffer.wrap(m).putInt(44, 0) // a01
            ByteBuffer.wrap(m).putInt(48, 0) // a02
            ByteBuffer.wrap(m).putInt(52, 0) // a10
            ByteBuffer.wrap(m).putInt(56, 0x10000) // a11
            ByteBuffer.wrap(m).putInt(60, 0) // a12
            ByteBuffer.wrap(m).putInt(64, 0) // a20
            ByteBuffer.wrap(m).putInt(68, 0) // a21
            ByteBuffer.wrap(m).putInt(72, 0x40000000)
            ByteBuffer.wrap(m).putInt(76, 640 shl 16)
            ByteBuffer.wrap(m).putInt(80, 360 shl 16)
            val tkhd = box("tkhd", tkhdPayload)
            val mdhd = box("mdhd", i32(0, 0, 0, 100, 60) + i16(0x55C4) + i16(0))
            val hdlr = box("hdlr", concat(i32(0, 0), "vide".toByteArray(), ByteArray(12), "VideoHandler".toByteArray() + byteArrayOf(0)))
            val stbl = box("stbl", concat(stsd, stts, stss, ctts, stsc, stsz, stcoBox))
            val minf = box("minf", stbl)
            val mdia = box("mdia", concat(mdhd, hdlr, minf))
            val trak = box("trak", concat(tkhd, edts, mdia))
            return box("moov", trak)
        }

        val moovPlaceholder = buildMoov(stco)
        val mdatPayloadStart = ftyp.size + moovPlaceholder.size + 8
        stco = box("stco", concat(i32(0, 2), i32(mdatPayloadStart, mdatPayloadStart + 150)))
        val moov = buildMoov(stco)
        require(moov.size == moovPlaceholder.size)
        val mdat = box("mdat", mdatPayload)
        return concat(ftyp, moov, mdat) to mdatPayloadStart
    }

    private fun write(name: String, bytes: ByteArray): File {
        val dir = File("build/test-outputs").apply { mkdirs() }
        val f = File(dir, name)
        f.writeBytes(bytes)
        return f
    }

    // ------------------------------------------------------------ 合成样本测试

    @Test
    fun parsesSyntheticMp4TrackAndSampleTable() {
        val (bytes, mdatStart) = buildSynthetic()
        val f = write("demux_synthetic.mp4", bytes)
        val track = Mp4Demuxer(f).parse()

        assertEquals("video/avc", track.mime)
        assertEquals("avc1", track.codecFourcc)
        assertEquals(640, track.width)
        assertEquals(360, track.height)
        assertEquals(0, track.rotation)
        assertEquals(100, track.timescale)
        assertEquals(600L, track.durationMs)
        assertEquals(4, track.samples.size)

        // 样本表：stsz / stsc(1 chunk=2 samples) / stco / stts / ctts / elst(media_time=10)
        val expectedSizes = listOf(100, 50, 60, 70)
        val expectedOffsets = listOf(0, 100, 150, 210).map { mdatStart + it }
        val expectedPtsUs = listOf(0L, 350_000L, 400_000L, 500_000L)
        val expectedSync = listOf(true, false, false, false)
        for (i in 0 until 4) {
            val s = track.samples[i]
            assertEquals("size[$i]", expectedSizes[i], s.size)
            assertEquals("offset[$i]", expectedOffsets[i].toLong(), s.offset)
            assertEquals("ptsUs[$i]", expectedPtsUs[i], s.ptsUs)
            assertEquals("sync[$i]", expectedSync[i], s.sync)
        }
        assertEquals(mdatStart.toLong() + 280L, track.samples.last().offset + track.samples.last().size)
        assertEquals(bytes.size.toLong(), mdatStart.toLong() + 280L)

        // avcC 内容
        val csd = track.csd
        assertNotNull(csd)
        assertEquals(8, csd!!.size)
        assertEquals(0x01, csd[0].toInt() and 0xFF)
        assertEquals(0x42, csd[1].toInt() and 0xFF)

        // 读取样本字节
        val s0 = Mp4Demuxer(f).readSample(track.samples[0])
        assertEquals(100, s0.size)
        assertEquals(0.toByte(), s0[0])
        assertEquals(99.toByte(), s0[99])
        val s3 = Mp4Demuxer(f).readSample(track.samples[3])
        assertEquals(70, s3.size)
        assertEquals((210 % 251).toByte(), s3[0])
    }

    @Test
    fun rejectsFileWithoutVideoTrack() {
        val ftyp = box("ftyp", "isom".toByteArray() + i32(0) + "isom".toByteArray())
        val moov = box("moov", ByteArray(0))
        val f = write("demux_novideo.mp4", concat(ftyp, moov))
        val err = runCatching { Mp4Demuxer(f).parse() }.exceptionOrNull()
        assertNotNull(err)
        assertTrue(err!!.message!!.contains("视频轨"))
    }

    @Test
    fun rejectsNonMp4() {
        val f = write("demux_html.mp4", "<html>blocked</html>".toByteArray())
        val err = runCatching { Mp4Demuxer(f).parse() }.exceptionOrNull()
        assertNotNull(err)
        assertFalse(err!!.message.isNullOrEmpty())
    }

    // ------------------------------------------------------------ 真实 X 动图 MP4（环境变量提供时校验）

    @Test
    fun parsesAnyRealSamplesProvided() {
        val paths = System.getenv("YUKI_VAULT_REAL_MP4_ANY") ?: return
        for (path in paths.split(';').map { it.trim() }.filter { it.isNotEmpty() }) {
            val f = File(path)
            if (!f.exists()) continue
            val t = Mp4Demuxer(f).parse()
            assertTrue("应解析出视频轨：$path", t.samples.isNotEmpty())
            assertTrue("应有 avcC/hvcC 配置：$path", t.csd != null && t.csd!!.isNotEmpty())
            assertTrue("时长应大于 0：$path", t.durationMs > 0)
            var lastPts = -1L
            var total = 0L
            for (s in t.samples) {
                assertTrue("样本越界：$path", s.offset >= 0 && s.offset + s.size <= f.length())
                assertTrue("PTS 应不低于首帧且非负：$path", s.ptsUs >= 0)
                lastPts = s.ptsUs
                total += s.size
            }
            assertEquals("首帧 PTS 应为 0：$path", 0L, t.samples[0].ptsUs)
            assertTrue("总样本字节应小于文件：$path", total < f.length())
        }
    }

    @Test
    fun parsesRealXAnimatedGifMp4WhenProvided() {
        val path = System.getenv("YUKI_VAULT_REAL_MP4_3") ?: return
        val f = File(path)
        if (!f.exists()) return
        val track = Mp4Demuxer(f).parse()
        assertEquals("video/avc", track.mime)
        assertEquals("avc1", track.codecFourcc)
        assertEquals(1218, track.width)
        assertEquals(1212, track.height)
        assertEquals(0, track.rotation)
        assertEquals(100, track.timescale)
        assertEquals(540L, track.durationMs)
        assertEquals(13, track.samples.size)
        val first = track.samples[0]
        assertEquals(922L, first.offset)
        assertEquals(57663, first.size)
        assertEquals(0L, first.ptsUs)
        assertTrue(first.sync)
        assertTrue(track.samples.drop(1).none { it.sync })
        // 所有样本首尾相接并铺满 mdat 负载
        var pos = 922L
        for (s in track.samples) {
            assertEquals(pos, s.offset)
            pos += s.size
        }
        assertEquals(f.length(), pos)
        val csd = track.csd
        assertNotNull(csd)
        assertTrue(csd!!.isNotEmpty())
        assertEquals(1, csd[0].toInt() and 0xFF) // avcC configurationVersion
        // 样本内容可读
        val bytes = Mp4Demuxer(f).readSample(first)
        assertEquals(57663, bytes.size)
    }
}
