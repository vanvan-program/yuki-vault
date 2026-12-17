package com.yuki.vault.engine

/**
 * 时间轴选帧器：给定升序的目标时间（微秒），在顺序解码的帧流中为每个目标挑最近的帧。
 * 纯 Kotlin，便于单元测试。目标选完前 [offer] 返回 false 可提前结束解码。
 */
class NearestFramePicker(
    private val targetsUs: LongArray,
    private val onPick: (index: Int, pixels: IntArray) -> Unit,
) {
    private var ti = 0
    private var prevPts = Long.MIN_VALUE
    private var prevPixels: IntArray? = null
    private var curPts = Long.MIN_VALUE
    private var curPixels: IntArray? = null
    private var done = false

    fun offer(ptsUs: Long, pixels: IntArray): Boolean {
        if (done || ti >= targetsUs.size) {
            done = true
            return false
        }
        prevPts = curPts
        prevPixels = curPixels
        curPts = ptsUs
        curPixels = pixels
        while (ti < targetsUs.size && curPts >= targetsUs[ti]) {
            val t = targetsUs[ti]
            val prev = prevPixels
            val pick = if (prev == null) {
                pixels
            } else {
                val dPrev = t - prevPts
                val dCur = curPts - t
                if (dPrev <= dCur) prev else pixels
            }
            onPick(ti, pick)
            ti++
        }
        if (ti >= targetsUs.size) {
            done = true
            return false
        }
        return true
    }

    /** 解码结束时调用：剩余目标全部使用最后可见的帧。 */
    fun finish() {
        if (ti >= targetsUs.size) return
        val last = curPixels ?: prevPixels ?: return
        while (ti < targetsUs.size) {
            onPick(ti, last)
            ti++
        }
    }
}
