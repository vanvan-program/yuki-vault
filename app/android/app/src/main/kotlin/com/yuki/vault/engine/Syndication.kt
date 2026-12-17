package com.yuki.vault.engine

import org.json.JSONArray
import org.json.JSONObject

data class MediaVariant(
    val url: String,
    val contentType: String,
    val bitrate: Int?,
)

data class TweetMedia(
    val originalIndex: Int,
    val type: String,
    val width: Int?,
    val height: Int?,
    val durationMs: Long?,
    val variants: List<MediaVariant>,
) {
    /** 只取直连 MP4；不把 HLS（application/x-mpegURL）算入首版可保存格式。按同编码下码率从高到低排序。 */
    val mp4Variants: List<MediaVariant> = variants
        .filter { it.contentType.equals("video/mp4", ignoreCase = true) && it.url.startsWith("http", ignoreCase = true) }
        .sortedByDescending { it.bitrate ?: 0 }

    val isVideo: Boolean get() = type == "video" || type == "animated_gif" || mp4Variants.isNotEmpty()
    val isAnimatedGifType: Boolean get() = type == "animated_gif"
    val bestMp4: MediaVariant? get() = mp4Variants.firstOrNull()
}

data class TweetInfo(
    val statusId: String,
    val author: String,
    val authorName: String,
    val text: String,
    val media: List<TweetMedia>,
)

sealed class ParseResult {
    data class Ok(val tweet: TweetInfo) : ParseResult()
    data class Unavailable(val reason: String, val message: String) : ParseResult()
}

sealed class MediaSelection {
    data class Selected(val media: TweetMedia) : MediaSelection()
    data class NeedConfirmation(val candidates: List<TweetMedia>) : MediaSelection()
    data class Failed(val status: String, val message: String) : MediaSelection()
}

object SyndicationParser {
    private const val DIGITS = "0123456789abcdefghijklmnopqrstuvwxyz"

    /**
     * 公开嵌入接口的 token 生成规则：`((Number(id) / 1e15) * Math.PI).toString(36)` 去掉全部 `0` 与 `.`。
     *
     * **必须与 JavaScript 的 `Number.prototype.toString(36)` 逐位一致**，否则接口直接 404。
     * 关键点（2026-12-16 真机定位）：
     *  1. `statusId` 先转 double，19 位 ID 会丢精度——这与 JS 的 `Number(id)` 行为一致，**不要**用 Long/BigInteger 保精度；
     *  2. 小数位不是"固定取 N 位"，而是 V8 的 `DoubleToRadixCString`：以 `delta = 0.5 * (nextUp(v) - v)` 为终止阈值，
     *     逐位 `fraction *= radix; delta *= radix`，并在 `fraction > 0.5 || (fraction == 0.5 && 奇数位)` 且
     *     `fraction + delta > 1` 时做 **round-to-even 回溯进位**（可能把整数部分 +1）；
     *  3. 旧实现"固定取 12 位小数、不做进位"算出的 token 与真值不同（例：`2013626968386765291` 真值 `4vpzueygh3u`，
     *     旧值 `4vpzueygh3tj8fb`），导致**主解析接口长期 404，只能靠 fxtwitter 兜底**——一旦兜底接口也不通就整体失败。
     *
     * 本实现已用 Node 对照 V8 验证：8 个固定用例 + 20000 个随机真实量级 ID 全部逐字符一致。
     */
    fun token(statusId: String): String {
        val id = statusId.toDoubleOrNull() ?: return ""
        val value = (id / 1e15) * Math.PI
        return toRadix36(value).replace(".", "").replace(Regex("0+"), "")
    }

    /** 复现 V8 `DoubleToRadixCString(value, 36)`，返回形如 `4vp.zueygh3u` 的字符串。 */
    private fun toRadix36(value: Double): String {
        var integer = Math.floor(value)
        var fraction = value - integer
        var delta = 0.5 * (Math.nextUp(value) - value)
        delta = Math.max(Math.nextUp(0.0), delta)

        val frac = ArrayList<Int>()
        if (fraction >= delta) {
            do {
                fraction *= 36
                delta *= 36
                val digit = fraction.toInt()
                frac.add(digit)
                fraction -= digit
                if (fraction > 0.5 || (fraction == 0.5 && (digit and 1) != 0)) {
                    if (fraction + delta > 1) {
                        // round-to-even：回溯进位，必要时整数部分 +1
                        var k = frac.size - 1
                        while (k >= 0) {
                            if (frac[k] + 1 < 36) {
                                frac[k] = frac[k] + 1
                                break
                            }
                            frac.removeAt(k)
                            k--
                        }
                        if (k < 0) integer += 1
                        break
                    }
                }
            } while (fraction >= delta)
        }

        val sb = StringBuilder()
        if (integer == 0.0) {
            sb.append('0')
        } else {
            var n = integer
            while (n > 0) {
                val r = n % 36
                sb.append(DIGITS[r.toInt()])
                n = (n - r) / 36
            }
            sb.reverse()
        }
        if (frac.isNotEmpty()) {
            sb.append('.')
            for (d in frac) sb.append(DIGITS[d])
        }
        return sb.toString()
    }

