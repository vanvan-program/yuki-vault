package com.yuki.vault.engine

import java.io.File
import java.io.RandomAccessFile
import kotlin.math.roundToLong

/**
 * 纯 Kotlin 的 MP4 解复用器（不依赖 MediaExtractor / MediaMetadataRetriever）。
 *
 * 背景：X 的 tweet_video MP4 使用 `ftyp` 主品牌 `iso5`。部分系统/厂商的
 * MediaExtractor 会把这种文件识别为 0 条轨道（tracks=0），导致无法解码。
 * 这里直接读取 `moov` 里的视频 `trak` 与 `stbl` 样本表，得到每个样本的
 * 文件偏移、大小、PTS 和解码配置（avcC/hvcC），供 MediaCodec 直接解码。
 */
class Mp4Demuxer(private val file: File) {
    class DemuxException(message: String) : Exception(message)

    data class Sample(
        val offset: Long,
        val size: Int,
        /** 展示时间戳（微秒，已按 elst 的 media_time 平移，最小为 0）。 */
        val ptsUs: Long,
        val sync: Boolean,
        /** 解码时间戳（原始 timescale 单位，未平移）；重封装时按它写 stts。 */
        val dtsTicks: Long = 0L,
        /** 合成时间偏移（原始 timescale 单位，可为负）；重封装时按它写 ctts。 */
        val ctsOffsetTicks: Long = 0L,
    )

    data class Track(
        val mime: String,
        val codecFourcc: String,
        /** avcC / hvcC 盒子的内容（不带盒子头），用作 MediaFormat 的 csd-0；没有则为 null。 */
        val csd: ByteArray?,
        /** 显示宽高（已按 rotation 交换）。 */
        val width: Int,
        val height: Int,
        val rotation: Int,
        val timescale: Int,
        val durationMs: Long,
        val samples: List<Sample>,
    )

    private class Box(val type: String, val start: Long, val payload: Long, val end: Long)

    private class StscEntry(val firstChunk: Int, val samplesPerChunk: Int)

    fun parse(): Track {
        if (!file.exists() || file.length() < 16L) throw DemuxException("文件不存在或过小")
        RandomAccessFile(file, "r").use { raf ->
            val length = raf.length()
            val top = children(raf, 0L, length)
            if (top.none { it.type == "ftyp" }) throw DemuxException("不是 MP4（缺少 ftyp）")
            val moov = top.firstOrNull { it.type == "moov" } ?: throw DemuxException("缺少 moov")
            val moovKids = children(raf, moov.payload, moov.end)

            // 逐个 trak 找 handler 为 'vide' 的视频轨
            var chosen: Track? = null
            var lastReason: String? = null
            for (trak in moovKids.filter { it.type == "trak" }) {
                try {
                    val track = parseTrak(raf, trak)
                    if (track != null) {
                        chosen = track
                        break
                    }
                } catch (e: Exception) {
                    lastReason = e.message ?: e.javaClass.simpleName
                }
            }
            return chosen ?: throw DemuxException("没有可解码的视频轨" + (lastReason?.let { "（$it）" } ?: ""))
        }
    }

