package com.yuki.vault.engine

import android.content.Context
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.max

/**
 * Yuki Vault 的 Android 原生端侧引擎（首版）：
 * - 解析：X 公开嵌入接口（cdn.syndication.twimg.com/tweet-result），只处理公开单帖；
 * - 下载：直连 MP4 到应用缓存，不处理 HLS、不读取 Cookie、不模拟登录；
 * - GIF：系统 MediaMetadataRetriever 取帧 + 内置 GifEncoder，按三档预算策略从源视频重新编码；
 * - 保存：MediaStore 写入 Pictures/Yuki Vault（GIF）或 Movies/Yuki Vault（MP4），回读字节后公开；
 * - 历史与超限选择：SQLite + SharedPreferences 待处理任务。
 *
 * 输出 JSON 字段与桌面 Python CLI 的 `--json` 协议一致，Dart 侧复用同一解析器。
 */
class AndroidEngine(context: Context) {
    private val appContext = context.applicationContext
    private val history = HistoryStore(appContext)
    private val saver = MediaStoreSaver(appContext)
    private val pending = PendingTaskStore(appContext)
    private val gifEncoder = FrameGifEncoder()

    init {
        EngineTrace.install(appContext)
    }

    // ------------------------------------------------------------ 入口

    fun fetch(args: Map<String, Any?>): String {
        val text = str(args, "text")
        val format = if (str(args, "format") == "gif") "gif" else "mp4"
        val maxBytes = long(args, "maxBytes") ?: GifPolicy.DEFAULT_MAX_BYTES
        val index = int(args, "index")
        val authorized = bool(args, "authorized")
        EngineTrace.begin("解析保存 format=$format maxBytes=$maxBytes index=${index ?: "自动"}")
        if (!authorized) {
            return blocked(
                "needs_authorization_confirmation",
                "需要确认授权",
                "尚未确认内容为自有、已获授权或发布者允许下载。未确认前不会访问来源。",
                "勾选授权确认后再试。",
            ).toString()
        }
        if (maxBytes <= 0L) return error("GIF 上限需为正数（字节）。", "重新填写上限。").toString()

        val firstLink = LinkParser.parseSingle(text)
        if (firstLink == null) {
            if (LinkParser.hasHlsLink(text)) {
                return blocked(
                    "hls_unsupported",
                    "暂不支持 HLS 播放列表",
                    "你粘贴的是 .m3u8 分段播放列表，本版本不做 HLS 合并。",
                    "请在浏览器开发者工具的 Network 面板筛选 mp4，复制以 .mp4 结尾的那条地址。",
                ).toString()
            }
            return blocked(
                "invalid_link",
                "没有识别到可保存的链接",
                "请粘贴 X / 抖音 / B 站的公开作品链接，或 *.twimg.com 上以 .mp4 结尾的媒体直链。",
                "例如 https://x.com/user/status/1234567890、https://www.douyin.com/video/7324602766213598501、https://www.bilibili.com/video/BV1bK411W797",
            ).toString()
        }

        // 媒体直链：跳过帖子解析，直接下载（来源必须是 *.twimg.com 的 MP4）
        if (firstLink.kind == "media") {
            return fetchDirectMedia(firstLink.raw, format, maxBytes)
        }

        val link = if (firstLink.kind == "short") {
            val resolved = runCatching { resolveShort(firstLink.raw) }.getOrNull()
            val parsed = resolved?.let { LinkParser.reparseResolved(it, firstLink.platform) }
            if (parsed == null) {
                val where = when (firstLink.platform) {
                    "douyin" -> "抖音"
                    "bilibili" -> "B 站"
                    else -> "X"
                }
                return blocked("short_link_failed", "短链无法展开", "$where 短链没有跳转到可识别的作品页，或网络不可用。", "请改用完整的作品链接。").toString()
            }
            parsed
        } else {
            firstLink
        }

        // 抖音 / B 站走各自的解析通路
        when (link.platform) {
            "douyin" -> return fetchDouyin(link.id, format, maxBytes)
            "bilibili" -> return fetchBilibili(link.id, link.originalIndex, format, maxBytes)
        }
        val statusId = link.id

        // 下载前先查历史（仅当已知道具体序号时）
        if (link.originalIndex != null) {
            reuseIfPossible(statusId, link.originalIndex, format, maxBytes)?.let { return it.toString() }
        }

        val tweet = when (val resolved = resolveTweet(statusId)) {
            is TweetResolution.Blocked -> return blocked(resolved.reason, resolved.title, resolved.message, resolved.next).toString()
            is TweetResolution.Ok -> resolved.tweet
        }
        val selection = SyndicationParser.select(tweet, link.originalIndex)
        val media: TweetMedia
        when (selection) {
            is MediaSelection.Failed -> {
                return if (selection.status == "blocked") {
                    blocked("unavailable", "无法保存所选项", selection.message, "换一条包含视频/动图的公开帖子，或指定正确的原帖序号。").toString()
                } else {
                    error(selection.message, "检查原帖序号或留空自动选择。").toString()
                }
            }
            is MediaSelection.NeedConfirmation -> {
                return needsConfirmation(tweet, selection.candidates).toString()
            }
            is MediaSelection.Selected -> media = selection.media
        }
        val idx = media.originalIndex
        reuseIfPossible(statusId, idx, format, maxBytes)?.let { return it.toString() }
        val best = media.bestMp4
            ?: return blocked("unavailable", "没有可用的直连 MP4", "该媒体只提供 HLS 分段流或格式不受支持，首版不做 HLS 合并。", "在桌面端使用 yt-dlp 通道，或换一条提供 MP4 的帖子。").toString()
        EngineTrace.line(
            "选定媒体",
            "类型 ${media.type}，序号 $idx，来源 ${runCatching { URL(best.url).host }.getOrDefault("?")}，" +
                "时长 ${media.durationMs ?: -1L} ms",
        )

        val baseName = buildBaseName(tweet.author, statusId, idx)
        return downloadProbeAndSave(
            url = best.url,
            cacheName = "${statusId}_${idx}.mp4",
            baseName = baseName,
            format = format,
            maxBytes = maxBytes,
            statusId = statusId,
            idx = idx,
            author = tweet.author,
            mediaType = media.type,
            durationMs = media.durationMs ?: 0L,
            downloadFailureHint = "检查网络后重试；若原帖已删除或视频地址过期，请重新粘贴链接解析。",
        )
    }

