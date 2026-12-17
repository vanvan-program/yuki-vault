package com.yuki.vault.engine

import android.graphics.ImageFormat
import android.media.Image
import android.media.ImageReader
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Handler
import android.os.HandlerThread
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * 自带 MP4 解复用（[Mp4Demuxer]）+ MediaCodec 解码，完全不经过系统 MediaExtractor /
 * MediaMetadataRetriever。部分机型（或系统版本）的系统解析器无法识别 X 的
 * `ftyp iso5` tweet_video MP4（表现为 tracks=0、取不到帧），此通路可绕开该限制。
 *
 * ## 2026-12-16 真机日志后的修正
 * vivo V2571A（Android 17）第一份日志：样本全部喂入、三个解码器（含两个软件解码器）都只吐出
 * 一个带结束标志的空缓冲——**解码器吃完了输入却一帧没解出来**。这排除了硬件不支持，
 * 把嫌疑指向「喂进去的字节」与「参数集喂法」。因此本版做了三件事：
 *
 * 1. **码流自检**：解码前用 [NalInspector] 遍历首样本的 NAL，写进诊断日志。
 *    遍历精确铺满且含 IDR → 字节没问题；越界或无 IDR → 样本表/布局有问题。
 * 2. **输入格式轴**：同一份样本分别以「长度前缀」和「Annex-B 起始码」喂入
 *    （参数集也相应换成对应格式），覆盖只认其中一种布局的解码器。
 * 3. **修正 KEY_PROFILE**：avcC 的 profile_idc（如 100）是原始字节，而 MediaFormat 要的是
 *    `CodecProfileLevel` 常量（High=8）。此前传错值，可能让解码器直接拒绝码流。
 *
 * ## 尝试矩阵
 * 输入格式（长度前缀 / 起始码）× 解码器候选（系统默认 → 软件解码器 → 其余）
 * × 输出模式（画面 Surface / 缓冲·灵活色彩 / 缓冲·默认色彩），
 * 第一个产出可用帧的组合即返回；任何一次尝试只要已经交付过帧就不再重试。
 */
class Mp4DemuxDecoder(private val sourcePath: String) {

    private enum class Mode(val label: String) {
        SURFACE("画面模式"),
        BUFFER_FLEX("缓冲模式·灵活色彩"),
        BUFFER_PLAIN("缓冲模式·默认色彩"),
    }

    private enum class InputFormat(val label: String) {
        LENGTH_PREFIX("长度前缀"),
        ANNEX_B("起始码"),
    }

