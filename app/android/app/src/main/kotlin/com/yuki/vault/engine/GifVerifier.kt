package com.yuki.vault.engine

import java.io.ByteArrayInputStream

data class GifCheck(
    val headerOk: Boolean,
    val trailerOk: Boolean,
    val frames: Int,
    val loopInfinite: Boolean,
    val loopCount: Int?,
    val errors: List<String>,
) {
    val ok: Boolean get() = headerOk && trailerOk && frames > 0 && errors.isEmpty()
}

/**
 * 纯 Kotlin 的 GIF 结构回读：核对文件头、结束标记、图像帧数量与 NETSCAPE2.0 循环标记。
 * 它不替代逐帧像素解码；像素级解码由单元测试中的 Pillow 与真机相册/应用内预览验证。
 */
object GifVerifier {
    fun inspect(data: ByteArray): GifCheck {
        val errors = ArrayList<String>()
        if (data.size < 14) return GifCheck(false, false, 0, false, null, listOf("文件过短"))
        val header = String(data, 0, 6, Charsets.US_ASCII)
        val headerOk = header == "GIF89a" || header == "GIF87a"
        if (!headerOk) errors.add("文件头不是 GIF87a/GIF89a")
        val input = ByteArrayInputStream(data)
        skip(input, 6) // header
        val lsd = readN(input, 7) ?: return GifCheck(headerOk, false, 0, false, null, errors + "缺少逻辑屏幕描述符")
        val packed = lsd[4].toInt() and 0xFF
        var frames = 0
        var loopCount: Int? = null
        var trailerOk = false
        var sawGce = false

        fun skipSubBlocks(): Boolean {
            while (true) {
                val n = input.read()
                if (n < 0) return false
                if (n == 0) return true
                skip(input, n)
            }
        }

        if (packed and 0x80 != 0) {
            val size = 3 * (1 shl ((packed and 0x07) + 1))
            if (skip(input, size) != size) return GifCheck(headerOk, false, 0, false, null, errors + "全局色表不完整")
        }

        while (true) {
            val b = input.read()
            if (b < 0) break
            when (b) {
                0x3B -> {
                    trailerOk = true
                    break
                }
                0x21 -> {
                    val label = input.read()
                    if (label < 0) {
                        errors.add("扩展块不完整")
                        break
                    }
                    if (label == 0xF9) {
                        val n = input.read()
                        if (n != 4) {
                            errors.add("图形控制扩展长度异常")
                            break
                        }
                        val gce = readN(input, 4)
                        if (gce == null) {
                            errors.add("图形控制扩展不完整")
                            break
                        }
                        sawGce = true
                        if (input.read() != 0) {
                            errors.add("图形控制扩展缺少结束符")
                            break
                        }
                    } else if (label == 0xFF) {
                        val n = input.read()
                        if (n < 0) {
                            errors.add("应用扩展不完整")
                            break
                        }
                        val id = readN(input, n)
                        if (id == null) {
                            errors.add("应用扩展标识不完整")
                            break
                        }
                        val isNetscape = n == 11 && String(id, Charsets.US_ASCII) == "NETSCAPE2.0"
                        var first = true
                        while (true) {
                            val sub = input.read()
                            if (sub < 0) {
                                errors.add("应用扩展子块不完整")
                                break
                            }
                            if (sub == 0) break
                            val payload = readN(input, sub)
                            if (payload == null) {
                                errors.add("应用扩展子块不完整")
                                break
                            }
                            if (isNetscape && first && sub >= 3 && payload[0].toInt() == 1) {
                                loopCount = (payload[1].toInt() and 0xFF) or ((payload[2].toInt() and 0xFF) shl 8)
                            }
                            first = false
                        }
                    } else {
                        if (!skipSubBlocks()) {
                            errors.add("扩展块子块不完整")
                            break
                        }
                    }
                }
                0x2C -> {
                    val desc = readN(input, 9)
                    if (desc == null) {
                        errors.add("图像描述符不完整")
                        break
                    }
                    val imgPacked = desc[8].toInt() and 0xFF
                    if (imgPacked and 0x80 != 0) {
                        val localSize = 3 * (1 shl ((imgPacked and 0x07) + 1))
                        if (skip(input, localSize) != localSize) {
                            errors.add("局部色表不完整")
                            break
                        }
                    }
                    val minCode = input.read()
                    if (minCode < 0) {
                        errors.add("缺少 LZW 最小码长")
                        break
                    }
                    if (!skipSubBlocks()) {
                        errors.add("图像数据子块不完整")
                        break
                    }
                    frames++
                    sawGce = false
                }
                else -> {
                    errors.add("未知块标记 0x${b.toString(16)}")
                    break
                }
            }
        }
        if (!trailerOk) errors.add("缺少 GIF 结束标记 0x3B")
        if (frames == 0) errors.add("没有可解码图像帧")
        if (!sawGce && frames > 1) { /* 不强制每帧都有 GCE，连播 GIF 可省略 */ }
        val loopInfinite = loopCount == 0
        return GifCheck(headerOk, trailerOk, frames, loopInfinite, loopCount, errors)
    }

    private fun skip(input: ByteArrayInputStream, n: Int): Int {
        var left = n
        while (left > 0) {
            val skipped = input.skip(left.toLong()).toInt()
            if (skipped <= 0) {
                if (input.read() < 0) break
                left--
            } else {
                left -= skipped
            }
        }
        return n - left
    }

    private fun readN(input: ByteArrayInputStream, n: Int): ByteArray? {
        if (n < 0) return null
        val buf = ByteArray(n)
        var off = 0
        while (off < n) {
            val r = input.read(buf, off, n - off)
            if (r < 0) return null
            off += r
        }
        return buf
    }
}
