package com.yuki.vault.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SyndicationTest {
    private val sample = """
    {
      "__typename": "Tweet",
      "id_str": "2013626968386765291",
      "text": "sample tweet with mixed media",
      "user": {"screen_name": "Remotion", "name": "Remotion"},
      "mediaDetails": [
        {"type": "photo", "original_info": {"width": 1080, "height": 700}},
        {"type": "video", "original_info": {"width": 1080, "height": 700},
         "video_info": {"duration_millis": 8042, "variants": [
           {"content_type": "application/x-mpegURL", "url": "https://video.twimg.com/a.m3u8"},
           {"bitrate": 256000, "content_type": "video/mp4", "url": "https://video.twimg.com/low.mp4"},
           {"bitrate": 2176000, "content_type": "video/mp4", "url": "https://video.twimg.com/high.mp4"},
           {"bitrate": 832000, "content_type": "video/mp4", "url": "https://video.twimg.com/mid.mp4"}
         ]}},
        {"type": "animated_gif", "original_info": {"width": 480, "height": 270},
         "video_info": {"duration_millis": 1500, "variants": [
           {"bitrate": 0, "content_type": "video/mp4", "url": "https://video.twimg.com/gif.mp4"}
         ]}}
      ]
    }
    """.trimIndent()

    @Test fun tokenMatchesKnownPublicAlgorithm() {
        // 期望值由 Node（V8）的 `((Number(id)/1e15)*Math.PI).toString(36).replace(/(0+|\.)/g,'')` 生成。
        // 旧断言 "4vpzueygh3tj8fb" 是错的（V8 真值是 "4vpzueygh3u"），正是它掩盖了 token 算法的 bug。
        val vectors = listOf(
            "2013626968386765291" to "4vpzueygh3u",
            "2132932456521049052" to "564sz73efni",
            "2132794618437833139" to "564ddzlf5ax",
            "2133088101052653628" to "565akwk4c5k",
            "20" to "6dq1a2xwd93",
            "1" to "bhi2ay3f28n",
            "1234567890123456789" to "2zqic77uqyk",
        )
        for ((id, expected) in vectors) {
            assertEquals("token($id)", expected, SyndicationParser.token(id))
        }
    }

    @Test fun tokenNeverContainsZeroOrDot() {
        for (id in listOf("1", "20", "2013626968386765291", "2132932456521049052", "999999999999999999")) {
            val t = SyndicationParser.token(id)
            assertFalse("token($id) 不应含 0：$t", t.contains('0'))
            assertFalse("token($id) 不应含 .：$t", t.contains('.'))
            assertTrue("token($id) 不应为空", t.isNotEmpty())
        }
    }

    @Test fun tokenRejectsNonNumericId() {
        assertEquals("", SyndicationParser.token("abc"))
        assertEquals("", SyndicationParser.token(""))
    }

    @Test fun parsesMediaVariantsAndSelectsLargestDirectMp4() {
        val res = SyndicationParser.parse("2013626968386765291", sample)
        assertTrue(res is ParseResult.Ok)
        val tweet = (res as ParseResult.Ok).tweet
        assertEquals("Remotion", tweet.author)
        assertEquals(3, tweet.media.size)
        val video = tweet.media[1]
        assertEquals(2, video.originalIndex)
        assertEquals(3, video.mp4Variants.size) // HLS 不计入
        assertEquals("https://video.twimg.com/high.mp4", video.bestMp4?.url)
        assertEquals(8042L, video.durationMs)
        assertFalse(tweet.media[0].isVideo)
        assertTrue(tweet.media[2].isAnimatedGifType)
    }

    @Test fun selectionHonorsOriginalIndexAndRejectsPhoto() {
        val tweet = (SyndicationParser.parse("1", sample) as ParseResult.Ok).tweet
        val selected = SyndicationParser.select(tweet, 2)
        assertTrue(selected is MediaSelection.Selected)
        assertEquals(2, (selected as MediaSelection.Selected).media.originalIndex)

        val photo = SyndicationParser.select(tweet, 1)
        assertTrue(photo is MediaSelection.Failed)
        assertEquals("blocked", (photo as MediaSelection.Failed).status)

        val missing = SyndicationParser.select(tweet, 9)
        assertTrue(missing is MediaSelection.Failed)
        assertEquals("error", (missing as MediaSelection.Failed).status)
    }

    @Test fun multipleVideosWithoutIndexNeedConfirmation() {
        val tweet = (SyndicationParser.parse("1", sample) as ParseResult.Ok).tweet
        val sel = SyndicationParser.select(tweet, null)
        assertTrue(sel is MediaSelection.NeedConfirmation)
        assertEquals(listOf(2, 3), (sel as MediaSelection.NeedConfirmation).candidates.map { it.originalIndex })
    }

    @Test fun singleVideoWithoutIndexIsSelectedDirectly() {
        val json = """
        {"__typename":"Tweet","id_str":"1","text":"x","user":{"screen_name":"a","name":"A"},
         "mediaDetails":[{"type":"photo"},{"type":"animated_gif","video_info":{"duration_millis":2000,"variants":[
           {"content_type":"video/mp4","url":"https://video.twimg.com/only.mp4"}]}}]}
        """.trimIndent()
        val tweet = (SyndicationParser.parse("1", json) as ParseResult.Ok).tweet
        val sel = SyndicationParser.select(tweet, null)
        assertTrue(sel is MediaSelection.Selected)
        assertEquals(2, (sel as MediaSelection.Selected).media.originalIndex)
    }

    @Test fun tombstoneAndNoMediaBecomeUnavailable() {
        val tomb = SyndicationParser.parse("1", """{"__typename":"TweetTombstone"}""")
        assertTrue(tomb is ParseResult.Unavailable)
        val noMedia = SyndicationParser.parse(
            "1",
            """{"__typename":"Tweet","id_str":"1","text":"just text","user":{"screen_name":"a"}}""",
        )
        assertNotNull(noMedia)
        assertTrue(noMedia is ParseResult.Unavailable)
        assertEquals("no_media", (noMedia as ParseResult.Unavailable).reason)
    }

    @Test fun photoLabelledGifUsesTopLevelVideoWhenAvailable() {
        val json = """
        {"__typename":"Tweet","id_str":"1","text":"gif mislabeled","user":{"screen_name":"a","name":"A"},
         "mediaDetails":[{"type":"photo","original_info":{"width":480,"height":480}}],
         "video":{"durationMs":2600,"variants":[
           {"type":"application/x-mpegURL","src":"https://video.twimg.com/a.m3u8"},
           {"type":"video/mp4","src":"https://video.twimg.com/a.mp4"}]}}
        """.trimIndent()
        val tweet = (SyndicationParser.parse("1", json) as ParseResult.Ok).tweet
        assertTrue(tweet.media[0].isVideo)
        assertEquals("https://video.twimg.com/a.mp4", tweet.media[0].bestMp4?.url)
        assertEquals(2600L, tweet.media[0].durationMs)
        val sel = SyndicationParser.select(tweet, null)
        assertTrue(sel is MediaSelection.Selected)
    }

    @Test fun fxTwitterFallbackParsesGifAndVideoVariants() {
        val json = """
        {"code":200,"message":"OK","tweet":{"id":"9","text":"fallback gif","author":{"screen_name":"tester","name":"Tester"},
         "media":{"all":[
           {"type":"gif","width":480,"height":270,"duration":2.4,"variants":[
             {"url":"https://video.twimg.com/g.m3u8","content_type":"application/x-mpegURL","bitrate":0},
             {"url":"https://video.twimg.com/g.mp4?tag=21","content_type":"video/mp4","bitrate":832000}]},
           {"type":"photo","width":10,"height":10}
         ]}}}
        """.trimIndent()
        val res = FxTwitterParser.parse("9", json)
        assertTrue(res is ParseResult.Ok)
        val tweet = (res as ParseResult.Ok).tweet
        assertEquals("tester", tweet.author)
        assertEquals(2, tweet.media.size)
        assertEquals("animated_gif", tweet.media[0].type)
        assertEquals(2400L, tweet.media[0].durationMs)
        assertTrue(tweet.media[0].mp4Variants.size == 1)
        assertEquals("https://video.twimg.com/g.mp4?tag=21", tweet.media[0].bestMp4?.url)
        val sel = SyndicationParser.select(tweet, null)
        assertTrue(sel is MediaSelection.Selected)
        assertEquals(1, (sel as MediaSelection.Selected).media.originalIndex)
        val missing = FxTwitterParser.parse("9", """{"code":404,"message":"NOT_FOUND"}""")
        assertTrue(missing is ParseResult.Unavailable)
    }

    @Test fun topLevelVideoFallbackSupportsGifPayload() {
        val json = """
        {"__typename":"Tweet","id_str":"1","text":"gif","user":{"screen_name":"a","name":"A"},
         "video":{"durationMs":3200,"variants":[
           {"type":"application/x-mpegURL","src":"https://video.twimg.com/x.m3u8"},
           {"type":"video/mp4","src":"https://video.twimg.com/x.mp4"}]}}
        """.trimIndent()
        val tweet = (SyndicationParser.parse("1", json) as ParseResult.Ok).tweet
        assertEquals(1, tweet.media.size)
        assertEquals("animated_gif", tweet.media[0].type)
        assertEquals("https://video.twimg.com/x.mp4", tweet.media[0].bestMp4?.url)
    }
}