    /**
     * 媒体直链保存：跳过帖子解析，直接下载 → 容器校验 → 保存或转 GIF。
     *
     * 直链只接受 `*.twimg.com` 上的 MP4（见 [LinkParser.isAcceptedMediaUrl]）。
     * 正当来源是**用户自己在浏览器（已登录）里能看到该内容**时从开发者工具复制的媒体地址——
     * 帖子被删或被限制时，媒体文件本身可能仍在 CDN 上；这不绕过任何访问控制。
     */
    private fun fetchDirectMedia(url: String, format: String, maxBytes: Long): String {
        val clean = url.trim()
        if (!LinkParser.isAcceptedMediaUrl(clean)) {
            return blocked(
                "invalid_media_url",
                "不是可接受的媒体直链",
                "只接受 https 的 *.twimg.com 地址，且路径需以 .mp4 结尾。",
                "在浏览器开发者工具的 Network 面板筛选 mp4，复制以 .mp4 结尾的那条地址。",
            ).toString()
        }
        val host = runCatching { URL(clean).host }.getOrDefault("?")
        EngineTrace.line("直链", "来源 $host，format=$format（跳过帖子解析）")
        val hash = sha256Hex(clean).take(16)
        return downloadProbeAndSave(
            url = clean,
            cacheName = "direct_$hash.mp4",
            baseName = "yukivault_direct_$hash",
            format = format,
            maxBytes = maxBytes,
            statusId = "",
            idx = 0,
            author = "direct",
            mediaType = "video",
            durationMs = 0L,
            downloadFailureHint = "确认这条直链在浏览器里仍能直接打开（地址可能已过期）；若已过期，请回到原帖重新复制。",
        )
    }

    // ------------------------------------------------------------ 抖音 / B 站

    /**
     * 抖音：读取无需登录的移动端分享页，取视频或图集。
     *
     * 不做「去水印」改写：实测 `playwm` 与 `play` 返回字节完全相同的文件，画面里只有作者自己的署名，
     * 平台水印已不在——创作者署名属于内容本身，不该去除。
     */
    private fun fetchDouyin(awemeId: String, format: String, maxBytes: Long): String {
        EngineTrace.line("抖音", "作品 $awemeId，请求分享页")
        val page = try {
            httpGet(DouyinParser.shareUrl(awemeId), userAgent = DouyinParser.MOBILE_UA)
        } catch (e: Exception) {
            EngineTrace.fail("抖音", e)
            return error("无法连接抖音：${netError(e)}", "检查网络后重试。").toString()
        }
        EngineTrace.line("抖音", "分享页 HTTP ${page.code}（${page.body.length} 字节）")
        if (page.code != 200) {
            return blocked(
                "unavailable",
                "抖音作品不可访问",
                "抖音分享页返回 HTTP ${page.code}（可能触发风控或作品已被删除）。",
                "稍后重试，或确认链接来自公开作品。",
            ).toString()
        }
        val item = when (val parsed = DouyinParser.parse(awemeId, page.body)) {
            is PlatformResult.Unavailable -> {
                EngineTrace.line("抖音", "判定不可用：${parsed.reason}｜${parsed.message}")
                return blocked(parsed.reason, "无法保存该抖音作品", parsed.message, "确认作品为公开可见，或换一条作品。").toString()
            }
            is PlatformResult.Ok -> parsed.item
        }
        EngineTrace.line("抖音", "解析成功：作者 ${item.author}，媒体 ${item.media.size} 项")
        val images = item.media.filter { it.isImage }
        if (images.isNotEmpty()) {
            return savePlatformImages(item, images, maxBytes)
        }
        val video = item.media.firstOrNull { it.isVideo }
            ?: return blocked("no_media", "没有可保存的媒体", "该抖音作品没有视频或图片。", "换一条作品。").toString()
        return downloadProbeAndSave(
            url = video.url,
            cacheName = "dy_${awemeId}_${video.index}.mp4",
            baseName = platformBaseName("dy", item.author, awemeId, video.index),
            format = format,
            maxBytes = maxBytes,
            statusId = "dy_$awemeId",
            idx = video.index,
            author = item.author,
            mediaType = "video",
            durationMs = video.durationMs ?: 0L,
            downloadFailureHint = "抖音视频地址有时效；若已过期，请回到作品页重新复制链接。",
        )
    }

    /** B 站：view 接口取 cid，playurl 接口取已合流的直连 MP4。 */
    private fun fetchBilibili(id: String, page: Int?, format: String, maxBytes: Long): String {
        val headers = mapOf(
            "Referer" to BilibiliParser.REFERER,
            "Cookie" to "buvid3=${BilibiliParser.anonymousBuvid(id)}",
        )
        EngineTrace.line("B站", "作品 $id，请求 view 接口")
        val viewRaw = try {
            httpGet(BilibiliParser.viewUrl(id), headers)
        } catch (e: Exception) {
            EngineTrace.fail("B站", e)
            return error("无法连接 B 站：${netError(e)}", "检查网络后重试。").toString()
        }
        EngineTrace.line("B站", "view HTTP ${viewRaw.code}（${viewRaw.body.length} 字节）")
        if (viewRaw.code == 412) {
            return blocked("rate_limited", "B 站触发风控", "B 站接口返回 412（当前网络出口请求过于频繁）。", "等待几分钟后重试。").toString()
        }
        if (viewRaw.code != 200) {
            return blocked("unavailable", "B 站作品不可访问", "B 站接口返回 HTTP ${viewRaw.code}。", "稍后重试，或确认链接来自公开视频。").toString()
        }
        val view = BilibiliParser.parseView(id, viewRaw.body).getOrElse {
            EngineTrace.fail("B站", it as Exception)
            return blocked("unavailable", "无法保存该 B 站视频", it.message ?: "解析失败", "确认视频为公开可见，或换一条视频。").toString()
        }
        val target = if (page != null) {
            view.pages.firstOrNull { it.index == page }
                ?: return blocked("error", "没有该分 P", "该视频没有第 $page P（共 ${view.pages.size} P）。", "检查链接里的 p= 参数，或留空自动选择。").toString()
        } else {
            view.pages.first()
        }
        EngineTrace.line("B站", "选定分 P ${target.index}（cid ${target.cid}），共 ${view.pages.size} P")
        val playRaw = try {
            httpGet(BilibiliParser.playUrl(id, target.cid), headers)
        } catch (e: Exception) {
            EngineTrace.fail("B站", e)
            return error("无法获取 B 站播放地址：${netError(e)}", "检查网络后重试。").toString()
        }
        EngineTrace.line("B站", "playurl HTTP ${playRaw.code}（${playRaw.body.length} 字节）")
        val play = BilibiliParser.parsePlay(playRaw.body).getOrElse {
            EngineTrace.fail("B站", it as Exception)
            return blocked("unavailable", "无法保存该 B 站视频", it.message ?: "解析失败", "该视频可能需要大会员或已下架；本项目不提供登录。").toString()
        }
        EngineTrace.line("B站", "播放地址 ${play.qualityLabel}，${play.sizeBytes} 字节，时长 ${play.durationMs} ms")
        return downloadProbeAndSave(
            url = play.url,
            cacheName = "bili_${target.cid}.mp4",
            baseName = platformBaseName("bili", view.author, id, target.index),
            format = format,
            maxBytes = maxBytes,
            statusId = "bili_$id",
            idx = target.index,
            author = view.author,
            mediaType = "video",
            durationMs = play.durationMs,
            downloadFailureHint = "B 站视频地址有时效且需要 Referer；若失败，请回到视频页重新复制链接。",
            downloadHeaders = headers,
        )
    }

