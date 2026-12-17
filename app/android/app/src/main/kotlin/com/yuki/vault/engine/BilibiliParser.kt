package com.yuki.vault.engine

import org.json.JSONObject

/**
 * B 站解析：走官方 Web 端**公开接口**。
 *
 *  1. `x/web-interface/view?bvid=` 取作品信息与分 P 的 `cid`；
 *  2. `x/player/playurl?bvid=&cid=&fnval=1&platform=html5` 取直连 MP4（`durl`）。
 *
 * 关键点（2026-12-16 实测）：
 *  - 请求必须带 `Referer: https://www.bilibili.com` 与**匿名** `buvid3`，否则接口直接 412 风控页；
 *    `buvid3` 是浏览器首次访问时随机生成的访客标识，**不是登录 Cookie**，不携带任何账号身份；
 *  - `fnval=1` 让接口返回**已合流的 MP4**（`durl`），而不是 DASH 音视频分离流——省掉合并步骤；
 *  - 未登录时最高只能拿到 720P；更高清晰度需要大会员登录，**本项目不提供登录/绕过**。
 */
object BilibiliParser {
    private const val API = "https://api.bilibili.com"

    const val REFERER = "https://www.bilibili.com"

    /** 匿名访客标识：仅用于通过风控，不含任何账号信息。 */
    fun anonymousBuvid(seed: String): String {
        val hex = sha256Hex(seed).take(32)
        return "${hex.substring(0, 8)}-${hex.substring(8, 12)}-${hex.substring(12, 16)}-${hex.substring(16, 20)}-${hex.substring(20, 32)}infoc"
    }

    fun viewUrl(id: String): String =
        if (id.startsWith("av", ignoreCase = true)) {
            "$API/x/web-interface/view?aid=${id.removePrefix("av").removePrefix("AV")}"
        } else {
            "$API/x/web-interface/view?bvid=$id"
        }

    fun playUrl(id: String, cid: Long, qn: Int = 64): String {
        val idParam = if (id.startsWith("av", ignoreCase = true)) {
            "aid=${id.removePrefix("av").removePrefix("AV")}"
        } else {
            "bvid=$id"
        }
        return "$API/x/player/playurl?$idParam&cid=$cid&qn=$qn&fnval=1&platform=html5&high_quality=1"
    }

    /** 作品信息：`cid`（分 P 列表）、标题、UP 主、封面。 */
    data class ViewInfo(
        val id: String,
        val title: String,
        val author: String,
        val coverUrl: String,
        val pages: List<Page>,
    ) {
        data class Page(val index: Int, val cid: Long, val title: String, val durationS: Long)
    }

    fun parseView(id: String, rawJson: String): Result<ViewInfo> {
        val root = try {
            JSONObject(rawJson)
        } catch (e: Exception) {
            return Result.failure(EngineException("B 站作品信息无法解析：${e.message ?: "格式错误"}"))
        }
        val code = root.optInt("code", -1)
        if (code != 0) {
            return Result.failure(EngineException(biliError(code, root.optString("message"))))
        }
        val data = root.optJSONObject("data")
            ?: return Result.failure(EngineException("B 站接口没有返回作品数据。"))
        val pagesArr = data.optJSONArray("pages")
        val pages = ArrayList<ViewInfo.Page>()
        if (pagesArr != null) {
            for (i in 0 until pagesArr.length()) {
                val p = pagesArr.optJSONObject(i) ?: continue
                val cid = p.optLong("cid", 0L)
                if (cid <= 0L) continue
                pages.add(
                    ViewInfo.Page(
                        index = p.optInt("page", i + 1),
                        cid = cid,
                        title = p.optString("part").orEmpty(),
                        durationS = p.optLong("duration", 0L),
                    ),
                )
            }
        }
        if (pages.isEmpty()) {
            return Result.failure(EngineException("B 站作品没有可播放的分 P。"))
        }
        val owner = data.optJSONObject("owner")
        // 封面是 http，统一下推到 https，避免 Android 明文流量限制
        val cover = data.optString("pic").orEmpty().replace("http://", "https://")
        return Result.success(
            ViewInfo(
                id = id,
                title = data.optString("title").orEmpty(),
                author = owner?.optString("name").orEmpty(),
                coverUrl = cover,
                pages = pages,
            ),
        )
    }

    /** 播放地址：`durl[0].url` 是已合流的直连 MP4。 */
    data class PlayInfo(val url: String, val sizeBytes: Long, val durationMs: Long, val quality: Int, val qualityLabel: String)

    fun parsePlay(rawJson: String): Result<PlayInfo> {
        val root = try {
            JSONObject(rawJson)
        } catch (e: Exception) {
            return Result.failure(EngineException("B 站播放信息无法解析：${e.message ?: "格式错误"}"))
        }
        val code = root.optInt("code", -1)
        if (code != 0) {
            return Result.failure(EngineException(biliError(code, root.optString("message"))))
        }
        val data = root.optJSONObject("data")
            ?: return Result.failure(EngineException("B 站接口没有返回播放数据。"))
        val durl = data.optJSONArray("durl")
        if (durl == null || durl.length() == 0) {
            return Result.failure(
                EngineException("B 站没有返回可直接保存的 MP4（该视频可能需要大会员、已下架，或仅提供 DASH 分离流）。"),
            )
        }
        val first = durl.optJSONObject(0) ?: return Result.failure(EngineException("B 站播放地址为空。"))
        val url = first.optString("url").orEmpty()
        if (!url.startsWith("http", ignoreCase = true)) {
            return Result.failure(EngineException("B 站播放地址无效。"))
        }
        val quality = data.optInt("quality", 0)
        val label = (data.optJSONArray("support_formats") ?: org.json.JSONArray())
            .let { arr ->
                var found = ""
                for (i in 0 until arr.length()) {
                    val f = arr.optJSONObject(i) ?: continue
                    if (f.optInt("quality") == quality) {
                        found = f.optString("new_description").orEmpty().ifEmpty { f.optString("description").orEmpty() }
                        break
                    }
                }
                found
            }
        return Result.success(
            PlayInfo(
                url = url,
                sizeBytes = first.optLong("size", 0L),
                durationMs = data.optLong("timelength", 0L),
                quality = quality,
                qualityLabel = label.ifEmpty { "${quality}P" },
            ),
        )
    }

    private fun biliError(code: Int, message: String): String = when (code) {
        -404 -> "B 站没有这个作品（可能已删除或 ID 有误）。"
        -403 -> "B 站拒绝访问（当前网络出口可能被限制）。"
        62002 -> "该作品不可见（可能已设为私密或已下架）。"
        62003 -> "该作品需要登录才能观看，本项目不提供登录。"
        -10403 -> "该作品受地区限制。"
        else -> "B 站接口返回错误 $code${if (message.isEmpty()) "" else "：$message"}"
    }

    private fun sha256Hex(text: String): String {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        return md.digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }
}
