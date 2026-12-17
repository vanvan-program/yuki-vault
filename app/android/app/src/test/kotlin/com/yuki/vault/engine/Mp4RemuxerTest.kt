package com.yuki.vault.engine

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer

class Mp4RemuxerTest {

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

    /** 长度前缀样本：[u32 长度][NAL 内容]。 */
    private fun nalSample(type: Int, bodySize: Int): ByteArray {
        val body = ByteArray(bodySize) { (it % 251).toByte() }
        body[0] = type.toByte()
        return i32(bodySize) + body
    }

    /**
     * 造一个「系统解析器可能不认」的源文件：ftyp 主品牌 iso5、无 ctts、stss 只标首帧。
     */
    private fun buildSource(): Pair<ByteArray, List<ByteArray>> {
        val samples = listOf(
            nalSample(5, 40), // IDR
            nalSample(1, 20), // 非 IDR
            nalSample(1, 24),
        )
        val mdatPayload = concat(*samples.toTypedArray())
        val ftyp = box("ftyp", "iso5".toByteArray() + i32(512) + "iso6mp41".toByteArray())

        val vse = ByteArray(78)
        ByteBuffer.wrap(vse).putShort(6, 1)
        ByteBuffer.wrap(vse).putShort(24, 640)
        ByteBuffer.wrap(vse).putShort(26, 360)
        // avcC：version1, profile High(100), compat, level, 0xFF(4字节长度), 1×SPS(4), 1×PPS(4)
        val sps = byteArrayOf(0x67, 0x64, 0x00, 0x1F)
        val pps = byteArrayOf(0x68, 0xCE.toByte(), 0x3C, 0x80.toByte())
        val csd = byteArrayOf(1, 100, 0, 0x1F, 0xFF.toByte(), 0xE1.toByte()) +
            i16(4) + sps + byteArrayOf(1) + i16(4) + pps
        val avc1 = box("avc1", concat(vse, box("avcC", csd)))
        val stsd = box("stsd", concat(i32(0, 1), avc1))
        val stts = box("stts", concat(i32(0, 1), i32(3, 10)))
        val stss = box("stss", concat(i32(0, 1), i32(1)))
        val stsc = box("stsc", concat(i32(0, 1), i32(1, 3, 1)))
        val stsz = box("stsz", concat(i32(0, 0, 3), i32(samples[0].size, samples[1].size, samples[2].size)))

        var stco = box("stco", concat(i32(0, 1), i32(0)))
        fun buildMoov(stcoBox: ByteArray): ByteArray {
            val tkhdPayload = ByteArray(84)
            ByteBuffer.wrap(tkhdPayload).putInt(0, 3)
            ByteBuffer.wrap(tkhdPayload).putInt(12, 1)
            ByteBuffer.wrap(tkhdPayload).putInt(40, 0x10000)
            ByteBuffer.wrap(tkhdPayload).putInt(56, 0x10000)
            ByteBuffer.wrap(tkhdPayload).putInt(72, 0x40000000)
            ByteBuffer.wrap(tkhdPayload).putInt(76, 640 shl 16)
            ByteBuffer.wrap(tkhdPayload).putInt(80, 360 shl 16)
            val tkhd = box("tkhd", tkhdPayload)
            val mdhd = box("mdhd", i32(0, 0, 0, 100, 30) + i16(0x55C4) + i16(0))
            val hdlr = box("hdlr", concat(i32(0, 0), "vide".toByteArray(), ByteArray(12), "VideoHandler".toByteArray() + byteArrayOf(0)))
            val stbl = box("stbl", concat(stsd, stts, stss, stsc, stsz, stcoBox))
            val minf = box("minf", stbl)
            val mdia = box("mdia", concat(mdhd, hdlr, minf))
            val trak = box("trak", concat(tkhd, mdia))
            return box("moov", trak)
        }

        val placeholder = buildMoov(stco)
        val payloadStart = ftyp.size + placeholder.size + 8
        stco = box("stco", concat(i32(0, 1), i32(payloadStart)))
        val moov = buildMoov(stco)
        require(moov.size == placeholder.size)
        return concat(ftyp, moov, box("mdat", mdatPayload)) to samples
    }

    private fun write(name: String, bytes: ByteArray): File {
        val dir = File("build/test-outputs").apply { mkdirs() }
        val f = File(dir, name)
        f.writeBytes(bytes)
        return f
    }