    /** 保存图集：逐张下载原图到 Pictures/Yuki Vault。 */
    private fun savePlatformImages(item: PlatformItem, images: List<PlatformMedia>, maxBytes: Long): String {
        val dir = File(appContext.cacheDir, "yuki_vault/images").apply { mkdirs() }
        val saved = JSONArray()
        var total = 0L
        for (img in images) {
            val hash = sha256Hex(img.url).take(12)
            val tmp = File(dir, "img_$hash.${img.ext}")
            try {
                download(img.url, tmp)
                EngineTrace.line("图片", "第 ${img.index} 张下载完成：${tmp.length()} 字节")
            } catch (e: Exception) {
                EngineTrace.fail("图片", e)
                return error("第 ${img.index} 张图片下载失败：${netError(e)}", "检查网络后重试。").toString()
            }
            if (tmp.length() <= 0L) {
                tmp.delete()
                return error("第 ${img.index} 张图片下载结果为空。", "检查网络后重试。").toString()
            }
            val mime = when (img.ext) {
                "png" -> "image/png"
                "webp" -> "image/webp"
                "heic" -> "image/heic"
                else -> "image/jpeg"
            }
            val baseName = platformBaseName(item.platform, item.author, item.id, img.index)
            val out = saver.saveFile(tmp, "$baseName.${img.ext}", mime, isGif = true)
            if (!saver.exists(out.uri)) {
                tmp.delete()
                return error("第 ${img.index} 张图片写入相册后回读失败。", "检查存储空间后重试。").toString()
            }
            history.insert(
                statusId = "${item.platform}_${item.id}",
                originalIndex = img.index,
                fmt = img.ext,
                quality = "original",
                targetMaxBytes = maxBytes,
                sizeBytes = out.sizeBytes,
                filePath = out.uri,
                sha256 = sha256(tmp),
                author = item.author,
                mediaType = "image",
                sourcePath = img.url,
            )
            total += out.sizeBytes
            saved.put(
                JSONObject()
                    .put("index", img.index)
                    .put("file_path", out.uri)
                    .put("size_bytes", out.sizeBytes),
            )
            tmp.delete()
        }
        EngineTrace.line("图片", "共保存 ${images.size} 张，合计 $total 字节")
        return JSONObject()
            .put("status", "ok")
            .put("message", "已保存 ${images.size} 张原图：合计 ${GifPolicy.mbText(total)} MB。")
            .put("next_step", "可在系统相册的 Pictures/Yuki Vault 中查看。")
            .put("format", "image")
            .put("file_path", saved.optJSONObject(0)?.optString("file_path").orEmpty())
            .put("size_bytes", total)
            .put("files", saved)
            .put("verification", JSONObject().put("ok", true).put("kind", "image").put("count", images.size).put("size_bytes", total).put("errors", JSONArray()))
            .toString()
    }

    private fun platformBaseName(prefix: String, author: String, id: String, index: Int): String {
        val a = author.replace(Regex("[^\\p{L}\\p{N}_]"), "").take(12).ifEmpty { "user" }
        val cleanId = id.replace(Regex("[^A-Za-z0-9]"), "").take(20)
        return "yukivault_${prefix}_${a}_${cleanId}_$index"
    }

    /** 下载（带缓存复用）→ MP4 容器校验 → 保存 MP4 或转 GIF。帖子解析与直链两条路共用。 */
    private fun downloadProbeAndSave(
        url: String,
        cacheName: String,
        baseName: String,
        format: String,
        maxBytes: Long,
        statusId: String,
        idx: Int,
        author: String,
        mediaType: String,
        durationMs: Long,
        downloadFailureHint: String,
        downloadHeaders: Map<String, String> = emptyMap(),
    ): String {
        val sourceFile = File(File(appContext.cacheDir, "yuki_vault/sources").apply { mkdirs() }, cacheName)
        var needDownload = !(sourceFile.exists() && sourceFile.length() > 0L)
        if (!needDownload && !Mp4Probe.inspect(sourceFile).isCompleteMp4) {
            // 缓存里不完整或不是 MP4（上次下载被中断/被代理拦截页替换），丢弃后重新下载
            sourceFile.delete()
            needDownload = true
        }
        if (needDownload) {
            try {
                download(url, sourceFile, downloadHeaders)
                EngineTrace.line("下载", "完成：${sourceFile.length()} 字节 → ${sourceFile.name}")
            } catch (e: Exception) {
                EngineTrace.fail("下载", e)
                return error("下载 MP4 失败：${netError(e)}", downloadFailureHint).toString()
            }
        } else {
            EngineTrace.line("下载", "复用缓存：${sourceFile.length()} 字节 → ${sourceFile.name}")
        }
        val finalProbe = Mp4Probe.inspect(sourceFile)
        EngineTrace.line("容器校验", finalProbe.summary())
        if (!finalProbe.isCompleteMp4) {
            val size = sourceFile.length()
            sourceFile.delete()
            val msg = if (finalProbe.isMp4) {
                "下载不完整：实际 $size 字节，MP4 结构至少需要 ${finalProbe.expectedBytes} 字节（${finalProbe.summary()}）。下载可能被网络中断或被代理截断。"
            } else {
                "下载到的内容不是有效 MP4（$size 字节，开头「${finalProbe.headerHex}」）。网络代理或拦截页可能替换了视频内容，或该视频已失效。"
            }
            return error(
                msg,
                "请检查手机网络/代理（可在设置页运行“网络自检”）后重试；若反复出现，请把本提示发给开发者。",
            ).toString()
        }
        return try {
            if (format == "mp4") {
                saveMp4(sourceFile, baseName, maxBytes, statusId, idx, author, mediaType, durationMs, url).toString()
            } else {
                gifFromMp4(sourceFile, baseName, maxBytes, statusId, idx, author, mediaType, url).toString()
            }
        } catch (e: Exception) {
            EngineTrace.fail("保存", e)
            error(
                "保存失败：${e.message ?: e.javaClass.simpleName}",
                "可先改存 MP4；若仍失败，请检查存储空间与相册写入权限后重试。${EngineTrace.hint()}",
            ).toString()
        }
    }

