package com.yuki.vault.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DouyinParserTest {
    /** 按实测结构构造分享页片段（字段名取自 2026-12-16 真实页面）。 */
    private fun page(itemJson: String): String =
        """<html><head><script>window._SSR_DATA = {"data":{}}</script></head><body>
        <script>window._ROUTER_DATA = {"loaderData":{"video_layout":null,"video_(id)/page":{"videoInfoRes":{"item_list":[$itemJson],"filter_list":[],"status_code":0},"itemId":"1"}},"errors":null}</script>
        </body></html>"""

    private val videoItem = """
        {"aweme_id":"7324602766213598501","desc":"庐山雪景","author":{"nickname":"饭思思","unique_id":"fss626"},
         "images":[],
         "video":{"width":720,"height":1280,"duration":15300,
                  "play_addr":{"uri":"v0200fg1","url_list":["https://aweme.snssdk.com/aweme/v1/playwm/?video_id=v0200fg1&ratio=720p&line=0"]}}}
    """.trimIndent()

    @Test fun extractsRouterDataWithNestedBraces() {
        val html = page(videoItem)
        val raw = DouyinParser.extractRouterData(html)
        assertNotNull(raw)
        assertTrue(raw!!.contains("videoInfoRes"))
        // 花括号配对必须精确：截断会丢字段
        assertEquals(raw.count { it == '{' }, raw.count { it == '}' })
    }

    @Test fun returnsNullWhenRouterDataMissing() {
        assertNull(DouyinParser.extractRouterData("<html><body>空壳页</body></html>"))
    }

    @Test fun parsesVideoItem() {
        val result = DouyinParser.parse("7324602766213598501", page(videoItem))
        assertTrue(result is PlatformResult.Ok)
        val item = (result as PlatformResult.Ok).item
        assertEquals("douyin", item.platform)
        assertEquals("饭思思", item.author)
        assertEquals("庐山雪景", item.title)
        assertEquals(1, item.media.size)
        val m = item.media[0]
        assertTrue(m.isVideo)
        assertEquals("mp4", m.ext)
        assertEquals(720, m.width)
        assertEquals(1280, m.height)
        assertEquals(15300L, m.durationMs)
        // 原样使用页面给出的地址，不做「去水印」改写
        assertTrue(m.url.contains("playwm"))
    }

    @Test fun parsesImageGallery() {
        val gallery = """
            {"aweme_id":"7000000000000000001","desc":"图集","author":{"nickname":"某人"},
             "images":[{"width":1080,"height":1920,"url_list":["https://p3.douyinpic.com/a.jpeg"]},
                       {"width":1080,"height":1920,"url_list":["https://p3.douyinpic.com/b.png"]}]}
        """.trimIndent()
        val result = DouyinParser.parse("7000000000000000001", page(gallery))
        assertTrue(result is PlatformResult.Ok)
        val item = (result as PlatformResult.Ok).item
        assertEquals(2, item.media.size)
        assertTrue(item.media.all { it.isImage })
        assertEquals(1, item.media[0].index)
        assertEquals(2, item.media[1].index)
        assertEquals("jpeg", item.media[0].ext)
        assertEquals("png", item.media[1].ext)
    }

    @Test fun reportsDeletedItem() {
        val html = """<script>window._ROUTER_DATA = {"loaderData":{"video_(id)/page":{"videoInfoRes":{"item_list":[],"filter_list":[{"aweme_id":"1","filter_reason":"SYSTEM_ITEM_NOT_EXIST"}],"status_code":0}}}}</script>"""
        val result = DouyinParser.parse("1", html)
        assertTrue(result is PlatformResult.Unavailable)
        val u = result as PlatformResult.Unavailable
        assertEquals("unavailable", u.reason)
        assertTrue(u.message.contains("不存在") || u.message.contains("删除"))
    }

    @Test fun reportsMissingRouterData() {
        val result = DouyinParser.parse("1", "<html>没有数据</html>")
        assertTrue(result is PlatformResult.Unavailable)
        assertEquals("parse_failed", (result as PlatformResult.Unavailable).reason)
    }

    @Test fun reportsItemWithoutMedia() {
        val empty = """{"aweme_id":"1","desc":"纯文字","author":{"nickname":"a"},"images":[]}"""
        val result = DouyinParser.parse("1", page(empty))
        assertTrue(result is PlatformResult.Unavailable)
        assertEquals("no_media", (result as PlatformResult.Unavailable).reason)
    }

    @Test fun shareUrlUsesAwemeId() {
        assertEquals(
            "https://www.iesdouyin.com/share/video/7324602766213598501/",
            DouyinParser.shareUrl("7324602766213598501"),
        )
    }
}
