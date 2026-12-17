package com.yuki.vault.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineTraceTest {
    @Test
    fun bufferKeepsOrderAndDumpsLines() {
        val b = TraceBuffer(maxLines = 10)
        b.add("第一行")
        b.add("第二行")
        assertEquals(2, b.size())
        assertEquals("第一行\n第二行", b.dump())
    }

    @Test
    fun bufferDropsOldestWhenFull() {
        val b = TraceBuffer(maxLines = 3)
        repeat(5) { b.add("行 $it") }
        assertEquals(3, b.size())
        val dump = b.dump()
        assertTrue(dump.startsWith("行 2"))
        assertTrue(dump.endsWith("行 4"))
    }

    @Test
    fun clearResetsBuffer() {
        val b = TraceBuffer()
        b.add("x")
        b.clear()
        assertEquals(0, b.size())
        assertEquals("", b.dump())
    }

    @Test
    fun traceBeginResetsAndDumpContainsStageLines() {
        EngineTrace.begin("测试任务")
        EngineTrace.line("阶段", "细节一")
        EngineTrace.fail("阶段", IllegalStateException("炸了"))
        val dump = EngineTrace.dump()
        assertTrue(dump.contains("Yuki Vault 引擎诊断日志"))
        assertTrue(dump.contains("测试任务"))
        assertTrue(dump.contains("细节一"))
        assertTrue(dump.contains("炸了"))
        assertTrue(dump.contains(IllegalStateException::class.java.name))
        // 新一轮开始后旧记录被清空
        EngineTrace.begin("下一个任务")
        assertTrue(!EngineTrace.dump().contains("细节一"))
    }
}
