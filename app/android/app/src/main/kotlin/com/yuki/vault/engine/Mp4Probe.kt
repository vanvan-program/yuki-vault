package com.yuki.vault.engine

import java.io.File
import java.io.RandomAccessFile
import kotlin.math.roundToLong

/**
 * 纯 Kotlin 的 MP4 容器探测：不依赖系统解码器。
 *
 * 用途：
 * 1. 判断下载到的文件是否真是 ISO BMFF（`ftyp`）容器，避免把代理错误页当成视频保存；
 * 2. 直接读 `moov/mvhd`（以及分片 MP4 的 `mvex/mehd`、`trak/mdia/mdhd`）拿时长，
 *    作为 `MediaMetadataRetriever` 读不到时长（例如极短的动图 MP4）时的回退。
 */
object Mp4Probe {
    data class Info(
        val isMp4: Boolean,
        val durationMs: Long?,
        val headerHex: String,
        val boxes: List<String> = emptyList(),
        /** 顶层盒子完整铺满文件，且有 ftyp + moov（结构上可被解码器打开）。 */
        val complete: Boolean = false,
        /** 完整时应有的字节数；截断时大于实际长度，用于提示“下载不完整”。 */
        val expectedBytes: Long = 0L,
    ) {
        val isCompleteMp4: Boolean get() = isMp4 && complete

        fun summary(): String {
            val b = if (boxes.isEmpty()) "无盒子" else boxes.joinToString("-")
            val st = if (complete) "结构完整" else "不完整"
            val dur = durationMs?.let { "${it}ms" } ?: "未知"
            return "$b，$st，时长 $dur"
        }
    }

    fun isMp4(file: File): Boolean = inspect(file).isMp4

    fun isCompleteMp4(file: File): Boolean = inspect(file).isCompleteMp4

    fun durationMs(file: File): Long? = inspect(file).durationMs

    fun inspect(file: File): Info {
        if (!file.exists() || file.length() < 8L) {
            return Info(false, null, headerHex(file, 8))
        }
        return try {
            RandomAccessFile(file, "r").use { raf ->
                val length = raf.length()
                var hasFtyp = false
                var hasMoov = false
                val boxes = ArrayList<String>()
                var mvhdTimescale = 0L
                var mvhdDuration = 0L
                var mehdDuration = 0L
                var maxTrackMs = 0L
                var pos = 0L
                var guard = 0
                var truncated = false
                var expected = length
                while (pos + 8L <= length && guard < 8192) {
                    guard++
                    val size32 = raf.u32(pos)
                    if (size32 < 8L && size32 != 0L && size32 != 1L) {
                        truncated = true
                        expected = pos + 8L
                        boxes.add("badbox@$pos")
                        break
                    }
                    val type = raf.type(pos + 4L)
                    var size = size32
                    var headerSize = 8L
                    if (size32 == 1L) {
                        if (pos + 16L > length) {
                            truncated = true
                            expected = pos + 16L
                            boxes.add("$type(头截断)")
                            break
                        }
                        size = raf.u64(pos + 8L)
                        headerSize = 16L
                    } else if (size32 == 0L) {
                        size = length - pos
                    }
                    if (size < headerSize || size > length - pos) {
                        truncated = true
                        expected = if (size in headerSize..(1L shl 40)) pos + size else length + 1
                        boxes.add("$type(截断)")
                        break
                    }
                    boxes.add(type)
                    when (type) {
                        "ftyp" -> hasFtyp = true
                        "moov" -> {
                            hasMoov = true
                            val moov = parseMoov(raf, pos + headerSize, pos + size)
                            mvhdTimescale = moov.timescale
                            mvhdDuration = moov.duration
                            mehdDuration = moov.mehdDuration
                            maxTrackMs = moov.maxTrackMs
                        }
                    }
                    pos += size
                }
                if (!hasFtyp) {
                    return Info(false, null, headerHex(file, 12), boxes)
                }
                val durationMs: Long? = when {
                    mvhdTimescale > 0L && mvhdDuration > 0L ->
                        (mvhdDuration * 1000.0 / mvhdTimescale).roundToLong()
                    mehdDuration > 0L && mvhdTimescale > 0L ->
                        (mehdDuration * 1000.0 / mvhdTimescale).roundToLong()
                    maxTrackMs > 0L -> maxTrackMs
                    else -> null
                }
                val complete = hasMoov && !truncated && pos == length
                Info(
                    isMp4 = true,
                    durationMs = durationMs,
                    headerHex = headerHex(file, 12),
                    boxes = boxes,
                    complete = complete,
                    expectedBytes = if (truncated) expected else length,
                )
            }
        } catch (e: Exception) {
            Info(false, null, headerHex(file, 12))
        }
    }

