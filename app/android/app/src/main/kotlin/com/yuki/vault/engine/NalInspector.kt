package com.yuki.vault.engine

/**
 * 样本码流自检：按长度前缀（或起始码）遍历样本里的 NAL，用来回答一个关键问题——
 * **我们喂给解码器的字节到底是不是一条合法的视频码流。**
 *
 * 真机日志里三个解码器（含两个软件解码器）都只吐出一个带结束标志的空缓冲，
 * 说明解码器吃完了输入却一帧没解出来。遍历 NAL 就能区分两种可能：
 * - 遍历**精确铺满**样本且首样本含 IDR（AVC type=5）→ 字节没问题，是解码器/参数集喂法的问题；
 * - 遍历**中途越界**或首样本没有 IDR → 样本表偏移/大小有误，或样本本身不是该布局。
 */
object NalInspector {

    data class Walk(
        val types: List<Int>,
        val sizes: List<Int>,
        /** 是否恰好铺满整个样本（最后一段 NAL 正好结束在样本末尾）。 */
        val exact: Boolean,
        /** 已消耗的字节数。 */
        val consumed: Int,
    ) {
        fun describe(mime: String): String {
            val names = types.map { nalName(mime, it) }
            return "NAL ${types.size} 个（${names.joinToString(",")}），" +
                "首段 ${sizes.firstOrNull() ?: 0} 字节，消耗 $consumed 字节，${if (exact) "恰好铺满样本" else "未铺满样本"}"
        }
    }

    /** 按长度前缀遍历；lenSize 不在 1..4 时返回空结果。 */
    fun walkLengthPrefixed(data: ByteArray, lenSize: Int, mime: String, maxNals: Int = 16): Walk {
        if (lenSize !in 1..4 || data.isEmpty()) return Walk(emptyList(), emptyList(), false, 0)
        val types = ArrayList<Int>()
        val sizes = ArrayList<Int>()
        var pos = 0
        while (pos + lenSize <= data.size && types.size < maxNals) {
            var len = 0
            for (i in 0 until lenSize) len = (len shl 8) or (data[pos + i].toInt() and 0xFF)
            pos += lenSize
            if (len <= 0 || pos + len > data.size) return Walk(types, sizes, false, pos)
            types.add(nalType(mime, data[pos]))
            sizes.add(len)
            pos += len
        }
        return Walk(types, sizes, pos == data.size, pos)
    }

    /** 按 Annex-B 起始码（00 00 01 / 00 00 00 01）遍历。 */
    fun walkAnnexB(data: ByteArray, mime: String, maxNals: Int = 16): Walk {
        val codeStarts = ArrayList<Int>()
        val nalBegins = ArrayList<Int>()
        var i = 0
        while (i + 3 <= data.size && codeStarts.size < maxNals) {
            if (data[i].toInt() == 0 && data[i + 1].toInt() == 0) {
                if (data[i + 2].toInt() == 1) {
                    codeStarts.add(i); nalBegins.add(i + 3); i += 3; continue
                }
                if (i + 4 <= data.size && data[i + 2].toInt() == 0 && data[i + 3].toInt() == 1) {
                    codeStarts.add(i); nalBegins.add(i + 4); i += 4; continue
                }
            }
            i++
        }
        if (nalBegins.isEmpty()) return Walk(emptyList(), emptyList(), false, 0)
        val types = ArrayList<Int>()
        val sizes = ArrayList<Int>()
        for (k in nalBegins.indices) {
            val begin = nalBegins[k]
            // 下一个 NAL 的终点是下一个起始码的开头（起始码长度可能是 3 或 4 字节）
            val end = if (k + 1 < codeStarts.size) codeStarts[k + 1] else data.size
            if (end <= begin) continue
            types.add(nalType(mime, data[begin]))
            sizes.add(end - begin)
        }
        return Walk(types, sizes, codeStarts[0] == 0, data.size)
    }

    /** 判断样本更像哪种布局：长度前缀 / 起始码 / 无法识别。 */
    fun detectLayout(data: ByteArray, lenSize: Int, mime: String): String {
        if (data.isEmpty()) return "空样本"
        val prefixed = walkLengthPrefixed(data, lenSize, mime)
        if (prefixed.exact && prefixed.types.isNotEmpty()) return "长度前缀（$lenSize 字节）"
        val annexB = walkAnnexB(data, mime)
        if (annexB.types.isNotEmpty() && annexB.types.first() in 1..9) return "起始码"
        return "无法识别"
    }

    /** 把长度前缀样本改写成 Annex-B 起始码样本；遍历不精确时原样返回。 */
    fun toAnnexB(data: ByteArray, lenSize: Int): ByteArray {
        if (lenSize !in 1..4 || data.isEmpty()) return data
        val out = java.io.ByteArrayOutputStream(data.size + 64)
        var pos = 0
        while (pos + lenSize <= data.size) {
            var len = 0
            for (i in 0 until lenSize) len = (len shl 8) or (data[pos + i].toInt() and 0xFF)
            pos += lenSize
            if (len <= 0 || pos + len > data.size) return data
            out.write(byteArrayOf(0, 0, 0, 1))
            out.write(data, pos, len)
            pos += len
        }
        return if (pos == data.size) out.toByteArray() else data
    }

    fun hex(data: ByteArray, count: Int = 16): String {
        val n = minOf(count, data.size)
        val sb = StringBuilder()
        for (i in 0 until n) {
            if (i > 0) sb.append(' ')
            sb.append(String.format("%02X", data[i].toInt() and 0xFF))
        }
        if (data.size > n) sb.append(" …")
        return sb.toString()
    }

    private fun nalType(mime: String, firstByte: Byte): Int {
        val b = firstByte.toInt() and 0xFF
        return if (mime.equals("video/hevc", ignoreCase = true)) (b shr 1) and 0x3F else b and 0x1F
    }

    private fun nalName(mime: String, type: Int): String = if (mime.equals("video/hevc", ignoreCase = true)) {
        when (type) {
            32 -> "VPS"; 33 -> "SPS"; 34 -> "PPS"; 19, 20 -> "IDR"; 1 -> "TRAIL"
            else -> "T$type"
        }
    } else {
        when (type) {
            1 -> "非IDR"; 5 -> "IDR"; 6 -> "SEI"; 7 -> "SPS"; 8 -> "PPS"; 9 -> "AUD"
            else -> "T$type"
        }
    }
}
