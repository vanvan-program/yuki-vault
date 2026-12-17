package com.yuki.vault.engine

import org.json.JSONObject

/** 一个可保存的媒体项：视频或图片。[url] 是直连地址，[ext] 是保存用的扩展名。 */
data class PlatformMedia(
    val index: Int,
    val kind: String,
    val url: String,
    val ext: String,
    val width: Int?,
    val height: Int?,
    val durationMs: Long?,
) {
    val isVideo: Boolean get() = kind == "video"
    val isImage: Boolean get() = kind == "image"
}

/** 一次解析的结果：某个作品下的一组媒体。 */
data class PlatformItem(
    val platform: String,
    val id: String,
    val author: String,
    val title: String,
    val media: List<PlatformMedia>,
)

sealed class PlatformResult {
    data class Ok(val item: PlatformItem) : PlatformResult()
    data class Unavailable(val reason: String, val message: String) : PlatformResult()
}

/**
 * 抖音解析：读取**移动端分享页**（`www.iesdouyin.com/share/video/<id>/`）里内嵌的
 * `window._ROUTER_DATA`，从 `videoInfoRes.item_list[0]` 取媒体。
 *
 * 为什么走分享页而不是开放接口：抖音的 Web 接口要 `a_bogus` / `X-Bogus` 签名且需登录 Cookie，
 * 属于绕过平台风控——本项目不做。分享页是**无需登录的公开页面**，任何人用手机浏览器都能打开。
 *
 * **关于「无水印」**（2026-12-16 实测）：`play_addr.url_list` 给的是 `playwm`（带水印端点），
 * 把 `playwm` 换成 `play` 后两个地址返回**字节完全相同**的文件；抽帧确认画面里只有作者自己的署名，
 * 平台水印已不在。因此本解析器**原样使用页面给出的地址，不做任何「去水印」改写**——
 * 创作者署名属于内容本身，不该去除。
 */
object DouyinParser {
    private const val SHARE_PAGE = "https://www.iesdouyin.com/share/video/%s/"

    /** 分享页必须用移动端 UA 才会渲染出 `_ROUTER_DATA`；桌面 UA 拿到的是空壳页。 */
    const val MOBILE_UA =
        "Mozilla/5.0 (iPhone; CPU iPhone OS 16_6 like Mac OS X) AppleWebKit/605.1.15 " +
            "(KHTML, like Gecko) Version/16.6 Mobile/15E148 Safari/604.1"

    fun shareUrl(awemeId: String): String = SHARE_PAGE.format(awemeId)

    /** 从 HTML 里取出 `window._ROUTER_DATA` 的 JSON 文本；页面结构变化时返回 null。 */
    fun extractRouterData(html: String): String? {
        val marker = "window._ROUTER_DATA"
        val at = html.indexOf(marker)
        if (at < 0) return null
        val braceStart = html.indexOf('{', at)
        if (braceStart < 0) return null
        // 逐字符配对花括号，字符串内的花括号与转义符要跳过
        var depth = 0
        var i = braceStart
        var inString = false
        var escaped = false
        while (i < html.length) {
            val c = html[i]
            if (inString) {
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inString = false
                }
            } else {
                when (c) {
                    '"' -> inString = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) return html.substring(braceStart, i + 1)
                    }
                }
            }
            i++
        }
        return null
    }

    fun parse(awemeId: String, html: String): PlatformResult {
        val raw = extractRouterData(html)
            ?: return PlatformResult.Unavailable(
                "parse_failed",
                "抖音分享页里没有找到作品数据（页面结构可能已变化，或该链接不是有效的作品页）。",
            )
        val root = try {
            JSONObject(raw)
        } catch (e: Exception) {
            return PlatformResult.Unavailable("parse_failed", "抖音分享页数据无法解析：${e.message ?: "格式错误"}")
        }
        val page = root.optJSONObject("loaderData")?.optJSONObject("video_(id)/page")
            ?: return PlatformResult.Unavailable("parse_failed", "抖音分享页数据缺少作品字段。")
        val res = page.optJSONObject("videoInfoRes")
            ?: return PlatformResult.Unavailable("parse_failed", "抖音分享页数据缺少媒体信息。")
        val items = res.optJSONArray("item_list")
        if (items == null || items.length() == 0) {
            val filter = res.optJSONArray("filter_list")
            val reason = if (filter != null && filter.length() > 0) {
                filter.optJSONObject(0)?.optString("filter_reason").orEmpty()
            } else {
                ""
            }
            return PlatformResult.Unavailable(
                "unavailable",
                when (reason) {
                    "SYSTEM_ITEM_NOT_EXIST" -> "该作品不存在或已被删除。"
                    "STATUS_ILLEGAL_VIDEO" -> "该作品因平台规则不可访问。"
                    else -> "该作品当前不可公开访问（可能已删除、设为私密，或需要登录）。"
                },
            )
        }
        val item = items.optJSONObject(0) ?: return PlatformResult.Unavailable("parse_failed", "抖音作品数据为空。")
        val author = item.optJSONObject("author")
        val authorName = author?.optString("nickname").orEmpty().ifEmpty {
            author?.optString("unique_id").orEmpty()
        }
        val desc = item.optString("desc").orEmpty()
        val media = ArrayList<PlatformMedia>()

        // 图文作品：images[] 给出每张原图
        val images = item.optJSONArray("images")
        if (images != null && images.length() > 0) {
            for (i in 0 until images.length()) {
                val img = images.optJSONObject(i) ?: continue
                val url = firstUrl(img.optJSONArray("url_list")) ?: continue
                media.add(
                    PlatformMedia(
                        index = i + 1,
                        kind = "image",
                        url = url,
                        ext = extFromUrl(url, "jpg"),
                        width = optInt(img, "width"),
                        height = optInt(img, "height"),
                        durationMs = null,
                    ),
                )
            }
        }

        // 视频作品：video.play_addr.url_list
        val video = item.optJSONObject("video")
        if (video != null) {
            val url = firstUrl(video.optJSONObject("play_addr")?.optJSONArray("url_list"))
            if (url != null && url.startsWith("http", ignoreCase = true)) {
                val durationMs = if (video.has("duration")) video.optLong("duration") else null
                media.add(
                    PlatformMedia(
                        index = media.size + 1,
                        kind = "video",
                        url = url,
                        ext = "mp4",
                        width = optInt(video, "width"),
                        height = optInt(video, "height"),
                        durationMs = durationMs?.takeIf { it > 0L },
                    ),
                )
            }
        }

        if (media.isEmpty()) {
            return PlatformResult.Unavailable("no_media", "该作品没有可保存的视频或图片。")
        }
        return PlatformResult.Ok(PlatformItem("douyin", awemeId, authorName, desc, media))
    }

    private fun firstUrl(arr: org.json.JSONArray?): String? {
        if (arr == null) return null
        for (i in 0 until arr.length()) {
            val v = arr.optString(i).orEmpty()
            if (v.startsWith("http", ignoreCase = true)) return v
        }
        return null
    }

    private fun optInt(o: JSONObject, key: String): Int? =
        if (o.has(key) && !o.isNull(key)) o.optInt(key).takeIf { it > 0 } else null

    private fun extFromUrl(url: String, fallback: String): String {
        val path = url.substringBefore('?').substringAfterLast('/')
        val ext = path.substringAfterLast('.', "").lowercase()
        return if (ext in setOf("jpg", "jpeg", "png", "webp", "heic")) ext else fallback
    }
}
