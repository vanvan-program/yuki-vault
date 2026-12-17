package com.yuki.vault.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkParserTest {
    @Test fun extractsStatusLinkAndPreservesOriginalIndex() {
        val links = LinkParser.extract("看看这个 https://x.com/Remotion/status/2013626968386765291/video/2?s=20 很好")
        assertEquals(1, links.size)
        assertEquals("2013626968386765291", links[0].id)
        assertEquals(2, links[0].originalIndex)
        assertEquals("status", links[0].kind)
    }

    @Test fun supportsTwitterMobileAndNoSchemeAndDeduplicates() {
        val links = LinkParser.extract(
            "x.com/a/status/12345 和 https://mobile.twitter.com/b/status/12345 以及 https://x.com/i/web/status/99999/video/1",
        )
        assertEquals(2, links.size)
        assertEquals("12345", links[0].id)
        assertNull(links[0].originalIndex)
        assertEquals("99999", links[1].id)
        assertEquals(1, links[1].originalIndex)
    }

    @Test fun fallsBackToShortLink() {
        val links = LinkParser.extract("分享 https://t.co/AbCdEf123 给你")
        assertEquals(1, links.size)
        assertEquals("short", links[0].kind)
    }

    @Test fun ignoresNonXLinks() {
        assertTrue(LinkParser.extract("https://example.com/status/123").isEmpty())
    }

    @Test fun recognizesTwimgMp4DirectLink() {
        val links = LinkParser.extract("直链 https://video.twimg.com/ext_tw_video/123/pu/vid/1280x720/abc.mp4?tag=12 试试")
        assertEquals(1, links.size)
        assertEquals("media", links[0].kind)
        assertEquals("", links[0].id)
        assertNull(links[0].originalIndex)
        assertTrue(LinkParser.isAcceptedMediaUrl(links[0].raw))
    }

    @Test fun directLinkWithoutQueryIsAccepted() {
        val links = LinkParser.extract("https://video.twimg.com/tweet_video/ABCdef.mp4")
        assertEquals(1, links.size)
        assertEquals("media", links[0].kind)
    }

    @Test fun statusLinkWinsOverDirectLinkInSameText() {
        val links = LinkParser.extract(
            "https://x.com/a/status/12345/video/1 还有 https://video.twimg.com/x/y.mp4",
        )
        assertEquals(1, links.size)
        assertEquals("status", links[0].kind)
    }

    @Test fun rejectsNonTwimgOrNonMp4DirectLinks() {
        // 非 twimg 主机：Yuki Vault 是 X 媒体保存器，不做通用下载
        assertTrue(LinkParser.extract("https://example.com/a/b.mp4").isEmpty())
        assertTrue(LinkParser.extract("https://evil-twimg.com/a/b.mp4").isEmpty())
        // twimg 但不是 mp4
        assertTrue(LinkParser.extract("https://video.twimg.com/a/b.jpg").isEmpty())
        // 非 https
        assertTrue(LinkParser.extract("http://video.twimg.com/a/b.mp4").isEmpty())

        assertFalse(LinkParser.isAcceptedMediaUrl("https://example.com/a/b.mp4"))
        assertFalse(LinkParser.isAcceptedMediaUrl("https://evil-twimg.com/a/b.mp4"))
        assertFalse(LinkParser.isAcceptedMediaUrl("https://video.twimg.com/a/b.jpg"))
        assertFalse(LinkParser.isAcceptedMediaUrl("http://video.twimg.com/a/b.mp4"))
    }

    @Test fun detectsHlsPlaylistLink() {
        assertTrue(LinkParser.hasHlsLink("https://video.twimg.com/ext_tw_video/1/pu/pl/abc.m3u8?tag=12"))
        assertFalse(LinkParser.hasHlsLink("https://video.twimg.com/a/b.mp4"))
        // HLS 不是可接受的媒体直链
        assertTrue(LinkParser.extract("https://video.twimg.com/ext_tw_video/1/pu/pl/abc.m3u8").isEmpty())
    }
    @Test fun recognizesDouyinVideoLink() {
        val links = LinkParser.extract("看看 https://www.douyin.com/video/7324602766213598501 这个")
        assertEquals(1, links.size)
        assertEquals("douyin", links[0].platform)
        assertEquals("status", links[0].kind)
        assertEquals("7324602766213598501", links[0].id)
    }

    @Test fun recognizesDouyinShareAndModalForms() {
        val share = LinkParser.extract("https://www.iesdouyin.com/share/video/7324602766213598501/")
        assertEquals(1, share.size)
        assertEquals("douyin", share[0].platform)
        assertEquals("7324602766213598501", share[0].id)

        val modal = LinkParser.extract("https://www.douyin.com/jingxuan?modal_id=7324602766213598501")
        assertEquals(1, modal.size)
        assertEquals("7324602766213598501", modal[0].id)
    }

    @Test fun modalIdIgnoredWithoutDouyinHost() {
        // 无关页面里的 modal_id 不该被当成作品号
        assertTrue(LinkParser.extract("https://example.com/page?modal_id=7324602766213598501").isEmpty())
    }

    @Test fun recognizesDouyinShortLink() {
        val links = LinkParser.extract("复制打开抖音 https://v.douyin.com/iDREY6rq/ 看看")
        assertEquals(1, links.size)
        assertEquals("short", links[0].kind)
        assertEquals("douyin", links[0].platform)
    }

    @Test fun recognizesBilibiliBvAndAvWithPage() {
        val bv = LinkParser.extract("https://www.bilibili.com/video/BV1bK411W797?p=2")
        assertEquals(1, bv.size)
        assertEquals("bilibili", bv[0].platform)
        assertEquals("BV1bK411W797", bv[0].id)
        assertEquals(2, bv[0].originalIndex)

        val av = LinkParser.extract("https://www.bilibili.com/video/av8903802")
        assertEquals(1, av.size)
        assertEquals("av8903802", av[0].id)
        assertNull(av[0].originalIndex)
    }

    @Test fun recognizesBilibiliShortLink() {
        val links = LinkParser.extract("https://b23.tv/AbCdEf12")
        assertEquals(1, links.size)
        assertEquals("short", links[0].kind)
        assertEquals("bilibili", links[0].platform)
    }

    @Test fun xLinkStillWinsOverOtherPlatforms() {
        val links = LinkParser.extract("https://x.com/a/status/12345 和 https://www.douyin.com/video/7324602766213598501")
        assertEquals(1, links.size)
        assertEquals("x", links[0].platform)
    }

    @Test fun reparseResolvedRejectsPlatformMismatch() {
        // 抖音短链跳到无关页面时必须拒绝，不能当成作品
        assertNull(LinkParser.reparseResolved("https://www.douyin.com/", "douyin"))
        assertNull(LinkParser.reparseResolved("https://x.com/a/status/12345", "douyin"))
        val ok = LinkParser.reparseResolved("https://www.douyin.com/video/7324602766213598501", "douyin")
        assertEquals("7324602766213598501", ok?.id)
    }
}
