package com.yuki.vault.engine

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.min

/**
 * 把 [Mp4Demuxer] 解析出的样本表重新打包成一个**结构标准**的 MP4（`ftyp` 主品牌 `isom`，
 * moov 在 mdat 之前，stbl 只保留必要盒子），供系统解析器（MediaMetadataRetriever /
 * MediaExtractor）直接读取。
 *
 * ## 为什么需要它
 * 真机日志显示系统解析器对 X 的动图 MP4 返回 `tracks=0`——连轨道都读不到，因此
 * MediaMetadataRetriever 取不到画面、MediaExtractor 也没有可用轨。而我们自己的
 * [Mp4Demuxer] 能完整、正确地解析出样本表（偏移精确铺满 mdat，NAL 遍历精确）。
 *
 * 于是把「我们读得懂、系统读不懂」的文件，重写成「系统也读得懂」的文件：
 * 样本字节**原样复制**，只重建容器结构。源文件若有 `iso5` 等系统不认的品牌、
 * 非标准的盒子顺序或编辑列表，都会在这里被规范化。
 *
 * 时间轴按原始 dts / cts 偏移重建（stts + ctts），不写 elst：PTS 偏移已在
 * [Mp4Demuxer.Sample.ptsUs] 里用过，重封装文件只用它做顺序解码，不再需要编辑列表。
 */
class Mp4Remuxer(private val source: File) {

    data class Result(val file: File, val samples: Int, val bytes: Long)

    fun remux(out: File): Result {
        val track = Mp4Demuxer(source).parse()
        val csd = track.csd?.takeIf { it.isNotEmpty() }
            ?: throw EngineException("缺少 avcC/hvcC 解码配置，无法重封装。")
        val samples = track.samples
        if (samples.isEmpty()) throw EngineException("没有可重封装的样本。")

        val payloadBytes = samples.sumOf { it.size.toLong() }
        if (payloadBytes <= 0L) throw EngineException("样本数据为空，无法重封装。")
        val mdatHeaderLen = if (payloadBytes + 8L > 0xFFFFFFFFL) 16L else 8L

        // stco 长度固定：先用占位偏移量出 moov 大小，再回填真实偏移
        val ftyp = buildFtyp()
        val placeholder = buildMoov(track, csd, samples, 0L)
        val payloadStart = ftyp.size + placeholder.size + mdatHeaderLen
        val moov = buildMoov(track, csd, samples, payloadStart)
        require(moov.size == placeholder.size) { "moov 长度在回填偏移后发生变化" }

        out.parentFile?.mkdirs()
        RandomAccessFile(source, "r").use { raf ->
            FileOutputStream(out).use { fos ->
                fos.write(ftyp)
                fos.write(moov)
                fos.write(mdatHeader(mdatHeaderLen, payloadBytes))
                val buf = ByteArray(64 * 1024)
                for (s in samples) {
                    raf.seek(s.offset)
                    var left = s.size
                    while (left > 0) {
                        val n = raf.read(buf, 0, min(left, buf.size))
                        if (n <= 0) throw EngineException("读取样本失败（offset=${s.offset}，剩余 $left 字节）。")
                        fos.write(buf, 0, n)
                        left -= n
                    }
                }
            }
        }
        EngineTrace.line(
            "重封装",
            "已生成标准 MP4：${out.name}，样本 ${samples.size}，${out.length()} 字节，" +
                "品牌 isom，moov 在前，timescale ${track.timescale}",
        )
        return Result(out, samples.size, out.length())
    }

    // ------------------------------------------------------------ 盒子构造

    private fun box(type: String, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(payload.size + 8)
        val d = DataOutputStream(out)
        d.writeInt(payload.size + 8)
        d.write(type.toByteArray(Charsets.ISO_8859_1))
        d.write(payload)
        return out.toByteArray()
    }

    private fun fullBox(type: String, version: Int, flags: Int, payload: ByteArray): ByteArray {
        val head = byteArrayOf(
            version.toByte(),
            ((flags shr 16) and 0xFF).toByte(),
            ((flags shr 8) and 0xFF).toByte(),
            (flags and 0xFF).toByte(),
        )
        return box(type, head + payload)
    }

    private fun buildFtyp(): ByteArray {
        val b = ByteBuffer.allocate(4 + 4 + 16)
        b.put("isom".toByteArray(Charsets.ISO_8859_1))
        b.putInt(0x200)
        for (brand in listOf("isom", "iso2", "avc1", "mp41")) {
            b.put(brand.toByteArray(Charsets.ISO_8859_1))
        }
        return box("ftyp", b.array())
    }