    private data class MoovInfo(
        val timescale: Long = 0L,
        val duration: Long = 0L,
        val mehdDuration: Long = 0L,
        val maxTrackMs: Long = 0L,
    )

    private fun parseMoov(raf: RandomAccessFile, start: Long, end: Long): MoovInfo {
        var timescale = 0L
        var duration = 0L
        var mehd = 0L
        var maxTrackMs = 0L
        var pos = start
        var guard = 0
        val limit = minOf(end, raf.length())
        while (pos + 8L <= limit && guard < 1024) {
            guard++
            val size32 = raf.u32(pos)
            if (size32 < 8L && size32 != 0L && size32 != 1L) break
            val type = raf.type(pos + 4L)
            var size = size32
            var header = 8L
            if (size32 == 1L) {
                if (pos + 16L > limit) break
                size = raf.u64(pos + 8L)
                header = 16L
            } else if (size32 == 0L) {
                size = limit - pos
            }
            if (size < header || pos + size > limit) break
            val body = pos + header
            when (type) {
                "mvhd" -> {
                    val (ts, dur) = readTimescaleDuration(raf, body, pos + size)
                    timescale = ts
                    duration = dur
                }
                "trak" -> {
                    val ms = parseTrak(raf, body, pos + size)
                    if (ms > maxTrackMs) maxTrackMs = ms
                }
                "mvex" -> {
                    val m = parseMvex(raf, body, pos + size)
                    if (m > mehd) mehd = m
                }
            }
            pos += size
        }
        return MoovInfo(timescale, duration, mehd, maxTrackMs)
    }

    /** 读取 mvhd / mdhd 的 (timescale, duration)。 */
    private fun readTimescaleDuration(raf: RandomAccessFile, body: Long, end: Long): Pair<Long, Long> {
        if (body + 4L > end) return 0L to 0L
        val version = raf.readByteAt(body).toInt() and 0xFF
        return try {
            if (version == 1) {
                // ver/flags(4) + creation(8) + modification(8) + timescale(4) + duration(8)
                if (body + 32L > end) return 0L to 0L
                val ts = raf.u32(body + 20L)
                val dur = raf.u64(body + 24L)
                ts to dur
            } else {
                // ver/flags(4) + creation(4) + modification(4) + timescale(4) + duration(4)
                if (body + 20L > end) return 0L to 0L
                val ts = raf.u32(body + 12L)
                val dur = raf.u32(body + 16L)
                ts to dur
            }
        } catch (e: Exception) {
            0L to 0L
        }
    }

    private fun parseTrak(raf: RandomAccessFile, start: Long, end: Long): Long {
        var best = 0L
        var pos = start
        var guard = 0
        val limit = minOf(end, raf.length())
        while (pos + 8L <= limit && guard < 128) {
            guard++
            val size32 = raf.u32(pos)
            if (size32 < 8L && size32 != 0L && size32 != 1L) break
            val type = raf.type(pos + 4L)
            var size = size32
            var header = 8L
            if (size32 == 1L) {
                if (pos + 16L > limit) break
                size = raf.u64(pos + 8L)
                header = 16L
            } else if (size32 == 0L) {
                size = limit - pos
            }
            if (size < header || pos + size > limit) break
            if (type == "mdia") {
                val ms = parseMdia(raf, pos + header, pos + size)
                if (ms > best) best = ms
            }
            pos += size
        }
        return best
    }

