package com.yuki.vault.engine

/**
 * 分享文字里提取到的链接。[platform] 决定走哪条解析通路。
 *
 * [kind] 取值：
 * - `"status"`：可解析的帖子链接（走解析接口）；
 * - `"short"`：短链，需要先展开；
 * - `"media"`：媒体直链，跳过解析直接下载。
 *
 * [platform] 取值：`"x"`（默认）、`"douyin"`、`"bilibili"`。
 * [id] 对 X 是 statusId，对抖音是 aweme_id，对 B 站是 BV 号或 `av`+aid。
 * [originalIndex] 对 X 是 `/video/2` 里的序号，对 B 站是 `?p=2` 的分 P 序号。
 */
data class LinkRef(
    val raw: String,
    val id: String,
    val originalIndex: Int?,
    val kind: String,
    val platform: String = "x",
)

object LinkParser {
    private val statusRegex = Regex(
        """(?i)(?:https?://)?(?:www\.|mobile\.)?(?:x\.com|twitter\.com)/(?:i/web|[A-Za-z0-9_]{1,20})/status(?:es)?/(\d{1,25})(?:/(?:video|photo|gif)/(\d{1,4}))?""",
    )
    private val shortRegex = Regex("""(?i)(?:https?://)?t\.co/[A-Za-z0-9]+""")

    /**
     * 媒体直链：只接受 **https + `*.twimg.com` 主机 + 路径以 `.mp4` 结尾**（可带查询串）。
     *
     * 刻意保持收紧：Yuki Vault 是媒体保存器，不是通用下载器，因此不做任意 URL 下载。
     * 直链的正当来源是**用户自己在浏览器（已登录）里能看到该内容**时，从开发者工具复制的媒体地址——
     * 帖子被删/被限制时，媒体文件本身可能仍在 CDN 上。
     */
    private val mediaRegex = Regex(
        """(?i)https://(?:[a-z0-9-]+\.)*twimg\.com/[^\s"'<>]*?\.mp4(?:\?[^\s"'<>]*)?""",
    )

    /** HLS 播放列表直链：本版本不合并分段，单独识别以便给出明确提示而不是笼统的「无法识别」。 */
    private val hlsRegex = Regex(
        """(?i)https://(?:[a-z0-9-]+\.)*twimg\.com/[^\s"'<>]*?\.m3u8(?:\?[^\s"'<>]*)?""",
    )

    // ------------------------------------------------------------ 抖音

    /** 抖音作品链接：`/video/<id>`（视频）、`/note/<id>`（图文），以及 `?modal_id=<id>` 弹窗形态。 */
    private val douyinRegex = Regex(
        """(?i)(?:https?://)?(?:www\.|m\.)?(?:douyin\.com|iesdouyin\.com)/(?:share/)?(?:video|note)/(\d{15,22})""",
    )

    /** 抖音弹窗形态：`https://www.douyin.com/jingxuan?modal_id=7324602766213598501`。 */
    private val douyinModalRegex = Regex("""(?i)modal_id=(\d{15,22})""")

    /** 抖音分享短链：`https://v.douyin.com/xxxxx/`，需先展开。 */
    private val douyinShortRegex = Regex("""(?i)(?:https?://)?v\.douyin\.com/[A-Za-z0-9_-]+""")

    // ------------------------------------------------------------ B 站

    /** B 站视频：`BV` 号（新）或 `av`+aid（旧）；`?p=N` 是分 P 序号。 */
    private val biliRegex = Regex(
        """(?i)(?:https?://)?(?:www\.|m\.)?bilibili\.com/video/(BV[0-9A-Za-z]{10}|av\d{1,15})(?:[^\s"'<>]*?[?&]p=(\d{1,4}))?""",
    )

    /** B 站短链：`https://b23.tv/xxxxx`，需先展开。 */
    private val biliShortRegex = Regex("""(?i)(?:https?://)?b23\.tv/[A-Za-z0-9]+""")

    fun extract(text: String): List<LinkRef> {
        val out = ArrayList<LinkRef>()
        val seen = HashSet<String>()

        for (m in statusRegex.findAll(text)) {
            val id = m.groupValues[1]
            val idx = m.groupValues[2].toIntOrNull()
            if (seen.add("x:$id:${idx ?: 0}")) out.add(LinkRef(m.value, id, idx, "status", "x"))
        }
        if (out.isEmpty()) {
            for (m in douyinRegex.findAll(text)) {
                if (seen.add("dy:${m.groupValues[1]}")) out.add(LinkRef(m.value, m.groupValues[1], null, "status", "douyin"))
            }
        }
        if (out.isEmpty()) {
            // 弹窗形态只在整段文字里含 douyin 域名时才认，避免把无关页面的 modal_id 误当作品号
            if (text.contains("douyin.com", ignoreCase = true) || text.contains("iesdouyin.com", ignoreCase = true)) {
                for (m in douyinModalRegex.findAll(text)) {
                    if (seen.add("dy:${m.groupValues[1]}")) out.add(LinkRef(m.value, m.groupValues[1], null, "status", "douyin"))
                }
            }
        }
        if (out.isEmpty()) {
            for (m in biliRegex.findAll(text)) {
                val idx = m.groupValues[2].toIntOrNull()
                if (seen.add("bili:${m.groupValues[1]}:${idx ?: 0}")) {
                    out.add(LinkRef(m.value, m.groupValues[1], idx, "status", "bilibili"))
                }
            }
        }
        if (out.isEmpty()) {
            for (m in mediaRegex.findAll(text)) {
                if (seen.add(m.value)) out.add(LinkRef(m.value, "", null, "media", "x"))
            }
        }
        if (out.isEmpty()) {
            for (m in douyinShortRegex.findAll(text)) {
                val raw = withScheme(m.value)
                if (seen.add(raw)) out.add(LinkRef(raw, "", null, "short", "douyin"))
            }
        }
        if (out.isEmpty()) {
            for (m in biliShortRegex.findAll(text)) {
                val raw = withScheme(m.value)
                if (seen.add(raw)) out.add(LinkRef(raw, "", null, "short", "bilibili"))
            }
        }
        if (out.isEmpty()) {
            for (m in shortRegex.findAll(text)) {
                val raw = withScheme(m.value)
                if (seen.add(raw)) out.add(LinkRef(raw, "", null, "short", "x"))
            }
        }
        return out
    }

    fun parseSingle(text: String): LinkRef? = extract(text).firstOrNull()

    /** 文本里是否含 twimg 的 HLS 播放列表直链（用于给出「不支持 HLS」的明确提示）。 */
    fun hasHlsLink(text: String): Boolean = hlsRegex.containsMatchIn(text)

    /** 判断一个地址是否为可接受的媒体直链（下载前的二次校验，防止解析结果被替换成任意地址）。 */
    fun isAcceptedMediaUrl(url: String): Boolean = mediaRegex.matches(url.trim())

    /** 短链展开后重新识别平台；展开结果无法识别时返回 null。 */
    fun reparseResolved(resolvedUrl: String, platform: String): LinkRef? {
        val again = extract(resolvedUrl).firstOrNull() ?: return null
        return if (again.platform == platform && again.kind == "status") again else null
    }

    private fun withScheme(value: String): String =
        if (value.startsWith("http", ignoreCase = true)) value else "https://$value"
}
