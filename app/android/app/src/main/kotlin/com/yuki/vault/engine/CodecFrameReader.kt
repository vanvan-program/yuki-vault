package com.yuki.vault.engine

import android.media.MediaCodec
import android.media.MediaFormat
import java.nio.ByteBuffer

/**
 * 把 MediaCodec 的一帧输出转换为显示方向的 ARGB 像素（已缩放到 dstW×dstH）。
 * 优先走 getOutputImage() 的 YUV_420_888 平面；个别机型不支持时按 NV12/I420
 * 原始 ByteBuffer 读取。供多条解码通路共用。
 */
object CodecFrameReader {
    /** 转换结果：是否成功、是否拿到 getOutputImage、平面数量（诊断用）。 */
    data class ConvertResult(
        val converted: Boolean,
        val imageAvailable: Boolean,
        val planes: Int,
    )

    fun convertOutput(
        codec: MediaCodec,
        outIdx: Int,
        info: MediaCodec.BufferInfo,
        outFormat: MediaFormat,
        rotation: Int,
        dstW: Int,
        dstH: Int,
        out: IntArray,
    ): ConvertResult {
        val image = runCatching { codec.getOutputImage(outIdx) }.getOrNull()
        var planeCount = 0
        if (image != null) {
            try {
                val planes = image.planes
                planeCount = planes.size
                if (planes.size >= 3) {
                    val yP = planes[0]
                    val uP = planes[1]
                    val vP = planes[2]
                    val rect = image.cropRect
                    val hasCrop = rect != null && rect.width() > 0 && rect.height() > 0 &&
                        rect.width() <= image.width && rect.height() <= image.height
                    val cl = if (hasCrop) rect.left else 0
                    val ct = if (hasCrop) rect.top else 0
                    val cw = if (hasCrop) rect.width() else image.width
                    val ch = if (hasCrop) rect.height() else image.height
                    YuvConverter.convert(
                        YuvPlane(yP.buffer, yP.rowStride, yP.pixelStride),
                        YuvPlane(uP.buffer, uP.rowStride, uP.pixelStride),
                        YuvPlane(vP.buffer, vP.rowStride, vP.pixelStride),
                        cl, ct, cw, ch, rotation, dstW, dstH, out,
                    )
                    return ConvertResult(true, true, planeCount)
                }
            } finally {
                runCatching { image.close() }
            }
        }
        if (info.size > 0) {
            val ok = convertRawBuffer(codec, outIdx, info, outFormat, rotation, dstW, dstH, out)
            return ConvertResult(ok, image != null, planeCount)
        }
        return ConvertResult(false, image != null, planeCount)
    }

    /** 当 getOutputImage 不可用（非 flexible 输出）时，按常见 NV12/I420 布局直接读 ByteBuffer。 */
    private fun convertRawBuffer(
        codec: MediaCodec,
        outIdx: Int,
        info: MediaCodec.BufferInfo,
        outFormat: MediaFormat,
        rotation: Int,
        dstW: Int,
        dstH: Int,
        out: IntArray,
    ): Boolean {
        val buf: ByteBuffer = runCatching { codec.getOutputBuffer(outIdx) }.getOrNull() ?: return false
        val width = if (outFormat.containsKey(MediaFormat.KEY_WIDTH)) outFormat.getInteger(MediaFormat.KEY_WIDTH) else return false
        val height = if (outFormat.containsKey(MediaFormat.KEY_HEIGHT)) outFormat.getInteger(MediaFormat.KEY_HEIGHT) else return false
        val colorFormat = if (outFormat.containsKey(MediaFormat.KEY_COLOR_FORMAT)) outFormat.getInteger(MediaFormat.KEY_COLOR_FORMAT) else -1
        val rawStride = if (outFormat.containsKey("stride")) outFormat.getInteger("stride") else width
        val rawSlice = if (outFormat.containsKey("slice-height")) outFormat.getInteger("slice-height") else height
        val stride = if (rawStride > 0) rawStride else width
        val sliceHeight = if (rawSlice > 0) rawSlice else height
        if (width <= 0 || height <= 0) return false
        val base = info.offset.coerceAtLeast(0)
        val ySize = stride * sliceHeight
        when (colorFormat) {
            // COLOR_FormatYUV420Planar (I420)
            19 -> {
                if (base + ySize + ySize / 2 > buf.capacity()) return false
                val y = YuvPlane(buf, stride, 1, base)
                val u = YuvPlane(buf, stride / 2, 1, base + ySize)
                val v = YuvPlane(buf, stride / 2, 1, base + ySize + (stride / 2) * (sliceHeight / 2))
                YuvConverter.convert(y, u, v, 0, 0, width, height, rotation, dstW, dstH, out)
                return true
            }
            // COLOR_FormatYUV420SemiPlanar (NV12)；部分厂商码为 Qualcomm NV12 (0x7FA30C00)
            21, 0x7FA30C00 -> {
                if (base + ySize + ySize / 2 > buf.capacity()) return false
                val y = YuvPlane(buf, stride, 1, base)
                val u = YuvPlane(buf, stride, 2, base + ySize)
                val v = YuvPlane(buf, stride, 2, base + ySize + 1)
                YuvConverter.convert(y, u, v, 0, 0, width, height, rotation, dstW, dstH, out)
                return true
            }
            else -> return false
        }
    }
}