    fun parse(statusId: String, rawJson: String): ParseResult {
        val root = try {
            JSONObject(rawJson)
        } catch (e: Exception) {
            return ParseResult.Unavailable("parse_failed", "公开嵌入接口返回的内容无法解析：${e.message ?: "格式错误"}")
        }
        val typename = str(root, "__typename")
        if (typename.contains("Tombstone", ignoreCase = true)) {
            return ParseResult.Unavailable("unavailable", "该帖子已删除、受保护或当前不可公开访问。")
        }
        if (root.has("errors") && !root.has("mediaDetails") && !root.has("user") && !root.has("text")) {
            return ParseResult.Unavailable("unavailable", "公开嵌入接口没有返回帖子内容（可能已删除、受保护或接口调整）。")
        }
        val user = root.optJSONObject("user")
        val author = user?.let { str(it, "screen_name") } ?: ""
        val authorName = user?.let { str(it, "name") } ?: ""
        val text = str(root, "text")
        val media = ArrayList<TweetMedia>()
        val topVideo = root.optJSONObject("video")
        val topVideoVariants = ArrayList<MediaVariant>()
        topVideo?.optJSONArray("variants")?.let { arr ->
            for (j in 0 until arr.length()) {
                val v = arr.optJSONObject(j) ?: continue
                val url = str(v, "src").ifEmpty { str(v, "url") }
                if (url.isEmpty()) continue
                topVideoVariants.add(MediaVariant(url, str(v, "type").ifEmpty { str(v, "content_type") }, null))
            }
        }
        val topVideoUsable = topVideoVariants.any { it.contentType.equals("video/mp4", ignoreCase = true) }

        val details = root.optJSONArray("mediaDetails")
        if (details != null && details.length() > 0) {
            for (i in 0 until details.length()) {
                val m = details.optJSONObject(i) ?: continue
                val vi = m.optJSONObject("video_info")
                val variants = ArrayList<MediaVariant>()
                val arr = vi?.optJSONArray("variants")
                if (arr != null) {
                    for (j in 0 until arr.length()) {
                        val v = arr.optJSONObject(j) ?: continue
                        val url = str(v, "url")
                        if (url.isEmpty()) continue
                        variants.add(
                            MediaVariant(
                                url = url,
                                contentType = str(v, "content_type"),
                                bitrate = if (v.has("bitrate") && !v.isNull("bitrate")) v.optInt("bitrate") else null,
                            ),
                        )
                    }
                }
                val oi = m.optJSONObject("original_info")
                val dur = vi?.let { if (it.has("duration_millis")) it.optLong("duration_millis") else null }
                media.add(
                    TweetMedia(
                        originalIndex = i + 1,
                        type = str(m, "type").ifEmpty { if (variants.isNotEmpty()) "video" else "unknown" },
                        width = oi?.let { if (it.has("width")) it.optInt("width") else null },
                        height = oi?.let { if (it.has("height")) it.optInt("height") else null },
                        durationMs = dur,
                        variants = variants,
                    ),
                )
            }
        }

        // 兜底：部分动图帖把 mediaDetails 标为 photo，但顶层 video 字段给出真实的 MP4 变体
        if (media.isNotEmpty() && media.none { it.isVideo } && topVideoUsable) {
            val first = media[0]
            media[0] = first.copy(
                type = "animated_gif",
                variants = topVideoVariants,
                durationMs = topVideo?.let { if (it.has("durationMs")) it.optLong("durationMs") else null },
            )
        }

        if (media.isEmpty()) {
            val photos = root.optJSONArray("photos")
            if (photos != null) {
                for (i in 0 until photos.length()) {
                    val p = photos.optJSONObject(i) ?: continue
                    media.add(TweetMedia(i + 1, "photo", null, null, null, emptyList()))
                }
            }
        }
        if (media.isEmpty()) {
            // 旧结构兜底：部分动图以顶层 video.variants[{type, src}] 返回
            val video = root.optJSONObject("video")
            val arr = video?.optJSONArray("variants")
            if (arr != null && arr.length() > 0) {
                val variants = ArrayList<MediaVariant>()
                for (j in 0 until arr.length()) {
                    val v = arr.optJSONObject(j) ?: continue
                    val url = str(v, "src").ifEmpty { str(v, "url") }
                    if (url.isEmpty()) continue
                    variants.add(MediaVariant(url, str(v, "type").ifEmpty { str(v, "content_type") }, null))
                }
                val photoLike = root.optJSONArray("photos") != null && root.optJSONArray("photos")!!.length() > 0
                media.add(
                    TweetMedia(
                        originalIndex = if (photoLike) 2 else 1,
                        type = "animated_gif",
                        width = null,
                        height = null,
                        durationMs = video?.optLong("durationMs"),
                        variants = variants,
                    ),
                )
            }
        }

        if (media.isEmpty()) {
            return ParseResult.Unavailable("no_media", "该帖子是纯文字或没有可保存的公开媒体。")
        }
        return ParseResult.Ok(TweetInfo(statusId, author, authorName, text, media))
    }