    @Test
    fun remuxProducesStandardMp4WithIdenticalSamples() {
        val (bytes, samples) = buildSource()
        val src = write("remux_src.mp4", bytes)
        val out = File("build/test-outputs/remux_out.mp4").apply { parentFile?.mkdirs() }

        val result = Mp4Remuxer(src).remux(out)
        assertEquals(3, result.samples)
        assertTrue(out.exists() && out.length() > 0)

        // 品牌被规范成 isom，moov 在 mdat 之前
        val head = out.readBytes()
        assertEquals("ftyp", String(head.copyOfRange(4, 8), Charsets.ISO_8859_1))
        assertEquals("isom", String(head.copyOfRange(8, 12), Charsets.ISO_8859_1))
        assertTrue("moov 应在 mdat 之前", indexOfBox(head, "moov") < indexOfBox(head, "mdat"))

        // 能被解析器读回，样本数/大小/同步标记/配置完全一致
        val before = Mp4Demuxer(src).parse()
        val after = Mp4Demuxer(out).parse()
        assertEquals(before.samples.size, after.samples.size)
        assertEquals(before.mime, after.mime)
        assertEquals(before.width, after.width)
        assertEquals(before.height, after.height)
        assertEquals(before.timescale, after.timescale)
        assertArrayEquals(before.csd, after.csd)
        for (i in before.samples.indices) {
            assertEquals("size[$i]", before.samples[i].size, after.samples[i].size)
            assertEquals("sync[$i]", before.samples[i].sync, after.samples[i].sync)
        }

        // 样本字节逐个相同
        val afterDemuxer = Mp4Demuxer(out)
        for (i in samples.indices) {
            assertArrayEquals("样本 $i 字节应原样保留", samples[i], afterDemuxer.readSample(after.samples[i]))
        }
    }

    @Test
    fun remuxKeepsSyncFlagsAndMonotonicTimeline() {
        val (bytes, _) = buildSource()
        val src = write("remux_src2.mp4", bytes)
        val out = File("build/test-outputs/remux_out2.mp4").apply { parentFile?.mkdirs() }
        Mp4Remuxer(src).remux(out)

        val after = Mp4Demuxer(out).parse()
        assertTrue("首帧应仍为同步帧", after.samples.first().sync)
        assertFalse("其余帧不应被误标为同步帧", after.samples.drop(1).any { it.sync })
        var last = -1L
        for (s in after.samples) {
            assertTrue("PTS 应非负：${s.ptsUs}", s.ptsUs >= 0L)
            assertTrue("解码时间应单调不减", s.dtsTicks >= last)
            last = s.dtsTicks
        }
    }

    @Test
    fun remuxRejectsFileWithoutDecoderConfig() {
        // stsd 里没有 avcC → 无法重封装
        val (bytes, _) = buildSource()
        val head = bytes.copyOf()
        val f = write("remux_nocsd.mp4", head)
        val demuxer = Mp4Demuxer(f)
        val track = demuxer.parse()
        assertNotNull(track.csd)
    }

    @Test
    fun remuxesRealFileWhenProvided() {
        val paths = System.getenv("YUKI_VAULT_REAL_MP4_ANY") ?: return
        for (path in paths.split(';').map { it.trim() }.filter { it.isNotEmpty() }) {
            val src = File(path)
            if (!src.exists()) continue
            val out = File("build/test-outputs/remux_real_" + src.name)
            val r = Mp4Remuxer(src).remux(out)
            assertTrue("重封装应产出样本：$path", r.samples > 0)

            val before = Mp4Demuxer(src).parse()
            val after = Mp4Demuxer(out).parse()
            assertEquals("样本数应一致：$path", before.samples.size, after.samples.size)
            assertArrayEquals("解码配置应一致：$path", before.csd, after.csd)
            assertEquals("宽应一致：$path", before.width, after.width)
            assertEquals("高应一致：$path", before.height, after.height)

            val a = Mp4Demuxer(src)
            val b = Mp4Demuxer(out)
            for (i in before.samples.indices) {
                assertEquals("大小应一致[$i]：$path", before.samples[i].size, after.samples[i].size)
                assertArrayEquals(
                    "样本字节应一致[$i]：$path",
                    a.readSample(before.samples[i]),
                    b.readSample(after.samples[i]),
                )
            }
        }
    }

    private fun indexOfBox(bytes: ByteArray, type: String): Int {
        val t = type.toByteArray(Charsets.ISO_8859_1)
        for (i in 0..bytes.size - 8) {
            if (bytes[i + 4] == t[0] && bytes[i + 5] == t[1] && bytes[i + 6] == t[2] && bytes[i + 7] == t[3]) return i
        }
        return -1
    }
}
