package com.yuki.vault.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets

class Mp4ProbeTest {
    private fun box(type: String, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(ByteBuffer.allocate(4).putInt(payload.size + 8).array())
        out.write(type.toByteArray(StandardCharsets.ISO_8859_1))
        out.write(payload)
        return out.toByteArray()
    }

    private fun mvhdV0(timescale: Int, duration: Int): ByteArray {
        val p = ByteBuffer.allocate(100)
        p.putInt(0) // version 0 + flags
        p.putInt(0).putInt(0) // creation, modification
        p.putInt(timescale).putInt(duration)
        return box("mvhd", p.array())
    }

    private fun mvhdV1(timescale: Int, duration: Long): ByteArray {
        val p = ByteBuffer.allocate(112)
        p.putInt(1 shl 24) // version 1
        p.putLong(0L).putLong(0L)
        p.putInt(timescale).putLong(duration)
        return box("mvhd", p.array())
    }

    private fun mdhdV0(timescale: Int, duration: Int): ByteArray {
        val p = ByteBuffer.allocate(32)
        p.putInt(0).putInt(0).putInt(0).putInt(timescale).putInt(duration)
        return box("mdhd", p.array())
    }

    private fun write(name: String, bytes: ByteArray): File {
        val dir = File("build/test-outputs").apply { mkdirs() }
        val f = File(dir, name)
        f.writeBytes(bytes)
        return f
    }

    private fun mp4(moov: ByteArray): ByteArray {
        val ftyp = box("ftyp", "iso5".toByteArray() + ByteArray(4) + "iso6mp41".toByteArray())
        return ftyp + moov
    }

    @Test
    fun readsDurationFromMvhdVersion0() {
        val f = write("probe_v0.mp4", mp4(box("moov", mvhdV0(100, 20))))
        val info = Mp4Probe.inspect(f)
        assertTrue(info.isMp4)
        assertEquals(200L, info.durationMs)
    }

    @Test
    fun readsDurationFromMvhdVersion1() {
        val f = write("probe_v1.mp4", mp4(box("moov", mvhdV1(600, 1200L))))
        val info = Mp4Probe.inspect(f)
        assertTrue(info.isMp4)
        assertEquals(2000L, info.durationMs)
    }

    @Test
    fun fallsBackToMehdForFragmentedMp4() {
        val mehd = ByteBuffer.allocate(8).putInt(0).putInt(3200).array()
        val moov = box("moov", mvhdV0(1000, 0) + box("mvex", box("mehd", mehd)))
        val f = write("probe_mehd.mp4", mp4(moov))
        val info = Mp4Probe.inspect(f)
        assertTrue(info.isMp4)
        assertEquals(3200L, info.durationMs)
    }

    @Test
    fun fallsBackToTrackMdhdWhenMvhdHasNoDuration() {
        val trak = box("trak", box("mdia", mdhdV0(1000, 1500)))
        val f = write("probe_trak.mp4", mp4(box("moov", mvhdV0(1000, 0) + trak)))
        val info = Mp4Probe.inspect(f)
        assertTrue(info.isMp4)
        assertEquals(1500L, info.durationMs)
    }

    @Test
    fun rejectsHtmlErrorPageAndShowsHead() {
        val html = "<!DOCTYPE html><html><body>proxy blocked</body></html>".toByteArray()
        val f = write("probe_html.mp4", html)
        val info = Mp4Probe.inspect(f)
        assertFalse(info.isMp4)
        assertNull(info.durationMs)
        assertTrue(info.headerHex.contains("<!"))
    }

    @Test
    fun mp4WithoutAnyDurationReturnsNullNotZero() {
        val f = write("probe_nodur.mp4", mp4(box("moov", mvhdV0(1000, 0))))
        val info = Mp4Probe.inspect(f)
        assertTrue(info.isMp4)
        assertNull(info.durationMs)
    }

    @Test
    fun missingFileIsNotMp4() {
        val info = Mp4Probe.inspect(File("build/test-outputs/does_not_exist.mp4"))
        assertFalse(info.isMp4)
        assertNotNull(info.headerHex)
    }

    /** 设置环境变量 YUKI_VAULT_REAL_MP4 指向真实样本时，校验能从真实 X 动图 MP4 读出 200ms。 */
    @Test
    fun completeMp4WithFtypMoovMdatIsMarkedComplete() {
        val bytes = mp4(box("moov", mvhdV0(100, 20))) + box("mdat", ByteArray(32))
        val f = write("probe_complete.mp4", bytes)
        val info = Mp4Probe.inspect(f)
        assertTrue(info.isCompleteMp4)
        assertEquals(bytes.size.toLong(), info.expectedBytes)
    }

    @Test
    fun truncatedMdatIsDetectedAsIncomplete() {
        // mdat 声明 1000 字节，但只写了 10 字节负载 → 模拟下载被中断
        val header = ByteBuffer.allocate(8).putInt(1000).put("mdat".toByteArray(StandardCharsets.ISO_8859_1)).array()
        val bytes = mp4(box("moov", mvhdV0(100, 20))) + header + ByteArray(10)
        val f = write("probe_truncated.mp4", bytes)
        val info = Mp4Probe.inspect(f)
        assertTrue("仍是 MP4 容器（ftyp/moov 可读）", info.isMp4)
        assertFalse("声明长度超出实际，必须判为不完整", info.isCompleteMp4)
        assertEquals(bytes.size.toLong() + 982L, info.expectedBytes)
        assertTrue(info.summary().contains("不完整"))
        assertTrue(info.durationMs == 200L)
    }

    @Test
    fun mp4WithoutMoovIsNotComplete() {
        val bytes = mp4(ByteArray(0)) + box("mdat", ByteArray(16))
        val f = write("probe_nomoov.mp4", bytes)
        val info = Mp4Probe.inspect(f)
        assertTrue(info.isMp4)
        assertFalse(info.isCompleteMp4)
    }

    @Test
    fun trailingBytesBreakCompleteness() {
        val bytes = mp4(box("moov", mvhdV0(100, 20))) + ByteArray(3)
        val f = write("probe_trailing.mp4", bytes)
        val info = Mp4Probe.inspect(f)
        assertTrue(info.isMp4)
        assertFalse(info.isCompleteMp4)
    }

    @Test
    fun readsDurationFromRealXAnimatedGifSampleWhenProvided() {
        val path = System.getenv("YUKI_VAULT_REAL_MP4") ?: return
        val f = File(path)
        if (!f.exists()) return
        val info = Mp4Probe.inspect(f)
        assertTrue("真实样本应识别为 MP4", info.isMp4)
        assertEquals(200L, info.durationMs)
        assertTrue("真实样本结构应完整", info.isCompleteMp4)
    }

    @Test
    fun realSecondSampleIsCompleteWhenProvided() {
        val path = System.getenv("YUKI_VAULT_REAL_MP4_2") ?: return
        val f = File(path)
        if (!f.exists()) return
        val info = Mp4Probe.inspect(f)
        assertTrue(info.isCompleteMp4)
        assertEquals(2000L, info.durationMs)
    }
}