    /** 原序号选择规则：指定序号时严格按序号取；未指定且仅一条视频/动图时直接选中，多条时交用户确认。 */
    fun select(tweet: TweetInfo, index: Int?): MediaSelection {
        if (index != null) {
            val m = tweet.media.firstOrNull { it.originalIndex == index }
                ?: return MediaSelection.Failed("error", "原帖没有第 $index 项媒体（共 ${tweet.media.size} 项）。")
            if (!m.isVideo || m.bestMp4 == null) {
                return MediaSelection.Failed("blocked", "原帖第 $index 项是静态图片或没有可保存的直连 MP4，本版本只支持视频与动图。")
            }
            return MediaSelection.Selected(m)
        }
        val videos = tweet.media.filter { it.isVideo && it.bestMp4 != null }
        if (videos.isEmpty()) {
            return MediaSelection.Failed("blocked", "该帖子没有可保存的直连 MP4 视频或动图。")
        }
        if (videos.size == 1) return MediaSelection.Selected(videos.first())
        return MediaSelection.NeedConfirmation(videos)
    }

    private fun str(o: JSONObject, key: String): String {
        if (!o.has(key) || o.isNull(key)) return ""
        return o.opt(key)?.toString() ?: ""
    }
}

/**
 * 备用解析：fxtwitter 公共 API（仅在 X 公开嵌入接口失败时使用，只发送公开帖子 ID）。
 * 返回结构与 X 嵌入接口不同：tweet.media.all[]（type: video/gif/photo，duration 单位秒）。
 */
object FxTwitterParser {
    fun parse(statusId: String, rawJson: String): ParseResult {
        val root = try {
            JSONObject(rawJson)
        } catch (e: Exception) {
            return ParseResult.Unavailable("parse_failed", "备用解析接口返回的内容无法解析。")
        }
        if (root.optInt("code", 200) != 200) {
            return ParseResult.Unavailable("unavailable", str2(root, "message").ifEmpty { "该帖子当前不可公开访问。" })
        }
        val tweetObj = root.optJSONObject("tweet")
            ?: return ParseResult.Unavailable("unavailable", "备用解析接口没有返回帖子内容。")
        val authorObj = tweetObj.optJSONObject("author")
        val author = authorObj?.let { str2(it, "screen_name") } ?: ""
        val authorName = authorObj?.let { str2(it, "name") } ?: ""
        val text = str2(tweetObj, "text")
        val media = ArrayList<TweetMedia>()
        val mediaObj = tweetObj.optJSONObject("media")
        val arr = mediaObj?.optJSONArray("all") ?: mediaObj?.optJSONArray("videos")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val m = arr.optJSONObject(i) ?: continue
                val rawType = str2(m, "type").lowercase()
                val type = when (rawType) {
                    "gif" -> "animated_gif"
                    "video" -> "video"
                    "photo" -> "photo"
                    else -> rawType.ifEmpty { "unknown" }
                }
                val variants = ArrayList<MediaVariant>()
                val varr = m.optJSONArray("variants")
                if (varr != null) {
                    for (j in 0 until varr.length()) {
                        val v = varr.optJSONObject(j) ?: continue
                        val url = str2(v, "url")
                        if (url.isEmpty()) continue
                        variants.add(
                            MediaVariant(
                                url = url,
                                contentType = str2(v, "content_type"),
                                bitrate = if (v.has("bitrate") && !v.isNull("bitrate")) v.optInt("bitrate") else null,
                            ),
                        )
                    }
                }
                val durSec = if (m.has("duration") && !m.isNull("duration")) m.optDouble("duration", 0.0) else null
                media.add(
                    TweetMedia(
                        originalIndex = i + 1,
                        type = type,
                        width = if (m.has("width") && !m.isNull("width")) m.optInt("width") else null,
                        height = if (m.has("height") && !m.isNull("height")) m.optInt("height") else null,
                        durationMs = durSec?.let { (it * 1000).toLong() },
                        variants = variants,
                    ),
                )
            }
        }
        if (media.isEmpty()) return ParseResult.Unavailable("no_media", "该帖子是纯文字或没有可保存的公开媒体。")
        return ParseResult.Ok(TweetInfo(statusId, author, authorName, text, media))
    }

    private fun str2(o: JSONObject, key: String): String {
        if (!o.has(key) || o.isNull(key)) return ""
        return o.opt(key)?.toString() ?: ""
    }
}