    private fun mdatHeader(headerLen: Long, payload: Long): ByteArray {
        val b = ByteBuffer.allocate(headerLen.toInt())
        if (headerLen == 16L) {
            b.putInt(1)
            b.put("mdat".toByteArray(Charsets.ISO_8859_1))
            b.putLong(payload + 16L)
        } else {
            b.putInt((payload + 8L).toInt())
            b.put("mdat".toByteArray(Charsets.ISO_8859_1))
        }
        return b.array()
    }

    private fun buildMoov(
        track: Mp4Demuxer.Track,
        csd: ByteArray,
        samples: List<Mp4Demuxer.Sample>,
        chunkOffset: Long,
    ): ByteArray {
        val timescale = track.timescale
        val n = samples.size

        // ---- stts：由 dts 差分生成，末段用总时长补齐
        val deltas = IntArray(n)
        for (i in 0 until n - 1) {
            val d = samples[i + 1].dtsTicks - samples[i].dtsTicks
            deltas[i] = if (d > 0) d.toInt() else 1
        }
        val lastDts = samples[n - 1].dtsTicks
        val totalTicks = max(track.durationMs * timescale / 1000L, lastDts + 1L)
        deltas[n - 1] = max(1L, totalTicks - lastDts).toInt()

        val stts = fullBox("stts", 0, 0, runEntries(deltas.map { it.toLong() }))
        val hasCts = samples.any { it.ctsOffsetTicks != 0L }
        val ctts = if (hasCts) {
            fullBox("ctts", 1, 0, runEntries(samples.map { it.ctsOffsetTicks }))
        } else {
            null
        }
        val allSync = samples.all { it.sync }
        val stss = if (allSync) {
            null
        } else {
            val syncIdx = samples.mapIndexedNotNull { i, s -> if (s.sync) i + 1 else null }
            val b = ByteBuffer.allocate(4 + syncIdx.size * 4)
            b.putInt(syncIdx.size)
            for (v in syncIdx) b.putInt(v)
            fullBox("stss", 0, 0, b.array())
        }

        val stsc = fullBox(
            "stsc",
            0,
            0,
            ByteBuffer.allocate(4 + 12).apply {
                putInt(1) // entry_count
                putInt(1) // first_chunk
                putInt(n) // samples_per_chunk
                putInt(1) // sample_description_index
            }.array(),
        )

        val stsz = fullBox(
            "stsz",
            0,
            0,
            ByteBuffer.allocate(8 + n * 4).apply {
                putInt(0) // sample_size = 0 → 逐样本大小
                putInt(n)
                for (s in samples) putInt(s.size)
            }.array(),
        )

        val stco = fullBox(
            "stco",
            0,
            0,
            ByteBuffer.allocate(8).apply {
                putInt(1)
                putInt(chunkOffset.toInt())
            }.array(),
        )

        val swap = track.rotation == 90 || track.rotation == 270
        val codedW = if (swap) track.height else track.width
        val codedH = if (swap) track.width else track.height
        val stsd = fullBox(
            "stsd",
            0,
            0,
            ByteBuffer.allocate(4).apply { putInt(1) }.array() + visualSampleEntry(track, csd, codedW, codedH),
        )

        val stbl = box("stbl", concat(stsd, stts, ctts, stss, stsc, stsz, stco))
        val dinf = box("dinf", fullBox("dref", 0, 0, ByteBuffer.allocate(4).apply { putInt(1) }.array() + fullBox("url ", 0, 1, ByteArray(0))))
        val vmhd = fullBox("vmhd", 0, 1, ByteArray(8))
        val minf = box("minf", concat(vmhd, dinf, stbl))

        val mediaDuration = totalTicks
        val mdhd = fullBox(
            "mdhd",
            0,
            0,
            ByteBuffer.allocate(20).apply {
                putInt(0) // creation
                putInt(0) // modification
                putInt(timescale)
                putInt(mediaDuration.toInt())
                putShort(0x55C4.toShort()) // language "und"
                putShort(0)
            }.array(),
        )
        val hdlr = fullBox(
            "hdlr",
            0,
            0,
            ByteBuffer.allocate(4 + 4 + 12).apply {
                putInt(0) // pre_defined
                put("vide".toByteArray(Charsets.ISO_8859_1))
                put(ByteArray(12)) // reserved
            }.array() + "VideoHandler".toByteArray(Charsets.ISO_8859_1) + byteArrayOf(0),
        )
        val mdia = box("mdia", concat(mdhd, hdlr, minf))

        val tkhd = fullBox(
            "tkhd",
            0,
            3, // enabled | in_movie
            ByteBuffer.allocate(80).apply {
                putInt(0) // creation
                putInt(0) // modification
                putInt(1) // track_ID
                putInt(0) // reserved
                putInt(track.durationMs.toInt()) // 以 movie timescale(1000) 计
                put(ByteArray(8)) // reserved
                putShort(0) // layer
                putShort(0) // alternate_group
                putShort(0) // volume（非音轨为 0）
                putShort(0) // reserved
                put(matrix(track.rotation))
                putInt(track.width shl 16) // 显示宽（16.16）
                putInt(track.height shl 16) // 显示高（16.16）
            }.array(),
        )
        val trak = box("trak", concat(tkhd, mdia))

        val mvhd = fullBox(
            "mvhd",
            0,
            0,
            ByteBuffer.allocate(96).apply {
                putInt(0) // creation
                putInt(0) // modification
                putInt(1000) // timescale
                putInt(track.durationMs.toInt())
                putInt(0x00010000) // rate 1.0
                putShort(0x0100.toShort()) // volume 1.0
                putShort(0) // reserved
                put(ByteArray(8)) // reserved
                put(matrix(0))
                put(ByteArray(24)) // pre_defined
                putInt(2) // next_track_ID
            }.array(),
        )
        return box("moov", concat(mvhd, trak))
    }

