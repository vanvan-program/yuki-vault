package com.yuki.vault.engine

import java.io.ByteArrayOutputStream

/**
 * 从 avcC / hvcC 解码配置中解析参数集（SPS/PPS/VPS），按样本流一致的长度前缀格式
 * 拼成可前置到首帧的 in-band 数据。
 *
 * 背景：部分 C2 软解（如 C2SoftAvcDec）直接从输入码流首帧解析解码头（IVD_DECODE_HEADER），
 * 不读取 MediaFormat 的 csd-0；把参数集同时放进首帧码流可兼容这类解码器。
 */
object CsdParameterSets {
    /**
     * 样本流里 NAL 的长度前缀字节数（avcC 的 lengthSizeMinusOne+1，hvcC 固定 4）；无法解析时返回 0。
     * 用于判断样本是「长度前缀」还是「Annex-B 起始码」布局。
     */
    fun nalLengthSize(csd: ByteArray?, mime: String): Int = try {
        when {
            csd == null || csd.size < 5 -> 0
            mime.equals("video/avc", ignoreCase = true) && (csd[0].toInt() and 0xFF) == 1 ->
                (csd[4].toInt() and 0x03) + 1
            mime.equals("video/hevc", ignoreCase = true) -> 4
            else -> 0
        }
    } catch (e: Exception) {
        0
    }

    /** AVC 的 profile / level（来自 avcC 第 2、4 字节）；无法解析时返回 null。 */
    fun profileLevel(csd: ByteArray?, mime: String): Pair<Int, Int>? = try {
        if (csd != null && csd.size >= 4 && (csd[0].toInt() and 0xFF) == 1 &&
            mime.equals("video/avc", ignoreCase = true)
        ) {
            (csd[1].toInt() and 0xFF) to (csd[3].toInt() and 0xFF)
        } else {
            null
        }
    } catch (e: Exception) {
        null
    }

    /**
     * avcC / hvcC 里的参数集 NAL（不含长度前缀与起始码），按出现顺序。
     * 输入无法解析时返回空列表。
     */
    fun extractNals(csd: ByteArray?, mime: String): List<ByteArray> = try {
        when {
            csd == null -> emptyList()
            mime.equals("video/avc", ignoreCase = true) -> avcNals(csd)
            mime.equals("video/hevc", ignoreCase = true) -> hevcNals(csd)
            else -> emptyList()
        }
    } catch (e: Exception) {
        emptyList()
    }

    /** 返回长度前缀 NAL 序列（如 avcC 流为 4 字节大端长度前缀）；无法解析时返回空数组。 */
    fun inBandPrefix(csd: ByteArray, mime: String): ByteArray {
        val nals = extractNals(csd, mime)
        if (nals.isEmpty()) return ByteArray(0)
        val lenSize = nalLengthSize(csd, mime).let { if (it in 1..4) it else 4 }
        val out = ByteArrayOutputStream()
        for (nal in nals) {
            for (i in lenSize - 1 downTo 0) out.write((nal.size shr (8 * i)) and 0xFF)
            out.write(nal)
        }
        return out.toByteArray()
    }

    /** 返回 Annex-B 起始码（00 00 00 01）NAL 序列；无法解析时返回空数组。 */
    fun annexBPrefix(csd: ByteArray, mime: String): ByteArray {
        val nals = extractNals(csd, mime)
        if (nals.isEmpty()) return ByteArray(0)
        val out = ByteArrayOutputStream()
        for (nal in nals) {
            out.write(byteArrayOf(0, 0, 0, 1))
            out.write(nal)
        }
        return out.toByteArray()
    }

    /** avcC（不含盒子头）：version(1), profile(1), compat(1), level(1), lenSizeMinus1(1), numSPS(5bit)+SPS..., numPPS+PPS... */
    private fun avcNals(csd: ByteArray): List<ByteArray> {
        if (csd.size < 7 || (csd[0].toInt() and 0xFF) != 1) return emptyList()
        val out = ArrayList<ByteArray>()
        var pos = 5
        val numSps = csd[pos++].toInt() and 0x1F
        for (i in 0 until numSps) {
            if (pos + 2 > csd.size) return out
            val len = ((csd[pos].toInt() and 0xFF) shl 8) or (csd[pos + 1].toInt() and 0xFF)
            pos += 2
            if (len <= 0 || pos + len > csd.size) return out
            out.add(csd.copyOfRange(pos, pos + len))
            pos += len
        }
        if (pos >= csd.size) return out
        val numPps = csd[pos++].toInt() and 0xFF
        for (i in 0 until numPps) {
            if (pos + 2 > csd.size) return out
            val len = ((csd[pos].toInt() and 0xFF) shl 8) or (csd[pos + 1].toInt() and 0xFF)
            pos += 2
            if (len <= 0 || pos + len > csd.size) return out
            out.add(csd.copyOfRange(pos, pos + len))
            pos += len
        }
        return out
    }

    /** hvcC（不含盒子头）：23 字节固定头后，byte[22]=numOfArrays，每数组: 1 字节类型 + u16 个数 + (u16 长度 + NAL)... */
    private fun hevcNals(csd: ByteArray): List<ByteArray> {
        if (csd.size < 23 || (csd[0].toInt() and 0xFF) != 1) return emptyList()
        val out = ArrayList<ByteArray>()
        val numArrays = csd[22].toInt() and 0xFF
        var pos = 23
        for (a in 0 until numArrays) {
            if (pos + 3 > csd.size) break
            pos++ // array_completeness + reserved + nal_unit_type
            val numNalus = ((csd[pos].toInt() and 0xFF) shl 8) or (csd[pos + 1].toInt() and 0xFF)
            pos += 2
            for (i in 0 until numNalus) {
                if (pos + 2 > csd.size) return out
                val len = ((csd[pos].toInt() and 0xFF) shl 8) or (csd[pos + 1].toInt() and 0xFF)
                pos += 2
                if (len <= 0 || pos + len > csd.size) return out
                out.add(csd.copyOfRange(pos, pos + len))
                pos += len
            }
        }
        return out
    }
}
