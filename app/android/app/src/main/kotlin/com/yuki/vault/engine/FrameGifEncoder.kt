package com.yuki.vault.engine

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.Build
import java.io.File
import java.io.FileOutputStream
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 把源视频解码成帧并编码为 GIF。
 *
 * 解码策略：
 * 1. 首选系统 [MediaMetadataRetriever]（快路径，可按时间取帧和缩放）；
 * 2. 若它读不到时长、取不到画面或中途失败，自动回退到 [CodecFrameDecoder]
 *    （MediaExtractor + MediaCodec + [YuvConverter]），不依赖 MediaMetadataRetriever。
 *
 * 每档都从源视频重新解码，避免对已压缩 GIF 二次压缩。
 */
class FrameGifEncoder {
    data class Result(
        val file: File,
        val width: Int,
        val height: Int,
        val frames: Int,
        val durationMs: Long,
        val elapsedMs: Long,
    )

    fun encode(sourcePath: String, tier: GifTier, outFile: File): Result {
        val t0 = System.nanoTime()
        outFile.parentFile?.mkdirs()
        val sourceFile = File(sourcePath)
        val container = Mp4Probe.inspect(sourceFile)
        EngineTrace.line(
            "GIF 容器",
            "档位 ${tier.label}（长边 ${tier.longEdge}，${tier.fps}fps，${tier.maxColors} 色），源 ${sourceFile.length()} 字节，${container.summary()}",
        )
        if (!container.isMp4) {
            throw EngineException(
                "源文件不是有效的 MP4（${sourceFile.length()} 字节，头部「${container.headerHex}」）。" +
                    "可能是网络代理/拦截页替换了视频内容，请检查网络后重新解析下载。",
            )
        }
        if (!container.isCompleteMp4) {
            throw EngineException(
                "源文件不完整：实际 ${sourceFile.length()} 字节，MP4 结构至少需要 ${container.expectedBytes} 字节" +
                    "（${container.summary()}）。下载可能被网络中断或被代理截断，请重新解析下载。",
            )
        }
        val failures = StringBuilder()
        val temps = ArrayList<File>()
        try {
            try {
                EngineTrace.line("GIF 解码", "尝试通路 1：系统 MediaMetadataRetriever")
                val r = encodeWithRetriever(sourcePath, tier, outFile, container, t0)
                EngineTrace.line("GIF 完成", "通路 1 成功：${r.width}×${r.height}，${r.frames} 帧，${r.elapsedMs} ms")
                return r
            } catch (e: EngineException) {
                failures.append("系统取帧：${e.message ?: "未知原因"}")
                EngineTrace.fail("GIF 解码", e)
                outFile.delete()
            }

            // 重封装：系统解析器对源文件 tracks=0，但我们的解复用能完整读出样本表，
            // 于是把样本原样重写成结构标准的 MP4，再交给系统解析器。
            val remuxed: File? = try {
                EngineTrace.line("GIF 解码", "尝试通路 2：重封装为标准 MP4 后系统取帧")
                val f = File(outFile.parentFile, outFile.nameWithoutExtension + "_remux.mp4")
                Mp4Remuxer(sourceFile).remux(f)
                temps.add(f)
                f
            } catch (e: Exception) {
                failures.append("；重封装：${e.message ?: e.javaClass.simpleName}")
                EngineTrace.fail("GIF 解码", e)
                null
            }
            if (remuxed != null) {
                try {
                    val r = encodeWithRetriever(remuxed.absolutePath, tier, outFile, container, t0)
                    EngineTrace.line("GIF 完成", "通路 2 成功：${r.width}×${r.height}，${r.frames} 帧，${r.elapsedMs} ms")
                    return r
                } catch (e: EngineException) {
                    failures.append("；重封装后系统取帧：${e.message ?: "未知原因"}")
                    EngineTrace.fail("GIF 解码", e)
                    outFile.delete()
                }
            }

            // 回退 1（首选）：自带 MP4 解复用 + MediaCodec，不依赖系统解析器识别 ftyp 品牌
            try {
                EngineTrace.line("GIF 解码", "尝试通路 3：自带 MP4 解复用 + MediaCodec")
                val r = encodeWithOwnDemux(sourcePath, tier, outFile, container, t0)
                EngineTrace.line("GIF 完成", "通路 3 成功：${r.width}×${r.height}，${r.frames} 帧，${r.elapsedMs} ms")
                return r
            } catch (e: Exception) {
                failures.append("；自带解复用解码：${e.message ?: e.javaClass.simpleName}")
                EngineTrace.fail("GIF 解码", e)
                outFile.delete()
            }

            // 回退 2：重封装后的标准 MP4 走系统 MediaExtractor + MediaCodec
            if (remuxed != null) {
                try {
                    EngineTrace.line("GIF 解码", "尝试通路 4：重封装后 MediaExtractor + MediaCodec")
                    val r = encodeWithCodec(remuxed.absolutePath, tier, outFile, container, t0)
                    EngineTrace.line("GIF 完成", "通路 4 成功：${r.width}×${r.height}，${r.frames} 帧，${r.elapsedMs} ms")
                    return r
                } catch (e: Exception) {
                    failures.append("；重封装后系统解码：${e.message ?: e.javaClass.simpleName}")
                    EngineTrace.fail("GIF 解码", e)
                    outFile.delete()
                }
            }

            // 回退 3：系统 MediaExtractor + MediaCodec（源文件）
            try {
                EngineTrace.line("GIF 解码", "尝试通路 5：系统 MediaExtractor + MediaCodec")
                val r = encodeWithCodec(sourcePath, tier, outFile, container, t0)
                EngineTrace.line("GIF 完成", "通路 5 成功：${r.width}×${r.height}，${r.frames} 帧，${r.elapsedMs} ms")
                return r
            } catch (e: Exception) {
                EngineTrace.fail("GIF 解码", e)
                throw EngineException(
                    "${e.message ?: e.javaClass.simpleName}（$failures；文件 ${sourceFile.length()} 字节，${container.summary()}）",
                )
            }
        } finally {
            for (f in temps) runCatching { f.delete() }
        }
    }