    /** VisualSampleEntry：78 字节固定头 + avcC/hvcC。 */
    private fun visualSampleEntry(
        track: Mp4Demuxer.Track,
        csd: ByteArray,
        codedW: Int,
        codedH: Int,
    ): ByteArray {
        val vse = ByteArray(78)
        val b = ByteBuffer.wrap(vse)
        b.putShort(6, 1) // data_reference_index
        b.putShort(24, codedW.toShort())
        b.putShort(26, codedH.toShort())
        b.putInt(28, 0x00480000) // horizresolution 72dpi
        b.putInt(32, 0x00480000) // vertresolution 72dpi
        b.putShort(40, 1) // frame_count
        b.putShort(74, 0x0018.toShort()) // depth 24
        b.putShort(76, (-1).toShort()) // pre_defined = -1
        val configType = if (track.mime.equals("video/hevc", ignoreCase = true)) "hvcC" else "avcC"
        val fourcc = track.codecFourcc.ifEmpty { "avc1" }
        return box(fourcc, vse + box(configType, csd))
    }

    /** tkhd/mvhd 的 3×3 矩阵（16.16 定点），与 [Mp4Demuxer.readTkhd] 的判定保持一致。 */
    private fun matrix(rotation: Int): ByteArray {
        val one = 0x10000
        val m = when (rotation) {
            90 -> intArrayOf(0, one, 0, -one, 0, 0, 0, 0, 0x40000000)
            180 -> intArrayOf(-one, 0, 0, 0, -one, 0, 0, 0, 0x40000000)
            270 -> intArrayOf(0, -one, 0, one, 0, 0, 0, 0, 0x40000000)
            else -> intArrayOf(one, 0, 0, 0, one, 0, 0, 0, 0x40000000)
        }
        val b = ByteBuffer.allocate(36)
        for (v in m) b.putInt(v)
        return b.array()
    }

    /** 把逐样本数值压成 (count, value) 游程。 */
    private fun runEntries(values: List<Long>): ByteArray {
        val runs = ArrayList<Pair<Int, Long>>()
        for (v in values) {
            val last = runs.lastOrNull()
            if (last != null && last.second == v) {
                runs[runs.size - 1] = (last.first + 1) to v
            } else {
                runs.add(1 to v)
            }
        }
        val b = ByteBuffer.allocate(4 + runs.size * 8)
        b.putInt(runs.size)
        for ((count, value) in runs) {
            b.putInt(count)
            b.putInt(value.toInt())
        }
        return b.array()
    }

    private fun concat(vararg parts: ByteArray?): ByteArray {
        var total = 0
        for (p in parts) if (p != null) total += p.size
        val out = ByteArray(total)
        var pos = 0
        for (p in parts) {
            if (p == null) continue
            System.arraycopy(p, 0, out, pos, p.size)
            pos += p.size
        }
        return out
    }
}