    fun convert(args: Map<String, Any?>): String {
        val path = str(args, "path").trim().trim('"')
        val format = if (str(args, "format") == "gif") "gif" else "mp4"
        val maxBytes = long(args, "maxBytes") ?: GifPolicy.DEFAULT_MAX_BYTES
        EngineTrace.begin("本机转换 format=$format maxBytes=$maxBytes path=$path")
        if (path.isEmpty()) return error("请提供本机 MP4 的路径或 content:// URI。", "选择本机视频后重试。").toString()
        if (maxBytes <= 0L) return error("GIF 上限需为正数（字节）。", "重新填写上限。").toString()
        val localFile: File = try {
            if (path.startsWith("content://")) {
                val dest = File(File(appContext.cacheDir, "yuki_vault/convert").apply { mkdirs() }, "convert_${System.currentTimeMillis()}.mp4")
                saver.copyToFile(path, dest)
                dest
            } else {
                File(path)
            }
        } catch (e: Exception) {
            return error("无法读取所选视频：${e.message ?: "权限不足"}", "重新选择文件或检查路径。").toString()
        }
        if (!localFile.exists() || localFile.length() == 0L) return error("文件不存在或为空：$path", "确认路径后重试。").toString()
        val baseName = "yukivault_local_${System.currentTimeMillis()}"
        return try {
            if (format == "gif") {
                gifFromMp4(localFile, baseName, maxBytes, "", 0, "local", "video", "").toString()
            } else {
                saveMp4(localFile, baseName, maxBytes, "", 0, "local", "video", 0L, "").toString()
            }
        } catch (e: Exception) {
            EngineTrace.fail("转换", e)
            error(
                "转换失败：${e.message ?: e.javaClass.simpleName}",
                "检查文件格式与存储空间后重试。${EngineTrace.hint()}",
            ).toString()
        }
    }

    /** 最近一次任务的完整诊断日志（设置与诊断 → 复制诊断日志）。 */
    fun diagnosticLog(): String = EngineTrace.dump()

    fun resolveTask(args: Map<String, Any?>): String {
        val taskId = int(args, "taskId") ?: return error("缺少任务编号。", "重新发起保存。").toString()
        val choice = str(args, "choice")
        val task = pending.get(taskId) ?: return error("待处理任务不存在或已过期，请重新发起保存。", "重新粘贴链接或选择本机文件。").toString()
        return try {
            when (choice) {
                "keep_mp4" -> keepMp4(task).toString()
                "cancel" -> {
                    val uri = task.optString("mp4Uri")
                    if (uri.isNotEmpty()) saver.delete(uri)
                    pending.remove(taskId)
                    JSONObject().put("status", "cancelled").put("message", "已取消保存，未在相册留下文件。").put("next_step", "可重新发起保存。").toString()
                }
                "continue" -> continueCompress(task).toString()
                else -> error("不支持的选项：$choice", "请选择继续压缩、保留 MP4 或取消。").toString()
            }
        } catch (e: Exception) {
            error("处理超限任务失败：${e.message ?: e.javaClass.simpleName}", "可再次选择保留 MP4 或取消。").toString()
        }
    }

    private sealed class TweetResolution {
        data class Ok(val tweet: TweetInfo) : TweetResolution()
        data class Blocked(val reason: String, val title: String, val message: String, val next: String) : TweetResolution()
    }

    /**
     * 解析公开单帖：首选 X 公开嵌入接口；当它返回 403/429/5xx、网络失败或无法解析时，
     * 自动回退到 fxtwitter 公共 API（只发送公开帖子 ID）。两者都失败时给出可操作的错误说明。
     *
     * **两条通路的实际结果都会写进诊断日志**（HTTP 码、token、接口返回的判定），失败时提示里
     * 也如实写明两条通路各自发生了什么——不再把备用接口的失败静默吞掉。
     */
    private fun resolveTweet(statusId: String): TweetResolution {
        val token = SyndicationParser.token(statusId)
        EngineTrace.line("解析", "帖子 $statusId，token=$token")
        var primaryFailure: TweetResolution.Blocked? = null
        try {
            val url = syndicationUrl(statusId)
            val r = httpGet(url)
            EngineTrace.line("解析", "主接口 HTTP ${r.code}（${url.length} 字符，响应 ${r.body.length} 字节）")
            if (r.code == 200) {
                when (val parsed = SyndicationParser.parse(statusId, r.body)) {
                    is ParseResult.Ok -> {
                        EngineTrace.line("解析", "主接口成功：作者 ${parsed.tweet.author}，媒体 ${parsed.tweet.media.size} 项")
                        return TweetResolution.Ok(parsed.tweet)
                    }
                    is ParseResult.Unavailable -> {
                        EngineTrace.line("解析", "主接口判定不可用：${parsed.reason}｜${parsed.message}")
                        if (parsed.reason == "no_media") {
                            return TweetResolution.Blocked(parsed.reason, "无法保存该帖子的媒体", parsed.message, "查看原帖，或改用包含可保存视频/动图的公开帖子。")
                        }
                        primaryFailure = TweetResolution.Blocked(parsed.reason, "无法保存该帖子的媒体", parsed.message, "查看原帖，或改用包含可保存视频/动图的公开帖子。")
                    }
                }
            } else {
                EngineTrace.line("解析", "主接口非 200：HTTP ${r.code}")
                primaryFailure = when (r.code) {
                    404 -> TweetResolution.Blocked("not_found", "帖子不可公开访问", "帖子可能已删除、受保护，或接口规则已调整（HTTP 404）。", "确认链接来自公开帖子，或稍后重试。")
                    403 -> TweetResolution.Blocked("forbidden", "来源拒绝访问", "公开解析接口返回 403：当前网络出口可能被限制。", "切换网络后重试，或稍后再试。")
                    429 -> TweetResolution.Blocked("rate_limited", "触发来源限流", "公开解析接口返回 429（当前网络出口请求过多）。", "等待几分钟后重试。")
                    in 500..599 -> TweetResolution.Blocked("unavailable", "来源暂时不可用", "公开解析接口返回 HTTP ${r.code}（服务端临时故障）。", "稍后重试。")
                    else -> TweetResolution.Blocked("unavailable", "来源暂时不可用", "公开解析接口返回 HTTP ${r.code}。", "检查网络后重试。")
                }
            }
        } catch (e: Exception) {
            EngineTrace.fail("解析", e)
            primaryFailure = TweetResolution.Blocked(
                "network_error",
                "无法连接解析服务",
                "网络请求失败（${netError(e)}）。X 公开接口与备用解析接口均无法连接，请确认手机网络可以访问外网（必要时开启代理）后重试。",
                "检查网络后重试；可到“设置”页运行网络自检。",
            )
        }

        // 备用解析（仅公开帖子 ID）
        var fallbackNote = "备用接口未尝试"
        try {
            val fx = httpGet("https://api.fxtwitter.com/status/$statusId")
            EngineTrace.line("解析", "备用接口 HTTP ${fx.code}（响应 ${fx.body.length} 字节）")
            if (fx.code == 200) {
                when (val parsed = FxTwitterParser.parse(statusId, fx.body)) {
                    is ParseResult.Ok -> {
                        EngineTrace.line("解析", "备用接口成功：作者 ${parsed.tweet.author}，媒体 ${parsed.tweet.media.size} 项")
                        return TweetResolution.Ok(parsed.tweet)
                    }
                    is ParseResult.Unavailable -> {
                        EngineTrace.line("解析", "备用接口判定不可用：${parsed.reason}｜${parsed.message}")
                        fallbackNote = "备用接口：${parsed.message}"
                        if (parsed.reason == "no_media") {
                            return TweetResolution.Blocked(parsed.reason, "无法保存该帖子的媒体", parsed.message, "查看原帖，或改用包含可保存视频/动图的公开帖子。")
                        }
                    }
                }
            } else {
                fallbackNote = "备用接口返回 HTTP ${fx.code}"
                EngineTrace.line("解析", "备用接口非 200：HTTP ${fx.code}")
            }
        } catch (e: Exception) {
            EngineTrace.fail("解析", e)
            fallbackNote = "备用接口连接失败（${netError(e)}）"
        }

        // 上面的分支要么已 return，要么已给 primaryFailure 赋值，此处必然非空
        val base = primaryFailure
        // 两条通路都失败时，如实写出各自的结果，避免把「接口没通」误报成「帖子已删除」
        val combined = if (base.reason == "network_error") {
            base
        } else {
            base.copy(message = "${base.message}（$fallbackNote）")
        }
        EngineTrace.line("解析", "两条通路均失败：${combined.reason}｜${combined.message}")
        return combined
    }