    // ------------------------------------------------------------ 快路径：MediaMetadataRetriever

    private fun encodeWithRetriever(
        sourcePath: String,
        tier: GifTier,
        outFile: File,
        container: Mp4Probe.Info,
        t0: Long,
    ): Result {
        val retriever = MediaMetadataRetriever()
        var probe: Bitmap? = null
        try {
            try {
                retriever.setDataSource(sourcePath)
            } catch (e: Exception) {
                throw EngineException("系统解码器无法打开该 MP4：${e.message ?: e.javaClass.simpleName}")
            }
            val fromRetriever = runCatching {
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            }.getOrDefault(0L)
            // 极短的动图 MP4（例如 0.2 秒）在部分机型上系统解码器不返回时长，回退到直接解析容器 moov/mvhd
            val durationMs = fromRetriever.takeIf { it > 0L }
                ?: container.durationMs?.takeIf { it > 0L }
                ?: throw EngineException("无法读取视频时长（文件 ${File(sourcePath).length()} 字节，容器未提供时长）。")

            probe = retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: throw EngineException("系统解码器无法读取视频画面（编码格式可能不受支持）。")
            val srcW = probe.width
            val srcH = probe.height
            if (srcW <= 0 || srcH <= 0) throw EngineException("视频画面尺寸异常。")
            val (dstW, dstH) = GifPolicy.scaledSize(srcW, srcH, tier.longEdge)

            val wanted = ceil(durationMs / 1000.0 * tier.fps).toInt().coerceAtLeast(1)
            val frames = min(wanted, MAX_FRAMES)

            // 精选少量帧作为全局调色板样本，避免把全部帧留在内存里
            val sampleCount = min(frames, 6)
            val sampleFrames = ArrayList<IntArray>(sampleCount)
            for (s in 0 until sampleCount) {
                val idx = if (sampleCount == 1) 0 else (s.toLong() * (frames - 1) / (sampleCount - 1)).toInt()
                val timeUs = (idx * 1_000_000L / tier.fps).coerceAtMost(durationMs * 1000L - 1)
                val bmp = frameAt(retriever, timeUs, dstW, dstH) ?: continue
                sampleFrames.add(pixelsOf(bmp, dstW, dstH))
                bmp.recycle()
            }
            if (sampleFrames.isEmpty()) throw EngineException("系统解码器没有返回任何可用的视频帧。")

            val loop0 = GifEncoder(dstW, dstH, tier.maxColors, defaultDelayCs = max(2, (100.0 / tier.fps).roundToInt()), loop = 0)
            FileOutputStream(outFile).use { fos ->
                loop0.writeHeader(fos, GifEncoder.sampleFromFrames(sampleFrames))
                for (i in 0 until frames) {
                    val timeUs = (i * 1_000_000L / tier.fps).coerceAtMost(durationMs * 1000L - 1)
                    val bmp = frameAt(retriever, timeUs, dstW, dstH)
                    if (bmp == null) {
                        // 单帧取不到时跳过错帧比整段失败更可恢复；至少保证总帧数 > 0
                        continue
                    }
                    val pixels = pixelsOf(bmp, dstW, dstH)
                    bmp.recycle()
                    // 按累计时间取整分配帧间隔，使总时长贴近源视频（如 15fps：7,6,7,7,6…）
                    val endCs = ((i + 1) * 100.0 / tier.fps).roundToInt()
                    val startCs = (i * 100.0 / tier.fps).roundToInt()
                    val delay = max(2, endCs - startCs)
                    loop0.writeFrame(pixels, delay)
                }
                loop0.finish()
            }
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
            if (!outFile.exists() || outFile.length() == 0L) throw EngineException("GIF 编码没有产出文件。")
            return Result(outFile, dstW, dstH, frames, durationMs, elapsedMs)
        } catch (e: EngineException) {
            throw e
        } catch (e: Exception) {
            throw EngineException("GIF 编码失败：${e.message ?: e.javaClass.simpleName}")
        } finally {
            probe?.let { if (!it.isRecycled) it.recycle() }
            runCatching { retriever.release() }
        }
    }

