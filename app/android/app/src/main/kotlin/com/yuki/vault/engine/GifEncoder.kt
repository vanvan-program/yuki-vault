package com.yuki.vault.engine

import java.io.ByteArrayOutputStream
import java.io.OutputStream

/**
 * 纯 Kotlin 的 GIF89a 动画编码器：
 * - 中位切分生成全局调色板（≤ maxColors，写出时补齐到 256 项，固定 8 位最小码长）；
 * - 逐帧写出 Graphic Control Extension + Image Descriptor + LZW 数据块；
 * - NETSCAPE2.0 循环扩展，loop=0 表示无限循环。
 *
 * 不依赖 Android 框架，JVM 单元测试与 Android 端共用同一份实现。
 */
class GifEncoder(
    private val width: Int,
    private val height: Int,
    private val maxColors: Int,
    private val defaultDelayCs: Int,
    private val loop: Int = 0,
) {
    private var palette: IntArray = IntArray(0)
    private var paletteSize: Int = 0
    private lateinit var out: OutputStream

    init {
        require(width in 1..65535 && height in 1..65535) { "GIF 尺寸不合法：${width}x$height" }
        require(maxColors in 2..256) { "调色板颜色数需在 2..256 之间" }
        require(defaultDelayCs >= 0) { "帧间隔不能为负" }
    }

    val colors: Int get() = paletteSize

    /** 用抽样像素建立全局调色板并写出文件头、逻辑屏幕描述符、全局色表与循环扩展。 */
    fun writeHeader(target: OutputStream, samplePixels: IntArray) {
        require(samplePixels.isNotEmpty()) { "调色板样本为空" }
        palette = buildPalette(samplePixels, maxColors)
        paletteSize = palette.size
        out = target

        target.write("GIF89a".toByteArray(Charsets.US_ASCII))
        writeShort(target, width)
        writeShort(target, height)
        target.write(0xF7) // 全局色表存在、8 位色深、色表 256 项
        target.write(0) // 背景色索引
        target.write(0) // 像素宽高比
        for (i in 0 until 256) {
            val rgb = if (i < paletteSize) palette[i] else 0
            target.write((rgb shr 16) and 0xFF)
            target.write((rgb shr 8) and 0xFF)
            target.write(rgb and 0xFF)
        }
        // NETSCAPE2.0 循环扩展
        target.write(0x21)
        target.write(0xFF)
        target.write(0x0B)
        target.write("NETSCAPE2.0".toByteArray(Charsets.US_ASCII))
        target.write(0x03)
        target.write(0x01)
        writeShort(target, loop)
        target.write(0)
    }

    /** 写入一帧 ARGB 像素。调用前必须已调用 [writeHeader]。 */
    fun writeFrame(frame: IntArray, delayCs: Int = defaultDelayCs) {
        require(frame.size == width * height) { "帧像素数 ${frame.size} 与尺寸 ${width}x$height 不一致" }

        // Graphic Control Extension：disposal=1（保留当前帧），无透明色
        out.write(0x21)
        out.write(0xF9)
        out.write(0x04)
        out.write(0x04)
        writeShort(out, delayCs)
        out.write(0)
        out.write(0)

        // Image Descriptor
        out.write(0x2C)
        writeShort(out, 0)
        writeShort(out, 0)
        writeShort(out, width)
        writeShort(out, height)
        out.write(0) // 无局部色表、非隔行

        val indices = ByteArray(frame.size)
        for (i in frame.indices) indices[i] = mapColor(frame[i]).toByte()
        out.write(8) // LZW minimum code size（全局色表固定 256 项）
        lzwEncode(indices, out)
        out.write(0) // 数据子块结束
    }

    fun finish() {
        out.write(0x3B)
        out.flush()
    }

    // ------------------------------------------------------------ 调色板

    private fun buildPalette(sample: IntArray, colors: Int): IntArray {
        var boxes = mutableListOf(sample.copyOf())
        while (boxes.size < colors) {
            var bestIndex = -1
            var bestRange = 0
            var bestShift = 16
            for ((i, box) in boxes.withIndex()) {
                if (box.size < 2) continue
                var rMin = 255; var rMax = 0
                var gMin = 255; var gMax = 0
                var bMin = 255; var bMax = 0
                for (c in box) {
                    val r = (c shr 16) and 0xFF
                    val g = (c shr 8) and 0xFF
                    val b = c and 0xFF
                    if (r < rMin) rMin = r
                    if (r > rMax) rMax = r
                    if (g < gMin) gMin = g
                    if (g > gMax) gMax = g
                    if (b < bMin) bMin = b
                    if (b > bMax) bMax = b
                }
                val rr = rMax - rMin
                val gr = gMax - gMin
                val br = bMax - bMin
                val range = maxOf(rr, gr, br)
                if (range > bestRange) {
                    bestRange = range
                    bestIndex = i
                    bestShift = when (range) {
                        rr -> 16
                        gr -> 8
                        else -> 0
                    }
                }
            }
            if (bestIndex < 0 || bestRange == 0) break
            val box = boxes.removeAt(bestIndex)
            val sorted = box.sortedBy { (it shr bestShift) and 0xFF }
            val mid = sorted.size / 2
            boxes.add(sorted.subList(0, mid).toIntArray())
            boxes.add(sorted.subList(mid, sorted.size).toIntArray())
        }
        return IntArray(boxes.size) { i ->
            val box = boxes[i]
            var r = 0L; var g = 0L; var b = 0L
            for (c in box) {
                r += (c shr 16) and 0xFF
                g += (c shr 8) and 0xFF
                b += c and 0xFF
            }
            val n = box.size.coerceAtLeast(1)
            (clamp((r / n).toInt()) shl 16) or (clamp((g / n).toInt()) shl 8) or clamp((b / n).toInt())
        }
    }

    private fun clamp(v: Int): Int = if (v < 0) 0 else if (v > 255) 255 else v

    private val colorCache = IntArray(1 shl 15) { -1 }

    private fun mapColor(argb: Int): Int {
        val r = (argb shr 16) and 0xFF
        val g = (argb shr 8) and 0xFF
        val b = argb and 0xFF
        val key = ((r shr 3) shl 10) or ((g shr 3) shl 5) or (b shr 3)
        val cached = colorCache[key]
        if (cached >= 0) return cached
        var best = 0
        var bestDist = Long.MAX_VALUE
        for (i in 0 until paletteSize) {
            val p = palette[i]
            val dr = r - ((p shr 16) and 0xFF)
            val dg = g - ((p shr 8) and 0xFF)
            val db = b - (p and 0xFF)
            val dist = dr.toLong() * dr + dg.toLong() * dg + db.toLong() * db
            if (dist < bestDist) {
                bestDist = dist
                best = i
                if (dist == 0L) break
            }
        }
        colorCache[key] = best
        return best
    }

    // ------------------------------------------------------------ LZW

    private fun lzwEncode(indices: ByteArray, target: OutputStream) {
        val clearCode = 256
        val eoiCode = 257
        var codeSize = 9
        var nextCode = 258
        var bitBuf = 0L
        var bitCount = 0
        val block = ByteArrayOutputStream(255)

        fun flushBlock() {
            if (block.size() == 0) return
            target.write(block.size())
            block.writeTo(target)
            block.reset()
        }

        fun emit(code: Int, size: Int) {
            bitBuf = bitBuf or (code.toLong() shl bitCount)
            bitCount += size
            while (bitCount >= 8) {
                block.write((bitBuf and 0xFF).toInt())
                bitBuf = bitBuf ushr 8
                bitCount -= 8
                if (block.size() == 255) flushBlock()
            }
        }

        // 容量 8192、负载 ≤ 50% 的整型开放寻址表，避免每像素一次 HashMap 装箱
        val tableMask = 8191
        val tableKeys = IntArray(tableMask + 1)
        val dictCodes = IntArray(tableMask + 1)
        fun lookupInsert(keyPlusOne: Int, newCode: Int): Int {
            var slot = ((keyPlusOne * -1640531527) ushr 19) and tableMask
            while (true) {
                val k = tableKeys[slot]
                if (k == 0) {
                    tableKeys[slot] = keyPlusOne
                    dictCodes[slot] = newCode
                    return -1
                }
                if (k == keyPlusOne) return dictCodes[slot]
                slot = (slot + 1) and tableMask
            }
        }
        emit(clearCode, codeSize)
        if (indices.isEmpty()) {
            emit(eoiCode, codeSize)
        } else {
            var prefix = indices[0].toInt() and 0xFF
            for (i in 1 until indices.size) {
                val k = indices[i].toInt() and 0xFF
                val key = (prefix shl 8) or k
                val found = lookupInsert(key + 1, nextCode)
                if (found >= 0) {
                    prefix = found
                } else {
                    emit(prefix, codeSize)
                    if (nextCode < 4096) {
                        nextCode++
                        if (nextCode > (1 shl codeSize) && codeSize < 12) codeSize++
                    } else {
                        emit(clearCode, codeSize)
                        tableKeys.fill(0)
                        nextCode = 258
                        codeSize = 9
                    }
                    prefix = k
                }
            }
            emit(prefix, codeSize)
            emit(eoiCode, codeSize)
        }
        if (bitCount > 0) {
            block.write((bitBuf and 0xFF).toInt())
        }
        flushBlock()
    }

    private fun writeShort(o: OutputStream, v: Int) {
        o.write(v and 0xFF)
        o.write((v ushr 8) and 0xFF)
    }

    companion object {
        /** 便捷入口：把全部帧作为调色板样本并写出完整 GIF。 */
        fun encodeFrames(
            target: OutputStream,
            width: Int,
            height: Int,
            frames: List<IntArray>,
            maxColors: Int,
            delayCs: Int,
            loop: Int = 0,
        ) {
            require(frames.isNotEmpty()) { "至少需要一帧" }
            val encoder = GifEncoder(width, height, maxColors, delayCs, loop)
            encoder.writeHeader(target, sampleFromFrames(frames))
            for (f in frames) encoder.writeFrame(f, delayCs)
            encoder.finish()
        }

        /** 从若干帧均匀抽样，最多取 60,000 个像素，避免调色板计算过重。 */
        fun sampleFromFrames(frames: List<IntArray>, maxSamples: Int = 60_000): IntArray {
            val total = frames.sumOf { it.size }
            if (total == 0) return IntArray(0)
            val step = maxOf(1, total / maxSamples)
            val out = ArrayList<Int>(minOf(total, maxSamples) + 1)
            var counter = 0
            for (f in frames) {
                for (p in f) {
                    if (counter % step == 0) out.add(p and 0xFFFFFF)
                    counter++
                }
            }
            return out.toIntArray()
        }
    }
}
