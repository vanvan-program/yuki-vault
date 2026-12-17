package com.yuki.vault.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NearestFramePickerTest {
    private fun px(v: Int) = IntArray(1) { v }

    @Test
    fun picksNearestFrameForEachTarget() {
        val picks = ArrayList<Int>()
        val picker = NearestFramePicker(longArrayOf(0L, 500_000L, 1_000_000L)) { _, p -> picks.add(p[0]) }
        // 帧: 0ms(#1), 400ms(#2), 900ms(#3), 1500ms(#4)
        assertTrue(picker.offer(0L, px(1)))
        assertTrue(picker.offer(400_000L, px(2)))
        assertTrue(picker.offer(900_000L, px(3)))
        picker.offer(1_500_000L, px(4))
        picker.finish()
        // 0 -> #1；500 更接近 400(#2) 而非 900(#3)；1000 更接近 900(#3) 而非 1500(#4)
        assertEquals(listOf(1, 2, 3), picks)
    }

    @Test
    fun stopsOfferingWhenAllTargetsResolved() {
        val picks = ArrayList<Int>()
        val picker = NearestFramePicker(longArrayOf(0L, 100_000L)) { _, p -> picks.add(p[0]) }
        assertTrue(picker.offer(0L, px(1))) // 目标 0 已选，目标 100 未决
        // 第二帧 50ms：cur 50 < 100 不选
        assertTrue(picker.offer(50_000L, px(2)))
        // 第三帧 120ms：目标 100 → prev(50) 距离 50，cur(120) 距离 20 → 选 #3，全部完成后返回 false
        assertFalse(picker.offer(120_000L, px(3)))
        picker.finish()
        assertEquals(listOf(1, 3), picks)
    }

    @Test
    fun finishUsesLastVisibleFrameForRemainingTargets() {
        val picks = ArrayList<Int>()
        val picker = NearestFramePicker(longArrayOf(0L, 2_000_000L, 2_500_000L)) { idx, p -> picks.add(p[0]) }
        assertTrue(picker.offer(0L, px(1)))
        assertTrue(picker.offer(500_000L, px(2)))
        assertTrue(picker.offer(900_000L, px(3)))
        picker.finish()
        assertEquals(listOf(1, 3, 3), picks)
    }

    @Test
    fun firstTargetBeforeFirstFrameIsResolvedByFirstFrame() {
        val picks = ArrayList<Int>()
        val picker = NearestFramePicker(longArrayOf(0L, 250_000L)) { _, p -> picks.add(p[0]) }
        assertTrue(picker.offer(100_000L, px(1))) // cur=100 >= target 0 → 选 #1；target 250 未决
        picker.finish()
        assertEquals(listOf(1, 1), picks)
    }

    @Test
    fun singleTargetAndNoFramesDoesNotCrash() {
        val picks = ArrayList<Int>()
        val picker = NearestFramePicker(longArrayOf(0L)) { _, p -> picks.add(p[0]) }
        // 单个目标：第一帧到达即选完，offer 返回 false 以便提前结束解码
        assertFalse(picker.offer(50_000L, px(7)))
        picker.finish()
        assertEquals(listOf(7), picks)

        val empty = NearestFramePicker(longArrayOf(0L)) { _, _ -> }
        empty.finish()
    }
}