    private fun frameAt(retriever: MediaMetadataRetriever, timeUs: Long, dstW: Int, dstH: Int): Bitmap? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            val scaled = runCatching {
                retriever.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST, dstW, dstH)
            }.getOrNull()
            if (scaled != null) {
                if (scaled.width == dstW && scaled.height == dstH) return scaled
                val fixed = Bitmap.createScaledBitmap(scaled, dstW, dstH, true)
                if (fixed !== scaled) scaled.recycle()
                return fixed
            }
        }
        val raw = runCatching { retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST) }.getOrNull() ?: return null
        val scaled = Bitmap.createScaledBitmap(raw, dstW, dstH, true)
        if (scaled !== raw) raw.recycle()
        return scaled
    }

    private fun pixelsOf(bmp: Bitmap, dstW: Int, dstH: Int): IntArray {
        val pixels = IntArray(dstW * dstH)
        bmp.getPixels(pixels, 0, dstW, 0, 0, dstW, dstH)
        for (i in pixels.indices) pixels[i] = pixels[i] or (0xFF shl 24)
        return pixels
    }

    // ------------------------------------------------------------ 回退 1：自带解复用 + MediaCodec

    private fun encodeWithOwnDemux(
        sourcePath: String,
        tier: GifTier,
        outFile: File,
        container: Mp4Probe.Info,
        t0: Long,
    ): Result {
        val track = try {
            Mp4Demuxer(File(sourcePath)).parse()
        } catch (e: Exception) {
            throw EngineException("自带 MP4 解析失败：${e.message ?: e.javaClass.simpleName}")
        }
        EngineTrace.line(
            "自带解复用",
            "视频轨 ${track.mime} ${track.width}×${track.height}，样本 ${track.samples.size}，时长 ${track.durationMs} ms，" +
                "旋转 ${track.rotation}，csd ${track.csd?.size ?: 0} 字节",
        )
        val durationMs = track.durationMs.takeIf { it > 0L }
            ?: container.durationMs?.takeIf { it > 0L }
            ?: throw EngineException("无法读取视频时长。")
        val (dstW, dstH) = GifPolicy.scaledSize(track.width, track.height, tier.longEdge)
        return encodeViaDecoder(
            tier = tier,
            outFile = outFile,
            durationMs = durationMs,
            dstW = dstW,
            dstH = dstH,
            decode = { w, h, cb -> Mp4DemuxDecoder(sourcePath).decode(w, h, cb) },
            t0 = t0,
        )
    }

    // ------------------------------------------------------------ 回退 2：系统 MediaExtractor + MediaCodec

    private fun encodeWithCodec(
        sourcePath: String,
        tier: GifTier,
        outFile: File,
        container: Mp4Probe.Info,
        t0: Long,
    ): Result {
        val probe = CodecFrameDecoder.probeWithDetail(sourcePath)
        EngineTrace.line("系统解复用", "MediaExtractor 探测：${probe.detail}")
        val meta = probe.meta
            ?: throw EngineException("无法读取视频轨信息（${probe.detail}）。")
        val durationMs = meta.durationMs.takeIf { it > 0L }
            ?: container.durationMs?.takeIf { it > 0L }
            ?: throw EngineException("无法读取视频时长。")
        val (dstW, dstH) = GifPolicy.scaledSize(meta.displayWidth, meta.displayHeight, tier.longEdge)
        return encodeViaDecoder(
            tier = tier,
            outFile = outFile,
            durationMs = durationMs,
            dstW = dstW,
            dstH = dstH,
            decode = { w, h, cb -> CodecFrameDecoder(sourcePath).decode(w, h, cb) },
            t0 = t0,
        )
    }

    /**
     * 两遍顺序解码写出 GIF：
     * 第一遍按 6 个时间点取帧建全局调色板；第二遍按 tier.fps 目标时间轴逐帧写入。
     */
    private fun encodeViaDecoder(
        tier: GifTier,
        outFile: File,
        durationMs: Long,
        dstW: Int,
        dstH: Int,
        decode: (Int, Int, (ptsUs: Long, pixels: IntArray) -> Boolean) -> Unit,
        t0: Long,
    ): Result {
        val wanted = ceil(durationMs / 1000.0 * tier.fps).toInt().coerceAtLeast(1)
        val frames = min(wanted, MAX_FRAMES)
        val durationUs = durationMs * 1000L

        // 第一遍：在时间轴上取少量帧作为全局调色板样本
        val sampleCount = min(frames, 6)
        val sampleTargets = LongArray(sampleCount) { s ->
            val idx = if (sampleCount == 1) 0 else (s.toLong() * (frames - 1) / (sampleCount - 1)).toInt()
            (idx * 1_000_000L / tier.fps).coerceAtMost(durationUs - 1)
        }
        val sampleFrames = ArrayList<IntArray>(sampleCount)
        val sampler = NearestFramePicker(sampleTargets) { _, pixels -> sampleFrames.add(pixels) }
        decode(dstW, dstH) { ptsUs, pixels -> sampler.offer(ptsUs, pixels) }
        sampler.finish()
        EngineTrace.line("调色板", "第一遍取样：目标 ${sampleCount} 帧，实得 ${sampleFrames.size} 帧（目标尺寸 ${dstW}×${dstH}）")
        if (sampleFrames.isEmpty()) throw EngineException("解码器没有返回任何可用的视频帧。")

        // 第二遍：按目标时间轴逐帧写入 GIF
        val targets = LongArray(frames) { i -> (i * 1_000_000L / tier.fps).coerceAtMost(durationUs - 1) }
        val loop0 = GifEncoder(dstW, dstH, tier.maxColors, defaultDelayCs = max(2, (100.0 / tier.fps).roundToInt()), loop = 0)
        var written = 0
        FileOutputStream(outFile).use { fos ->
            loop0.writeHeader(fos, GifEncoder.sampleFromFrames(sampleFrames))
            val picker = NearestFramePicker(targets) { idx, pixels ->
                val endCs = ((idx + 1) * 100.0 / tier.fps).roundToInt()
                val startCs = (idx * 100.0 / tier.fps).roundToInt()
                val delay = max(2, endCs - startCs)
                loop0.writeFrame(pixels, delay)
                written++
            }
            decode(dstW, dstH) { ptsUs, pixels -> picker.offer(ptsUs, pixels) }
            picker.finish()
            loop0.finish()
        }
        if (written <= 0) throw EngineException("GIF 编码没有写入任何帧。")
        if (!outFile.exists() || outFile.length() == 0L) throw EngineException("GIF 编码没有产出文件。")
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
        EngineTrace.line("GIF 写出", "目标 ${frames} 帧，实写 $written 帧，文件 ${outFile.length()} 字节，耗时 ${elapsedMs} ms")
        return Result(outFile, dstW, dstH, written, durationMs, elapsedMs)
    }

    companion object {
        private const val MAX_FRAMES = 600
    }
}