    fun decode(dstW: Int, dstH: Int, onFrame: (ptsUs: Long, pixels: IntArray) -> Boolean) {
        val demuxer = Mp4Demuxer(File(sourcePath))
        val track = try {
            demuxer.parse()
        } catch (e: Exception) {
            throw EngineException("自带 MP4 解析失败：${e.message ?: e.javaClass.simpleName}")
        }
        if (track.samples.isEmpty()) throw EngineException("MP4 中没有可解码的视频样本。")

        val csd = track.csd
        val nalLenSize = CsdParameterSets.nalLengthSize(csd, track.mime)
        val lenPrefix = csd?.let { CsdParameterSets.inBandPrefix(it, track.mime) } ?: ByteArray(0)
        val annexPrefix = csd?.let { CsdParameterSets.annexBPrefix(it, track.mime) } ?: ByteArray(0)
        val first = track.samples.first()

        // ---- 码流自检：下次真机日志里直接能看出字节对不对
        val firstBytes = runCatching { demuxer.readSample(first) }.getOrNull()
        if (firstBytes != null) {
            val walk = NalInspector.walkLengthPrefixed(firstBytes, nalLenSize, track.mime)
            EngineTrace.line(
                "码流自检",
                "首样本 ${firstBytes.size} 字节，布局=${NalInspector.detectLayout(firstBytes, nalLenSize, track.mime)}；" +
                    "${walk.describe(track.mime)}；前 16 字节 ${NalInspector.hex(firstBytes)}",
            )
        } else {
            EngineTrace.line("码流自检", "首样本读取失败（offset=${first.offset}，size=${first.size}）")
        }
        EngineTrace.line(
            "解码准备",
            "${track.mime} ${track.width}×${track.height}，样本 ${track.samples.size}，时长 ${track.durationMs} ms，" +
                "旋转 ${track.rotation}，csd ${csd?.size ?: 0} 字节，NAL 长度前缀 $nalLenSize 字节，" +
                "in-band 参数集 ${lenPrefix.size} 字节，首样本 ${first.size} 字节（同步帧=${first.sync}），" +
                "前三个样本偏移 ${track.samples.take(3).joinToString(",") { "${it.offset}+${it.size}" }}",
        )

        val candidates = decoderCandidates(track.mime)
        EngineTrace.line("解码器候选", candidates.joinToString("、") { it ?: "系统默认" })

        val attempts = ArrayList<String>()
        var attemptCount = 0
        val startedAt = System.currentTimeMillis()
        search@ for (input in InputFormat.values()) {
            for (name in candidates) {
                for (mode in Mode.values()) {
                    if (mode == Mode.SURFACE && track.rotation != 0) continue
                    if (++attemptCount > MAX_ATTEMPTS) break@search
                    if (System.currentTimeMillis() - startedAt > TOTAL_BUDGET_MS) {
                        attempts.add("超出总时间预算（${TOTAL_BUDGET_MS / 1000} 秒），已停止继续尝试")
                        break@search
                    }
                    var delivered = 0
                    val tag = "${input.label}/${name ?: "系统默认"}/${mode.label}"
                    try {
                        EngineTrace.line("解码尝试", tag)
                        decodeOnce(demuxer, track, name, mode, input, lenPrefix, annexPrefix, nalLenSize, dstW, dstH) { ptsUs, pixels ->
                            delivered++
                            onFrame(ptsUs, pixels)
                        }
                        if (delivered > 0) {
                            EngineTrace.line("解码成功", "$tag 交付 $delivered 帧")
                            return
                        }
                        attempts.add("$tag：没有产出可用帧")
                    } catch (e: Exception) {
                        attempts.add("$tag：${e.message ?: e.javaClass.simpleName}")
                        EngineTrace.fail("解码尝试", e)
                        if (delivered > 0) throw EngineException(attempts.joinToString("；"))
                    }
                }
            }
        }
        throw EngineException(attempts.joinToString("；"))
    }

    // ------------------------------------------------------------ 候选解码器

