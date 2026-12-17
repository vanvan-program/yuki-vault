package com.yuki.vault.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BilibiliParserTest {
    /** 实测结构（2026-12-16，BV1bK411W797）。 */
    private val viewJson = """
        {"code":0,"message":"OK","ttl":1,"data":{
          "bvid":"BV1bK411W797","aid":498159642,"videos":2,
          "pic":"http://i0.hdslb.com/bfs/archive/abc.png",
          "title":"测试标题","owner":{"name":"打牌还是打桩","mid":150259984},
          "pages":[{"cid":191557669,"page":1,"part":"P1","duration":91},
                   {"cid":191557670,"page":2,"part":"P2","duration":60}]}}
    """.trimIndent()

    private val playJson = """
        {"code":0,"message":"OK","data":{
          "quality":64,"timelength":90302,
          "support_formats":[{"quality":64,"new_description":"720P 准高清"},{"quality":16,"new_description":"360P 流畅"}],
          "durl":[{"size":21735686,"length":90302,"url":"https://upos-sz-mirrorcosov.bilivideo.com/upgcxcode/69/76/191557669/191557669-1-192.mp4?e=ig8"}]}}
    """.trimIndent()

    @Test fun parsesViewWithPages() {
        val r = BilibiliParser.parseView("BV1bK411W797", viewJson)
        assertTrue(r.isSuccess)
        val v = r.getOrThrow()
        assertEquals("测试标题", v.title)
        assertEquals("打牌还是打桩", v.author)
        assertEquals(2, v.pages.size)
        assertEquals(191557669L, v.pages[0].cid)
        assertEquals(1, v.pages[0].index)
        assertEquals(2, v.pages[1].index)
        // 封面必须升到 https，否则 Android 明文流量被拒
        assertTrue(v.coverUrl.startsWith("https://"))
    }

    @Test fun viewUrlSwitchesParamByIdForm() {
        assertTrue(BilibiliParser.viewUrl("BV1bK411W797").contains("bvid=BV1bK411W797"))
        assertTrue(BilibiliParser.viewUrl("av8903802").contains("aid=8903802"))
        assertTrue(BilibiliParser.playUrl("av8903802", 123L).contains("aid=8903802"))
        assertTrue(BilibiliParser.playUrl("BV1bK411W797", 123L).contains("bvid=BV1bK411W797"))
    }

    @Test fun playUrlRequestsMergedMp4() {
        val url = BilibiliParser.playUrl("BV1bK411W797", 191557669L)
        // fnval=1 返回已合流的 durl，避免音视频分离后还要合并
        assertTrue(url.contains("fnval=1"))
        assertTrue(url.contains("cid=191557669"))
    }

    @Test fun parsesPlayInfo() {
        val r = BilibiliParser.parsePlay(playJson)
        assertTrue(r.isSuccess)
        val p = r.getOrThrow()
        assertEquals(21735686L, p.sizeBytes)
        assertEquals(90302L, p.durationMs)
        assertEquals(64, p.quality)
        assertEquals("720P 准高清", p.qualityLabel)
        assertTrue(p.url.startsWith("https://"))
    }

    @Test fun reportsNotFound() {
        val r = BilibiliParser.parseView("BV1bK411W797", """{"code":-404,"message":"啥都木有"}""")
        assertTrue(r.isFailure)
        assertTrue(r.exceptionOrNull()!!.message!!.contains("没有这个作品"))
    }

    @Test fun reportsPaywallOrMissingStream() {
        val r = BilibiliParser.parsePlay("""{"code":0,"data":{"quality":0,"durl":[]}}""")
        assertTrue(r.isFailure)
        assertTrue(r.exceptionOrNull()!!.message!!.contains("大会员") || r.exceptionOrNull()!!.message!!.contains("MP4"))
    }

    @Test fun reportsLoginRequired() {
        val r = BilibiliParser.parseView("BV1", """{"code":62003,"message":""}""")
        assertTrue(r.isFailure)
        assertTrue(r.exceptionOrNull()!!.message!!.contains("登录"))
    }

    @Test fun anonymousBuvidIsStableAndWellFormed() {
        val a = BilibiliParser.anonymousBuvid("BV1bK411W797")
        val b = BilibiliParser.anonymousBuvid("BV1bK411W797")
        assertEquals(a, b)
        // 形如 8-4-4-4-12 十六进制 + infoc
        assertTrue(a.matches(Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}infoc$")))
        assertFalse(a.contains("SESSDATA"))
    }
}