    private fun parseMdia(raf: RandomAccessFile, start: Long, end: Long): Long {
        var pos = start
        var guard = 0
        val limit = minOf(end, raf.length())
        while (pos + 8L <= limit && guard < 64) {
            guard++
            val size32 = raf.u32(pos)
            if (size32 < 8L && size32 != 0L && size32 != 1L) break
            val type = raf.type(pos + 4L)
            var size = size32
            var header = 8L
            if (size32 == 1L) {
                if (pos + 16L > limit) break
                size = raf.u64(pos + 8L)
                header = 16L
            } else if (size32 == 0L) {
                size = limit - pos
            }
            if (size < header || pos + size > limit) break
            if (type == "mdhd") {
                val (ts, dur) = readTimescaleDuration(raf, pos + header, pos + size)
                if (ts > 0L && dur > 0L) return (dur * 1000.0 / ts).roundToLong()
                return 0L
            }
            pos += size
        }
        return 0L
    }

    private fun parseMvex(raf: RandomAccessFile, start: Long, end: Long): Long {
        var pos = start
        var guard = 0
        val limit = minOf(end, raf.length())
        while (pos + 8L <= limit && guard < 64) {
            guard++
            val size32 = raf.u32(pos)
            if (size32 < 8L && size32 != 0L && size32 != 1L) break
            val type = raf.type(pos + 4L)
            var size = size32
            var header = 8L
            if (size32 == 1L) {
                if (pos + 16L > limit) break
                size = raf.u64(pos + 8L)
                header = 16L
            } else if (size32 == 0L) {
                size = limit - pos
            }
            if (size < header || pos + size > limit) break
            if (type == "mehd") {
                val body = pos + header
                if (body + 4L <= limit) {
                    val version = raf.readByteAt(body).toInt() and 0xFF
                    return if (version == 1) {
                        if (body + 12L <= limit) raf.u64(body + 4L) else 0L
                    } else {
                        raf.u32(body + 4L)
                    }
                }
            }
            pos += size
        }
        return 0L
    }

    private fun headerHex(file: File, n: Int): String {
        return try {
            val bytes = ByteArray(n)
            val read = file.inputStream().use { it.read(bytes) }
            if (read <= 0) return ""
            val sb = StringBuilder()
            for (i in 0 until read) {
                val v = bytes[i].toInt() and 0xFF
                if (v in 0x20..0x7E) sb.append(v.toChar()) else sb.append('.')
            }
            sb.toString()
        } catch (e: Exception) {
            ""
        }
    }

    private fun RandomAccessFile.readByteAt(pos: Long): Byte {
        seek(pos)
        return readByte()
    }

    private fun RandomAccessFile.u32(pos: Long): Long {
        seek(pos)
        val b = ByteArray(4)
        if (read(b) != 4) return -1L
        return ((b[0].toLong() and 0xFF) shl 24) or ((b[1].toLong() and 0xFF) shl 16) or
            ((b[2].toLong() and 0xFF) shl 8) or (b[3].toLong() and 0xFF)
    }

    private fun RandomAccessFile.u64(pos: Long): Long {
        seek(pos)
        val b = ByteArray(8)
        if (read(b) != 8) return 0L
        var v = 0L
        for (i in 0 until 8) v = (v shl 8) or (b[i].toLong() and 0xFF)
        return v
    }

    private fun RandomAccessFile.type(pos: Long): String {
        seek(pos)
        val b = ByteArray(4)
        if (read(b) != 4) return "????"
        return String(b, Charsets.ISO_8859_1)
    }
}
