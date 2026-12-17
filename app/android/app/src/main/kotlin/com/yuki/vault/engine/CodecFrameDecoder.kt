package com.yuki.vault.engine

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.nio.ByteBuffer

/**
 * 不依赖 MediaMetadataRetriever 的解码通路：MediaExtractor 读轨 + MediaCodec 逐帧解码为 YUV，
 * 再由 [YuvConverter] 缩放/旋转转换成 ARGB。用于系统取帧接口在部分机型上拿不到画面时的回退。
 *
 * 仅支持标准视频轨（X 的直连 MP4 为 H.264/AVC，也兼容系统解码器支持的 HEVC 等）。
 */
class CodecFrameDecoder(private val sourcePath: String) {
    data class Meta(
        val displayWidth: Int,
        val displayHeight: Int,
        val durationMs: Long,
        val rotation: Int,
    )

    /**
     * 顺序解码整条视频，对每个输出帧回调 [onFrame]（返回 false 可提前结束）。
     * 每帧像素为显示方向、已缩放到 dstW×dstH 的 0xFFRRGGBB。
     */
    fun decode(dstW: Int, dstH: Int, onFrame: (ptsUs: Long, pixels: IntArray) -> Boolean) {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(sourcePath)
            val track = findVideoTrack(extractor) ?: throw EngineException("MP4 中没有视频轨。")
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: throw EngineException("无法识别视频编码格式。")
            val rotation = if (format.containsKey(MediaFormat.KEY_ROTATION)) format.getInteger(MediaFormat.KEY_ROTATION) else 0
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()

            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var outFormat: MediaFormat = format
            var decoded = 0
            var idlePolls = 0
            var guard = 0

            while (!outputDone) {
                if (++guard > 2_000_000) throw EngineException("视频解码循环异常，已中止。")
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val buf = codec.getInputBuffer(inIdx) ?: throw EngineException("解码器输入缓冲不可用。")
                        val size = extractor.readSampleData(buf, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                        idlePolls = 0
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        outFormat = codec.outputFormat
                        idlePolls = 0
                    }
                    outIdx >= 0 -> {
                        idlePolls = 0
                        val pixels = IntArray(dstW * dstH)
                        val result = CodecFrameReader.convertOutput(
                            codec, outIdx, info, outFormat, rotation, dstW, dstH, pixels,
                        )
                        val eos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        codec.releaseOutputBuffer(outIdx, false)
                        if (eos) outputDone = true
                        if (result.converted) {
                            decoded++
                            if (!onFrame(info.presentationTimeUs, pixels)) return
                        }
                    }
                    else -> {
                        idlePolls++
                        if (idlePolls > 1500) throw EngineException("系统视频解码超时（没有输出画面）。")
                    }
                }
            }
            if (decoded == 0) throw EngineException("系统解码器没有输出任何视频帧。")
        } catch (e: EngineException) {
            throw e
        } catch (e: Exception) {
            throw EngineException("系统解码失败：${e.message ?: e.javaClass.simpleName}")
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    companion object {
        data class ProbeOutcome(val meta: Meta?, val detail: String)

        fun probe(sourcePath: String): Meta? = probeWithDetail(sourcePath).meta

        /** 读取显示尺寸（已考虑旋转）与时长；无论成功失败都给出简短诊断说明，便于远程定位。 */
        fun probeWithDetail(sourcePath: String): ProbeOutcome {
            val extractor = MediaExtractor()
            return try {
                extractor.setDataSource(sourcePath)
                val count = extractor.trackCount
                val track = findVideoTrack(extractor)
                if (track == null) {
                    return ProbeOutcome(null, "系统解析器未找到视频轨（tracks=$count）")
                }
                val f = extractor.getTrackFormat(track)
                val w = f.getInteger(MediaFormat.KEY_WIDTH)
                val h = f.getInteger(MediaFormat.KEY_HEIGHT)
                val rot = if (f.containsKey(MediaFormat.KEY_ROTATION)) f.getInteger(MediaFormat.KEY_ROTATION) else 0
                val durUs = if (f.containsKey(MediaFormat.KEY_DURATION)) f.getLong(MediaFormat.KEY_DURATION) else 0L
                val swap = rot == 90 || rot == 270
                val mime = if (f.containsKey(MediaFormat.KEY_MIME)) f.getString(MediaFormat.KEY_MIME) else "?"
                val meta = Meta(
                    displayWidth = if (swap) h else w,
                    displayHeight = if (swap) w else h,
                    durationMs = durUs / 1000L,
                    rotation = rot,
                )
                ProbeOutcome(
                    meta,
                    "系统解析器正常（tracks=$count，${mime}，${w}x${h}，时长 ${durUs / 1000L}ms）",
                )
            } catch (e: Throwable) {
                ProbeOutcome(
                    null,
                    "系统解析器异常：${e.javaClass.simpleName}${e.message?.let { "(" + it.take(80) + ")" } ?: ""}",
                )
            } finally {
                runCatching { extractor.release() }
            }
        }

        private fun findVideoTrack(extractor: MediaExtractor): Int? {
            for (i in 0 until extractor.trackCount) {
                val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/")) return i
            }
            return null
        }
    }
}
