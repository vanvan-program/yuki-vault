package com.yuki.vault.engine

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 真实样本冒烟测试：只有当环境变量给出真实页面/接口响应时才运行，否则跳过。
 * 用于验证解析器对真实平台数据的处理，不依赖网络。
 */
class RealSampleSmokeTest {
    @Test fun realDouyinPagesParse() {
        val dir = System.getenv("YUKI_VAULT_DOUYIN_DIR") ?: return
        val files = File(dir).listFiles()?.filter { it.name.endsWith(".html") }.orEmpty()
        if (files.isEmpty()) return
        for (f in files) {
            val id = f.name.removePrefix("dy_").removeSuffix(".html")
            val r = DouyinParser.parse(id, f.readText(Charsets.UTF_8))
            assertTrue("真实抖音页面应解析成功：${f.name} -> $r", r is PlatformResult.Ok)
            val item = (r as PlatformResult.Ok).item
            assertTrue("应有媒体：${f.name}", item.media.isNotEmpty())
            println("OK 抖音 ${item.author} | ${item.media.size} 项 | ${item.media.first().kind} | ${item.media.first().url.take(70)}")
        }
    }

    @Test fun realBilibiliResponsesParse() {
        val dir = System.getenv("YUKI_VAULT_BILI_DIR") ?: return
        val view = File(dir, "bv.json")
        val play = File(dir, "bp.json")
        if (!view.exists() || !play.exists()) return
        val v = BilibiliParser.parseView("BV1bK411W797", view.readText(Charsets.UTF_8))
        assertTrue("真实 view 应解析成功", v.isSuccess)
        val info = v.getOrThrow()
        println("OK B站 view | ${info.title.take(30)} | ${info.author} | ${info.pages.size} P | 封面 ${info.coverUrl.take(50)}")
        val p = BilibiliParser.parsePlay(play.readText(Charsets.UTF_8))
        assertTrue("真实 playurl 应解析成功", p.isSuccess)
        val pi = p.getOrThrow()
        println("OK B站 play | ${pi.qualityLabel} | ${pi.sizeBytes} 字节 | ${pi.durationMs} ms")
    }
}
