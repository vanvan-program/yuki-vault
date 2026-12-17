package com.yuki.vault.engine

import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** GIF 导出一档：长边上限、帧率、调色板颜色数。与 Dart `core/policy.dart` 的默认策略一致。 */
data class GifTier(
    val longEdge: Int,
    val fps: Int,
    val maxColors: Int,
    val label: String,
)

object GifPolicy {
    const val DEFAULT_MAX_BYTES: Long = 8_000_000L
    const val MAX_SOURCE_DURATION_MS: Long = 30_000L

    val AUTO_TIERS: List<GifTier> = listOf(
        GifTier(480, 15, 256, "长边 480 · 15 fps"),
        GifTier(480, 12, 256, "长边 480 · 12 fps"),
        GifTier(400, 12, 128, "长边 400 · 12 fps · 128 色"),
    )
    val CONTINUE_TIER: GifTier = GifTier(320, 10, 128, "长边 320 · 10 fps · 128 色")

    /** 按长边限制缩放，保持源比例；不放大源素材。 */
    fun scaledSize(srcW: Int, srcH: Int, longEdge: Int): Pair<Int, Int> {
        if (srcW <= 0 || srcH <= 0) return 1 to 1
        val edge = min(longEdge, max(srcW, srcH))
        return if (srcW >= srcH) {
            edge to max(1, (srcH.toDouble() * edge / srcW).roundToInt())
        } else {
            max(1, (srcW.toDouble() * edge / srcH).roundToInt()) to edge
        }
    }

    fun mbText(bytes: Long): String = String.format(Locale.US, "%.2f", bytes / 1_000_000.0)

    fun promptOverLimit(bytes: Long, maxBytes: Long): String =
        "已压缩 3 次，当前 GIF 为 ${mbText(bytes)} MB，超过 ${mbText(maxBytes)} MB 上限。继续压缩会缩小画面。你也可以保留 MP4。"

    fun promptStillOver(bytes: Long, maxBytes: Long): String =
        "继续压缩后仍为 ${mbText(bytes)} MB，超过 ${mbText(maxBytes)} MB 上限。可保留 MP4 或取消。"
}