    /** 设置页“网络自检”：真实连接解析接口与视频域名，给出手动排查依据。 */
    fun networkCheck(): String {
        val targets = listOf(
            "解析接口 cdn.syndication.twimg.com" to syndicationUrl("20"),
            "视频域名 video.twimg.com" to "https://video.twimg.com/",
        )
        val lines = ArrayList<String>()
        for ((name, url) in targets) {
            val t0 = System.currentTimeMillis()
            try {
                val conn = URL(url).openConnection() as HttpURLConnection
                conn.connectTimeout = 8_000
                conn.readTimeout = 8_000
                conn.instanceFollowRedirects = true
                conn.setRequestProperty("User-Agent", USER_AGENT)
                try {
                    val code = conn.responseCode
                    val ms = System.currentTimeMillis() - t0
                    runCatching { (if (code in 200..299) conn.inputStream else conn.errorStream)?.close() }
                    val verdict = if (code in 200..499) "已连通" else "异常"
                    lines.add("$name：$verdict（HTTP $code，${ms} ms）")
                } finally {
                    conn.disconnect()
                }
            } catch (e: Exception) {
                lines.add("$name：连接失败（${netError(e)}）")
            }
        }
        lines.add("说明：若两项均显示“连接失败”，请检查手机网络或代理；若解析接口 429/403，请稍后再试。")

        // 解码能力
        val decoders = runCatching {
            val list = android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS)
            val infos = list.codecInfos
            val avc = infos.filter { !it.isEncoder && it.supportedTypes.any { t -> t.equals("video/avc", true) } }.map { it.name }
            val hevc = infos.count { !it.isEncoder && it.supportedTypes.any { t -> t.equals("video/hevc", true) } }
            "AVC 解码器 ${avc.size} 个" + (if (avc.isEmpty()) "" else "（${avc.take(2).joinToString("、")}）") + "；HEVC 解码器 $hevc 个"
        }.getOrDefault("解码器查询失败")
        lines.add("解码能力：$decoders")