    /** 系统默认解码器优先，其次软件解码器（对非标准封装更宽容），最后其余候选。 */
    private fun decoderCandidates(mime: String): List<String?> {
        val names = runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                .filter { !it.isEncoder && it.supportedTypes.any { t -> t.equals(mime, ignoreCase = true) } }
                .map { it.name }
        }.getOrDefault(emptyList())
        val software = names.filter {
            it.startsWith("c2.android", ignoreCase = true) ||
                it.startsWith("OMX.google", ignoreCase = true) ||
                it.startsWith("c2.sw", ignoreCase = true)
        }
        val others = names.filterNot { software.contains(it) }
        val ordered = (listOf<String?>(null) + software + others).distinct()
        return ordered.take(MAX_CANDIDATES)
    }

    private fun createCodec(name: String?, mime: String): MediaCodec = try {
        if (name == null) MediaCodec.createDecoderByType(mime) else MediaCodec.createByCodecName(name)
    } catch (e: Exception) {
        throw EngineException("无法创建解码器 ${name ?: "系统默认"}：${e.message ?: e.javaClass.simpleName}")
    }

    private fun buildFormat(track: Mp4Demuxer.Track, mode: Mode, input: InputFormat, annexPrefix: ByteArray): MediaFormat {
        val format = MediaFormat.createVideoFormat(track.mime, track.width, track.height)
        // csd-0 必须与输入码流的布局一致：长度前缀喂 avcC，起始码喂 00 00 00 01 + SPS/PPS
        val csdBytes = when {
            input == InputFormat.ANNEX_B && annexPrefix.isNotEmpty() -> annexPrefix
            track.csd?.isNotEmpty() == true -> track.csd
            else -> null
        }
        csdBytes?.let { format.setByteBuffer("csd-0", ByteBuffer.wrap(it)) }
        val maxSample = track.samples.maxOf { it.size }
        runCatching { format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, maxSample + 8192) }
        avcProfile(track.csd, track.mime)?.let { profile ->
            runCatching { format.setInteger(MediaFormat.KEY_PROFILE, profile) }
        }
        val level = CsdParameterSets.profileLevel(track.csd, track.mime)?.second
        if (level != null && level in 1..62) {
            runCatching { format.setInteger(MediaFormat.KEY_LEVEL, level) }
        }
        val fps = estimateFps(track)
        if (fps > 0) runCatching { format.setInteger(MediaFormat.KEY_FRAME_RATE, fps) }
        if (mode == Mode.BUFFER_FLEX) {
            runCatching {
                format.setInteger(
                    MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible,
                )
            }
        }
        return format
    }

    /**
     * avcC 的 profile_idc 是原始字节（Baseline=66、Main=77、High=100…），
     * 而 MediaFormat.KEY_PROFILE 要的是 [MediaCodecInfo.CodecProfileLevel] 常量。
     * 传错会让部分解码器直接拒绝整条码流。
     */
    private fun avcProfile(csd: ByteArray?, mime: String): Int? {
        if (csd == null || !mime.equals("video/avc", ignoreCase = true)) return null
        val idc = CsdParameterSets.profileLevel(csd, mime)?.first ?: return null
        return when (idc) {
            66 -> MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline
            77 -> MediaCodecInfo.CodecProfileLevel.AVCProfileMain
            88 -> MediaCodecInfo.CodecProfileLevel.AVCProfileExtended
            100 -> MediaCodecInfo.CodecProfileLevel.AVCProfileHigh
            110 -> MediaCodecInfo.CodecProfileLevel.AVCProfileHigh10
            122 -> MediaCodecInfo.CodecProfileLevel.AVCProfileHigh422
            244 -> MediaCodecInfo.CodecProfileLevel.AVCProfileHigh444
            else -> null
        }
    }

    private fun estimateFps(track: Mp4Demuxer.Track): Int {
        if (track.durationMs <= 0L || track.samples.isEmpty()) return 0
        val fps = (track.samples.size * 1000.0 / track.durationMs).roundToInt()
        return fps.coerceIn(1, 120)
    }

    private fun decodeOnce(
        demuxer: Mp4Demuxer,
        track: Mp4Demuxer.Track,
        codecName: String?,
        mode: Mode,
        input: InputFormat,
        lenPrefix: ByteArray,
        annexPrefix: ByteArray,
        nalLenSize: Int,
        dstW: Int,
        dstH: Int,
        onFrame: (ptsUs: Long, pixels: IntArray) -> Boolean,
    ) {
        val codec = createCodec(codecName, track.mime)
        val format = buildFormat(track, mode, input, annexPrefix)
        if (mode == Mode.SURFACE) {
            decodeViaSurface(codec, format, demuxer, track, input, lenPrefix, annexPrefix, nalLenSize, dstW, dstH, onFrame)
        } else {
            decodeViaBuffer(codec, format, mode, demuxer, track, input, lenPrefix, annexPrefix, nalLenSize, dstW, dstH, onFrame)
        }
    }

    /** 喂一个样本（首样本前置 in-band 参数集）；同步帧带 BUFFER_FLAG_KEY_FRAME。 */
    private fun feedSample(
        codec: MediaCodec,
        inIdx: Int,
        demuxer: Mp4Demuxer,
        sample: Mp4Demuxer.Sample,
        isFirst: Boolean,
        input: InputFormat,
        lenPrefix: ByteArray,
        annexPrefix: ByteArray,
        nalLenSize: Int,
    ): Int {
        val raw = demuxer.readSample(sample)
        val body = if (input == InputFormat.ANNEX_B) NalInspector.toAnnexB(raw, nalLenSize) else raw
        val prefix = if (!isFirst) {
            ByteArray(0)
        } else if (input == InputFormat.ANNEX_B) {
            annexPrefix
        } else {
            lenPrefix
        }
        val data = if (prefix.isEmpty()) body else prefix + body
        val buf = codec.getInputBuffer(inIdx) ?: throw EngineException("解码器输入缓冲不可用。")
        buf.clear()
        if (data.size > buf.capacity()) {
            throw EngineException("样本过大（${data.size} 字节）超出解码器输入缓冲（${buf.capacity()}）。")
        }
        buf.put(data)
        val flags = if (sample.sync) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
        codec.queueInputBuffer(inIdx, 0, data.size, sample.ptsUs, flags)
        return data.size
    }

    // ------------------------------------------------------------ Surface / ImageReader 输出

    private fun decodeViaSurface(
        codec: MediaCodec,
        format: MediaFormat,
        demuxer: Mp4Demuxer,
        track: Mp4Demuxer.Track,
        input: InputFormat,
        lenPrefix: ByteArray,
        annexPrefix: ByteArray,
        nalLenSize: Int,
        dstW: Int,
        dstH: Int,
        onFrame: (ptsUs: Long, pixels: IntArray) -> Boolean,
    ) {
        val reader = try {
            ImageReader.newInstance(track.width, track.height, ImageFormat.YUV_420_888, 4)
        } catch (e: Exception) {
            runCatching { codec.release() }
            throw EngineException("创建 ImageReader 失败：${e.message ?: e.javaClass.simpleName}")
        }
        val queue = ArrayBlockingQueue<Image>(8)
        val thread = HandlerThread("yuki-vault-decode-surface").apply { start() }
        reader.setOnImageAvailableListener(
            { r ->
                val img = runCatching { r.acquireNextImage() }.getOrNull()
                if (img != null && !queue.offer(img)) runCatching { img.close() }
            },
            Handler(thread.looper),
        )

        var decoded = 0
        var outputsSeen = 0
        var rendered = 0
        var consumed = 0
        var fed = 0
        val sizeLog = StringBuilder()
        try {
            codec.configure(format, reader.surface, null, 0)
            codec.start()
            EngineTrace.line("解码器", "画面模式启动：${codec.name}（${track.width}×${track.height} → ${dstW}×${dstH}，${input.label}）")

            val info = MediaCodec.BufferInfo()
            var nextSample = 0
            var inputDone = false
            var codecEos = false
            var eosAt = 0L
            var lastProgressAt = System.currentTimeMillis()

            while (true) {
                var didWork = false

                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(INPUT_TIMEOUT_MS)
                    if (inIdx >= 0) {
                        if (nextSample >= track.samples.size) {
                            codec.queueInputBuffer(
                                inIdx, 0, 0, track.samples.last().ptsUs,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                            )
                            inputDone = true
                        } else {
                            fed += feedSample(
                                codec, inIdx, demuxer, track.samples[nextSample], nextSample == 0,
                                input, lenPrefix, annexPrefix, nalLenSize,
                            )
                            nextSample++
                        }
                        didWork = true
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(info, OUTPUT_TIMEOUT_MS)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        didWork = true
                        EngineTrace.line("解码器", "输出格式：${codec.outputFormat}")
                    }
                    outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                    outIdx >= 0 -> {
                        didWork = true
                        outputsSeen++
                        val eos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        if (outputsSeen <= 4) sizeLog.append("size=${info.size} flags=${info.flags}；")
                        if (eos) {
                            codec.releaseOutputBuffer(outIdx, false)
                            codecEos = true
                            eosAt = System.currentTimeMillis()
                        } else {
                            // 关键：输出到 Surface 时 size 常为 0，帧已渲染在画面里，必须照常渲染。
                            codec.releaseOutputBuffer(outIdx, true)
                            rendered++
                        }
                    }
                }

                val img = queue.poll(if (didWork) 20L else 10L, TimeUnit.MILLISECONDS)
                if (img != null) {
                    didWork = true
                    consumed++
                    try {
                        val ptsUs = img.timestamp / 1000L
                        val planes = img.planes
                        if (planes.size >= 3) {
                            val pixels = IntArray(dstW * dstH)
                            val rect = img.cropRect
                            val hasCrop = rect != null && rect.width() > 0 && rect.height() > 0
                            val cl = if (hasCrop) rect.left else 0
                            val ct = if (hasCrop) rect.top else 0
                            val cw = if (hasCrop) rect.width() else img.width
                            val ch = if (hasCrop) rect.height() else img.height
                            YuvConverter.convert(
                                YuvPlane(planes[0].buffer, planes[0].rowStride, planes[0].pixelStride),
                                YuvPlane(planes[1].buffer, planes[1].rowStride, planes[1].pixelStride),
                                YuvPlane(planes[2].buffer, planes[2].rowStride, planes[2].pixelStride),
                                cl, ct, cw, ch, 0, dstW, dstH, pixels,
                            )
                            decoded++
                            if (!onFrame(ptsUs, pixels)) return
                        }
                    } finally {
                        runCatching { img.close() }
                    }
                }

                if (codecEos) {
                    val waited = System.currentTimeMillis() - eosAt
                    if (queue.isEmpty() && (consumed >= rendered || waited > EOS_GRACE_MS)) break
                }

                if (didWork) {
                    lastProgressAt = System.currentTimeMillis()
                } else if (System.currentTimeMillis() - lastProgressAt > IDLE_LIMIT_MS) {
                    throw EngineException(
                        "解码超时（已喂 $nextSample/${track.samples.size}，输出缓冲 $outputsSeen，画面 $consumed）",
                    )
                }
            }

            EngineTrace.line(
                "解码结果",
                "画面模式：已喂 $nextSample/${track.samples.size}（$fed 字节），输出缓冲=$outputsSeen，渲染=$rendered，" +
                    "画面=$consumed，可用帧=$decoded；前几个输出缓冲 ${sizeLog.ifEmpty { "（无）" }}",
            )
            if (decoded == 0) {
                throw EngineException(
                    "画面模式未得到可用帧（已喂 $nextSample/${track.samples.size}，输出缓冲 $outputsSeen，渲染 $rendered，画面 $consumed）",
                )
            }
        } catch (e: EngineException) {
            throw e
        } catch (e: Exception) {
            throw EngineException("MediaCodec 异常：${e.message ?: e.javaClass.simpleName}")
        } finally {
            runCatching { codec.stop() }
            runCatching { codec.release() }
            runCatching { reader.setOnImageAvailableListener(null, null) }
            runCatching { reader.close() }
            while (true) {
                val img = queue.poll() ?: break
                runCatching { img.close() }
            }
            runCatching { thread.quitSafely() }
        }
    }

    // ------------------------------------------------------------ ByteBuffer 输出

    private fun decodeViaBuffer(
        codec: MediaCodec,
        format: MediaFormat,
        mode: Mode,
        demuxer: Mp4Demuxer,
        track: Mp4Demuxer.Track,
        input: InputFormat,
        lenPrefix: ByteArray,
        annexPrefix: ByteArray,
        nalLenSize: Int,
        dstW: Int,
        dstH: Int,
        onFrame: (ptsUs: Long, pixels: IntArray) -> Boolean,
    ) {
        var decoded = 0
        var outputsSeen = 0
        var outputsWithData = 0
        var convertFailed = 0
        var imageNull = 0
        var fed = 0
        val sizeLog = StringBuilder()
        try {
            codec.configure(format, null, null, 0)
            codec.start()
            EngineTrace.line("解码器", "${mode.label}启动：${codec.name}（${track.width}×${track.height} → ${dstW}×${dstH}，${input.label}）")

            val info = MediaCodec.BufferInfo()
            var outFormat: MediaFormat = format
            var nextSample = 0
            var inputDone = false
            var outputDone = false
            var lastProgressAt = System.currentTimeMillis()
            val rotation = track.rotation

            while (!outputDone) {
                var didWork = false

                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(INPUT_TIMEOUT_MS)
                    if (inIdx >= 0) {
                        if (nextSample >= track.samples.size) {
                            codec.queueInputBuffer(
                                inIdx, 0, 0, track.samples.last().ptsUs,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                            )
                            inputDone = true
                        } else {
                            fed += feedSample(
                                codec, inIdx, demuxer, track.samples[nextSample], nextSample == 0,
                                input, lenPrefix, annexPrefix, nalLenSize,
                            )
                            nextSample++
                        }
                        didWork = true
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(info, OUTPUT_TIMEOUT_MS)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        outFormat = codec.outputFormat
                        didWork = true
                        EngineTrace.line("解码器", "输出格式：$outFormat")
                    }
                    outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                    outIdx >= 0 -> {
                        didWork = true
                        outputsSeen++
                        val eos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        if (outputsSeen <= 4) sizeLog.append("size=${info.size} flags=${info.flags}；")
                        if (info.size > 0) outputsWithData++
                        if (!eos) {
                            val pixels = IntArray(dstW * dstH)
                            val result = CodecFrameReader.convertOutput(
                                codec, outIdx, info, outFormat, rotation, dstW, dstH, pixels,
                            )
                            if (!result.imageAvailable) imageNull++
                            if (result.converted) {
                                decoded++
                                codec.releaseOutputBuffer(outIdx, false)
                                if (!onFrame(info.presentationTimeUs, pixels)) return
                                continue
                            }
                            convertFailed++
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if (eos) outputDone = true
                    }
                }

                if (didWork) {
                    lastProgressAt = System.currentTimeMillis()
                } else if (System.currentTimeMillis() - lastProgressAt > IDLE_LIMIT_MS) {
                    throw EngineException("解码超时（已喂 $nextSample/${track.samples.size}，输出缓冲 $outputsSeen）")
                }
            }

            EngineTrace.line(
                "解码结果",
                "${mode.label}：已喂 $nextSample/${track.samples.size}（$fed 字节），输出缓冲=$outputsSeen，带数据=$outputsWithData，" +
                    "转换失败=$convertFailed，getOutputImage 为空=$imageNull，可用帧=$decoded；" +
                    "前几个输出缓冲 ${sizeLog.ifEmpty { "（无）" }}",
            )
            if (decoded == 0) {
                val cf = if (outFormat.containsKey(MediaFormat.KEY_COLOR_FORMAT)) {
                    outFormat.getInteger(MediaFormat.KEY_COLOR_FORMAT)
                } else {
                    -1
                }
                throw EngineException(
                    "${mode.label}未转换出任何帧（解码器 ${codec.name}，已喂 $nextSample/${track.samples.size}，" +
                        "输出缓冲 $outputsSeen，带数据 $outputsWithData，转换失败 $convertFailed，colorFormat=$cf）",
                )
            }
        } catch (e: EngineException) {
            throw e
        } catch (e: Exception) {
            throw EngineException("MediaCodec 异常：${e.message ?: e.javaClass.simpleName}")
        } finally {
            runCatching { codec.stop() }
            runCatching { codec.release() }
        }
    }

    private companion object {
        const val MAX_CANDIDATES = 3
        const val MAX_ATTEMPTS = 18
        const val TOTAL_BUDGET_MS = 25_000L
        const val INPUT_TIMEOUT_MS = 5L
        const val OUTPUT_TIMEOUT_MS = 10L
        const val IDLE_LIMIT_MS = 8_000L
        const val EOS_GRACE_MS = 600L
    }
}
