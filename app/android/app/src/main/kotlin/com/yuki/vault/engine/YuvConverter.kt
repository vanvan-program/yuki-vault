package com.yuki.vault.engine

import java.nio.ByteBuffer
import java.util.Arrays

/**
 * 一个 YUV 平面视图：支持 Image 得到的平面（pixelStride 可能为 2）和 ByteBuffer 原始布局。
 * 采样用绝对下标，不改变 buffer 的 position/limit。
 */
class YuvPlane(
    private val buffer: ByteBuffer,
    val rowStride: Int,
    val pixelStride: Int,
    private val base: Int = 0,
) {
    /** 读取 (row, col) 处的 0..255 字节；越界时夹到 buffer 范围内，避免异常。 */
    fun sample(row: Int, col: Int): Int {
        val idx = base + row * rowStride + col * pixelStride
        if (idx < 0 || idx >= buffer.capacity()) return 128
        return buffer.get(idx).toInt() and 0xFF
    }
}

/**
 * 纯 Kotlin 的 YUV420 -> ARGB 转换（BT.601 limited range + 最近邻缩放 + 旋转）。
 * 不依赖 Android 框架，便于在 JVM 上做单元测试。
 */
object YuvConverter {
    /**
     * @param y/u/v 三个 YUV 平面（u/v 可以是半平面交错布局：pixelStride=2）
     * @param cropLeft/cropTop/cropWidth/cropHeight 源图像有效区域（原分辨率像素）
     * @param rotation 顺时针旋转角度（0/90/180/270），用于显示方向
     * @param dstW/dstH 输出尺寸
     * @param out 输出 IntArray，长度至少 dstW*dstH，写入 0xFFRRGGBB
     */
    fun convert(
        y: YuvPlane,
        u: YuvPlane,
        v: YuvPlane,
        cropLeft: Int,
        cropTop: Int,
        cropWidth: Int,
        cropHeight: Int,
        rotation: Int,
        dstW: Int,
        dstH: Int,
        out: IntArray,
    ) {
        val total = dstW * dstH
        if (out.size < total) throw IllegalArgumentException("out 数组过小")
        val rot = ((rotation % 360) + 360) % 360
        val swap = rot == 90 || rot == 270
        val dispW = if (swap) cropHeight else cropWidth
        val dispH = if (swap) cropWidth else cropHeight
        if (cropWidth <= 0 || cropHeight <= 0 || dstW <= 0 || dstH <= 0) {
            Arrays.fill(out, 0xFF000000.toInt())
            return
        }
        var o = 0
        for (dy in 0 until dstH) {
            val py = (((dy.toLong() * 2 + 1) * dispH) / (2L * dstH)).toInt().coerceIn(0, dispH - 1)
            for (dx in 0 until dstW) {
                val px = (((dx.toLong() * 2 + 1) * dispW) / (2L * dstW)).toInt().coerceIn(0, dispW - 1)
                val sx: Int
                val sy: Int
                when (rot) {
                    90 -> {
                        sx = py
                        sy = cropHeight - 1 - px
                    }
                    180 -> {
                        sx = cropWidth - 1 - px
                        sy = cropHeight - 1 - py
                    }
                    270 -> {
                        sx = cropWidth - 1 - py
                        sy = px
                    }
                    else -> {
                        sx = px
                        sy = py
                    }
                }
                val ax = cropLeft + sx
                val ay = cropTop + sy
                val yy = y.sample(ay, ax)
                val ux = ax / 2
                val uy = ay / 2
                val uu = u.sample(uy, ux) - 128
                val vv = v.sample(uy, ux) - 128
                val c = yy - 16
                val yc = if (c < 0) 0 else c * 298
                val r = (yc + 409 * vv + 128) shr 8
                val g = (yc - 100 * uu - 208 * vv + 128) shr 8
                val b = (yc + 516 * uu + 128) shr 8
                out[o++] = (0xFF shl 24) or (clamp(r) shl 16) or (clamp(g) shl 8) or clamp(b)
            }
        }
    }

    private fun clamp(v: Int): Int = if (v < 0) 0 else if (v > 255) 255 else v
}