        // 最近下载的源视频缓存（用于核对下载是否完整、文件结构是否正常）
        val dir = File(appContext.cacheDir, "yuki_vault/sources")
        val files = dir.listFiles()?.filter { it.name.endsWith(".mp4") }?.sortedByDescending { it.lastModified() }.orEmpty()
        if (files.isEmpty()) {
            lines.add("源视频缓存：无")
        } else {
            lines.add("最近下载的源视频缓存（共 ${files.size} 个）：")
            for (f in files.take(3)) {
                val info = Mp4Probe.inspect(f)
                lines.add("  ${f.name}：${f.length()} 字节，${info.summary()}")
            }
        }
        return lines.joinToString("\n")
    }

    fun historyJson(): String {
        val arr = JSONArray()
        for (r in history.list()) {
            arr.put(
                JSONObject()
                    .put("id", r.id)
                    .put("fmt", r.fmt)
                    .put("quality", r.quality)
                    .put("target_max_bytes", r.targetMaxBytes)
                    .put("size_bytes", r.sizeBytes)
                    .put("file_path", r.filePath)
                    .put("last_readback_status", r.lastReadbackStatus)
                    .put("file_state", r.fileState)
                    .put("author", r.author)
                    .put("original_index", r.originalIndex)
                    .put("media_type", r.mediaType),
            )
        }
        return arr.toString()
    }

    fun doctorJson(): String {
        return JSONObject()
            .put("home", "系统相册 Pictures/Yuki Vault（GIF）与 Movies/Yuki Vault（MP4）；应用缓存 ${appContext.cacheDir.absolutePath}/yuki_vault")
            .put("ffmpeg", "系统 MediaMetadataRetriever + 内置 GIF89a 编码器（无外部二进制）")
            .put("ffmpeg_version", "Android API ${Build.VERSION.SDK_INT}；minSdk 24，相册保存需 Android 10 及以上")
            .put("yt_dlp_version", "原生 syndication 适配器（公开单帖；不读取 Cookie）")
            .put("db", "SQLite ${history.databaseName}（${appContext.getDatabasePath(history.databaseName).absolutePath}）")
            .put("active_tasks", pending.count())
            .toString()
    }

    fun clearHistory(): String {
        history.clear()
        return "已清空历史记录（保留相册文件）。"
    }

    fun deleteFiles(): String {
        var deleted = 0
        for (r in history.list()) {
            if (r.fileState != "ok") continue
            if (r.filePath.startsWith("content://")) {
                saver.delete(r.filePath)
            }
            history.markMissing(r.id)
            deleted++
        }
        return "已删除 $deleted 个导出文件（保留历史记录）。"
    }

    // ------------------------------------------------------------ 保存与转码

    private fun reuseIfPossible(statusId: String, index: Int, format: String, maxBytes: Long): JSONObject? {
        val row = history.findReusable(statusId, index, format, maxBytes) ?: return null
        if (!saver.exists(row.filePath)) {
            history.markMissing(row.id)
            return null
        }
        return JSONObject()
            .put("status", "reused")
            .put("message", "已复用历史导出（${row.fmt.uppercase(Locale.US)}，${GifPolicy.mbText(row.sizeBytes)} MB），没有重复下载或编码。")
            .put("next_step", "可在系统相册或历史记录中查看。")
            .put("format", row.fmt)
            .put("file_path", row.filePath)
            .put("size_bytes", row.sizeBytes)
            .put("reused", true)
            .put("export_id", row.id)
    }

    private fun saveMp4(
        sourceFile: File,
        baseName: String,
        maxBytes: Long,
        statusId: String,
        index: Int,
        author: String,
        mediaType: String,
        durationMs: Long,
        sourceUrl: String,
    ): JSONObject {
        val saved = saver.saveFile(sourceFile, "$baseName.mp4", "video/mp4", isGif = false)
        if (!saver.exists(saved.uri)) throw EngineException("MP4 写入后回读失败。")
        val exportId = history.insert(
            statusId = statusId,
            originalIndex = index,
            fmt = "mp4",
            quality = "best-mp4",
            targetMaxBytes = maxBytes,
            sizeBytes = saved.sizeBytes,
            filePath = saved.uri,
            sha256 = sha256(sourceFile),
            author = author,
            mediaType = mediaType,
            sourcePath = sourceUrl,
        )
        val verification = JSONObject()
            .put("ok", true)
            .put("kind", "mp4")
            .put("size_bytes", saved.sizeBytes)
            .apply { if (durationMs > 0L) put("duration_s", durationMs / 1000.0) }
            .put("errors", JSONArray())
        return JSONObject()
            .put("status", "ok")
            .put("message", "已保存 MP4：${GifPolicy.mbText(saved.sizeBytes)} MB（${saved.sizeBytes} 字节）。")
            .put("next_step", "可在系统相册的 Movies/Yuki Vault 中查看。")
            .put("format", "mp4")
            .put("file_path", saved.uri)
            .put("size_bytes", saved.sizeBytes)
            .put("export_id", exportId)
            .put("verification", verification)
    }

    private fun gifFromMp4(
        mp4File: File,
        baseName: String,
        maxBytes: Long,
        statusId: String,
        index: Int,
        author: String,
        mediaType: String,
        sourceUrl: String,
    ): JSONObject {
        val tmpDir = File(appContext.cacheDir, "yuki_vault/tmp").apply { mkdirs() }
        val attempts = JSONArray()
        var tried = 0
        for ((i, tier) in GifPolicy.AUTO_TIERS.withIndex()) {
            tried++
            val tmp = File(tmpDir, "${baseName}_$i.gif")
            val res = gifEncoder.encode(mp4File.absolutePath, tier, tmp)
            val size = tmp.length()
            val within = size <= maxBytes
            EngineTrace.line("档位 ${i + 1}", "${tier.label} → ${size} 字节（上限 $maxBytes，${if (within) "达标" else "超限"}），耗时 ${res.elapsedMs} ms")
            attempts.put(attemptJson(tier, size, res.elapsedMs / 1000.0, within))
            if (within) {
                return finalizeGif(tmp, res, tier, attempts, maxBytes, baseName, statusId, index, author, mediaType, sourceUrl)
            }
        }
        // 三档均超限：先把源 MP4 保存到相册作为“保留 MP4”的落点，再交用户选择
        val smallest = smallestAttemptSize(attempts)
        val mp4Saved = saver.saveFile(mp4File, "$baseName.mp4", "video/mp4", isGif = false, publish = false)
        if (!saver.exists(mp4Saved.uri)) throw EngineException("源 MP4 写入相册后回读失败。")
        val task = JSONObject()
            .put("task_id", 0)
            .put("statusId", statusId)
            .put("originalIndex", index)
            .put("author", author)
            .put("mediaType", mediaType)
            .put("sourcePath", mp4File.absolutePath)
            .put("mp4Uri", mp4Saved.uri)
            .put("mp4SizeBytes", mp4Saved.sizeBytes)
            .put("mp4Sha256", sha256(mp4File))
            .put("maxBytes", maxBytes)
            .put("baseName", baseName)
            .put("attempts", attempts)
            .put("sourceUrl", sourceUrl)
        val taskId = pending.save(task)
        deletePrefix(tmpDir, baseName)
        val prompt = GifPolicy.promptOverLimit(smallest, maxBytes)
        return JSONObject()
            .put("status", "needs_user_choice")
            .put("message", prompt)
            .put("prompt", prompt)
            .put("next_step", "请选择：继续压缩、保留 MP4 或取消。")
            .put("choices", JSONArray(listOf("continue", "keep_mp4", "cancel")))
            .put("task_id", taskId)
            .put("format", "gif")
            .put("size_bytes", smallest)
            .put("attempts", attempts)
            .apply { if (tried < 3) put("warning", "自动档位不足三次，请检查配置。") }
    }

    private fun finalizeGif(
        tmp: File,
        res: FrameGifEncoder.Result,
        tier: GifTier,
        attempts: JSONArray,
        maxBytes: Long,
        baseName: String,
        statusId: String,
        index: Int,
        author: String,
        mediaType: String,
        sourceUrl: String,
    ): JSONObject {
        val bytes = tmp.readBytes()
        val check = GifVerifier.inspect(bytes)
        EngineTrace.line("GIF 校验", "ok=${check.ok}，帧=${check.frames}，循环=${check.loopInfinite}，错误=${check.errors.joinToString("；")}")
        if (!check.ok || check.frames <= 0) {
            val why = check.errors.joinToString("；").ifEmpty { "没有可用帧" }
            throw EngineException("GIF 回读校验失败：$why")
        }
        val saved = saver.saveFile(tmp, "${baseName}_${tier.longEdge}p.gif", "image/gif", isGif = true)
        EngineTrace.line("写入相册", "${saved.uri}（${saved.sizeBytes} 字节）")
        if (!saver.exists(saved.uri)) throw EngineException("GIF 写入相册后回读失败。")
        val exportId = history.insert(
            statusId = statusId,
            originalIndex = index,
            fmt = "gif",
            quality = tier.label,
            targetMaxBytes = maxBytes,
            sizeBytes = saved.sizeBytes,
            filePath = saved.uri,
            sha256 = sha256(tmp),
            author = author,
            mediaType = mediaType,
            sourcePath = sourceUrl,
        )
        val durationS = check.frames.toDouble() / tier.fps.toDouble()
        val verification = JSONObject()
            .put("ok", true)
            .put("kind", "gif")
            .put("size_bytes", saved.sizeBytes)
            .put("duration_s", durationS)
            .put("duration_close", true)
            .put("frames", check.frames)
            .put("loop_infinite", check.loopInfinite)
            .put("header_ok", check.headerOk)
            .put("trailer_ok", check.trailerOk)
            .put("errors", JSONArray())
        tmp.parentFile?.let { deletePrefix(it, baseName) }
        return JSONObject()
            .put("status", "ok")
            .put("message", "已保存 GIF：${GifPolicy.mbText(saved.sizeBytes)} MB（${res.width}×${res.height}，${check.frames} 帧，可循环）。")
            .put("next_step", "可在系统相册的 Pictures/Yuki Vault 中查看，或在本应用历史记录中核对。")
            .put("format", "gif")
            .put("file_path", saved.uri)
            .put("size_bytes", saved.sizeBytes)
            .put("export_id", exportId)
            .put("verification", verification)
            .put("attempts", attempts)
    }

    private fun continueCompress(task: JSONObject): JSONObject {
        val tmpDir = File(appContext.cacheDir, "yuki_vault/tmp").apply { mkdirs() }
        val sourceFile = File(task.optString("sourcePath"))
        if (!sourceFile.exists()) throw EngineException("源视频缓存已被系统清理，无法继续压缩；可保留 MP4 或重新发起。")
        val baseName = task.optString("baseName")
        val maxBytes = task.optLong("maxBytes", GifPolicy.DEFAULT_MAX_BYTES)
        val attempts = task.optJSONArray("attempts") ?: JSONArray()
        val tmp = File(tmpDir, "${baseName}_continue.gif")
        val res = gifEncoder.encode(sourceFile.absolutePath, GifPolicy.CONTINUE_TIER, tmp)
        val size = tmp.length()
        val within = size <= maxBytes
        attempts.put(attemptJson(GifPolicy.CONTINUE_TIER, size, res.elapsedMs / 1000.0, within))
        if (within) {
            val outcome = finalizeGif(
                tmp, res, GifPolicy.CONTINUE_TIER, attempts, maxBytes, baseName,
                task.optString("statusId"), task.optInt("originalIndex"), task.optString("author"), task.optString("mediaType"),
                task.optString("sourceUrl"),
            )
            val mp4Uri = task.optString("mp4Uri")
            if (mp4Uri.isNotEmpty()) saver.delete(mp4Uri)
            pending.remove(task.optInt("task_id"))
            return outcome
        }
        val smallest = smallestAttemptSize(attempts)
        task.put("attempts", attempts)
        pending.update(task)
        tmp.delete()
        val prompt = GifPolicy.promptStillOver(smallest, maxBytes)
        return JSONObject()
            .put("status", "needs_user_choice")
            .put("message", prompt)
            .put("prompt", prompt)
            .put("next_step", "继续压缩后仍超过上限：可保留 MP4 或取消。")
            .put("choices", JSONArray(listOf("keep_mp4", "cancel")))
            .put("task_id", task.optInt("task_id"))
            .put("format", "gif")
            .put("size_bytes", smallest)
            .put("attempts", attempts)
    }

    private fun keepMp4(task: JSONObject): JSONObject {
        val taskId = task.optInt("task_id")
        val uri = task.optString("mp4Uri")
        val size = task.optLong("mp4SizeBytes", 0L)
        if (uri.isEmpty() || !saver.exists(uri)) {
            pending.remove(taskId)
            throw EngineException("保留的 MP4 已不在相册，请重新发起保存。")
        }
        saver.publish(uri)
        val exportId = history.insert(
            statusId = task.optString("statusId"),
            originalIndex = task.optInt("originalIndex"),
            fmt = "mp4",
            quality = "best-mp4",
            targetMaxBytes = task.optLong("maxBytes", GifPolicy.DEFAULT_MAX_BYTES),
            sizeBytes = size,
            filePath = uri,
            sha256 = task.optString("mp4Sha256"),
            author = task.optString("author"),
            mediaType = task.optString("mediaType"),
            sourcePath = task.optString("sourceUrl"),
        )
        pending.remove(taskId)
        deletePrefix(File(appContext.cacheDir, "yuki_vault/tmp"), task.optString("baseName"))
        val verification = JSONObject().put("ok", true).put("kind", "mp4").put("size_bytes", size).put("errors", JSONArray())
        return JSONObject()
            .put("status", "ok")
            .put("message", "已保留 MP4：${GifPolicy.mbText(size)} MB（GIF 超过上限，未保存 GIF）。")
            .put("next_step", "可在系统相册的 Movies/Yuki Vault 中查看。")
            .put("format", "mp4")
            .put("file_path", uri)
            .put("size_bytes", size)
            .put("export_id", exportId)
            .put("verification", verification)
    }

    private fun attemptJson(tier: GifTier, sizeBytes: Long, elapsedS: Double, within: Boolean): JSONObject {
        return JSONObject()
            .put("tier", JSONObject().put("long_edge", tier.longEdge).put("fps", tier.fps).put("max_colors", tier.maxColors).put("label", tier.label))
            .put("size_bytes", sizeBytes)
            .put("elapsed_s", elapsedS)
            .put("within_limit", within)
    }

    private fun smallestAttemptSize(attempts: JSONArray): Long {
        var min = Long.MAX_VALUE
        for (i in 0 until attempts.length()) {
            val v = attempts.optJSONObject(i)?.optLong("size_bytes", Long.MAX_VALUE) ?: Long.MAX_VALUE
            if (v < min) min = v
        }
        return if (min == Long.MAX_VALUE) 0L else min
    }

    // ------------------------------------------------------------ 工具

    private fun needsConfirmation(tweet: TweetInfo, candidates: List<TweetMedia>): JSONObject {
        val arr = JSONArray()
        for (m in candidates) {
            arr.put(
                JSONObject()
                    .put("author", tweet.author)
                    .put("source_type", "self")
                    .put("original_index", m.originalIndex)
                    .put("media_type", m.type)
                    .apply { if (m.durationMs != null) put("duration", m.durationMs / 1000.0) }
                    .put("format_count", m.mp4Variants.size),
            )
        }
        return JSONObject()
            .put("status", "needs_confirmation")
            .put("message", "该帖子包含 ${candidates.size} 条视频/动图，请确认要保存的原帖序号。")
            .put("next_step", "从候选中选择一项后保存。")
            .put("candidates", arr)
    }

    private fun blocked(reason: String, title: String, message: String, nextStep: String): JSONObject {
        return JSONObject()
            .put("status", "blocked")
            .put("message", message)
            .put("next_step", nextStep)
            .put("access", JSONObject().put("allowed", false).put("reason", reason).put("title", title).put("message", message).put("next_step", nextStep))
    }

    private fun error(message: String, nextStep: String): JSONObject {
        return JSONObject().put("status", "error").put("message", message).put("next_step", nextStep)
    }

    private fun syndicationUrl(statusId: String): String =
        "https://cdn.syndication.twimg.com/tweet-result?id=$statusId&lang=en&token=${SyndicationParser.token(statusId)}"

    private fun resolveShort(shortUrl: String): String {
        val conn = URL(shortUrl).openConnection() as HttpURLConnection
        conn.instanceFollowRedirects = true
        conn.connectTimeout = 15_000
        conn.readTimeout = 15_000
        conn.setRequestProperty("User-Agent", USER_AGENT)
        try {
            conn.requestMethod = "GET"
            conn.responseCode
            return conn.url.toString()
        } finally {
            conn.disconnect()
        }
    }

    private data class HttpResult(val code: Int, val body: String)

    private fun httpGet(url: String, headers: Map<String, String> = emptyMap(), userAgent: String = USER_AGENT): HttpResult {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 25_000
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", userAgent)
        conn.setRequestProperty("Accept", "application/json,text/plain,*/*")
        for ((k, v) in headers) conn.setRequestProperty(k, v)
        try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            return HttpResult(code, body)
        } finally {
            conn.disconnect()
        }
    }

    /**
     * 下载直连 MP4 并做完整性校验：
     * - 校验 Content-Length，不足视为被中断；
     * - 中断时保留 .part，最多 3 轮通过 HTTP Range 从断点续传（X 的 video.twimg.com 支持 Range）；
     * - 全部失败则抛出带“收到/应为”字节数的明确错误。
     */
    private fun download(url: String, dest: File, headers: Map<String, String> = emptyMap()) {
        val tmp = File(dest.parentFile, dest.name + ".part")
        var expected = -1L
        var attempt = 0
        var lastError: Exception? = null
        while (attempt < 3) {
            attempt++
            val have = if (tmp.exists()) tmp.length() else 0L
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 20_000
            conn.readTimeout = 60_000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", USER_AGENT)
            conn.setRequestProperty("Accept-Encoding", "identity")
            for ((k, v) in headers) conn.setRequestProperty(k, v)
            if (have > 0L && expected > 0L && have < expected) {
                conn.setRequestProperty("Range", "bytes=$have-")
            }
            var retry = false
            try {
                val code = conn.responseCode
                when {
                    code == 200 -> {
                        expected = conn.getHeaderField("Content-Length")?.trim()?.toLongOrNull() ?: -1L
                        conn.inputStream.use { input ->
                            FileOutputStream(tmp, false).use { out -> input.copyTo(out, 64 * 1024) }
                        }
                    }
                    code == 206 -> {
                        val cr = conn.getHeaderField("Content-Range") ?: ""
                        val total = cr.substringAfterLast('/', "").trim().toLongOrNull()
                        if (total != null && total > 0L) expected = total
                        conn.inputStream.use { input ->
                            FileOutputStream(tmp, true).use { out -> input.copyTo(out, 64 * 1024) }
                        }
                    }
                    else -> throw EngineException("HTTP $code")
                }
                val got = if (tmp.exists()) tmp.length() else 0L
                if (got <= 0L) throw EngineException("下载结果为空")
                if (expected > 0L && got > expected) {
                    throw EngineException("下载内容长度异常：收到 $got / 应为 $expected 字节")
                }
                if (expected > 0L && got < expected) {
                    lastError = EngineException("下载不完整：收到 $got / 应为 $expected 字节")
                    retry = true
                } else {
                    if (!tmp.renameTo(dest)) {
                        tmp.copyTo(dest, overwrite = true)
                        tmp.delete()
                    }
                    return
                }
            } catch (e: EngineException) {
                throw e
            } catch (e: Exception) {
                // 网络中断等：保留 .part 供下一轮续传
                lastError = e
                retry = true
            } finally {
                conn.disconnect()
            }
            if (!retry) break
        }
        tmp.delete()
        throw EngineException(lastError?.message ?: "下载失败")
    }

    private fun buildBaseName(author: String, statusId: String, index: Int): String {
        val a = author.replace(Regex("[^A-Za-z0-9_]"), "").take(15).ifEmpty { "x" }
        return "yukivault_${a}_${statusId}_${index}"
    }

    private fun deletePrefix(dir: File, prefix: String) {
        if (prefix.isEmpty()) return
        dir.listFiles()?.forEach { f -> if (f.name.startsWith(prefix)) f.delete() }
    }

    private fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** 字符串的 SHA-256（用于给直链生成稳定的缓存名与文件名前缀）。 */
    private fun sha256Hex(text: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        md.update(text.toByteArray(Charsets.UTF_8))
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun str(args: Map<String, Any?>, key: String): String = args[key]?.toString() ?: ""
    private fun bool(args: Map<String, Any?>, key: String): Boolean = args[key] as? Boolean ?: false
    private fun int(args: Map<String, Any?>, key: String): Int? = when (val v = args[key]) {
        is Number -> v.toInt()
        is String -> v.toIntOrNull()
        else -> null
    }
    private fun long(args: Map<String, Any?>, key: String): Long? = when (val v = args[key]) {
        is Number -> v.toLong()
        is String -> v.toLongOrNull()
        else -> null
    }

    private fun netError(e: Exception): String {
        val msg = e.message?.takeIf { it.isNotBlank() } ?: "无错误详情"
        return "${e.javaClass.simpleName}: $msg"
    }

    companion object {
        private const val USER_AGENT = "Mozilla/5.0 (Linux; Android 14; Yuki Vault) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Mobile Safari/537.36"
    }
}