    /** 读取单个样本的字节。 */
    fun readSample(sample: Sample): ByteArray {
        val bytes = ByteArray(sample.size)
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(sample.offset)
            raf.readFully(bytes)
        }
        return bytes
    }

    // ------------------------------------------------------------ 单条轨解析

    private fun parseTrak(raf: RandomAccessFile, trak: Box): Track? {
        val trakKids = children(raf, trak.payload, trak.end)
        val mdia = trakKids.firstOrNull { it.type == "mdia" } ?: return null
        val mdiaKids = children(raf, mdia.payload, mdia.end)
        val hdlr = mdiaKids.firstOrNull { it.type == "hdlr" } ?: return null
        val handler = readFourcc(raf, hdlr.payload + 8)
        if (handler != "vide") return null

        val mdhd = mdiaKids.firstOrNull { it.type == "mdhd" }
            ?: throw DemuxException("缺少 mdhd")
        val (timescale, durationTicks) = readMdhd(raf, mdhd)
        if (timescale <= 0) throw DemuxException("timescale 为 0")

        val minf = mdiaKids.firstOrNull { it.type == "minf" } ?: throw DemuxException("缺少 minf")
        val stbl = children(raf, minf.payload, minf.end).firstOrNull { it.type == "stbl" }
            ?: throw DemuxException("缺少 stbl")
        val stblKids = children(raf, stbl.payload, stbl.end)

        // 1) 样本描述：编码格式 / 宽高 / 解码配置
        val stsd = stblKids.firstOrNull { it.type == "stsd" } ?: throw DemuxException("缺少 stsd")
        val entry = children(raf, stsd.payload + 8, stsd.end).firstOrNull()
            ?: throw DemuxException("stsd 为空")
        val fourcc = readFourcc(raf, entry.payload - 4)
        val mime = mimeOf(fourcc) ?: throw DemuxException("不支持的编码 $fourcc")
        val entryKids = children(raf, entry.payload + 78, entry.end)
        val csdBox = entryKids.firstOrNull { it.type == "avcC" || it.type == "hvcC" }
        val csd = csdBox?.let { readBytes(raf, it.payload, (it.end - it.payload).toInt()) }
        val sampleW = readU16(raf, entry.payload + 24)
        val sampleH = readU16(raf, entry.payload + 26)

        // 2) 轨道头（旋转与宽高兜底）
        val tkhd = trakKids.firstOrNull { it.type == "tkhd" }
        val (tkW, tkH, rotation) = if (tkhd != null) readTkhd(raf, tkhd) else Triple(0, 0, 0)

        // 3) 编辑列表：media_time 平移（X 的 MP4 用它抵消 B 帧延迟）
        var mediaTimeOffset = 0L
        val edts = trakKids.firstOrNull { it.type == "edts" }
        if (edts != null) {
            val elst = children(raf, edts.payload, edts.end).firstOrNull { it.type == "elst" }
            if (elst != null) {
                mediaTimeOffset = readElstMediaTime(raf, elst, timescale)
            }
        }

        // 4) 样本表
        val sizes = readStsz(raf, stblKids.firstOrNull { it.type == "stsz" }
            ?: throw DemuxException("缺少 stsz"))
        val n = sizes.size
        if (n == 0) throw DemuxException("没有样本")
        val dts = LongArray(n)
        stblKids.firstOrNull { it.type == "stts" }?.let { expandStts(raf, it, dts) }
        val ctsOffset = LongArray(n)
        stblKids.firstOrNull { it.type == "ctts" }?.let { expandCtts(raf, it, ctsOffset) }
        val syncSet: Set<Int>? = stblKids.firstOrNull { it.type == "stss" }?.let { readStss(raf, it) }
        val chunkOffsets = (stblKids.firstOrNull { it.type == "stco" }?.let { readStco(raf, it, false) }
            ?: stblKids.firstOrNull { it.type == "co64" }?.let { readStco(raf, it, true) }
            ?: throw DemuxException("缺少 stco"))
        val stsc = readStsc(raf, stblKids.firstOrNull { it.type == "stsc" }
            ?: throw DemuxException("缺少 stsc"))

        val offsets = buildOffsets(n, sizes, stsc, chunkOffsets)

        // 5) 组装样本：偏移/大小/PTS/同步标记，并校验都在文件范围内
        val fileLen = raf.length()
        val samples = ArrayList<Sample>(n)
        var lastPtsUs = 0L
        for (i in 0 until n) {
            val off = offsets[i]
            val sz = sizes[i]
            if (off < 0 || sz <= 0 || off + sz > fileLen) {
                throw DemuxException("样本 $i 越界（offset=$off,size=$sz,file=$fileLen）")
            }
            val ptsTicks = dts[i] + ctsOffset[i] - mediaTimeOffset
            val ptsUs = (ptsTicks * 1_000_000.0 / timescale).roundToLong().coerceAtLeast(0L)
            lastPtsUs = maxOf(lastPtsUs, ptsUs)
            val sync = syncSet == null || syncSet.contains(i + 1)
            samples.add(Sample(off, sz, ptsUs, sync, dts[i], ctsOffset[i]))
        }

        var durationMs = if (durationTicks > 0L) (durationTicks * 1000.0 / timescale).roundToLong() else 0L
        if (durationMs <= 0L) durationMs = (lastPtsUs + 1_000L) / 1000L

        val rawW = if (sampleW > 0) sampleW else tkW
        val rawH = if (sampleH > 0) sampleH else tkH
        if (rawW <= 0 || rawH <= 0) throw DemuxException("宽高无效")
        val swap = rotation == 90 || rotation == 270
        return Track(
            mime = mime,
            codecFourcc = fourcc,
            csd = csd,
            width = if (swap) rawH else rawW,
            height = if (swap) rawW else rawH,
            rotation = rotation,
            timescale = timescale,
            durationMs = durationMs,
            samples = samples,
        )
    }

    private fun mimeOf(fourcc: String): String? = when (fourcc) {
        "avc1", "avc3" -> "video/avc"
        "hvc1", "hev1" -> "video/hevc"
        "mp4v" -> "video/mp4v-es"
        "vp09" -> "video/x-vnd.on2.vp9"
        "av01" -> "video/av01"
        else -> null
    }

    private fun readMdhd(raf: RandomAccessFile, mdhd: Box): Pair<Int, Long> {
        raf.seek(mdhd.payload)
        val version = raf.readUnsignedByte()
        return if (version == 1) {
            raf.seek(mdhd.payload + 20)
            val ts = raf.readInt()
            val dur = raf.readLong()
            ts to dur
        } else {
            raf.seek(mdhd.payload + 12)
            val ts = raf.readInt()
            val dur = raf.readInt().toLong() and 0xFFFFFFFFL
            ts to dur
        }
    }

    private fun readTkhd(raf: RandomAccessFile, tkhd: Box): Triple<Int, Int, Int> {
        val p = tkhd.payload
        val version = runCatching { readU8(raf, p) }.getOrDefault(0)
        val dyn = if (version == 1) 36 else 24
        val matrix = p + dyn + 16
        val a00 = readS32(raf, matrix)
        val a01 = readS32(raf, matrix + 4)
        val a10 = readS32(raf, matrix + 12)
        val a11 = readS32(raf, matrix + 16)
        val one = 0x10000
        val rotation = when {
            a00 == one && a01 == 0 && a10 == 0 && a11 == one -> 0
            a00 == 0 && a01 == one && a10 == -one && a11 == 0 -> 90
            a00 == 0 && a01 == -one && a10 == one && a11 == 0 -> 270
            a00 == -one && a01 == 0 && a10 == 0 && a11 == -one -> 180
            else -> 0
        }
        val w = (readU32(raf, p + dyn + 52) shr 16).toInt()
        val h = (readU32(raf, p + dyn + 56) shr 16).toInt()
        return Triple(w, h, rotation)
    }

    private fun readElstMediaTime(raf: RandomAccessFile, elst: Box, timescale: Int): Long {
        val p = elst.payload
        val version = readU8(raf, p)
        val count = readU32(raf, p + 4).toInt()
        var off = p + 8
        for (i in 0 until minOf(count, 16)) {
            val segmentDuration: Long
            val mediaTime: Long
            if (version == 1) {
                segmentDuration = readU64(raf, off)
                mediaTime = readU64(raf, off + 8)
                off += 20
            } else {
                segmentDuration = readU32(raf, off)
                mediaTime = readU32(raf, off + 4).toInt().toLong()
                off += 12
            }
            if (mediaTime >= 0L) {
                // 第一个非空编辑：从 media_time 开始播放
                return mediaTime
            }
            // media_time == -1 是空编辑（首段延迟），对 GIF 起始帧影响可忽略
        }
        return 0L
    }

    private fun readStsz(raf: RandomAccessFile, stsz: Box): IntArray {
        val p = stsz.payload
        val uniform = readU32(raf, p + 4)
        val count = readU32(raf, p + 8).toInt()
        if (count < 0 || count > 2_000_000) throw DemuxException("样本数异常：$count")
        val out = IntArray(count)
        if (uniform != 0L) {
            out.fill(uniform.toInt())
        } else {
            raf.seek(p + 12)
            for (i in 0 until count) out[i] = raf.readInt()
        }
        return out
    }

    private fun expandStts(raf: RandomAccessFile, stts: Box, dts: LongArray) {
        val p = stts.payload
        val entries = readU32(raf, p + 4).toInt()
        raf.seek(p + 8)
        var idx = 0
        var acc = 0L
        for (e in 0 until minOf(entries, 200_000)) {
            val count = raf.readInt()
            val delta = raf.readInt()
            for (k in 0 until count) {
                if (idx >= dts.size) return
                dts[idx] = acc
                acc += delta
                idx++
            }
        }
    }

    private fun expandCtts(raf: RandomAccessFile, ctts: Box, out: LongArray) {
        val p = ctts.payload
        val version = readU8(raf, p)
        val entries = readU32(raf, p + 4).toInt()
        raf.seek(p + 8)
        var idx = 0
        for (e in 0 until minOf(entries, 200_000)) {
            val count = raf.readInt()
            val raw = raf.readInt()
            // version 0: 无符号偏移；version 1: 有符号偏移
            val offset = if (version == 0) (raw.toLong() and 0xFFFFFFFFL) else raw.toLong()
            for (k in 0 until count) {
                if (idx >= out.size) return
                out[idx] = offset
                idx++
            }
        }
    }

    private fun readStss(raf: RandomAccessFile, stss: Box): Set<Int> {
        val p = stss.payload
        val count = readU32(raf, p + 4).toInt()
        val set = HashSet<Int>(count * 2)
        raf.seek(p + 8)
        for (i in 0 until minOf(count, 2_000_000)) set.add(raf.readInt())
        return set
    }

    private fun readStco(raf: RandomAccessFile, box: Box, is64: Boolean): LongArray {
        val p = box.payload
        val count = readU32(raf, p + 4).toInt()
        if (count < 0 || count > 2_000_000) throw DemuxException("chunk 数异常：$count")
        val out = LongArray(count)
        raf.seek(p + 8)
        for (i in 0 until count) {
            out[i] = if (is64) raf.readLong() else (raf.readInt().toLong() and 0xFFFFFFFFL)
        }
        return out
    }

    private fun readStsc(raf: RandomAccessFile, stsc: Box): List<StscEntry> {
        val p = stsc.payload
        val count = readU32(raf, p + 4).toInt()
        val out = ArrayList<StscEntry>(minOf(count, 4096))
        raf.seek(p + 8)
        for (i in 0 until minOf(count, 200_000)) {
            val firstChunk = raf.readInt()
            val samplesPerChunk = raf.readInt()
            raf.readInt() // sample_description_index
            out.add(StscEntry(firstChunk, samplesPerChunk))
        }
        return out
    }

    private fun buildOffsets(
        n: Int,
        sizes: IntArray,
        stsc: List<StscEntry>,
        chunkOffsets: LongArray,
    ): LongArray {
        val offsets = LongArray(n) { -1L }
        var sampleIdx = 0
        var sc = 0
        for (c in chunkOffsets.indices) {
            val chunkNumber = c + 1
            while (sc + 1 < stsc.size && stsc[sc + 1].firstChunk <= chunkNumber) sc++
            val spc = stsc.getOrNull(sc)?.samplesPerChunk ?: break
            if (spc <= 0) break
            var off = chunkOffsets[c]
            for (k in 0 until spc) {
                if (sampleIdx >= n) break
                offsets[sampleIdx] = off
                off += sizes[sampleIdx]
                sampleIdx++
            }
            if (sampleIdx >= n) break
        }
        return offsets
    }

    // ------------------------------------------------------------ 盒子与基础读取

    private fun children(raf: RandomAccessFile, start: Long, end: Long): List<Box> {
        val out = ArrayList<Box>()
        var pos = start
        var guard = 0
        val limit = minOf(end, raf.length())
        while (pos + 8 <= limit && guard < 8192) {
            guard++
            raf.seek(pos)
            val size32 = raf.readInt().toLong() and 0xFFFFFFFFL
            val type = String(readBytes(raf, pos + 4, 4), Charsets.ISO_8859_1)
            var header = 8L
            var size = size32
            if (size32 == 1L) {
                if (pos + 16 > limit) break
                raf.seek(pos + 8)
                size = raf.readLong()
                header = 16L
            } else if (size32 == 0L) {
                size = limit - pos
            }
            if (size < header || size > limit - pos) break
            out.add(Box(type, pos, pos + header, pos + size))
            pos += size
        }
        return out
    }

    private fun readU8(raf: RandomAccessFile, pos: Long): Int {
        raf.seek(pos)
        return raf.readUnsignedByte()
    }

    private fun readU16(raf: RandomAccessFile, pos: Long): Int {
        raf.seek(pos)
        return raf.readUnsignedShort()
    }

    private fun readU32(raf: RandomAccessFile, pos: Long): Long {
        raf.seek(pos)
        return raf.readInt().toLong() and 0xFFFFFFFFL
    }

    private fun readS32(raf: RandomAccessFile, pos: Long): Int {
        raf.seek(pos)
        return raf.readInt()
    }

    private fun readU64(raf: RandomAccessFile, pos: Long): Long {
        raf.seek(pos)
        return raf.readLong()
    }

    private fun readFourcc(raf: RandomAccessFile, pos: Long): String =
        String(readBytes(raf, pos, 4), Charsets.ISO_8859_1)

    private fun readBytes(raf: RandomAccessFile, pos: Long, len: Int): ByteArray {
        val b = ByteArray(len)
        raf.seek(pos)
        raf.readFully(b)
        return b
    }
}
